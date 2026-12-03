package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals

class MemberWriteCacheRegressionTest {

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
    fun `普通对象自有可写数据属性重复写入`() = runTest {
        val result = script(
            """
            var object = { value: 1 };
            object.value = 2;
            object.value = 3;
            object.value;
            """.trimIndent(),
        )
        assertEquals(3.0, (result as JSNumber).value)
    }

    @Test
    fun `访问器 setter 不会被写入缓存绕过`() = runTest {
        val result = script(
            """
            var seen = 0;
            var object = {};
            Object.defineProperty(object, "value", {
              configurable: true,
              get: function () {
                return 1;
              },
              set: function (value) {
                seen = value;
              }
            });
            object.value = 4;
            object.value + ":" + seen;
            """.trimIndent(),
        )
        assertEquals("1:4", text(result))
    }

    @Test
    fun `数据属性改为访问器后写缓存失效`() = runTest {
        val result = script(
            """
            var object = { value: 1 };
            object.value = 2;
            Object.defineProperty(object, "value", {
              configurable: true,
              get: function () {
                return 5;
              },
              set: function (value) {
                object.seen = value;
              }
            });
            object.value = 6;
            object.value + ":" + object.seen;
            """.trimIndent(),
        )
        assertEquals("5:6", text(result))
    }

    @Test
    fun `非严格模式只读属性写入保持静默`() = runTest {
        val result = script(
            """
            var object = {};
            Object.defineProperty(object, "value", {
              configurable: true,
              value: 1,
              writable: false
            });
            object.value = 2;
            object.value;
            """.trimIndent(),
        )
        assertEquals(1.0, (result as JSNumber).value)
    }

    @Test
    fun `严格模式只读属性写入仍抛 TypeError`() = runTest {
        val result = script(
            """
            var object = {};
            Object.defineProperty(object, "value", {
              configurable: true,
              value: 1,
              writable: false
            });
            var name = "none";
            try {
              (function () {
                "use strict";
                object.value = 2;
              })();
            } catch (error) {
              name = error.name;
            }
            name + ":" + object.value;
            """.trimIndent(),
        )
        assertEquals("TypeError:1", text(result))
    }

    @Test
    fun `Proxy set 陷阱不会被写入缓存绕过`() = runTest {
        val result = script(
            """
            var target = { value: 1 };
            var proxy = new Proxy(target, {
              set: function (object, key, value) {
                object[key] = value + 1;
                return true;
              }
            });
            proxy.value = 2;
            target.value;
            """.trimIndent(),
        )
        assertEquals(3.0, (result as JSNumber).value)
    }

    @Test
    fun `arguments 映射参数不会被写入缓存绕过`() = runTest {
        val result = script(
            """
            (function (value) {
              arguments[0] = 2;
              return value;
            })(1);
            """.trimIndent(),
        )
        assertEquals(2.0, (result as JSNumber).value)
    }

    @Test
    fun `继承 setter 在自有属性缺失时仍被调用`() = runTest {
        val result = script(
            """
            var seen = 0;
            var prototype = {
              set value(value) {
                seen = value;
              }
            };
            var object = Object.create(prototype);
            object.value = 7;
            seen + ":" + object.hasOwnProperty("value");
            """.trimIndent(),
        )
        assertEquals("7:false", text(result))
    }

    @Test
    fun `删除并重建属性后写入缓存回退`() = runTest {
        val result = script(
            """
            var object = { value: 1 };
            object.value = 2;
            delete object.value;
            object.value = 3;
            object.value;
            """.trimIndent(),
        )
        assertEquals(3.0, (result as JSNumber).value)
    }

    @Test
    fun `计算属性写入保持普通语义`() = runTest {
        val result = script(
            """
            var object = { value: 1 };
            var key = "value";
            object[key] = 4;
            object.value;
            """.trimIndent(),
        )
        assertEquals(4.0, (result as JSNumber).value)
    }
}
