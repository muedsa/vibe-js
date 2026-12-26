package benchmark

import com.muedsa.js.ast.Program
import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSString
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
 * 标准库基准。
 *
 * 覆盖 JSON、Array、String 与 RegExp 的常见热路径；
 * 这些内建经常出现在真实库的启动与数据处理路径上。
 */
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
@BenchmarkMode(Mode.AverageTime)
open class StandardLibraryBenchmark {

    private lateinit var engine: Engine
    private lateinit var jsonParse: Program
    private lateinit var jsonNumbers: Program
    private lateinit var jsonRecords: Program
    private lateinit var jsonReviver: Program
    private lateinit var jsonStringify: Program
    private lateinit var arrayMap: Program
    private lateinit var regexpExec: Program
    private lateinit var stringSlice: Program

    @Setup
    open fun setUp() {
        engine = Engine()
        prepareJsonParsing()
        jsonStringify = engine.parse(
            """
                var value = { a: [1, 2, 3, 4, 5], b: { c: 'd', e: [true, false, null] }, f: 'g' };
                var total = 0;
                for (var i = 0; i < 100; i++) { total += JSON.stringify(value).length; }
                total;
            """.trimIndent()
        )
        arrayMap = engine.parse(
            """
                var items = [];
                for (var i = 0; i < 1000; i++) { items.push(i); }
                items.map(function (value) { return value * 2; }).length;
            """.trimIndent()
        )
        regexpExec = engine.parse(
            """
                var pattern = /(\d+)-(\d+)/;
                var text = 'abc 123-456 def';
                var total = 0;
                for (var i = 0; i < 1000; i++) { total += pattern.exec(text)[1].length; }
                total;
            """.trimIndent()
        )
        stringSlice = engine.parse(
            """
                var text = 'abcdefghij'.repeat(100);
                var total = 0;
                for (var i = 0; i < 1000; i++) { total += text.slice(i % 10, 50).length; }
                total;
            """.trimIndent()
        )
    }

    private fun prepareJsonParsing() {
        // 两组小对象使用相同文本和解析次数，带回调时还核对原始字面量的总长度。
        @Language("JSON")
        val small = """{"a":[1,2,3,4,5],"b":{"c":"d","e":[true,false,null]},"f":"g"}"""
        @Language("JavaScript")
        val plainSource = """
            var text = '$small';
            var sum = 0;
            for (var i = 0; i < 100; i++) {
              sum += JSON.parse(text).a.length;
            }
            sum;
        """.trimIndent()
        jsonParse = engine.parse(plainSource)
        @Language("JavaScript")
        val reviverSource = """
            (function () {
              var text = '$small';
              var sum = 0;
              var sourceLength = 0;
              function revive(key, value, context) {
                if (context.source !== undefined) {
                  sourceLength += context.source.length;
                }
                return value;
              }
              for (var i = 0; i < 100; i++) {
                sum += JSON.parse(text, revive).a.length;
              }
              return sum + sourceLength;
            })();
        """.trimIndent()
        jsonReviver = engine.parse(reviverSource)
        // 大文本只在准备阶段生成。抽查首、中、尾元素，避免在计时中再次遍历整个解析结果。
        val numbers = (0 until 10_000).joinToString(",", "[", "]")
        val records = (0 until 2_000).joinToString(",", "[", "]") { id ->
            @Language("JSON")
            val record = """{"id":$id,"label":"row-$id","active":true,"score":1.25,"extra":null}"""
            record
        }
        engine.registry.defineGlobal("benchJsonNumbers", JSString(numbers))
        engine.registry.defineGlobal("benchJsonRecords", JSString(records))
        @Language("JavaScript")
        val numbersSource = """
            (function () {
              var values = JSON.parse(benchJsonNumbers);
              return values.length + values[0] + values[4999] + values[9999];
            })();
        """.trimIndent()
        jsonNumbers = engine.parse(numbersSource)
        @Language("JavaScript")
        val recordsSource = """
            (function () {
              var rows = JSON.parse(benchJsonRecords);
              if (rows[0].extra !== null || !rows[1000].active || rows[1999].label !== "row-1999") {
                return -1;
              }
              return rows.length + rows[0].id + rows[1000].id + rows[1999].id + rows[0].score * 4;
            })();
        """.trimIndent()
        jsonRecords = engine.parse(recordsSource)
    }

    @TearDown
    open fun tearDown() = runBlocking { engine.close() }

    @Benchmark
    fun jsonParse(): JSValue = runBlocking { engine.run(jsonParse) }

    @Benchmark
    fun jsonParseNumbers(): JSValue = runBlocking { engine.run(jsonNumbers) }

    @Benchmark
    fun jsonParseRecords(): JSValue = runBlocking { engine.run(jsonRecords) }

    @Benchmark
    fun jsonParseReviver(): JSValue = runBlocking { engine.run(jsonReviver) }

    @Benchmark
    fun jsonStringify(): JSValue = runBlocking { engine.run(jsonStringify) }

    @Benchmark
    fun arrayMap(): JSValue = runBlocking { engine.run(arrayMap) }

    @Benchmark
    fun regexpExec(): JSValue = runBlocking { engine.run(regexpExec) }

    @Benchmark
    fun stringSlice(): JSValue = runBlocking { engine.run(stringSlice) }
}
