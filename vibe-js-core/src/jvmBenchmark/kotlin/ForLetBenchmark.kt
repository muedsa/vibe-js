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

/** 固定每次执行一万轮，复用 AST，分开测量普通循环和必须保留逐轮绑定的循环。 */
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
@BenchmarkMode(Mode.AverageTime)
open class ForLetBenchmark {
    private lateinit var engine: Engine
    private lateinit var sum: Program
    private lateinit var arrayRead: Program
    private lateinit var captured: Program

    @Setup
    open fun setUp() {
        engine = Engine()
        sum = prepare(
            """
            (function () {
              var sum = 0;
              {
                for (let index = 0; index < 10000; index++) {
                  sum = sum + index;
                }
              }
              return sum;
            })();
            """.trimIndent(),
        )
        arrayRead = prepare(
            """
            (function () {
              const values = [1, 2, 3, 4, 5, 6, 7, 8];
              let sum = 0;
              for (let index = 0; index < 10000; index++) {
                sum += values[index & 7];
              }
              return sum;
            })();
            """.trimIndent(),
        )
        // 只在首轮创建闭包，在循环结束后取值，避免函数创建成本掩盖逐轮环境的开销。
        captured = prepare(
            """
            (function () {
              var sum = 0;
              var first;
              for (let index = 0; index < 10000; index++) {
                if (index === 0) first = () => index;
                sum = sum + index;
              }
              return sum + first();
            })();
            """.trimIndent(),
        )
    }

    private fun prepare(@Language("JavaScript") source: String): Program = engine.parse(source)

    @TearDown
    open fun tearDown() = runBlocking { engine.close() }

    private fun run(program: Program): Double = runBlocking { (engine.run(program) as JSNumber).value }

    @Benchmark
    fun forLetSum(): Double = run(sum)

    @Benchmark
    fun forLetArrayRead(): Double = run(arrayRead)

    @Benchmark
    fun forLetCaptured(): Double = run(captured)
}
