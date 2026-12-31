package benchmark

import com.muedsa.js.ast.Program
import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSArray
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSObject
import com.muedsa.js.runtime.value.JSValue
import com.muedsa.js.runtime.value.PropertyKey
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
 * 计算密集型场景基准。
 *
 * 每个 benchmark 的一次操作都是一段固定规模的完整脚本，包含解析后的 AST 复用，
 * 因此不把词法/语法分析成本混入计算吞吐。数组和对象在 setup 阶段一次性创建，
 * 循环体只测量属性读取、数组索引、函数调用和递归本身。
 *
 * 同时提供顶层脚本与函数内局部变量两组算术/数组负载、不同参数数量的调用、
 * 标识符更新/复合赋值、方法调用、闭包创建和混合缓存负载，用于观察槽位化、
 * 函数调用快路径与属性/全局读取缓存的效果。
 * 规模取 100,000 次循环；这是本机单次操作约几十到几百毫秒的量级，既能拉开
 * 解释器固定开销，也不会让单个 benchmark 过长。
 */
@State(Scope.Benchmark)
@Warmup(iterations = 5, time = 500, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 2, timeUnit = BenchmarkTimeUnit.SECONDS)
@OutputTimeUnit(BenchmarkTimeUnit.MILLISECONDS)
@BenchmarkMode(Mode.AverageTime)
open class ComputeBenchmark {

    private companion object {
        const val ITERATIONS = 100_000
        const val FIB_ARGUMENT = 20
    }

    private lateinit var engine: Engine
    private lateinit var arithmetic: Program
    private lateinit var localArithmetic: Program
    private lateinit var cachedSum: Program
    private lateinit var largeSum: Program
    private lateinit var largeLiteral: Program
    private lateinit var shortCircuit: Program
    private lateinit var bitwise: Program
    private lateinit var typedArrayBitwise: Program
    private lateinit var byteRead: Program
    private lateinit var wordRead: Program
    private lateinit var byteWrite: Program
    private lateinit var wordWrite: Program
    private lateinit var byteMixed: Program
    private lateinit var wordMixed: Program
    private lateinit var localReads: Program
    private lateinit var localUpdate: Program
    private lateinit var globalUpdate: Program
    private lateinit var globalRead: Program
    private lateinit var globalWrite: Program
    private lateinit var globalCompoundAssignment: Program
    private lateinit var compoundAssignment: Program
    private lateinit var arrayRead: Program
    private lateinit var localArrayRead: Program
    private lateinit var arrayWrite: Program
    private lateinit var objectRead: Program
    private lateinit var objectWrite: Program
    private lateinit var functionCall: Program
    private lateinit var zeroArgCall: Program
    private lateinit var oneArgCall: Program
    private lateinit var threeArgCall: Program
    private lateinit var localNoCall: Program
    private lateinit var localZeroArgCall: Program
    private lateinit var localOneArgCall: Program
    private lateinit var localTwoArgCall: Program
    private lateinit var localThreeArgCall: Program
    private lateinit var localExtraArgsCall: Program
    private lateinit var localAddCall: Program
    private lateinit var spreadCall: Program
    private lateinit var spreadCases: Map<String, Program>
    private lateinit var methodCall: Program
    private lateinit var closureCreate: Program
    private lateinit var capturedCall: Program
    private lateinit var mixed: Program
    private lateinit var recursion: Program

    @Setup
    open fun setUp() {
        engine = Engine()
        engine.registry.defineGlobal(
            name = "benchArray",
            value = JSArray(
                initialElements = List(ITERATIONS) { JSNumber(it.toDouble()) },
                prototype = engine.intrinsics.arrayPrototype,
            ),
        )
        val objectValue = JSObject(prototype = engine.intrinsics.objectPrototype)
        objectValue.defineDataProperty(
            key = PropertyKey.Str("x"),
            value = JSNumber(1.0),
            writable = true,
            enumerable = true,
            configurable = true,
        )
        engine.registry.defineGlobal("benchObject", objectValue)
        engine.registry.defineGlobal(
            name = "benchSpreadArgs",
            value = JSArray(
                initialElements = listOf(JSNumber(1.0), JSNumber(2.0), JSNumber(3.0)),
                prototype = engine.intrinsics.arrayPrototype,
            ),
        )

        runBlocking {
            engine.run(
                """
                var benchBytes = new Uint8Array(256);
                var benchWords = new Uint32Array(256);
                var benchReadBytes = new Uint8Array(256);
                var benchReadWords = new Uint32Array(256);
                for (var slot = 0; slot < 256; slot++) {
                  benchReadBytes[slot] = slot;
                  benchReadWords[slot] = 2147483648 + slot;
                }
                function benchAdd(left, right) {
                  return left + right;
                }
                function benchZero() {
                  return 1;
                }
                function benchIdentity(value) {
                  return value;
                }
                function benchSum3(left, middle, right) {
                  return left + middle + right;
                }
                function benchFib(n) {
                  return n < 2 ? n : benchFib(n - 1) + benchFib(n - 2);
                }
                """.trimIndent(),
            )
        }

        arithmetic = engine.parse(
            """
            var sum = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              sum = sum + index;
            }
            sum;
            """.trimIndent(),
        )
        arrayRead = engine.parse(
            """
            var sum = 0;
            for (var index = 0; index < benchArray.length; index++) {
              sum = sum + benchArray[index];
            }
            sum;
            """.trimIndent(),
        )
        localArithmetic = engine.parse(
            """
            (function () {
              var sum = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                sum = sum + index;
              }
              return sum;
            })();
            """.trimIndent(),
        )
        // 外层累加值始终超出小整数缓存，分别改变内层和的范围及右操作数的来源。
        cachedSum = expressionSum("offset", 1)
        largeSum = expressionSum("offset", 4096)
        largeLiteral = expressionSum("4096", 4096)
        shortCircuit = engine.parse(
            """
            (function () {
              var sum = 0;
              var enabled = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                enabled = index & 1;
                sum = sum + ((enabled && index) || 2);
              }
              return sum;
            })();
            """.trimIndent(),
        )
        // 以同一组位运算区分纯数值计算和 TypedArray 读写开销，每次执行先写后读。
        @Language("JavaScript")
        val bitwiseSource = """
            (function () {
              var sum = 0;
              var word = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                word = (index << 19) ^ (index >>> 5);
                sum = (sum + ((word >>> 15) & 255)) >>> 0;
              }
              return sum;
            })();
        """.trimIndent()
        bitwise = engine.parse(bitwiseSource)
        @Language("JavaScript")
        val typedArraySource = """
            (function () {
              var bytes = benchBytes;
              var words = benchWords;
              var sum = 0;
              var slot = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                slot = index & 255;
                words[slot] = (index << 19) ^ (index >>> 5);
                bytes[slot] = words[slot] >>> 15;
                sum = (sum + bytes[slot]) >>> 0;
              }
              return sum;
            })();
        """.trimIndent()
        typedArrayBitwise = engine.parse(typedArraySource)
        // 只读输入与可写数组分开，避免前一次调用留下的值影响结果。
        byteRead = typedRead("benchReadBytes")
        wordRead = typedRead("benchReadWords")
        byteWrite = typedWrite("benchBytes")
        wordWrite = typedWrite("benchWords")
        byteMixed = typedMixed("benchBytes")
        wordMixed = typedMixed("benchWords")
        localReads = engine.parse(
            """
            (function () {
              var a = 1;
              var b = 2;
              var c = 3;
              var d = 4;
              var sum = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                sum = sum + a + b + c + d;
              }
              return sum;
            })();
            """.trimIndent(),
        )
        localUpdate = engine.parse(
            """
            (function () {
              var value = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                value++;
              }
              return value;
            })();
            """.trimIndent(),
        )
        globalUpdate = engine.parse(
            """
            var value = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              value++;
            }
            value;
            """.trimIndent(),
        )
        // 顶层 var 使用全局对象环境，与函数内的局部读取和复合赋值区分开。
        @Language("JavaScript")
        val globalReadSource = """
            var a = 1;
            var b = 2;
            var c = 3;
            var d = 4;
            var total = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              total = total + a + b + c + d;
            }
            total;
        """.trimIndent()
        globalRead = engine.parse(globalReadSource)
        @Language("JavaScript")
        val globalWriteSource = """
            var first = 0;
            var second = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              first = index;
              second = index;
            }
            first + second;
        """.trimIndent()
        globalWrite = engine.parse(globalWriteSource)
        @Language("JavaScript")
        val globalCompoundSource = """
            var total = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              total += index;
            }
            total;
        """.trimIndent()
        globalCompoundAssignment = engine.parse(globalCompoundSource)
        compoundAssignment = engine.parse(
            """
            (function () {
              var total = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                total += index;
              }
              return total;
            })();
            """.trimIndent(),
        )
        localArrayRead = engine.parse(
            """
            (function () {
              var values = benchArray;
              var sum = 0;
              for (var index = 0; index < values.length; index++) {
                sum = sum + values[index];
              }
              return sum;
            })();
            """.trimIndent(),
        )
        arrayWrite = engine.parse(
            """
            for (var index = 0; index < $ITERATIONS; index++) {
              benchArray[index] = index;
            }
            benchArray[99999];
            """.trimIndent(),
        )
        objectRead = engine.parse(
            """
            var sum = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              sum = sum + benchObject.x;
            }
            sum;
            """.trimIndent(),
        )
        objectWrite = engine.parse(
            """
            for (var index = 0; index < $ITERATIONS; index++) {
              benchObject.x = index;
            }
            benchObject.x;
            """.trimIndent(),
        )
        functionCall = engine.parse(
            """
            var sum = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              sum = benchAdd(sum, 1);
            }
            sum;
            """.trimIndent(),
        )
        zeroArgCall = engine.parse(
            """
            var sum = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              sum = sum + benchZero();
            }
            sum;
            """.trimIndent(),
        )
        oneArgCall = engine.parse(
            """
            var sum = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              sum = benchIdentity(sum + 1);
            }
            sum;
            """.trimIndent(),
        )
        threeArgCall = engine.parse(
            """
            var sum = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              sum = benchSum3(sum, 1, 2);
            }
            sum;
            """.trimIndent(),
        )
        // 固定循环与被调函数体。额外实参对照只求值实参，不创建形参绑定。
        localNoCall = localCall("sum + 1")
        localZeroArgCall = localCall("sum + read()")
        localOneArgCall = localCall("sum + read(1)", "a")
        localTwoArgCall = localCall("sum + read(1, 2)", "a, b")
        localThreeArgCall = localCall("sum + read(1, 2, 3)", "a, b, c")
        localExtraArgsCall = localCall("sum + read(1, 2)")
        localAddCall = localCall("add(sum, 1)")
        spreadCall = engine.parse(
            """
            var sum = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              sum = sum + benchSum3(...benchSpreadArgs);
            }
            sum;
            """.trimIndent(),
        )
        methodCall = engine.parse(
            """
            var benchReceiver = {
              base: 1,
              add: function (value) {
                return this.base + value;
              }
            };
            var sum = 0;
            for (var index = 0; index < $ITERATIONS; index++) {
              sum = benchReceiver.add(sum);
            }
            sum;
            """.trimIndent(),
        )
        closureCreate = engine.parse(
            """
            for (var index = 0; index < $ITERATIONS; index++) {
              (function (value) {
                return function () {
                  return value;
                };
              })(index);
            }
            0;
            """.trimIndent(),
        )
        capturedCall = engine.parse(
            """
            (function () {
              function capture(value) {
                return function () {
                  return value;
                };
              }
              var read = capture(0);
              var sum = 0;
              for (var index = 1; index <= $ITERATIONS; index++) {
                var next = capture(index);
                sum = sum + read();
                read = next;
              }
              return sum;
            })();
            """.trimIndent(),
        )
        mixed = engine.parse(
            """
            var mixedReceiver = {
              base: 1,
              add: function (value) {
                return this.base + value;
              }
            };
            (function () {
              var local = 1;
              var total = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                total = total + index;
                local = local + 1;
                total = total + benchArray[index];
                benchObject.x = benchObject.x + 1;
                total = total + benchObject.x;
                total = benchAdd(total, local);
                total = mixedReceiver.add(total);
              }
              return total;
            })();
            """.trimIndent(),
        )
        recursion = engine.parse("benchFib($FIB_ARGUMENT);")
    }

    // 只为独立的展开组准备额外输入，不改变原有 callforms 和 calls 的全局环境。
    internal fun prepareSpread() {
        runBlocking {
            engine.run(
                """
                var benchLeft = [1];
                var benchRight = [3];
                var benchLong = benchArray.slice(0, 4096);
                var benchIterable = {
                  [Symbol.iterator]() {
                    let index = 0;
                    return {
                      next() {
                        if (index === 3) {
                          return { done: true };
                        }
                        return { value: ++index, done: false };
                      }
                    };
                  }
                };
                function benchDigits(a, b, c) {
                  return 100 * a + 10 * b + c;
                }
                function benchReadDigits(values) {
                  return 100 * values[0] + 10 * values[1] + values[2];
                }
                """.trimIndent(),
            )
        }

        fun loop(count: Int, @Language("JavaScript") expression: String): Program {
            @Language("JavaScript")
            val source = """
                var sum = 0;
                for (var index = 0; index < $count; index++) {
                  sum = sum + $expression;
                }
                sum;
            """.trimIndent()
            return engine.parse(source)
        }

        spreadCases = mapOf(
            // 与 callforms 中的 spreadCallLoop 共用被调函数和循环结构。
            "directSum3" to loop(ITERATIONS, "benchSum3(1, 2, 3)"),
            "multipleSpreadCall" to loop(4096, "benchDigits(...benchLeft, 2, ...benchRight)"),
            "multipleSpreadArray" to loop(4096, "benchReadDigits([...benchLeft, 2, ...benchRight])"),
            "longSpreadCall" to engine.parse("Math.max(...benchLong);"),
            "longSpreadArray" to engine.parse(
                """
                (function () {
                  const values = [...benchLong];
                  return values.length + values[0] + 3 * values[2048] + 5 * values[4095];
                })();
                """.trimIndent(),
            ),
            "customSpreadCall" to loop(1024, "benchDigits(...benchIterable)"),
            "customSpreadArray" to loop(1024, "benchReadDigits([...benchIterable])"),
        )
    }

    internal fun spread(name: String): Double = run(spreadCases.getValue(name))

    private fun expressionSum(@Language("JavaScript") operand: String, offset: Int): Program {
        @Language("JavaScript")
        val source = """
            (function (offset) {
              var sum = 4096;
              var term = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                term = index & 255;
                sum = sum + (term + $operand);
              }
              return sum;
            })($offset);
        """.trimIndent()
        return engine.parse(source)
    }

    private fun localCall(@Language("JavaScript") update: String, parameters: String = ""): Program {
        @Language("JavaScript")
        val source = """
            (function (add) {
              function read($parameters) {
                return 1;
              }
              var sum = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                sum = $update;
              }
              return sum;
            })(benchAdd);
        """.trimIndent()
        return engine.parse(source)
    }

    private fun typedRead(array: String): Program {
        @Language("JavaScript")
        val source = """
            (function (values) {
              var sum = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                sum = sum + values[index & 255];
              }
              return sum;
            })($array);
        """.trimIndent()
        return engine.parse(source)
    }

    private fun typedWrite(array: String): Program {
        // 用负数覆盖无符号转换。计时内只在主循环结束后按位置加权校验最后一圈。
        @Language("JavaScript")
        val source = """
            (function (values) {
              for (var index = 0; index < $ITERATIONS; index++) {
                values[index & 255] = -1 - index;
              }
              var sum = 0;
              for (var slot = 0; slot < 256; slot++) {
                sum = sum + values[slot] * (slot + 1);
              }
              return sum;
            })($array);
        """.trimIndent()
        return engine.parse(source)
    }

    private fun typedMixed(array: String): Program {
        @Language("JavaScript")
        val source = """
            (function (values) {
              var sum = 0;
              var slot = 0;
              for (var index = 0; index < $ITERATIONS; index++) {
                slot = index & 255;
                values[slot] = -1 - index;
                sum = sum + values[slot];
              }
              return sum;
            })($array);
        """.trimIndent()
        return engine.parse(source)
    }

    @TearDown
    open fun tearDown() = runBlocking {
        engine.close()
    }

    private fun run(program: Program): Double =
        runBlocking { (engine.run(program) as JSNumber).value }

    @Benchmark
    open fun arithmeticLoop(): Double = run(arithmetic)

    @Benchmark
    open fun localArithmeticLoop(): Double = run(localArithmetic)

    @Benchmark
    open fun cachedSumLoop(): Double = run(cachedSum)

    @Benchmark
    open fun largeSumLoop(): Double = run(largeSum)

    @Benchmark
    open fun largeLiteralLoop(): Double = run(largeLiteral)

    @Benchmark
    open fun shortCircuitLoop(): Double = run(shortCircuit)

    @Benchmark
    open fun bitwiseLoop(): Double = run(bitwise)

    @Benchmark
    open fun typedArrayBitwiseLoop(): Double = run(typedArrayBitwise)

    @Benchmark
    open fun uint8ReadLoop(): Double = run(byteRead)

    @Benchmark
    open fun uint32ReadLoop(): Double = run(wordRead)

    @Benchmark
    open fun uint8WriteLoop(): Double = run(byteWrite)

    @Benchmark
    open fun uint32WriteLoop(): Double = run(wordWrite)

    @Benchmark
    open fun uint8MixedLoop(): Double = run(byteMixed)

    @Benchmark
    open fun uint32MixedLoop(): Double = run(wordMixed)

    @Benchmark
    open fun localReadLoop(): Double = run(localReads)

    @Benchmark
    open fun localUpdateLoop(): Double = run(localUpdate)

    @Benchmark
    open fun globalUpdateLoop(): Double = run(globalUpdate)

    @Benchmark
    open fun globalReadLoop(): Double = run(globalRead)

    @Benchmark
    open fun globalWriteLoop(): Double = run(globalWrite)

    @Benchmark
    open fun globalCompoundAssignmentLoop(): Double = run(globalCompoundAssignment)

    @Benchmark
    open fun compoundAssignmentLoop(): Double = run(compoundAssignment)

    @Benchmark
    open fun arrayReadLoop(): Double = run(arrayRead)

    @Benchmark
    open fun localArrayReadLoop(): Double = run(localArrayRead)

    @Benchmark
    open fun arrayWriteLoop(): Double = run(arrayWrite)

    @Benchmark
    open fun objectPropertyReadLoop(): Double = run(objectRead)

    @Benchmark
    open fun objectPropertyWriteLoop(): Double = run(objectWrite)

    @Benchmark
    open fun functionCallLoop(): Double = run(functionCall)

    @Benchmark
    open fun zeroArgCallLoop(): Double = run(zeroArgCall)

    @Benchmark
    open fun oneArgCallLoop(): Double = run(oneArgCall)

    @Benchmark
    open fun threeArgCallLoop(): Double = run(threeArgCall)

    @Benchmark
    open fun localNoCallLoop(): Double = run(localNoCall)

    @Benchmark
    open fun localZeroArgCallLoop(): Double = run(localZeroArgCall)

    @Benchmark
    open fun localOneArgCallLoop(): Double = run(localOneArgCall)

    @Benchmark
    open fun localTwoArgCallLoop(): Double = run(localTwoArgCall)

    @Benchmark
    open fun localThreeArgCallLoop(): Double = run(localThreeArgCall)

    @Benchmark
    open fun localExtraArgsCallLoop(): Double = run(localExtraArgsCall)

    @Benchmark
    open fun localAddCallLoop(): Double = run(localAddCall)

    @Benchmark
    open fun spreadCallLoop(): Double = run(spreadCall)

    @Benchmark
    open fun methodCallLoop(): Double = run(methodCall)

    @Benchmark
    open fun closureCreateLoop(): Double = run(closureCreate)

    @Benchmark
    open fun capturedCallLoop(): Double = run(capturedCall)

    @Benchmark
    open fun mixedLoop(): Double = run(mixed)

    @Benchmark
    open fun recursionFib(): Double = run(recursion)
}
