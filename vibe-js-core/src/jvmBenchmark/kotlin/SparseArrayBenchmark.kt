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

/** 分别观察正向和逆向密集写入、跨空洞写入和已有前缀后写入超大索引。每次调用新建数组。 */
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
@BenchmarkMode(Mode.AverageTime)
open class SparseArrayBenchmark {
    private lateinit var engine: Engine
    private lateinit var dense: Program
    private lateinit var reverse: Program
    private lateinit var distant: Program
    private lateinit var mixed: Program

    @Setup
    open fun setUp() {
        engine = Engine()
        runBlocking { engine.run("var benchText = 'x'.repeat(2048);") }
        dense = prepare(
            """
            (function () {
              const a = [];
              for (let i = 0; i < 1024; i++) {
                a[i] = i;
              }
              return a.length + a[0] + a[1023];
            })();
            """.trimIndent(),
        )
        reverse = prepare(
            """
            (function () {
              const a = new Array(1024);
              for (let i = 1023; i >= 0; i--) {
                a[i] = i;
              }
              return a.length + a[0] + a[1023];
            })();
            """.trimIndent(),
        )
        distant = prepare(
            """
            (function () {
              const a = [];
              a[32767] = 42;
              if (32766 in a) {
                return -1;
              }
              return a.length + a[32767];
            })();
            """.trimIndent(),
        )
        // split 直接生成连续元素，避免逐项执行 JS 赋值掩盖已有元素转为描述符的开销。
        mixed = prepare(
            """
            (function () {
              const a = benchText.split("");
              a[1000001] = 42;
              if (a[0] !== "x" || a[2047] !== "x" || 2048 in a) {
                return -1;
              }
              return a.length + a[1000001];
            })();
            """.trimIndent(),
        )
    }

    private fun prepare(@Language("JavaScript") source: String): Program = engine.parse(source)

    @TearDown
    open fun tearDown() = runBlocking { engine.close() }

    private fun run(program: Program): Double = runBlocking { (engine.run(program) as JSNumber).value }

    @Benchmark
    fun denseAppend(): Double = run(dense)

    @Benchmark
    fun denseReverse(): Double = run(reverse)

    @Benchmark
    fun sparseWrite(): Double = run(distant)

    @Benchmark
    fun sparseAfterDense(): Double = run(mixed)
}
