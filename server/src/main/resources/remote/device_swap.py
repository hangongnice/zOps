"""只管理 OpsMind 创建的 Swap 文件；系统已有交换分区和文件仅展示。"""
import fcntl
import json
import os
from pathlib import Path
import stat
import subprocess
import sys
import tempfile

ROOT = Path("/var/lib/opsmind")
SWAP = ROOT / "swapfile"
MARKER = ROOT / "swapfile.managed.json"
FSTAB = Path("/etc/fstab")
SWAPS = Path("/proc/swaps")
MEMINFO = Path("/proc/meminfo")
TAG = "# opsmind-managed-swap"
MB = 1024 * 1024


def command(*args):
    result = subprocess.run(args, capture_output=True, text=True, timeout=120)
    if result.returncode:
        raise RuntimeError((result.stderr or result.stdout or "命令执行失败").strip())


def owned():
    if ROOT.resolve() != ROOT or not SWAP.exists() or SWAP.is_symlink() or MARKER.is_symlink():
        return False
    try:
        actual = SWAP.stat()
        marker = json.loads(MARKER.read_text())
        return stat.S_ISREG(actual.st_mode) and marker == [actual.st_dev, actual.st_ino]
    except (OSError, ValueError):
        return False


def info():
    memory = dict(line.split(":", 1) for line in MEMINFO.read_text().splitlines())
    total = int(memory["SwapTotal"].split()[0]) * 1024
    free = int(memory["SwapFree"].split()[0]) * 1024
    entries = []
    for line in SWAPS.read_text().splitlines()[1:]:
        parts = line.split()
        if len(parts) >= 5:
            entries.append(dict(path=parts[0], type=parts[1], sizeBytes=int(parts[2]) * 1024,
                                usedBytes=int(parts[3]) * 1024, managed=parts[0] == str(SWAP) and owned()))
    filesystem = os.statvfs(ROOT if ROOT.exists() else ROOT.parent)
    return dict(totalBytes=total, usedBytes=total-free, freeBytes=free,
                availableBytes=filesystem.f_bavail * filesystem.f_frsize,
                managedPath=str(SWAP), managedSizeMb=SWAP.stat().st_size // MB if owned() else 0,
                items=entries)


def write_fstab(text):
    if FSTAB.is_symlink() or not stat.S_ISREG(FSTAB.stat().st_mode):
        raise RuntimeError("/etc/fstab 不是普通文件，拒绝修改")
    existing = FSTAB.stat()
    fd, name = tempfile.mkstemp(prefix=".opsmind-fstab-", dir=FSTAB.parent)
    try:
        with os.fdopen(fd, "w") as stream:
            os.fchmod(stream.fileno(), stat.S_IMODE(existing.st_mode))
            os.fchown(stream.fileno(), existing.st_uid, existing.st_gid)
            stream.write(text)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(name, FSTAB)
    finally:
        Path(name).unlink(missing_ok=True)


def ensure_root():
    if ROOT.resolve() != ROOT or ROOT.is_symlink():
        raise RuntimeError("平台 Swap 目录含符号链接，拒绝修改")
    ROOT.mkdir(mode=0o700, parents=False, exist_ok=True)
    if ROOT.stat().st_uid != os.geteuid() or ROOT.stat().st_mode & 0o022 or MARKER.is_symlink():
        raise RuntimeError("平台 Swap 目录权限或标记文件不安全，拒绝修改")


def update(size_mb):
    if size_mb != 0 and not 64 <= size_mb <= 32768:
        raise ValueError("Swap 大小须为 64~32768 MB，填 0 关闭平台 Swap")
    ensure_root()
    if FSTAB.is_symlink() or not stat.S_ISREG(FSTAB.stat().st_mode):
        raise RuntimeError("/etc/fstab 不是普通文件，拒绝修改")
    if (SWAP.exists() or SWAP.is_symlink()) and not owned():
        raise RuntimeError("同名 Swap 文件不属于平台，拒绝覆盖")
    original = FSTAB.read_text()
    lines = original.splitlines(keepends=True)
    retained_lines = []
    for line in lines:
        fields = line.split()
        if fields and fields[0] == str(SWAP):
            if TAG not in line:
                raise RuntimeError("fstab 中存在非平台管理的同名 Swap，拒绝修改")
        else:
            retained_lines.append(line)
    retained = "".join(retained_lines)
    state = info()
    active = next((item for item in state["items"] if item["path"] == str(SWAP)), None)
    if active:
        memory = dict(line.split(":", 1) for line in MEMINFO.read_text().splitlines())
        available = int(memory.get("MemAvailable", "0 kB").split()[0]) * 1024
        if active["usedBytes"] > available * 0.8:
            raise RuntimeError("可用内存不足以停用当前平台 Swap，请先降低内存占用")
    if size_mb == 0:
        if active:
            command("swapoff", str(SWAP))
        try:
            write_fstab(retained)
        except Exception:
            if active:
                command("swapon", str(SWAP))
            raise
        SWAP.unlink(missing_ok=True)
        MARKER.unlink(missing_ok=True)
        return
    if size_mb * MB + 64 * MB > state["availableBytes"]:
        raise RuntimeError("磁盘可用空间不足，需为新 Swap 文件额外预留 64 MB")
    fd, name = tempfile.mkstemp(prefix=".swap-", dir=ROOT)
    os.close(fd)
    temporary = Path(name)
    backup = ROOT / ".swap-previous"
    if backup.exists() or backup.is_symlink():
        temporary.unlink()
        raise RuntimeError("上次 Swap 变更留有备份，请先检查 /var/lib/opsmind/.swap-previous")
    prior_marker = MARKER.read_bytes() if MARKER.exists() else None
    replaced = False
    enabled = False
    old_disabled = False
    try:
        command("fallocate", "-l", str(size_mb * MB), str(temporary))
        command("mkswap", str(temporary))
        if active:
            command("swapoff", str(SWAP))
            old_disabled = True
        if SWAP.exists():
            os.replace(SWAP, backup)
        os.replace(temporary, SWAP)
        replaced = True
        command("swapon", str(SWAP))
        enabled = True
        write_fstab(retained.rstrip("\n") + "\n" + str(SWAP) + " none swap sw 0 0 " + TAG + "\n")
        current = SWAP.stat()
        MARKER.write_text(json.dumps([current.st_dev, current.st_ino]))
        os.chmod(MARKER, 0o600)
    except Exception:
        if not replaced and not old_disabled and not backup.exists():
            raise
        if enabled:
            # 无法停用新 Swap 时保留文件，不能删除仍在使用的交换文件。
            command("swapoff", str(SWAP))
        if replaced:
            SWAP.unlink(missing_ok=True)
        if backup.exists():
            os.replace(backup, SWAP)
        if prior_marker is not None:
            MARKER.write_bytes(prior_marker)
        else:
            MARKER.unlink(missing_ok=True)
        if active and old_disabled:
            command("swapon", str(SWAP))
        if FSTAB.read_text() != original:
            write_fstab(original)
        raise
    finally:
        temporary.unlink(missing_ok=True)
    backup.unlink(missing_ok=True)


if __name__ == "__main__":
    try:
        if sys.argv[1] == "info":
            print(json.dumps(info(), ensure_ascii=False))
        elif sys.argv[1] == "set":
            ensure_root()
            descriptor = os.open(ROOT / ".swap.lock", os.O_CREAT | os.O_WRONLY | os.O_NOFOLLOW, 0o600)
            with os.fdopen(descriptor, "a") as lock:
                fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                update(int(sys.argv[2]))
            print("Swap 配置已更新")
        else:
            raise ValueError("未知 Swap 操作")
    except (OSError, RuntimeError, ValueError, subprocess.TimeoutExpired) as error:
        sys.exit("Swap 操作失败：" + str(error))
