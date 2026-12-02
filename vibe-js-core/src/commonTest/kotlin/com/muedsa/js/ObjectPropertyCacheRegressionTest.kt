package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals

class ObjectPropertyCacheRegressionTest {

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
    fun `缓存命中后属性改为访问器仍读取新值`() = runTest {
        val result = script(
            """
            var object = { value: 1 };
            var first = object.value;
            Object.defineProperty(object, "value", {
              get: function () {
                return 7;
              }
            });
            first + ":" + object.value;
            """.trimIndent(),
        )
        assertEquals("1:7", text(result))
    }

    @Test
    fun `删除并重新添加属性后缓存失效`() = runTest {
        val result = script(
            """
            var object = { value: 1 };
            var first = object.value;
            delete object.value;
            object.value = 3;
            first + ":" + object.value;
            """.trimIndent(),
        )
        assertEquals("1:3", text(result))
    }

    @Test
    fun `属性值更新不使描述符缓存失效`() = runTest {
        val result = script(
            """
            var object = { value: 1 };
            var sum = 0;
            for (var index = 0; index < 3; index++) {
              object.value = index;
              sum = sum + object.value;
            }
            sum;
            """.trimIndent(),
        )
        assertEquals(3.0, (result as JSNumber).value)
    }
}
