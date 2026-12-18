# Android 真机性能基线与复测方法

Vibe JS 用同一台 Android 真机上的 ART 进程验证移动端执行耗时、内存分配和 GC。评估一次改动时，**把基线提交与候选提交放在同一轮测试中**。历史数值用于定位变化，跨设备、跨系统版本或跨负载的绝对耗时不能直接比较。

[当前基线](#当前基线) · [真机复测](#真机复测) · [如何判断改善或回退](#如何判断改善或回退) · [历史记录](#历史记录)

## 当前基线

**2026-12-18 · `509a139` · 小米 9 SE · Android 15（API 35）· ARM64 ART 2.1.0**

数据取自[三版交叉对比](performance/2026-12-18.md)中的候选版本。每个场景在 6 个独立进程中各测 9 次，共 54 个正式样本。每次调用执行 20,000 次循环。耗时和分配量按调用取中位数，GC 次数与 GC 耗时按调用取平均值。

| 场景 | 耗时中位数（ms） | P95（ms） | 分配（MiB） | GC 次数 | GC 耗时（ms） |
|---|---:|---:|---:|---:|---:|
| 局部算术 | 46.10 | 57.27 | 14.188 | 0.54 | 7.65 |
| 位运算 | 97.84 | 105.93 | 28.844 | 1.19 | 16.09 |
| TypedArray 位运算 | 177.30 | 188.32 | 54.031 | 2.22 | 25.72 |
| 函数调用 | 94.04 | 101.53 | 32.781 | 1.37 | 14.65 |

[ComputeBenchmark](../vibe-js-core/src/jvmBenchmark/kotlin/ComputeBenchmark.kt) 复用预解析的 AST。计时包含调用基准方法和脚本执行，不含 SSH 传输、进程启动、引擎初始化、词法和语法分析。四个场景没有直接测量插件完整调用、Promise 调度、应用冷启动或界面卡顿。验证这些路径时需另选能触发目标行为的负载。

## 真机复测

### 准备环境

- **构建机**需要 Python 3.11 或更高版本、Git、OpenSSH、JDK 21 和 Android SDK。设置 `JAVA_HOME` 与 `ANDROID_HOME`。安装[版本目录](../gradle/libs.versions.toml)指定的 Android 平台和带 D8 的 Build Tools。构建脚本选择已安装的最高稳定版 Build Tools。
- **依赖**从 `GRADLE_USER_HOME` 下的缓存读取，未设置时使用用户目录中的 `.gradle`。首次使用可先构建项目的 JVM 测试和基准，缺包时按构建脚本提示核对具体版本。手机上无需安装 JDK。
- **设备**需能从 Termux 运行 `/apex/com.android.art/bin/dalvikvm64`，使用 Bash、OpenSSH 服务、`taskset`、`tar`、`sha256sum`、`timeout` 和 Termux:API 的 `termux-battery-status`。测试包的最低 API 为 35，库自身仍支持 `minSdk 24`。
- **环境检查**需能读取线程的 `Cpus_allowed_list`、CPU 调频信息、CPU 与电池温度。当前[设备脚本](../tools/android_benchmark/run.sh)识别 `cpu[0-9]*-*-usr` 和 `battery` 类型的传感器。换设备时先核对传感器、温度单位与允许使用的核心。小米 9 SE 已在无 root 条件下验证。

### 构建相同负载

在仓库根目录用 PowerShell 执行。以复现首份真机记录为例，按基线到候选版本的顺序传入提交。

```powershell
python tools/android_benchmark/build_dex.py e6b6046 317e262 509a139 --iterations 20000
```

[构建脚本](../tools/android_benchmark/build_dex.py)从每个 Git 提交提取 `vibe-js-core/src/commonMain/kotlin`。未提交的引擎改动不会进入测试。各版本共用当前工作区的版本目录、探针与一份编译后的基准。脚本只在构建副本中调整循环次数。换工作区或复现旧记录时，核对 `manifest.json` 中的提交、基准源码摘要、探针摘要与依赖版本。

日常复测时，若 `HEAD` 就是待测改动且仅需和父提交比较，可改用 `python tools/android_benchmark/build_dex.py HEAD~1 HEAD`。只传 `HEAD` 可单独测量当前版本的波动。

| 传入的不同提交数 | A/A 测量 | 随后的版本对比 |
|---|---|---|
| 1 | 每轮 6 组，每组运行同一份 DEX 两次 | 仅测波动 |
| 2 | 用第二份 DEX 模拟两个版本 | 每轮按 AB、BA 交替，共 6 组 |
| 3 | 用第三份 DEX 模拟三个版本 | 每轮依次执行 ABC、CBA、BCA、ACB、CAB、BAC |

按提交传入顺序标为 A、B、C，每个字母代表一次全新的 ART 进程。A/A 与版本对比采用相同的位置顺序。脚本先完成所有 A/A 组，再进行版本对比。

### 在手机上运行

使用构建成功后输出的 `build/android-benchmark/dex-*` 目录。下面的命令适用于 OpenSSH 已信任的目标。目标地址仅在本机输入。

```powershell
$dex = Read-Host '输入构建目录'
$target = Read-Host '输入 SSH 目标 user@host'
python tools/android_benchmark/run.py $dex $target --cpu 7 --warmup 8 --samples 9 --cycles 1
```

[运行脚本](../tools/android_benchmark/run.py)严格校验主机密钥。未配置受信任主机时，可以用 `--fingerprint` 传入已在手机端独立核实的 ED25519 主机指纹，或用 `--known-hosts` 指定受信任文件。登录可用 `--identity` 指定专用密钥，或加 `--password-auth` 由 OpenSSH 交互式询问密码。通过 `--port` 选择 SSH 端口。不要把设备地址、账号、密钥、指纹或密码写进仓库。

1. 手机在 Termux 私有临时目录核对 DEX 和运行计划的 SHA-256。独立进程使用 `-Xms16m -Xmx192m -Xusejit:true`。每个进程按[当前基线](#当前基线)中的顺序执行四个场景，每个场景先预热再采样。
2. 运行前等待最热 CPU 传感器不超过 45 °C、电池不超过 38 °C，最多等待 60 秒。进程结束时若 CPU 超过 65 °C 或电池超过 40 °C，停止本轮。传感器仅在进程边界采样。
3. `taskset` 将测试进程绑定到指定核心。[探针](../tools/android_benchmark/ArtBenchmark.java)在每次调用前后检查执行线程的亲和性和 ART 计数器。绑核不锁频。对比期间保持供电状态一致，报告会校验充电连接状态、ART 环境和采样时的频率上限。
4. 探针校验每次计算结果。分配计数不递增时保留异常记录，作废整个进程并最多重跑一次。计算错误、绑核失败或样本缺失会导致整轮无法通过校验。保留所有有效的慢样本。

### 复核本地结果

运行成功后，工具会在构建目录下的 `run-*/` 中生成结果。核对 `raw.log` 最后的 `COMPLETE` 与 `CLEAN`，确认计划执行完毕且手机临时目录已清理。可在本地重新运行[报告脚本](../tools/android_benchmark/report.py)，无需再次连接手机。

```powershell
$run = Read-Host '输入结果目录'
python tools/android_benchmark/report.py $run
```

| 文件 | 用途 |
|---|---|
| `config.json`、`raw.log` | 核对构建清单、分组、输出、异常和重跑原因 |
| `processes.csv` | 检查供电、温度、频率上限和重试 |
| `samples.csv` | 核对耗时、分配、GC 和脚本结果。编号小于等于 0 的记录只用于观察预热 |
| `pairs.csv` | 查看每组的 A/A 差异和版本降幅。只测 A/A 时不生成 |
| `report.md` | 查看汇总和分配读数波动 |

## 如何判断改善或回退

**先看同版本的噪声，再看不同提交的配对差异。** 每个进程内对同一场景的正式样本求均值。每组按 `100 × (1 − 候选均值 / 基线均值)` 计算耗时和分配量降幅，最后取各组降幅的中位数。正值表示减少，负值表示增加。A/A 用相同位置的两个进程计算降幅绝对值。直接用两列调用耗时中位数相除会得到不同的统计量。

- **改善或回退**要看多数配对的方向、幅度是否超过该场景同轮 A/A 波动，以及 P95、分配、GC 是否支持同一结论。只在数据支持的指标上描述改善。耗时下降但分配增加时，同时说明两者。
- **结论不确定**时保留实际数值。若配对方向反复变化、效果接近 A/A 波动或环境改变，用相同条件增加 `--cycles` 复测。A/A 最大差异仅描述本次观测，不能作为跨设备固定阈值或统计置信区间。
- **计数器解读**以进程内 `Debug.getRuntimeStat` 前后差值为准。累计分配量与峰值内存含义不同。GC 耗时可能与脚本执行重叠，不能直接解释为用户可见停顿。P95 取正式样本升序排列后的第 `⌈0.95 × 样本数⌉` 项。

## 历史记录

| 日期 | 平台 | 范围 |
|---|---|---|
| [2026-12-18](performance/2026-12-18.md) | 小米 9 SE，ARM64 ART | 首次真机基线。表达式、TypedArray 与协程续体优化的三版对比 |
| [2026-11 至 2026-12](performance/JVM_HISTORY.md) | 桌面 JVM / JMH | 早期解释器吞吐、数组、对象、环境与调用帧复测 |

桌面 JVM 的[九组基准](../vibe-js-core/src/jvmBenchmark/kotlin/)可用于定位问题。[手动 CI 工作流](../.github/workflows/benchmark.yml)适合观察大幅变化，Android 模拟器可辅助核对 ART 路径。不同平台分别记录，移动端收益以真机对照为准。

重要优化经复核后，手工整理 `docs/performance/YYYY-MM-DD.md`，记录版本、环境、样本量、噪声、绝对值、配对降幅、异常处理与结论边界。更新上方索引，在测量条件可比时更新当前基线。保留历史记录及其原始口径。构建包、原始日志、CSV 和自动生成的报告留在 `build/`，不提交到仓库。
