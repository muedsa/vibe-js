package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals

class GlobalEnvironmentCacheRegressionTest {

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
    fun `全局变量重复读取后在全局对象上的写入可见`() = runTest {
        val result = script(
            """
            var value = 1;
            var first = value;
            globalThis.value = 3;
            first + ":" + value;
            """.trimIndent(),
        )
        assertEquals("1:3", text(result))
    }

    @Test
    fun `全局属性改为访问器后缓存失效`() = runTest {
        val result = script(
            """
            globalThis.value = 1;
            var first = value;
            Object.defineProperty(globalThis, "value", {
              get: function () {
                return 7;
              }
            });
            first + ":" + value;
            """.trimIndent(),
        )
        assertEquals("1:7", text(result))
    }

    @Test
    fun `全局属性删除并重新创建后缓存失效`() = runTest {
        val result = script(
            """
            globalThis.value = 1;
            var first = value;
            delete globalThis.value;
            globalThis.value = 4;
            first + ":" + value;
            """.trimIndent(),
        )
        assertEquals("1:4", text(result))
    }

    @Test
    fun `with 对象属性优先于全局缓存`() = runTest {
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
    fun `全局函数与内建标识符重复读取`() = runTest {
        val result = script(
            """
            function add(left, right) {
              return left + right;
            }
            var first = add(1, 2);
            var second = Math.max(1, 2);
            first + second + add(0, 1);
            """.trimIndent(),
        )
        assertEquals(6.0, (result as JSNumber).value)
    }
}
