package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.EngineLimits
import com.muedsa.js.runtime.exception.ExecutionLimitException
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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
