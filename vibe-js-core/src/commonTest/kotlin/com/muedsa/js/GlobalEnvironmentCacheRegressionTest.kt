package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import com.muedsa.js.runtime.value.PropertyKey
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals

class GlobalEnvironmentCacheRegressionTest {

    @Test
    fun `同哈希的全局名在右侧读写和属性替换后仍分别解析`() = runTest {
        val engine = Engine()
        try {
            // Aa 与 BB 的字符串哈希相同，右侧访问可能替换左侧命中的槽位。
            @Language("JavaScript")
            val setup = """
                this.Aa = 1;
                this.BB = 10;
            """.trimIndent()
            @Language("JavaScript")
            val source = """
                Aa += BB;
                BB++;
                Aa + ":" + BB;
            """.trimIndent()
            engine.run(setup)
            val program = engine.parse(source)
            assertEquals("11:11", text(engine.run(program)))
            assertEquals("22:12", text(engine.run(program)))
            val read = engine.parse("Aa;")
            assertEquals("22", text(engine.run(read)))
            val key = PropertyKey.Str("Aa")
            engine.globalObject.defineDataProperty(key, JSNumber(41.0))
            assertEquals("41", text(engine.run(read)))
            engine.globalObject.removeOwnPropertyIgnoringAttributes(key)
            engine.globalObject.setOwnDataValue(key, JSNumber(7.0))
            assertEquals("7", text(engine.run(read)))
            assertEquals("19:13", text(engine.run(program)))
        } finally {
            engine.close()
        }
    }

    @Test
    fun `同一预解析程序交替读写两个引擎并在新增词法绑定后正确遮蔽`() = runTest {
        val first = Engine()
        val second = Engine()
        try {
            @Language("JavaScript")
            val source = """
                value += 2;
                value++;
                value;
            """.trimIndent()
            val program = first.parse(source)
            first.run("this.value = 10;")
            second.run("this.value = 50;")
            assertEquals("13", text(first.run(program)))
            assertEquals("53", text(second.run(program)))
            assertEquals("16", text(first.run(program)))
            first.run("let value = 90;")
            assertEquals("93", text(first.run(program)))
            assertEquals("16", text(first.run("this.value;")))
            assertEquals("56", text(second.run(program)))
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun `复用同一赋值节点时按右侧重定义后的访问器写回并识别删除重建`() = runTest {
        val engine = Engine()
        try {
            @Language("JavaScript")
            val source = """
                value += change();
                value;
            """.trimIndent()
            val program = engine.parse(source)
            @Language("JavaScript")
            val setup = """
                this.value = 10;
                function change() {
                  return 2;
                }
            """.trimIndent()
            engine.run(setup)
            assertEquals("12", text(engine.run(program)))
            @Language("JavaScript")
            val replace = """
                change = function () {
                  Object.defineProperty(globalThis, "value", {
                    configurable: true,
                    get() {
                      return this.seen + 1;
                    },
                    set(next) {
                      this.seen = next;
                    }
                  });
                  return 5;
                };
            """.trimIndent()
            engine.run(replace)
            assertEquals("18", text(engine.run(program)))
            assertEquals("17", text(engine.run("this.seen;")))
            engine.run("delete this.value;")
            engine.run(setup)
            assertEquals("12", text(engine.run(program)))
        } finally {
            engine.close()
        }
    }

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
