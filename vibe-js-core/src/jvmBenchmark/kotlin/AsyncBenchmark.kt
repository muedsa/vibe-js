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

/**
 * 异步与事件循环基准。
 *
 * 每个用例在 `Engine.run` 返回前完成微任务冲刷，因此测量包含：
 * Promise 状态机、then 链调度、async/await 协程恢复与微任务队列开销。
 */
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
@BenchmarkMode(Mode.AverageTime)
open class AsyncBenchmark {

    private lateinit var engine: Engine
    private lateinit var promiseChain: Program
    private lateinit var asyncAwait: Program
    private lateinit var awaitLeft: Program
    private lateinit var awaitRight: Program
    private lateinit var microtaskStorm: Program

    @Setup
    open fun setUp() {
        engine = Engine()
        // 返回最终 Promise，让真机探针在计时结束后核实回调确实执行完毕。
        @Language("JavaScript")
        val chain = """
            var p = Promise.resolve(0);
            for (var i = 0; i < 100; i++) {
              p = p.then(function (value) {
                return value + 1;
              });
            }
            p;
        """.trimIndent()
        promiseChain = engine.parse(chain)
        @Language("JavaScript")
        val awaitSource = """
            async function run() {
              var sum = 0;
              for (var i = 0; i < 100; i++) {
                sum += await Promise.resolve(i);
              }
              return sum;
            }
            run();
        """.trimIndent()
        asyncAwait = engine.parse(awaitSource)
        awaitLeft = awaitOperand("(await Promise.resolve(i)) + sum")
        awaitRight = awaitOperand("sum + await Promise.resolve(i)")
        // 每个回调独立排队，最后一个回调返回实际完成数，不把任务串成 then 链。
        @Language("JavaScript")
        val storm = """
            var completed = 0;
            var last;
            for (var i = 0; i < 1000; i++) {
              last = Promise.resolve(i).then(function () {
                return ++completed;
              });
            }
            last;
        """.trimIndent()
        microtaskStorm = engine.parse(storm)
    }

    private fun awaitOperand(@Language("JavaScript") expression: String): Program {
        @Language("JavaScript")
        val source = """
            (async function () {
              var sum = 0;
              for (var i = 0; i < 100; i++) {
                sum = $expression;
              }
              return sum;
            })();
        """.trimIndent()
        return engine.parse(source)
    }

    @TearDown
    open fun tearDown() = runBlocking { engine.close() }

    @Benchmark
    fun promiseChain(): JSValue = runBlocking { engine.run(promiseChain) }

    @Benchmark
    fun asyncAwait(): JSValue = runBlocking { engine.run(asyncAwait) }

    @Benchmark
    fun awaitLeftOperand(): JSValue = runBlocking { engine.run(awaitLeft) }

    @Benchmark
    fun awaitRightOperand(): JSValue = runBlocking { engine.run(awaitRight) }

    @Benchmark
    fun microtaskStorm(): JSValue = runBlocking { engine.run(microtaskStorm) }
}
