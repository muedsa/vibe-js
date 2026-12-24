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

/**
 * 解析与缓存基准。
 *
 * 四个方法分别隔离：
 * - `parseOnly`：词法 + 语法 + AST 构建；
 * - `runSource`：解析 + 执行；
 * - `runParsed`：仅执行（复用 AST）；
 * - `runCached`：同源码重复 run 时的 AST 缓存命中路径。
 *
 * 引擎在 teardown 中关闭：不关闭会让事件循环与调度器随基准轮次累积。
 */
@State(Scope.Benchmark)
@Warmup(iterations = 2, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 3, time = 300, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
@BenchmarkMode(Mode.AverageTime)
open class ParsingBenchmark {

    private lateinit var engine: Engine
    private lateinit var cachedEngine: Engine
    private lateinit var source: String
    private lateinit var program: Program

    @Setup
    open fun setUp() = prepare("var total = 0; for (var i = 0; i < 100; i++) { total += i; } total;")

    private fun prepare(@Language("JavaScript") script: String) {
        engine = Engine()
        cachedEngine = Engine(parseCacheSize = 4)
        source = script
        program = engine.parse(source)
    }

    // 复用 mixedLoop 的计算、对象和函数调用组合。把可变输入放回脚本内，避免同一进程的前一批改变校验值。
    internal fun prepareMixed() = prepare(
        """
        (function () {
          function add(left, right) {
            return left + right;
          }
          var receiver = {
            base: 1,
            add: function (value) {
              return this.base + value;
            }
          };
          var object = { x: 1 };
          var items = [];
          for (var k = 0; k < 256; k++) {
            items[k] = k;
          }
          var values = new Map();
          var keys = new Set();
          var local = 1;
          var total = 0;
          for (var index = 0; index < 2048; index++) {
            total = total + index;
            local = local + 1;
            total = total + items[index & 255];
            object.x = object.x + 1;
            total = total + object.x;
            total = add(total, local);
            total = receiver.add(total);
            var slot = index & 63;
            if (index >= 64) {
              if (!values.delete(slot) || !keys.delete(slot)) return -1;
            }
            values.set(slot, index);
            keys.add(slot);
            if (keys.has(slot)) total += values.get(slot);
          }
          var position = 0;
          for (var key of keys) {
            total += ++position * values.get(key);
          }
          return values.size === 64 && keys.size === 64 && position === 64 ? total : -1;
        })();
        """.trimIndent(),
    )

    // UMD 源码与调用脚本组成同一个 Program，三条路径都执行库初始化。每次先清理前一次导出的对象。
    internal fun prepareCsv(@Language("JavaScript") library: String) = prepare(
        """
        delete globalThis.d3;
        $library
        ;(function () {
          var rows = [];
          for (var i = 0; i < 64; i++) {
            rows.push([String(i), 'item,"' + i + '"', '组' + (i & 7)]);
          }
          var text = d3.csvFormatRows(rows);
          var parsed = d3.csvParseRows(text);
          if (parsed.length !== rows.length) return -1;
          var total = text.length;
          for (var i = 0; i < rows.length; i++) {
            var row = parsed[i];
            if (row.length !== 3 || row[0] !== rows[i][0] || row[1] !== rows[i][1] || row[2] !== rows[i][2]) return -1;
            total += (i + 1) * (+row[0] + row[1].length + row[2].length);
          }
          return total;
        })();
        """.trimIndent(),
    )

    internal fun prepareBase64(@Language("JavaScript") library: String) = prepare(
        """
        delete globalThis.base64js;
        $library
        ;(function () {
          var input = new Uint8Array(512);
          for (var i = 0; i < input.length; i++) {
            input[i] = (31 * i + 17) & 255;
          }
          var text = base64js.fromByteArray(input);
          var bytes = base64js.toByteArray(text);
          if (bytes.length !== input.length) return -1;
          var total = text.length;
          for (var i = 0; i < bytes.length; i++) {
            if (bytes[i] !== input[i]) return -1;
            total += (i + 1) * bytes[i];
          }
          return total;
        })();
        """.trimIndent(),
    )

    @TearDown
    open fun tearDown() = runBlocking {
        engine.close()
        cachedEngine.close()
    }

    @Benchmark
    fun parseOnly(): Program = engine.parse(source)

    @Benchmark
    fun runSource(): Double = runBlocking {
        (engine.run(source) as JSNumber).value
    }

    @Benchmark
    fun runParsed(): Double = runBlocking {
        (engine.run(program) as JSNumber).value
    }

    @Benchmark
    fun runCached(): Double = runBlocking {
        (cachedEngine.run(source) as JSNumber).value
    }
}
