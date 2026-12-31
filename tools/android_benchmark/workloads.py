"""真机场景清单。每批调用次数固定，避免短操作的分配量低于 ART 计数器的更新粒度。"""

from typing import NamedTuple

# 复用 librarySmoke 的固定语料。缺文件或内容不匹配时不允许替换版本继续测量。
LIBRARIES = {
    "csv": {
        "file": "d3-dsv.js",
        "url": "https://cdn.jsdelivr.net/npm/d3-dsv@3.0.1/dist/d3-dsv.min.js",
        "sha256": "22bcd87366b79d391fbe0032a309bf58a98819d54230271c70fb73f98db2e952",
    },
    "base64": {
        "file": "base64-js.js",
        "url": "https://cdn.jsdelivr.net/npm/base64-js@1.5.1/base64js.min.js",
        "sha256": "d2e82495607abf54f16e21de04d90ba9ce1605451667d88425babece988f148b",
    },
}

SOURCES = {
    "compute": "ComputeBenchmark.kt",
    "expressions": "ComputeBenchmark.kt",
    "calls": "ComputeBenchmark.kt",
    "callforms": "ComputeBenchmark.kt",
    "spread": "ComputeBenchmark.kt",
    "numeric": "ComputeBenchmark.kt",
    "identifiers": "ComputeBenchmark.kt",
    "globals": "ComputeBenchmark.kt",
    "typedarray": "TypedArraySetBenchmark.kt",
    "loops": "ForLetBenchmark.kt",
    "buffers": "ArrayBufferBenchmark.kt",
    "sparse": "SparseArrayBenchmark.kt",
    "collections": "CollectionIterationBenchmark.kt",
    "async": "AsyncBenchmark.kt",
    "operands": "AsyncBenchmark.kt",
    "resolve": "PromiseResolveBenchmark.kt",
    "objects": "ObjectEnvironmentBenchmark.kt",
    "members": "ObjectEnvironmentBenchmark.kt",
    "closures": "ObjectEnvironmentBenchmark.kt",
    "functions": "ObjectEnvironmentBenchmark.kt",
    "json": "StandardLibraryBenchmark.kt",
    "stringify": "StandardLibraryBenchmark.kt",
    "lifecycle": "EngineLifecycleBenchmark.kt",
    "parsing": "ParsingBenchmark.kt",
    "mixed": "ParsingBenchmark.kt",
    "csv": "ParsingBenchmark.kt",
    "base64": "ParsingBenchmark.kt",
    "templates": "TaggedTemplateBenchmark.kt",
}


class Case(NamedTuple):
    suite: str
    title: str
    calls: int
    expected: int


def cases(n):
    # n 只替换 ComputeBenchmark 的循环常量，位运算每连续 16 次恰好累加 1920。
    if n not in (10000, 20000, 50000, 100000):
        raise ValueError("不支持的计算循环次数")
    # 全局变量和 TypedArray 读取在两万轮时出现过 ART 分配计数不递增。
    # 读、写每批至少四万轮，分配较少的复合赋值再加大批次，先写后读每轮已访问两次。
    access_calls = (40000 + n - 1) // n
    compound_calls = (50000 + n - 1) // n
    mixed_calls = (20000 + n - 1) // n
    slot_sum = (n // 256) * sum(range(256)) + sum(range(n % 256))

    def write_checksum(mask):
        # 256 个槽位最后一次写入对应最后 256 个下标，即使末轮未写满也是如此。
        return sum(((-1 - i) & mask) * (i % 256 + 1) for i in range(n - 256, n))

    return {
        "localArithmeticLoop": Case("compute", "局部算术", 1, n * (n - 1) // 2),
        "bitwiseLoop": Case("compute", "位运算", 1, 120 * n),
        "typedArrayBitwiseLoop": Case("compute", "TypedArray 位运算", 1, 120 * n),
        "functionCallLoop": Case("compute", "函数调用", 1, n),
        "cachedSumLoop": Case("expressions", "中间和命中小整数缓存", mixed_calls, 4096 + slot_sum + n),
        "largeSumLoop": Case("expressions", "中间和超出缓存", mixed_calls, 4096 + slot_sum + n * 4096),
        "largeLiteralLoop": Case("expressions", "大数值字面量", mixed_calls, 4096 + slot_sum + n * 4096),
        # 偶数位置贡献 2，前 n/2 个奇数之和为 (n/2)^2。
        "shortCircuitLoop": Case("expressions", "逻辑短路", mixed_calls, n + (n // 2) ** 2),
        # 直接调用使用相同的局部循环和常量返回值。无调用对照分配较少，加大批次。
        "localNoCallLoop": Case("calls", "局部加一（无调用）", access_calls, n),
        "localZeroArgCallLoop": Case("calls", "局部 0 实参", mixed_calls, n),
        "localOneArgCallLoop": Case("calls", "局部 1 实参", mixed_calls, n),
        "localTwoArgCallLoop": Case("calls", "局部 2 实参", mixed_calls, n),
        "localThreeArgCallLoop": Case("calls", "局部 3 实参", mixed_calls, n),
        "localExtraArgsCallLoop": Case("calls", "局部 2 实参无形参", mixed_calls, n),
        "localAddCallLoop": Case("calls", "局部双参加法", mixed_calls, n),
        "methodCallLoop": Case("callforms", "方法调用", mixed_calls, n),
        "spreadCallLoop": Case("callforms", "展开调用", 1, 6 * n),
        "capturedCallLoop": Case("callforms", "读取上次调用的闭包", 1, n * (n - 1) // 2),
        "recursionFib": Case("callforms", "递归 fib(20)", 1, 6765),
        # 与 callforms 的展开调用使用相同的全局求和循环。其余场景固定输入和循环次数。
        "directSum3": Case("spread", "直接调用三参求和", mixed_calls, 6 * n),
        "multipleSpreadCall": Case("spread", "多段展开 · 调用实参", 1, 4096 * 123),
        "multipleSpreadArray": Case("spread", "多段展开 · 数组字面量", 1, 4096 * 123),
        "longSpreadCall": Case("spread", "长数组 · 调用实参", 2, 4095),
        "longSpreadArray": Case("spread", "长数组 · 数组字面量", 2, 4096 + 3 * 2048 + 5 * 4095),
        "customSpreadCall": Case("spread", "自定义迭代器 · 调用实参", 1, 1024 * 123),
        "customSpreadArray": Case("spread", "自定义迭代器 · 数组字面量", 1, 1024 * 123),
        "uint8ReadLoop": Case("numeric", "Uint8Array 读取", access_calls, slot_sum),
        "uint32ReadLoop": Case("numeric", "Uint32Array 读取", access_calls, n * 2**31 + slot_sum),
        "uint8WriteLoop": Case("numeric", "Uint8Array 写入", access_calls, write_checksum(0xff)),
        "uint32WriteLoop": Case("numeric", "Uint32Array 写入", access_calls, write_checksum(0xffffffff)),
        "uint8MixedLoop": Case("numeric", "Uint8Array 先写后读", mixed_calls, 255 * n - slot_sum),
        "uint32MixedLoop": Case("numeric", "Uint32Array 先写后读", mixed_calls, 0xffffffff * n - n * (n - 1) // 2),
        "localReadLoop": Case("identifiers", "局部变量读取", 1, n * 10),
        "localUpdateLoop": Case("identifiers", "局部变量自增", 1, n),
        "compoundAssignmentLoop": Case("identifiers", "局部变量复合赋值", 1, n * (n - 1) // 2),
        "globalUpdateLoop": Case("identifiers", "全局变量自增", 1, n),
        "globalReadLoop": Case("globals", "全局变量读取", access_calls, n * 10),
        "globalWriteLoop": Case("globals", "全局变量写入", access_calls, 2 * (n - 1)),
        "globalCompoundAssignmentLoop": Case("globals", "全局变量复合赋值", compound_calls, n * (n - 1) // 2),
        # 批量复制消除了整段临时数组。放大批次以跨过 ART 计数更新间隔，
        # 同时限制 256 KiB 场景的调用数，给逐字节复制的旧版本留出运行时间。
        "setSmall": Case("typedarray", "Uint8Array.set 64 B", 512, 42),
        "setLarge": Case("typedarray", "Uint8Array.set 256 KiB", 384, 42),
        "setOverlap": Case("typedarray", "Uint8Array.set 64 KiB 向右重叠", 512, 42),
        # 单次一万轮仍出现 ART 分配计数未递增，合并四次独立执行，逐次校验返回值。
        "forLetSum": Case("loops", "for (let) 求和", 4, 49_995_000),
        "forLetArrayRead": Case("loops", "for (let) 数组读取", 4, 45_000),
        "forLetCaptured": Case("loops", "for (let) 闭包捕获", 4, 49_995_000),
        # 大数组场景曾读到不递增的分配计数。按单次分配量估算，让每批累计分配跨过 192 MiB 的测试堆上限。
        "bufferReserve": Case("buffers", "ArrayBuffer 64 KiB，上限 1 MiB", 2560, 65536 + 1048576 + 42),
        "bufferTransfer": Case("buffers", "ArrayBuffer 256 KiB 等长转移", 768, 42),
        "bufferGrow": Case("buffers", "ArrayBuffer 32 KiB 逐步增至 256 KiB", 768, 262144 + 42),
        # 先测连续写入，避免对照场景受大空洞分配和随后的 GC 影响。
        "denseAppend": Case("sparse", "数组连续写入 1024 项", 16, 1024 + 1023),
        "denseReverse": Case("sparse", "数组逆序填满 1024 项", 16, 1024 + 1023),
        "sparseWrite": Case("sparse", "空数组写入索引 32767", 256, 32768 + 42),
        # 前缀场景 96 次调用时曾遇到分配计数未递增，加倍以延长计数窗口。
        "sparseAfterDense": Case("sparse", "2048 项后写入索引 1000001", 192, 1_000_002 + 42),
        "collectionLookup": Case("collections", "Map.get 与 Set.has", 2, 64 * sum(range(1, 65))),
        "collectionChurn": Case("collections", "Map 与 Set 普通增删", 2, 2),
        "collectionDense": Case("collections", "连续遍历 64 项", 4, 16 * 2 * sum(range(64))),
        # 每次调用完整遍历两种集合各 256 次。准备阶段先固定迭代方式和历史增删轮数。
        "collectionFull": Case("collections", "完整遍历后增删 10000 轮", 8, 256 * 43),
        "collectionDropShort": Case("collections", "丢弃迭代器后增删 1000 轮", 8, 256 * 43),
        "collectionDropLong": Case("collections", "丢弃迭代器后增删 10000 轮", 8, 256 * 43),
        "collectionBreak": Case("collections", "提前退出后增删 10000 轮", 8, 256 * 43),
        "promiseChain": Case("async", "Promise 链", 16, 100),
        "asyncAwait": Case("async", "async/await", 16, 4950),
        "microtaskStorm": Case("async", "独立微任务", 2, 1000),
        "awaitLeftOperand": Case("operands", "左操作数 await", 32, 4950),
        "awaitRightOperand": Case("operands", "右操作数 await", 32, 4950),
        "resolvePrimitive": Case("resolve", "Promise.resolve 原始值", 32, 99),
        "resolveExisting": Case("resolve", "Promise.resolve 已有 Promise", 32, 42),
        "awaitPrimitive": Case("resolve", "直接 await 原始值", 16, 4950),
        "objectCreate": Case("objects", "对象字面量", 512, 6),
        "propertyGet": Case("objects", "属性读取", 8, 1000),
        "propertySet": Case("objects", "属性写入", 8, 999),
        "closureLookup": Case("objects", "闭包变量查找", 4, 10000),
        # 独立放大属性读写批次，保留 objects 原有的调用数和顺序。
        "propertyGetBatch": Case("members", "固定对象读取", 40, 1000),
        "propertySetBatch": Case("members", "固定对象写入", 40, 999),
        "propertySwitch": Case("members", "交替对象读写", 24, 1 + 2 + 998 * 997 // 2 + 998 * 2 + 999 * 3),
        # 对象组的短批次多次遇到 ART 分配计数未递增。单独放大闭包批次，保留原有对象组口径。
        "closureLookupBatch": Case("closures", "闭包变量查找", 32, 10000),
        # 每次都保留 8192 个三形参函数。被选中的函数各调用一次，校验数组长度与返回值之和。
        "createUnusedFunctions": Case("functions", "创建 8192 个函数，不调用", 1, 8192),
        "createAndCallFew": Case("functions", "创建后首次调用其中 8 个", 1, 8192 + 8 * 3 + 1024 * sum(range(8))),
        "createAndCallAll": Case("functions", "创建后首次调用全部函数", 1, 8192 + 8192 * 3 + sum(range(8192))),
        # 小对象重复解析 100 次。回调另累计原文长度，数字 5 个、带引号字符串 2 个和 true、false、null。
        "jsonParse": Case("json", "小对象解析 100 次", 12, 100 * 5),
        "jsonParseNumbers": Case("json", "解析 10000 个数字", 2, 10000 + 4999 + 9999),
        "jsonParseRecords": Case("json", "解析 2000 个五字段对象", 1, 2000 + 1000 + 1999 + 5),
        "jsonParseReviver": Case("json", "小对象带 reviver 解析 100 次", 1, 100 * (5 + 5 + 2 * 3 + 4 + 5 + 4)),
        "jsonStringify": Case("stringify", "小对象序列化 100 次", 12, 100 * 61),
        # 单缓冲区减少了临时分配。加大批次，降低 ART 分配计数在短批次内不更新的概率。
        "stringifyWide": Case("stringify", "宽对象紧凑输出", 48, 23381),
        "stringifyWidePretty": Case("stringify", "宽对象缩进输出", 48, 27478),
        "stringifyArray": Case("stringify", "长数组紧凑输出", 10, 26069),
        "stringifyArrayPretty": Case("stringify", "长数组缩进输出", 10, 38358),
        "stringifyDeep": Case("stringify", "深层嵌套紧凑输出", 160, 770),
        "stringifyDeepPretty": Case("stringify", "深层嵌套缩进输出", 64, 9122),
        "engineCreate": Case("lifecycle", "创建引擎", 8, 1),
        "engineCreateClose": Case("lifecycle", "创建并关闭", 8, 1),
        "engineRunAndClose": Case("lifecycle", "创建、执行并关闭", 8, 7),
        "parseOnly": Case("parsing", "仅解析", 512, 3),
        "runSource": Case("parsing", "源码执行", 32, 4950),
        "runParsed": Case("parsing", "复用 AST", 32, 4950),
        "runCached": Case("parsing", "命中解析缓存", 32, 4950),
        # 同一套输入分别执行预解析 AST、禁用缓存的源码、命中缓存的源码。
        # 校验值独立于计算组循环次数。短库负载合并多次调用以跨过 ART 分配计数更新间隔。
        "mixedParsed": Case("mixed", "混合脚本 · 复用 AST", 1, 12869952),
        "mixedSource": Case("mixed", "混合脚本 · 源码无缓存", 1, 12869952),
        "mixedCached": Case("mixed", "混合脚本 · 缓存命中", 1, 12869952),
        "csvParsed": Case("csv", "d3-dsv · 复用 AST", 3, 111444),
        "csvSource": Case("csv", "d3-dsv · 源码无缓存", 3, 111444),
        "csvCached": Case("csv", "d3-dsv · 缓存命中", 3, 111444),
        "base64Parsed": Case("base64", "base64-js · 复用 AST", 5, 16864172),
        "base64Source": Case("base64", "base64-js · 源码无缓存", 5, 16864172),
        "base64Cached": Case("base64", "base64-js · 缓存命中", 5, 16864172),
        # 每次在同一站点求值 1000 次，返回与准备阶段模板对象相同的次数。
        "templateFirst": Case("templates", "首个标签模板站点", 8, 1000),
        "templateAfterSource": Case("templates", "2048 个临时源码站点后", 8, 1000),
        "templateAfterParsed": Case("templates", "2048 个预解析站点后", 8, 1000),
    }


def select(manifest, suites):
    if not suites or len(set(suites)) != len(suites) or not set(suites) <= SOURCES.keys():
        raise ValueError("基准组为空、重复或未知")
    if "harnesses" not in manifest:
        if list(suites) != ["compute"]:
            raise ValueError("旧 DEX 只支持 compute，请重新构建")
    elif not set(suites) <= manifest["harnesses"].keys():
        raise ValueError("构建清单缺少所选基准的源码摘要")
    for suite in suites:
        if suite in LIBRARIES and manifest.get("libraries", {}).get(suite) != LIBRARIES[suite]:
            raise ValueError(f"{suite} 缺少匹配的真实库，请用 --libraries 重新构建")
    catalog = cases(manifest["iterations"])
    return {name: case for suite in suites for name, case in catalog.items() if case.suite == suite}


def schedule(manifest, cycles, suites):
    count = len(manifest["builds"])
    if not 1 <= count <= 3 or not 1 <= cycles <= 10:
        raise ValueError("只支持 1 至 3 个版本、1 至 10 轮")
    catalog = select(manifest, suites)
    groups = []
    for suite in suites:
        jobs = {name: case for name, case in catalog.items() if case.suite == suite}
        # 旧探针只接收方法名。新探针逐批回传调用数和实际结果，报告端独立校验。
        args = ([suite, *(f"{name}:{c.calls}:{c.expected}" for name, c in jobs.items())]
                if "harnesses" in manifest else list(jobs))
        groups.append(" ".join(args))
    # 相邻两组互为逆序。A/A 使用相同位置顺序，始终加载最后一个提交的同一份 DEX。
    orders = ("012", "210", "120", "021", "201", "102") if count == 3 else ("01", "10") * 3
    for phase in (["aa", "compare"] if count > 1 else ["aa"]):
        for block, order in enumerate(orders * cycles, 1):
            # 每个基准组独占进程，同组的版本紧邻执行。
            for group in groups:
                for slot in order:
                    build = count - 1 if phase == "aa" else int(slot)
                    yield f"{phase} {block} {slot} {build} {group}"
