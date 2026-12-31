# Android 真机性能基线与复测方法

Vibe JS 用同一台 Android 真机上的 ART 进程验证移动端执行耗时、内存分配和 GC。评估一次改动时，**把基线提交与候选提交放在同一轮测试中**。历史数值用于定位变化，跨设备、跨系统版本或跨负载的绝对耗时不能直接比较。

[当前基线](#当前基线) · [选择基准组](#选择基准组) · [真机复测](#真机复测) · [如何判断改善或回退](#如何判断改善或回退) · [历史记录](#历史记录) · [归档方法](#归档方法)

## 当前基线

### 普通对象属性表

**2026-12-31 · `9b052ca` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[首次写入时建表的对照](performance/2026-12-31-lazy-own-properties.md#复测绝对值)使用 `ownprops` 组。每次基准调用创建并持有 10,000 个实例直到校验。下表取保留版的 6 个对照进程，每项各预热 24 批、采样 12 批。按每批调用数折算后，耗时和累计分配取中位数，GC 取均值，P95 描述批均值。

| 场景 | 调用/批 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|---:|
| 空对象 | 2 | 102.5785 | 113.0370 | 22.53906 | 0.99306 | 26.5486 |
| 空对象首次写入 | 2 | 154.6424 | 172.6917 | 29.10938 | 1.06944 | 69.5417 |
| 单属性对象 | 2 | 138.1792 | 142.9524 | 24.60156 | 0.97917 | 56.8681 |
| 四属性对象 | 1 | 192.9694 | 225.0157 | 27.50000 | 0.98611 | 100.9722 |
| 双元素密集数组 | 2 | 130.5251 | 138.2880 | 24.50781 | 0.97917 | 50.4097 |
| JSON 解析双元素数组 | 2 | 29.3961 | 38.4142 | 9.18524 | 0.23611 | 15.8819 |

[独立堆检查](performance/2026-12-31-lazy-own-properties.md#持有对象时的堆占用)中，空对象和两种只用索引的数组每个少占 **56 字节**，首次写入普通自有属性后差异消失。相对 `71cd4d3`，[两轮共 12 组配对](performance/2026-12-31-lazy-own-properties.md#配对结果)中，这三项各有 12/12 组少分配，降幅分别为 2.33%、2.13%、5.50%。空对象和密集数组创建耗时分别下降 9.28%、4.61%，仅复测超过同轮 A/A 波动。首次写入的 GC 总次数从 246 增至 254。

### JSON 序列化

**2026-12-30 · `551de6b` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[共用输出缓冲区的对照](performance/2026-12-30-json-stringify.md#复测绝对值)使用 `stringify` 组。下表取保留版的 6 个版本对照进程，每项各预热 32 批、采样 12 批。每批按调用数折算，耗时和累计分配取中位数，GC 取均值，P95 描述批均值。小对象每次基准调用序列化 **100 次**，其余各序列化一次并核对全文。

| 场景 | 调用/批 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|---:|
| 小对象序列化 100 次 | 12 | 3.3933 | 4.6278 | 0.77083 | 0.03356 | 0.4433 |
| 宽对象紧凑输出 | 48 | 1.4373 | 1.6587 | 0.28385 | 0.01128 | 0.1965 |
| 宽对象缩进输出 | 48 | 1.5818 | 1.9513 | 0.28809 | 0.01389 | 0.2338 |
| 长数组紧凑输出 | 10 | 7.3943 | 9.1311 | 1.49063 | 0.07361 | 1.2014 |
| 长数组缩进输出 | 10 | 8.0524 | 10.0950 | 1.57656 | 0.10139 | 1.8194 |
| 深层嵌套紧凑输出 | 160 | 0.1758 | 0.2566 | 0.05322 | 0.00252 | 0.0286 |
| 深层嵌套缩进输出 | 64 | 0.2174 | 0.3841 | 0.07764 | 0.00369 | 0.0393 |

相对 `87936bb`，[三轮共 18 组配对](performance/2026-12-30-json-stringify.md#配对结果)中，每项均有 18/18 组更快且分配更少。小对象耗时下降 24.83%，宽对象下降 56.22% 至 58.65%，长数组下降 16.61% 至 21.55%。64 层嵌套下降 73.26% 至 94.01%，这一幅度仅适用于相应结构。第三轮长数组缩进输出的 GC 次数从 58 增至 73，GC 总耗时从 1,365 降至 1,310 ms。[独立堆采样](performance/2026-12-30-json-stringify.md#独立堆采样)中各项调用期间的已用堆增量均下降，强制回收后两版的堆差中位数相同。

### JSON 解析

#### 普通对象属性表改动后复测

**2026-12-31 · `9b052ca` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[两次同参数复测](performance/2026-12-31-lazy-own-properties.md#json-解析与尾延迟)各有 6 个保留版对照进程，每项预热 50 批、采样 20 批。下表每格依次列出两次结果。按每批调用数折算后，耗时和累计分配取中位数，GC 取均值。小对象每次基准调用解析 100 次。

| 场景 | 调用/批 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|---:|
| 小对象解析 100 次 | 12 | 2.2077 / 2.0081 | 3.5120 / 3.6099 | 0.58594 / 0.58594 | 0.02083 / 0.02153 | 0.4521 / 0.4569 |
| 解析 10000 个数字 | 2 | 6.1957 / 6.2396 | 12.0011 / 12.5077 | 2.15623 / 2.15596 | 0.05833 / 0.06667 | 1.5083 / 1.8542 |
| 解析 2000 个五字段对象 | 1 | 12.5060 / 12.7809 | 32.9877 / 33.1440 | 4.43750 / 4.43750 | 0.14167 / 0.13333 | 8.2000 / 7.7000 |
| 小对象带 reviver 解析 100 次 | 1 | 14.3578 / 14.7791 | 33.2109 / 25.7328 | 4.20312 / 4.20312 | 0.15000 / 0.14167 | 4.2417 / 2.9083 |

相对 `71cd4d3`，含首轮在内的三轮小对象普通解析均少分配，18 组配对降幅中位数为 1.78%。四项耗时变化都在同轮 A/A 波动内。带 `reviver` 的两次复测 P95 一升一降，正式采样后段仍有加速，保留两轮结果供后续核对。

#### 原始字面量按需记录

**2026-12-26 · `83c6d9f` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[原始字面量按需记录对照](performance/2026-12-26-json-parse.md#复测绝对值)使用 `json` 组。下表取保留版的 6 个版本对照进程，每项各预热 50 批、采样 20 批。先将批次数据折算到一次基准调用，再取耗时和累计分配的中位数、GC 的均值。小对象的每次基准调用包含 **100 次解析**，P95 描述批均值。

| 场景 | 调用/批 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|---:|
| 小对象解析 100 次 | 12 | 1.7406 | 3.2922 | 0.59635 | 0.02014 | 0.3160 |
| 解析 10000 个数字 | 2 | 6.0677 | 12.1560 | 2.15620 | 0.07083 | 1.7125 |
| 解析 2000 个五字段对象 | 1 | 12.1712 | 32.0910 | 4.43750 | 0.12500 | 6.3083 |
| 小对象带 reviver 解析 100 次 | 1 | 14.4514 | 24.9391 | 4.23438 | 0.13333 | 1.7500 |

相对 `161ac7b`，[三轮共 18 组配对](performance/2026-12-26-json-parse.md#配对结果)中，前三项耗时降幅中位数分别为 16.32%、49.33%、25.79%，累计分配降幅分别为 19.14%、35.59%、18.95%。带 `reviver` 的耗时变化均在同轮 A/A 波动内。两种大数组的 GC 次数在第二轮增加。[独立堆检查](performance/2026-12-26-json-parse.md#原文记录与堆占用)中，释放解析器、仅保留解析结果后，两版堆增量中位数相同。

### 批量创建函数与首次调用

**2026-12-26 · `e6cd565` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[简单函数形参名称表对照](performance/2026-12-26-lazy-parameter-slots.md#复测绝对值)每次从预解析程序创建 8,192 个三形参函数。计时包含创建与下列首次调用。每项取 6 个版本对照进程，各预热 24 批、采样 24 批，每批执行一次。耗时和累计分配取中位数，GC 取均值。

| 场景 | 调用/批 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|---:|
| 创建 8192 个函数，不调用 | 1 | 146.8794 | 198.9961 | 22.76562 | 0.74306 | 90.3472 |
| 创建后首次调用其中 8 个 | 1 | 146.7590 | 227.4777 | 22.78125 | 0.71528 | 90.7569 |
| 创建后首次调用全部函数 | 1 | 281.3854 | 317.1052 | 44.43750 | 1.18056 | 166.2569 |

相对同轮 `62a1c5d`，零调用和少量调用各有 18/18 组少分配，配对降幅均约 3.18%。[独立堆检查](performance/2026-12-26-lazy-parameter-slots.md#持有函数的堆占用)中，三形参函数零调用时少占 512 KiB，仅调用 8 个时少占 511.5 KiB，全部调用后差异消失。三轮耗时变化都在 A/A 波动内。零调用时两版各 264 批合计 GC 次数为 165 → 190。全部首次调用的批次 P95 前两轮升高，补测差距缩至 0.35 ms。

### 综合脚本与真实库

**2026-12-25 · 混合脚本 `e6cd565`，真实库 `3e0cdab` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[混合脚本复测](performance/2026-12-26-lazy-parameter-slots.md#复测绝对值)和[真实库对照](performance/2026-12-25-integrated-workloads.md#复测绝对值)依次测量复用 AST、源码无缓存和源码缓存命中。每项取 6 个版本对照进程。混合脚本每进程预热 24 批、采样 16 批，CSV 为 24 / 12，Base64 为 32 / 16。按调用折算后，耗时和累计分配取中位数，GC 取均值。每批调用多次时，P95 描述批均值。

| 负载与路径 | 调用/批 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|---:|
| 混合脚本 · 复用 AST | 1 | 80.7877 | 90.5402 | 19.50000 | 0.80208 | 10.6667 |
| 混合脚本 · 源码无缓存 | 1 | 83.3140 | 90.7266 | 19.68750 | 0.85417 | 12.3646 |
| 混合脚本 · 缓存命中 | 1 | 76.9432 | 84.6871 | 19.50000 | 0.88542 | 11.5104 |
| d3-dsv · 复用 AST | 3 | 57.0817 | 63.0142 | 6.83854 | 0.30093 | 6.4167 |
| d3-dsv · 源码无缓存 | 3 | 62.2403 | 69.5206 | 7.91667 | 0.39352 | 10.4907 |
| d3-dsv · 缓存命中 | 3 | 51.6452 | 56.8624 | 6.83854 | 0.37500 | 7.6435 |
| base64-js · 复用 AST | 5 | 18.6614 | 21.1074 | 3.85312 | 0.16042 | 2.2458 |
| base64-js · 源码无缓存 | 5 | 22.8305 | 26.7565 | 4.64375 | 0.22917 | 4.3521 |
| base64-js · 缓存命中 | 5 | 17.6130 | 19.9493 | 3.85312 | 0.23125 | 3.0479 |

本轮混合脚本相对 `62a1c5d` 的三条路径配对耗时降幅为 +0.57%、−0.44%、−0.31%，均在 A/A 波动内。[上一轮综合对照](performance/2026-12-25-integrated-workloads.md#配对结果)从 `2badd94` 到 `3e0cdab`，混合脚本耗时下降 6.48% 至 8.02%，Base64 少分配 10.90% 至 12.86%，CSV 耗时变化在波动内。组内顺序固定，不能用不同路径的绝对值差异估算缓存收益。

### 计算

**2026-12-18 · `509a139` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

数据取自[三版交叉对比](performance/2026-12-18.md)中的候选版本。每个场景在 6 个独立进程中各测 9 次，共 54 个正式样本。每次调用执行 20,000 次循环。耗时和分配量按调用取中位数，GC 次数与 GC 耗时按调用取平均值。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 局部算术 | 46.10 | 57.27 | 14.188 | 0.54 | 7.65 |
| 位运算 | 97.84 | 105.93 | 28.844 | 1.19 | 16.09 |
| TypedArray 位运算 | 177.30 | 188.32 | 54.031 | 2.22 | 25.72 |
| 函数调用 | 94.04 | 101.53 | 32.781 | 1.37 | 14.65 |

[ComputeBenchmark](../vibe-js-core/src/jvmBenchmark/kotlin/ComputeBenchmark.kt) 复用预解析的 AST。计时包含调用基准方法和脚本执行，不含 SSH 传输、进程启动、引擎初始化、词法和语法分析。

保留上表作为原始计算基线。2026-12-22 的[同负载复测](performance/2026-12-22-identifier-cache.md#各场景的绝对值)比较了 `cc02da4` 和 `4d43c80`。局部算术和两组位运算少分配 2.55% 至 6.44%，频繁调用函数多分配 0.46%。各项配对耗时变化均在同轮 A/A 最大波动内。

同日的[成员缓存改动后复测](performance/2026-12-22-member-cache.md#计算组复测)比较了 `b8c7e4d` 和 `3212ed2`。TypedArray 位运算两轮均少分配 5.22%，首轮的耗时改善没有在加长预热后复现。局部算术的 P95 两轮均偏高。

#### TypedArray 数值运算后复测

**2026-12-24 · `3fcb3e4` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[三版交叉对照](performance/2026-12-24-typedarray-numeric.md#复测绝对值)沿用每次调用 20,000 轮、每批 1 次。下表取最终版 6 个对照进程，每进程预热 16 批、采样 12 批。耗时和分配取中位数，GC 按调用取均值。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 局部算术 | 45.1887 | 60.9191 | 13.26562 | 0.52778 | 7.9028 |
| 位运算 | 96.2165 | 104.1093 | 27.46875 | 1.15278 | 17.2222 |
| TypedArray 位运算 | 159.5555 | 171.7879 | 41.67188 | 1.72222 | 23.5139 |
| 函数调用 | 92.0340 | 105.7430 | 32.03125 | 1.23611 | 18.2639 |

相对同轮的 `126c0ba`，TypedArray 位运算两轮共 12 组都更快，复测配对耗时下降 11.00%，累计分配下降 16.50%。纯位运算和函数调用的复测耗时变化在 A/A 波动内。局部算术的 P95 首轮降低、复测升高。

#### 普通函数调用后复测

**2026-12-24 · `c7ad22a` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[普通函数调用三版对照](performance/2026-12-24-function-calls.md#复测绝对值)保留原有 `compute` 顺序，每批调用一次，循环 20,000 轮。下表取追加对照中最终版的 12 个进程，每进程预热 16 批、采样 12 批。耗时和累计分配取中位数，GC 按调用取均值。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 局部算术 | 45.6913 | 62.3907 | 13.26562 | 0.52778 | 7.7917 |
| 位运算 | 95.2628 | 104.3751 | 27.46875 | 1.11111 | 17.1806 |
| TypedArray 位运算 | 154.8310 | 167.6899 | 41.67188 | 1.70833 | 23.8681 |
| 函数调用 | 79.9659 | 90.3092 | 26.21875 | 1.09028 | 15.9236 |

相对同轮的 `d8755e5`，包含全局变量读写的双参加法三轮共 24 组都更快。追加对照的配对耗时下降 12.98%，累计分配下降 18.13%。其他三项的耗时变化都在同轮 A/A 波动内。局部算术 P95 三轮均升高，追加对照从 59.9230 升至 62.3907 ms。

#### 最新计算组复测

**2026-12-24 · `3e0cdab` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[表达式求值对照](performance/2026-12-24-expression-evaluation.md#配对结果)继续使用每批 1 次、每次 20,000 轮的 `compute`。本表沿用上次每进程预热 16 批、采样 12 批的口径，取 B 版 6 个对照进程。耗时和分配取中位数，GC 取均值。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 局部算术 | 39.6613 | 60.8542 | 10.06250 | 0.38889 | 7.5833 |
| 位运算 | 82.2795 | 90.5204 | 21.51562 | 0.86111 | 13.4861 |
| TypedArray 位运算 | 143.6120 | 152.9325 | 35.71875 | 1.47222 | 20.7361 |
| 函数调用 | 72.4165 | 80.0343 | 23.01562 | 0.94444 | 12.8333 |

相对同轮的 `d0755a9`，局部算术和两种位运算在四轮各有 24/24 组更快。预热 16 批时，局部算术配对耗时下降 10.90%，分配下降 24.16%，P95 从 56.6470 升至 60.8542 ms。[第 33 批的峰值](performance/2026-12-24-expression-evaluation.md#预热与尾延迟)在两轮加长预热中都重现。预热 50 批后的正式窗口内，配对耗时下降 16.32%，P95 从 54.3057 降至 43.2192 ms。

### 表达式求值

**2026-12-24 · `3e0cdab` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[`expressions` 组](performance/2026-12-24-expression-evaluation.md#负载与校验)复用预解析 AST。每批执行 1 次，每次循环 20,000 轮。下表取 B 版 6 个对照进程，每进程预热 32 批、采样 16 批。耗时和分配取中位数，GC 取均值。含 `await` 的操作数见[异步](#异步)。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 中间和命中小整数缓存 | 60.3864 | 69.1459 | 15.56250 | 0.63542 | 9.5000 |
| 中间和超出缓存 | 61.7912 | 72.6063 | 16.01562 | 0.65625 | 11.6667 |
| 大数值字面量 | 59.7288 | 68.2318 | 16.01562 | 0.65625 | 10.7292 |
| 逻辑短路 | 67.8829 | 76.0968 | 18.31250 | 0.75000 | 11.7188 |

四项三轮各有 18/18 组更快。最长预热下，三种加法相对同轮基线的配对耗时下降 17.13% 至 19.12%，分配下降 22.22% 至 23.92%。逻辑短路负载耗时下降 7.33%，循环条件和位运算也受益。不能由整段脚本的结果推断单个短路运算符提速。

### 普通函数调用

**2026-12-25 · `calls` 用 `e6cd565`，`callforms` 保留 12 月 24 日的 `c7ad22a` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[高频调用复测](performance/2026-12-26-lazy-parameter-slots.md#复测绝对值)与[调用方式对照](performance/2026-12-24-function-calls.md#负载与校验)每项取 6 个对照进程，各采样 10 批。前七项 `calls` 预热 14 批，后四项 `callforms` 预热 16 批。除固定输入的递归外，每次基准调用循环 20,000 轮。无调用对照每批执行两次，P95 描述批均值。其他各项每批一次。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 局部加一（无调用） | 35.7326 | 39.3270 | 10.03906 | 0.41667 | 6.4333 |
| 局部 0 实参 | 63.5334 | 70.2557 | 19.96875 | 0.81667 | 11.8333 |
| 局部 1 实参 | 70.0983 | 76.8334 | 23.32812 | 0.93333 | 13.0167 |
| 局部 2 实参 | 73.7494 | 81.5172 | 24.39062 | 1.01667 | 14.3333 |
| 局部 3 实参 | 78.1443 | 88.0016 | 25.60938 | 1.03333 | 15.4167 |
| 局部 2 实参无形参 | 69.0063 | 78.1706 | 21.95312 | 0.90000 | 12.2667 |
| 局部双参加法 | 71.6610 | 118.3257 | 23.01562 | 0.98333 | 14.0333 |
| 方法调用 | 90.6689 | 101.7602 | 30.65625 | 1.23333 | 17.4667 |
| 展开调用 | 372.6458 | 383.2235 | 133.59375 | 5.56667 | 72.9333 |
| 读取上次调用的闭包 | 198.2679 | 205.8471 | 67.78125 | 2.80000 | 36.6500 |
| 递归 fib(20) | 81.0552 | 89.0527 | 24.16406 | 1.00000 | 14.8167 |

相对同轮 `62a1c5d`，高频调用的分配几乎不变。局部 2 实参有 9/12 组偏慢，两轮配对耗时增加 1.88% 和 1.33%，均在同轮 A/A 波动内。[首次优化普通调用](performance/2026-12-24-function-calls.md)时，0 至 3 个实参直接调用的复测耗时下降 14.42% 至 15.74%，累计分配下降 17.45% 至 19.15%。两次实验使用不同的对照版本。

### TypedArray 逐元素读写

**2026-12-24 · `3fcb3e4` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[逐元素对照](performance/2026-12-24-typedarray-numeric.md#负载与校验)每次调用循环 20,000 轮，循环访问 256 个槽位。复测每场景取最终版 6 个对照进程，各预热 14 批、采样 10 批。按调用折算后，耗时和累计分配取中位数，GC 取均值。每批两次调用时 P95 描述批均值的分布。

| 场景 | 调用/批 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|---:|
| Uint8Array 读取 | 2 | 64.7387 | 68.8161 | 17.39062 | 0.72500 | 10.2083 |
| Uint32Array 读取 | 2 | 65.8021 | 71.1596 | 17.85156 | 0.74167 | 10.8833 |
| Uint8Array 写入 | 2 | 68.3824 | 72.7798 | 18.54688 | 0.78333 | 11.8667 |
| Uint32Array 写入 | 2 | 68.7497 | 75.4104 | 18.54688 | 0.79167 | 11.8167 |
| Uint8Array 先写后读 | 1 | 113.3564 | 121.5848 | 31.14062 | 1.35000 | 19.9667 |
| Uint32Array 先写后读 | 1 | 114.9853 | 124.9069 | 31.59375 | 1.31667 | 18.0000 |

两种视图的写入各有 12/12 组更快。复测写入耗时分别下降 12.86% 和 9.60%，累计分配分别下降 19.29% 和 15.32%。纯读取未见稳定提速。先写后读两轮都减少了分配，耗时改善各有一轮落在 A/A 波动内。

### 标签模板

**2026-12-23 · `7cf765c` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

数据取自[标签模板缓存与对象存活对照](performance/2026-12-23-template-cache.md#标签模板复测绝对值)。每次调用在同一站点求值 1,000 次，每批调用 8 次。每个场景取候选版 6 个对照进程，每进程预热 28 批、采样 14 批。耗时和分配按批折算到每次调用，P95 描述批均值，GC 按调用取平均值。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 首个站点 | 10.1258 | 11.2011 | 3.23438 | 0.11756 | 1.7976 |
| 2,048 个临时源码站点后 | 10.0154 | 11.0361 | 3.23438 | 0.11607 | 1.4271 |
| 2,048 个预解析站点后 | 10.0505 | 11.0334 | 3.23438 | 0.11607 | 1.5253 |

积累 2,048 个站点后，两种入口各有 12/12 组更快，复测配对耗时分别下降 71.50% 和 71.10%。首个站点没有稳定提速。独立的[对象存活检查](performance/2026-12-23-template-cache.md#对象存活检查)中，四种临时源码和动态代码路径在 GC 后仍可达的模板合计从 512 个降至 0 个。

### 成员读写

#### 按需建表后的成员读写

**2026-12-31 · `9b052ca` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[成员读写对照](performance/2026-12-31-lazy-own-properties.md#对象读写与混合脚本)沿用每进程预热 30 批、采样 16 批，每次调用循环 1,000 轮。下表取保留版 6 个对照进程的批均值，耗时和累计分配取中位数，GC 取均值。相对 `71cd4d3`，三项配对耗时降幅依次为 0.80%、−1.26%、0.21%，均在同轮 A/A 波动内。

| 场景 | 每批调用数 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|---:|
| 固定对象读取 | 40 | 2.5134 | 2.7564 | 0.62344 | 0.02474 | 0.3768 |
| 固定对象写入 | 40 | 1.9315 | 2.1740 | 0.46289 | 0.01797 | 0.2799 |
| 交替对象读写 | 24 | 5.3581 | 5.8379 | 1.33594 | 0.05382 | 0.8876 |

#### 表达式求值后复测

**2026-12-24 · `3e0cdab` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

数据取自[表达式求值后的成员复测](performance/2026-12-24-expression-evaluation.md#复测绝对值)。每次调用循环 1,000 轮。每个场景取候选版 6 个对照进程，每进程预热 30 批、采样 16 批。耗时和分配按批折算到每次调用，P95 描述批均值，GC 按调用取平均值。

| 场景 | 每批调用数 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|---:|
| 固定对象读取 | 40 | 2.5589 | 2.7201 | 0.62344 | 0.02422 | 0.3716 |
| 固定对象写入 | 40 | 1.9071 | 2.4911 | 0.46289 | 0.01849 | 0.2974 |
| 交替对象读写 | 24 | 5.3708 | 5.7961 | 1.33594 | 0.05295 | 0.7691 |

相对同轮的 `d0755a9`，三项分配下降 9.33% 至 12.93%，配对耗时降幅均在同轮 A/A 波动内。固定写入的批均值 P95 首轮下降，复测从 2.1970 升至 2.4911 ms。[上次成员缓存对照](performance/2026-12-22-member-cache.md)中，六种函数成员访问场景各自仍可达的 1 MiB 缓冲区从 8 个降至 0 个，显式闭包仍保留 8 个。本轮未复测对象存活。

### 标识符与闭包

**2026-12-25 · `3e0cdab` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[综合负载中的变量访问](performance/2026-12-25-integrated-workloads.md#复测绝对值)沿用[全局标识符缓存复测](performance/2026-12-23-global-identifier-cache.md#复测绝对值)的参数。每次调用循环 20,000 轮，每个场景取 6 个版本对照进程。`globals` 每进程预热 10 批、采样 8 批，`identifiers` 预热 20 批、采样 12 批。按批次折算到每次调用，耗时和分配取中位数，GC 取均值。每批调用多次时，P95 描述批均值。

| 基准组 | 场景 | 每批调用数 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---|---:|---:|---:|---:|---:|---:|
| `globals` | 全局变量读取 | 2 | 55.7030 | 62.8515 | 15.54688 | 0.63542 | 10.5312 |
| `globals` | 全局变量写入 | 2 | 44.9918 | 50.3126 | 13.72656 | 0.56250 | 9.0521 |
| `globals` | 全局变量复合赋值 | 3 | 37.2032 | 41.0349 | 10.51562 | 0.43750 | 7.1389 |
| `identifiers` | 局部变量读取 | 1 | 60.6583 | 67.7638 | 15.54688 | 0.63889 | 9.5278 |
| `identifiers` | 局部变量自增 | 1 | 27.6165 | 44.3206 | 9.89062 | 0.37500 | 5.9306 |
| `identifiers` | 局部变量复合赋值 | 1 | 38.8292 | 50.6330 | 10.51562 | 0.44444 | 6.7917 |
| `identifiers` | 全局变量自增 | 1 | 27.1211 | 39.7876 | 9.89062 | 0.38889 | 6.5417 |

相对同轮 `2badd94`，全局读取、写入、复合赋值与自增各 12/12 组更快。局部自增首轮的 P95 偏高，复测未重现第 18 批的峰值。[保留 AST 的存活检查](performance/2026-12-25-integrated-workloads.md#对象存活与集合槽位)中，已删除的缓冲区和旧全局对象从各 8/8 存活降至 0/8。

**闭包查找沿用 2026-12-22 的 `4d43c80`。** [上次标识符与闭包对照](performance/2026-12-22-identifier-cache.md)中的 `closures` 每进程预热 30 批、采样 16 批，每批调用 32 次。本轮没有重测闭包。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 闭包变量查找 | 3.4868 | 3.7265 | 0.78662 | 0.03092 | 0.4274 |

单独检查对象存活时，五组局部变量场景中仍可达的 1 MiB 缓冲区从 40 个降到 0 个。两轮闭包对照中，最终版比原版少分配约 5.54%，但 12 组配对有 8 组略慢。闭包 P95 描述批均值，不能与 `objects` 组每批 4 次的结果直接比较。

### Map 与 Set

**2026-12-25 · `3e0cdab` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[综合负载的集合组](performance/2026-12-25-integrated-workloads.md#配对结果)沿用[上次集合对照](performance/2026-12-23-collection-storage.md#复测绝对值)的 14 批预热、10 批采样口径，取 6 个版本对照进程。按批折算到每次调用，耗时和分配取中位数，P95 描述批均值，GC 取均值。最后四项只计时增删完成后的遍历，每次调用对 Map 和 Set 各完整遍历 256 次。

| 场景 | 每批调用数 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|---:|
| 普通查找 | 2 | 39.6609 | 48.1667 | 11.08594 | 0.45833 | 7.2417 |
| 普通增删 | 2 | 26.3219 | 30.3600 | 6.71484 | 0.26667 | 4.2167 |
| 密集遍历 | 4 | 10.2172 | 13.5872 | 2.75781 | 0.09167 | 1.6000 |
| 完整遍历后增删 10,000 轮 | 8 | 7.3269 | 9.3387 | 1.91211 | 0.06667 | 1.1104 |
| 丢弃后增删 1,000 轮 | 8 | 6.8230 | 7.7680 | 1.91016 | 0.06458 | 1.0167 |
| 丢弃后增删 10,000 轮 | 8 | 6.7967 | 7.5043 | 1.91016 | 0.06458 | 0.9333 |
| 提前退出后增删 10,000 轮 | 8 | 7.0470 | 8.3379 | 1.91016 | 0.06667 | 1.0458 |

相对同轮 `2badd94`，中断遍历后增删 10,000 轮的两项三轮各有 18/18 组更快。固定一个有效条目，中断后增删 100,000 轮的槽位数各从 100,001 降到 31。普通增删的累计分配下降 2.48%。完整遍历后反复增删的对照没有稳定提速，密集遍历后两轮 P95 偏高。另见[预热 24 批后的绝对值](performance/2026-12-25-integrated-workloads.md#复测绝对值)。

### 普通 `for (let …)` 循环

**2026-12-22 · `3780a28` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

采用[循环绑定对照](performance/2026-12-22-for-let.md)中 12 组复测的候选版本数据。每次调用执行 10,000 轮，每批调用 4 次。每个场景在 12 个独立进程中各预热 10 批、正式采样 12 批。耗时与分配按批折算到每次调用，P95 描述批均值的分布，GC 指标按调用取平均值。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 求和 | 22.9019 | 25.6412 | 7.08203 | 0.27083 | 3.8889 |
| 数组读取 | 31.8354 | 36.2764 | 8.68359 | 0.33333 | 5.0122 |
| 首轮闭包捕获 | 46.8847 | 52.2325 | 15.86328 | 0.60938 | 8.8073 |

求和与数组读取在两轮共 18 组配对中均更快，复测的配对耗时分别下降 40.89% 和 32.52%。首轮即创建闭包时继续逐轮复制，未观察到稳定的耗时变化。

### 数组连续写入与远端索引

**2026-12-22 · `4e01648` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

采用[稀疏数组对照](performance/2026-12-22-sparse-array.md)中加长预热后的候选版本数据。每个场景在 6 个独立进程中各预热 20 批、采样 12 批。耗时和累计分配按批折算到每次调用后取中位数，P95 描述批均值的分布，GC 指标按调用取平均值。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（KiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 顺序写入 1,024 项 | 7.4497 | 7.9513 | 1,686.000 | 0.06510 | 0.9288 |
| 逆序填满 1,024 项 | 7.5584 | 8.1114 | 1,727.000 | 0.06684 | 0.9366 |
| 空数组写入索引 32,767 | 0.0867 | 0.1273 | 10.125 | 0.00038 | 0.0059 |
| 2,048 项后写入索引 1,000,001 | 0.4658 | 0.5644 | 172.750 | 0.00738 | 0.1006 |

两种远端写入在两轮共 12 组对照中均更快，复测配对耗时分别下降 88.11% 和 49.14%。顺序写入未见稳定变化。逆序填满在 12 组中有 10 组略慢，复测累计分配增加 2.39%。

### ArrayBuffer 存储与转移

**2026-12-22 · `7a70c68` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

采用[存储与转移对照](performance/2026-12-22-arraybuffer.md)中加长预热后的候选版本数据。每个场景在 6 个独立进程中各预热 10 批、采样 12 批。耗时与分配按批折算到每次调用后取中位数，P95 描述批均值的分布，GC 指标按调用取平均值。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（KiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 初始 64 KiB，上限 1 MiB | 0.1241 | 0.1516 | 79.71 | 0.00185 | 0.0627 |
| 256 KiB 等长转移 | 0.1742 | 0.2369 | 273.71 | 0.00219 | 0.1175 |
| 32 KiB 逐步扩至 256 KiB | 0.2332 | 0.2631 | 317.56 | 0.00231 | 0.1364 |

三个场景在两轮共 12 组配对中均更快。复测时，按需分配和等长转移的累计分配分别下降 92.33% 和 48.71%，逐步扩容增加 12.93%。三个场景的 GC 总次数均下降，但等长转移和逐步扩容的阻塞 GC 次数均上升。

### TypedArray 复制

**2026-12-24 · `3fcb3e4` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

本次[复制回归对照](performance/2026-12-24-typedarray-numeric.md#复测绝对值)沿用[上次同类型复制复测](performance/2026-12-21-typedarray-set.md)的批次大小。每个场景复用视图和预解析脚本，在 6 个进程中各预热 16 批、采样 12 批。耗时和累计分配按批折算到每次调用后取中位数，P95 描述批均值的分布，GC 指标按调用取平均值。

| `Uint8Array.set` 场景 | 耗时中位数（ms） | P95（ms） | 分配（KiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 64 B 独立复制 | 0.0370 | 0.0648 | 4.06 | 0.00014 | 0.0014 |
| 256 KiB 独立复制 | 0.0651 | 0.0879 | 4.12 | 0.00022 | 0.0031 |
| 64 KiB 向右重叠复制 | 0.0393 | 0.0599 | 4.16 | 0.00019 | 0.0023 |

三个脚本均包含复制前后的元素读写，复测累计分配均下降约 10%。三项复测耗时降幅均在各自的 A/A 波动内，64 B 场景正式采样后段仍明显更快。不能据此推断底层复制提速。

### 异步

**2026-12-24 · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

[`async` 和 `operands` 组](performance/2026-12-24-expression-evaluation.md#配对结果)沿用[上次异步对照](performance/2026-12-19-promise-then.md)的 40 批预热口径，[`resolve` 组](performance/2026-12-19-promise-resolve.md)保留 2026-12-19 的基线。每场景在 6 个对照进程中各采 20 批。耗时和分配量按批折算到每次调用后取中位数，P95 描述批均值的分布，GC 指标按调用取平均值。

| 引擎提交 | 场景 | 耗时中位数（ms） | P95（ms） | 分配（KiB） | GC 次数 | GC 耗时（ms） |
|---|---|---:|---:|---:|---:|---:|
| `f934df6` | 100 次 `Promise.resolve(i)` | 0.4929 | 0.8950 | 132.5 | 0.00521 | 0.0664 |
| `f934df6` | 100 次 `Promise.resolve(已有 Promise)` | 0.3917 | 0.6855 | 123 | 0.00443 | 0.0544 |
| `f934df6` | 100 次直接 `await i` | 1.2524 | 1.9100 | 197 | 0.00625 | 0.1151 |
| `3e0cdab` | 100 级 Promise 链 | 1.3998 | 2.8579 | 424 | 0.01458 | 0.4458 |
| `3e0cdab` | 100 次 `await Promise.resolve(i)` | 1.7746 | 2.8625 | 262 | 0.00990 | 0.1901 |
| `3e0cdab` | 1,000 个独立微任务 | 15.9392 | 33.2279 | 4,776 | 0.16250 | 6.3833 |
| `3e0cdab` | 左操作数 await | 1.6782 | 2.0410 | 266.5 | 0.01068 | 0.1552 |
| `3e0cdab` | 右操作数 await | 1.5477 | 1.9301 | 266.5 | 0.01068 | 0.1701 |

五项配对耗时变化均在同轮 A/A 波动内。左右操作数挂起时分配分别下降 2.57% 和 2.60%。原 `async/await` 场景三轮批均值 P95 均升高，预热 50 批后仍从 2.3085 升至 2.4289 ms，详见[预热与尾延迟](performance/2026-12-24-expression-evaluation.md#预热与尾延迟)。

保留上述 40 批预热口径。[综合负载对照](performance/2026-12-25-integrated-workloads.md#预热与尾延迟)改用更早的 `2badd94` 为起点，`async/await` 预热 24、50 批时 P95 都略降，耗时变化未超过同轮波动。

### 对象、引擎生命周期与解析

这 11 个场景沿用[扩展基准的同版本测量](performance/2026-12-18-extended.md#加长预热复测)。引擎取自 `421f1f4`，该提交的 `commonMain` 与 `509a139` 相同。该轮只测量同一份 DEX 的波动。

2026-12-23 的[普通脚本解析对照](performance/2026-12-23-template-cache.md#普通脚本解析对照)为避免 ART 分配计数异常，使用了更大的批次。四项耗时变化在复测中均落在同轮 A/A 波动范围内，保留原批次的基线。

2026-12-31 的[对象与混合脚本对照](performance/2026-12-31-lazy-own-properties.md#对象读写与混合脚本)使用不同的预热或采样批数，保留原基线。`objects` 组包含单个五属性字面量，批量创建 10,000 个对象见[普通对象属性表](#普通对象属性表)。

## 选择基准组

按要验证的路径选择 `--suites`。同一组内按表中顺序运行，每个场景先预热再采样。**一个批次是一个样本**。短操作在同一批内连续调用多次，降低计时开销和 ART 分配计数更新粒度的影响。各场景的固定调用数与预期结果见[场景清单](../tools/android_benchmark/workloads.py)。

| 基准组 | 按顺序执行的场景 | 每批调用数 | 计时边界 |
|---|---|---|---|
| `compute`（默认） | 局部算术、位运算、TypedArray 位运算、函数调用 | 各 1 | 复用 AST，循环次数由 `--iterations` 指定 |
| [`expressions`](../vibe-js-core/src/jvmBenchmark/kotlin/ComputeBenchmark.kt) | 中间和命中小整数缓存、超出缓存、大数值字面量、逻辑短路 | 10,000 轮时各 2，其他规模各 1 | 与 `compute` 共用 `--iterations`。改变加数的值或来源，每批至少 20,000 轮 |
| [`calls`](../vibe-js-core/src/jvmBenchmark/kotlin/ComputeBenchmark.kt) | 局部加一、0 至 3 个实参直接调用、2 个实参无形参、局部双参加法 | 20,000 轮时为 2、1、1、1、1、1、1 | 同一局部循环。无调用对照每批至少 40,000 轮，其他场景至少 20,000 轮 |
| [`callforms`](../vibe-js-core/src/jvmBenchmark/kotlin/ComputeBenchmark.kt) | 方法、展开、读取上次调用的闭包、递归 | 20,000 轮时各 1 | 前三项按 `--iterations` 循环，方法调用每批至少 20,000 轮。递归固定执行一次 `fib(20)` |
| [`numeric`](../vibe-js-core/src/jvmBenchmark/kotlin/ComputeBenchmark.kt) | 先读取，再写入，最后先写后读，每项依次测 Uint8Array、Uint32Array | 20,000 轮时为 2、2、2、2、1、1 | 与 `compute` 共用 `--iterations`。只读数据在计时外准备，写入场景计入循环后的 256 项加权校验，混合场景逐次读回求和 |
| [`identifiers`](../vibe-js-core/src/jvmBenchmark/kotlin/ComputeBenchmark.kt) | 局部变量读取、自增、复合赋值、全局变量自增 | 各 1 | 与 `compute` 共用源码和 `--iterations`，独立启动进程 |
| [`globals`](../vibe-js-core/src/jvmBenchmark/kotlin/ComputeBenchmark.kt) | 全局变量读取、写入、复合赋值 | 20,000 轮时为 2、2、3 | 复用顶层 `var` 脚本的 AST。按 `--iterations` 调整每批调用数，读写各至少 40,000 轮，复合赋值至少 50,000 轮，逐次核对结果 |
| [`members`](../vibe-js-core/src/jvmBenchmark/kotlin/ObjectEnvironmentBenchmark.kt) | 固定对象读取、固定对象写入、交替对象读写 | 40、40、24 | 每次调用固定循环 1,000 轮。前两项复用 `objects` 的脚本，第三项逐轮切换两个对象。独立预热和采样 |
| [`ownprops`](../vibe-js-core/src/jvmBenchmark/kotlin/ObjectEnvironmentBenchmark.kt) | 空对象、首次写入、单属性、四属性、双元素密集数组、JSON 双元素子数组 | 2、2、2、1、2、2 | 复用 AST，每次创建 10,000 个实例并保留到校验。最后一项在计时前准备 JSON 文本，计入解析 |
| [`closures`](../vibe-js-core/src/jvmBenchmark/kotlin/ObjectEnvironmentBenchmark.kt) | 闭包内读取 4 个外层变量 | 32 | 复用 `objects` 的闭包脚本，每次调用固定循环 1,000 轮。单独预热和采样 |
| [`functions`](../vibe-js-core/src/jvmBenchmark/kotlin/ObjectEnvironmentBenchmark.kt) | 创建后不调用、每隔 1,024 项调用一个、全部调用一次 | 各 1 | 复用 AST，每批重新创建并持有 8,192 个三形参函数。创建和首次调用一起计时 |
| [`json`](../vibe-js-core/src/jvmBenchmark/kotlin/StandardLibraryBenchmark.kt) | 小对象、10,000 个数字的数组、2,000 个五字段对象的数组、小对象带 `reviver` | 12、2、1、1 | 复用脚本 AST。每次基准调用解析小对象 100 次或大数组 1 次。大文本在计时外生成，回调累计 `context.source` 长度 |
| [`stringify`](../vibe-js-core/src/jvmBenchmark/kotlin/StandardLibraryBenchmark.kt) | 小对象，随后对 1,024 个属性的对象、4,096 项数组和 64 层嵌套依次测紧凑与两空格缩进输出 | 12、48、48、10、10、160、64 | 复用脚本 AST。小对象每次调用创建一次、序列化 100 次并累加长度。大输入在计时前准备，每次序列化一次并比较全文，批后另核对长度 |
| [`loops`](../vibe-js-core/src/jvmBenchmark/kotlin/ForLetBenchmark.kt) | 普通 `for (let …)` 求和、数组读取、首轮闭包捕获 | 各 4 | 复用 AST，每次调用固定循环 10,000 次，闭包在循环结束后调用 |
| [`collections`](../vibe-js-core/src/jvmBenchmark/kotlin/CollectionIterationBenchmark.kt) | Map 与 Set 查找、增删、密集遍历，完整遍历、丢弃迭代器（两种轮数）或提前退出后增删再遍历 | 2、2、4、8、8、8、8 | 前三项分别测 4,096 轮查找、2,048 轮增删和各 64 项遍历 16 次。后四项在计时外准备增删历史，计时内各遍历 256 次 |
| [`sparse`](../vibe-js-core/src/jvmBenchmark/kotlin/SparseArrayBenchmark.kt) | 顺序写入、逆序填满、空数组写入远端索引、已有连续元素后写入远端索引 | 16、16、256、192 | 复用 AST，每次新建数组，最后一项计入 `split("")` 创建连续元素的成本 |
| [`buffers`](../vibe-js-core/src/jvmBenchmark/kotlin/ArrayBufferBenchmark.kt) | 初始 64 KiB、上限 1 MiB，256 KiB 等长转移，32 KiB 逐步扩至 256 KiB | 2,560、768、768 | 复用 AST，每次新建缓冲区与视图，计入读写、转移或扩容 |
| [`typedarray`](../vibe-js-core/src/jvmBenchmark/kotlin/TypedArraySetBenchmark.kt) | `Uint8Array.set` 独立缓冲区 64 B、256 KiB，同一缓冲区向右重叠 64 KiB | 512、384、512 | 复用视图和 AST，每次写入源和目标的尾字节、执行复制、读取目标尾字节 |
| [`async`](../vibe-js-core/src/jvmBenchmark/kotlin/AsyncBenchmark.kt) | 100 级 Promise 链、100 次 `await Promise.resolve(i)`、1,000 个独立微任务 | 16、16、2 | 复用 AST，包含清空微任务和读取返回 Promise 的落定结果 |
| [`operands`](../vibe-js-core/src/jvmBenchmark/kotlin/AsyncBenchmark.kt) | 加法左操作数挂起、右操作数挂起 | 各 32 | 每次调用 100 轮，复用 AST。每次读取返回 Promise 的落定结果，计时后逐次校验 |
| [`resolve`](../vibe-js-core/src/jvmBenchmark/kotlin/PromiseResolveBenchmark.kt) | 包装原始值、原样返回已有 Promise、直接 `await i`，每项各 100 次 | 32、32、16 | 复用 AST，已有 Promise 在计时前创建，循环内逐次核对对象身份 |
| [`objects`](../vibe-js-core/src/jvmBenchmark/kotlin/ObjectEnvironmentBenchmark.kt) | 对象字面量、属性读取、属性写入、闭包变量查找 | 512、8、8、4 | 复用 AST，后 3 项每次调用执行 1,000 次循环 |
| [`lifecycle`](../vibe-js-core/src/jvmBenchmark/kotlin/EngineLifecycleBenchmark.kt) | 创建引擎、创建并关闭、创建后执行 `1 + 2 * 3` 并关闭 | 各 8 | 每次新建引擎，第一项在批次计时和计数结束后关闭，后两项计入关闭成本 |
| [`parsing`](../vibe-js-core/src/jvmBenchmark/kotlin/ParsingBenchmark.kt) | 仅解析、源码执行、复用 AST、命中解析缓存 | 512、32、32、32 | 同一段求和脚本。源码执行每次解析，缓存容量为 4，首次填充在预热期 |
| [`mixed`](../vibe-js-core/src/jvmBenchmark/kotlin/ParsingBenchmark.kt) | 混合脚本，复用 AST、源码无缓存、缓存命中 | 各 1 | 每次 2,048 轮，含数组、对象、函数和 Map、Set 操作 |
| [`csv`](../vibe-js-core/src/jvmBenchmark/kotlin/ParsingBenchmark.kt) | d3-dsv 3.0.1，同上三条路径 | 各 3 | 包含库初始化及 64 行 CSV 格式化、解析、逐字段校验 |
| [`base64`](../vibe-js-core/src/jvmBenchmark/kotlin/ParsingBenchmark.kt) | base64-js 1.5.1，同上三条路径 | 各 5 | 包含库初始化及 512 字节编解码、逐字节校验 |
| [`templates`](../vibe-js-core/src/jvmBenchmark/kotlin/TaggedTemplateBenchmark.kt) | 首个标签模板站点、2,048 个临时源码站点后、2,048 个预解析站点后 | 各 8 | 三个独立引擎在计时前建立历史站点。每次调用在固定站点求值 1,000 次，逐次与准备阶段的模板对象比较 |

同一进程中后面的场景会继承先前的 JIT 和堆状态。只比较同一场景在相同顺序、负载和参数下的表现。两个场景相减无法精确拆出 `close()` 或缓存命中的净成本。独立 ART 进程也无法直接衡量应用冷启动、界面卡顿或宿主 I/O。

## 真机复测

### 准备环境

- **构建机**需要 Python 3.11 或更高版本、Git、OpenSSH、JDK 21 和 Android SDK。设置 `JAVA_HOME` 与 `ANDROID_HOME`。安装[版本目录](../gradle/libs.versions.toml)指定的 Android 平台和带 D8 的 Build Tools。构建脚本选择已安装的最高稳定版 Build Tools。
- **依赖**从 `GRADLE_USER_HOME` 下的缓存读取，未设置时使用用户目录中的 `.gradle`。首次使用可先构建项目的 JVM 测试和基准，缺包时按构建脚本提示核对具体版本。手机上无需安装 JDK。
- **设备**需能从 Termux 运行 `/apex/com.android.art/bin/dalvikvm64`，使用 Bash、OpenSSH 服务、`taskset`、`tar`、`sha256sum`、`timeout` 和 Termux:API 的 `termux-battery-status`。测试包的最低 API 为 35，库自身仍支持 `minSdk 24`。
- **环境检查**需能读取线程的 `Cpus_allowed_list`、CPU 调频信息、CPU 与电池温度。当前[设备脚本](../tools/android_benchmark/run.sh)识别 `cpu[0-9]*-*-usr` 和 `battery` 类型的传感器。换设备时先核对传感器、温度单位与允许使用的核心。小米 9 SE 已在无 root 条件下验证。

### 构建相同负载

在仓库根目录用 PowerShell 执行。以复现首份真机记录为例，按基线到候选版本的顺序传入提交。

```powershell
python -B tools/android_benchmark/build_dex.py e6b6046 317e262 509a139 --iterations 20000
```

[构建脚本](../tools/android_benchmark/build_dex.py)从每个 Git 提交提取 `vibe-js-core/src/commonMain/kotlin`。未提交的引擎改动不会进入测试。各版本共用当前工作区的版本目录、探针与同一份编译后的基准。脚本只在构建副本中调整计算循环次数。换工作区或复现旧记录时，核对 `manifest.json` 中的提交、各组源码摘要（`harnesses`）、[调用适配器](../tools/android_benchmark/ArtSuite.kt)摘要（`adapter`）、探针摘要与依赖版本。旧构建目录仍可运行原有基准组和复算原报告，新增组需要重新构建。

日常复测时，若 `HEAD` 就是待测改动且仅需和父提交比较，可改用 `python -B tools/android_benchmark/build_dex.py HEAD~1 HEAD`。只传 `HEAD` 可单独测量当前版本的波动。

| 传入的不同提交数 | A/A 测量 | 随后的版本对比 |
|---|---|---|
| 1 | 每轮 6 组，每组运行同一份 DEX 两次 | 仅测波动 |
| 2 | 用第二份 DEX 模拟两个版本 | 每轮按 AB、BA 交替，共 6 组 |
| 3 | 用第三份 DEX 模拟三个版本 | 每轮依次执行 ABC、CBA、BCA、ACB、CAB、BAC |

按提交传入顺序标为 A、B、C。每个字母代表某一基准组的一个全新 ART 进程。每组配对中，先对第一个基准组连续执行所有位置，再依次运行其余基准组。A/A 与版本对比采用相同的位置顺序。脚本先完成所有 A/A 组，再进行版本对比。

### 在手机上运行

使用构建成功后输出的 `build/android-benchmark/dex-*` 目录。下面的命令适用于 OpenSSH 已信任的目标。目标地址仅在本机输入。

```powershell
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --warmup 8 --samples 9 --cycles 1
```

复测[最初扩展的四组基准](performance/2026-12-18-extended.md)时，先用 `python -B tools/android_benchmark/build_dex.py 421f1f4` 构建单版本 A/A 测试包。下例按基准组分别运行，每组独立生成一份可校验的完整报告。分析 `Promise.resolve` 时，另用包含 `resolve` 组的测试包，按[小米 9 SE 上的对照方法](performance/2026-12-19-promise-resolve.md#复现与复核)分别运行 `--suites resolve` 和 `--suites async`。

```powershell
$dex = Read-Host '输入新构建目录'
$target = Read-Host '输入 SSH 目标 user@host'
foreach ($suite in 'async', 'objects', 'lifecycle', 'parsing') {
    python -B tools/android_benchmark/run.py $dex $target --suites $suite --cpu 7 --warmup 40 --samples 20 --cycles 1
    if ($LASTEXITCODE -ne 0) { break }
}
```

也可在一条命令中使用 `--suites async objects lifecycle parsing`，同一组只传一次。这样每组配对会依次运行四类基准，只生成一份报告。如果其中一项在允许的重试后仍失败，整份计划无效，不能从中挑选部分进程补到另一轮。

复测[普通对象属性表](performance/2026-12-31-lazy-own-properties.md#复现与核对)时使用 `35fae11` 的工具和基准。以下命令复现 `ownprops` 基线和两组同参数对照。两次 JSON 复测各自从 A/A 开始。`--iterations` 不改变 `ownprops` 每次创建的实例数。

```powershell
python -B tools/android_benchmark/build_dex.py 71cd4d3 9b052ca --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites ownprops --warmup 24 --samples 12 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites members --warmup 30 --samples 16 --cycles 1
1..2 | ForEach-Object {
    python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites json --warmup 50 --samples 20 --cycles 1
}
```

复测 [JSON 序列化](performance/2026-12-30-json-stringify.md#复现与核对)时使用 `45a5e2f` 的工具和基准。以下命令复现预热 32 批的基线。`stringify` 组的输入与每批调用数固定，不随 `--iterations` 变化。

```powershell
python -B tools/android_benchmark/build_dex.py 87936bb 551de6b --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites stringify --warmup 32 --samples 12 --cycles 1
```

复测 [JSON 解析](performance/2026-12-26-json-parse.md#复现与核对)时使用 `436c901` 的工具和基准。以下命令复现预热 50 批的基线。组内四项的输入与解析次数固定，`--iterations` 不改变 JSON 负载。

```powershell
python -B tools/android_benchmark/build_dex.py 161ac7b 83c6d9f --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites json --warmup 50 --samples 20 --cycles 1
```

复测[形参名称表按需创建](performance/2026-12-26-lazy-parameter-slots.md#复现与核对)时使用 `bb5e15b` 的工具和基准。以下三份计划分别复现函数创建、高频调用和混合脚本的当前基线。各轮预热参数和独立堆检查见记录。

```powershell
python -B tools/android_benchmark/build_dex.py 62a1c5d e6cd565 --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites functions --warmup 24 --samples 24 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites calls --warmup 14 --samples 10 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites mixed --warmup 24 --samples 16 --cycles 1
```

复测[综合负载](performance/2026-12-25-integrated-workloads.md#复现与核对)时使用 `061b654` 的工具和基准。运行 `csv` 或 `base64` 前，如本地缺少语料，先执行 `.\gradlew :vibe-js-conformance:downloadLibraryCorpus`。`--libraries` 同时核对两份文件的 SHA-256 并打入每版测试包，缺失或摘要不符会停止构建。其他组可省略该选项。以下各行复现 P4.0 综合基线与同期更新的变量、集合组，首轮和补测参数见记录。

```powershell
python -B tools/android_benchmark/build_dex.py 2badd94 3e0cdab --iterations 20000 --libraries
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites mixed --warmup 24 --samples 16 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites csv --warmup 24 --samples 12 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites base64 --warmup 32 --samples 16 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites globals --warmup 10 --samples 8 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites identifiers --warmup 20 --samples 12 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites collections --warmup 14 --samples 10 --cycles 1
```

复测[表达式求值](performance/2026-12-24-expression-evaluation.md#复现与核对)时使用 `d359d79` 的基准和工具。以下五份独立计划对应总览中的基线。检查局部算术第 33 批的峰值时，另将 `compute` 的预热与采样分别改为 32 / 16 和 50 / 20，保留负数和零编号的预热记录。

```powershell
python -B tools/android_benchmark/build_dex.py d0755a9 3e0cdab --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites compute --warmup 16 --samples 12 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites expressions --warmup 32 --samples 16 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites members --warmup 30 --samples 16 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites async --warmup 40 --samples 20 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites operands --warmup 40 --samples 20 --cycles 1
```

复测[普通函数调用](performance/2026-12-24-function-calls.md#复现与核对)时使用 `dcdcdc7` 的基准和工具。以下命令分别复现两组调用复测和追加的 12 组计算对照。首轮三组分别使用 `--warmup 6 --samples 8 --cycles 1`，计算组另有一次保持 16 批预热、12 批采样的 `--cycles 1` 复测。

```powershell
python -B tools/android_benchmark/build_dex.py d8755e5 2e4d3b6 c7ad22a --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites calls --warmup 14 --samples 10 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites callforms --warmup 16 --samples 10 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites compute --warmup 16 --samples 12 --cycles 2
```

复测[TypedArray 数值运算](performance/2026-12-24-typedarray-numeric.md#复现与核对)时使用含 `6a4c014` 的场景清单。以下三条运行命令分别生成加长预热后的独立报告。首轮 `numeric` 和 `compute` 改用 `--warmup 6 --samples 8`，`typedarray` 改用 `--warmup 8 --samples 8`。

```powershell
python -B tools/android_benchmark/build_dex.py 126c0ba b5e4816 3fcb3e4 --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites numeric --warmup 14 --samples 10 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites compute --warmup 16 --samples 12 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites typedarray --warmup 16 --samples 12 --cycles 1
```

复测[Map 与 Set 存储压缩](performance/2026-12-23-collection-storage.md#复现与核对)时使用含 `8c20e1c` 的基准工具。下面的命令复现加长预热后的对照，首轮改用 `--warmup 6 --samples 8`。集合负载的轮数固定，槽位探针另行运行。

```powershell
python -B tools/android_benchmark/build_dex.py 2ab51e4 35d733b
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites collections --warmup 14 --samples 10 --cycles 1
```

复测[标签模板](performance/2026-12-23-template-cache.md#复现与核对)时使用含 `df07ded` 的基准工具。下面的命令复现加长预热后的对照，首轮改为 `--warmup 12 --samples 10`。对象存活探针和放大批次的普通解析对照单独运行。

```powershell
python -B tools/android_benchmark/build_dex.py f6a19cf 7cf765c --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites templates --warmup 28 --samples 14 --cycles 1
```

复测[成员读写和计算组](performance/2026-12-22-member-cache.md#复现与核对)时使用含 `d8892c9` 的基准工具。以下两条运行命令分别生成独立报告，对应最终版加长预热后的两份计划。原有 `objects` 组的批次大小和运行顺序保持不变。

```powershell
python -B tools/android_benchmark/build_dex.py b8c7e4d 3212ed2 --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites members --warmup 30 --samples 16 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites compute --warmup 16 --samples 12 --cycles 1
```

复测[全局标识符缓存](performance/2026-12-23-global-identifier-cache.md#复现与核对)时，使用含 `a797363` 的场景清单和 `eb24b96` 的报告工具。以下命令分别复现两组加长预热后的对照。首轮 `globals` 改用 `--warmup 6 --samples 6`，`identifiers` 改用 `--warmup 10 --samples 12`。每批两次调用的 `identifiers` 补测使用独立工具副本。

```powershell
python -B tools/android_benchmark/build_dex.py 5f44ed9 84e16ce --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites identifiers --warmup 20 --samples 12 --cycles 1
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites globals --warmup 10 --samples 8 --cycles 1
```

复测[标识符缓存与闭包查找](performance/2026-12-22-identifier-cache.md#复现与核对)时，`identifiers` 从 `39a2839` 起可用，`closures` 从 `416d3c0` 起可用。以下命令在当前工具下分别构建两版和三版对照。要核对历史测试包摘要，按记录使用对应版本的工具。

```powershell
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/build_dex.py cc02da4 4d43c80 --iterations 20000
$pair = Read-Host '输入两版构建目录'
python -B tools/android_benchmark/run.py $pair $target --cpu 7 --suites identifiers --warmup 20 --samples 12 --cycles 1
python -B tools/android_benchmark/run.py $pair $target --cpu 7 --suites compute --warmup 8 --samples 9 --cycles 1
python -B tools/android_benchmark/build_dex.py cc02da4 9475bd2 4d43c80 --iterations 20000
$trio = Read-Host '输入三版构建目录'
python -B tools/android_benchmark/run.py $trio $target --cpu 7 --suites closures --warmup 30 --samples 16 --cycles 1
```

复测[同类型 TypedArray 复制](performance/2026-12-21-typedarray-set.md)时，在包含 `46dcd0f` 场景清单的工作区运行以下命令。旧版逐字节复制耗时较长，沿用异步组的 40 批预热可能触发单进程 120 秒超时。

```powershell
python -B tools/android_benchmark/build_dex.py 54f9f46 6af1734
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --suites typedarray --cpu 7 --warmup 16 --samples 12 --cycles 1
```

复测[普通 `for (let …)` 循环](performance/2026-12-22-for-let.md)时，使用 `6a058d3` 的场景清单。每批调用 4 次以减少 ART 分配计数不递增的情况。以下命令做 12 组 A/A 和 12 组交叉对照，首轮的 6 组对照使用 `--cycles 1`。

```powershell
python -B tools/android_benchmark/build_dex.py 879e579 3780a28 --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites loops --warmup 10 --samples 12 --cycles 2
```

复测[数组连续写入与远端索引](performance/2026-12-22-sparse-array.md)时，使用 `9c80821` 的场景清单。以下命令复现加长预热后的 6 组 A/A 和 6 组交叉对照。首轮使用 `--warmup 8 --samples 10`。

```powershell
python -B tools/android_benchmark/build_dex.py 5af2dd1 4e01648 --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites sparse --warmup 20 --samples 12 --cycles 1
```

复测[ArrayBuffer 存储与转移](performance/2026-12-22-arraybuffer.md)时，使用 `19853f5` 的场景清单。以下命令复现加长预热的 6 组对照。将参数改为 `--warmup 4 --samples 8` 即为首轮有效测量。两轮都从 6 组 A/A 开始。

```powershell
python -B tools/android_benchmark/build_dex.py 7366a17 7a70c68 --iterations 20000
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入已信任的 SSH 目标 user@host'
python -B tools/android_benchmark/run.py $dex $target --cpu 7 --suites buffers --warmup 10 --samples 12 --cycles 1
```

[运行脚本](../tools/android_benchmark/run.py)严格校验主机密钥。未配置受信任主机时，可以用 `--fingerprint` 传入已在手机端独立核实的 ED25519 主机指纹，或用 `--known-hosts` 指定受信任文件。登录可用 `--identity` 指定专用密钥，或加 `--password-auth` 由 OpenSSH 交互式询问密码。通过 `--port` 选择 SSH 端口。不要把设备地址、账号、密钥、指纹或密码写进仓库。

1. 手机在 Termux 私有临时目录核对 DEX 和运行计划的 SHA-256。独立进程使用 `-Xms16m -Xmx192m -Xusejit:true`。每个进程只初始化一个基准组。`--warmup` 和 `--samples` 分别指定每个场景的预热批数和正式批数。
2. 运行前等待最热 CPU 传感器不超过 45 °C、电池不超过 38 °C，最多等待 60 秒。进程结束时若 CPU 超过 65 °C 或电池超过 40 °C，停止本轮。传感器仅在进程边界采样。
3. `taskset` 将测试进程绑定到指定核心。[探针](../tools/android_benchmark/ArtBenchmark.java)在每批前后检查执行线程的亲和性和 ART 计数器。绑核不锁频。对比期间保持供电状态一致，报告会校验充电连接状态、ART 环境和采样时的频率上限。
4. 探针校验每次计算结果。分配计数不递增时保留异常记录，作废整个进程并最多重跑一次。计算错误、绑核失败或样本缺失会导致整轮无法通过校验。保留所有有效的慢样本。

### 复核本地结果

运行成功后，工具会在构建目录下的 `run-*/` 中生成结果。核对 `raw.log` 最后的 `COMPLETE` 与 `CLEAN`，确认计划执行完毕且手机临时目录已清理。可在本地重新运行[报告脚本](../tools/android_benchmark/report.py)，无需再次连接手机。

```powershell
$run = Read-Host '输入结果目录'
python -B tools/android_benchmark/report.py $run
```

| 文件 | 用途 |
|---|---|
| `config.json`、`raw.log` | 核对构建清单、分组、输出、异常和重跑原因 |
| `processes.csv` | 检查供电、温度、频率上限和重试 |
| `samples.csv` | 每行一批。`calls` 是调用数，耗时、分配和 GC 保留批次总量，`result` 是每次调用应得到的结果。编号小于等于 0 的记录只用于观察预热 |
| `pairs.csv` | 查看每组的 A/A 差异。多版本测试另列各组的版本降幅 |
| `report.md` | 查看汇总和分配读数波动 |

可用 `python -B -m unittest discover -s tools/android_benchmark` 离线验证计划与报告逻辑。测试数据是合成日志，不参与性能统计。

## 如何判断改善或回退

**先看同版本的噪声，再看不同提交的配对差异。** 每个进程内对同一场景的正式样本求均值。每组按 `100 × (1 − 候选均值 / 基线均值)` 计算耗时和分配量降幅，最后取各组降幅的中位数。正值表示减少，负值表示增加。A/A 用相同位置的两个进程计算降幅绝对值。直接用两列调用耗时中位数相除会得到不同的统计量。

- **改善或回退**要看多数配对的方向、幅度是否超过该场景同轮 A/A 波动，以及 P95、分配、GC 是否支持同一结论。只在数据支持的指标上描述改善。耗时下降但分配增加时，同时说明两者。
- **预热检查**查看报告中的“正式采样前后变化”。在每个进程中，对最前和最后各 `⌊正式批数 / 2⌋` 批分别求耗时均值，按 `100 × (1 − 后段 / 前段)` 计算降幅。若多数进程后段明显更快，增加 `--warmup` 后完整复测，同时排查 GC 和温度变化。不要按快慢删减已采样的数据。
- **结论不确定**时保留实际数值。若配对方向反复变化、效果接近 A/A 波动或环境改变，用相同条件增加 `--cycles` 复测。A/A 最大差异仅描述本次观测，不能作为跨设备固定阈值或统计置信区间。
- **批次统计**先把每批的耗时、分配量和 GC 除以该批调用数。对正式批次的耗时和分配取中位数，对 GC 取均值，阻塞 GC 另列总量。P95 取折算后按耗时升序排列的第 `⌈0.95 × 批数⌉` 项。多次调用一批时只能看到批均值的波动，无法还原单次尾延迟。配对两侧的调用数固定，按批总量算降幅与按调用折算后相同。
- **计数器解读**以进程内 `Debug.getRuntimeStat` 前后差值为准。累计分配量与峰值内存含义不同。GC 耗时可能与脚本执行重叠，不能直接解释为用户可见停顿。

## 历史记录

| 日期 | 平台 | 范围 |
|---|---|---|
| [2026-12-31](performance/2026-12-31-lazy-own-properties.md) | 小米 9 SE，ARM64 ART | 普通自有属性表按需创建，核对 9 种负载的持有堆差、批量创建、属性读写、混合脚本和 JSON 解析 |
| [2026-12-30](performance/2026-12-30-json-stringify.md) | 小米 9 SE，ARM64 ART | `JSON.stringify` 共用输出缓冲区，对照小对象、宽对象、长数组与深层嵌套的耗时、分配、GC 和调用期间的已用堆增量 |
| [2026-12-26](performance/2026-12-26-json-parse.md) | 小米 9 SE，ARM64 ART | `JSON.parse` 按需记录字面量原文，对照普通解析与回调路径，核对累计分配、GC 和释放解析器前后的堆差 |
| [2026-12-26](performance/2026-12-26-lazy-parameter-slots.md) | 小米 9 SE，ARM64 ART | 简单函数首次绑定时创建形参名称表，核对持有堆差、首次调用 P95、高频调用、混合脚本与 GC |
| [2026-12-25](performance/2026-12-25-integrated-workloads.md) | 小米 9 SE，ARM64 ART | 综合脚本、d3-dsv 与 base64-js 的三条执行路径，复核变量、集合、异步和少调用函数的常驻成本 |
| [2026-12-24](performance/2026-12-24-expression-evaluation.md) | 小米 9 SE，ARM64 ART | 简单数值二元运算、短路与挂起操作数，复核局部算术第 33 批的峰值及异步 P95 |
| [2026-12-24](performance/2026-12-24-function-calls.md) | 小米 9 SE，ARM64 ART | 普通函数调用的续体与形参绑定，核对局部与全局循环、方法、展开、闭包、递归和算术 P95 |
| [2026-12-24](performance/2026-12-24-typedarray-numeric.md) | 小米 9 SE，ARM64 ART | 三版对照 TypedArray 逐元素读写、位运算与整块复制，区分视图写入和通用整数转换的影响 |
| [2026-12-23](performance/2026-12-23-collection-storage.md) | 小米 9 SE，ARM64 ART | Map 与 Set 迭代中断后的空槽回收，核对槽位数、恢复遍历、普通操作和 GC |
| [2026-12-23](performance/2026-12-23-global-identifier-cache.md) | 小米 9 SE，ARM64 ART | 全局标识符缓存随全局对象释放，核对已删除的属性值、旧引擎、全局读写和局部变量开销 |
| [2026-12-23](performance/2026-12-23-template-cache.md) | 小米 9 SE，ARM64 ART | 标签模板随内部代码释放，验证跨引擎对象身份、历史站点对查找耗时的影响和普通解析路径 |
| [2026-12-22](performance/2026-12-22-member-cache.md) | 小米 9 SE，ARM64 ART | 成员缓存解除临时对象引用，比较固定读写、交替读写和计算负载，记录读取回退风险 |
| [2026-12-22](performance/2026-12-22-identifier-cache.md) | 小米 9 SE，ARM64 ART | 标识符缓存解除局部环境引用，核对对象存活、计算分配与三版闭包查找耗时 |
| [2026-12-22](performance/2026-12-22-sparse-array.md) | 小米 9 SE，ARM64 ART | 数组连续前缀与稀疏索引共存，核对远端写入收益、逆序填充代价与底层槽位 |
| [2026-12-22](performance/2026-12-22-arraybuffer.md) | 小米 9 SE，ARM64 ART | ArrayBuffer 按需分配、等长转移与逐步扩容，记录底层存储变化和阻塞 GC |
| [2026-12-22](performance/2026-12-22-for-let.md) | 小米 9 SE，ARM64 ART | 普通 `for (let …)` 复用循环环境，比较求和、数组读取与首轮闭包捕获 |
| [2026-12-21](performance/2026-12-21-typedarray-set.md) | 小米 9 SE，ARM64 ART | 同类型 `TypedArray.set` 分块复制，对比短复制、大块复制与向右重叠复制 |
| [2026-12-19](performance/2026-12-19-promise-then.md) | 小米 9 SE，ARM64 ART | `Promise.prototype.then` 减少临时分配，复核 Promise 链、独立微任务与 async/await |
| [2026-12-19](performance/2026-12-19-promise-resolve.md) | 小米 9 SE，ARM64 ART | `Promise.resolve` 原始值包装、已有 Promise 原样返回和异步负载的版本对照 |
| [2026-12-18](performance/2026-12-18-promise-tail-call.md) | 小米 9 SE，ARM64 ART | 延迟创建尾调用信号，比较 Promise 链、async/await 和独立微任务 |
| [2026-12-18](performance/2026-12-18-extended.md) | 小米 9 SE，ARM64 ART | 新增异步、对象、引擎生命周期与解析共 14 项的 A/A 基线 |
| [2026-12-18](performance/2026-12-18.md) | 小米 9 SE，ARM64 ART | 首次真机基线。表达式、TypedArray 与协程续体优化的三版对比 |
| [2026-11 至 2026-12](performance/JVM_HISTORY.md) | 桌面 JVM / JMH | 早期解释器吞吐、数组、对象、环境与调用帧复测 |

桌面 JVM 的[基准](../vibe-js-core/src/jvmBenchmark/kotlin/)可用于定位问题。[手动 CI 工作流](../.github/workflows/benchmark.yml)适合观察大幅变化，Android 模拟器可辅助核对 ART 路径。不同平台分别记录，移动端收益以真机对照为准。

## 归档方法

1. **先固定版本。** 提交代码和回归测试，用基线提交与候选提交构建同一轮真机对照。记录引擎和基准工具各自的提交，避免用工作区试验数据代表正式版本。
2. **每次重要优化单独记录。** 复核后手工整理到 `docs/performance/YYYY-MM-DD-主题.md`，写明负载、环境、样本量、A/A 波动、配对降幅、绝对值、异常处理、结论边界和复现参数。列出测试包、`config.json` 与 `raw.log` 的 SHA-256，便于核对原始记录。
3. **更新本页并单独提交文档。** 在[历史记录](#历史记录)添加链接，只更新本次复测且条件可比的场景。保留旧记录及其统计口径。

测试包、原始日志、CSV 和自动报告留在 `build/android-benchmark/`，不提交到仓库。清理构建目录前，可将重要记录备份到仓库外。至少保留同一次运行的 `config.json` 和 `raw.log`，用对应版本的 [report.py](../tools/android_benchmark/report.py) 即可重新生成 CSV 和报告。
