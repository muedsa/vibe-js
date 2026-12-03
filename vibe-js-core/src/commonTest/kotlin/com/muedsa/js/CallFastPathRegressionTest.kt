package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals

class CallFastPathRegressionTest {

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
    fun `with 中的标识符调用保留 with 对象作为 this`() = runTest {
        val result = script(
            """
            var scope = {
              value: "scoped",
              read: function () {
                return this.value;
              }
            };
            var output;
            with (scope) {
              output = read();
            }
            output;
            """.trimIndent(),
        )
        assertEquals("scoped", text(result))
    }

    @Test
    fun `方法调用通过访问器取得函数时保留接收者`() = runTest {
        val result = script(
            """
            var object = {
              value: "ok"
            };
            Object.defineProperty(object, "method", {
              get: function () {
                return function () {
                  return this.value;
                };
              }
            });
            object.method();
            """.trimIndent(),
        )
        assertEquals("ok", text(result))
    }

    @Test
    fun `方法函数替换后读取缓存失效`() = runTest {
        val result = script(
            """
            var object = {
              method: function () {
                return 1;
              }
            };
            var first = object.method();
            object.method = function () {
              return 2;
            };
            first + ":" + object.method();
            """.trimIndent(),
        )
        assertEquals("1:2", text(result))
    }

    @Test
    fun `展开参数仍按迭代顺序展开`() = runTest {
        val result = script(
            """
            function sum(left, middle, right) {
              return left + middle + right;
            }
            sum(...[1, 2, 3]);
            """.trimIndent(),
        )
        assertEquals(6.0, (result as JSNumber).value)
    }

    @Test
    fun `普通函数调用仍按非严格 this 规则执行`() = runTest {
        val result = script(
            """
            function isGlobalThis() {
              return this === globalThis;
            }
            isGlobalThis();
            """.trimIndent(),
        )
        assertEquals(true, (result as com.muedsa.js.runtime.value.JSBoolean).value)
    }
}
