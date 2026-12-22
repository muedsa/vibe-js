package com.muedsa.js

import com.muedsa.js.ast.AssignmentExpr
import com.muedsa.js.ast.CallExpr
import com.muedsa.js.ast.ExpressionStatement
import com.muedsa.js.ast.FunctionDeclaration
import com.muedsa.js.ast.MemberExpr
import com.muedsa.js.ast.ReturnStatement
import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSArrayBuffer
import com.muedsa.js.runtime.value.PropertyKey
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MemberCacheTest {
    @Test
    fun `复用函数的读写和方法调用节点不保留上次访问的对象或描述符`() = runTest {
        val engine = Engine()
        try {
            @Language("JavaScript")
            val source = """
                function access(target, data) {
                  target.data = data;
                  target.data;
                  return target.read();
                }
                access({
                  data: null,
                  read() {
                    return this.data;
                  }
                }, new ArrayBuffer(1024));
            """.trimIndent()
            val program = engine.parse(source)
            val statements = (program.body.first() as FunctionDeclaration).body.statements
            val nodes = listOf(
                ((statements[0] as ExpressionStatement).expression as AssignmentExpr).target,
                (statements[1] as ExpressionStatement).expression,
                ((statements[2] as ReturnStatement).value as CallExpr).callee,
            ).map { assertIs<MemberExpr>(it) }
            // 对比解析后和执行后的引用，既能发现指向对象的包装缓存，也不依赖 GC 时机。
            val fields = MemberExpr::class.java.declaredFields.filterNot { it.type.isPrimitive }
            fields.forEach { it.isAccessible = true }
            val initial = nodes.associateWith { node -> fields.associateWith { it.get(node) } }
            repeat(2) { assertIs<JSArrayBuffer>(engine.run(program)) }
            for ((node, values) in initial) {
                for ((field, original) in values) {
                    val value = field.get(node)
                    assertTrue(value === original || value is PropertyKey.Str, "${node.range} ${field.name}")
                }
            }
        } finally {
            engine.close()
        }
    }
}
