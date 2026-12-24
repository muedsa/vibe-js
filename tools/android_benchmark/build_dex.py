"""从本地 Git 提交构建相同负载的 Android ART 基准。需要 Python 3.11、JDK、Android SDK 和已预热的 Gradle 缓存。"""

import argparse
import hashlib
import io
import json
import os
import re
import subprocess
import tempfile
import tomllib
import zipfile
from pathlib import Path

from workloads import LIBRARIES, SOURCES

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
BENCH = ROOT / "vibe-js-core/src/jvmBenchmark/kotlin"
SOURCE = "vibe-js-core/src/commonMain/kotlin"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)


def jar(group, artifact, version):
    base = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle"))
    directory = base / "caches/modules-2/files-2.1" / group / artifact / version
    matches = list(directory.glob(f"*/{artifact}-{version}.jar"))
    if len(matches) != 1:
        raise RuntimeError(f"需要唯一的离线依赖 {directory}，找到 {len(matches)} 个。请先运行项目 JVM 基准构建。")
    return matches[0]


def library_inputs(directory):
    inputs = {}
    for suite, info in LIBRARIES.items():
        path = directory / info["file"]
        if not path.is_file():
            raise FileNotFoundError(f"缺少 {path}，请先准备真实库语料 {info['url']}")
        data = path.read_bytes()
        if hashlib.sha256(data).hexdigest() != info["sha256"]:
            raise ValueError(f"{path} 与固定版本 {info['url']} 的 SHA-256 不符")
        inputs[suite] = data
    return inputs


def build(refs, iterations, libraries=False):
    inputs = library_inputs(ROOT / "vibe-js-conformance/corpus/libraries") if libraries else {}
    revisions = [git("rev-parse", "--verify", "--end-of-options", ref + "^{commit}").decode().strip()
                 for ref in refs]
    if len(set(revisions)) != len(refs):
        raise ValueError("版本对比需要不同的提交。A/A 阶段会自动复用最后一个提交的同一份 DEX。")
    versions = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text("utf-8"))["versions"]
    sdk = Path(os.environ["ANDROID_HOME"])
    android = sdk / "platforms" / ("android-" + versions["android-compileSdk"]) / "android.jar"
    d8 = max((p for p in (sdk / "build-tools").glob("*/lib/d8.jar")
              if re.fullmatch(r"\d+\.\d+\.\d+", p.parents[1].name)),
             key=lambda p: tuple(map(int, p.parents[1].name.split("."))))
    jdk = Path(os.environ["JAVA_HOME"]) / "bin"
    kotlin = versions["kotlin"]
    kt = "org.jetbrains.kotlin"
    ktx = "org.jetbrains.kotlinx"
    runtime = [jar(kt, "kotlin-stdlib", kotlin),
               jar(ktx, "kotlinx-coroutines-core-jvm", versions["kotlinx-coroutines"]),
               jar("org.jetbrains", "annotations", versions["jetbrains-annotations"])]
    # 编译器依赖与被测代码分离。后者始终使用本项目版本目录中的协程库。
    compiler = [jar(kt, "kotlin-" + name, kotlin) for name in (
        "compiler-embeddable", "build-tools-api", "daemon-embeddable", "script-runtime"
    )] + [jar(kt, "kotlin-reflect", "1.6.10"), jar(ktx, "kotlinx-coroutines-core-jvm", "1.8.0"),
         runtime[0], runtime[2]]
    annotations = [jar(ktx, "kotlinx-benchmark-runtime-jvm", versions["kotlin-benchmark"]),
                   jar("org.openjdk.jmh", "jmh-core", "1.37")]
    base = ROOT / "build/android-benchmark"
    base.mkdir(parents=True, exist_ok=True)
    out = Path(tempfile.mkdtemp(dir=base, prefix="dex-"))
    print(f"构建目录 {out}", flush=True)

    def classpath(paths):
        return os.pathsep.join(map(str, paths))

    def run(*args):
        subprocess.run(args, check=True, cwd=out)

    java = [jdk / "java", "-Xmx2048m", f"-Djava.io.tmpdir={out}", "-Dfile.encoding=UTF-8"]
    kotlinc = [*java, "-cp", classpath(compiler), "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
               "-no-stdlib", "-no-reflect", "-jvm-target", "1.8", "-nowarn"]
    # 只缩放循环长度。各被测版本共用这一份源码和编译后的基准，避免旧提交缺少新场景。
    # 多个独立运行的基准组可以共用同一份源码，每个文件只处理和编译一次。
    snapshots = {suite: out / filename for suite, filename in SOURCES.items()}
    for filename in dict.fromkeys(SOURCES.values()):
        source = (BENCH / filename).read_text("utf-8")
        if filename == SOURCES["compute"]:
            source, n = re.subn(r"const val ITERATIONS = 100_000\b", f"const val ITERATIONS = {iterations}", source)
            if n != 1:
                raise ValueError("ComputeBenchmark 循环常量已改变，请核对负载和期望结果。")
        (out / filename).write_text(source, encoding="utf-8", newline="\n")
    engines = []
    for rev in revisions:
        print(f"编译 {rev}", flush=True)
        folder = out / rev[:12]
        with zipfile.ZipFile(io.BytesIO(git("archive", "--format=zip", f"{rev}:{SOURCE}"))) as archive:
            archive.extractall(folder)
        engine = out / (rev[:12] + ".jar")
        run(*kotlinc, "-cp", classpath(runtime), "-d", engine, folder)
        engines.append(engine)

    harness = out / "benchmark.jar"
    adapter = HERE / "ArtSuite.kt"
    run(*kotlinc, "-cp", classpath([*runtime, *annotations, engines[-1]]),
        "-Xfriend-paths=" + str(engines[-1]), "-d", harness, *dict.fromkeys(snapshots.values()), adapter)
    probe = HERE / "ArtBenchmark.java"
    run(jdk / "javac", "-encoding", "UTF-8", "--release", "8", "-Xlint:-options",
        "-cp", classpath([android, harness, *runtime, *annotations]), "-d", out, probe)
    manifest = dict(iterations=iterations, versions=versions, jdk=subprocess.check_output(
        [jdk / "java", "-version"], stderr=subprocess.STDOUT).decode(errors="replace").strip(),
        build_tools=d8.parents[1].name, min_api=35, probe=sha(probe), adapter=sha(adapter),
        harnesses={suite: sha(path) for suite, path in snapshots.items()},
        runtime={jar.name: sha(jar) for jar in runtime}, builds=[])
    if inputs:
        manifest["libraries"] = LIBRARIES
    for index, (rev, engine) in enumerate(zip(revisions, engines)):
        target = out / f"{index}.zip"
        print(f"D8 {rev} -> {target.name}", flush=True)
        # JMH 仅用作编译期注解，手机上直接调用所选基准的方法。
        run(*java, "-cp", d8, "com.android.tools.r8.D8", "--release", "--min-api", "35", "--lib", android,
            "--classpath", annotations[0], "--classpath", annotations[1], "--output", target, engine,
            harness, *sorted(out.glob("ArtBenchmark*.class")), *runtime)
        if inputs:
            # 将同一份库字节随 DEX 一起校验和传输。固定 ZIP 时间戳，避免将本机时间混入摘要。
            with zipfile.ZipFile(target, "a") as archive:
                for suite, data in inputs.items():
                    archive.writestr(zipfile.ZipInfo(f"libraries/{suite}.js"), data)
        manifest["builds"].append(dict(commit=rev, sha256=sha(target)))
    (out / "manifest.json").write_text(json.dumps(manifest, indent=2), "utf-8")
    return out


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("refs", nargs="+", help="依次给出 1 至 3 个 Git 提交，单个提交仅用于 A/A")
    parser.add_argument("--iterations", type=int, choices=[10000, 20000, 50000, 100000], default=20000)
    parser.add_argument("--libraries", action="store_true", help="校验并打包 csv 和 base64 组的本地固定版本语料")
    args = parser.parse_args()
    if len(args.refs) > 3:
        parser.error("最多传入 3 个版本")
    print(build(args.refs, args.iterations, args.libraries))
