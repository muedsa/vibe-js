"""使用合成日志校验计划、拒收条件与统计单位，不依赖手机或 SDK。"""

import base64
import csv
import hashlib
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

import build_dex
import report
from workloads import LIBRARIES, SOURCES, cases, schedule


def manifest(versions=1):
    return dict(iterations=20000, harnesses=dict.fromkeys(SOURCES, "test"),
                builds=[dict(commit=f"build-{i}") for i in range(versions)])


class ScheduleTest(unittest.TestCase):
    def test_spread_checks_order_and_only_scales_the_direct_call_control(self):
        spec = manifest(2)
        values = list(range(4096))
        digits = sum(x * weight for x, weight in zip([1, 2, 3], [100, 10, 1]))
        checksum = len(values) + values[0] + 3 * values[len(values) // 2] + 5 * values[-1]
        for n in (10000, 20000, 50000, 100000):
            spec["iterations"] = n
            plan = list(schedule(spec, 1, ["callforms", "spread"]))
            self.assertEqual([s for s in plan if " callforms " in s], list(schedule(spec, 1, ["callforms"])))
            jobs = [
                "spread", f"directSum3:{2 if n == 10000 else 1}:{6 * n}",
                f"multipleSpreadCall:1:{digits * 4096}", f"multipleSpreadArray:1:{digits * 4096}",
                f"longSpreadCall:2:{max(values)}", f"longSpreadArray:2:{checksum}",
                f"customSpreadCall:1:{digits * 1024}", f"customSpreadArray:1:{digits * 1024}",
            ]
            self.assertEqual([line.split()[4:] for line in plan if " spread " in line], [jobs] * 24)
        del spec["harnesses"]["spread"]
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["spread"]))

    def test_stringify_outputs_match_independent_json_encoder_at_all_scales(self):
        # 独立生成各场景的序列化长度，防止把缩进与紧凑输出混用。
        small = {"a": [1, 2, 3, 4, 5], "b": {"c": "d", "e": [True, False, None]}, "f": "g"}
        wide = {f"field{i}": f"row-{i}\n" for i in range(1024)}
        array = [[i, f'v-{i}"', True, None][i % 4] for i in range(4096)]
        deep = "x" * 512
        for _ in range(32):
            deep = [{"a": deep}]

        def compact(value):
            return len(json.dumps(value, separators=(",", ":")))

        jobs = ["stringify", f"jsonStringify:12:{100 * compact(small)}"]
        for name, value, calls, pretty_calls in (
                ("Wide", wide, 48, 48), ("Array", array, 10, 10), ("Deep", deep, 160, 64)):
            jobs.append(f"stringify{name}:{calls}:{compact(value)}")
            jobs.append(f"stringify{name}Pretty:{pretty_calls}:{len(json.dumps(value, indent=2))}")
        spec = manifest(2)
        for n in (10000, 20000, 50000, 100000):
            spec["iterations"] = n
            plan = list(schedule(spec, 1, ["stringify"]))
            self.assertEqual(len(plan), 24)
            self.assertTrue(all(line.split()[4:] == jobs for line in plan))
        del spec["harnesses"]["stringify"]
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["stringify"]))

    def test_json_inputs_and_reviver_checksum_do_not_depend_on_loop_scale(self):
        spec = manifest(2)
        for n in (10000, 20000, 100000):
            spec["iterations"] = n
            plan = list(schedule(spec, 1, ["json"]))
            self.assertEqual(len(plan), 24)
            self.assertEqual(plan[0].split()[4:], [
                "json", "jsonParse:12:500", "jsonParseNumbers:2:24998",
                "jsonParseRecords:1:5004", "jsonParseReviver:1:2900",
            ])
        del spec["harnesses"]["json"]
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["json"]))

    def test_function_creation_is_independent_of_call_loops(self):
        spec = manifest(2)
        for n in (10000, 20000, 50000, 100000):
            spec["iterations"] = n
            plan = list(schedule(spec, 1, ["functions", "calls"]))
            self.assertEqual(len(plan), 48)
            self.assertEqual(plan[0].split()[4:], [
                "functions", "createUnusedFunctions:1:8192",
                "createAndCallFew:1:36888", "createAndCallAll:1:33583104",
            ])
            self.assertEqual(list(schedule(spec, 1, ["calls"])), [s for s in plan if " calls " in s])
        del spec["harnesses"]["functions"]
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["functions"]))

    def test_integrated_workloads_same_input_in_all_modes(self):
        # 由 Python 的标准库和独立求和公式核对每次调用的结果，避免复用被测 JS 实现。
        rows = [[str(i), f'item,"{i}"', f'组{i % 8}'] for i in range(64)]
        text = io.StringIO()
        csv.writer(text, lineterminator="\n").writerows(rows)
        csv_sum = len(text.getvalue().rstrip("\n")) + sum(
            (i + 1) * (i + len(item) + len(group)) for i, (_, item, group) in enumerate(rows))
        data = bytes((31 * i + 17) % 256 for i in range(512))
        binary_sum = len(base64.b64encode(data)) + sum(i * v for i, v in enumerate(data, 1))
        mixed_sum = 4 * sum(range(2048)) + 5 * 2048 + 8 * sum(range(256))
        mixed_sum += sum(i * v for i, v in enumerate(range(2048 - 64, 2048), 1))
        spec = dict(manifest(2), libraries=LIBRARIES)
        for suite, calls, expected in (("mixed", 1, mixed_sum), ("csv", 3, csv_sum), ("base64", 5, binary_sum)):
            plan = list(schedule(spec, 1, [suite]))
            self.assertEqual(len(plan), 24)
            self.assertEqual(plan[0].split()[4:], [suite, *(
                f"{suite}{mode}:{calls}:{expected}" for mode in ("Parsed", "Source", "Cached")
            )])
            self.assertEqual(plan, list(schedule(dict(spec, iterations=100000), 1, [suite])))
        self.assertEqual(list(schedule(spec, 1, ["parsing"])), list(schedule(manifest(2), 1, ["parsing"])))

    def test_library_inputs_require_the_pinned_bytes(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            spec = dict(file="sample.js", url="https://example.org/sample.js",
                        sha256=hashlib.sha256(b"sample").hexdigest())
            with patch.object(build_dex, "LIBRARIES", {"sample": spec}):
                with self.assertRaises(FileNotFoundError):
                    build_dex.library_inputs(directory)
                (directory / "sample.js").write_bytes(b"different")
                with self.assertRaisesRegex(ValueError, "SHA-256"):
                    build_dex.library_inputs(directory)
                (directory / "sample.js").write_bytes(b"sample")
                self.assertEqual(build_dex.library_inputs(directory), {"sample": b"sample"})

    def test_reject_unpinned_or_changed_library_manifest(self):
        for suite, info in LIBRARIES.items():
            for entry in (None, dict(info, sha256="wrong"), dict(info, url="wrong")):
                spec = dict(manifest(), libraries={suite: entry})
                with self.assertRaisesRegex(ValueError, "--libraries"):
                    list(schedule(spec, 1, [suite]))
            with self.assertRaisesRegex(ValueError, "--libraries"):
                list(schedule(manifest(), 1, [suite]))
        self.assertEqual(len(list(schedule(manifest(), 1, ["mixed"]))), 12)

    def test_legacy_compute(self):
        old = manifest()
        del old["harnesses"]
        plan = list(schedule(old, 1, ["compute"]))
        self.assertEqual(len(plan), 12)
        self.assertEqual(plan[0], "aa 1 0 0 localArithmeticLoop bitwiseLoop typedArrayBitwiseLoop functionCallLoop")
        with self.assertRaises(ValueError):
            list(schedule(old, 1, ["async"]))

    def test_independent_processes_and_balanced_order(self):
        for count, orders in ((2, ["01", "10"] * 3), (3, ["012", "210", "120", "021", "201", "102"])):
            suites = ["parsing", "objects"]
            plan = [s.split()[:5] for s in schedule(manifest(count), 2, suites)]
            expected = [[phase, str(block), slot, str(count - 1) if phase == "aa" else slot, suite]
                        for phase in ["aa", "compare"] for block, order in enumerate(orders * 2, 1)
                        for suite in suites for slot in order]
            self.assertEqual(plan, expected)

    def test_resolve_is_separate_from_existing_async_plan(self):
        spec = manifest(2)
        plan = list(schedule(spec, 1, ["async", "resolve"]))
        self.assertEqual(plan[0], "aa 1 0 1 async promiseChain:16:100 asyncAwait:16:4950 microtaskStorm:2:1000")
        self.assertEqual(plan[2], "aa 1 0 1 resolve resolvePrimitive:32:99 resolveExisting:32:42 awaitPrimitive:16:4950")
        del spec["harnesses"]["resolve"]
        self.assertEqual(list(schedule(spec, 1, ["async"])), [s for s in plan if " async " in s])
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["resolve"]))

    def test_binary_operands_keep_compute_and_async_plans_independent(self):
        spec = manifest(2)
        for n in (10000, 20000, 50000, 100000):
            spec["iterations"] = n
            plan = list(schedule(spec, 1, ["compute", "expressions", "async", "operands"]))
            repeat = 2 if n == 10000 else 1
            small = 4096 + sum((i & 255) + 1 for i in range(n))
            large = 4096 + sum((i & 255) + 4096 for i in range(n))
            logical = sum(i if i % 2 else 2 for i in range(n))
            self.assertEqual(plan[2].split()[4:], [
                "expressions", f"cachedSumLoop:{repeat}:{small}", f"largeSumLoop:{repeat}:{large}",
                f"largeLiteralLoop:{repeat}:{large}", f"shortCircuitLoop:{repeat}:{logical}",
            ])
            self.assertEqual(plan[6], "aa 1 0 1 operands awaitLeftOperand:32:4950 awaitRightOperand:32:4950")
            self.assertEqual(list(schedule(spec, 1, ["compute", "async"])),
                             [s for s in plan if s.split()[4] in ("compute", "async")])
        for suite in ("expressions", "operands"):
            del spec["harnesses"][suite]
            with self.assertRaisesRegex(ValueError, "缺少"):
                list(schedule(spec, 1, [suite]))

    def test_local_calls_and_other_forms_are_independent_of_compute(self):
        spec = manifest(2)
        for n in (10000, 20000, 50000, 100000):
            spec["iterations"] = n
            plan = list(schedule(spec, 1, ["compute", "calls", "callforms"]))
            repeat = 2 if n == 10000 else 1
            self.assertEqual(plan[2].split()[4:], [
                "calls", f"localNoCallLoop:{max(1, 40000 // n)}:{n}",
                *(f"local{kind}CallLoop:{repeat}:{n}" for kind in
                  ("ZeroArg", "OneArg", "TwoArg", "ThreeArg", "ExtraArgs", "Add")),
            ])
            self.assertEqual(plan[4].split()[4:], [
                "callforms", f"methodCallLoop:{repeat}:{n}", f"spreadCallLoop:1:{n * 6}",
                f"capturedCallLoop:1:{sum(range(n))}", "recursionFib:1:6765",
            ])
            self.assertEqual(list(schedule(spec, 1, ["compute"])), [s for s in plan if " compute " in s])
        for suite in ("calls", "callforms"):
            del spec["harnesses"][suite]
            with self.assertRaisesRegex(ValueError, "缺少"):
                list(schedule(spec, 1, [suite]))

    def test_identifiers_share_compute_iterations_but_keep_separate_processes(self):
        spec = manifest(2)
        spec["iterations"] = 10000
        plan = list(schedule(spec, 1, ["compute", "identifiers"]))
        self.assertEqual(plan[2], "aa 1 0 1 identifiers localReadLoop:1:100000 localUpdateLoop:1:10000 "
                                  "compoundAssignmentLoop:1:49995000 globalUpdateLoop:1:10000")
        del spec["harnesses"]["identifiers"]
        self.assertEqual(list(schedule(spec, 1, ["compute"])), [s for s in plan if " compute " in s])
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["identifiers"]))

    def test_globals_keep_original_identifier_plan_and_scale_by_iterations(self):
        spec = manifest(2)
        self.assertEqual(next(schedule(spec, 1, ["globals"])),
                         "aa 1 0 1 globals globalReadLoop:2:200000 globalWriteLoop:2:39998 "
                         "globalCompoundAssignmentLoop:3:199990000")
        self.assertEqual([case.calls for case in cases(10000).values() if case.suite == "globals"], [4, 4, 5])
        spec["iterations"] = 50000
        plan = list(schedule(spec, 1, ["identifiers", "globals"]))
        self.assertEqual(plan[2], "aa 1 0 1 globals globalReadLoop:1:500000 globalWriteLoop:1:99998 "
                                  "globalCompoundAssignmentLoop:1:1249975000")
        del spec["harnesses"]["globals"]
        self.assertEqual(list(schedule(spec, 1, ["identifiers"])), [s for s in plan if " identifiers " in s])
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["globals"]))

    def test_closure_batch_is_independent_of_the_original_object_cases(self):
        spec = manifest(2)
        plan = list(schedule(spec, 1, ["objects", "closures"]))
        self.assertEqual(plan[0], "aa 1 0 1 objects objectCreate:512:6 propertyGet:8:1000 "
                                  "propertySet:8:999 closureLookup:4:10000")
        self.assertEqual(plan[2], "aa 1 0 1 closures closureLookupBatch:32:10000")
        del spec["harnesses"]["closures"]
        self.assertEqual(list(schedule(spec, 1, ["objects"])), [s for s in plan if " objects " in s])
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["closures"]))

    def test_members_use_fixed_batches_without_changing_objects_or_closures(self):
        spec = manifest(2)
        plan = list(schedule(spec, 1, ["objects", "members", "closures"]))
        self.assertEqual(plan[2], "aa 1 0 1 members propertyGetBatch:40:1000 propertySetBatch:40:999 "
                                  "propertySwitch:24:502499")
        del spec["harnesses"]["members"]
        self.assertEqual(list(schedule(spec, 1, ["objects", "closures"])), [s for s in plan if " members " not in s])
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["members"]))

    def test_numeric_loops_check_all_slots_and_keep_compute_and_copy_separate(self):
        spec = manifest(2)
        plan = list(schedule(spec, 1, ["compute", "numeric", "typedarray"]))
        self.assertEqual(plan[2].split()[4], "numeric")
        del spec["harnesses"]["numeric"]
        self.assertEqual(list(schedule(spec, 1, ["compute", "typedarray"])), [s for s in plan if " numeric " not in s])
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["numeric"]))
        for n in (10000, 20000, 50000, 100000):
            for bits, start in ((8, 0), (32, 2**31)):
                with self.subTest(n=n, bits=bits):
                    values = [0] * 256
                    read = mixed = 0
                    for index in range(n):
                        slot = index % 256
                        read += start + slot
                        values[slot] = (-1 - index) % (2**bits)
                        mixed += values[slot]
                    write = sum(i * value for i, value in enumerate(values, 1))
                    jobs = [case for name, case in cases(n).items()
                            if case.suite == "numeric" and name.startswith(f"uint{bits}")]
                    self.assertEqual([case.expected for case in jobs], [read, write, mixed])
                    counts = {10000: [4, 4, 2], 20000: [2, 2, 1]}
                    self.assertEqual([case.calls for case in jobs], counts.get(n, [1, 1, 1]))

    def test_typedarray_batch_counts_are_independent_of_compute_iterations(self):
        spec = manifest(2)
        spec["iterations"] = 10000
        plan = list(schedule(spec, 1, ["compute", "typedarray"]))
        self.assertEqual(plan[2], "aa 1 0 1 typedarray setSmall:512:42 setLarge:384:42 setOverlap:512:42")
        self.assertEqual([s for s in plan if " typedarray " in s], list(schedule(manifest(2), 1, ["typedarray"])))
        del spec["harnesses"]["typedarray"]
        self.assertEqual(list(schedule(spec, 1, ["compute"])), [s for s in plan if " compute " in s])
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["typedarray"]))

    def test_for_let_uses_fixed_iterations_and_its_own_suite(self):
        spec = manifest(2)
        spec["iterations"] = 50000
        plan = list(schedule(spec, 1, ["compute", "loops"]))
        self.assertEqual(plan[2], "aa 1 0 1 loops forLetSum:4:49995000 forLetArrayRead:4:45000 forLetCaptured:4:49995000")
        self.assertEqual([s for s in plan if " loops " in s], list(schedule(manifest(2), 1, ["loops"])))
        del spec["harnesses"]["loops"]
        self.assertEqual(list(schedule(spec, 1, ["compute"])), [s for s in plan if " compute " in s])
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["loops"]))

    def test_buffer_cases_use_fixed_byte_lengths(self):
        spec = manifest(2)
        spec["iterations"] = 10000
        plan = list(schedule(spec, 1, ["buffers"]))
        self.assertEqual(plan[0], "aa 1 0 1 buffers bufferReserve:2560:1114154 bufferTransfer:768:42 bufferGrow:768:262186")
        self.assertEqual(plan, list(schedule(manifest(2), 1, ["buffers"])))
        del spec["harnesses"]["buffers"]
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["buffers"]))

    def test_sparse_arrays_have_their_own_fixed_indices_and_control(self):
        spec = manifest(2)
        spec["iterations"] = 10000
        plan = list(schedule(spec, 1, ["sparse"]))
        self.assertEqual(plan[0], "aa 1 0 1 sparse denseAppend:16:2047 denseReverse:16:2047 "
                                  "sparseWrite:256:32810 sparseAfterDense:192:1000044")
        self.assertEqual(plan, list(schedule(manifest(2), 1, ["sparse"])))
        del spec["harnesses"]["sparse"]
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["sparse"]))

    def test_collection_history_uses_fixed_preparation_and_checksums(self):
        spec = manifest(2)
        plan = list(schedule(spec, 1, ["collections"]))
        self.assertEqual(plan[0], "aa 1 0 1 collections collectionLookup:2:133120 collectionChurn:2:2 "
                                  "collectionDense:4:64512 collectionFull:8:11008 collectionDropShort:8:11008 "
                                  "collectionDropLong:8:11008 collectionBreak:8:11008")
        spec["iterations"] = 100000
        self.assertEqual(plan, list(schedule(spec, 1, ["collections"])))
        del spec["harnesses"]["collections"]
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["collections"]))

    def test_template_history_is_separate_from_parsing(self):
        spec = manifest(2)
        plan = list(schedule(spec, 1, ["parsing", "templates"]))
        self.assertEqual(plan[2], "aa 1 0 1 templates templateFirst:8:1000 templateAfterSource:8:1000 "
                                  "templateAfterParsed:8:1000")
        del spec["harnesses"]["templates"]
        self.assertEqual(list(schedule(spec, 1, ["parsing"])), [s for s in plan if " templates " not in s])
        with self.assertRaisesRegex(ValueError, "缺少"):
            list(schedule(spec, 1, ["templates"]))

    def test_reject_invalid_selection(self):
        for suites in ([], ["async", "async"], ["unknown"]):
            with self.assertRaises(ValueError):
                list(schedule(manifest(), 1, suites))


class ReportTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.folder = Path(tmp.name)
        self.prepare_log()

    def prepare_log(self, versions=1, suites=None):
        spec = manifest(versions)
        if suites is None:
            suites = ["async", "lifecycle"]
        if set(suites) & LIBRARIES.keys():
            spec["libraries"] = LIBRARIES
        plan = list(schedule(spec, 1, suites))
        self.config = dict(manifest=spec, cpu=7, cycles=1, warmup=1, samples=3, suites=suites, plan=plan)
        battery = 'BATTERY {"percentage":80,"plugged":"UNPLUGGED"}'
        lines = [f"{i}.zip: OK" for i in range(versions)]
        lines += ["plan: OK", "DEVICE test", "CPU 7 test 1000"]
        for item in plan:
            phase, block, slot, build, suite, *_ = item.split()
            lines.extend([f"FORK {phase} {block} {slot} {build}", battery, "START 30000 25000 1000 1000 0",
                          "VM,2.1.0,aarch64,201326592"])
            for name, case in cases(spec["iterations"]).items():
                if case.suite != suite:
                    continue
                # 预热特意设置极端值。对比时第一个版本固定消耗双倍时间与分配量。
                factor = 2 if phase == "compare" and build == "0" else 1
                for index, ms in enumerate((1000, 1, 2, 3)):
                    lines.append(f"S,{name},{index},{ms * 1000000 * case.calls * factor},{2**20 * case.calls * factor},"
                                 f"1,2,0,0,{case.expected},{case.calls}")
            lines.append("END 32000 27000 1000 1000")
        self.log = "\n".join([*lines, battery, "COMPLETE", "CLEAN", ""])
        (self.folder / "raw.log").write_text(self.log, "utf-8")
        (self.folder / "config.json").write_text(json.dumps(self.config), "utf-8")

    def test_normalize_batches_and_exclude_warmup(self):
        report.summary(self.folder)
        result = (self.folder / "report.md").read_text("utf-8")
        self.assertIn("Promise 链 | 36 | 16 | 2.0000 | 3.0000 | 1.00000 | 0.06250 | 0.1250", result)
        self.assertIn("Promise 链 | -200.00% | 0/12", result)
        self.assertNotIn("每次调用循环", result)
        with (self.folder / "pairs.csv").open(encoding="utf-8-sig") as file:
            pairs = list(csv.DictReader(file))
        self.assertEqual(len(pairs), 6 * 6)
        self.assertTrue(all(float(pair["aa_abs_pct"]) == 0 for pair in pairs))

    def test_integrated_report_identifies_library_and_cache_and_rejects_bad_results(self):
        self.prepare_log(versions=2, suites=["mixed", "csv", "base64"])
        report.summary(self.folder)
        result = (self.folder / "report.md").read_text("utf-8")
        self.assertIn("源码缓存命中", result)
        self.assertIn("2,048", result)
        for info in LIBRARIES.values():
            self.assertIn(info["url"], result)
            self.assertIn(info["sha256"], result)
        self.assertIn("d3-dsv · 源码无缓存 | 36 | 3 | 2.0000", result)
        (self.folder / "raw.log").write_text(self.log.replace(",111444,3", ",111443,3", 1), "utf-8")
        with self.assertRaisesRegex(ValueError, "结果或计数异常"):
            report.parse(self.folder, self.config)

    def test_spread_report_rejects_wrong_order_and_distinguishes_fixed_loops(self):
        self.prepare_log(versions=2, suites=["spread"])
        report.summary(self.folder)
        result = (self.folder / "report.md").read_text("utf-8")
        self.assertIn("直接调用三参求和循环 20000 次", result)
        self.assertIn("多段展开循环 4,096 次", result)
        self.assertNotIn("spread 组每次调用循环", result)
        self.assertIn("长数组 · 调用实参 | 36 | 2 | 2.0000", result)
        self.log = self.log.replace(f",{123 * 1024},1", f",{321 * 1024},1", 1)
        (self.folder / "raw.log").write_text(self.log, "utf-8")
        with self.assertRaisesRegex(ValueError, "结果或计数异常"):
            report.parse(self.folder, self.config)

    def test_stringify_report_rejects_compact_length_for_indented_output(self):
        self.prepare_log(versions=2, suites=["stringify"])
        report.summary(self.folder)
        result = (self.folder / "report.md").read_text("utf-8")
        self.assertIn("计入完整文本比较", result)
        self.assertNotIn("循环 20000 次", result)
        self.assertIn("深层嵌套缩进输出 | 36 | 64 | 2.0000", result)
        (self.folder / "raw.log").write_text(self.log.replace(",9122,64", ",770,64", 1), "utf-8")
        with self.assertRaisesRegex(ValueError, "结果或计数异常"):
            report.parse(self.folder, self.config)

    def test_json_report_rejects_reviver_with_missing_source(self):
        self.prepare_log(versions=2, suites=["json"])
        report.summary(self.folder)
        result = (self.folder / "report.md").read_text("utf-8")
        self.assertIn("context.source", result)
        self.assertNotIn("循环 20000 次", result)
        self.assertIn("小对象解析 100 次 | 36 | 12 | 2.0000", result)
        (self.folder / "raw.log").write_text(self.log.replace(",2900,1", ",500,1", 1), "utf-8")
        with self.assertRaisesRegex(ValueError, "结果或计数异常"):
            report.parse(self.folder, self.config)

    def test_function_report_includes_creation_and_rejects_wrong_first_call_sum(self):
        self.prepare_log(versions=2, suites=["functions"])
        report.summary(self.folder)
        result = (self.folder / "report.md").read_text("utf-8")
        self.assertIn("耗时包含创建和首次调用", result)
        self.assertNotIn("循环 20000 次", result)
        (self.folder / "raw.log").write_text(self.log.replace(",36888,1", ",8192,1", 1), "utf-8")
        with self.assertRaisesRegex(ValueError, "结果或计数异常"):
            report.parse(self.folder, self.config)

    def test_global_batches_report_iterations_per_call(self):
        self.prepare_log(suites=["globals", "async"])
        report.summary(self.folder)
        result = (self.folder / "report.md").read_text("utf-8")
        self.assertIn("globals 组每次调用循环 20000 次", result)
        self.assertNotIn("async 组每次调用循环", result)
        self.assertIn("全局变量读取 | 36 | 2 | 2.0000 | 3.0000 | 1.00000", result)
        self.assertIn("全局变量复合赋值 | 36 | 3 | 2.0000 | 3.0000 | 1.00000", result)

    def test_recursion_has_fixed_input_independent_of_loop_scale(self):
        self.prepare_log(suites=["calls", "callforms"])
        report.summary(self.folder)
        result = (self.folder / "report.md").read_text("utf-8")
        self.assertIn("calls 组每次调用循环 20000 次", result)
        self.assertIn("callforms 组每次调用执行一次 fib(20) 或循环 20000 次", result)

    def test_compare_versions_by_slot_even_when_order_reverses(self):
        self.prepare_log(2)
        report.summary(self.folder)
        with (self.folder / "pairs.csv").open(encoding="utf-8-sig") as file:
            pairs = list(csv.DictReader(file))
        self.assertEqual(len(pairs), 6 * 6)
        for pair in pairs:
            self.assertEqual(float(pair["aa_abs_pct"]), 0)
            self.assertEqual(float(pair["time_drop_pct"]), 50)
            self.assertEqual(float(pair["alloc_drop_pct"]), 50)

    def test_reject_retry_without_counter_failure(self):
        invalid = self.log.replace("START ", "RETRY 30000 25000 1000 1000 0\n"
                                             "REJECTED INVALID_ALLOCATION promiseChain 1 100 101\nSTART ", 1)
        (self.folder / "raw.log").write_text(invalid, "utf-8")
        with self.assertRaisesRegex(ValueError, "分配计数异常"):
            report.parse(self.folder, self.config)

    def test_reject_bad_sample_or_incomplete_plan(self):
        for original, bad in [(",100,16\n", ",0,16\n"), (",100,16\n", ",100,8\n"),
                              ("S,promiseChain,1,", "S,promiseChain,2,"),
                              (",16777216,", ",0,"), ("CLEAN", "")]:
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                (self.folder / "raw.log").write_text(self.log.replace(original, bad, 1), "utf-8")
                report.parse(self.folder, self.config)
        with self.assertRaisesRegex(ValueError, "测量计划"):
            report.parse(self.folder, dict(self.config, plan=self.config["plan"][:-1]))


if __name__ == "__main__":
    unittest.main()
