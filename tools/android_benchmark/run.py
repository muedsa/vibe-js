"""用 OpenSSH 在无 root 的 Android 15+ Termux 上执行 A/A 和交叉对比。需要 bash、taskset、tar 和 Termux:API。"""

import argparse
import base64
import hashlib
import io
import json
import re
import shlex
import subprocess
import sys
import tarfile
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
WORK = ("localArithmeticLoop", "bitwiseLoop", "typedArrayBitwiseLoop", "functionCallLoop")


def schedule(count, cycles):
    # 相邻两组互为逆序。三个版本轮流占据各个位置，A/A 用相同顺序但只有一份二进制。
    orders = ("012", "210", "120", "021", "201", "102") if count == 3 else ("01", "10") * 3
    for phase in (["aa", "compare"] if count > 1 else ["aa"]):
        for block, order in enumerate(orders * cycles, 1):
            for slot in order:
                build = count - 1 if phase == "aa" else int(slot)
                yield f"{phase} {block} {slot} {build} " + " ".join(WORK)


def package(stream, folder, manifest, plan):
    checks = []
    with tarfile.open(fileobj=stream, mode="w", format=tarfile.USTAR_FORMAT) as archive:
        def add(name, data):
            entry = tarfile.TarInfo(name)
            entry.size = len(data)
            archive.addfile(entry, io.BytesIO(data))

        for i, build in enumerate(manifest["builds"]):
            data = (folder / f"{i}.zip").read_bytes()
            digest = hashlib.sha256(data).hexdigest()
            if digest != build["sha256"]:
                raise ValueError(f"{i}.zip 的哈希与构建清单不符")
            checks.append(f"{digest}  {i}.zip")
            add(f"{i}.zip", data)
        add("plan", plan)
        checks.append(hashlib.sha256(plan).hexdigest() + "  plan")
        add("checksums", ("\n".join(checks) + "\n").encode())
    stream.seek(0)


def verified_host(target, port, fingerprint):
    """仅信任调用者已在手机上独立核对的 ED25519 指纹。"""
    host = target.split("@")[-1]
    keys = subprocess.check_output(["ssh-keyscan", "-T", "8", "-p", str(port), "-t", "ed25519", host],
                                   timeout=15)
    lines = [s for s in keys.splitlines() if s and not s.startswith(b"#")]
    if len(lines) != 1:
        raise ValueError("未取得唯一的 SSH 主机公钥")
    _, kind, key = lines[0].split()
    digest = hashlib.sha256(base64.b64decode(key, validate=True)).digest()
    actual = "SHA256:" + base64.b64encode(digest).decode().rstrip("=")
    if kind != b"ssh-ed25519" or actual != fingerprint:
        raise ValueError("主机指纹不符，已停止连接")
    return lines[0] + b"\n"


def run(args):
    manifest = json.loads((args.folder / "manifest.json").read_text("utf-8"))
    count = len(manifest["builds"])
    if not 1 <= count <= 3:
        raise ValueError("只支持 1 至 3 个版本")
    directory = Path(tempfile.mkdtemp(prefix="run-", dir=args.folder))
    print(f"结果目录 {directory}", flush=True)
    plan = list(schedule(count, args.cycles))
    shell = (HERE / "run.sh").read_text("utf-8")
    params = dict(manifest=manifest, cpu=args.cpu, warmup=args.warmup, samples=args.samples,
                  cycles=args.cycles, plan=plan, script_sha256=hashlib.sha256(shell.encode()).hexdigest())
    (directory / "config.json").write_text(json.dumps(params, indent=2), "utf-8")
    # 临时主机密钥仅用于本次连接，不修改用户的 known_hosts。
    with tempfile.TemporaryDirectory(dir=directory) as tmp:
        trusted = args.known_hosts
        if args.fingerprint:
            trusted = Path(tmp) / "known_hosts"
            trusted.write_bytes(verified_host(args.target, args.port, args.fingerprint))
        execute(args, directory, manifest, plan, shell, trusted)
    subprocess.run([sys.executable, HERE / "report.py", directory], check=True)


def execute(args, directory, manifest, plan, shell, trusted):
    # 只使用 OpenSSH 的认证和主机校验，不在计划、日志或参数中保存密码。
    cmd = ["ssh", "-T", "-p", str(args.port), "-o", "ConnectTimeout=15",
           "-o", "ServerAliveInterval=15", "-o", "ServerAliveCountMax=3",
           "-o", "ForwardAgent=no", "-o", "ClearAllForwardings=yes", "-o", "UpdateHostKeys=no",
           "-o", "StrictHostKeyChecking=yes", "-o", "NumberOfPasswordPrompts=1"]
    if trusted:
        cmd += ["-F", "none", "-o", "GlobalKnownHostsFile=none",
                "-o", f'UserKnownHostsFile="{trusted.resolve().as_posix()}"']
    if args.password_auth:
        cmd += ["-o", "PreferredAuthentications=password", "-o", "PubkeyAuthentication=no"]
    if args.identity:
        cmd += ["-o", "IdentitiesOnly=yes", "-i", str(args.identity)]
    remote = ["bash", "-c", shell, "art", str(args.cpu), str(int(manifest["iterations"])),
              str(args.warmup), str(args.samples)]
    cmd += [args.target, shlex.join(remote)]
    with tempfile.TemporaryFile(dir=directory) as payload, (directory / "raw.log").open("wb") as raw:
        package(payload, args.folder, manifest, ("\n".join(plan) + "\n").encode())
        with subprocess.Popen(cmd, stdin=payload, stdout=subprocess.PIPE) as ssh:
            for line in ssh.stdout:
                raw.write(line)
                raw.flush()
                if not line.startswith((b"S,", b"VM,", b"BATTERY ")):
                    print(line.decode("utf-8", errors="replace").rstrip(), flush=True)
        if ssh.returncode:
            raise RuntimeError(f"SSH 或 ART 异常退出，原始记录在 {directory}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("folder", type=Path, help="build_dex.py 生成的目录")
    parser.add_argument("target", help="SSH 目标 user@host，默认使用 OpenSSH 已验证的主机密钥")
    parser.add_argument("--port", type=int, default=8022)
    parser.add_argument("--cpu", type=int, default=7)
    trust = parser.add_mutually_exclusive_group()
    trust.add_argument("--known-hosts", type=Path, help="可单独指定受信任的 known_hosts 文件")
    trust.add_argument("--fingerprint", help="在手机上独立核实的 ED25519 主机指纹，包含 SHA256: 前缀")
    auth = parser.add_mutually_exclusive_group()
    auth.add_argument("--identity", type=Path, help="手机专用 SSH 密钥路径")
    auth.add_argument("--password-auth", action="store_true", help="交给 OpenSSH 交互式询问密码")
    parser.add_argument("--warmup", type=int, default=8)
    parser.add_argument("--samples", type=int, default=9)
    parser.add_argument("--cycles", type=int, default=1, help="每轮包含 6 组，A/A 和版本对比分开运行")
    options = parser.parse_args()
    if not re.fullmatch(r"[A-Za-z0-9_][\w.-]*(@[A-Za-z0-9_][\w.-]*)?", options.target):
        parser.error("SSH 目标必须是主机名或 user@host")
    if not (0 <= options.cpu < 256 and 1 <= options.port <= 65535 and 1 <= options.cycles <= 10
            and 1 <= options.warmup <= 50 and 3 <= options.samples <= 50):
        parser.error("请检查 CPU、端口、预热次数、采样次数和轮数范围")
    run(options)
