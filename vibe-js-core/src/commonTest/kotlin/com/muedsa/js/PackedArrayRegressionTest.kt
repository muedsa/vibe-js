package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
