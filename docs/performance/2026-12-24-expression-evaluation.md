# 2026-12-24 · 表达式求值

[性能基线](../PERFORMANCE.md) · [执行帧与协程](../ARCHITECTURE.md#92-执行帧与协程) · [配对结果](#配对结果) · [预热与尾延迟](#预热与尾延迟) · [复现与核对](#复现与核对)

**保留简单数值二元运算的同步求值路径。** 小米 9 SE 上，局部算术和纯位运算四轮各有 24/24 组更快。局部算术的配对耗时下降 **10.90% 至 16.32%**，累计分配下降 **24.14% 至 24.18%**。预热 50 批后，每次执行 20,000 轮的平均 GC 次数从 0.533 降至 0.400。

**局部算术在第 33 批有可重复的耗时峰值。** 预热 32 批时，P95 从 55.76 升至 71.86 ms。预热 50 批时，这个峰值仍出现在预热记录中，正式批次 P95 从 54.31 降至 43.22 ms。成员访问与异步负载的分配减少，耗时变化均在各自同轮 A/A 波动内。三轮 `async/await` 的批均值 P95 都升高。

## 版本与改动

| 版本 | 引擎提交 | 内容 |
|---|---|---|
| A · 基线 | `d0755a99959b904cad861e662eb1b4b2646252b9` | [P3.8 普通函数调用](2026-12-24-function-calls.md)归档后的主分支 |
| B · 保留版 | `3e0cdabfd7ad3baa87a7914cce5b21eaf886d217` | 简单数值二元表达式直接求值，数字字面量直接使用 `Double` |

[Interpreter](../../vibe-js-core/src/commonMain/kotlin/com/muedsa/js/runtime/Interpreter.kt) 只在两侧都是数字字面量或能无副作用读取的数值标识符时命中。它复用词法槽位和顶层全局自有数据属性的读取逻辑，逐个保留两个操作数的预算与取消检查，沿用 `applyNumberBinary`。运算产生的新数值仍由 [JSNumber.of](../../vibe-js-core/src/commonMain/kotlin/com/muedsa/js/runtime/value/JSNumber.kt) 包装。

逻辑短路、`in`、`instanceof`、嵌套或可挂起的操作数、需要类型转换或动态解析的读取仍走原有分派。探测遇到未初始化的词法绑定就回退，由相应标识符在自己的源码位置抛错。回退不额外计步，也不会提前调用访问器。

## 负载与校验

两版共用 `d359d799c89ce398f634b3b7b3d39c10e80cb54d` 的基准和[真机工具](../../tools/android_benchmark/)。每组独立启动 ART 进程，按下表顺序运行组内各项。每次调用复用预解析 AST，计时不含 SSH、进程启动、初始化和解析。异步脚本执行包含微任务冲刷和读取返回 Promise 的落定结果。探针在计时后逐次核对整批结果。

| 组 | 场景 | 调用/批 | 每次调用预期结果 |
|---|---|---:|---:|
| compute | 局部算术 | 1 | 199,990,000 |
| compute | 位运算、TypedArray 位运算 | 各 1 | 各 2,400,000 |
| compute | 函数调用 | 1 | 20,000 |
| expressions | 中间和命中小整数缓存 | 1 | 2,570,512 |
| expressions | 中间和超出缓存、大数值字面量 | 各 1 | 各 84,470,512 |
| expressions | 逻辑短路 | 1 | 100,020,000 |
| members | 固定对象读取、固定对象写入 | 各 40 | 1,000、999 |
| members | 交替对象读写 | 24 | 502,499 |
| async | Promise 链、async/await、独立微任务 | 16、16、2 | 100、4,950、1,000 |
| operands | 左操作数 await、右操作数 await | 各 32 | 各 4,950 |

- [计算与表达式](../../vibe-js-core/src/jvmBenchmark/kotlin/ComputeBenchmark.kt)每次执行 20,000 轮。三种加法都从 4,096 开始累加，先取 `term = index & 255`。内层先测 `term + offset`，参数分别为 1 和 4,096，再用字面量 `4096` 替换第二种写法的右操作数。第一种的中间和始终在小整数缓存范围内，后两种得到相同的较大结果。
- 逻辑短路场景在奇数位置累加下标，偶数位置加 2。[成员场景](../../vibe-js-core/src/jvmBenchmark/kotlin/ObjectEnvironmentBenchmark.kt)每次循环 1,000 轮。这些脚本的循环条件或位运算也能命中新路径，整段耗时无法单独衡量逻辑运算符或属性访问的开销。
- [异步与操作数](../../vibe-js-core/src/jvmBenchmark/kotlin/AsyncBenchmark.kt)保留原 `async` 组，另以 `operands` 对照 100 次 `(await Promise.resolve(i)) + sum` 和 `sum + await Promise.resolve(i)`。后者需要跨挂起保留已读取的左值。

## 真机与采样

小米 9 SE，LineageOS Android 15（API 35），ARM64 ART 2.1.0，Termux 无 root。开启 JIT，初始堆 16 MiB、上限 192 MiB。线程固定在 CPU 7，`schedutil` 调频，频率上限 2.304 GHz，未锁频。所有有效计划均未接电，中途充电后重新确认供电和温度。温度取各有效进程起止时的读数。

每份计划先用 B 的同一份 DEX 做 6 组 A/A，再交替执行 AB、BA 各 3 组。14 份完整计划共 **336 个有效进程、15,984 个正式批次、165,312 次正式调用**，其中一半为 A/A。表中顺序为有效计划的执行顺序，预热与废弃进程均不计入正式批次。

| 基准组 | 预热/正式批数 | 正式批次 | 正式调用 | 电量 | CPU 温度 | 电池温度 | 整进程重跑 |
|---|---:|---:|---:|---|---|---|---:|
| compute | 8 / 8 | 768 | 768 | 57% → 56% | 32.5–40.6 °C | 30–32 °C | 1 |
| expressions | 8 / 8 | 768 | 768 | 56% → 55% | 37.0–42.2 °C | 31–32 °C | 2 |
| members | 16 / 10 | 720 | 24,960 | 55% → 54% | 39.0–42.9 °C | 32–34 °C | 1 |
| operands | 24 / 12 | 576 | 18,432 | 82% → 80% | 32.5–38.3 °C | 27–29 °C | 2 |
| async | 24 / 12 | 864 | 9,792 | 80% → 78% | 33.5–39.9 °C | 29–31 °C | 1 |
| compute | 16 / 12 | 1,152 | 1,152 | 78% → 77% | 34.5–41.9 °C | 30–32 °C | 2 |
| expressions | 16 / 12 | 1,152 | 1,152 | 77% → 75% | 35.8–50.6 °C | 32–33 °C | 2 |
| members | 30 / 16 | 1,152 | 39,936 | 75% → 73% | 36.4–43.2 °C | 33–34 °C | 0 |
| async | 40 / 20 | 1,440 | 16,320 | 73% → 72% | 39.9–43.5 °C | 34 °C | 4 |
| operands | 40 / 20 | 960 | 30,720 | 72% → 71% | 37.7–43.8 °C | 34–35 °C | 0 |
| compute | 32 / 16 | 1,536 | 1,536 | 71% → 68% | 37.7–44.5 °C | 34–35 °C | 1 |
| expressions | 32 / 16 | 1,536 | 1,536 | 68% → 67% | 40.6–44.1 °C | 34–35 °C | 3 |
| async | 50 / 20 | 1,440 | 16,320 | 66% → 65% | 37.7–44.1 °C | 35 °C | 0 |
| compute | 50 / 20 | 1,920 | 1,920 | 64% → 62% | 38.0–45.4 °C | 35–36 °C | 1 |

## 配对结果

按[配对统计方法](../PERFORMANCE.md#如何判断改善或回退)，先对同一进程中该场景的正式批次求均值，再按配对计算 `100 × (1 − B / A)`，取当轮 6 组的中位数。正值表示减少，负值表示增加。A/A 列取同一份 DEX 在相同位置的降幅绝对值最大值，仅描述当轮波动。

各单元格按预热批数递增排列。计算组为 8 / 16 / 32 / 50，表达式组为 8 / 16 / 32，成员组为 16 / 30，异步组为 24 / 40 / 50，挂起操作数组为 24 / 40。更快组数按该场景全部轮次累计。

| 场景 | A/A 耗时最大 | A → B 耗时降幅 | B 更快 | A/A 分配最大 | A → B 分配降幅 |
|---|---:|---:|---:|---:|---:|
| 局部算术 | 7.98% / 9.70% / 3.80% / 4.38% | +14.90% / +10.90% / +11.32% / +16.32% | 24/24 | 0.155% / 0.084% / 0.058% / 0.047% | +24.14% / +24.16% / +24.18% / +24.17% |
| 位运算 | 4.15% / 6.69% / 3.15% / 5.35% | +14.08% / +15.32% / +14.36% / +15.93% | 24/24 | 0.014% / 0.024% / 0.064% / 0.022% | +21.69% / +21.69% / +21.70% / +21.69% |
| TypedArray 位运算 | 7.47% / 4.77% / 7.59% / 8.99% | +9.17% / +9.10% / +6.30% / +10.22% | 24/24 | 8.541% / 0.037% / 0.041% / 0.007% | +14.29% / +14.29% / +14.29% / +14.30% |
| 函数调用 | 3.92% / 6.52% / 6.08% / 4.73% | +9.31% / +9.70% / +8.99% / +7.71% | 23/24 | 0.038% / 0.054% / 0.038% / 0.019% | +12.24% / +12.24% / +12.23% / +12.23% |
| 中间和命中小整数缓存 | 4.13% / 5.22% / 4.90% | +14.85% / +16.28% / +17.62% | 18/18 | 0.056% / 0.017% / 0.022% | +22.75% / +22.75% / +22.75% |
| 中间和超出缓存 | 5.52% / 5.22% / 2.04% | +15.61% / +17.07% / +17.13% | 18/18 | 0.037% / 0.065% / 0.052% | +22.20% / +22.21% / +22.22% |
| 大数值字面量 | 4.03% / 3.11% / 6.06% | +17.36% / +17.46% / +19.12% | 18/18 | 0.085% / 0.041% / 0.058% | +23.90% / +23.91% / +23.92% |
| 逻辑短路 | 3.03% / 4.20% / 4.36% | +10.82% / +8.71% / +7.33% | 18/18 | 0.027% / 0.021% / 0.016% | +14.90% / +14.89% / +14.90% |
| 固定对象读取 | 7.25% / 11.34% | +6.05% / +4.38% | 11/12 | 0.019% / 0.023% | +9.94% / +9.95% |
| 固定对象写入 | 8.42% / 6.43% | +7.00% / +6.32% | 11/12 | 0.017% / 0.030% | +12.93% / +12.93% |
| 交替对象读写 | 4.67% / 4.30% | +4.25% / +3.00% | 12/12 | 0.015% / 0.024% | +9.33% / +9.33% |
| Promise 链 | 24.29% / 9.13% / 6.61% | −2.91% / +0.19% / +1.01% | 8/18 | 0.039% / 0.089% / 0.148% | +3.26% / +3.27% / +3.18% |
| async/await | 9.68% / 8.24% / 8.09% | −0.29% / +1.52% / −2.36% | 8/18 | 0.801% / 0.210% / 0.305% | +2.54% / +2.66% / +2.52% |
| 独立微任务 | 11.71% / 18.36% / 6.64% | −5.48% / +1.42% / +2.33% | 11/18 | 0.056% / 0.075% / 0.080% | +1.44% / +1.48% / +1.46% |
| 左操作数 await | 5.80% / 6.05% | −0.23% / −0.03% | 6/12 | 0.187% / 0.052% | +2.62% / +2.57% |
| 右操作数 await | 8.64% / 4.19% | +2.59% / +2.83% | 10/12 | 0.133% / 0.009% | +2.57% / +2.60% |

局部算术在最长预热轮次中，A 先运行和 B 先运行的配对降幅分别为 16.24% 和 20.10%，纯位运算分别为 14.13% 和 16.15%。TypedArray 位运算虽有 24/24 组更快，但预热 32 批的降幅 6.30% 在同轮 7.59% 的波动内。三种加法和短路场景各有 18/18 组更快，每轮降幅均超过同轮波动。

## 复测绝对值

每格按 A → B 列出各组最长预热计划的结果。每版每项 6 个对照进程，计算组和异步组各预热 50 批、采样 20 批，表达式组 32 / 16，成员组 30 / 16，挂起操作数组 40 / 20。每批先按调用次数折算，耗时和分配取中位数，P95 取升序的第 `⌈0.95 × 批数⌉` 项，GC 指标取均值。每批调用多次时，P95 描述批均值的分布。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数/调用 | GC 耗时（ms/调用） |
|---|---:|---:|---:|---:|---:|
| 局部算术 | 45.7434 → 33.0419 | 54.3057 → 43.2192 | 13.26562 → 10.06250 | 0.53333 → 0.40000 | 8.2333 → 6.0917 |
| 位运算 | 96.3485 → 83.1788 | 108.2578 → 90.8523 | 27.46875 → 21.51562 | 1.15000 → 0.88333 | 18.5250 → 14.4500 |
| TypedArray 位运算 | 158.1263 → 142.5191 | 167.6210 → 154.0786 | 41.67188 → 35.71875 | 1.76667 → 1.50833 | 25.8333 → 22.4833 |
| 函数调用 | 78.1728 → 73.1999 | 88.1209 → 81.2981 | 26.21875 → 23.01562 | 1.10000 → 0.98333 | 14.8417 → 14.1750 |
| 中间和命中小整数缓存 | 70.9905 → 60.3864 | 79.4461 → 69.1459 | 20.14062 → 15.56250 | 0.82292 → 0.63542 | 13.8646 → 9.5000 |
| 中间和超出缓存 | 72.8498 → 61.7912 | 81.0502 → 72.6063 | 20.59375 → 16.01562 | 0.85417 → 0.65625 | 14.5625 → 11.6667 |
| 大数值字面量 | 70.5396 → 59.7288 | 78.6234 → 68.2318 | 21.06250 → 16.01562 | 0.87500 → 0.65625 | 14.6250 → 10.7292 |
| 逻辑短路 | 72.1340 → 67.8829 | 80.0442 → 76.0968 | 21.51562 → 18.31250 | 0.90625 → 0.75000 | 14.3125 → 11.7188 |
| 固定对象读取 | 2.6918 → 2.5589 | 2.9173 → 2.7201 | 0.69219 → 0.62344 | 0.02604 → 0.02422 | 0.3904 → 0.3716 |
| 固定对象写入 | 2.0302 → 1.9071 | 2.1970 → 2.4911 | 0.53164 → 0.46289 | 0.01953 → 0.01849 | 0.3042 → 0.2974 |
| 交替对象读写 | 5.5298 → 5.3708 | 5.9736 → 5.7961 | 1.47331 → 1.33594 | 0.05773 → 0.05295 | 0.7895 → 0.7691 |
| Promise 链 | 1.4307 → 1.6016 | 2.7052 → 2.6675 | 0.42773 → 0.41406 | 0.01510 → 0.01458 | 0.4771 → 0.3516 |
| async/await | 1.6784 → 1.7129 | 2.3085 → 2.4289 | 0.26270 → 0.25586 | 0.01042 → 0.01042 | 0.1214 → 0.1234 |
| 独立微任务 | 14.4521 → 14.4048 | 37.3020 → 32.8315 | 4.72656 → 4.66406 | 0.18750 → 0.17917 | 6.8083 → 6.3542 |
| 左操作数 await | 1.6487 → 1.6782 | 2.0382 → 2.0410 | 0.26709 → 0.26025 | 0.01068 → 0.01068 | 0.1635 → 0.1552 |
| 右操作数 await | 1.6176 → 1.5477 | 1.9573 → 1.9301 | 0.26709 → 0.26025 | 0.01094 → 0.01068 | 0.1448 → 0.1701 |

全部有效正式批次的阻塞 GC 次数和耗时增量为 0。局部算术的平均 GC 次数和耗时都降低。右操作数挂起时，平均 GC 次数略降，平均 GC 耗时却从 0.1448 增至 0.1701 ms。累计分配与峰值内存是两个指标，GC 工作也可能与脚本执行重叠。此次未测应用整体耗时、峰值内存或界面停顿。

## 预热与尾延迟

局部算术是每个 `compute` 进程的第一项。按进程启动后的实际批次位置对齐预热与正式样本，可以看到均值下降和 P95 升高同时发生。所有有效慢样本均保留。

| 预热/正式批数 | 局部算术 P95（ms，A → B） | 正式后半段耗时降幅（A / B） |
|---|---:|---:|
| 8 / 8 | 59.0474 → 51.6531 | +1.23% / +2.57% |
| 16 / 12 | 56.6470 → 60.8542 | −3.77% / +2.22% |
| 32 / 16 | 55.7605 → 71.8584 | −4.01% / +12.86% |
| 50 / 20 | 54.3057 → 43.2192 | −2.00% / −1.06% |

第 26 批两版都出现过慢样本。第 33 批的峰值只在 B 上重复出现。下表按绝对批号列出耗时中位数，逐进程以 `预热批数 + sample` 定位。每轮 A 取 6 个对照进程，B 合并 12 个同版进程与 6 个对照进程，仅用于检查峰值位置。

| 预热批数 | 版本 | 第 32 批（ms） | 第 33 批（ms） | 第 34 批（ms） |
|---|---|---:|---:|---:|
| 32 | A | 46.92 | 37.01 | 44.15 |
| 32 | B | 36.64 | 76.53 | 34.88 |
| 50 | A | 46.05 | 43.64 | 42.57 |
| 50 | B | 32.81 | 76.40 | 34.69 |

预热 32 批时，第 33 批是首个正式样本。B 的 18 个进程该批均在 70.20 至 93.21 ms 之间。预热 50 批时，该批仍需 66.97 至 85.84 ms。两轮共 36 个 B 进程中有 22 个在该批未记录到 GC 次数增长。现有证据无法区分 JIT、调度和其他运行时活动的影响。较长预热能把峰值移出正式窗口，短时运行仍需考虑这段开销。

- **短路与成员写入。** 逻辑短路预热 16 批时，正式后半段耗时分别下降 3.43% 和 6.55%。加至 32 批后为 0.76% 和 0.11%。固定对象写入的批均值 P95 首轮为 2.1813 → 2.0522 ms，复测为 2.1970 → 2.4911 ms，方向不一致。
- **异步。** 预热 24、40、50 批时，`async/await` 批均值 P95 依次为 3.4414 → 3.4796、2.5792 → 2.8625、2.3085 → 2.4289 ms。40 批预热后，12 个 A/A 进程中有 11 个后半段更快。预热增加到 50 批后，两版正式后半段仍分别快 3.58% 和 3.50%，配对耗时慢 2.36%，在 8.09% 的 A/A 波动内。应继续跟踪 P95。
- **挂起操作数。** 左操作数挂起的批均值 P95 首轮从 2.5595 升至 2.7336 ms，复测从 2.0382 变为 2.0410 ms。两侧挂起场景各有 12/12 组减少分配，复测降幅约 2.6%。

## 数值包装与协程续体

在真机加法对照中，将右操作数从局部变量改为同值字面量，A 每次脚本的分配中位数从 20.59375 增至 21.06250 MiB，B 两项均为 16.01562 MiB。B 在中间和命中小整数缓存时只分配 15.56250 MiB，超出缓存的运算结果仍需包装。

另在桌面 HotSpot JVM 21 上用 `Instrumentation.getObjectSize` 核实，两版通用求值续体 `Interpreter$evaluateSuspending$1` 的浅大小均为 80 字节，`JSNumber` 为 24 字节。字节码检查未发现额外的 `evaluate` 续体。关闭逃逸分析，用 `ThreadMXBean` 读取同一线程的分配量，20,000 轮局部算术每轮约从 775.1 降至 591.1 字节。差值与省去两个二元表达式续体及一个循环上限包装对象相符。此处的对象大小和分配归因仅适用于桌面 JVM。

## 异常处理

14 份有效计划均以 `COMPLETE`、`CLEAN` 结束。20 个进程出现 ART 累计分配计数未递增，均丢弃整个进程并重跑一次通过。另有 6 份计划未完成，保留原始日志并整份排除，随后从 A/A 开始新计划。负数和 0 表示预热批号。A/A 阶段的 A、B 位均运行 B 版。

| 备份中的排除目录 | 失败位置 | 首次异常 | 整进程重跑或终止原因 |
|---|---|---|---|
| `01-async-24-12` | 对照第 6 组 B 位 | async/await 第 6 批 | async/await 第 −20 批 |
| `02-async-24-12` | 对照第 5 组 B 位 | Promise 链第 −4 批 | Promise 链第 3 批 |
| `03-operands-24-12` | A/A 第 5 组 B 位 | 供电发生变化 | 接电后电池温度 39 °C，等待降温超时 |
| `04-expressions-32-16` | A/A 第 2 组 B 位 | 中间和超出缓存第 −30 批 | 中间和命中小整数缓存第 15 批 |
| `05-async-50-20` | 对照第 1 组 B 位 | async/await 第 −9 批 | Promise 链第 −37 批 |
| `06-compute-50-20` | A/A 第 4 组 A 位 | 局部算术第 −14 批 | 局部算术第 −3 批 |

除接电降温超时外，上表各批均为 `INVALID_ALLOCATION`。6 份日志均有 `CLEAN`。首轮 TypedArray 位运算的 A/A 有一个有效批次仅分配 11.344 MiB，进程均值为 32.66605 至 35.71680 MiB，A/A 最大分配波动为 8.541%。保留所有正增量。将每个进程内的分配统计从均值改为中位数复算，各轮配对降幅最大相差 0.115 个百分点。

<details>
<summary>有效计划中 20 个废弃后重跑的进程</summary>

| 组 | 预热批数 | 位置 | 场景 | 批号 |
|---|---:|---|---|---:|
| compute | 8 | A/A 第 3 组 B 位 | 函数调用 | −1 |
| expressions | 8 | 对照第 3 组 B 位 | 大数值字面量 | 4 |
| expressions | 8 | 对照第 6 组 B 位 | 大数值字面量 | 8 |
| members | 16 | A/A 第 1 组 A 位 | 固定对象写入 | 4 |
| operands | 24 | A/A 第 1 组 A 位 | 左操作数 await | −13 |
| operands | 24 | 对照第 4 组 B 位 | 右操作数 await | −5 |
| async | 24 | A/A 第 4 组 A 位 | async/await | 12 |
| compute | 16 | A/A 第 1 组 B 位 | 局部算术 | −7 |
| compute | 16 | 对照第 3 组 B 位 | 函数调用 | 3 |
| expressions | 16 | A/A 第 5 组 B 位 | 逻辑短路 | −14 |
| expressions | 16 | 对照第 5 组 A 位 | 中间和命中小整数缓存 | 6 |
| async | 40 | A/A 第 1 组 A 位 | 独立微任务 | 7 |
| async | 40 | A/A 第 2 组 B 位 | Promise 链 | −6 |
| async | 40 | 对照第 1 组 A 位 | Promise 链 | 0 |
| async | 40 | 对照第 5 组 A 位 | async/await | −32 |
| compute | 32 | 对照第 4 组 B 位 | 局部算术 | −21 |
| expressions | 32 | A/A 第 1 组 A 位 | 中间和超出缓存 | −27 |
| expressions | 32 | 对照第 1 组 A 位 | 逻辑短路 | −14 |
| expressions | 32 | 对照第 2 组 A 位 | 逻辑短路 | −20 |
| compute | 50 | A/A 第 6 组 A 位 | 局部算术 | −16 |

</details>

## 正确性

回归测试提交 `ed1d262` 先在 A 的引擎上通过。覆盖同一表达式在 Number、字符串、BigInt 和对象之间切换、负零与 NaN、转换顺序、关系运算错误、`with` 和访问器读取、暂时性死区的源码位置、精确计步，以及挂起期间微任务改写局部变量后的左值保留。

B 通过核心 JVM 1,442 项，JS、Wasm、AndroidHost 与 mingwX64 各 1,423 项，宿主 JVM 53 项，10 项 strict 门禁和 23 项真机工具测试。桌面 JVM 上另以 10,000、20,000、50,000 和 100,000 轮核对两版计算和表达式场景，挂起操作数固定 100 轮，结果均符合预期。

## 复现与核对

使用 `d359d79` 的[计算基准](../../vibe-js-core/src/jvmBenchmark/kotlin/ComputeBenchmark.kt)、[异步基准](../../vibe-js-core/src/jvmBenchmark/kotlin/AsyncBenchmark.kt)、[场景清单](../../tools/android_benchmark/workloads.py)和工具。构建使用 JDK 21.0.12.1、Kotlin 2.4.21、kotlinx.coroutines 1.11.0、kotlinx-benchmark 0.6.0、Android SDK 36、Build Tools 36.0.0 和 D8 `--release --min-api 35`。

按[真机复测方法](../PERFORMANCE.md#真机复测)准备环境。每条运行命令独立生成一份完整报告，可按需选择相应计划。复核第 33 批须保留预热记录。

```powershell
python -B tools/android_benchmark/build_dex.py d0755a9 3e0cdab --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites compute --warmup 8 --samples 8 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites expressions --warmup 8 --samples 8 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites members --warmup 16 --samples 10 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites operands --warmup 24 --samples 12 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites async --warmup 24 --samples 12 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites compute --warmup 16 --samples 12 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites expressions --warmup 16 --samples 12 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites members --warmup 30 --samples 16 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites async --warmup 40 --samples 20 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites operands --warmup 40 --samples 20 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites compute --warmup 32 --samples 16 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites expressions --warmup 32 --samples 16 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites async --warmup 50 --samples 20 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites compute --warmup 50 --samples 20 --cycles 1
```

### SHA-256 校验值

仓库外备份 `android-2026-12-24-3e0cdab.zip` 的 SHA-256 为 `13186a4f365fdac17ae284d1081445993ecfe33307daf3acbcff6dc651227a76`。其中 `AB` 保存两版测试包、构建清单和有效计划，目录名末尾依次为预热批数和正式批数。`excluded` 保存排除的整份计划，`standard` 保存工具与基准源码，`checks` 保存补充探针和统计检查，`SHA256SUMS` 列出文件摘要。

两版各 137 个核心 Kotlin 文件均与对应提交一致。解压后执行 `python -B standard/report.py AB/compute-50-20` 可复算最长预热的计算组。归档复核时，14 份报告和 42 份 CSV 均与原件逐字节一致，6 份未完成计划均被报告工具拒收。

<details>
<summary>测试包、工具、配置与原始记录摘要</summary>

| 备份内文件 | SHA-256 |
|---|---|
| `AB/0.zip` | `4f90cc0e41154678893bf98893928fc6b36f5a7a0a9bfb49934aacb9e17345e8` |
| `AB/1.zip` | `17928859bf3cee07ab72dac957237feb452489e9d4449f56953bc4b87cf0d8ca` |
| `AB/async-24-12/config.json` | `a1b270c29c4c4673de69bd20bad6f2115c4f08f91bc97f66803100b83e63c66e` |
| `AB/async-24-12/raw.log` | `475c85afe17ae514f7ac3b913bf566db8b739f7babec21f6c9e0020f358b5b54` |
| `AB/async-40-20/config.json` | `a4fd2349814605eec0198d706de49fc07c8f34d4663893bcdc838a6bf3e2e9e3` |
| `AB/async-40-20/raw.log` | `37eee0bdf7bfaa7a54f328417373bbdfc46c6493548f59922ac7fd8f082b1591` |
| `AB/async-50-20/config.json` | `56d387ffe310e4c28530b9b97af84bd893d40a27eabeffec75d64d2fb46a411f` |
| `AB/async-50-20/raw.log` | `215da3ef9e22da85f523f044f4a1881e8555a3c0b155673a9e505ebd6a7b92b9` |
| `AB/compute-16-12/config.json` | `4f974c0a4d525d6dd4906794f4fd87b16e8a5accc0ae189a87ff6cf7ab6c0d00` |
| `AB/compute-16-12/raw.log` | `ee5ca69f610d7dae439a402d63540ece4e8af5280d6d8b272af38ea5571c6e56` |
| `AB/compute-32-16/config.json` | `6e3f758237fb5ae6f0c1cb50a2621c3b5125318dfefa5b2f8a6bfafd9fc44ab3` |
| `AB/compute-32-16/raw.log` | `87c9e1587be31c51581ea867dffa4b90484fdc8e7da5b8dfc11ba439dd27113c` |
| `AB/compute-50-20/config.json` | `3fd1f6e6965ef65e078f46fd1d3fbb3135fb015ef77fb80b5e02938c3c3484b5` |
| `AB/compute-50-20/raw.log` | `4eb2638d5e2ffb016237d221a09d2edc55ef2f9f064a79ba08bdab8c954bb30b` |
| `AB/compute-8-8/config.json` | `1106cb4e8e5eff179cefb4869388562e613f332f2281f0078a79f24c71a11ccc` |
| `AB/compute-8-8/raw.log` | `07b9c60be2cf8ddbbcc7a71fcbcd1f25d6c494ad90c86406f5b3954bf4732a18` |
| `AB/expressions-16-12/config.json` | `dc558371df45d64a687f5c2237b15dc47f2f35a928d241f9c3b6661f8e797c99` |
| `AB/expressions-16-12/raw.log` | `a1ab379093e57163124999e6625c314672d11e7b9389e09f6f4031e48689af6c` |
| `AB/expressions-32-16/config.json` | `de8e3973175bb1ca7f5ed1547bf89c33fb8c5c9ce9f225f4ddd5a89709cb813b` |
| `AB/expressions-32-16/raw.log` | `169f4607dae49988387c84249607091c2d38eb1cf385b77dff3175c8a46ebf5f` |
| `AB/expressions-8-8/config.json` | `dfb84362a44accdd725c8abbefae569f704e4410bb39bea834688e746697b0cf` |
| `AB/expressions-8-8/raw.log` | `637db726a0b347bfb5c863ab8d337d35f06b90770fc2cc896a8597dbe1295488` |
| `AB/manifest.json` | `b31313a0110061436b1afdf10e74b04fdb0465cbdd747b479fe1dfdd0c0d2990` |
| `AB/members-16-10/config.json` | `bbbb079db19a4ab67970a3c5dccb066d710ed45361b225a37bc84ccaf88a1c3c` |
| `AB/members-16-10/raw.log` | `a1824f17f3af90db8d58cfd76e1f49d9b4771167e3f8dd02bdc190260787c6b0` |
| `AB/members-30-16/config.json` | `4d9dbcd8ffe78a50bdbcd08dc29581de542829525a1a237dd0d13156b5d22ce2` |
| `AB/members-30-16/raw.log` | `908c6b4ca7bb546ae523b95ee062fd2a7a556af4e4759a962b15d00d6ce607a0` |
| `AB/operands-24-12/config.json` | `787514c7e98b474cf854f6bae3202fbe8028f70067944879293968b7ea7b20ab` |
| `AB/operands-24-12/raw.log` | `30bb652a3de27c33131936827d4ed6e05c399dd8cc36c8d2e5c8316ba3a9254f` |
| `AB/operands-40-20/config.json` | `45b55aee3aabaaa84208dfed60b321c355d031ef312d133c657cb3e0720e8dc0` |
| `AB/operands-40-20/raw.log` | `da33cc87f00bdeaabd4b649707546bde671df0d8b8dd0ea4fa4175c929296124` |
| `excluded/01-async-24-12/config.json` | `a1b270c29c4c4673de69bd20bad6f2115c4f08f91bc97f66803100b83e63c66e` |
| `excluded/01-async-24-12/raw.log` | `23b1ce36afddde5095bffec508b160e35d3e8cc65cdefbce37c9f12a544eeefd` |
| `excluded/02-async-24-12/config.json` | `a1b270c29c4c4673de69bd20bad6f2115c4f08f91bc97f66803100b83e63c66e` |
| `excluded/02-async-24-12/raw.log` | `4239917f88c8b7f57e60ad02518dc4592f79ebaeab840c33c9d110cff229cd18` |
| `excluded/03-operands-24-12/config.json` | `787514c7e98b474cf854f6bae3202fbe8028f70067944879293968b7ea7b20ab` |
| `excluded/03-operands-24-12/raw.log` | `316b27387cdddc0c85573f848feab9056fe2ceec3bcab714cac415de9755432a` |
| `excluded/04-expressions-32-16/config.json` | `de8e3973175bb1ca7f5ed1547bf89c33fb8c5c9ce9f225f4ddd5a89709cb813b` |
| `excluded/04-expressions-32-16/raw.log` | `1e42934154114b7044e9e6832beae4a5f364a1007f4048622fd4e0d87aa7dd3c` |
| `excluded/05-async-50-20/config.json` | `56d387ffe310e4c28530b9b97af84bd893d40a27eabeffec75d64d2fb46a411f` |
| `excluded/05-async-50-20/raw.log` | `4b3955cf5723be976e7a89a09b2909f379825e9fc3b72f60eaf61a4f44e5da8b` |
| `excluded/06-compute-50-20/config.json` | `3fd1f6e6965ef65e078f46fd1d3fbb3135fb015ef77fb80b5e02938c3c3484b5` |
| `excluded/06-compute-50-20/raw.log` | `323b5b2bcfae478d686a098adb1110ceabea2ac58c2a8e5fd5ffff35faf2987b` |
| `standard/ArtBenchmark.java` | `aaf6d45e35e6a41f3f3d60ddf90addbcd77cffca1cd3de253c8ce3a38ff9e215` |
| `standard/ArtSuite.kt` | `63f57d3ec059e773300c0c208bd6734f7cdcdcd338bedf685b6f80d41771a4d6` |
| `standard/AsyncBenchmark.kt` | `82187ec1495b3b60363ce6d499a9925589b62d12970980f5240924a1243b9be6` |
| `standard/ComputeBenchmark.kt` | `3ade4af781c5d381e90c4e3a794316377fc520206c47b3b47203ba3ab0a3f3e3` |
| `standard/ObjectEnvironmentBenchmark.kt` | `79f1b31e3ec12b99a94d192ba7e3b184ad4b63a585b25402c6341d0165775a64` |
| `standard/build_dex.py` | `7d427e7763ce17c01c35ad9fe6b732d8c1a37eab9de273a7f4bb437be252e167` |
| `standard/report.py` | `1266d1e309f192aa865b1c5d4f545baa9f7a915b4e0f12f4165f0525267de3c6` |
| `standard/run.py` | `50edd11628dadf8478711baea0dd040992454a114f1e86c17e0864bba15c05e3` |
| `standard/run.sh` | `4edadae42bdfceff269da855c585e6a87f43472f3863742051df4558ae827ec3` |
| `standard/test_report.py` | `e1f6a19da1f7d774f86235ff9463565325ca785280c82c0c9547c58fde0d2e87` |
| `standard/workloads.py` | `e7c0a4a989e770f910e79086178c884c4ec4c3f74ca913906a93730656b9198b` |

</details>
