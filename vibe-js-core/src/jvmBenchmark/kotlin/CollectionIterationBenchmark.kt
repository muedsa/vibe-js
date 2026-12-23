package benchmark

import com.muedsa.js.ast.Program
import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSMap
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSSet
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

/** 与直接调用存储层的 CollectionBenchmark 分开，这里计时的是 JS 入口和实时迭代器。 */
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
@BenchmarkMode(Mode.AverageTime)
open class CollectionIterationBenchmark {
    private lateinit var engine: Engine
    private lateinit var lookup: Program
    private lateinit var churn: Program
    private lateinit var dense: Program
    private lateinit var full: Program
    private lateinit var short: Program
    private lateinit var long: Program
    private lateinit var earlyBreak: Program

    @Setup
    open fun setUp() = runBlocking {
        engine = Engine()
        @Language("JavaScript")
        val setup = """
            function walk(m, s, rounds) {
              let sum = 0;
              for (let i = 0; i < rounds; i++) {
                for (const v of m.values()) sum += v;
                for (const v of s) sum += v;
              }
              return sum;
            }
            const denseMap = new Map();
            const denseSet = new Set();
            for (let i = 0; i < 64; i++) {
              denseMap.set(i, i);
              denseSet.add(i);
            }
        """.trimIndent()
        engine.run(setup)
        lookup = prepare(
            """
            (function (m, s) {
              let sum = 0;
              for (let i = 0; i < 4096; i++) {
                const k = i & 63;
                if (s.has(k)) sum += m.get(k) + 1;
              }
              return sum;
            })(denseMap, denseSet);
            """.trimIndent()
        )
        churn = prepare(
            """
            (function () {
              const m = new Map([[0, 0]]);
              const s = new Set([0]);
              for (let i = 1; i <= 2048; i++) {
                m.set(i, i);
                s.add(i);
                if (!m.delete(i) || !s.delete(i)) return -1;
              }
              return m.size + s.size;
            })();
            """.trimIndent()
        )
        dense = prepare("walk(denseMap, denseSet, 16)")
        full = history("full", 10_000, "walk(fullMap, fullSet, 1)")
        short = history("short", 1_000, "shortMap.keys().next(); shortSet.keys().next();")
        long = history("long", 10_000, "longMap.keys().next(); longSet.keys().next();")
        earlyBreak = history(
            "early", 10_000,
            """
            for (const v of earlyMap) break;
            for (const v of earlySet) break;
            """.trimIndent()
        )
    }

    // 先用真实 JS 迭代器触发指定路径，再在计时外增删。每轮正式调用都从同一份历史开始。
    private suspend fun history(name: String, count: Int, @Language("JavaScript") start: String): Program {
        val map = JSMap(engine.intrinsics.mapPrototype)
        val set = JSSet(engine.intrinsics.setPrototype)
        engine.registry.defineGlobal("${name}Map", map)
        engine.registry.defineGlobal("${name}Set", set)
        map.setEntry(JSNumber.ZERO, JSNumber(42.0))
        set.addValue(JSNumber(1.0))
        engine.run(start)
        repeat(count) {
            val key = JSNumber(it + 2.0)
            map.setEntry(key, key)
            set.addValue(key)
            check(map.deleteEntry(key) && set.deleteValue(key))
        }
        check(map.liveSize == 1 && set.liveSize == 1)
        return prepare("walk(${name}Map, ${name}Set, 256)")
    }

    private fun prepare(@Language("JavaScript") source: String): Program = engine.parse(source)

    @TearDown
    open fun tearDown() = runBlocking { engine.close() }

    private fun run(program: Program): Double = runBlocking { (engine.run(program) as JSNumber).value }

    @Benchmark
    fun collectionLookup(): Double = run(lookup)

    @Benchmark
    fun collectionChurn(): Double = run(churn)

    @Benchmark
    fun collectionDense(): Double = run(dense)

    @Benchmark
    fun collectionFull(): Double = run(full)

    @Benchmark
    fun collectionDropShort(): Double = run(short)

    @Benchmark
    fun collectionDropLong(): Double = run(long)

    @Benchmark
    fun collectionBreak(): Double = run(earlyBreak)
}
