package com.muedsa.js

import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSString
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals

class ScopeSlotRegressionTest {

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
    fun `闭包多次调用读取同一槽位`() = runTest {
        val result = script(
            """
            function makeCounter() {
              var value = 0;
              return function () {
                value = value + 1;
                return value;
              };
            }
            const counter = makeCounter();
            [counter(), counter(), counter()].join(":");
            """.trimIndent(),
        )
        assertEquals("1:2:3", text(result))
    }

    @Test
    fun `每轮 let 环境产生独立捕获`() = runTest {
        val result = script(
            """
            const getters = [];
            for (let index = 0; index < 3; index++) {
              getters.push(function () {
                return index;
              });
            }
            getters.map(function (getter) {
              return getter();
            }).join(":");
            """.trimIndent(),
        )
        assertEquals("0:1:2", text(result))
    }

    @Test
    fun `块级 let 正确遮蔽外层变量`() = runTest {
        val result = script(
            """
            let value = 1;
            {
              let value = 2;
              value = value + 1;
            }
            value;
            """.trimIndent(),
        )
        assertEquals(1.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `TDZ 错误不被槽位缓存绕过`() = runTest {
        val result = script(
            """
            let name = "none";
            try {
              value;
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
    fun `with 对象环境不被槽位缓存绕过`() = runTest {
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
    fun `with 对象后续新增属性时不被槽位缓存绕过`() = runTest {
        val result = script(
            """
            var value = 1;
            var scope = {};
            function readValue() {
              with (scope) {
                return value;
              }
            }
            function writeValue() {
              with (scope) {
                value = 2;
              }
            }
            readValue();
            writeValue();
            scope.value = 10;
            readValue();
            writeValue();
            value + ":" + scope.value;
            """.trimIndent(),
        )
        assertEquals("2:2", text(result))
    }

    @Test
    fun `简单函数调用快路径保持参数结果`() = runTest {
        val result = script(
            """
            function add(left, right) {
              return left + right;
            }
            add(2, 3);
            """.trimIndent(),
        )
        assertEquals(5.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `引用 arguments 的函数不能跳过 arguments 绑定`() = runTest {
        val result = script(
            """
            function first(value) {
              return arguments[0] + value;
            }
            first(4);
            """.trimIndent(),
        )
        assertEquals(8.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `嵌套箭头引用 arguments 会标记外层函数`() = runTest {
        val result = script(
            """
            function readOuter() {
              return (() => arguments[0])();
            }
            readOuter(7);
            """.trimIndent(),
        )
        assertEquals(7.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `模板表达式中的 arguments 会标记外层函数`() = runTest {
        val result = script(
            $$"""
            function templateArguments() {
              return `${arguments[0]}`;
            }
            templateArguments("ok");
            """.trimIndent(),
        )
        assertEquals("ok", text(result))
    }

    @Test
    fun `直接 eval 的函数仍使用完整声明实例化`() = runTest {
        val result = script(
            """
            function mutate(value) {
              eval("value = value + 1");
              return value;
            }
            mutate(4);
            """.trimIndent(),
        )
        assertEquals(5.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }

    @Test
    fun `eval 修改已有 var 绑定后可被再次读取`() = runTest {
        val result = script(
            """
            function readAfterEval() {
              var value = 1;
              eval("value = 2");
              return value;
            }
            readAfterEval();
            """.trimIndent(),
        )
        assertEquals(2.0, (result as com.muedsa.js.runtime.value.JSNumber).value)
    }
}
