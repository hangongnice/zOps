"""Linux target actions for one platform-owned release environment."""
import hashlib
import http.client
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import stat
import subprocess
import sys
import tarfile
import time
import uuid
import zipfile

BASE = Path("/opt/opsmind-publish")
UNIT_DIR = Path("/etc/systemd/system")
MAX_EXPANDED = 4 * 1024**3


def checked_dir(path, mode=0o755):
    path.mkdir(mode=mode, exist_ok=True)
    st = path.lstat()
    if not stat.S_ISDIR(st.st_mode) or st.st_uid != os.geteuid() or st.st_mode & 0o022:
        raise ValueError("发布目录归属或权限异常")


def atomic(path, content):
    tmp = path.with_name("." + uuid.uuid4().hex)
    with tmp.open("x", encoding="utf-8") as f:
        f.write(content)
    os.replace(tmp, path)


def cmd(*args, timeout=80):
    r = subprocess.run(args, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                       stderr=subprocess.DEVNULL, timeout=timeout, check=False)
    if r.returncode:
        raise ValueError(f"{args[0]} {args[1]} 失败，退出码 {r.returncode}")
    return r.stdout.decode(errors="replace").strip()


def digest(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for buf in iter(lambda: f.read(1024 * 1024), b""):
            h.update(buf)
    return h.hexdigest()


def safe_name(name):
    p = PurePosixPath(name)
    if not p.parts or p.is_absolute() or ".." in p.parts or "\\" in name or "\x00" in name:
        raise ValueError("归档含无效路径")
    return p


def unpack_site(bundle, dest, sha):
    dest.mkdir()
    total = 0
    seen = set()
    with zipfile.ZipFile(bundle) as z:
        entries = z.infolist()
        if len(entries) > 50000:
            raise ValueError("静态包文件数超限")
        for item in entries:
            name = safe_name(item.filename)
            kind = stat.S_IFMT(item.external_attr >> 16)
            if name in seen or name.parts[0] == "opsmind-release-id.txt" or kind not in (0, stat.S_IFDIR, stat.S_IFREG):
                raise ValueError("静态包含重复路径、保留路径或链接")
            seen.add(name)
            total += item.file_size
            if total > MAX_EXPANDED:
                raise ValueError("静态包展开后超过 4 GiB")
            path = dest / name
            if item.is_dir():
                path.mkdir(parents=True, exist_ok=True)
            else:
                path.parent.mkdir(parents=True, exist_ok=True)
                with z.open(item) as src, path.open("xb") as out:
                    shutil.copyfileobj(src, out, 1024 * 1024)
    if not (dest / "index.html").is_file():
        raise ValueError("缺少首页 index.html")
    (dest / "opsmind-release-id.txt").write_text(sha, encoding="ascii")


def load_image(bundle, directory):
    # Pass Docker only the selected config/layers. Importing original tags can retag unrelated services.
    clean = directory / "image.tar"
    with tarfile.open(bundle, "r:") as src:
        def read_json(name):
            member = src.getmember(name)
            if not member.isfile() or member.size > 4 * 1024**2:
                raise ValueError("镜像清单无效")
            return src.extractfile(member).read()

        manifest = json.loads(read_json("manifest.json"))
        if not isinstance(manifest, list) or len(manifest) != 1:
            raise ValueError("只支持一个镜像的 docker save 包")
        config = manifest[0]["Config"]
        layers = manifest[0]["Layers"]
        config_bytes = read_json(config)
        image_config = json.loads(config_bytes)
        if image_config.get("os") != "linux" or not isinstance(layers, list) or not layers or len(layers) > 256:
            raise ValueError("需要单个 Linux 业务镜像")
        image = "sha256:" + hashlib.sha256(config_bytes).hexdigest()
        with tarfile.open(clean, "w") as out:
            for name in dict.fromkeys([config, *layers]):
                safe_name(name)
                if name == "manifest.json":
                    raise ValueError("镜像成员路径冲突")
                member = src.getmember(name)
                if not member.isfile():
                    raise ValueError("无效镜像层")
                copy = tarfile.TarInfo(name)
                copy.size = member.size
                out.addfile(copy, src.extractfile(member))
            payload = json.dumps([{"Config": config, "RepoTags": [], "Layers": layers}]).encode()
            info = tarfile.TarInfo("manifest.json")
            info.size = len(payload)
            out.addfile(info, io.BytesIO(payload))
    try:
        cmd("docker", "load", "--input", str(clean), timeout=100)
        if cmd("docker", "image", "inspect", "--format", "{{.Id}}", image) != image:
            raise ValueError("导入的镜像标识不符")
        return image
    finally:
        clean.unlink(missing_ok=True)


def fetch(port, path):
    client = http.client.HTTPConnection("127.0.0.1", port, timeout=2)
    try:
        client.request("GET", path, headers={"Cache-Control": "no-cache"})
        response = client.getresponse()
        if not 200 <= response.status < 300:
            raise ValueError(f"健康接口 HTTP {response.status}")
        return response.read(256)
    finally:
        client.close()


def unit_for(root, port):
    return f"""# opsmind-managed {root.name}
[Unit]
Description=OpsMind release {root.name}
After=network.target
[Service]
DynamicUser=yes
NoNewPrivileges=yes
PrivateTmp=yes
ProtectSystem=strict
ProtectHome=yes
WorkingDirectory={root}/current
Environment=SERVER_PORT={port}
Environment=PORT={port}
Environment=SERVER_ADDRESS=127.0.0.1
ExecStart=/usr/bin/java -jar {root}/current/application.jar
Restart=on-failure
RestartSec=3
[Install]
WantedBy=multi-user.target
"""


def current(root, directory):
    new = root / ("." + uuid.uuid4().hex)
    new.symlink_to(directory.name)
    os.replace(new, root / "current")


def jar_listening(unit, port):
    pid = cmd("systemctl", "show", "--property=MainPID", "--value", unit)
    if not pid.isdigit() or pid == "0":
        return False
    sockets = set()
    for fd in (Path("/proc") / pid / "fd").iterdir():
        try:
            sockets.add(os.readlink(fd))
        except FileNotFoundError:
            continue
    for name in ("tcp", "tcp6"):
        table = Path("/proc/net") / name
        if table.exists():
            for row in table.read_text().splitlines()[1:]:
                fields = row.split()
                if fields[3] == "0A" and int(fields[1].split(":")[1],16) == port and "socket:[" + fields[9] + "]" in sockets:
                    return True
    return False


def active_run(root):
    link = root / "current"
    if not link.is_symlink():
        if link.exists():
            raise ValueError("当前版本指针不是平台链接")
        return None
    value = os.readlink(link)
    if str(uuid.UUID(value)) != value or (root / value).is_symlink() or not (root / value).is_dir():
        raise ValueError("当前版本目录无效")
    return value


def verify_release(root, run, kind, sha, image, port, path):
    service = "opsmind-pub-" + root.name
    last = ""
    for retry in range(20):
        try:
            if active_run(root) != run:
                raise ValueError("当前版本指针不匹配")
            if kind == "ZIP":
                if fetch(port, "/opsmind-release-id.txt").decode() != sha:
                    raise ValueError("站点未命中预期版本")
            elif kind == "JAR":
                cmd("systemctl", "is-active", "--quiet", service + ".service")
                if not jar_listening(service + ".service", port):
                    raise ValueError("业务端口不属于当前 Java 服务")
            elif cmd("docker", "inspect", "--format", "{{.State.Running}} {{.Image}}", service) != "true " + image:
                raise ValueError("容器未运行预期镜像")
            fetch(port, path)
            return
        except (OSError, ValueError, http.client.HTTPException) as exc:
            last = str(exc)
            time.sleep(1)
    raise ValueError(last or "健康检查超时")


def previous_release(root, kind, path, old_container):
    previous = active_run(root)
    if previous is None:
        if old_container:
            raise ValueError("现场已有容器但缺少可核实的上次发布，请先核查")
        return None
    record = json.loads((root / (previous + ".json")).read_text(encoding="utf-8"))
    known_good = record.get("status") == "SUCCESS"
    if not known_good and record.get("previous"):
        return record["previous"]
    result = {"verified": known_good, "run": previous, "path": record.get("healthPath", path), "sha": "", "image": "", "container": old_container}
    if kind == "ZIP":
        result["sha"] = record.get("sha") or (root / previous / "site" / "opsmind-release-id.txt").read_text(encoding="ascii")
    elif kind == "JAR":
        result["sha"] = record.get("sha") or digest(root / previous / "application.jar")
    else:
        if old_container:
            result["image"] = record.get("image") or cmd("docker", "inspect", "--format", "{{.Image}}", old_container)
        else:
            result["verified"] = False
    return result


def restore_previous(root, run, journal, reason):
    previous, kind = journal["previous"], journal["kind"]
    service = "opsmind-pub-" + root.name
    unit = service + ".service"
    try:
        active = active_run(root)
        if active not in {run, journal.get("before"), previous["run"] if previous else None}:
            raise ValueError("当前指针又有变化，停止回退")
        if kind == "DOCKER":
            current_id = cmd("docker", "ps", "-aq", "--filter", "name=^/" + service + "$")
            if current_id and current_id != (previous or {}).get("container"):
                owner = cmd("docker", "inspect", "--format", '{{index .Config.Labels "opsmind.run"}}', current_id)
                if owner != run:
                    raise ValueError("同名容器不属于本次发布，停止回退")
                cmd("docker", "rm", "-f", current_id)
        if previous:
            current(root, root / previous["run"])
            if kind == "DOCKER":
                old = previous["container"]
                if cmd("docker", "inspect", "--format", "{{.Name}}", old) != "/" + service:
                    cmd("docker", "rename", old, service)
                cmd("docker", "start", old)
            elif kind == "JAR":
                if digest(root / previous["run"] / "application.jar") != previous["sha"]:
                    raise ValueError("上版 JAR 摘要已变化")
                cmd("systemctl", "restart", unit)
            verify_release(root, previous["run"], kind, previous["sha"], previous["image"], journal["port"], previous["path"])
            if not previous.get("verified", True):
                raise ValueError("已恢复发布前的现场，但缺少该版本历史成功回执")
            return {"status":"ROLLED_BACK", "stage":"已回退并验收", "detail":reason + "；上一成功版本已恢复并通过业务检查"}
        if kind == "JAR":
            cmd("systemctl", "disable", "--now", unit)
        if active == run:
            (root / "current").unlink()
        return {"status":"FAILED", "stage":"首发失败", "detail":reason + "；无历史版本，已撤下本次发布"}
    except Exception as exc:
        return {"status":"ROLLBACK_ERR", "previous":previous, "stage":"回退未确认", "detail":reason + "；回退失败：" + str(exc)[:170]}


def publish(root, run, kind, sha, port, inner, path):
    record = root / (run + ".json")
    bundle = root / (run + ".package")
    directory = root / run
    service = "opsmind-pub-" + root.name
    phase = "校验"
    journal = None
    image, old = "", ""
    try:
        if bundle.is_symlink() or not bundle.is_file() or digest(bundle) != sha:
            raise ValueError("目标端业务包 SHA-256 不匹配")
        directory.mkdir(mode=0o755)
        unit = UNIT_DIR / (service + ".service")
        if kind == "ZIP":
            unpack_site(bundle, directory / "site", sha)
        elif kind == "JAR":
            if not Path("/usr/bin/java").is_file() or not shutil.which("systemctl"):
                raise ValueError("缺少 Java 或 systemd")
            content = unit_for(root, port)
            if unit.is_symlink() or (unit.exists() and unit.read_text() != content):
                raise ValueError("同名 systemd 服务与项目不符")
            bundle.chmod(0o644)
            bundle.rename(directory / "application.jar")
            if not unit.exists():
                with unit.open("x") as f:
                    f.write(content)
                cmd("systemctl", "daemon-reload")
        else:
            image = load_image(bundle, directory)
            old = cmd("docker", "ps", "-aq", "--filter", "name=^/" + service + "$")
            if old and cmd("docker", "inspect", "--format", '{{index .Config.Labels "opsmind.target"}}', old) != root.name:
                raise ValueError("同名容器不属于当前项目")
        previous = previous_release(root, kind, path, old)
        journal = {"status":"RUNNING", "kind":kind, "port":port, "previous":previous, "before":active_run(root)}
        atomic(record, json.dumps(journal))
        phase = "切换"
        current(root, directory)
        if kind == "JAR":
            cmd("systemctl", "enable", unit.name)
            cmd("systemctl", "restart", unit.name)
        elif kind == "DOCKER":
            if old:
                cmd("docker", "stop", "-t", "10", old)
                cmd("docker", "rename", old, "opsmind-prev-" + run)
            cmd("docker", "run", "--detach", "--pull=never", "--restart=unless-stopped",
                "--security-opt=no-new-privileges", "--label", "opsmind.target=" + root.name,
                "--label", "opsmind.run=" + run, "--name", service, "-p", f"127.0.0.1:{port}:{inner}", image)
        phase = "验收"
        verify_release(root, run, kind, sha, image, port, path)
        atomic(record, json.dumps({"status":"SUCCESS", "stage":"验收通过", "sha":sha, "image":image, "healthPath":path,
            "detail":"版本与业务 HTTP 检查均通过"}, ensure_ascii=False))
        if old:
            try:
                cmd("docker", "rm", old)
            except (OSError, ValueError, subprocess.TimeoutExpired):
                pass  # The already-stopped previous container is safe to remove separately.
    except Exception as exc:
        reason = phase + "失败：" + str(exc)[:180]
        result = restore_previous(root, run, journal, reason) if journal else {
            "status":"FAILED", "stage":phase + "失败", "detail":reason}
        atomic(record, json.dumps(result, ensure_ascii=False))
    finally:
        bundle.unlink(missing_ok=True)


def check_runtime(kind):
    if kind == "JAR":
        if not os.access("/usr/bin/java", os.X_OK):
            raise ValueError("JAR 发布需要可执行的 /usr/bin/java")
        if not shutil.which("systemctl") or not Path("/run/systemd/system").is_dir():
            raise ValueError("JAR 发布需要运行中的 systemd 和 systemctl")
    if kind == "DOCKER" and not shutil.which("docker"):
        raise ValueError("镜像发布需要 Docker 命令")


def main(argv):
    import fcntl
    action, target, run, kind, sha, port, inner, path = argv
    if str(uuid.UUID(target)) != target or str(uuid.UUID(run)) != run or kind not in ("ZIP", "JAR", "DOCKER"):
        raise ValueError("发布参数无效")
    if not re.fullmatch("[a-f0-9]{64}", sha) or not re.fullmatch(r"/[A-Za-z0-9_./~-]{0,158}",path):
        raise ValueError("发布摘要或验收路径无效")
    port, inner = int(port), int(inner)
    if not 1 <= port <= 65535 or not 1 <= inner <= 65535:
        raise ValueError("端口无效")
    root = BASE / target
    record = root / (run + ".json")
    if action in ("prepare", "apply"):
        check_runtime(kind)
    if action == "prepare":
        checked_dir(BASE)
        checked_dir(root)
        print("READY")
        return
    if action not in ("apply", "status", "repair"):
        raise ValueError("未知发布动作")
    checked_dir(BASE)
    checked_dir(root)
    with (root / "release.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            print('{"status":"RUNNING"}')
            return
        if action in ("status", "repair"):
            saved = json.loads(record.read_text(encoding="utf-8")) if record.exists() else {}
            if saved.get("status") == "RUNNING" and "previous" in saved:
                if action == "status":
                    print('{"status":"NEEDS_ROLLBACK"}')
                    return
                atomic(record, json.dumps(restore_previous(root, run, saved, "发布进程中断"), ensure_ascii=False))
            elif not saved or saved.get("status") == "RUNNING":
                atomic(record, json.dumps({"status":"INTERRUPTED", "stage":"中断待恢复",
                    "detail":"目标端已无执行进程，本次未取得完整验收结果。请核查服务或恢复历史成功版本。"}, ensure_ascii=False))
        elif not record.exists():
            atomic(record, '{"status":"RUNNING"}')
            publish(root,run,kind,sha,port,inner,path)
        print(record.read_text(encoding="utf-8"))


if __name__ == "__main__":
    main(sys.argv[1:])

