"""Read, validate and atomically update the configuration of the local system Docker daemon."""
import base64
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from contextlib import contextmanager


MAX_BYTES = 65536


def run(args, timeout=30):
    result = subprocess.run(args, text=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=timeout)
    if result.returncode:
        raise ValueError(result.stdout.strip()[-2500:] or "命令执行失败")
    return result.stdout.strip()


def daemon():
    endpoint = os.environ.get("DOCKER_HOST") or run(
        ["docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}"])
    if endpoint not in ("unix:///var/run/docker.sock", "unix:///run/docker.sock"):
        raise ValueError("当前 Docker 连接指向其他端点，请切换到本机系统 Docker 后修改配置")
    pid = int(run(["systemctl", "show", "docker", "--property=MainPID", "--value"]))
    if pid <= 1:
        raise ValueError("系统 Docker 服务未运行，无法确认配置位置")
    args = Path(f"/proc/{pid}/cmdline").read_bytes().decode().rstrip("\0").split("\0")
    executable = str(Path(f"/proc/{pid}/exe").resolve(strict=True))
    path = "/etc/docker/daemon.json"
    flags = []
    index = 1
    while index < len(args):
        flag = args[index]
        if flag == "--config-file":
            index += 1
            path = args[index]
        elif flag.startswith("--config-file="):
            path = flag.split("=", 1)[1]
        else:
            flags.append(flag)
        index += 1
    config = Path(path)
    if not config.is_absolute():
        config = Path(f"/proc/{pid}/cwd").resolve(strict=True) / config
    if config.is_symlink():
        raise ValueError("Docker 配置文件是符号链接，请使用常规配置文件")
    return config, [executable] + flags


def content(path):
    if not path.exists():
        return None
    if not path.is_file():
        raise ValueError("Docker 配置路径不是常规文件")
    if path.stat().st_size > MAX_BYTES:
        raise ValueError("Docker 配置超过 64 KB")
    return path.read_bytes()


def revision(data):
    return hashlib.sha256(data if data is not None else b"opsmind:missing").hexdigest()


def parse(data):
    value = json.loads(data)
    if not isinstance(value, dict):
        raise ValueError("Docker 配置必须是 JSON 对象")
    return value


def pending_path(path):
    return path.with_name("." + path.name + ".opsmind-pending")


def read_pending(path):
    state = pending_path(path)
    if not state.exists():
        return None
    if state.is_symlink():
        raise ValueError("待应用记录路径异常")
    result = json.loads(state.read_text(encoding="utf-8"))
    backup = result.get("backup", "")
    if backup and (Path(backup).name != backup or not backup.startswith(path.name + ".opsmind-backup-")):
        raise ValueError("备份记录无效")
    return result


def replace(path, data, source=None):
    descriptor, temporary = tempfile.mkstemp(prefix=".opsmind-", dir=path.parent)
    try:
        with os.fdopen(descriptor, "wb") as target:
            target.write(data)
            target.flush()
            os.fsync(target.fileno())
        if source is not None:
            shutil.copystat(source, temporary)
            stat = source.stat()
            os.chown(temporary, stat.st_uid, stat.st_gid)
        os.replace(temporary, path)
    finally:
        if os.path.exists(temporary):
            os.unlink(temporary)


@contextmanager
def lock(path):
    import fcntl
    path.parent.mkdir(parents=True, exist_ok=True)
    descriptor = os.open(path.with_name("." + path.name + ".opsmind-lock"),
                         os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    try:
        fcntl.flock(descriptor, fcntl.LOCK_EX)
        yield
    finally:
        os.close(descriptor)


def view(path):
    data = content(path)
    text = data.decode("utf-8") if data is not None else "{}"
    parse(text)
    state = read_pending(path)
    awaiting = state is not None and state.get("revision") == revision(data)
    parent = path.parent
    while not parent.exists():
        parent = parent.parent
    writable = os.access(parent, os.W_OK) and (not path.exists() or os.access(path, os.W_OK))
    return {"path": str(path), "content": text, "revision": revision(data), "writable": writable,
            "pendingRestart": awaiting,
            "backupPath": str(path.parent / state["backup"]) if awaiting and state.get("backup") else ""}


def validate(path, args):
    run(args + ["--validate", "--config-file", str(path)])


def save(path, args, payload):
    text = payload.get("content", "")
    data = text.encode("utf-8")
    if len(data) > MAX_BYTES:
        raise ValueError("Docker 配置超过 64 KB")
    proposed = parse(text)
    with lock(path):
        old = content(path)
        if revision(old) != payload.get("revision"):
            raise ValueError("Docker 配置已被其他操作修改，请重新读取后再保存")
        previous = parse(old) if old else {}
        editable = {"registry-mirrors", "log-driver", "log-opts", "default-address-pools", "debug",
                    "live-restore", "max-concurrent-downloads", "max-concurrent-uploads", "dns"}
        for key in (previous.keys() | proposed.keys()) - editable:
            if key not in previous or key not in proposed or previous[key] != proposed[key]:
                raise ValueError("该配置项须由主机管理员在本机维护，请保留其原值")
        descriptor, temporary = tempfile.mkstemp(prefix=".opsmind-validate-", suffix=".json", dir=path.parent)
        try:
            with os.fdopen(descriptor, "wb") as target:
                target.write(data)
            validate(Path(temporary), args)
        finally:
            os.unlink(temporary)
        if revision(content(path)) != revision(old):
            raise ValueError("校验期间 Docker 配置被其他操作修改，请重新读取")
        if old == data:
            return view(path)
        previous_state = read_pending(path)
        state = previous_state if previous_state and previous_state.get("revision") == revision(old) else None
        if state is None:
            backup_name = ""
            if old is not None:
                descriptor, backup_name = tempfile.mkstemp(prefix=path.name + ".opsmind-backup-", dir=path.parent)
                os.close(descriptor)
                shutil.copy2(path, backup_name)
                os.chmod(backup_name, 0o600)
                backup_name = Path(backup_name).name
            state = {"backup": backup_name, "existed": old is not None}
        state = {**state, "revision": revision(data)}
        state_file = pending_path(path)
        replace(state_file, json.dumps(state).encode())
        try:
            replace(path, data, path if old is not None else None)
        except Exception:
            if previous_state is None:
                state_file.unlink()
            else:
                replace(state_file, json.dumps(previous_state).encode())
            raise
        return view(path)


def restart(path, args, payload):
    with lock(path):
        if revision(content(path)) != payload.get("revision"):
            raise ValueError("Docker 配置已变化，请重新读取后再应用")
        state = read_pending(path)
        if state is None or state.get("revision") != payload.get("revision"):
            raise ValueError("没有可应用的配置，请先保存")
        validate(path, args)
        try:
            run(["systemctl", "restart", "docker"], timeout=60)
            run(["docker", "info", "--format", "{{.ServerVersion}}"], timeout=20)
            if revision(content(path)) != payload.get("revision"):
                raise ValueError("重启期间配置发生变化")
        except Exception as error:
            if revision(content(path)) != payload.get("revision"):
                backup_note = ("；备份位于 " + str(path.parent / state["backup"])) if state["backup"] else "；保存前配置文件不存在"
                raise ValueError("应用期间检测到新的配置修改，请检查服务状态并重新读取配置" + backup_note) from error
            if state["existed"]:
                backup = path.parent / state["backup"]
                if backup.is_symlink() or not backup.is_file():
                    raise ValueError("Docker 重启失败，备份不可用，请检查 " + str(path)) from error
                replace(path, backup.read_bytes(), path)
            else:
                path.unlink()
            pending_path(path).unlink()
            try:
                run(["systemctl", "restart", "docker"], timeout=60)
                run(["docker", "info", "--format", "{{.ServerVersion}}"], timeout=20)
            except Exception as recovery:
                raise ValueError("Docker 应用失败，原配置已恢复，服务恢复失败：" + str(recovery)) from error
            raise ValueError("Docker 应用失败，已恢复原配置和服务：" + str(error)) from error
        pending_path(path).unlink()
        return view(path)


def execute(action, payload):
    path, args = daemon()
    if action == "read":
        return view(path)
    if action == "save":
        return save(path, args, payload)
    if action == "restart":
        return restart(path, args, payload)
    raise ValueError("不支持的 Docker 配置操作")


if __name__ == "__main__":
    failed = False
    try:
        request = json.loads(base64.b64decode(sys.argv[1]))
        result = execute(request["action"], request.get("payload", {}))
    except Exception as error:
        failed = True
        result = {"error": str(error)}
        print("Docker 配置操作失败：" + str(error), file=sys.stderr)
    print(json.dumps(result, ensure_ascii=False))
    sys.exit(1 if failed else 0)
