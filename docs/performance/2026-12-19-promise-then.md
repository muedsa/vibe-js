# 2026-12-19 · Promise.prototype.then 的分配与执行耗时

[性能基线与复测方法](../PERFORMANCE.md) · [上一轮 Promise.resolve 优化](2026-12-19-promise-resolve.md) · [异步基准](../../vibe-js-core/src/jvmBenchmark/kotlin/AsyncBenchmark.kt)

**小米 9 SE 上，100 级 Promise 链的累计分配中位数从 722 KiB 降至 510 KiB，1,000 个独立微任务从 7,456 KiB 降至 5,336 KiB。** 预热 40 批和 50 批时，两项负载的配对耗时降幅分别为 28.16% / 25.67% 和 31.69% / 29.56%。两项在各自的 12 组对照中都更快。100 次 `await Promise.resolve(i)` 的分配中位数保持在 275 KiB，耗时没有稳定改善的证据。

## 改动与测量范围

| 版本 | 引擎提交 | 用途 |
|---|---|---|
| A | `5665e193e0b5498ba552d30f7003621a9a2b5eea` | 上次归档后的基线，测试包与 `f934df6` 相同 |
| B | `8bb851684d4ba0c09a71401b92590b4c490a4baf` | 减少原生 `Promise.prototype.then` 的临时分配 |

[Promise.prototype.then](../../vibe-js-core/src/commonMain/kotlin/com/muedsa/js/builtins/PromiseBuiltins.kt) 仍先读取 `constructor` 和 `Symbol.species`。选出的构造器是当前引擎的原生 Promise 且调用深度足够时，[运行时](../../vibe-js-core/src/commonMain/kotlin/com/muedsa/js/runtime/PromiseSupport.kt)直接创建子 Promise 并登记回调，省去能力记录和 executor、resolve、reject 三个临时函数。其他构造器和深度不足的调用沿用原路径。

[解释器](../../vibe-js-core/src/commonMain/kotlin/com/muedsa/js/runtime/Interpreter.kt)保留构造与执行器的检查点，落定子 Promise 时保留匿名原生调用帧。回调返回对象时，读取 `then` 的 getter 仍受相同深度限制。新增测试覆盖[构造与落定顺序](../../vibe-js-core/src/commonTest/kotlin/com/muedsa/js/PhaseCPromiseTest.kt)、[步数和调用深度](../../vibe-js-core/src/commonTest/kotlin/com/muedsa/js/RuntimeLimitsTest.kt)以及[对象分配预算](../../vibe-js-core/src/commonTest/kotlin/com/muedsa/js/ResourceLimitsTest.kt)。

两版共用 `8bb8516` 的 `async` 基准和探针。每进程按下表顺序执行，复用预解析 AST，计时包含执行脚本和清空微任务。探针核对每次调用的最终结果。

| 场景 | 每次调用的工作 | 调用/批 | 预期结果 |
|---|---|---:|---:|
| Promise 链 | 从 `Promise.resolve(0)` 开始串联 100 个加一回调 | 16 | 100 |
| async/await | 依次执行 100 次 `await Promise.resolve(i)` 并求和 | 16 | 4,950 |
| 独立微任务 | 1,000 次 `Promise.resolve(i).then(...)`，各回调独立排队 | 2 | 1,000 |

## 两轮配对结果

每轮先用 B 的同一份 DEX 做 6 组 A/A，再按 AB、BA 交替做 6 组版本对照。每个位置启动一个新 ART 进程，每个场景预热后采 20 批。降幅按组内两进程的正式批次均值计算 `100 × (1 − B / A)`，取 6 组中位数。正值表示减少，A/A 列为 6 组差异绝对值的最大值。配对降幅与直接相除两版的耗时中位数口径不同，详见[统计方法](../PERFORMANCE.md#如何判断改善或回退)。

| 预热批数 | 场景 | A/A 耗时最大 | 耗时降幅 | 更快组数 | A/A 分配最大 | 分配降幅 |
|---:|---|---:|---:|---:|---:|---:|
| 40 | Promise 链 | 5.36% | 28.16% | 6/6 | 0.044% | 29.32% |
| 40 | async/await | 1.97% | 3.33% | 6/6 | 0.191% | 0.02% |
| 40 | 独立微任务 | 12.80% | 31.69% | 6/6 | 0.060% | 28.42% |
| 50 | Promise 链 | 12.42% | 25.67% | 6/6 | 0.152% | 29.33% |
| 50 | async/await | 4.01% | 1.77% | 4/6 | 0.055% | 0.01% |
| 50 | 独立微任务 | 10.00% | 29.56% | 6/6 | 0.037% | 28.41% |

- **Promise 链与独立微任务**在两轮中的最小配对耗时降幅都超过各自同轮 A/A 最大差异。单独看 50 批预热的 AB 和 BA 两种顺序，Promise 链分别降低 24.32% 和 27.02%，独立微任务分别降低 29.26% 和 29.86%。只看后 10 批，两项仍分别降低 26.68% 和 31.10%。
- **async/await** 在 40 批预热后的 12 个 A/A 进程中，后 10 批都比前 10 批快，降幅中位数为 7.57%。延长预热后有 10 个进程后段更快，降幅中位数减至 1.73%。此时版本间降幅低于 A/A 最大差异，AB 和 BA 的方向也不一致。这里的结果只描述固定采样窗口。

## 耗时、分配与 GC

各格按 A → B 排列。每行每版有 120 个正式批次，耗时和累计分配按批折算到每次调用后取中位数。P95 取批均值按耗时升序的第 114 项。GC 次数是对应场景的总次数，GC 耗时按调用取平均值。

| 预热批数 | 场景 | 中位数（ms） | P95（ms） | 分配（KiB） | GC 次数 | GC 耗时（ms/调用） |
|---:|---|---:|---:|---:|---:|---:|
| 40 | Promise 链 | 2.7964 → 1.5837 | 3.5475 → 2.9527 | 722 → 510 | 49 → 37 | 0.4651 → 0.3911 |
| 40 | async/await | 1.7573 → 1.6905 | 2.5506 → 2.4478 | 275 → 275 | 21 → 21 | 0.1370 → 0.1260 |
| 40 | 独立微任务 | 31.6942 → 19.0202 | 44.3601 → 35.7932 | 7,456 → 5,336 | 65 → 48 | 12.5375 → 7.5583 |
| 50 | Promise 链 | 2.7661 → 2.0893 | 3.8671 → 3.0196 | 722 → 510 | 48 → 34 | 0.5292 → 0.4740 |
| 50 | async/await | 1.7458 → 1.7344 | 2.4249 → 2.3872 | 275 → 275 | 23 → 22 | 0.1615 → 0.1781 |
| 50 | 独立微任务 | 28.7339 → 16.9883 | 45.1769 → 36.9151 | 7,456 → 5,336 | 65 → 46 | 12.0792 → 7.3333 |

两轮版本对照合计，Promise 链的 GC 次数从 97 降至 71，独立微任务从 130 降至 94。两项的 P95 和平均 GC 耗时也都下降。async/await 在预热 50 批时平均 GC 耗时略有上升。所有有效正式批次的阻塞 GC 增量为 0。累计分配量无法反映峰值内存，GC 耗时也不能直接换算成界面停顿。

## 环境与异常记录

小米 9 SE（grus），LineageOS Android 15 / API 35，ARM64 ART 2.1.0。无 root 的 Termux 中运行 `dalvikvm64 -Xms16m -Xmx192m -Xusejit:true`，绑定 CPU 7，使用 `schedutil` 调频。进程起止时频率上限均为 2.304 GHz，设备未接电。下表温度为进程边界采样。

| 预热批数 | 最热 CPU 传感器 | 电池温度 | 电量 | 整进程重跑 |
|---:|---:|---:|---:|---:|
| 40 | 28.7–35.8 °C | 25.0–27.0 °C | 15% → 12% | 3 |
| 50 | 30.9–39.0 °C | 28.0–29.0 °C | 11% → 8% | 2 |

两份完整计划共 48 个有效进程、2,880 个正式批次、32,640 次正式调用，其中一半用于 A/A。5 个进程因 ART 分配计数未递增而整进程重跑一次通过。全部有效慢样本保留，日志均以 `COMPLETE`、`CLEAN` 结束。

另一次 50 批预热计划在对照第 3 组 A 位置出现 `INVALID_ALLOCATION`，先是 Promise 链正式第 13 批，重跑后是 async/await 正式第 3 批。该计划以 `CLEAN` 结束，整份排除并从头重测。

### 首版的分配回退

更早的一版实现在 40 批预热时让 async/await 的配对分配量增加 0.55%，六组方向一致，超过同轮 A/A 最大差异 0.036%。用 `javap` 检查打包前的 `Interpreter$callFunction$1`，发现保存局部引用的字段从 6 个增至 9 个。将压栈操作内联并直接返回保留的结果后，字段数恢复到 6 个，两轮分配降幅均落在同轮 A/A 波动内。首版使用不同的候选包，原始数据单独保留，不计入上述两轮。

## 复现与复核

在 `8bb8516` 的工作区按[真机复测步骤](../PERFORMANCE.md#真机复测)运行。构建使用 JDK 21.0.12.1、Kotlin 2.4.21、kotlinx.coroutines 1.11.0、Android SDK 36、Build Tools 36.0.0 和 D8 `--release --min-api 35`。

```powershell
python -B tools/android_benchmark/build_dex.py 5665e19 8bb8516
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --suites async --cpu 7 --warmup 40 --samples 20 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --suites async --cpu 7 --warmup 50 --samples 20 --cycles 1
```

两轮实测使用提交前的源码快照，原始配置保留 `trial-94f4cd1c851818de98bfe0ac6a510e441ce0d88a908b0065ef165119710eff18`。提交后从 A、B 重建并逐版核对各 136 个 Kotlin 源文件、编译参数、依赖和探针摘要，两个测试包分别与实测包逐字节一致。[性能总览](../PERFORMANCE.md#异步)沿用 40 批预热的 B 版数据。

下表列出 SHA-256。50 批预热的完整计划和中断计划共用同一配置摘要。用每轮原始的 `config.json` 与 `raw.log` 运行 [report.py](../../tools/android_benchmark/report.py) 可复算各组配对。

| 对象 | SHA-256 |
|---|---|
| `AsyncBenchmark.kt` | `0f00f3a879147b08b5a48fce68347f2a4826bba270b199e89913e500fbf98ece` |
| A · `0.zip` | `34bf8fb5447274161d448c76c2e95e0ec3b3b61a7ee6764ee18f02405a9f6d50` |
| B · `1.zip` | `0202af720a93a83533b2c4f0bd0f803bd831813e2b8b2bd98235cafcfb369cdc` |
| 预热 40 批 · `config.json` | `9920b633ec77e181ecfe02b78eb984ea965abab4e31ffb2f9b64ee7d402a962f` |
| 预热 40 批 · `raw.log` | `61cd35a0b5fd330362fe03ac9651aa6decacca9c1ca180d93fa18c99b516ce21` |
| 预热 50 批 · `config.json` | `eae072e03f58be7ed485f30e488e4dcc2e26b386959b77c213913cf428c8e59e` |
| 预热 50 批 · `raw.log` | `9da0e263950cc164770bbd2be18e17b12e3157c0325a4c2fc0b19e320f074ffe` |
| 预热 50 批 · 中断的 `raw.log`（排除） | `3130a7794b1677a9dfd1bfbc33e7b1dc879a03e6b1f1ce506db530419338e36e` |
| 首版 · `1.zip` | `2fd3946120588ef47bd4ae2dd590425f32b0641d8e109c5178ed4f88a0284400` |
| 首版 · `config.json` | `0fd91e29fefb7dd37898996306c1774918a4753cd937b1f60461fc7da850cfa8` |
| 首版 · `raw.log` | `bcb724a8721562051def4974c37b554c8fa8e96b4e8701afeefb164db21f83a7` |
