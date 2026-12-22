package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSObject
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import com.muedsa.js.runtime.value.PropertyKey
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
    fun `宿主对象返回描述符副本时写入仍更新接收者`() = runTest {
        val engine = Engine()
        try {
            val target = object : JSObject() {
                override fun getOwnProperty(key: PropertyKey) = super.getOwnProperty(key)?.copy()
            }
            target.defineDataProperty(PropertyKey.Str("value"), JSNumber.of(1.0))
            engine.globalObject.defineDataProperty(PropertyKey.Str("target"), target)
            @Language("JavaScript")
            val source = """
                target.value = 42;
                target.value;
            """.trimIndent()
            assertEquals(42.0, (engine.run(source) as JSNumber).value)
        } finally {
            engine.close()
        }
    }

    @Test
    fun `同一成员读写位置切换自有属性继承访问器和代理仍使用当前接收者`() = runTest {
        val result = script(
            """
            function change(target, next) {
              target.value = next;
              return target.value;
            }
            var a = { value: 0 };
            var b = Object.create({
              set value(n) {
                this.saved = n + 1;
              },
              get value() {
                return this.saved;
              }
            });
            var p = new Proxy(a, {
              set(target, key, n) {
                target[key] = n * 2;
                return true;
              },
              get(target, key) {
                return target[key] + 1;
              }
            });
            [change(a, 1), change(b, 2), change(p, 3), a.value, change(a, 4)].join();
            """.trimIndent(),
        )
        assertEquals("1,3,7,6,4", text(result))
    }

    @Test
    fun `复合赋值右侧重定义属性后按新描述符写回原对象`() = runTest {
        val result = script(
            """
            function add(target, right) {
              return target.value += right();
            }
            var obj = { value: 1 };
            add(obj, () => 2);
            var result = add(obj, () => {
              Object.defineProperty(obj, "value", {
                set(n) {
                  this.saved = n * 2;
                }
              });
              return 4;
            });
            result + ":" + obj.saved;
            """.trimIndent(),
        )
        assertEquals("7:14", text(result))
    }

    @Test
    fun `计算成员反复调用时每次转换键并保留方法的 this`() = runTest {
        val result = script(
            """
            var count = 0;
            var key = {
              toString() {
                count++;
                return count === 1 ? "a" : "b";
              }
            };
            function call(target) {
              return target[key]();
            }
            var obj = {
              x: 5,
              a() {
                return this.x;
              },
              b() {
                return this.x + 1;
              }
            };
            [call(obj), call(obj), count].join();
            """.trimIndent(),
        )
        assertEquals("5,6,2", text(result))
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
