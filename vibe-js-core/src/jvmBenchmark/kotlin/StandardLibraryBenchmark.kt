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
    private lateinit var stringifyCases: Map<String, Pair<Program, String>>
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

    // 仅为真机 stringify 组准备大输入，避免改变 json 组原有的堆和预热状态。
    internal fun prepareStringify() = runBlocking {
        val cases = mutableMapOf<String, Pair<Program, String>>()
        suspend fun prepare(name: String, compact: String, pretty: String) {
            engine.registry.defineGlobal("benchInput", JSString(compact))
            val value = engine.run("JSON.parse(benchInput)")
            engine.registry.defineGlobal(name, value)
            cases[name] = engine.parse("JSON.stringify($name)") to compact
            cases[name + "Pretty"] = engine.parse("JSON.stringify($name, null, 2)") to pretty
        }

        val fields = (0 until 1024).map { i -> "\"field$i\":\"row-$i\\n\"" }
        prepare(
            "stringifyWide",
            fields.joinToString(",", "{", "}"),
            fields.joinToString(",\n  ", "{\n  ", "\n}") { it.replace(":", ": ") },
        )
        val items = (0 until 4096).map { i ->
            when (i % 4) {
                0 -> i.toString()
                1 -> "\"v-$i\\\"\""
                2 -> "true"
                else -> "null"
            }
        }
        prepare(
            "stringifyArray",
            items.joinToString(",", "[", "]"),
            items.joinToString(",\n  ", "[\n  ", "\n]"),
        )
        // 单个叶子外层交替套数组与对象。独立构造期望文本，不调用被测的序列化器。
        val leaf = "\"" + "x".repeat(512) + "\""
        val deep = "[{\"a\":".repeat(32) + leaf + "}]".repeat(32)
        val indented = buildString {
            for (level in 0 until 32) {
                append("[\n").append("  ".repeat(level * 2 + 1))
                append("{\n").append("  ".repeat(level * 2 + 2)).append("\"a\": ")
            }
            append(leaf)
            for (level in 31 downTo 0) {
                append('\n').append("  ".repeat(level * 2 + 1)).append('}')
                append('\n').append("  ".repeat(level * 2)).append(']')
            }
        }
        prepare("stringifyDeep", deep, indented)
        stringifyCases = cases
    }

    internal fun stringify(name: String): Double {
        val (program, expected) = stringifyCases.getValue(name)
        val text = (runBlocking { engine.run(program) } as JSString).value
        // 在本次调用内核对全文，避免为批后校验同时保留多份大字符串。
        check(text == expected) { "$name 序列化内容不匹配" }
        return text.length.toDouble()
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
