package com.muedsa.js

import com.muedsa.js.ast.AssignmentExpr
import com.muedsa.js.ast.ExpressionStatement
import com.muedsa.js.ast.FunctionDeclaration
import com.muedsa.js.ast.Identifier
import com.muedsa.js.ast.ReturnStatement
import com.muedsa.js.ast.UpdateExpr
import com.muedsa.js.runtime.Binding
import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.Environment
import com.muedsa.js.runtime.value.JSValue
import com.muedsa.js.runtime.value.PropertyKey
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class IdentifierCacheTest {
    @Test
    fun `预解析程序的全局读写节点不保存运行时对象或描述符缓存`() = runTest {
        val engine = Engine()
        try {
            engine.run("this.payload = null;")
            engine.run("this.count = 0;")
            @Language("JavaScript")
            val source = """
                payload = new ArrayBuffer(1024);
                count++;
                payload;
                Math;
            """.trimIndent()
            val program = engine.parse(source)
            val nodes = program.body.map {
                val expr = assertIs<ExpressionStatement>(it).expression
                assertIs<Identifier>(
                    when (expr) {
                        is AssignmentExpr -> expr.target
                        is UpdateExpr -> expr.target
                        else -> expr
                    },
                )
            }
            // 包装对象也可能间接持有整张全局属性表。只允许新增由源码名字构造的字符串键。
            val fields = Identifier::class.java.declaredFields.filterNot { it.type.isPrimitive }
            fields.forEach { it.isAccessible = true }
            val initial = nodes.associateWith { node -> fields.associateWith { it.get(node) } }
            repeat(2) { engine.run(program) }
            engine.run("delete this.payload;")
            for ((node, values) in initial) {
                for ((field, original) in values) {
                    val value = field.get(node)
                    assertTrue(value === original || value == PropertyKey.Str(node.name), "${node.name} ${field.name}")
                }
            }
        } finally {
            engine.close()
        }
    }

    @Test
    fun `复用函数体的局部读写节点不直接引用调用环境绑定或值`() = runTest {
        val engine = Engine()
        try {
            @Language("JavaScript")
            val source = """
                function local(count, data) {
                  count++;
                  data = new ArrayBuffer(1024);
                  return data;
                }
                local(0);
            """.trimIndent()
            val program = engine.parse(source)
            repeat(2) { engine.run(program) }
            val statements = (program.body.first() as FunctionDeclaration).body.statements
            val nodes = listOf(
                ((statements[0] as ExpressionStatement).expression as UpdateExpr).target,
                ((statements[1] as ExpressionStatement).expression as AssignmentExpr).target,
                (statements[2] as ReturnStatement).value,
            )
            // 直接检查执行过的节点，避免依赖 JVM 何时回收弱引用。
            for (node in nodes) {
                check(node is Identifier)
                for (field in Identifier::class.java.declaredFields) {
                    field.isAccessible = true
                    val value = field.get(node)
                    assertFalse(value is Environment || value is Binding || value is JSValue, field.name)
                }
            }
        } finally {
            engine.close()
        }
    }
}
