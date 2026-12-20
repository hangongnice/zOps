"""Restricted remote file operations. Invoked with fixed code and quoted arguments over SSH.

Requires Python 3 on a POSIX host. All path traversal uses directory descriptors and
O_NOFOLLOW; regular files with multiple hard links are rejected. Archives never
follow links, never overwrite files while extracting, and have bounded expansion.
"""
import fnmatch
import os
import secrets
import stat
import struct
import sys
import tarfile
import zipfile
import ctypes
import errno

MAX_TRANSFER = 10 * 1024 * 1024 * 1024
MAX_ARCHIVE_BYTES = 256 * 1024 * 1024
MAX_ARCHIVE_ITEMS = 10000
TRASH_DIR = "/var/tmp/.aiops-trash"
NOFOLLOW = getattr(os, "O_NOFOLLOW", 0)
DIRECTORY = getattr(os, "O_DIRECTORY", 0)

READ_DENY = ("/etc/shadow", "/etc/gshadow", "/etc/sudoers", "/etc/ssh",
             "/etc/my.cnf", "/etc/mysql", "/etc/postgresql", "/etc/redis.conf",
             "/root/.ssh", "/root/.aws", "/root/.netrc", "/root/.npmrc", "/root/.pypirc",
             "/root/.git-credentials", "/root/.docker/config.json",
             "/home/*/.ssh", "/home/*/.aws", "/home/*/.netrc", "/home/*/.npmrc",
             "/home/*/.pypirc", "/home/*/.git-credentials", "/home/*/.docker/config.json",
             "/var/lib/mysql", "/var/lib/postgresql", "/root/.kube", "/home/*/.kube", "/proc", "/sys", "/dev")
WRITE_DENY = ("/etc", "/boot", "/bin", "/sbin", "/lib", "/lib64", "/usr/bin",
              "/usr/sbin", "/usr/lib", "/usr/lib64", "/usr/local/bin", "/usr/local/sbin",
              "/usr/local/lib", "/root/.ssh", "/home/*/.ssh", "/var/lib/mysql", "/var/lib/postgresql", "/root/.kube", "/home/*/.kube", "/proc", "/sys", "/dev")


WRITE_DENY += ("/var/spool/cron", "/var/spool/at") + tuple(
    base + "/" + name for base in ("/root", "/home/*")
    for name in (".bashrc", ".bash_profile", ".profile", ".zshrc"))


def parts(path):
    if not path.startswith("/") or "\0" in path:
        raise ValueError("必须使用绝对路径")
    result = [x for x in path.split("/") if x and x != "."]
    if any(x == ".." for x in result):
        raise ValueError("路径不能包含 ..")
    return result


def protected(path, deny):
    segments = parts(path)
    for rule in deny:
        pattern = parts(rule)
        if len(segments) >= len(pattern) and all(
            fnmatch.fnmatchcase(a, b) for a, b in zip(segments, pattern)
        ):
            return True
    return False


def check(path, write=False):
    p = "/" + "/".join(parts(path))
    if p == TRASH_DIR or p.startswith(TRASH_DIR + "/"):
        raise ValueError("内部回收站只能通过专用接口操作")
    if protected(p, WRITE_DENY if write else READ_DENY):
        raise ValueError("路径受保护：" + p)
    return p


def directory(path):
    fd = os.open("/", os.O_RDONLY | DIRECTORY)
    try:
        for name in parts(path):
            next_fd = os.open(name, os.O_RDONLY | DIRECTORY | NOFOLLOW, dir_fd=fd)
            os.close(fd)
            fd = next_fd
        return fd
    except BaseException:
        os.close(fd)
        raise


def parent(path):
    names = parts(path)
    if not names:
        raise ValueError("不能操作根目录")
    return directory("/" + "/".join(names[:-1])), names[-1]


def regular_file(path, flags, create=False, exclusive=False):
    pfd, name = parent(path)
    try:
        options = flags | NOFOLLOW | os.O_NONBLOCK | (os.O_CREAT if create else 0) | (os.O_EXCL if exclusive else 0)
        fd = os.open(name, options, 0o600, dir_fd=pfd)
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
            os.close(fd)
            raise ValueError("只允许操作无硬链接的普通文件")
        return fd
    finally:
        os.close(pfd)


def mkdirs(path):
    """逐层创建并持有目录句柄，不跟随链接；调用方先校验最终目标。"""
    fd = os.open("/", os.O_RDONLY | DIRECTORY)
    try:
        for name in parts(path):
            try:
                os.mkdir(name, 0o700, dir_fd=fd)
            except FileExistsError:
                pass
            next_fd = os.open(name, os.O_RDONLY | DIRECTORY | NOFOLLOW, dir_fd=fd)
            os.close(fd)
            fd = next_fd
        return fd
    except BaseException:
        os.close(fd)
        raise


def rename_exclusive(source_fd, source, target_fd, target):
    """原子不覆盖移动；不支持时保留原件，禁止危险的先判断再覆盖。"""
    rename = getattr(ctypes.CDLL(None, use_errno=True), "renameat2", None)
    if rename is None:
        raise ValueError("主机缺少安全的不覆盖移动能力")
    rename.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint]
    rename.restype = ctypes.c_int
    if rename(source_fd, os.fsencode(source), target_fd, os.fsencode(target), 1) != 0:
        error = ctypes.get_errno()
        if error == errno.EXDEV:
            raise ValueError("跨文件系统安全还原暂不支持，原件已保留")
        raise OSError(error, os.strerror(error))


def trash_token(token):
    if not token or token in (".", "..") or any(c in token for c in ("/", "\\", "\0")):
        raise ValueError("回收站标识不合法")
    return token


def read_origin(fd, token):
    meta = os.open(trash_token(token) + ".origin", os.O_RDONLY | NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
    with os.fdopen(meta, "rb") as source:
        info = os.fstat(source.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_nlink != 1:
            raise ValueError("原路径记录不是独立普通文件")
        raw = source.read(4097)
    if not raw or len(raw) > 4096:
        raise ValueError("原路径记录为空或过长")
    return raw.decode("utf-8")


def trash_origin(token):
    fd = directory(TRASH_DIR)
    try:
        print(read_origin(fd, token), end="")
    finally:
        os.close(fd)


def trash_restore(token, expected):
    token = trash_token(token)
    expected = check(expected, True)
    fd = directory(TRASH_DIR)
    destination_fd = None
    try:
        if read_origin(fd, token) != expected:
            raise ValueError("原路径记录已变化，请刷新回收站")
        info = os.stat(token, dir_fd=fd, follow_symlinks=False)
        if stat.S_ISLNK(info.st_mode) or not (stat.S_ISDIR(info.st_mode) or stat.S_ISREG(info.st_mode)):
            raise ValueError("不能还原链接或特殊文件")
        if stat.S_ISREG(info.st_mode) and info.st_nlink != 1:
            raise ValueError("不能还原硬链接")
        destination_fd = mkdirs(expected.rsplit("/", 1)[0] or "/")
        rename_exclusive(fd, token, destination_fd, expected.rsplit("/", 1)[1])
        os.unlink(token + ".origin", dir_fd=fd)
    finally:
        if destination_fd is not None:
            os.close(destination_fd)
        os.close(fd)


def mutable_source(path):
    path = check(path, True)
    segments = parts(check(path))
    for rule in WRITE_DENY + READ_DENY:
        pattern = parts(rule)
        if len(segments) < len(pattern) and all(fnmatch.fnmatchcase(a, b) for a, b in zip(segments, pattern)):
            raise ValueError("不能移动或删除包含受保护路径的目录")
    if TRASH_DIR.startswith(path.rstrip("/") + "/"):
        raise ValueError("不能操作内部回收站的上级目录")
    return path


def trash_put(source, token):
    source, token = mutable_source(source), trash_token(token)
    source_fd, name = parent(source)
    trash_fd = None
    created = False
    try:
        trash_fd = mkdirs(TRASH_DIR)
        info = os.stat(name, dir_fd=source_fd, follow_symlinks=False)
        if stat.S_ISLNK(info.st_mode) or (stat.S_ISREG(info.st_mode) and info.st_nlink != 1):
            raise ValueError("不能回收符号链接或硬链接")
        meta = os.open(token + ".origin", os.O_WRONLY | os.O_CREAT | os.O_EXCL | NOFOLLOW, 0o600, dir_fd=trash_fd)
        created = True
        with os.fdopen(meta, "wb") as out:
            out.write(source.encode("utf-8"))
        rename_exclusive(source_fd, name, trash_fd, token)
        created = False
    finally:
        if created:
            os.unlink(token + ".origin", dir_fd=trash_fd)
        os.close(source_fd)
        if trash_fd is not None:
            os.close(trash_fd)


def trash_purge(token):
    fd = directory(TRASH_DIR)
    try:
        if token:
            token = trash_token(token)
            remove_entry(fd, token)
            try:
                os.unlink(token + ".origin", dir_fd=fd)
            except FileNotFoundError:
                pass
        else:
            with os.scandir(fd) as entries:
                for item in entries:
                    remove_entry(fd, item.name)
    finally:
        os.close(fd)


def move_path(source, target, overwrite):
    source, target = mutable_source(source), check(target, True)
    source_fd, source_name = parent(source)
    target_fd = None
    try:
        if stat.S_ISLNK(os.stat(source_name, dir_fd=source_fd, follow_symlinks=False).st_mode):
            raise ValueError("不能通过链接移动文件")
        target_fd, target_name = parent(target)
        if overwrite:
            os.replace(source_name, target_name, src_dir_fd=source_fd, dst_dir_fd=target_fd)
        else:
            rename_exclusive(source_fd, source_name, target_fd, target_name)
    finally:
        if target_fd is not None:
            os.close(target_fd)
        os.close(source_fd)


def copy_path(source, target, overwrite):
    source, target = check(source), check(target, True)
    source_fd, source_name = parent(source)
    target_fd = None
    try:
        target_fd, target_name = parent(target)
        copy_entry(source_fd, source_name, target_fd, target_name, source, target, overwrite, [0])
    finally:
        if target_fd is not None:
            os.close(target_fd)
        os.close(source_fd)


def copy_entry(source_fd, source_name, target_fd, target_name, source, target, overwrite, count):
    check(source)
    check(target, True)
    count[0] += 1
    if count[0] > MAX_ARCHIVE_ITEMS:
        raise ValueError("复制条目过多")
    fd = os.open(source_name, os.O_RDONLY | NOFOLLOW | os.O_NONBLOCK, dir_fd=source_fd)
    temp = None
    try:
        info = os.fstat(fd)
        if stat.S_ISDIR(info.st_mode):
            os.mkdir(target_name, 0o700, dir_fd=target_fd)
            child_fd = os.open(target_name, os.O_RDONLY | DIRECTORY | NOFOLLOW, dir_fd=target_fd)
            try:
                with os.scandir(fd) as entries:
                    for item in entries:
                        copy_entry(fd, item.name, child_fd, item.name,
                                   source + "/" + item.name, target + "/" + item.name, False, count)
                os.fchmod(child_fd, info.st_mode & 0o777)
                os.utime(child_fd, ns=(info.st_atime_ns, info.st_mtime_ns))
            finally:
                os.close(child_fd)
        elif stat.S_ISREG(info.st_mode) and info.st_nlink == 1:
            temp = ".opsmind-copy-" + secrets.token_hex(16)
            out_fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | NOFOLLOW, 0o600, dir_fd=target_fd)
            with os.fdopen(os.dup(fd), "rb") as src, os.fdopen(out_fd, "wb") as dst:
                transfer(src, dst, MAX_TRANSFER)
                dst.flush()
                os.fchmod(dst.fileno(), info.st_mode & 0o777)
                os.utime(dst.fileno(), ns=(info.st_atime_ns, info.st_mtime_ns))
            if overwrite:
                os.replace(temp, target_name, src_dir_fd=target_fd, dst_dir_fd=target_fd)
            else:
                rename_exclusive(target_fd, temp, target_fd, target_name)
            temp = None
        else:
            raise ValueError("不能复制链接或特殊文件")
    finally:
        os.close(fd)
        if temp is not None:
            os.unlink(temp, dir_fd=target_fd)


def remove_entry(fd, name):
    info = os.stat(name, dir_fd=fd, follow_symlinks=False)
    if stat.S_ISDIR(info.st_mode):
        child = os.open(name, os.O_RDONLY | DIRECTORY | NOFOLLOW, dir_fd=fd)
        try:
            with os.scandir(child) as entries:
                for item in entries:
                    remove_entry(child, item.name)
        finally:
            os.close(child)
        os.rmdir(name, dir_fd=fd)
    else:
        os.unlink(name, dir_fd=fd)


def remove_path(path):
    path = mutable_source(path)
    fd, name = parent(path)
    try:
        remove_entry(fd, name)
    finally:
        os.close(fd)


def transfer(source, destination, limit):
    total = 0
    while True:
        chunk = source.read(65536)
        if not chunk:
            return total
        total += len(chunk)
        if total > limit:
            raise ValueError("文件或解压内容超过大小限制")
        destination.write(chunk)


def upload(path):
    path = check(path, True)
    pfd, name = parent(path)
    temp_name = ".opsmind-upload-" + secrets.token_hex(16)
    created = False
    identity = None
    try:
        fd = os.open(temp_name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | NOFOLLOW,
                     0o600, dir_fd=pfd)
        created = True
        info = os.fstat(fd)
        identity = (info.st_dev, info.st_ino)
        with os.fdopen(fd, "wb", closefd=True) as out:
            transfer(sys.stdin.buffer, out, MAX_TRANSFER)
            out.flush()
            os.fsync(out.fileno())
        try:
            # Atomic create: an existing file, symlink or directory is never overwritten.
            os.link(temp_name, name, src_dir_fd=pfd, dst_dir_fd=pfd, follow_symlinks=False)
        except FileExistsError:
            raise ValueError("目标文件已存在，上传不会覆盖已有文件")
    finally:
        if created:
            try:
                current = os.stat(temp_name, dir_fd=pfd, follow_symlinks=False)
                if (current.st_dev, current.st_ino) == identity:
                    os.unlink(temp_name, dir_fd=pfd)
            except FileNotFoundError:
                pass
        os.close(pfd)


def download(path):
    path = check(path)
    fd = regular_file(path, os.O_RDONLY)
    with os.fdopen(fd, "rb", closefd=True) as source:
        if os.fstat(source.fileno()).st_size > MAX_TRANSFER:
            raise ValueError("文件超过 10GB 下载上限")
        transfer(source, sys.stdout.buffer, MAX_TRANSFER)


def walk(path, count):
    path = check(path)
    pfd, name = parent(path)
    try:
        fd = os.open(name, os.O_RDONLY | NOFOLLOW | os.O_NONBLOCK, dir_fd=pfd)
    finally:
        os.close(pfd)
    try:
        info = os.fstat(fd)
        count[0] += 1
        if count[0] > MAX_ARCHIVE_ITEMS:
            raise ValueError("压缩条目过多")
        if stat.S_ISDIR(info.st_mode):
            yield path, fd, info
            with os.scandir(fd) as entries:
                for entry in entries:
                    yield from walk(path.rstrip("/") + "/" + entry.name, count)
        elif stat.S_ISREG(info.st_mode) and info.st_nlink == 1:
            count[1] += info.st_size
            if count[1] > MAX_ARCHIVE_BYTES:
                raise ValueError("压缩源超过大小限制")
            yield path, fd, info
        else:
            raise ValueError("压缩源不能包含链接或特殊文件")
    finally:
        os.close(fd)


def compress(fmt, output, sources):
    output = check(output, True)
    base = os.path.commonpath([os.path.dirname(check(source)) for source in sources])
    if any(output == p or output.startswith(p.rstrip("/") + "/") for p in sources):
        raise ValueError("压缩文件不能放在压缩源内")
    pfd, name = parent(output)
    created = False
    created_identity = None
    try:
        fd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | NOFOLLOW, 0o600, dir_fd=pfd)
        created_identity = (os.fstat(fd).st_dev, os.fstat(fd).st_ino)
        created = True
        with os.fdopen(fd, "wb") as dest:
            counter = [0, 0]
            if fmt == "zip":
                with zipfile.ZipFile(dest, "w", zipfile.ZIP_DEFLATED, allowZip64=True) as archive:
                    for source in sources:
                        for path, item_fd, info in walk(source, counter):
                            member = os.path.relpath(path, base) + ("/" if stat.S_ISDIR(info.st_mode) else "")
                            z = zipfile.ZipInfo(member)
                            z.external_attr = (info.st_mode & 0o777) << 16
                            if stat.S_ISDIR(info.st_mode):
                                archive.writestr(z, b"")
                            else:
                                z.compress_type = zipfile.ZIP_DEFLATED
                                with os.fdopen(os.dup(item_fd), "rb") as f, archive.open(z, "w", force_zip64=True) as out:
                                    if transfer(f, out, info.st_size) != info.st_size:
                                        raise ValueError("压缩源在读取时发生变化")
            else:
                with tarfile.open(fileobj=dest, mode="w:gz") as archive:
                    for source in sources:
                        for path, item_fd, info in walk(source, counter):
                            member = tarfile.TarInfo(os.path.relpath(path, base))
                            member.mode = info.st_mode & 0o777
                            member.mtime = int(info.st_mtime)
                            if stat.S_ISDIR(info.st_mode):
                                member.type = tarfile.DIRTYPE
                                archive.addfile(member)
                            else:
                                member.size = info.st_size
                                with os.fdopen(os.dup(item_fd), "rb") as f:
                                    archive.addfile(member, f)
        created = False
    finally:
        if created:
            try:
                current = os.stat(name, dir_fd=pfd, follow_symlinks=False)
                if (current.st_dev, current.st_ino) == created_identity:
                    os.unlink(name, dir_fd=pfd)
            except OSError:
                pass
        os.close(pfd)


def entry_parts(name):
    if not name or name.startswith("/") or "\\" in name or "\0" in name:
        raise ValueError("压缩包包含不安全路径")
    names = [n for n in name.split("/") if n and n != "."]
    if not names or any(n == ".." for n in names):
        raise ValueError("压缩包包含不安全路径")
    return names


def extract_file(root_fd, target, name, source, size, mode, counter, is_dir=False):
    names = entry_parts(name)
    check(target.rstrip("/") + "/" + "/".join(names), True)
    if size < 0:
        raise ValueError("压缩包包含无效大小")
    counter[0] += 1
    counter[1] += size
    if counter[0] > MAX_ARCHIVE_ITEMS or counter[1] > MAX_ARCHIVE_BYTES:
        raise ValueError("压缩包展开后超过限制")
    fd = os.dup(root_fd)
    try:
        dirs = names if is_dir else names[:-1]
        for part in dirs:
            try:
                os.mkdir(part, 0o700, dir_fd=fd)
            except FileExistsError:
                pass
            next_fd = os.open(part, os.O_RDONLY | DIRECTORY | NOFOLLOW, dir_fd=fd)
            os.close(fd)
            fd = next_fd
        if not is_dir:
            out_fd = os.open(names[-1], os.O_WRONLY | os.O_CREAT | os.O_EXCL | NOFOLLOW,
                             0o600, dir_fd=fd)
            with os.fdopen(out_fd, "wb") as out:
                if transfer(source, out, min(size, MAX_ARCHIVE_BYTES)) != size:
                    raise ValueError("压缩包文件内容不完整")
                os.fchmod(out.fileno(), mode & 0o777)
    finally:
        os.close(fd)


def extract(archive_path, target):
    archive_path = check(archive_path)
    target = check(target, True)
    if target == "/":
        raise ValueError("不能解压到根目录")
    root_fd = mkdirs(target)
    fd = regular_file(archive_path, os.O_RDONLY)
    try:
        with os.fdopen(fd, "rb") as source:
            if os.fstat(source.fileno()).st_size > MAX_ARCHIVE_BYTES:
                raise ValueError("压缩包超过大小限制")
            counter = [0, 0]
            if archive_path.lower().endswith(".zip"):
                # Reject oversized central directories before zipfile allocates their entries.
                source.seek(0, os.SEEK_END)
                length = source.tell()
                source.seek(max(0, length - 65557))
                tail = source.read()
                marker = tail.rfind(b"PK\x05\x06")
                if marker < 0 or len(tail) - marker < 22:
                    raise ValueError("压缩包格式不正确")
                entries = struct.unpack_from("<H", tail, marker + 10)[0]
                if entries == 0xFFFF or entries > MAX_ARCHIVE_ITEMS:
                    raise ValueError("压缩包条目过多或使用不支持的 ZIP64 目录")
                source.seek(0)
                with zipfile.ZipFile(source) as archive:
                    for item in archive.infolist():
                        mode = (item.external_attr >> 16) & 0xFFFF
                        if stat.S_ISLNK(mode) or (stat.S_IFMT(mode) not in (0, stat.S_IFREG, stat.S_IFDIR)):
                            raise ValueError("压缩包不能包含链接或特殊文件")
                        if item.is_dir():
                            extract_file(root_fd, target, item.filename, None, 0, mode, counter, True)
                        else:
                            with archive.open(item) as member:
                                extract_file(root_fd, target, item.filename, member, item.file_size,
                                             mode or 0o600, counter)
            else:
                with tarfile.open(fileobj=source, mode="r|*") as archive:
                    for item in archive:
                        if item.isdir():
                            extract_file(root_fd, target, item.name, None, 0, item.mode, counter, True)
                        elif item.isfile():
                            with archive.extractfile(item) as member:
                                extract_file(root_fd, target, item.name, member, item.size, item.mode, counter)
                        else:
                            raise ValueError("压缩包不能包含链接或特殊文件")
    finally:
        os.close(root_fd)



def main():
    if not NOFOLLOW or not DIRECTORY or os.open not in os.supports_dir_fd:
        raise SystemExit("当前主机不支持安全文件操作")
    action = sys.argv[1]
    if action == "upload":
        upload(sys.argv[2])
    elif action == "download":
        download(sys.argv[2])
    elif action == "compress":
        compress(sys.argv[2], sys.argv[3], sys.argv[4:])
    elif action == "extract":
        extract(sys.argv[2], sys.argv[3])
    elif action == "trash-origin":
        trash_origin(sys.argv[2])
    elif action == "trash-restore":
        trash_restore(sys.argv[2], sys.argv[3])
    elif action == "trash-put":
        trash_put(sys.argv[2], sys.argv[3])
    elif action == "trash-purge":
        trash_purge(sys.argv[2])
    elif action == "move":
        move_path(sys.argv[2], sys.argv[3], sys.argv[4] == "true")
    elif action == "copy":
        copy_path(sys.argv[2], sys.argv[3], sys.argv[4] == "true")
    elif action == "remove":
        remove_path(sys.argv[2])
    elif action == "mkdir":
        os.close(mkdirs(check(sys.argv[2], True)))
    else:
        raise ValueError("不支持的文件操作")

if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, tarfile.TarError, zipfile.BadZipFile) as exc:
        print("安全文件操作失败：" + str(exc), file=sys.stderr)
        raise SystemExit(1)
