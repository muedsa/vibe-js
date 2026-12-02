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
