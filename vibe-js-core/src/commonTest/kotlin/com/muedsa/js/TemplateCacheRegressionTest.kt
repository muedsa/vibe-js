package com.muedsa.js

import com.muedsa.js.ast.ExpressionStatement
import com.muedsa.js.ast.Program
import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.EngineLimits
import com.muedsa.js.runtime.exception.ResourceLimitException
import com.muedsa.js.runtime.exception.ResourceLimitKind
import com.muedsa.js.runtime.module.ExperimentalModuleApi
import com.muedsa.js.runtime.module.ModuleSource
import com.muedsa.js.runtime.value.JSArray
import com.muedsa.js.runtime.value.JSFunction
import com.muedsa.js.runtime.value.JSValue
import com.muedsa.js.runtime.value.PropertyKey
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class TemplateCacheRegressionTest {

    private suspend fun Engine.raw(template: JSValue): JSArray {
        assertTrue(assertIs<JSArray>(template).frozen)
        val raw = assertIs<JSArray>(interpreter.getV(template, PropertyKey.Str("raw")))
        assertTrue(raw.frozen)
        return raw
    }

    @Test
    fun `交替执行共享程序时同一站点在各引擎内分别复用冻结数组`() = runTest {
        val a = Engine()
        val b = Engine()
        try {
            val shared = a.parse("tag`x`")
            a.run("function tag(s) { return s; }")
            b.run("function tag(s) { return s; }")
            val first = a.run(shared)
            // 两个引擎中相同站点的登记顺序不同，不能只凭数组下标命中。
            val other = b.run(b.parse("tag`x`"))
            val second = b.run(shared)
            assertNotSame(first, second)
            assertNotSame(other, second)
            assertNotSame(a.raw(first), b.raw(second))
            repeat(3) {
                assertSame(first, a.run(shared))
                assertSame(second, b.run(shared))
            }
        } finally {
            a.close()
            b.close()
        }
    }

    @Test
    fun `宿主提取内部函数体在另一引擎求值时不会共用冻结数组或覆盖原站点`() = runTest {
        val a = Engine()
        val b = Engine()
        try {
            a.run("function tag(s) { return s; }")
            b.run("function tag(s) { return s; }")
            val reader = assertIs<JSFunction>(a.run("globalThis.read = () => tag`x`;"))
            val node = checkNotNull(reader.expressionBody)
            val extracted = Program(
                body = listOf(ExpressionStatement(node, node.range)),
                strict = false,
                varDeclarations = emptyList(),
                functionDeclarations = emptyList(),
                range = node.range,
            )
            // 先由外部引擎求值，不能由第一次执行的引擎抢占原函数的站点。
            val foreign = b.run(extracted)
            val local = a.run("read()")
            assertNotSame(local, foreign)
            assertSame(a.intrinsics.arrayPrototype, a.raw(local).prototype)
            assertSame(b.intrinsics.arrayPrototype, b.raw(foreign).prototype)
            assertSame(local, a.run("read()"))
            assertSame(foreign, b.run(extracted))
            assertTrue(a.intrinsics.templateCache.isEmpty())
            assertNotSame<Any>(node, b.intrinsics.templateCache.single().first)
        } finally {
            a.close()
            b.close()
        }
    }

    @Test
    fun `临时源码与动态解析不在引擎列表中累积且逃逸闭包保留站点身份`() = runTest {
        val e = Engine(parseCacheSize = 2)
        try {
            @Language("JavaScript")
            val definitions = """
                function tag(s) {
                  return s;
                }
                var readers = [
                  () => tag`x`,
                  eval("() => tag`x`"),
                  (0, eval)("() => tag`x`"),
                  Function("return tag`x`;")
                ];
            """.trimIndent()
            e.run(definitions)
            val first = List(4) { e.run("readers[$it]()") }
            val raw = first.map { e.raw(it) }
            for (i in 1..3) assertNotSame(first[0], first[i])
            val indirect = e.parse("(0, eval)('tag`x`')")
            repeat(64) {
                assertNotSame(e.run("tag`x`"), e.run("tag`x`"))
                assertNotSame(e.run("eval('tag`x`')"), e.run(indirect))
                e.run("Function('return tag`x`;')()")
            }
            for (i in first.indices) {
                val next = e.run("readers[$i]()")
                assertSame(first[i], next)
                assertSame(raw[i], e.raw(next))
            }
            assertEquals(0, e.intrinsics.templateCache.size)
        } finally {
            e.close()
        }
    }

    @Test
    fun `嵌套模板与构造器标签在生成器恢复后仍复用各自的站点`() = runTest {
        val e = Engine()
        try {
            @Language("JavaScript")
            val source = $$"""
                function tag(s) {
                  return s;
                }
                function make(s) {
                  return function () {
                    return s;
                  };
                }
                function* read() {
                  for (let i = 0; i < 2; i++) {
                    yield tag`outer${tag`x`}`;
                    yield new make`x`;
                  }
                }
                var it = read();
            """.trimIndent()
            e.run(source)
            val outer = e.run("it.next().value")
            val constructed = e.run("it.next().value")
            assertNotSame(outer, constructed)
            assertSame(outer, e.run("it.next().value"))
            assertSame(constructed, e.run("it.next().value"))
            assertEquals(0, e.intrinsics.templateCache.size)
        } finally {
            e.close()
        }
    }

    @OptIn(ExperimentalModuleApi::class)
    @Test
    fun `模块图之间不共享模板且模块函数可跨脚本继续调用`() = runTest {
        val e = Engine()
        try {
            @Language("JavaScript")
            val body = """
                function tag(s) {
                  return s;
                }
                globalThis.read = () => tag`m`;
            """.trimIndent()
            val module = ModuleSource("entry", body)
            e.runModule(module)
            val first = e.run("read()")
            e.run("var previous = read;")
            e.runModule(module)
            assertNotSame(first, e.run("read()"))
            assertSame(first, e.run("previous()"))
            assertEquals(0, e.intrinsics.templateCache.size)
        } finally {
            e.close()
        }
    }

    @Test
    fun `创建 raw 时超出对象预算不会发布半成品且下一次仍可完成初始化`() = runTest {
        val e = Engine(limits = EngineLimits(maxObjectCount = 2))
        try {
            e.run("function tag(s) { return s; }")
            e.run("var read = () => tag`x`;")
            val error = assertFailsWith<ResourceLimitException> { e.run("({}, read())") }
            assertEquals(ResourceLimitKind.OBJECT_COUNT, error.kind)
            val first = e.run("read()")
            e.raw(first)
            assertSame(first, e.run("({}, {}, read())"))
        } finally {
            e.close()
        }
    }
}
