package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSArray
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSUndefined
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PackedArrayRegressionTest {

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
    fun `密集数组读写和长度保持正确`() = runTest {
        val result = script(
            """
            const values = [1, 2, 3];
            values[1] = 9;
            values[5] = 6;
            [values[0], values[1], values[5], values.length, 4 in values].join(":");
            """.trimIndent(),
        )
        assertEquals("1:9:6:6:false", text(result))
    }

    @Test
    fun `删除元素产生空洞但保留 length`() = runTest {
        val result = script(
            """
            const values = [1, 2, 3];
            delete values[1];
            [0 in values, 1 in values, values.length, values[1]].join(":");
            """.trimIndent(),
        )
        assertEquals("true:false:3:", text(result))
    }

    @Test
    fun `undefined 元素不是空洞`() = runTest {
        val result = script(
            """
            const values = [];
            values[0] = undefined;
            [0 in values, values.length, Object.hasOwn(values, "0")].join(":");
            """.trimIndent(),
        )
        assertEquals("true:1:true", text(result))
    }

    @Test
    fun `访问器元素会从 packed 模式回退`() = runTest {
        val result = script(
            """
            const values = [1, 2];
            Object.defineProperty(values, "0", {
              get() {
                return 7;
              },
              configurable: true
            });
            values[0] = 9;
            [values[0], values[1]].join(":");
            """.trimIndent(),
        )
        assertEquals("7:2", text(result))
    }

    @Test
    fun `不可写元素和属性标志保持正确`() = runTest {
        val result = script(
            """
            const values = [1];
            Object.defineProperty(values, "0", { writable: false });
            values[0] = 9;
            const descriptor = Object.getOwnPropertyDescriptor(values, "0");
            [values[0], descriptor.writable, descriptor.enumerable, descriptor.configurable].join(":");
            """.trimIndent(),
        )
        assertEquals("1:false:true:true", text(result))
    }

    @Test
    fun `冻结和密封数组保持不可配置语义`() = runTest {
        val result = script(
            """
            const frozen = [1, 2];
            Object.freeze(frozen);
            frozen[0] = 9;
            const deletedFrozen = delete frozen[1];
            const sealed = [1, 2, 3];
            Object.seal(sealed);
            const deletedSealed = delete sealed[1];
            sealed.length = 1;
            [
              frozen[0],
              deletedFrozen,
              sealed[1],
              sealed.length,
              deletedSealed,
              Object.isFrozen(frozen),
              Object.isSealed(sealed)
            ].join(":");
            """.trimIndent(),
        )
        assertEquals("1:false:2:3:false:true:true", text(result))
    }

    @Test
    fun `超大索引回退到稀疏存储`() = runTest {
        val result = script(
            """
            const values = [];
            values[10000000] = 1;
            [values.length, values[10000000], 10000000 in values, values[9999999]].join(":");
            """.trimIndent(),
        )
        assertEquals("10000001:1:true:", text(result))
    }

    @Test
    fun `非索引属性顺序在数组索引之后`() = runTest {
        val result = script(
            """
            const values = [1];
            values.x = 2;
            Object.keys(values).join(",");
            """.trimIndent(),
        )
        assertEquals("0,x", text(result))
    }

    @Test
    fun `收缩长度删除 packed 尾部元素`() = runTest {
        val result = script(
            """
            const values = [1, 2, 3, 4];
            values.length = 2;
            [values.length, values[0], values[1], 2 in values].join(":");
            """.trimIndent(),
        )
        assertEquals("2:1:2:false", text(result))
    }

    @Test
    fun `连续区与乱序远端索引共同枚举且空洞不等于 undefined`() = runTest {
        val result = script(
            """
            const a = [1, , 3];
            a.label = "ok";
            a[65535] = undefined;
            a[8192] = 5;
            a[0] += 1;
            a[8192]++;
            const d = Object.getOwnPropertyDescriptor(a, "65535");
            [
              a.length, Object.getOwnPropertyNames(a).join(","), a[0], a[8192],
              1 in a, 65535 in a, d.value === undefined, d.writable, d.enumerable, d.configurable
            ].join(":");
            """.trimIndent(),
        )
        assertEquals("65536:0,2,8192,65535,length,label:2:6:false:true:true:true:true:true", text(result))
    }

    @Test
    fun `连续写入跨过已有远端元素时保留值并支持删除及重建`() = runTest {
        val result = script(
            """
            const a = new Array(16384);
            a[4096] = 19;
            a[4098] = 23;
            for (let i = 0; i < 4096; i++) {
              a[i] = i;
            }
            a[4099] = 5;
            const before = a[4096] + a[4098];
            delete a[4096];
            const absent = !Object.hasOwn(a, 4096);
            a[4096] = 9;
            [before, absent, a[4096], 4097 in a, a[4098], a[4099], a.length, Object.keys(a).length].join(":");
            """.trimIndent(),
        )
        assertEquals("42:true:9:false:23:5:16384:4099", text(result))
    }

    @Test
    fun `远端元素改为访问器后仍保留前缀及其他索引并遵循接收者语义`() = runTest {
        val result = script(
            """
            const a = [10, 20];
            a[4096] = 1;
            a[8192] = 3;
            Object.defineProperty(a, "4096", {
              get() {
                return this[0] + this[1];
              },
              set(value) {
                this[0] = value;
              }
            });
            a[4096] = 22;
            [a[0], a[1], a[4096], a[8192], Object.keys(a).join(",")].join(":");
            """.trimIndent(),
        )
        assertEquals("22:20:42:3:0,1,4096,8192", text(result))
    }

    @Test
    fun `远端非可配置元素阻止收缩时只删除更高的元素并锁定长度`() = runTest {
        val result = script(
            """
            const a = [1, 2];
            a[8192] = 3;
            a[4096] = 4;
            Object.defineProperty(a, "4096", { configurable: false });
            const ok = Reflect.defineProperty(a, "length", { value: 0, writable: false });
            [
              ok, a.length, a[1], a[4096], 8192 in a, Reflect.set(a, 9000, 5),
              Object.getOwnPropertyDescriptor(a, "length").writable
            ].join(":");
            """.trimIndent(),
        )
        assertEquals("false:4097:2:4:false:false:false", text(result))
    }

    @Test
    fun `密封和冻结同时约束前缀与远端属性以及长度回退`() = runTest {
        val result = script(
            """
            const a = [3, 4];
            a[4096] = 10;
            a[8192] = 11;
            a.length = 10000;
            Object.seal(a);
            const shrunk = Reflect.set(a, "length", 1);
            const edited = Reflect.set(a, 4096, 20);
            const removed = Reflect.deleteProperty(a, 8192);
            Object.freeze(a);
            [
              shrunk, a.length, edited, removed, a[4096], Reflect.set(a, 0, 1),
              Reflect.set(a, 8192, 1), Object.isFrozen(a)
            ].join(":");
            """.trimIndent(),
        )
        assertEquals("false:8193:true:false:20:false:false:true", text(result))
    }

    @Test
    fun `禁止扩展时允许修改已有远端元素但拒绝填洞和追加`() = runTest {
        val result = script(
            """
            const a = [1];
            a[8192] = 2;
            Object.preventExtensions(a);
            const updated = Reflect.defineProperty(a, "8192", { value: 42 });
            [updated, a[8192], Reflect.set(a, 2, 3), Reflect.set(a, 9999, 4), a.length].join(":");
            """.trimIndent(),
        )
        assertEquals("true:42:false:false:8193", text(result))
    }

    @Test
    fun `远端空洞写入保留原型 setter 和代理 trap`() = runTest {
        val result = script(
            """
            const proto = [];
            Object.defineProperty(proto, "8192", {
              set(value) {
                this[0] = value;
              }
            });
            const a = [1];
            a[4096] = 5;
            Object.setPrototypeOf(a, proto);
            a[8192] = 42;
            const log = [];
            const proxy = new Proxy(a, {
              set(target, key, value) {
                log.push(key);
                return Reflect.set(target, key, value);
              }
            });
            proxy[4096] = 7;
            [a[0], a[4096], Object.hasOwn(a, 8192), a.length, log.join(",")].join(":");
            """.trimIndent(),
        )
        assertEquals("42:7:false:4097:4096", text(result))
    }

    @Test
    fun `宿主操作合并两段快照并在收缩删除和清空时保持一致`() = runTest {
        val first = JSNumber(1.0)
        val last = JSNumber(42.0)
        val a = JSArray(listOf(first, null, JSUndefined))
        assertTrue(a.setElement(JSArray.MAX_INDEX, last))
        assertTrue(a.setElement(4096, JSUndefined))
        assertEquals(JSArray.MAX_LENGTH, a.lengthLong)
        assertEquals(listOf(0L, 2L, 4096L, JSArray.MAX_INDEX), a.elementIndices())
        assertEquals(listOf(first, JSUndefined, JSUndefined, last), a.presentValues())
        a.removeElement(JSArray.MAX_INDEX)
        assertFalse(a.hasElement(JSArray.MAX_INDEX))
        a.setLength(2L)
        assertNull(a.getElement(4096))
        assertEquals(listOf(0L), a.elementIndices())
        assertTrue(a.setElement(8192, last))
        a.clearElements()
        assertEquals(8193L, a.lengthLong)
        assertTrue(a.elementIndices().isEmpty())
        assertTrue(a.presentValues().isEmpty())
    }

    @Test
    fun `空数组在百万边界只写一个元素时不补齐连续槽位`() = runTest {
        val a = script(
            """
            const a = [];
            a[999999] = 42;
            a;
            """.trimIndent(),
        ) as JSArray
        assertEquals(0, a.packedSlotCount)
        assertEquals(1_000_000L, a.lengthLong)
        assertEquals(listOf(999_999L), a.elementIndices())
        assertEquals(42.0, assertIs<JSNumber>(a.getElement(999_999)).value)
    }

    @Test
    fun `百万边界两侧的写入保留连续前缀且收缩后可继续追加`() = runTest {
        val a = script(
            """
            const a = [1, 2, 3];
            a[1000000] = 4;
            a[1000001] = 5;
            a[3] = 6;
            a;
            """.trimIndent(),
        ) as JSArray
        assertEquals(4, a.packedSlotCount)
        assertEquals(listOf(0L, 1L, 2L, 3L, 1_000_000L, 1_000_001L), a.elementIndices())
        assertTrue(a.defineLength(1_000_001L, writable = true))
        assertEquals(4.0, assertIs<JSNumber>(a.getElement(1_000_000)).value)
        assertFalse(a.hasElement(1_000_001))
        assertTrue(a.defineLength(2L, writable = true))
        assertTrue(a.setElement(2, JSUndefined))
        assertEquals(3, a.packedSlotCount)
        assertEquals(listOf(0L, 1L, 2L), a.elementIndices())
    }

    @Test
    fun `小空洞合并远端索引时迁回显式 undefined 和其他值`() = runTest {
        val a = JSArray()
        val four = JSNumber(4.0)
        val seven = JSNumber(7.0)
        val eight = JSNumber(8.0)
        assertTrue(a.setElement(65, JSUndefined))
        assertTrue(a.setElement(67, seven))
        assertEquals(0, a.packedSlotCount)
        assertTrue(a.setElement(64, four))
        assertEquals(65, a.packedSlotCount)
        assertTrue(a.setElement(68, eight))
        assertEquals(69, a.packedSlotCount)
        assertEquals(listOf(64L, 65L, 67L, 68L), a.elementIndices())
        assertEquals(listOf(four, JSUndefined, seven, eight), a.presentValues())
        assertTrue(a.defineLength(65L, writable = true))
        assertFalse(a.hasElement(65))
        assertFalse(a.hasElement(67))
    }

    @Test
    fun `逆序填满预设长度的数组时逐步收回远端元素`() = runTest {
        val a = script(
            """
            const a = new Array(4096);
            for (let i = 4095; i >= 0; i--) {
              a[i] = i;
            }
            a;
            """.trimIndent(),
        ) as JSArray
        assertEquals(4096, a.packedSlotCount)
        assertEquals((0L..4095L).toList(), a.elementIndices())
        a.presentValues().forEachIndexed { i, value ->
            assertEquals(i.toDouble(), assertIs<JSNumber>(value).value)
        }
    }

    @Test
    fun `尾部变密时限制每次写入迁移的槽位数且不改动空洞`() = runTest {
        val a = JSArray()
        a.setLength(2048L)
        for (i in 2047 downTo 1536) {
            val before = a.packedSlotCount
            assertTrue(a.setElement(i, JSUndefined))
            assertTrue(a.packedSlotCount - before in 0..64)
        }
        assertEquals(2048, a.packedSlotCount)
        assertEquals((1536L..2047L).toList(), a.elementIndices())
        assertFalse(a.hasElement(1535))
        assertTrue(a.hasElement(1536))
    }
}
