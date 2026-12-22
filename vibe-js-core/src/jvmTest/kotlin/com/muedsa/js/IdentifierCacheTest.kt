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
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertFalse

class IdentifierCacheTest {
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
