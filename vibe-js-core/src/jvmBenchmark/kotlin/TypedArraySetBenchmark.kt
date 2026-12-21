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

/** 复用视图和 AST，分别观察短复制、大块复制和同一缓冲区内向右重叠的复制。 */
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
@BenchmarkMode(Mode.AverageTime)
open class TypedArraySetBenchmark {
    private lateinit var engine: Engine
    private lateinit var small: Program
    private lateinit var large: Program
    private lateinit var overlap: Program

    @Setup
    open fun setUp() {
        engine = Engine()
        small = prepare("small", 64, false)
        large = prepare("large", 256 * 1024, false)
        overlap = prepare("overlap", 64 * 1024, true)
    }

    private fun prepare(name: String, size: Int, shared: Boolean): Program {
        val capacity = if (shared) size + 1 else size
        val target = if (shared) "${name}Source.buffer, 1" else size.toString()
        @Language("JavaScript")
        val setup = $$"""
            const $${name}Source = new Uint8Array(new ArrayBuffer($${capacity}), 0, $${size});
            const $${name}Target = new Uint8Array($${target});
        """.trimIndent()
        runBlocking { engine.run(setup) }

        // 每次先写入不同的尾字节，防止跳过复制时沿用上次结果。向右重叠时也能检出正向覆盖。
        @Language("JavaScript")
        val script = $$"""
            $${name}Source[$${size - 1}] = 42;
            $${name}Target[$${size - 1}] = 0;
            $${name}Target.set($${name}Source);
            $${name}Target[$${size - 1}];
        """.trimIndent()
        return engine.parse(script)
    }

    @TearDown
    open fun tearDown() = runBlocking { engine.close() }

    private fun run(program: Program): Double = runBlocking { (engine.run(program) as JSNumber).value }

    @Benchmark
    fun setSmall(): Double = run(small)

    @Benchmark
    fun setLarge(): Double = run(large)

    @Benchmark
    fun setOverlap(): Double = run(overlap)
}
