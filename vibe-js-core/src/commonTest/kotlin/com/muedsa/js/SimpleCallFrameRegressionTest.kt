package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.EngineLimits
import com.muedsa.js.runtime.exception.ExecutionLimitException
import com.muedsa.js.runtime.value.JSFunction
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

class SimpleCallFrameRegressionTest {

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
    fun `简单形参名称表在首次绑定时创建且仅在同一函数内复用`() = runTest {
        val engine = Engine()
        try {
            engine.run(
                """
                function make() {
                  return function (a, b, c) {
                    return b;
                  };
                }
                const first = make();
                const second = make();
                """.trimIndent(),
            )
            val first = engine.run("first") as JSFunction
            val second = engine.run("second") as JSFunction
            assertNull(first.simpleParameterSlots)
            assertNull(second.simpleParameterSlots)
            engine.run(
                """
                try {
                  first(0, missingArgument);
                } catch (error) {
                  if (!(error instanceof ReferenceError)) throw error;
                }
                """.trimIndent(),
            )
            assertNull(first.simpleParameterSlots)
            assertEquals("undefined", text(engine.run("typeof first()")))
            val slots = assertNotNull(first.simpleParameterSlots)
            assertEquals(2.0, (engine.run("first(1, 2, 3)") as JSNumber).value)
            assertSame(slots, first.simpleParameterSlots)
            assertNull(second.simpleParameterSlots)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `无形参和四个形参及完整绑定路径均不创建简单形参名称表`() = runTest {
        val engine = Engine()
        try {
            val result = engine.run(
                """
                function zero() {
                  return 0;
                }
                function four(a, b, c, d) {
                  return d;
                }
                function duplicate(a, a) {
                  return a;
                }
                function full(a) {
                  return arguments[0];
                }
                [zero(), four(1, 2, 3, 4), duplicate(1, 2), full(1)].join("/");
                """.trimIndent(),
            )
            assertEquals("0/4/2/1", text(result))
            for (name in listOf("zero", "four", "duplicate", "full")) {
                assertNull((engine.run(name) as JSFunction).simpleParameterSlots, name)
            }
        } finally {
            engine.close()
        }
    }

    @Test
    fun `同一表达式创建的函数首次调用顺序不影响各自捕获的形参`() = runTest {
        val result = script(
            """
            function make(label) {
              return function (value, step, unit) {
                return () => [label, value += step, unit].join("/");
              };
            }
            const left = make("left");
            const right = make("right");
            const first = right(1, 2, "x");
            const second = left(10, 3);
            const third = right(100, 4, "y");
            [first(), second(), third(), first(), second()].join(":");
            """.trimIndent(),
        )
        assertEquals("right/3/x:left/13/:right/104/y:right/5/x:left/16/", text(result))
    }

    @Test
    fun `首次调用抛错后仍可递归并在每层保留独立形参`() = runTest {
        val result = script(
            """
            function count(n, value) {
              if (n < 0) throw value;
              return n === 0 ? value : count(n - 1, value + 1) + value;
            }
            let caught;
            try {
              count(-1, 99);
            } catch (error) {
              caught = error;
            }
            [caught, count(3, 2), count(1, 10)].join(":");
            """.trimIndent(),
        )
        assertEquals("99:14:21", text(result))
    }

    @Test
    fun `少传实参仍遮蔽外层变量且每次调用独立保留参数和接收者`() = runTest {
        val result = script(
            """
            let step = 100;
            function make(value, step, label) {
              return () => [this.id, value += step, typeof label, delete step].join("/");
            }
            let label = "outer";
            const left = { id: "a", make };
            const right = { id: "b", make };
            const first = left.make(1, 2);
            const second = right.make(8, 3, 0, 4);
            const missing = left.make(1);
            [first(), second(), first(), missing(), step, label].join(":");
            """.trimIndent(),
        )
        assertEquals("a/3/undefined/false:b/11/number/false:a/5/undefined/false:a/NaN/undefined/false:100:outer", text(result))
    }

    @Test
    fun `宿主为捕获环境新增绑定不污染同一函数的其他调用`() = runTest {
        val engine = Engine()
        try {
            engine.run(
                """
                function capture(Aa, BB) {
                  return function () {
                    return Aa + BB + extra;
                  };
                }
                var first = capture(1, 2);
                var second = capture(3, 4);
                """.trimIndent(),
            )
            val first = (engine.run("first") as JSFunction).closure
            val second = (engine.run("second") as JSFunction).closure
            first.createVarBinding("extra", JSNumber(10.0))
            second.createVarBinding("other", JSNumber(100.0))
            second.createVarBinding("extra", JSNumber(20.0))
            assertEquals(false, first.hasOwnBinding("other"))
            assertEquals("13:27:13", text(engine.run("[first(), second(), first()].join(':')")))
            assertEquals(false, (engine.run("capture(5, 6)") as JSFunction).closure.hasOwnBinding("extra"))
        } finally {
            engine.close()
        }
    }

    @Test
    fun `实参从左到右求值且重入和抛错不覆盖已求值的实参`() = runTest {
        val result = script(
            """
            let trace = "";
            function pack(a, b, c) {
              return a + b + c;
            }
            function mark(n) {
              trace += n;
              if (n === "x") {
                throw n;
              }
              return n;
            }
            const value = pack(mark("1"), pack(mark("2"), "a", "b"), mark("3"), mark("4"));
            try {
              pack(mark("5"), mark("x"), mark("6"));
            } catch (e) {
              trace += "!";
            }
            [value, trace, pack("a", ...["b"], "c")].join(":");
            """.trimIndent(),
        )
        assertEquals("12ab3:12345x!:abc", text(result))
    }

    @Test
    fun `重名形参与映射参数以及默认参数中的直接 eval 分别保留绑定规则`() = runTest {
        val result = script(
            """
            function duplicate(a, a) {
              arguments[0] = 10;
              return a;
            }
            function alias(a, b) {
              arguments[1] += 4;
              return b;
            }
            function defaults(a, b = eval("a += 2")) {
              return [a, b, arguments[0]].join("/");
            }
            [duplicate(1, 2), alias(1, 2), defaults(3), defaults(3, 0)].join(":");
            """.trimIndent(),
        )
        assertEquals("2:6:5/5/3:3/0/3", text(result))
    }

    @Test
    fun `单条返回语句在严格尾调用中传递新参数并保留旧闭包`() = runTest {
        val engine = Engine(limits = EngineLimits(maxCallDepth = 2))
        try {
            val result = engine.run(
                """
                "use strict";
                function next(n, previous) {
                  return n ? next(n - 1, () => n) : previous();
                }
                next(100);
                """.trimIndent(),
            )
            assertEquals(1.0, (result as JSNumber).value)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `实参和单条返回语句各自保留执行检查点`() = runTest {
        // 表达式语句、调用表达式、三个实参、函数入口、return 和形参读取共八步。
        val exact = Engine(limits = EngineLimits(maxSteps = 8))
        val short = Engine(limits = EngineLimits(maxSteps = 7))
        try {
            for (engine in listOf(exact, short)) {
                engine.run(
                    """
                    function take(a, b, c) {
                      return b;
                    }
                    """.trimIndent(),
                )
            }
            val program = exact.parse("take(1, 2, 3);")
            repeat(2) {
                assertEquals(2.0, (exact.run(program) as JSNumber).value)
                assertEquals(7L, assertFailsWith<ExecutionLimitException> { short.run(program) }.maxSteps)
            }
        } finally {
            exact.close()
            short.close()
        }
    }

    @Test
    fun `无参数简单函数仍使用正确的非严格 this`() = runTest {
        val result = script(
            """
            function readThis() {
              return this === globalThis;
            }
            readThis();
            """.trimIndent(),
        )
        assertEquals(true, (result as com.muedsa.js.runtime.value.JSBoolean).value)
    }

    @Test
    fun `无参数简单函数复用闭包环境读取外层变量`() = runTest {
        val result = script(
            """
            function makeReader() {
              var value = 3;
              return function () {
                return value;
              };
            }
            makeReader()();
            """.trimIndent(),
        )
        assertEquals(3.0, (result as JSNumber).value)
    }

    @Test
    fun `无参数函数中的块级词法作用域仍正确`() = runTest {
        val result = script(
            """
            function readBlock() {
              {
                let value = 4;
                return value;
              }
            }
            readBlock();
            """.trimIndent(),
        )
        assertEquals(4.0, (result as JSNumber).value)
    }

    @Test
    fun `无参数函数中的 with 仍解析到对象环境`() = runTest {
        val result = script(
            """
            var scope = { value: 5 };
            function readWith() {
              with (scope) {
                return value;
              }
            }
            readWith();
            """.trimIndent(),
        )
        assertEquals(5.0, (result as JSNumber).value)
    }

    @Test
    fun `引用 arguments 的无参数函数仍创建 arguments`() = runTest {
        val result = script(
            """
            function readArguments() {
              return arguments.length;
            }
            readArguments();
            """.trimIndent(),
        )
        assertEquals(0.0, (result as JSNumber).value)
    }

    @Test
    fun `具名函数表达式的名字绑定仍可读取`() = runTest {
        val result = script(
            """
            var reader = function named() {
              return typeof named;
            };
            reader();
            """.trimIndent(),
        )
        assertEquals("function", text(result))
    }

    @Test
    fun `简单函数调用仍然消耗执行预算`() = runTest {
        val engine = Engine(limits = EngineLimits(maxSteps = 50))
        assertFailsWith<ExecutionLimitException> {
            engine.run(
                """
                function value() {
                  return 1;
                }
                for (var index = 0; index < 100; index++) {
                  value();
                }
                """.trimIndent(),
            )
        }
    }
}
