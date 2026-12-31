import benchmark.ArrayBufferBenchmark
import benchmark.AsyncBenchmark
import benchmark.CollectionIterationBenchmark
import benchmark.ComputeBenchmark
import benchmark.EngineLifecycleBenchmark
import benchmark.ForLetBenchmark
import benchmark.ObjectEnvironmentBenchmark
import benchmark.ParsingBenchmark
import benchmark.PromiseResolveBenchmark
import benchmark.SparseArrayBenchmark
import benchmark.StandardLibraryBenchmark
import benchmark.TaggedTemplateBenchmark
import benchmark.TypedArraySetBenchmark
import com.muedsa.js.runtime.Engine
import com.muedsa.js.runtime.value.JSNumber
import com.muedsa.js.runtime.value.JSPromise
import com.muedsa.js.runtime.value.JSValue
import kotlinx.coroutines.runBlocking

/** 每个 ART 进程只初始化所选基准。保持 JVM 基准原有的引擎和 AST 复用边界。 */
internal class ArtSuite(suite: String) : AutoCloseable {
    private val bench = when (suite) {
        "compute", "numeric", "identifiers", "globals", "calls", "callforms", "expressions" ->
            ComputeBenchmark().apply { setUp() }
        "typedarray" -> TypedArraySetBenchmark().apply { setUp() }
        "loops" -> ForLetBenchmark().apply { setUp() }
        "buffers" -> ArrayBufferBenchmark().apply { setUp() }
        "sparse" -> SparseArrayBenchmark().apply { setUp() }
        "collections" -> CollectionIterationBenchmark().apply { setUp() }
        "async", "operands" -> AsyncBenchmark().apply { setUp() }
        "resolve" -> PromiseResolveBenchmark().apply { setUp() }
        "json" -> StandardLibraryBenchmark().apply { setUp() }
        "stringify" -> StandardLibraryBenchmark().apply {
            setUp()
            prepareStringify()
        }
        "objects", "members", "closures", "functions" -> ObjectEnvironmentBenchmark().apply { setUp() }
        "ownprops" -> ObjectEnvironmentBenchmark().apply {
            setUp()
            prepareOwnProperties()
        }
        "lifecycle" -> EngineLifecycleBenchmark()
        "parsing" -> ParsingBenchmark().apply { setUp() }
        "mixed" -> ParsingBenchmark().apply { prepareMixed() }
        "csv", "base64" -> {
            // 仅在真机适配器初始化时取出固定语料。解析、执行和缓存命中仍由 ParsingBenchmark 分别测量。
            val stream = checkNotNull(ArtSuite::class.java.getResourceAsStream("/libraries/$suite.js"))
            val library = stream.bufferedReader().use { it.readText() }
            ParsingBenchmark().apply {
                if (suite == "csv") prepareCsv(library) else prepareBase64(library)
            }
        }
        "templates" -> TaggedTemplateBenchmark().apply { setUp() }
        else -> error("未知基准组 $suite")
    }

    override fun close() {
        when (bench) {
            is ComputeBenchmark -> bench.tearDown()
            is TypedArraySetBenchmark -> bench.tearDown()
            is ForLetBenchmark -> bench.tearDown()
            is ArrayBufferBenchmark -> bench.tearDown()
            is SparseArrayBenchmark -> bench.tearDown()
            is CollectionIterationBenchmark -> bench.tearDown()
            is AsyncBenchmark -> bench.tearDown()
            is PromiseResolveBenchmark -> bench.tearDown()
            is StandardLibraryBenchmark -> bench.tearDown()
            is ObjectEnvironmentBenchmark -> bench.tearDown()
            is ParsingBenchmark -> bench.tearDown()
            is TaggedTemplateBenchmark -> bench.tearDown()
        }
    }

    inner class Batch(val name: String, val calls: Int, private val expected: Long) {
        // 复用结果缓冲区，避免装箱或持有整批解析树。每次调用都要校验，不能只检查最后一次。
        private val results = DoubleArray(calls)
        private val engines = if (name == "engineCreate") arrayOfNulls<Engine>(calls) else null

        private inline fun record(call: () -> Double) {
            repeat(calls) { results[it] = call() }
        }

        // 在下一次调用前读取落定结果，避免后续调用冲刷微任务，掩盖本次调用提前返回的问题。
        private fun JSValue.fulfilledNumber(): Double {
            val promise = this as JSPromise
            return if (promise.state == JSPromise.State.FULFILLED) (promise.result as JSNumber).value else Double.NaN
        }

        fun measure() = when (bench) {
            is ComputeBenchmark -> when (name) {
                "localArithmeticLoop" -> record { bench.localArithmeticLoop() }
                "cachedSumLoop" -> record { bench.cachedSumLoop() }
                "largeSumLoop" -> record { bench.largeSumLoop() }
                "largeLiteralLoop" -> record { bench.largeLiteralLoop() }
                "shortCircuitLoop" -> record { bench.shortCircuitLoop() }
                "bitwiseLoop" -> record { bench.bitwiseLoop() }
                "typedArrayBitwiseLoop" -> record { bench.typedArrayBitwiseLoop() }
                "functionCallLoop" -> record { bench.functionCallLoop() }
                "localNoCallLoop" -> record { bench.localNoCallLoop() }
                "localZeroArgCallLoop" -> record { bench.localZeroArgCallLoop() }
                "localOneArgCallLoop" -> record { bench.localOneArgCallLoop() }
                "localTwoArgCallLoop" -> record { bench.localTwoArgCallLoop() }
                "localThreeArgCallLoop" -> record { bench.localThreeArgCallLoop() }
                "localExtraArgsCallLoop" -> record { bench.localExtraArgsCallLoop() }
                "localAddCallLoop" -> record { bench.localAddCallLoop() }
                "methodCallLoop" -> record { bench.methodCallLoop() }
                "spreadCallLoop" -> record { bench.spreadCallLoop() }
                "capturedCallLoop" -> record { bench.capturedCallLoop() }
                "recursionFib" -> record { bench.recursionFib() }
                "uint8ReadLoop" -> record { bench.uint8ReadLoop() }
                "uint32ReadLoop" -> record { bench.uint32ReadLoop() }
                "uint8WriteLoop" -> record { bench.uint8WriteLoop() }
                "uint32WriteLoop" -> record { bench.uint32WriteLoop() }
                "uint8MixedLoop" -> record { bench.uint8MixedLoop() }
                "uint32MixedLoop" -> record { bench.uint32MixedLoop() }
                "localReadLoop" -> record { bench.localReadLoop() }
                "localUpdateLoop" -> record { bench.localUpdateLoop() }
                "compoundAssignmentLoop" -> record { bench.compoundAssignmentLoop() }
                "globalUpdateLoop" -> record { bench.globalUpdateLoop() }
                "globalReadLoop" -> record { bench.globalReadLoop() }
                "globalWriteLoop" -> record { bench.globalWriteLoop() }
                "globalCompoundAssignmentLoop" -> record { bench.globalCompoundAssignmentLoop() }
                else -> error(name)
            }
            is TypedArraySetBenchmark -> when (name) {
                "setSmall" -> record { bench.setSmall() }
                "setLarge" -> record { bench.setLarge() }
                "setOverlap" -> record { bench.setOverlap() }
                else -> error(name)
            }
            is ForLetBenchmark -> when (name) {
                "forLetSum" -> record { bench.forLetSum() }
                "forLetArrayRead" -> record { bench.forLetArrayRead() }
                "forLetCaptured" -> record { bench.forLetCaptured() }
                else -> error(name)
            }
            is ArrayBufferBenchmark -> when (name) {
                "bufferReserve" -> record { bench.bufferReserve() }
                "bufferTransfer" -> record { bench.bufferTransfer() }
                "bufferGrow" -> record { bench.bufferGrow() }
                else -> error(name)
            }
            is SparseArrayBenchmark -> when (name) {
                "denseAppend" -> record { bench.denseAppend() }
                "denseReverse" -> record { bench.denseReverse() }
                "sparseWrite" -> record { bench.sparseWrite() }
                "sparseAfterDense" -> record { bench.sparseAfterDense() }
                else -> error(name)
            }
            is CollectionIterationBenchmark -> when (name) {
                "collectionLookup" -> record { bench.collectionLookup() }
                "collectionChurn" -> record { bench.collectionChurn() }
                "collectionDense" -> record { bench.collectionDense() }
                "collectionFull" -> record { bench.collectionFull() }
                "collectionDropShort" -> record { bench.collectionDropShort() }
                "collectionDropLong" -> record { bench.collectionDropLong() }
                "collectionBreak" -> record { bench.collectionBreak() }
                else -> error(name)
            }
            is AsyncBenchmark -> when (name) {
                "promiseChain" -> record { bench.promiseChain().fulfilledNumber() }
                "asyncAwait" -> record { bench.asyncAwait().fulfilledNumber() }
                "awaitLeftOperand" -> record { bench.awaitLeftOperand().fulfilledNumber() }
                "awaitRightOperand" -> record { bench.awaitRightOperand().fulfilledNumber() }
                "microtaskStorm" -> record { bench.microtaskStorm().fulfilledNumber() }
                else -> error(name)
            }
            is PromiseResolveBenchmark -> when (name) {
                "resolvePrimitive" -> record { bench.resolvePrimitive().fulfilledNumber() }
                "resolveExisting" -> record { bench.resolveExisting().fulfilledNumber() }
                "awaitPrimitive" -> record { bench.awaitPrimitive().fulfilledNumber() }
                else -> error(name)
            }
            is StandardLibraryBenchmark -> when (name) {
                "jsonParse" -> record { (bench.jsonParse() as JSNumber).value }
                "jsonParseNumbers" -> record { (bench.jsonParseNumbers() as JSNumber).value }
                "jsonParseRecords" -> record { (bench.jsonParseRecords() as JSNumber).value }
                "jsonParseReviver" -> record { (bench.jsonParseReviver() as JSNumber).value }
                "jsonStringify" -> record { (bench.jsonStringify() as JSNumber).value }
                "stringifyWide", "stringifyWidePretty", "stringifyArray", "stringifyArrayPretty",
                "stringifyDeep", "stringifyDeepPretty" -> record { bench.stringify(name) }
                else -> error(name)
            }
            is ObjectEnvironmentBenchmark -> when (name) {
                "objectCreate" -> record { (bench.objectCreate() as JSNumber).value }
                "propertyGet", "propertyGetBatch" -> record { (bench.propertyGet() as JSNumber).value }
                "propertySet", "propertySetBatch" -> record { (bench.propertySet() as JSNumber).value }
                "propertySwitch" -> record { (bench.propertySwitch() as JSNumber).value }
                "closureLookup", "closureLookupBatch" -> record { (bench.closureLookup() as JSNumber).value }
                "createUnusedFunctions" -> record { (bench.createUnusedFunctions() as JSNumber).value }
                "createAndCallFew" -> record { (bench.createAndCallFew() as JSNumber).value }
                "createAndCallAll" -> record { (bench.createAndCallAll() as JSNumber).value }
                "emptyObjects", "firstPropertyWrite", "onePropertyObjects", "fourPropertyObjects",
                "denseArrayObjects", "parseArrayRows" -> record { (bench.ownProperties(name) as JSNumber).value }
                else -> error(name)
            }
            is EngineLifecycleBenchmark -> when (name) {
                "engineCreate" -> repeat(calls) { engines!![it] = bench.engineCreate() }
                "engineCreateClose" -> record { if (bench.engineCreateClose()) 1.0 else 0.0 }
                "engineRunAndClose" -> record { bench.engineRunAndClose() }
                else -> error(name)
            }
            is ParsingBenchmark -> when (name) {
                "parseOnly" -> record { bench.parseOnly().body.size.toDouble() }
                "runSource", "mixedSource", "csvSource", "base64Source" -> record { bench.runSource() }
                "runParsed", "mixedParsed", "csvParsed", "base64Parsed" -> record { bench.runParsed() }
                "runCached", "mixedCached", "csvCached", "base64Cached" -> record { bench.runCached() }
                else -> error(name)
            }
            is TaggedTemplateBenchmark -> when (name) {
                "templateFirst" -> record { bench.templateFirst() }
                "templateAfterSource" -> record { bench.templateAfterSource() }
                "templateAfterParsed" -> record { bench.templateAfterParsed() }
                else -> error(name)
            }
            else -> error("未知基准 $bench")
        }

        fun verify(): Long {
            // 仅创建场景的关闭操作放在计时和 ART 计数区间外。
            if (engines != null) runBlocking {
                repeat(calls) {
                    val engine = checkNotNull(engines[it])
                    results[it] = if (engine.eventLoop.isClosed) 0.0 else 1.0
                    engine.close()
                    engines[it] = null
                }
            }
            results.forEachIndexed { i, value ->
                check(value == expected.toDouble()) { "$name[$i] 期望 $expected，实际 $value" }
            }
            return results.last().toLong()
        }
    }
}
