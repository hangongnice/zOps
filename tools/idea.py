"""IDEA source launcher support. Never write decrypted settings to a file."""
from pathlib import Path
import json
import msvcrt
import os
import shutil
import subprocess
import sys
import time

import psutil
from local import ROOT, PROFILES, Service, envbase, free


def prepare_web(output):
    web = ROOT / "web"
    target = output / "static"
    if not output.is_relative_to(ROOT) or output == ROOT or target.is_symlink() or getattr(target,"is_junction",lambda:False)():
        raise RuntimeError("IDEA 编译目录不在项目内，拒绝写入。请检查模块的测试输出路径。")
    if not (output / "dev/zops/IdeaLauncher.class").is_file():
        raise RuntimeError("未找到 IDEA 编译后的启动类。")
    with (output / ".zops-build.lock").open("a+b") as lock:
        for attempt in range(121):
            try:
                lock.seek(0)
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
                break
            except OSError:
                if attempt == 120:
                    raise RuntimeError("另一个前端构建仍在运行。")
                time.sleep(1)
        sources = [web / s for s in ("package.json", "pnpm-lock.yaml", "vite.config.ts", "index.html")]
        for sub in ("src", "public"):
            sources.extend(p for p in (web / sub).rglob("*") if p.is_file())
        stamp = output / ".zops-web-built"
        sources.extend(web.glob(".env*"))
        sources.extend(web.glob("tsconfig*.json"))
        if (stamp.is_file() and (target / "index.html").is_file() and (target / "team-index.html").is_file()
                and (target / "assets").is_dir() and any((target / "assets").glob("*.js")) and max(p.stat().st_mtime_ns for p in sources) < stamp.stat().st_mtime_ns):
            return
        pnpm = shutil.which("pnpm.cmd")
        if not pnpm:
            raise RuntimeError("未找到 pnpm.cmd，请检查 IDEA 的 PATH。")
        env = envbase()
        env["VITE_RELEASE"] = json.loads((web / "package.json").read_text(encoding="utf8"))["version"]
        if not (web / "node_modules/.bin/vite.cmd").is_file():
            subprocess.run([pnpm, "install", "--frozen-lockfile"], cwd=web, env=env, stdout=sys.stderr, check=True)
        # Use the IDE's output classpath. Never clear a user-specified directory.
        subprocess.run([pnpm, "exec", "vite", "build", "--outDir", str(target), "--logLevel", "error"],
                       cwd=web, env=env, stdout=sys.stderr, check=True)
        if not (target / "index.html").is_file() or not (target / "team-index.html").is_file():
            raise RuntimeError("前端构建没有生成网页入口。")
        stamp.touch()


def main():
    parent = psutil.Process().parent()
    if (len(sys.argv) != 3 or sys.argv[1] not in PROFILES or not parent or sys.stdout.isatty()
            or Path(parent.exe()).name.lower() not in ("java.exe", "javaw.exe")):
        raise RuntimeError("请使用 IDEA 中的智维运行配置。")
    service = Service(sys.argv[1])
    if Path(parent.cwd()).resolve() != service.path:
        raise RuntimeError("运行目录与版本不符，请使用项目内的 IDEA 配置。")
    service.init()
    running = service.process("api")
    # DevTools 重建 Spring 上下文会在同一个 JVM 中再次调用 main。
    if running and running.pid != parent.pid:
        name = "个人版" if service.mode == "personal" else "团队版"
        raise RuntimeError(f"{name}已在 {service.url} 运行。请先停止对应的 IDEA 进程或运行 deploy/停止{name}.cmd。")
    if not running:
        free(service.http)
        prepare_web(Path(sys.argv[2]).resolve(strict=True))
    service.check_db()
    config = service.app_settings()
    config["aiops.release.enabled"] = config.pop("AIOPS_RELEASE_ENABLED")
    if "ZOPS_DESKTOP_TEAM_PORT" in config:
        config["zops.desktop.team-port"] = config.pop("ZOPS_DESKTOP_TEAM_PORT")
    config.update({"server.port": str(service.http), "zops.desktop.lifecycle": "true",
                   "aiops.recording.dir": str(service.path / "recordings")})
    if not running:
        (service.path / "stop.request").unlink(missing_ok=True)
    meta = {"pid": parent.pid, "created": parent.create_time(), "idea": True}
    (service.path / "api.pid.json").write_text(json.dumps(meta), encoding="ascii")
    print(f"本机{'个人版' if service.mode == 'personal' else '团队版'} · {service.url}", file=sys.stderr)
    sys.stdout.buffer.write(json.dumps(config,ensure_ascii=True).encode("ascii"))


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print(f"IDEA 启动准备失败 · {exc}", file=sys.stderr)
        sys.exit(1)
