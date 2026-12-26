package com.muedsa.js

import com.muedsa.js.builtins.JsonParser
import com.muedsa.js.runtime.value.JSObject
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * JSON 选项、Array 新增方法与 Symbol.toPrimitive 回归。
 */
class PhaseBJsonTest {

    @Test
    fun `JSON stringify space`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            "{\n  \"a\": 1\n}",
            runtime.evalString("JSON.stringify({ a: 1 }, null, 2)")
        )
        assertEquals(
            "[1,2]",
            runtime.evalString("JSON.stringify([1, 2], null, 0)")
        )
    }

    @Test
    fun `JSON stringify replacer 数组与函数`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            "{\"a\":1}",
            runtime.evalString("JSON.stringify({ a: 1, b: 2 }, ['a'])")
        )
        assertEquals(
            "{\"a\":2}",
            runtime.evalString(
                "JSON.stringify({ a: 1 }, function (k, v) { return typeof v === 'number' ? v * 2 : v; })"
            )
        )
    }

    @Test
    fun `JSON stringify toJSON`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            "{\"b\":2}",
            runtime.evalString(
                "JSON.stringify({ a: 1, toJSON: function () { return { b: 2 }; } })"
            )
        )
    }

    @Test
    fun `JSON parse reviver`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            2.0,
            runtime.evalNumber(
                "JSON.parse('{\"a\":1}', function (k, v) { return typeof v === 'number' ? v + 1 : v; }).a"
            )
        )
        assertEquals(
            "1,2",
            runtime.evalString(
                "JSON.parse('[1,2]', function (k, v) { return typeof v === 'number' ? v : v; }).join(',')"
            )
        )
    }

    @Test
    fun `JSON parse 可调用代理收到去掉外围空白的根值原文`() = runTest {
        val runtime = TestRuntime()
        try {
            val result = runtime.evalString(
                """
                const read = new Proxy(function (key, value, context) {
                  return [key, value, context.source].join("|");
                }, {});
                const number = JSON.parse('  1.20e+2  ', read);
                const text = JSON.parse('  "\\u0041"  ', read);
                [number, text].join("/");
                """.trimIndent(),
            )
            assertEquals("|120|1.20e+2/|A|\"\\u0041\"", result)
        } finally {
            runtime.engine.close()
        }
    }

    @Test
    fun `JSON parse 按遍历顺序提供最后一次键值的原文且不暴露已改写属性的原文`() = runTest {
        val runtime = TestRuntime()
        try {
            val result = runtime.evalString(
                """
                const seen = [];
                JSON.parse('{"n":0,"items":[true,"ok"],"n":2.00,"later":3}', function (key, value, context) {
                  if (key === "n") {
                    this.later = 4;
                  }
                  seen.push(key + "=" + (Object.hasOwn(context, "source") ? context.source : "-"));
                  return value;
                });
                seen.join("|");
                """.trimIndent(),
            )
            assertEquals("n=2.00|0=true|1=\"ok\"|items=-|later=-|=-", result)
        } finally {
            runtime.engine.close()
        }
    }

    @Test
    fun `JSON parse 忽略不可调用的代理且无效输入不会执行回调`() = runTest {
        val runtime = TestRuntime()
        try {
            val result = runtime.evalString(
                """
                const ignored = new Proxy({}, {
                  get() {
                    throw new Error("unexpected access");
                  }
                });
                const plain = JSON.parse('{"n":[1,true,null]}', ignored);
                let calls = 0;
                let errorName;
                try {
                  JSON.parse('[1,2,]', function () {
                    calls++;
                  });
                } catch (error) {
                  errorName = error.name;
                }
                [JSON.stringify(plain), calls, errorName].join("|");
                """.trimIndent(),
            )
            assertEquals("""{"n":[1,true,null]}|0|SyntaxError""", result)
        } finally {
            runtime.engine.close()
        }
    }

    @Test
    fun `JSON 解析器默认不为根值和容器元素保存原文`() = runTest {
        val number = JsonParser("1.00", null, null)
        number.parse()
        assertNull(number.rootLiteral)

        val array = JsonParser("[true]", null, null)
        assertNull(array.sourceOf(array.parse() as JSObject, "0"))
        val obj = JsonParser("{\"n\":1.0}", null, null)
        assertNull(obj.sourceOf(obj.parse() as JSObject, "n"))
    }

    @Test
    fun `Array fill 与 copyWithin`() = runTest {
        val runtime = TestRuntime()
        assertEquals("0,0,0", runtime.evalString("[1, 2, 3].fill(0).join(',')"))
        assertEquals("1,0,0,4", runtime.evalString("[1, 2, 3, 4].fill(0, 1, 3).join(',')"))
        assertEquals("3,4,3,4", runtime.evalString("[1, 2, 3, 4].copyWithin(0, 2).join(',')"))
    }

    @Test
    fun `Symbol toPrimitive`() = runTest {
        val runtime = TestRuntime()
        assertEquals(
            "s",
            runtime.evalString(
                "var o = {}; o[Symbol.toPrimitive] = function (hint) { return hint === 'string' ? 's' : 1; }; String(o)"
            )
        )
        assertEquals(
            1.0,
            runtime.evalNumber(
                "var o = {}; o[Symbol.toPrimitive] = function (hint) { return hint === 'string' ? 's' : 1; }; +o"
            )
        )
    }
}
