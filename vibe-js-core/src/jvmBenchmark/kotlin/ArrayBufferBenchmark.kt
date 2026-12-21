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

/** 分开观察高上限小缓冲区、等长转移及连续扩至上限的成本。 */
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
@BenchmarkMode(Mode.AverageTime)
open class ArrayBufferBenchmark {
    private lateinit var engine: Engine
    private lateinit var reserve: Program
    private lateinit var transfer: Program
    private lateinit var grow: Program

    @Setup
    open fun setUp() {
        engine = Engine()
        reserve = prepare(
            """
            (function () {
              const buffer = new ArrayBuffer(65536, { maxByteLength: 1048576 });
              const bytes = new Uint8Array(buffer);
              bytes[65535] = 42;
              return bytes[65535] + buffer.byteLength + buffer.maxByteLength;
            })();
            """.trimIndent(),
        )
        transfer = prepare(
            """
            (function () {
              const buffer = new ArrayBuffer(262144);
              const source = new Uint8Array(buffer);
              source[0] = 12;
              source[262143] = 30;
              const target = new Uint8Array(buffer.transfer());
              return source.length + target[0] + target[262143];
            })();
            """.trimIndent(),
        )
        grow = prepare(
            """
            (function () {
              const buffer = new ArrayBuffer(32768, { maxByteLength: 262144 });
              const bytes = new Uint8Array(buffer);
              bytes[0] = 42;
              for (let size = 65536; size <= 262144; size += 32768) {
                buffer.resize(size);
              }
              return bytes.length + bytes[0] + bytes[262143];
            })();
            """.trimIndent(),
        )
    }

    private fun prepare(@Language("JavaScript") source: String): Program = engine.parse(source)

    @TearDown
    open fun tearDown() = runBlocking { engine.close() }

    private fun run(program: Program): Double = runBlocking { (engine.run(program) as JSNumber).value }

    @Benchmark
    fun bufferReserve(): Double = run(reserve)

    @Benchmark
    fun bufferTransfer(): Double = run(transfer)

    @Benchmark
    fun bufferGrow(): Double = run(grow)
}
