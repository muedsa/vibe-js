package benchmark

import com.muedsa.js.ast.Program
import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNumber
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Measurement
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.TearDown
import kotlinx.benchmark.Warmup
import kotlinx.coroutines.runBlocking
import org.intellij.lang.annotations.Language

/** 历史站点只在准备阶段创建，避免基线版本的列表在采样过程中越来越长。 */
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
@BenchmarkMode(Mode.AverageTime)
open class TaggedTemplateBenchmark {
    private lateinit var first: Engine
    private lateinit var afterSource: Engine
    private lateinit var afterParsed: Engine
    private lateinit var firstCall: Program
    private lateinit var sourceCall: Program
    private lateinit var parsedCall: Program

    @Setup
    open fun setUp() = runBlocking {
        first = Engine()
        afterSource = Engine()
        afterParsed = Engine()
        firstCall = prepare(first, history = 0, parsed = false)
        sourceCall = prepare(afterSource, history = 2048, parsed = false)
        parsedCall = prepare(afterParsed, history = 2048, parsed = true)
    }

    private suspend fun prepare(engine: Engine, history: Int, parsed: Boolean): Program {
        engine.run("function tag(s) { return s; }")
        // 两种入口各创建同样数量的独立站点，保留宿主预解析与内部解析的生命周期差异。
        repeat(history) {
            if (parsed) engine.run(engine.parse("tag`past`")) else engine.run("tag`past`")
        }
        @Language("JavaScript")
        val source = $$"""
            var firstTemplate;
            function exercise() {
              var hits = 0;
              for (var i = 0; i < 1000; i++) {
                var current = tag`value=${i}`;
                if (firstTemplate === undefined) firstTemplate = current;
                if (current === firstTemplate) hits++;
              }
              return hits;
            }
        """.trimIndent()
        if (parsed) engine.run(engine.parse(source)) else engine.run(source)
        val call = engine.parse("exercise()")
        check((engine.run(call) as JSNumber).value == 1000.0)
        return call
    }

    @TearDown
    open fun tearDown() = runBlocking {
        first.close()
        afterSource.close()
        afterParsed.close()
    }

    private fun run(engine: Engine, call: Program): Double = runBlocking { (engine.run(call) as JSNumber).value }

    @Benchmark
    fun templateFirst(): Double = run(first, firstCall)

    @Benchmark
    fun templateAfterSource(): Double = run(afterSource, sourceCall)

    @Benchmark
    fun templateAfterParsed(): Double = run(afterParsed, parsedCall)
}
