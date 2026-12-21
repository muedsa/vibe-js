package com.muedsa.js

import com.muedsa.js.runtime.exception.JSException
import com.muedsa.js.runtime.value.JSArrayBuffer
import com.muedsa.js.runtime.value.JSDataView
import com.muedsa.js.runtime.value.JSError
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ArrayBufferResizableTest {

    @Test
    fun `大上限缓冲区按需分配且大幅缩容和分离后释放多余存储`() {
        val buffer = JSArrayBuffer(null, 1024, maxByteLength = 8 * 1024 * 1024, isResizable = true)
        assertEquals(1024, buffer.storageCapacity)
        buffer.resize(1025)
        val grown = buffer.storageCapacity
        assertTrue(grown in 1026 until buffer.maxByteLength)
        buffer.resize(1026)
        assertEquals(grown, buffer.storageCapacity)
        buffer.resize(1)
        assertEquals(1, buffer.storageCapacity)
        buffer.detach()
        buffer.detach()
        assertEquals(0, buffer.storageCapacity)
        assertFailsWith<IllegalStateException> { buffer.resize(1024) }
    }

    @Test
    fun `接近上限的连续扩容复用存储且只清零被舍弃过的区间`() {
        val buffer = JSArrayBuffer(null, 16384, maxByteLength = 131072, isResizable = true)
        assertEquals(16384, buffer.storageCapacity)
        buffer.resize(32768)
        assertEquals(131072, buffer.storageCapacity)
        buffer.resize(32767)
        buffer.resize(32768)
        buffer.resize(98304) { error("未暴露过的预留区无需再次清零或复制") }
        buffer.writeBytes(98303, byteArrayOf(42))
        buffer.resize(65536)
        buffer.resize(81920)
        buffer.resize(49152)
        buffer.resize(131072)
        assertContentEquals(byteArrayOf(0, 0), buffer.copyBytes(98303, 2))
    }

    @Test
    fun `大上限在首次增长到四分之一时仍限制额外预留`() {
        val buffer = JSArrayBuffer(null, 0, maxByteLength = 8 * 1024 * 1024, isResizable = true)
        buffer.resize(2 * 1024 * 1024)
        assertEquals(2 * 1024 * 1024, buffer.storageCapacity)
    }

    @Test
    fun `转移长度已转换但超过存储上限时仍先复检源是否已分离`() = runTest {
        val result = TestRuntime().evalString(
            """
            const source = new ArrayBuffer(4);
            let errorName;
            try {
              source.transferToFixedLength({
                valueOf() {
                  source.transfer();
                  return 2147483648;
                }
              });
            } catch (error) {
              errorName = error.name;
            }
            errorName;
            """.trimIndent(),
        )
        assertEquals("TypeError", result)
    }

    @Test
    fun `从空缓冲区增长时容量计算不受超大上限影响`() {
        val buffer = JSArrayBuffer(null, 0, maxByteLength = Int.MAX_VALUE, isResizable = true)
        buffer.resize(3)
        buffer.writeBytes(0, byteArrayOf(1, 2, 3))
        buffer.resize(4)
        assertContentEquals(byteArrayOf(1, 2, 3, 0), buffer.copyBytes(0, 4))
        buffer.resize(0)
        assertEquals(0, buffer.storageCapacity)
    }

    @Test
    fun `转移长度转换中分离源时只允许第一次转移成功`() = runTest {
        val runtime = TestRuntime()
        val result = runtime.evalString(
            """
            const source = new ArrayBuffer(4);
            const old = new Uint8Array(source);
            old[0] = 42;
            let moved;
            let errorName;
            try {
              source.transfer({
                valueOf() {
                  moved = source.transferToFixedLength();
                  return 4;
                }
              });
            } catch (error) {
              errorName = error.name;
            }
            [errorName, source.detached, old.length, new Uint8Array(moved)[0]].join(":");
            """.trimIndent(),
        )
        assertEquals("TypeError:true:0:42", result)
    }

    @Test
    fun `扩缩容保留前缀并给跟踪视图和恢复的固定视图提供零字节`() = runTest {
        val runtime = TestRuntime()
        val result = runtime.evalString(
            """
            const buffer = new ArrayBuffer(8, { maxByteLength: 131072 });
            const bytes = new Uint8Array(buffer);
            const fixed = new Uint8Array(buffer, 4, 4);
            const view = new DataView(buffer);
            bytes[0] = 42;
            bytes[6] = 99;
            buffer.resize(5);
            const outOfBounds = fixed.length;
            buffer.resize(9);
            const restored = fixed[2];
            bytes[8] = 77;
            buffer.resize(8);
            buffer.resize(10);
            const inPlace = bytes[8];
            buffer.resize(131072);
            view.setUint8(65536, 88);
            buffer.resize(1);
            buffer.resize(65537);
            const grown = [bytes[0], bytes[6], view.getUint8(65536), view.byteLength];
            buffer.resize(0);
            buffer.resize(8);
            [outOfBounds, restored, inPlace, grown, fixed.length, bytes[0]].join(":");
            """.trimIndent(),
        )
        assertEquals("0:0:0:42,0,0,65537:4:0", result)
    }

    @Test
    fun `同长度转移保留可调整上限且旧视图无法再访问数据`() = runTest {
        val runtime = TestRuntime()
        val result = runtime.evalString(
            """
            const source = new ArrayBuffer(8, { maxByteLength: 32 });
            const old = new Uint8Array(source);
            const data = new DataView(source);
            old[0] = 42;
            old[7] = 90;
            source.resize(5);
            const moved = source.transfer();
            old[0] = 1;
            let errorName;
            try {
              data.setUint8(0, 1);
            } catch (error) {
              errorName = error.name;
            }
            moved.resize(8);
            const live = new Uint8Array(moved);
            const info = [moved.resizable, moved.maxByteLength, live[0], live[7]];
            const fixed = moved.transferToFixedLength();
            const immutable = fixed.transferToImmutable();
            const last = new Uint8Array(immutable);
            const state = [source.detached, old.length, errorName, info, moved.detached, live.length];
            state.concat(fixed.resizable, fixed.detached, immutable.immutable, last[0]).join(":");
            """.trimIndent(),
        )
        assertEquals("true:0:TypeError:true,32,42,0:true:0:false:true:true:42", result)
    }

    @Test
    fun `转移长度转换后按最新长度复制且超出上限时源缓冲区保持可用`() = runTest {
        val runtime = TestRuntime()
        val result = runtime.evalString(
            """
            const source = new ArrayBuffer(8, { maxByteLength: 16 });
            const bytes = new Uint8Array(source);
            bytes.fill(42);
            let errorName;
            try {
              source.transfer(17);
            } catch (error) {
              errorName = error.name;
            }
            const kept = bytes[7];
            const moved = source.transfer({
              valueOf() {
                source.resize(3);
                return 8;
              }
            });
            const target = new Uint8Array(moved);
            [errorName, kept, moved.maxByteLength, target[2], target[3], target[7]].join(":");
            """.trimIndent(),
        )
        assertEquals("RangeError:42:16:42:0:0", result)
    }

    @Test
    fun `resizable ArrayBuffer 构造与 resize`() = runTest {
        val runtime = TestRuntime()
        runtime.eval(
            """
            var buffer = new ArrayBuffer(4, { maxByteLength: 8 });
            var view = new Uint8Array(buffer);
            view[0] = 1;
            buffer.resize(8);
            var grewLength = new Uint8Array(buffer).length;
            var grewZero = new Uint8Array(buffer)[4];
            buffer.resize(2);
            var shrunk = new Uint8Array(buffer);
            """.trimIndent()
        )
        assertTrue(runtime.evalBoolean("buffer.resizable"))
        assertEquals(2.0, runtime.evalNumber("buffer.byteLength"))
        assertEquals(8.0, runtime.evalNumber("buffer.maxByteLength"))
        assertEquals(1.0, runtime.evalNumber("shrunk[0]"))
        assertEquals(8.0, runtime.evalNumber("grewLength"))
        assertEquals(0.0, runtime.evalNumber("grewZero"))
    }

    @Test
    fun `固定长度 ArrayBuffer 拒绝 resize`() = runTest {
        val runtime = TestRuntime()
        val error = assertFailsWith<JSException> {
            runtime.eval("new ArrayBuffer(4).resize(2);")
        }
        assertEquals("TypeError", (error.value as JSError).errorName)
    }

    @Test
    fun `JSDataView 宿主构造拒绝越界窗口`() {
        val buffer = JSArrayBuffer(null, 8)
        assertFailsWith<IllegalArgumentException> {
            JSDataView(null, buffer, 0, 9)
        }
        assertFailsWith<IllegalArgumentException> {
            JSDataView(null, buffer, -1, 1)
        }
        JSDataView(null, buffer, 8, 0)
    }

    @Test
    fun `JSArrayBuffer 宿主构造与 resize 不变量`() {
        assertFailsWith<IllegalArgumentException> {
            JSArrayBuffer(null, 4, maxByteLength = 3, isResizable = true)
        }
        assertFailsWith<IllegalArgumentException> {
            JSArrayBuffer(null, -1)
        }

        val fixed = JSArrayBuffer(null, 4)
        assertFailsWith<IllegalStateException> {
            fixed.resize(2)
        }

        val resizable = JSArrayBuffer(null, 4, maxByteLength = 8, isResizable = true)
        assertFailsWith<IllegalArgumentException> {
            resizable.resize(-1)
        }
        assertFailsWith<IllegalArgumentException> {
            resizable.resize(9)
        }
    }

    @Test
    fun `宿主批量读写保留偏移和长度且不会共享字节数组`() {
        val buffer = JSArrayBuffer(null, 4, maxByteLength = 8, isResizable = true)
        val source = byteArrayOf(1, 2, 3)
        buffer.writeBytes(1, source)
        source[0] = 99
        buffer.copyBytes(1, 3)[0] = 99
        assertContentEquals(byteArrayOf(0, 1, 2, 3), buffer.copyBytes(0, 4))

        buffer.resize(2)
        assertContentEquals(byteArrayOf(), buffer.copyBytes(2, 0))
        assertFailsWith<IndexOutOfBoundsException> { buffer.writeBytes(2, source) }
        assertFailsWith<IndexOutOfBoundsException> { buffer.copyBytes(Int.MAX_VALUE, 1) }
        assertFailsWith<IndexOutOfBoundsException> { buffer.copyBytes(0, -1) }

        buffer.markImmutable()
        assertContentEquals(byteArrayOf(0, 1), buffer.copyBytes(0, 2))
        assertFailsWith<IllegalStateException> { buffer.writeBytes(0, source) }

        val detached = JSArrayBuffer(null, 0)
        detached.detach()
        assertFailsWith<IllegalStateException> { detached.copyBytes(0, 0) }
        assertFailsWith<IllegalStateException> { detached.writeBytes(0, byteArrayOf()) }
    }
}
