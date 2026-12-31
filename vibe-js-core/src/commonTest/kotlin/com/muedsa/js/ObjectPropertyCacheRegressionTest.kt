package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSObject
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import com.muedsa.js.runtime.value.PropertyDescriptor
import com.muedsa.js.runtime.value.PropertyKey
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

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
    fun `空对象读取与移除缺失属性后首次写入使用独立描述符`() = runTest {
        val left = JSObject()
        val right = JSObject()
        val key = PropertyKey.Str("value")
        val first = JSNumber.of(1.0)
        val second = JSNumber.of(2.0)
        assertNull(left.getOwnProperty(key))
        assertNull(left.getOwnDataValue(key))
        assertFalse(left.hasOwnProperty(key))
        assertTrue(left.deleteOwnProperty(key))
        left.removeOwnPropertyIgnoringAttributes(key)
        assertTrue(left.ownPropertyKeys().isEmpty())
        assertTrue(left.enumerableOwnPropertyKeys().isEmpty())

        left.setOwnDataValue(key, first)
        val original = left.getOwnProperty(key)
        assertSame(first, left.getOwnDataValue(key))
        assertEquals(listOf<PropertyKey>(key), left.enumerableOwnPropertyKeys())
        assertFalse(right.hasOwnProperty(key))
        left.setOwnDataValue(key, second)
        assertSame(original, left.getOwnProperty(key))
        assertSame(second, left.getOwnDataValue(key))
        right.defineDataProperty(key, first, configurable = false)
        assertFalse(right.deleteOwnProperty(key))
        right.removeOwnPropertyIgnoringAttributes(key)
        assertTrue(right.ownPropertyKeys().isEmpty())
        assertSame(second, left.getOwnDataValue(key))
        right.preventExtensions()
        assertFalse(right.defineOwnProperty(key, PropertyDescriptor.data(first)))
    }

    @Test
    fun `首次添加整数名字符串和符号后删除重建仍保留枚举顺序`() = runTest {
        val result = script(
            """
            const key = Symbol("s");
            const obj = Object.create(null);
            const empty = Reflect.ownKeys(obj);
            obj[key] = 1;
            obj.b = 2;
            obj[9] = 3;
            obj.a = 4;
            obj[2] = 5;
            delete obj.b;
            obj.b = 6;
            const keys = Reflect.ownKeys(obj);
            const names = Object.keys(obj).join(",");
            for (const name of keys) {
              delete obj[name];
            }
            const cleared = Reflect.ownKeys(obj).length;
            obj[key] = 7;
            [empty.length, keys.length, keys[4] === key, names, cleared, obj[key]].join("|");
            """.trimIndent(),
        )
        assertEquals("0|5|true|2,9,a,b|0|7", text(result))
    }

    @Test
    fun `空接收者在继承访问器代理及自有数据间切换不复用失效描述符`() = runTest {
        val result = script(
            """
            function change(obj, value) {
              obj.x = value;
              return obj.x;
            }
            const proto = {
              set x(v) {
                this.saved = v * 2;
              },
              get x() {
                return this.saved;
              }
            };
            const obj = Object.create(proto);
            let traps = 0;
            const proxy = new Proxy({}, {
              defineProperty(target, key, desc) {
                traps++;
                return Reflect.defineProperty(target, key, desc);
              }
            });
            const values = [change(obj, 2), change(proxy, 3)];
            Object.defineProperty(obj, "x", { value: 0, writable: true, configurable: true });
            values.push(change(obj, 5));
            delete obj.x;
            values.push(change(obj, 7), traps, Object.hasOwn(obj, "x"));
            values.join(",");
            """.trimIndent(),
        )
        assertEquals("4,3,5,14,1,false", text(result))
    }

    @Test
    fun `空表拒绝给冻结对象添加属性且数组首次命名属性不改变索引`() = runTest {
        val result = script(
            """
            const frozen = Object.freeze({});
            const array = [1, , 3];
            const before = Reflect.ownKeys(array).join(",");
            array.label = "ok";
            const during = Reflect.ownKeys(array).join(",");
            delete array.label;
            Object.preventExtensions(array);
            const added = Reflect.defineProperty(frozen, "x", { value: 1 });
            const named = Reflect.set(array, "x", 2);
            [added, Object.isFrozen(frozen), before, during, named, 1 in array, array.length, array[2]].join("|");
            """.trimIndent(),
        )
        assertEquals("false|true|0,2,length|0,2,length,label|false|false|3|3", text(result))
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
