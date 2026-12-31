package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.EngineLimits
import com.muedsa.js.runtime.PromiseSupport
import com.muedsa.js.runtime.exception.ExecutionLimitException
import com.muedsa.js.runtime.exception.JSException
import com.muedsa.js.runtime.value.JSArray
import com.muedsa.js.runtime.value.JSError
import com.muedsa.js.runtime.value.JSNativeFunction
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSObject
import com.muedsa.js.runtime.value.JSPromise
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSUndefined
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 执行配额是宿主契约；所有用例在 commonTest 中验证 JVM、JS、Wasm 与 Native。 */
class RuntimeLimitsTest {

    @Test
    fun `调整 ArrayBuffer 时复制或清零耗尽预算都不改变可见范围`() = runTest {
        val engine = Engine(limits = EngineLimits(maxSteps = 32))
        try {
            engine.run(
                """
                const source = new ArrayBuffer(1048576, { maxByteLength: 2097152 });
                const view = new Uint8Array(source);
                view[0] = 42;
                """.trimIndent(),
            )
            assertFailsWith<ExecutionLimitException> { engine.run("source.resize(2097152)") }
            assertEquals(1048576.0, assertIs<JSNumber>(engine.run("view.length")).value)
            engine.run("source.resize(393216)")
            assertFailsWith<ExecutionLimitException> { engine.run("source.resize(1048576)") }
            assertEquals(393216.0, assertIs<JSNumber>(engine.run("view.length")).value)
            assertEquals(42.0, assertIs<JSNumber>(engine.run("view[0]")).value)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `不同长度转移在复制中耗尽预算后源缓冲区与视图仍然有效`() = runTest {
        val engine = Engine(limits = EngineLimits(maxSteps = 32))
        try {
            engine.run(
                """
                const source = new ArrayBuffer(1048576);
                const view = new Uint8Array(source);
                view[1048575] = 42;
                """.trimIndent(),
            )
            assertFailsWith<ExecutionLimitException> { engine.run("source.transfer(1048577)") }
            assertEquals(42.0, assertIs<JSNumber>(engine.run("view[1048575]")).value)
            assertEquals(1048576.0, assertIs<JSNumber>(engine.run("source.transfer().byteLength")).value)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `同类型 TypedArray 的大块 set 消耗执行预算且中止后仍可复制小视图`() = runTest {
        val engine = Engine(limits = EngineLimits(maxSteps = 32))
        try {
            engine.run(
                """
                const source = new Uint8Array(1048576);
                const target = new Uint8Array(1048576);
                const small = new Uint8Array([42]);
                """.trimIndent(),
            )
            assertFailsWith<ExecutionLimitException> { engine.run("target.set(source);") }
            assertEquals(42.0, assertIs<JSNumber>(engine.run("target.set(small); target[0];")).value)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `内建数组与迭代正则循环使用宿主预算而不返回被截断的结果`() = runTest {
        val sources = listOf(
            "Array.from({length:1000001})",
            "[...{[Symbol.iterator]:function(){return {next:function(){return {done:false,value:1};},return:function(){closed=true;return {};}};}}]",
            "var re=/x/g;re.exec=function(){return {0:'x',index:0,length:1};};re[Symbol.match]('x')",
            "var re=/x/g;re.exec=function(){return {0:'x',index:0,length:1};};re[Symbol.replace]('x','y')",
            "new Set().union({size:Infinity,has:function(){return false;},keys:function(){return {next:function(){return {done:false,value:1};},return:function(){closed=true;return {};}};}})",
        )
        for (source in sources) {
            val engine = Engine(limits = EngineLimits(maxSteps = 300))
            try {
                assertEquals(300L, assertFailsWith<ExecutionLimitException> {
                    engine.run("var caught=false,finalized=false,closed=false;try{$source;}catch(e){caught=true;}finally{finalized=true;}")
                }.maxSteps)
                // 宿主中止不执行 JS catch/finally/return 释放器；之后使用新的 run 预算。
                assertEquals("false:false:false", assertIs<JSString>(engine.run(
                    "caught+':'+finalized+':'+closed",
                )).value)
                assertEquals(42.0, assertIs<JSNumber>(engine.run("42")).value)
            } finally {
                engine.close()
            }
        }
    }

    @Test
    fun `原型循环检测依据对象身份并处理宿主创建的已有环`() = runTest {
        val engine = Engine()
        try {
            val target = JSObject()
            val first = JSObject()
            val second = JSObject(first)
            assertTrue(engine.interpreter.setPrototypeOf(target, second))
            assertEquals(false, engine.interpreter.setPrototypeOf(first, target))
            // 宿主直接修改低层 prototype 可制造已有环；检测不能依赖百万次循环猜测。
            first.prototype = second
            assertEquals(false, engine.interpreter.setPrototypeOf(JSObject(), first))
        } finally {
            engine.close()
        }
    }

    @Test
    fun `配额配置拒绝零和负数并允许不限制步数`() {
        assertFailsWith<IllegalArgumentException> { EngineLimits(maxSteps = 0) }
        assertFailsWith<IllegalArgumentException> { EngineLimits(maxSteps = -1) }
        assertFailsWith<IllegalArgumentException> { EngineLimits(maxCallDepth = 0) }
        assertFailsWith<IllegalArgumentException> { EngineLimits(maxCallDepth = -1) }
        assertEquals(null, EngineLimits().maxSteps)
        assertEquals(16_384, EngineLimits().maxCallDepth)
    }

    @Test
    fun `数组字面量和调用展开均对每次取值及结束检查精确计步`() = runTest {
        suspend fun checkBudget(@Language("JavaScript") source: String, steps: Long, verify: (JSValue) -> Unit) {
            val exact = Engine(limits = EngineLimits(maxSteps = steps))
            val short = Engine(limits = EngineLimits(maxSteps = steps - 1))
            try {
                for (engine in listOf(exact, short)) {
                    engine.run("const items = [1, 2, 3];")
                }
                verify(exact.run(source))
                assertEquals(steps - 1, assertFailsWith<ExecutionLimitException> { short.run(source) }.maxSteps)
                assertEquals(42.0, assertIs<JSNumber>(short.run("42")).value)
            } finally {
                exact.close()
                short.close()
            }
        }

        // 语句、数组表达式、源标识符和取得迭代器各一步。三项加结束时的四轮各计循环和 next 两步。
        checkBudget("[...items]", 12L) { assertEquals(3, assertIs<JSArray>(it).length) }
        // 调用表达式替代数组表达式，另计 Math 接收者、前置实参和原生调用。
        checkBudget("Math.max(0, ...items)", 15L) { assertEquals(3.0, assertIs<JSNumber>(it).value) }
        checkBudget("Math.max(...items)", 14L) { assertEquals(3.0, assertIs<JSNumber>(it).value) }
    }

    @Test
    fun `步数边界精确生效且每次源码和预解析执行都重置预算`() = runTest {
        // 字面量脚本恰好经过一个语句和一个表达式检查点。
        val tooSmall = Engine(limits = EngineLimits(maxSteps = 1))
        assertEquals(1L, assertFailsWith<ExecutionLimitException> { tooSmall.run("42") }.maxSteps)
        val engine = Engine(parseCacheSize = 2, limits = EngineLimits(maxSteps = 2))
        val program = engine.parse("42")
        repeat(3) {
            assertEquals(42.0, assertIs<JSNumber>(engine.run("42")).value)
            assertEquals(42.0, assertIs<JSNumber>(engine.run(program)).value)
        }
        // 上限可以是 Long.MAX_VALUE，不使用易溢出的 Int 计数。
        Engine(limits = EngineLimits(maxSteps = Long.MAX_VALUE)).run("42")
    }

    @Test
    fun `标识符首次读取和缓存命中都只消耗一个表达式检查点`() = runTest {
        // 语句、二元表达式、标识符、数值字面量各消耗一步。
        val exact = Engine(limits = EngineLimits(maxSteps = 4))
        val short = Engine(limits = EngineLimits(maxSteps = 3))
        try {
            for (engine in listOf(exact, short)) {
                engine.registry.defineGlobal("value", JSNumber(7.0))
            }
            val program = exact.parse("value + 1;")
            val limited = short.parse("value + 1;")
            repeat(2) {
                assertEquals(8.0, assertIs<JSNumber>(exact.run(program)).value)
                assertEquals(3L, assertFailsWith<ExecutionLimitException> { short.run(limited) }.maxSteps)
            }
        } finally {
            exact.close()
            short.close()
        }
    }

    @Test
    fun `嵌套二元表达式逐个扣除操作数预算且回退读取不会重复扣费`() = runTest {
        for (left in listOf(JSNumber(4096.0), JSString("4096"))) {
            val exact = Engine(limits = EngineLimits(maxSteps = 6))
            val short = Engine(limits = EngineLimits(maxSteps = 5))
            try {
                for (engine in listOf(exact, short)) {
                    engine.registry.defineGlobal("left", left)
                    engine.registry.defineGlobal("right", JSNumber(1.0))
                }
                val source = "(left - right) + 4096;"
                assertEquals(8191.0, assertIs<JSNumber>(exact.run(source)).value)
                assertEquals(5L, assertFailsWith<ExecutionLimitException> { short.run(source) }.maxSteps)
            } finally {
                exact.close()
                short.close()
            }
        }
    }

    @Test
    fun `分支和块中的短路表达式只对实际执行的语句与表达式计步`() = runTest {
        // if、条件、块、表达式语句、逻辑运算和左操作数各一步，右侧不应被求值。
        @Language("JavaScript")
        val source = """
            if (true) {
              0 && missing;
            }
        """.trimIndent()
        val exact = Engine(limits = EngineLimits(maxSteps = 6))
        val short = Engine(limits = EngineLimits(maxSteps = 5))
        try {
            assertEquals(0.0, assertIs<JSNumber>(exact.run(source)).value)
            assertEquals(5L, assertFailsWith<ExecutionLimitException> { short.run(source) }.maxSteps)
        } finally {
            exact.close()
            short.close()
        }
    }

    @Test
    fun `Promise resolve 原始值路径保留构造器执行器和解析函数的步数及深度限制`() = runTest {
        val exact = Engine(limits = EngineLimits(maxSteps = 8, maxCallDepth = 3))
        val short = Engine(limits = EngineLimits(maxSteps = 7))
        val shallow = Engine(limits = EngineLimits(maxCallDepth = 2))
        try {
            val promise = assertIs<JSPromise>(exact.run("Promise.resolve(42)"))
            assertEquals(JSPromise.State.FULFILLED, promise.state)
            assertEquals(42.0, assertIs<JSNumber>(promise.result).value)
            assertFailsWith<ExecutionLimitException> { short.run("Promise.resolve(42)") }
            assertRangeError(assertFailsWith<JSException> { shallow.run("Promise.resolve(42)") })
        } finally {
            exact.close()
            short.close()
            shallow.close()
        }
    }

    @Test
    fun `Promise then 保留原生构造器执行器及微任务落定的步数和深度限制`() = runTest {
        // p.then() 的语句、调用表达式、接收者、then、species getter、构造、executor、
        // 微任务出队与子 Promise 的 resolve 各一步。预先创建 p，避免混入静态 resolve 的检查点。
        val exact = Engine(limits = EngineLimits(maxSteps = 9, maxCallDepth = 3))
        val short = Engine(limits = EngineLimits(maxSteps = 8))
        val shallow = Engine(limits = EngineLimits(maxCallDepth = 2))
        try {
            for (engine in listOf(exact, short, shallow)) {
                engine.registry.defineGlobal("p", PromiseSupport.promiseResolve(engine.interpreter, JSNumber(42.0)))
            }
            val child = assertIs<JSPromise>(exact.run("p.then()"))
            assertEquals(JSPromise.State.FULFILLED, child.state)
            assertEquals(42.0, assertIs<JSNumber>(child.result).value)
            assertFailsWith<ExecutionLimitException> { short.run("p.then()") }
            assertRangeError(assertFailsWith<JSException> { shallow.run("p.then()") })
        } finally {
            exact.close()
            short.close()
            shallow.close()
        }
    }

    @Test
    fun `Promise then 回调返回对象时读取 then 的 getter 仍计入解析函数的调用帧`() = runTest {
        @Language("JavaScript")
        val source = """
            function inner() {
              return 42;
            }
            function outer() {
              return inner();
            }
            Promise.resolve(1).then(() => ({
              get then() {
                return outer();
              }
            }));
        """.trimIndent()
        // resolve、getter、outer 和 inner 同时在栈上。getter 失败时只拒绝子 Promise。
        val exact = Engine(limits = EngineLimits(maxCallDepth = 4))
        val shallow = Engine(limits = EngineLimits(maxCallDepth = 3))
        try {
            assertEquals(JSPromise.State.FULFILLED, assertIs<JSPromise>(exact.run(source)).state)
            val child = assertIs<JSPromise>(shallow.run(source))
            assertEquals(JSPromise.State.REJECTED, child.state)
            assertRangeError(assertFailsWith<JSException> { child.awaitResult() })
        } finally {
            exact.close()
            shallow.close()
        }
    }

    @Test
    fun `步数配额停止所有空体死循环与无限尾调用`() = runTest {
        for (source in listOf(
            "while (true) {}",
            "for (;;) ;",
            "for (let i = 0; ; i++) {}",
            "do {} while (true);",
            "function f() { 'use strict'; return f(); } f();",
            "for (let x of { [Symbol.iterator]: function () { return { next: function () { return {done: false}; } }; } }) {}",
        )) {
            val engine = Engine(limits = EngineLimits(maxSteps = 200))
            assertEquals(200L, assertFailsWith<ExecutionLimitException> { engine.run(source) }.maxSteps)
            assertEquals(42.0, assertIs<JSNumber>(engine.run("42")).value)
        }
    }

    @Test
    fun `没有循环的长语句列表和表达式同样消耗步数`() = runTest {
        for (source in listOf(";".repeat(201), List(201) { "1" }.joinToString(","))) {
            val engine = Engine(limits = EngineLimits(maxSteps = 200))
            assertFailsWith<ExecutionLimitException> { engine.run(source) }
        }
        val engine = Engine(limits = EngineLimits(maxSteps = 10000))
        assertEquals(4950.0, assertIs<JSNumber>(engine.run(
            "var sum = 0; for (var i = 0; i < 100; i++) sum += i; sum;"
        )).value)
    }

    @Test
    fun `步数超限不能被 JS 捕获且不运行用户清理和遗留微任务`() = runTest {
        val engine = Engine(limits = EngineLimits(maxSteps = 300))
        assertFailsWith<ExecutionLimitException> {
            engine.run(
                """
                var kept = 1, caught = false, finalized = false, stale = false;
                Promise.resolve().then(function () { stale = true; });
                function work() {
                    'use strict';
                    for (let local = 0; ; local++) {
                        using resource = { [Symbol.dispose]: function () { kept = 99; } };
                        try { kept = 2; while (true) {} }
                        catch (e) { caught = true; }
                        finally { finalized = true; }
                    }
                }
                work();
                """.trimIndent()
            )
        }
        assertEquals("2:false:false:false:undefined", assertIs<JSString>(engine.run(
            "kept + ':' + caught + ':' + finalized + ':' + stale + ':' + typeof local"
        )).value)
        // 清理后普通函数、using 和隐式全局赋值继续正常工作。
        assertEquals(42.0, assertIs<JSNumber>(engine.run(
            """
                { using fresh = { [Symbol.dispose]: function () { kept++; } }; }
                function ok() { return 42; } reusable = ok(); reusable;
            """.trimIndent()
        )).value)
        val error = assertFailsWith<JSException> { engine.run("missingAfterLimit") }
        assertEquals(listOf("<global>"), error.stack.map { it.functionName })
    }

    @Test
    fun `微任务链与原生重入任务共享主脚本的有限预算`() = runTest {
        val engine = Engine(limits = EngineLimits(maxSteps = 200))
        assertFailsWith<ExecutionLimitException> {
            engine.run("function again() { Promise.resolve().then(again); } again();")
        }
        // 没有 AST 的原生任务也不能通过反复入队绕过限制。
        var calls = 0
        lateinit var task: suspend () -> Unit
        task = {
            calls++
            engine.eventLoop.enqueueMicrotask(task)
        }
        engine.eventLoop.enqueueMicrotask(task)
        assertFailsWith<ExecutionLimitException> { engine.run("") }
        assertEquals(200, calls)
        engine.run("42")
        assertEquals(200, calls)
    }

    @Test
    fun `同步 async 与 await 恢复不能重新获得步数预算`() = runTest {
        for (source in listOf(
            "async function f() { while (true) {} } f();",
            "async function f() { await 1; while (true) {} } f();",
            "async function f() { while (true) { await 1; } } f();",
            "Array.fromAsync({length: 1}, function () { while (true) {} });",
            "var stack = new AsyncDisposableStack(); stack.defer(function () { while (true) {} }); stack.disposeAsync();",
        )) {
            val engine = Engine(limits = EngineLimits(maxSteps = 300))
            assertFailsWith<ExecutionLimitException> { engine.run(source) }
            assertEquals(42.0, assertIs<JSNumber>(engine.run("42")).value)
        }
    }

    @Test
    fun `预算在异步拒绝处理期间耗尽也只向 Engine 调用方报告`() = runTest {
        // 扫过多个小预算，覆盖刚好在 reject 调用或拒绝回调处耗尽的边界，
        // 不把具体内建实现消耗的步数固化为公共 API。
        for (source in listOf(
            "(async function () { throw 1; })().catch(function () {});",
            "Array.fromAsync(null).catch(function () {});",
            "var s = new AsyncDisposableStack(); s.defer(function () { throw 1; }); s.disposeAsync().catch(function () {});",
        )) {
            var limited = 0
            var completed = 0
            for (steps in 1L..100L) {
                val engine = Engine(limits = EngineLimits(maxSteps = steps))
                try {
                    engine.run(source)
                    completed++
                } catch (_: ExecutionLimitException) {
                    limited++
                }
            }
            assertTrue(limited > 0)
            assertTrue(completed > 0)
        }
    }

    @Test
    fun `默认深度限制把普通递归和 async 递归转为 RangeError`() = runTest {
        val engine = Engine()
        assertRangeError(assertFailsWith<JSException> {
            engine.run("function f() { return f(); } f();")
        })
        engine.run(
            "var kind = ''; async function f() { return f(); } f().catch(function (e) { kind = e.name; });"
        )
        assertEquals("RangeError", assertIs<JSString>(engine.run("kind")).value)
        assertEquals(42.0, assertIs<JSNumber>(engine.run("42")).value)
    }

    @Test
    fun `较高默认深度允许普通深递归且内部分段不提前运行微任务`() = runTest {
        val engine = Engine()
        engine.run(
            """
            var order = '';
            function deep(n) { return n ? 1 + deep(n - 1) : 0; }
            Promise.resolve().then(function () { order += ':micro'; });
            order = deep(12000) + ':sync';
            """.trimIndent()
        )
        assertEquals("12000:sync:micro", assertIs<JSString>(engine.run("order")).value)
    }

    @Test
    fun `深层 async 的同步前缀和 await 恢复保持微任务顺序`() = runTest {
        val engine = Engine()
        engine.run(
            """
            var order = '';
            function deep(n) { return n ? 1 + deep(n - 1) : 0; }
            async function work() {
                deep(64);
                order += 'a';
                await 1;
                deep(64);
                order += 'c';
            }
            work();
            order += 'b';
            Promise.resolve().then(function () { order += 'd'; });
            """.trimIndent()
        )
        assertEquals("abcd", assertIs<JSString>(engine.run("order")).value)
    }

    @Test
    fun `宿主挂起函数恢复后的深层同步代码在回调返回前执行完毕`() = runTest {
        val engine = Engine()
        val gate = CompletableDeferred<Unit>()
        engine.registry.defineGlobal("waitHost", JSNativeFunction("waitHost") { _, _, _ ->
            gate.await()
            JSUndefined
        })
        engine.registry.defineGlobal("resumeHost", JSNativeFunction("resumeHost") { _, _, _ ->
            gate.complete(Unit)
            JSUndefined
        })
        engine.run(
            """
            var order = '';
            function deep(n) { return n ? 1 + deep(n - 1) : 0; }
            async function work() { waitHost(); deep(64); order += 'b'; }
            work();
            order += 'a';
            resumeHost();
            order += 'c';
            """.trimIndent()
        )
        assertEquals("abc", assertIs<JSString>(engine.run("order")).value)
    }

    @Test
    fun `深度限制覆盖构造器默认参数访问器及 eval 递归`() = runTest {
        for (source in listOf(
            "function F() { new F(); } new F();",
            "function f(x = f()) {} f();",
            "var obj = { get x() { return this.x; } }; obj.x;",
            "var source = 'eval(source)'; eval(source);",
            "var source = '(0, eval)(source)'; (0, eval)(source);",
            // 逐级 super 调用不经过普通 callFunction，需要自己的受限调用帧。
            "class A {} var C = A; for (var i = 0; i < 20; i++) C = class extends C {}; new C();",
        )) {
            val engine = Engine(limits = EngineLimits(maxCallDepth = 8))
            assertRangeError(assertFailsWith<JSException> { engine.run(source) })
            assertEquals(42.0, assertIs<JSNumber>(engine.run("(function () { return 42; })()" )).value)
        }
    }

    @Test
    fun `深度恰好达到上限可执行且捕获 RangeError 后恢复调用方环境`() = runTest {
        val engine = Engine(limits = EngineLimits(maxCallDepth = 4))
        assertEquals(42.0, assertIs<JSNumber>(engine.run(
            "function down(n) { return n ? down(n - 1) : 42; } down(3);"
        )).value)
        assertEquals("RangeError:7:true", assertIs<JSString>(engine.run(
            """
            function outer() {
                let local = 7;
                var finalized = false;
                try { down(10); }
                catch (e) { var name = e.name; }
                finally { finalized = true; }
                return name + ':' + local + ':' + finalized;
            }
            outer();
            """.trimIndent()
        )).value)
        repeat(3) { assertEquals(42.0, assertIs<JSNumber>(engine.run("down(3)")).value) }
    }

    @Test
    fun `原生调用重入受深度限制而严格尾调用不累计深度`() = runTest {
        val engine = Engine(limits = EngineLimits(maxCallDepth = 4))
        lateinit var native: JSNativeFunction
        native = JSNativeFunction("native") { interpreter, _, _ ->
            interpreter.callFunction(native, JSUndefined, emptyList())
        }
        engine.registry.defineGlobal("native", native)
        assertRangeError(assertFailsWith<JSException> { engine.run("native()") })
        assertEquals(42.0, assertIs<JSNumber>(engine.run(
            "function f(n) { 'use strict'; return n ? f(n - 1) : 42; } f(2000);"
        )).value)
    }

    @Test
    fun `严格模式下嵌套逻辑运算的右操作数继承尾位置`() = runTest {
        @Language("JavaScript")
        val source = """
            function down(n) {
              "use strict";
              return n && (false || down(n - 1));
            }
            down(64);
        """.trimIndent()
        val engine = Engine(limits = EngineLimits(maxCallDepth = 4))
        try {
            assertEquals(0.0, assertIs<JSNumber>(engine.run(source)).value)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `并列挂起的 async 调用不会累计为同步调用深度`() = runTest {
        val engine = Engine(limits = EngineLimits(maxCallDepth = 4))
        engine.run(
            "var count = 0; async function f() { await 1; count++; } for (var i = 0; i < 20; i++) f();"
        )
        assertEquals(20.0, assertIs<JSNumber>(engine.run("count")).value)
    }

    @Test
    fun `串行化的并发 run 不共享预算且取消后创建新预算`() = runTest {
        val engine = Engine(limits = EngineLimits(maxSteps = 20))
        val values = List(20) { async { engine.run("42") } }.awaitAll()
        values.forEach { assertEquals(42.0, assertIs<JSNumber>(it).value) }
        val cancellation = CancellationException("宿主取消")
        engine.registry.defineGlobal("stop", JSNativeFunction("stop") { _, _, _ -> throw cancellation })
        assertSame(cancellation, assertFailsWith<CancellationException> { engine.run("stop()") })
        assertEquals(42.0, assertIs<JSNumber>(engine.run("42")).value)
        val job = Job().apply { cancel() }
        assertFailsWith<CancellationException> { withContext(job) { engine.run("42") } }
        assertEquals(42.0, assertIs<JSNumber>(engine.run("42")).value)
    }

    /** 检查具体 JS 错误值，防止平台栈溢出被包装成 InternalError 后误判通过。 */
    private fun assertRangeError(exception: JSException) {
        val error = assertIs<JSError>(exception.value)
        assertEquals("RangeError", error.errorName)
        assertEquals("Maximum call stack size exceeded", error.messageText)
    }
}
