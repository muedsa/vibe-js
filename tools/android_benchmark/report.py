"""重新校验真机原始日志并生成报告。只接受完整的测量计划，预热不参与统计。"""

import csv
import json
import math
import sys
from collections import defaultdict
from itertools import combinations
from pathlib import Path
from statistics import mean, median

from workloads import LIBRARIES, SOURCES, schedule, select

METRICS = ("ns", "bytes", "gc", "gc_ms", "blocking_gc", "blocking_ms", "result")


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def parse(folder, config):
    manifest = config["manifest"]
    builds = manifest["builds"]
    legacy = "harnesses" not in manifest
    suites = config.get("suites", ["compute"])
    catalog = select(manifest, suites)
    require(config["plan"] == list(schedule(manifest, config["cycles"], suites)), "测量计划不完整或顺序不匹配")
    require(1 <= config["warmup"] <= 50 and 3 <= config["samples"] <= 50, "预热或采样批数异常")
    lines = iter((folder / "raw.log").read_text("utf-8").splitlines())

    def take(prefix):
        line = next(lines, "")
        require(line.startswith(prefix), f"期待 {prefix}，实际为 {line!r}")
        return line[len(prefix):]

    for file in [f"{i}.zip" for i in range(len(builds))] + ["plan"]:
        require(take(file + ": ") == "OK", "手机文件校验失败")
    device = take("DEVICE ")
    cpu, governor, max_freq = take("CPU ").split()
    require(int(cpu) == config["cpu"], "CPU 不匹配")
    rows, forks = [], []
    for item in config["plan"]:
        phase, block, slot, build, first, *_ = item.split()
        suite = "compute" if legacy else first
        jobs = [name for name, case in catalog.items() if case.suite == suite]
        require(take("FORK ") == " ".join(item.split()[:4]), "测量顺序不匹配")
        battery = json.loads(take("BATTERY "))
        start = take("")
        retry = start.startswith("RETRY ")
        if retry:
            start = take("")
            reason = ""
            while start.startswith("REJECTED "):
                reason, start = start, take("")
            require(reason.startswith("REJECTED INVALID_ALLOCATION "), "不允许因耗时或计算错误重试")
            _, _, failed_job, failed_index, before, after = reason.split()
            require(failed_job in jobs and 1 - config["warmup"] <= int(failed_index) <= config["samples"]
                    and int(after) <= int(before), "未找到有效的分配计数异常记录")
        require(start.startswith("START "), "缺少进程启动信息")
        t0, b0, f0, cap0, cool = map(int, start.split()[1:])
        vm = take("VM,")
        meta = dict(phase=phase, block=int(block), slot=int(slot), suite=suite, commit=builds[int(build)]["commit"],
                    vm=vm, battery=battery["percentage"], plugged=battery["plugged"], cool_s=2 * cool, retry=retry,
                    start_cpu_mC=t0, start_battery_mC=b0, start_kHz=f0, start_cap_kHz=cap0)
        for job in jobs:
            for k in range(1 - config["warmup"], config["samples"] + 1):
                name, index, *values = take("S,").split(",")
                require((name, int(index)) == (job, k), "场景或采样编号错误")
                calls = 1 if legacy else int(values.pop())
                require(calls == catalog[job].calls, f"{job} 批次调用数错误")
                metrics = dict(zip(METRICS, map(int, values), strict=True))
                require(metrics["result"] == catalog[job].expected and min(metrics.values()) >= 0
                        and metrics["ns"] and metrics["bytes"], f"{job} 结果或计数异常")
                rows.append(dict(phase=phase, block=int(block), slot=int(slot), commit=meta["commit"],
                                 suite=suite, work=name, sample=k, calls=calls, **metrics))
        t1, b1, f1, cap1 = map(int, take("END ").split())
        require(0 < t0 <= 45000 and 0 < b0 <= 38000 and 0 < t1 <= 65000 and 0 < b1 <= 40000, "温度超限")
        meta.update(end_cpu_mC=t1, end_battery_mC=b1, end_kHz=f1, end_cap_kHz=cap1)
        forks.append(meta)
    last = json.loads(take("BATTERY "))
    require(take("COMPLETE") == "" and take("CLEAN") == "" and next(lines, None) is None, "日志不完整")
    require(len({f["vm"] for f in forks}) == 1, "ART 环境变化")
    require(all(f["plugged"] == last["plugged"] for f in forks), "充电状态变化")
    require(all(f["start_cap_kHz"] == f["end_cap_kHz"] == int(max_freq) for f in forks), "CPU 频率上限变化")
    version, arch, heap = forks[0]["vm"].split(",")
    info = (f"{device}，ART {version}（{arch}），堆上限 {int(heap) // 2**20} MiB。"
            f"测试线程固定在 CPU {cpu}，调频策略 {governor}，频率上限 {int(max_freq) / 1e6:.3f} GHz。"
            f"电量 {forks[0]['battery']}% → {last['percentage']}%，{last['plugged']}。")
    return rows, forks, info


def export(path, rows):
    with path.open("w", encoding="utf-8-sig", newline="") as file:
        writer = csv.DictWriter(file, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def summary(folder):
    config = json.loads((folder / "config.json").read_text("utf-8"))
    rows, forks, info = parse(folder, config)
    export(folder / "samples.csv", rows)
    export(folder / "processes.csv", forks)
    builds = [b["commit"] for b in config["manifest"]["builds"]]
    slots = range(max(2, len(builds)))
    blocks = range(1, 6 * config["cycles"] + 1)
    suites = config.get("suites", ["compute"])
    jobs = select(config["manifest"], suites)
    iterations = config["manifest"]["iterations"]
    scaled = "、".join(s for s in suites if SOURCES[s] == SOURCES["compute"] and s not in ("callforms", "spread"))
    compute = f"{scaled} 组每次调用循环 {iterations} 次。" if scaled else ""
    if "callforms" in suites:
        compute += f"callforms 组每次调用执行一次 fib(20) 或循环 {iterations} 次。"
    if "spread" in suites:
        compute += (f"spread 组直接调用三参求和循环 {iterations} 次。多段展开循环 4,096 次，"
                    "长数组每次展开 4,096 项一次，自定义迭代器循环 1,024 次。"
                    "后三类各测实参和数组字面量，三项输入按位置加权，长数组分别核对最大值与长度及首中尾加权和。")
    if "json" in suites:
        compute += ("json 组复用预解析脚本，输入在计时前准备。小对象每次调用解析 100 次，"
                    "带 reviver 时另校验 context.source 总长度。两种大数组每次调用解析一次，"
                    "分别含 10,000 个数字和 2,000 个五字段对象，抽查首、中、尾元素。")
    if "stringify" in suites:
        compute += ("stringify 组复用预解析脚本。小对象每次调用创建一次，序列化 100 次并累加长度。"
                    "1,024 个属性、4,096 个元素和 64 层嵌套的输入均在计时前准备，分别测紧凑和两空格缩进。"
                    "每次调用序列化一次，计入完整文本比较，批后另核对长度。")
    if "functions" in suites:
        compute += ("functions 组每次执行都创建 8,192 个三形参函数，分别调用其中 0 个、8 个或全部。"
                    "每个选中的函数只调用一次，耗时包含创建和首次调用。")
    if set(suites) & {"mixed", *LIBRARIES}:
        compute += ("综合负载各组按复用 AST、源码无缓存、源码缓存命中的顺序执行。"
                    "最后一项在预热时填充缓存。组内后续场景沿用进程状态，按同一场景跨版本比较。")
    if "mixed" in suites:
        compute += "混合脚本每次循环 2,048 轮，保留 64 个 Map 和 Set 条目。"
    for suite in suites:
        if suite in LIBRARIES:
            spec = config["manifest"]["libraries"][suite]
            compute += f"\n\n{suite} 使用 {spec['url']}，SHA-256 为 `{spec['sha256']}`。每次调用包含库初始化。"

    def temperatures(sensor):
        values = [r[f"{edge}_{sensor}_mC"] / 1000 for r in forks for edge in ("start", "end")]
        return f"{min(values):.1f}–{max(values):.1f} °C"

    out = ["# Android ART 真机基准", "", info, "",
           f"各进程开始和结束时，最热 CPU 传感器为 {temperatures('cpu')}，电池为 {temperatures('battery')}。"
           "这些是边界采样，进程内频率仍可动态调整。", "",
           f"基准组 {'、'.join(suites)} 各自独立启动进程。{compute}"
           f"每进程每场景预热 {config['warmup']} 批、采样 {config['samples']} 批。"
           f"每阶段 {len(blocks)} 组，共 {len(forks)} 个有效进程，因计数异常废弃并重跑 {sum(f['retry'] for f in forks)} 个。"
           f"A/A 复用 {builds[-1][:7]} 的同一份 DEX。", "",
           "## 预热后的调用", "",
           "耗时和分配先按批次除以调用数，再对批均值取中位数或 P95。多次调用一批时，P95 不能代表单次调用尾延迟。"
           "平均 GC 指标按调用折算，阻塞 GC 保留总量。", "",
           "| 阶段 | 提交 | 场景 | 批数 | 调用/批 | 中位 ms | P95 ms | 分配中位 MiB | 平均 GC 次数 | 平均 GC ms | 阻塞 GC 总次数 | 阻塞 GC 总 ms |",
           "|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|"]
    measured = [r for r in rows if r["sample"] > 0]
    grouped = defaultdict(list)
    for row in measured:
        grouped[row["phase"], row["block"], row["slot"], row["work"]].append(row)
    half = config["samples"] // 2
    drift = ["", "## 正式采样前后变化", "",
             f"每个进程比较最前和最后各 {half} 批的平均耗时，计算 100 × (1 − 后段 / 前段)。"
             "正值表示后段更快。若多数进程同向变化，需结合预热、GC 与温度记录复核，保留全部正式样本。", "",
             "| 阶段 | 提交 | 场景 | 后段耗时降幅中位数 | 后段更快的进程 |", "|---|---|---|---:|---:|"]
    spread = ["", "## 分配计数波动", "",
              "相邻批次的分配增量可能一低一高。保留所有有效读数，按调用折算后分别展示批均值和进程均值的范围。", "",
              "| 阶段 | 提交 | 场景 | 各批平均分配范围 MiB | 各进程平均分配范围 MiB |",
              "|---|---|---|---:|---:|"]
    for phase, build in [("aa", builds[-1])] + ([("compare", b) for b in builds] if len(builds) > 1 else []):
        for job, case in jobs.items():
            data = [r for r in measured if r["phase"] == phase and r["work"] == job and r["commit"] == build]
            times = sorted(r["ns"] / case.calls / 1e6 for r in data)
            stage = "A/A" if phase == "aa" else "对比"
            sizes = [r["bytes"] / case.calls / 2**20 for r in data]
            processes = [group for group in grouped.values()
                         if group[0]["phase"] == phase and group[0]["work"] == job and group[0]["commit"] == build]
            changes = [100 * (1 - sum(r["ns"] for r in group[-half:]) / sum(r["ns"] for r in group[:half]))
                       for group in processes]
            drift.append(f"| {stage} | {build[:7]} | {case.title} | {median(changes):+.2f}% | "
                         f"{sum(change > 0 for change in changes)}/{len(changes)} |")
            process_sizes = [mean(r["bytes"] for r in group) / case.calls / 2**20 for group in processes]
            spread.append(f"| {stage} | {build[:7]} | {case.title} | {min(sizes):.5f}–{max(sizes):.5f} | "
                          f"{min(process_sizes):.5f}–{max(process_sizes):.5f} |")
            out.append(f"| {stage} | {build[:7]} | {case.title} | {len(data)} | {case.calls} | {median(times):.4f} | "
                       f"{times[math.ceil(.95 * len(times)) - 1]:.4f} | {median(sizes):.5f} | "
                       f"{mean(r['gc'] for r in data) / case.calls:.5f} | {mean(r['gc_ms'] for r in data) / case.calls:.4f} | "
                       f"{sum(r['blocking_gc'] for r in data)} | {sum(r['blocking_ms'] for r in data)} |")
    out += ["", "## 同组配对", "",
            "每个进程先求正式样本均值，同组按 100 × (1 − 后者 / 前者) 算降幅，再取各组中位数。正值表示减少。"
            "A/A 取相同位置配对的降幅绝对值。实测最大波动仅描述本轮环境，不能当作置信区间。", "",
            "| 配对 | 场景 | A/A 耗时中位 | A/A 耗时最大 | 耗时降幅 | 耗时改善组数 | A/A 分配最大 | 分配降幅 |",
            "|---|---|---:|---:|---:|---:|---:|---:|"]
    def deltas(phase, job, a, b, metric, statistic=mean):
        def value(block, slot):
            return statistic(r[metric] for r in grouped[phase, block, slot, job])
        return [100 * (1 - value(i, b) / value(i, a)) for i in blocks]

    pairs = []
    sensitivity = []
    for a, b in combinations(slots, 2):
        for job in jobs:
            noise = list(map(abs, deltas("aa", job, a, b, "ns")))
            memory_noise = list(map(abs, deltas("aa", job, a, b, "bytes")))
            label = f"{builds[a][:7]} → {builds[b][:7]}" if len(builds) > 1 else "A/A"
            line = f"| {label} | {jobs[job].title} | {median(noise):.2f}% | {max(noise):.2f}% |"
            if len(builds) > 1:
                speed = deltas("compare", job, a, b, "ns")
                alloc = deltas("compare", job, a, b, "bytes")
                robust = deltas("compare", job, a, b, "bytes", median)
                sensitivity.append(abs(median(robust) - median(alloc)))
                line += (f" {median(speed):+.2f}% | {sum(x > 0 for x in speed)}/{len(speed)} | "
                         f"{max(memory_noise):.3f}% | {median(alloc):+.2f}% |")
                for i, aa, mem, ms, size in zip(blocks, noise, memory_noise, speed, alloc, strict=True):
                    pairs.append(dict(pair=label, work=job, block=i, aa_abs_pct=aa, aa_alloc_abs_pct=mem,
                                      time_drop_pct=ms, alloc_drop_pct=size, alloc_median_drop_pct=robust[i - 1]))
            else:
                line += f" — | — | {max(memory_noise):.3f}% | — |"
                for i, aa, mem in zip(blocks, noise, memory_noise, strict=True):
                    pairs.append(dict(pair=label, work=job, block=i, aa_abs_pct=aa, aa_alloc_abs_pct=mem))
            out.append(line)
    export(folder / "pairs.csv", pairs)
    if sensitivity:
        out += ["", "将进程内分配量的均值改为中位数复算后，"
                f"各场景、各版本配对的分配降幅与上表最多相差 {max(sensitivity):.3f} 个百分点。"]
    out += drift + spread
    out += ["", "## 如何复核", "",
            "- 各版本使用同一份基准，ART 显式开启 JIT。计时不含 SSH、进程启动和基准准备。解析和初始化仅在相应场景计入。",
            "- 分配量为进程累计分配增量，GC 耗时不等于应用停顿。P95 取升序排列后第 ⌈0.95 × 批数⌉ 项。",
            "- [原始日志](raw.log) · [版本与顺序](config.json) · [环境记录](processes.csv) · "
            "[批次总量](samples.csv)（编号小于等于零为预热） · [配对数据](pairs.csv)", ""]
    (folder / "report.md").write_text("\n".join(out), encoding="utf-8")
    print(folder / "report.md")


if __name__ == "__main__":
    summary(Path(sys.argv[1]))
