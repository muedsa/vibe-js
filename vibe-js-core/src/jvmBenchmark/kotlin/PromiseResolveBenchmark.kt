package benchmark

import com.muedsa.js.ast.Program
import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSValue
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

/** 分开观察 Promise 包装、原样返回和直接 await，避免改变原有异步组的运行顺序。 */
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
@BenchmarkMode(Mode.AverageTime)
open class PromiseResolveBenchmark {
    private lateinit var engine: Engine
    private lateinit var primitive: Program
    private lateinit var existing: Program
    private lateinit var directAwait: Program

    @Setup
    open fun setUp() {
        engine = Engine()
        // 在计时前准备已有 Promise，避免把首次包装数字的开销计入原样返回场景。
        runBlocking { engine.run("var ready = Promise.resolve(42);") }
        @Language("JavaScript")
        val wrap = """
            var last;
            for (var i = 0; i < 100; i++) {
              last = Promise.resolve(i);
            }
            last;
        """.trimIndent()
        primitive = engine.parse(wrap)
        @Language("JavaScript")
        val reuse = """
            for (var i = 0; i < 100; i++) {
              if (Promise.resolve(ready) !== ready) {
                throw new Error("Promise identity changed");
              }
            }
            ready;
        """.trimIndent()
        existing = engine.parse(reuse)
        // 与 AsyncBenchmark.asyncAwait 使用相同的求和负载，省去显式 Promise.resolve。
        @Language("JavaScript")
        val awaitSource = """
            async function run() {
              var sum = 0;
              for (var i = 0; i < 100; i++) {
                sum += await i;
              }
              return sum;
            }
            run();
        """.trimIndent()
        directAwait = engine.parse(awaitSource)
    }

    @TearDown
    open fun tearDown() = runBlocking { engine.close() }

    @Benchmark
    fun resolvePrimitive(): JSValue = runBlocking { engine.run(primitive) }

    @Benchmark
    fun resolveExisting(): JSValue = runBlocking { engine.run(existing) }

    @Benchmark
    fun awaitPrimitive(): JSValue = runBlocking { engine.run(directAwait) }
}
