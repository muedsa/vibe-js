package com.muedsa.js

import com.muedsa.js.parser.ParseException
import com.muedsa.js.runtime.DefaultHostEnvironment
import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.EngineLimits
import com.muedsa.js.runtime.MonotonicClock
import com.muedsa.js.runtime.exception.ExecutionLimitException
import com.muedsa.js.runtime.exception.JSException
import com.muedsa.js.runtime.module.ExperimentalModuleApi
import com.muedsa.js.runtime.module.ModuleLinkException
import com.muedsa.js.runtime.module.ModuleProvider
import com.muedsa.js.runtime.module.ModuleRequest
import com.muedsa.js.runtime.module.ModuleSource
import com.muedsa.js.runtime.module.ModuleTimingCollector
import com.muedsa.js.runtime.module.ModuleTimingPhase
import kotlinx.coroutines.test.runTest
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ExperimentalModuleApi::class)
class ModuleTimingCollectorTest {

    private class Provider(
        private val sources: Map<String, ModuleSource>,
    ) : ModuleProvider {
        override suspend fun load(request: ModuleRequest): ModuleSource? =
            sources[request.specifier]
    }

    private fun source(
        id: String,
        @Language("JavaScript") code: String,
        sourceName: String = "$id.js",
    ) = ModuleSource(id = id, source = code, sourceName = sourceName)

    @Test
    fun `采集入口加载词法解析链接求值和微任务阶段`() = runTest {
        val entry = source(
            "main",
            """
            import { value } from "./sdk.js";
            export const result = value + 1;
            """.trimIndent(),
        )
        val sdk = source("sdk", "export const value = 1;")
        val provider = Provider(mapOf("./sdk.js" to sdk))
        val collector = ModuleTimingCollector()
        val engine = Engine()

        engine.runModule(entry, provider, collector)
        val timings = collector.snapshot()

        val load = timings.filter { it.phase == ModuleTimingPhase.LOAD_GRAPH }
        val lex = timings.filter { it.phase == ModuleTimingPhase.LEX }
        val parse = timings.filter { it.phase == ModuleTimingPhase.PARSE }
        val link = timings.filter { it.phase == ModuleTimingPhase.LINK }
        val evaluate = timings.filter { it.phase == ModuleTimingPhase.EVALUATE }
        val drain = timings.filter { it.phase == ModuleTimingPhase.DRAIN_MICROTASKS }

        assertEquals(1, load.size)
        assertEquals("main", load.single().moduleId)
        assertEquals("main.js", load.single().sourceName)
        assertEquals(entry.source.length, load.single().sourceLength)
        assertEquals(2, lex.size)
        assertEquals(2, parse.size)
        assertEquals(setOf("main", "sdk"), lex.mapNotNull { it.moduleId }.toSet())
        assertEquals(setOf("main", "sdk"), parse.mapNotNull { it.moduleId }.toSet())
        assertTrue(lex.all { it.sourceLength != null && it.elapsedMs >= 0.0 })
        assertTrue(parse.all { it.sourceLength != null && it.elapsedMs >= 0.0 })
        assertEquals(1, link.size)
        assertEquals(1, evaluate.size)
        assertEquals(1, drain.size)
        assertTrue(timings.all { it.elapsedMs >= 0.0 })
    }

    @Test
    fun `未传入采集器时不读取单调时钟`() = runTest {
        var reads = 0
        val clock = MonotonicClock {
            reads++
            reads.toDouble()
        }
        val engine = Engine(host = DefaultHostEnvironment(monotonicClock = clock))
        reads = 0

        engine.runModule(source("plain", "export const value = 1;"))

        assertEquals(0, reads)
    }

    @Test
    fun `语法错误仍记录加载词法与解析阶段`() = runTest {
        val collector = ModuleTimingCollector()
        val engine = Engine()
        val invalid = source("invalid", "export const = 1;")

        assertFailsWith<ParseException> {
            engine.runModule(invalid, Provider(emptyMap()), collector)
        }
        val phases = collector.snapshot().map { it.phase }
        assertTrue(ModuleTimingPhase.LOAD_GRAPH in phases)
        assertTrue(ModuleTimingPhase.LEX in phases)
        assertTrue(ModuleTimingPhase.PARSE in phases)
        assertTrue(ModuleTimingPhase.LINK !in phases)
    }

    @Test
    fun `求值抛错仍记录求值与微任务阶段`() = runTest {
        val collector = ModuleTimingCollector()
        val engine = Engine()
        val throwing = source("throwing", "export const value = 1; throw new Error(\"boom\");")

        assertFailsWith<JSException> {
            engine.runModule(throwing, Provider(emptyMap()), collector)
        }
        val phases = collector.snapshot().map { it.phase }
        assertTrue(ModuleTimingPhase.LINK in phases)
        assertTrue(ModuleTimingPhase.EVALUATE in phases)
        assertTrue(ModuleTimingPhase.DRAIN_MICROTASKS in phases)
    }

    @Test
    fun `链接失败仍记录链接阶段`() = runTest {
        val collector = ModuleTimingCollector()
        val engine = Engine()
        val entry = source(
            "link-error",
            """
            import { missing } from "./sdk.js";
            export { missing };
            """.trimIndent(),
        )

        assertFailsWith<ModuleLinkException> {
            engine.runModule(
                entry,
                Provider(mapOf("./sdk.js" to source("sdk", "export const value = 1;"))),
                collector,
            )
        }
        val phases = collector.snapshot().map { it.phase }
        assertTrue(ModuleTimingPhase.LOAD_GRAPH in phases)
        assertTrue(ModuleTimingPhase.LEX in phases)
        assertTrue(ModuleTimingPhase.PARSE in phases)
        assertTrue(ModuleTimingPhase.LINK in phases)
        assertTrue(ModuleTimingPhase.EVALUATE !in phases)
    }

    @Test
    fun `执行超限仍记录求值阶段`() = runTest {
        val collector = ModuleTimingCollector()
        val engine = Engine(limits = EngineLimits(maxSteps = 50))

        assertFailsWith<ExecutionLimitException> {
            engine.runModule(source("limit", "while (true) {}"), Provider(emptyMap()), collector)
        }
        val phases = collector.snapshot().map { it.phase }
        assertTrue(ModuleTimingPhase.EVALUATE in phases)
        assertTrue(ModuleTimingPhase.DRAIN_MICROTASKS !in phases)
    }
}
