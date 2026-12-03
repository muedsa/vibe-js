package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals

class IdentifierUpdateCacheRegressionTest {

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
    fun `局部更新与复合赋值缓存保持前后缀语义`() = runTest {
        val result = script(
            """
            (function () {
              var value = 0;
              var post = value++;
              var pre = ++value;
              value += 3;
              value *= 2;
              return post + ":" + pre + ":" + value;
            })();
            """.trimIndent(),
        )
        assertEquals("0:2:10", text(result))
    }

    @Test
    fun `全局更新与复合赋值缓存保持结果`() = runTest {
        val result = script(
            """
            globalThis.value = 0;
            var post = value++;
            var pre = ++value;
            value += 3;
            value *= 2;
            post + ":" + pre + ":" + value;
            """.trimIndent(),
        )
        assertEquals("0:2:10", text(result))
    }

    @Test
    fun `复合赋值 RHS 删除全局属性后回退通用写入`() = runTest {
        val result = script(
            """
            globalThis.value = 1;
            value = (delete globalThis.value, 5);
            value;
            """.trimIndent(),
        )
        assertEquals(5.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `全局访问器不会被写入缓存绕过`() = runTest {
        val result = script(
            """
            Object.defineProperty(globalThis, "value", {
              configurable: true,
              get: function () {
                return 1;
              },
              set: function (value) {
                globalThis.seen = value;
              }
            });
            value += 2;
            value + ":" + globalThis.seen;
            """.trimIndent(),
        )
        assertEquals("1:3", text(result))
    }

    @Test
    fun `with 环境中的更新保留对象接收者`() = runTest {
        val result = script(
            """
            var value = 1;
            var scope = { value: 2 };
            with (scope) {
              value++;
              value += 4;
            }
            scope.value + ":" + value;
            """.trimIndent(),
        )
        assertEquals("7:1", text(result))
    }

    @Test
    fun `更新对象值期间修改绑定后仍写入新值`() = runTest {
        val result = script(
            """
            globalThis.value = {
              valueOf: function () {
                globalThis.value = 10;
                return 1;
              }
            };
            value++;
            value;
            """.trimIndent(),
        )
        assertEquals(2.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `更新对象值期间删除全局属性后回退创建`() = runTest {
        val result = script(
            """
            globalThis.value = {
              valueOf: function () {
                delete globalThis.value;
                return 1;
              }
            };
            value++;
            value;
            """.trimIndent(),
        )
        assertEquals(2.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `全局属性改为只读后写缓存失效`() = runTest {
        val result = script(
            """
            globalThis.value = 1;
            value = 2;
            Object.defineProperty(globalThis, "value", {
              configurable: true,
              value: 3,
              writable: false
            });
            value = 4;
            value;
            """.trimIndent(),
        )
        assertEquals(3.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `TDZ 更新不被绑定缓存绕过`() = runTest {
        val result = script(
            """
            var name = "none";
            try {
              value++;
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
    fun `超过槽位索引阈值的作用域仍可更新`() = runTest {
        val result = script(
            """
            (function () {
              var a = 1;
              var b = 2;
              var c = 3;
              var d = 4;
              var e = 5;
              var f = 6;
              var g = 7;
              var h = 8;
              var i = 9;
              var j = 10;
              a += 1;
              b += 1;
              c += 1;
              d += 1;
              e += 1;
              f += 1;
              g += 1;
              h += 1;
              i += 1;
              j += 1;
              return a + b + c + d + e + f + g + h + i + j;
            })();
            """.trimIndent(),
        )
        assertEquals(65.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }
}
