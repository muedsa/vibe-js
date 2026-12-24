package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNativeFunction
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals

class ScopeSlotRegressionTest {

    private suspend fun script(@Language("JavaScript") source: String): JSValue {
        val engine = Engine()
        return try {
            engine.run(source)
        } finally {
            engine.close()
        }
    }

    private fun text(value: JSValue): String = when (value) {
        is JSString -> value.value
        else -> value.toPrimitiveString()
    }

    @Test
    fun `宿主在循环中途动态创建闭包后仍保留当轮绑定`() = runTest {
        val engine = Engine()
        try {
            engine.registry.defineGlobal("capture", JSNativeFunction("capture") { interpreter, _, _ ->
                interpreter.evaluateEvalSource("() => i")
            })
            @Language("JavaScript")
            val source = """
                const readers = [];
                for (let [i, step] = [0, 2]; i < 8; i += step) {
                  if (i >= 4) readers.push(capture());
                }
                [readers[0](), readers[1]()].join(":");
            """.trimIndent()
            assertEquals("4:6", text(engine.run(source)))
        } finally {
            engine.close()
        }
    }

    @Test
    fun `二元表达式遇到 with 遮蔽和全局访问器时各按顺序读取一次`() = runTest {
        val result = script(
            """
            var left = 3;
            var reads = [];
            Object.defineProperty(globalThis, "right", {
              get() {
                reads.push("global");
                left = 10;
                return 4;
              }
            });
            var first = left + right;
            function add(scope) {
              var right = 2;
              with (scope) {
                return left + right;
              }
            }
            var second = add({});
            var third = add({
              get left() {
                reads.push("with");
                this.right = 9;
                return 5;
              }
            });
            [first, second, third, reads.join(",")].join(":");
            """.trimIndent(),
        )
        assertEquals("7:12:14:global,with", text(result))
    }

    @Test
    fun `闭包多次调用读取同一槽位`() = runTest {
        val result = script(
            """
            function makeCounter() {
              var value = 0;
              return function () {
                value = value + 1;
                return value;
              };
            }
            const counter = makeCounter();
            [counter(), counter(), counter()].join(":");
            """.trimIndent(),
        )
        assertEquals("1:2:3", text(result))
    }

    @Test
    fun `直接 eval 在闭包与外层之间添加或删除同名绑定后重新解析读写`() = runTest {
        val result = script(
            """
            let value = 1;
            function check() {
              function change() {
                const before = value;
                value += 2;
                return [before, value++].join(":");
              }
              const first = change();
              eval("var value = 10");
              const second = change();
              delete value;
              return [first, second, change()].join(":");
            }
            [check(), value].join(":");
            """.trimIndent(),
        )
        assertEquals("1:3:10:12:4:6:7", text(result))
    }

    @Test
    fun `同一位上的名字被删除后其余局部变量仍能遮蔽外层`() = runTest {
        // 单字符 a 与 A 的哈希低五位相同，删除其中一个不能让另一个被跳过。
        val result = script(
            """
            let a = 100;
            function check() {
              var a = 3;
              eval("var A = 7");
              function bump() {
                return ++a;
              }
              const first = bump();
              delete A;
              return [first, bump(), a].join(":");
            }
            [check(), a].join(":");
            """.trimIndent(),
        )
        assertEquals("4:5:5:100", text(result))
    }

    @Test
    fun `赋值右侧引入同名绑定仍写回求值前的引用`() = runTest {
        // 复合赋值对原来的 lref 执行 PutValue，第二轮不应重新解析到 eval 新建的绑定。
        val result = script(
            """
            let value = 1;
            function check() {
              for (var i = 0; i < 2; i++) {
                value += i === 0 ? 2 : eval("var value = 9; 4");
              }
              return value;
            }
            [check(), value].join(":");
            """.trimIndent(),
        )
        assertEquals("9:7", text(result))
    }

    @Test
    fun `可删除绑定在右侧删除并重建时写入新绑定`() = runTest {
        val result = script(
            """
            let value = 1;
            function check() {
              eval("var value = 3");
              for (var i = 0; i < 2; i++) {
                value += i === 0 ? 1 : eval("delete value; eval('var value = 5'); 6");
              }
              return value;
            }
            [check(), value].join(":");
            """.trimIndent(),
        )
        assertEquals("10:1", text(result))
    }

    @Test
    fun `右侧删除引用的可删除绑定后在原环境重建而不写入外层`() = runTest {
        val result = script(
            """
            let value = 1;
            function check() {
              eval("var value = 3");
              value += (delete value, 4);
              return [value, delete value, value].join(":");
            }
            [check(), value].join(":");
            """.trimIndent(),
        )
        assertEquals("7:true:1:1", text(result))
    }

    @Test
    fun `异步函数交错挂起时保留各自的赋值引用`() = runTest {
        val engine = Engine()
        try {
            @Language("JavaScript")
            val source = """
                var answers = [];
                async function add(n) {
                  n += await Promise.resolve(2);
                  answers.push(n);
                }
                add(1);
                add(8);
            """.trimIndent()
            engine.run(source)
            assertEquals("3:10", text(engine.run("answers.join(':')")))
        } finally {
            engine.close()
        }
    }

    @Test
    fun `递归求值复用同一赋值节点时各层写入各自的参数`() = runTest {
        val result = script(
            """
            function total(n) {
              if (n > 0) n += total(n - 1);
              return n;
            }
            [total(4), total(3)].join(":");
            """.trimIndent(),
        )
        assertEquals("10:6", text(result))
    }

    @Test
    fun `同一程序在不同引擎复用时重新核对槽位名与只读绑定`() = runTest {
        val first = Engine()
        val second = Engine()
        try {
            first.run("let value = 0;")
            second.run("let other = 8; const value = 10;")
            @Language("JavaScript")
            val source = """
                var errorName = "";
                try {
                  value ||= 2;
                  value++;
                } catch (error) {
                  errorName = error.name;
                }
                value + ":" + errorName;
            """.trimIndent()
            val program = first.parse(source)
            assertEquals("3:", text(first.run(program)))
            assertEquals("10:TypeError", text(second.run(program)))
            assertEquals("8", text(second.run("other")))
            assertEquals("4:", text(first.run(program)))
        } finally {
            second.close()
            first.close()
        }
    }

    @Test
    fun `每轮 let 环境产生独立捕获`() = runTest {
        val result = script(
            """
            const getters = [];
            for (let index = 0; index < 3; index++) {
              getters.push(function () {
                return index;
              });
            }
            getters.map(function (getter) {
              return getter();
            }).join(":");
            """.trimIndent(),
        )
        assertEquals("0:1:2", text(result))
    }

    @Test
    fun `普通 for 的 let 绑定在带标签的继续和退出后恢复外层环境`() = runTest {
        val result = script(
            """
            let index = 90;
            let sum = 0;
            outer: for (let index = 0, step = 2; index < 10; index += step) {
              for (let j = 0; j < 3; j++) {
                if (index === 6) break outer;
                if (j === 1) continue outer;
                sum += index;
              }
            }
            [sum, index, typeof step, typeof j].join(":");
            """.trimIndent(),
        )
        assertEquals("6:90:undefined:undefined", text(result))
    }

    @Test
    fun `初始化器条件和更新表达式分别保留各自的 let 绑定`() = runTest {
        val result = script(
            """
            let initial;
            for (let i = (initial = () => i, 0); i < 2; i++) {}
            const checks = [];
            for (let i = 0; (checks.push(() => i), i < 2); i++) {}
            const updates = [];
            for (let i = 0; i < 2; updates.push(() => i), i++) {}
            [initial(), checks[0](), checks[1](), checks[2](), updates[0](), updates[1]()].join(":");
            """.trimIndent(),
        )
        assertEquals("0:0:1:2:1:2", text(result))
    }

    @Test
    fun `嵌套循环的对象访问器同时捕获内外两层 let`() = runTest {
        val result = script(
            """
            const objects = [];
            for (let i = 0; i < 2; i++) {
              for (let j = 0; j < 2; j++) {
                objects.push({
                  get value() {
                    return i * 10 + j;
                  }
                });
              }
            }
            objects.map(item => item.value).join(":");
            """.trimIndent(),
        )
        assertEquals("0:1:10:11", text(result))
    }

    @Test
    fun `嵌套循环抛错时既不丢失内层捕获也不清除已有的外层捕获`() = runTest {
        val result = script(
            """
            const readers = [];
            for (let i = 0; i < 2; i++) {
              try {
                for (let j = 0; j < 1; j++) {
                  readers.push(() => i);
                  throw j;
                }
              } catch (error) {
                for (let k = 0; k < 1; k++) {}
              }
            }
            [readers[0](), readers[1]()].join(":");
            """.trimIndent(),
        )
        assertEquals("0:1", text(result))
    }

    @Test
    fun `类字段在循环结束后实例化仍读取创建类时的 let`() = runTest {
        val result = script(
            """
            const types = [];
            for (let i = 0; i < 2; i++) {
              types.push(class {
                value = i;
              });
            }
            types.map(Type => new Type().value).join(":");
            """.trimIndent(),
        )
        assertEquals("0:1", text(result))
    }

    @Test
    fun `直接 eval 和嵌套模板中的箭头均可保留逐轮 let`() = runTest {
        val result = script(
            $$"""
            const readers = [];
            for (let i = 0; i < 2; i++) {
              readers.push(eval("() => i"));
            }
            for (let i = 2; i < 4; i++) {
              `${`${readers.push(() => i)}`}`;
            }
            readers.map(read => read()).join(":");
            """.trimIndent(),
        )
        assertEquals("0:1:2:3", text(result))
    }

    @Test
    fun `块级 let 正确遮蔽外层变量`() = runTest {
        val result = script(
            """
            let value = 1;
            {
              let value = 2;
              value = value + 1;
            }
            value;
            """.trimIndent(),
        )
        assertEquals(1.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `TDZ 错误不被槽位缓存绕过`() = runTest {
        val result = script(
            """
            let name = "none";
            try {
              value;
            } catch (error) {
              name = error.name;
            }
            let value = 1;
            name + ":" + value;
            """.trimIndent(),
        )
        assertEquals("ReferenceError:1", text(result))
    }

    @Test
    fun `with 对象环境不被槽位缓存绕过`() = runTest {
        val result = script(
            """
            var value = 1;
            var scope = { value: 2 };
            var result;
            with (scope) {
              result = value;
            }
            result + ":" + value;
            """.trimIndent(),
        )
        assertEquals("2:1", text(result))
    }

    @Test
    fun `with 对象后续新增属性时不被槽位缓存绕过`() = runTest {
        val result = script(
            """
            var value = 1;
            var scope = {};
            function readValue() {
              with (scope) {
                return value;
              }
            }
            function writeValue() {
              with (scope) {
                value = 2;
              }
            }
            readValue();
            writeValue();
            scope.value = 10;
            readValue();
            writeValue();
            value + ":" + scope.value;
            """.trimIndent(),
        )
        assertEquals("2:2", text(result))
    }

    @Test
    fun `简单函数调用快路径保持参数结果`() = runTest {
        val result = script(
            """
            function add(left, right) {
              return left + right;
            }
            add(2, 3);
            """.trimIndent(),
        )
        assertEquals(5.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `引用 arguments 的函数不能跳过 arguments 绑定`() = runTest {
        val result = script(
            """
            function first(value) {
              return arguments[0] + value;
            }
            first(4);
            """.trimIndent(),
        )
        assertEquals(8.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `嵌套箭头引用 arguments 会标记外层函数`() = runTest {
        val result = script(
            """
            function readOuter() {
              return (() => arguments[0])();
            }
            readOuter(7);
            """.trimIndent(),
        )
        assertEquals(7.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `模板表达式中的 arguments 会标记外层函数`() = runTest {
        val result = script(
            $$"""
            function templateArguments() {
              return `${arguments[0]}`;
            }
            templateArguments("ok");
            """.trimIndent(),
        )
        assertEquals("ok", text(result))
    }

    @Test
    fun `直接 eval 的函数仍使用完整声明实例化`() = runTest {
        val result = script(
            """
            function mutate(value) {
              eval("value = value + 1");
              return value;
            }
            mutate(4);
            """.trimIndent(),
        )
        assertEquals(5.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `eval 修改已有 var 绑定后可被再次读取`() = runTest {
        val result = script(
            """
            function readAfterEval() {
              var value = 1;
              eval("value = 2");
              return value;
            }
            readAfterEval();
            """.trimIndent(),
        )
        assertEquals(2.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }
}
