# 桌面 JVM 性能历史

[返回性能基线与复测方法](../PERFORMANCE.md) · [解释器优化原理](../ARCHITECTURE.md#9-性能优化的观察点)

这里保留原架构文档第 9 节的本机 JVM 记录。表中的对照只在各自的测量条件下成立。不同轮次的后台负载、CPU 频率、迭代次数和 JIT 状态可能不同，不能直接相减，也不能和 Android 真机数据拼成一条趋势线。历史记录未给出提交号或误差区间的地方保留原有精度。

目前的 JVM 套件覆盖引擎生命周期、解析与缓存、解释器吞吐、对象与环境、异步与事件循环、标准库、集合、模块和计算型负载。可在仓库根目录按类名复测一组。

```powershell
.\gradlew.bat :vibe-js-core:benchmarkEnvironment :vibe-js-core:jvmBenchmarkBenchmark -PbenchmarkFilter=ComputeBenchmark
```

环境信息和 JMH 原始数据留在 `vibe-js-core/build/reports/benchmarks/`。复测时记录提交、JDK、CPU、堆与 GC 参数，结合完整的 JMH 误差区间判断变化。

## 2026-11-04 · 解释器吞吐

B1 基线使用本机 JDK 17、12 核、G1，预热 2 × 300 ms，测量 10 × 300 ms。吞吐量越高越好。

| 场景 | `Engine.run`（含解析） | 预解析执行 |
|---|---:|---:|
| 算术 `1 + 2 * 3` | ~142,000 ops/s | ~363,000 ops/s |
| 字符串/对象拼接 | ~95,000 ops/s | ~202,000 ops/s |
| 函数调用 | ~95,000 ops/s | ~271,000 ops/s |
| 100 次数组 push 循环 | ~6,200 ops/s | ~7,100 ops/s |

B1 的集合操作在 1k、10k 和 100k 三种规模下基本持平。Map 的 `get` 约 6–11 ns、`has` 约 4–6 ns、`set` 约 18–19 ns，读取 `size` 约 0.02 ns/次。

## 2026-11-08 · S5 回归观察

相对 B1，数组循环的吞吐量下降，其余三项的耗时上升。以下保留当时记录的变化方向。

| 指标 | 变化 |
|---|---:|
| `propertyGet` | **+12.7%** |
| `propertySet` | **+9.6%** |
| 数组循环 | **−19%** |
| `engineCreate` | **+37%** |

当时待排查的路径包括全局标识符双重查找、`getPropertyFrom` 和 `putProperty` 每层的 Proxy 与 TypedArray 分支，以及 `CoreBuiltins` 安装成本。B1 的七组脚本基准未单独覆盖 Generator、BigInt、TypedArray 和 Proxy。

## 2026-11-10 · S5.2 全量复测

Windows 10 amd64、12 逻辑核、JDK 21.0.12.1、最大堆 4 GB、G1。预热 2 × 300 ms，测量 3 或 10 × 300 ms。

| 指标 | 本次观测 |
|---|---:|
| `InterpreterBenchmark.arithmetic` | 143,764 ops/s |
| `InterpreterBenchmark.arrayLoop` | 5,019.5 ops/s |
| `InterpreterBenchmark.functionCall` | 96,940.9 ops/s |
| `ParsingBenchmark.parseOnly` | 8.986 us/op |
| `ParsingBenchmark.runSource` | 280.904 us/op |
| `ObjectEnvironmentBenchmark.propertyGet` | 2,427.081 us/op |
| `ObjectEnvironmentBenchmark.propertySet` | 2,526.619 us/op |
| `EngineLifecycleBenchmark.engineCreate` | 128.659 us/op |
| `ModuleBenchmark.runModule`（入口 + 一个依赖） | 28.307 us/op（min 15.596，max 44.925，预热短、波动大） |

本机空闲时波动约 ±10%，高负载会明显压低吞吐量。小脚本中解析约占算术场景总成本的 60%。使用 `Engine(parseCacheSize = N)` 重复 `run(source)`，算术约 366,000 ops/s，数组 push 循环约 7,100 ops/s，接近复用 AST 的结果。数组循环受语句执行和 `push` 调用影响更大。

## 2026-12-04 · 计算型负载

使用 Windows 10 amd64、JDK 21.0.12.1、12 逻辑核、最大堆 4 GB、G1。关闭多余应用和 Gradle、Kotlin 守护进程，使用 `--no-daemon`，预热 5 × 500 ms，测量 5 × 2 s。

`ComputeBenchmark` 复用已解析的 AST 和在初始化阶段创建的数组、对象。循环场景每次执行 100,000 次迭代，递归单独执行 `fib(20)`。以下均为单次操作耗时，越低越好。历史对照表中负值表示耗时下降。

| 场景 | 本次 |
|---|---:|
| `arithmeticLoop` | 125.1 ms/op |
| `arrayReadLoop` | 136.2 ms/op |
| `arrayWriteLoop` | 138.8 ms/op |
| `localUpdateLoop` | 52.7 ms/op |
| `globalUpdateLoop` | 54.9 ms/op |
| `compoundAssignmentLoop` | 125.4 ms/op |
| `zeroArgCallLoop` | 153.1 ms/op |
| `oneArgCallLoop` | 167.5 ms/op |
| `functionCallLoop`（2 参数） | 174.9 ms/op |
| `threeArgCallLoop` | 212.1 ms/op |
| `spreadCallLoop` | 420.7 ms/op |
| `localArithmeticLoop` | 116.2 ms/op |
| `localArrayReadLoop` | 136.6 ms/op |
| `localReadLoop` | 171.9 ms/op |
| `methodCallLoop` | 179.1 ms/op |
| `closureCreateLoop` | 159.7 ms/op |
| `mixedLoop` | 856.1 ms/op |
| `objectPropertyReadLoop` | 127.6 ms/op |
| `objectPropertyWriteLoop` | 120.8 ms/op |
| `recursionFib`（`fib(20)`） | 22.9 ms/op |

### 调用帧第二阶段（2026-12-04）

| 场景 | 优化前 | 优化后 | 变化 |
|---|---:|---:|---:|
| `zeroArgCallLoop` | 164.6 ms/op | 153.1 ms/op | −7.0% |
| `oneArgCallLoop` | 174.7 ms/op | 167.5 ms/op | −4.1% |
| `functionCallLoop` | 184.6 ms/op | 174.9 ms/op | −5.3% |
| `methodCallLoop` | 187.8 ms/op | 179.1 ms/op | −4.6% |
| `closureCreateLoop` | 167.9 ms/op | 159.7 ms/op | −4.9% |
| `recursionFib` | 23.7 ms/op | 22.9 ms/op | −3.3% |
| `mixedLoop` | 858.7 ms/op | 856.1 ms/op | −0.3% |

无参数简单函数复用闭包环境，用户函数调用只保留一次执行预算检查，并按下标绑定参数。无参数调用改善最明显，混合负载的变化落在噪声范围内。

### 属性写缓存（2026-12-03）

| 场景 | 缓存前 | 缓存后 | 变化 |
|---|---:|---:|---:|
| `objectPropertyWriteLoop` | 180.9 ms/op | 124.5 ms/op | −31.2% |
| `mixedLoop` | 927.7 ms/op | 858.7 ms/op | −7.4% |
| `objectPropertyReadLoop` | 132.9 ms/op | 130.4 ms/op | −1.9% |
| `functionCallLoop` | 186.5 ms/op | 184.6 ms/op | −1.0% |

缓存命中时可跳过重复的描述符、可写性和原型链检查。`mixedLoop` 也包含该写入路径，其余两项变化较小。

### 环境槽位和标识符更新（2026-12-02 至 12-03）

| 场景 | 12-02 | 12-03 | 变化 |
|---|---:|---:|---:|
| `arithmeticLoop` | 203.2 ms/op | 125.8 ms/op | −38.1% |
| `arrayReadLoop` | 223.2 ms/op | 139.3 ms/op | −37.6% |
| `arrayWriteLoop` | 186.0 ms/op | 146.2 ms/op | −21.4% |
| `zeroArgCallLoop` | 234.9 ms/op | 160.1 ms/op | −31.8% |
| `oneArgCallLoop` | 247.4 ms/op | 169.4 ms/op | −31.5% |
| `functionCallLoop` | 291.8 ms/op | 186.5 ms/op | −36.1% |
| `threeArgCallLoop` | 288.0 ms/op | 216.1 ms/op | −25.0% |
| `spreadCallLoop` | 512.9 ms/op | 448.5 ms/op | −12.6% |
| `localArithmeticLoop` | 137.9 ms/op | 121.0 ms/op | −12.2% |
| `localArrayReadLoop` | 161.2 ms/op | 140.2 ms/op | −13.0% |
| `localReadLoop` | 191.0 ms/op | 179.9 ms/op | −5.8% |
| `methodCallLoop` | 274.5 ms/op | 182.6 ms/op | −33.5% |
| `closureCreateLoop` | 239.3 ms/op | 165.5 ms/op | −30.8% |
| `mixedLoop` | 988.5 ms/op | 927.7 ms/op | −6.1% |
| `objectPropertyReadLoop` | 215.3 ms/op | 132.9 ms/op | −38.3% |
| `objectPropertyWriteLoop` | 205.6 ms/op | 180.9 ms/op | −12.0% |
| `recursionFib`（`fib(20)`） | 25.6 ms/op | 23.9 ms/op | −6.4% |

标识符更新与复合赋值复用绑定缓存，声明式环境移除重复的绑定表并按需分配槽位。所有循环都包含 `index++`，因此读写和函数调用场景也会受益。`localUpdateLoop` 与 `globalUpdateLoop` 可以单独观察标识符更新。

## 较早的阶段对照

各表沿用该阶段的前后测量。与 12 月的复测相比，系统负载与 CPU 频率已有变化。

### 全局对象读取缓存与属性值原地更新（2026-12-02 之前）

| 场景 | 缓存前 | 缓存后 | 变化 |
|---|---:|---:|---:|
| `arithmeticLoop` | 219.2 ms/op | 211.8 ms/op | −3.4% |
| `arrayReadLoop` | 248.1 ms/op | 227.5 ms/op | −8.3% |
| `arrayWriteLoop` | 193.4 ms/op | 193.3 ms/op | −0.1% |
| `methodCallLoop` | 290.6 ms/op | 285.8 ms/op | −1.7% |
| `objectPropertyWriteLoop` | 225.9 ms/op | 220.4 ms/op | −2.4% |

`mixedLoop` 混合全局读取、局部槽位、数组索引、对象读写、普通函数调用和方法调用，适合排查缓存污染与未命中。展开调用需要额外收集迭代器结果，`spreadCallLoop` 只与自身历史结果对照。

### 局部变量槽位读写

| 场景 | 槽位化前 | 槽位化后 | 变化 |
|---|---:|---:|---:|
| `localArithmeticLoop` | 149.7 ms/op | 125.4 ms/op | −16.2% |
| `localArrayReadLoop` | 177.9 ms/op | 141.5 ms/op | −20.5% |

### 函数调用与属性读取

| 场景 | 优化前 | 优化后 | 变化 |
|---|---:|---:|---:|
| `functionCallLoop` | 392.4 ms/op | 287.4 ms/op | −26.8% |
| `recursionFib`（`fib(20)`） | 37.2 ms/op | 24.9 ms/op | −33.0% |
| `objectPropertyReadLoop` | 228.6 ms/op | 218.0 ms/op | −4.6% |

### 连续数组存储

| 场景 | packed 前 | packed 后 | 变化 |
|---|---:|---:|---:|
| `arithmeticLoop` | 212.1 ms/op | 203.6 ms/op | −4.0% |
| `arrayReadLoop` | 311.1 ms/op | 234.2 ms/op | −24.7% |
| `arrayWriteLoop` | 314.4 ms/op | 196.8 ms/op | −37.4% |
| `functionCallLoop` | 378.7 ms/op | 364.8 ms/op | −3.7% |
| `objectPropertyReadLoop` | 227.9 ms/op | 218.0 ms/op | −4.3% |
| `objectPropertyWriteLoop` | 255.7 ms/op | 228.1 ms/op | −10.8% |
| `recursionFib`（`fib(20)`） | 43.1 ms/op | 35.2 ms/op | −18.3% |

密集元素改为连续存储，普通数组读写跳过稀疏描述符表。解释器可直接识别数值索引，省去先转字符串再解析的开销。
