"""Bounded file checkpoints. No shell interpretation or symlink traversal."""
import base64
import hashlib
import io
import json
import os
import stat
import sys
import zipfile

MAX_BYTES = 64 * 1024 * 1024
MAX_ITEMS = 10000
DENIED = ("/proc", "/sys", "/dev", "/run", "/boot", "/var/lib", "/var/log", "/var/cache",
          "/etc/shadow", "/etc/gshadow", "/etc/sudoers", "/root/.ssh", "/home")
ROOTS = ("/", "/etc", "/usr", "/usr/bin", "/usr/sbin", "/bin", "/sbin", "/lib", "/lib64", "/var", "/opt", "/srv", "/root", "/tmp", "/var/tmp")
FLAGS = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW


def path(value):
    if not isinstance(value, str) or not value.startswith("/") or any(ord(c) < 32 for c in value):
        raise ValueError("保护路径必须是绝对路径，不能包含控制字符")
    if ".." in value.split("/"):
        raise ValueError("路径不能包含 ..")
    value = os.path.normpath(value)
    if value in ROOTS or any(value == p or value.startswith(p + "/") for p in DENIED):
        raise ValueError("不能保护系统根目录、数据库目录或敏感路径：" + value)
    return value


def directory(value, create=False):
    fd = os.open("/", FLAGS)
    try:
        for name in value.split("/"):
            if not name:
                continue
            if create:
                try:
                    os.mkdir(name, 0o700, dir_fd=fd)
                except FileExistsError:
                    pass
            child = os.open(name, FLAGS, dir_fd=fd)
            os.close(fd)
            fd = child
        return fd
    except BaseException:
        os.close(fd)
        raise


def parent(value, create=False):
    return directory(os.path.dirname(value), create), os.path.basename(value)


def checked_archive(value):
    if not value.startswith("/var/tmp/zops-checkpoint-") or value.count("/") != 4 or not value.endswith("/files.zip"):
        raise ValueError("非法的临时版本路径")
    return value


def snapshot(roots, archive):
    entries, total = [], 0
    def collect(fd, name, absolute, output):
        nonlocal total
        if len(entries) >= MAX_ITEMS:
            raise ValueError("保护范围超过 10000 个文件，请缩小目录")
        path(absolute)
        info = os.stat(name, dir_fd=fd, follow_symlinks=False)
        item = dict(path=absolute, mode=stat.S_IMODE(info.st_mode), uid=info.st_uid, gid=info.st_gid, mtime=info.st_mtime_ns)
        if stat.S_ISDIR(info.st_mode):
            item['type'] = 'dir'
            entries.append(item)
            child = os.open(name, FLAGS, dir_fd=fd)
            try:
                for part in sorted(os.listdir(child)):
                    collect(child, part, absolute + '/' + part, output)
            finally:
                os.close(child)
        elif stat.S_ISREG(info.st_mode) and info.st_nlink == 1:
            if total + info.st_size > MAX_BYTES:
                raise ValueError("保护文件总大小超过 64 MiB，请排除数据、日志和依赖目录")
            content_fd = os.open(name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK, dir_fd=fd)
            with os.fdopen(content_fd, 'rb') as source:
                before = os.fstat(source.fileno())
                if not stat.S_ISREG(before.st_mode) or before.st_nlink != 1 or before.st_ino != info.st_ino:
                    raise ValueError("文件在备份时发生变化，请重试")
                content = source.read(MAX_BYTES - total + 1)
                after = os.fstat(source.fileno())
            if len(content) != info.st_size or before.st_mtime_ns != after.st_mtime_ns or len(content) + total > MAX_BYTES:
                raise ValueError("文件在备份时发生变化或超过大小限制")
            item.update(type='file', key='data/' + str(len(entries)), size=len(content), sha256=hashlib.sha256(content).hexdigest())
            output.writestr(item['key'], content)
            entries.append(item)
            total += len(content)
        elif stat.S_ISLNK(info.st_mode):
            item.update(type='link', target=os.readlink(name, dir_fd=fd))
            entries.append(item)
        else:
            raise ValueError("不能备份设备、套接字或硬链接文件：" + absolute)

    with zipfile.ZipFile(archive, 'x', compression=zipfile.ZIP_DEFLATED) as output:
        missing = []
        for root in roots:
            try:
                fd, name = parent(root)
            except FileNotFoundError:
                missing.append(root)
                continue
            try:
                try:
                    collect(fd, name, root, output)
                except FileNotFoundError:
                    if any(e['path'] == root for e in entries):
                        raise ValueError("目录在备份时发生变化，请重试")
                    missing.append(root)
            finally:
                os.close(fd)
        manifest = dict(roots=roots, missing=missing, entries=entries)
        raw = json.dumps(manifest, ensure_ascii=False, sort_keys=True).encode()
        output.writestr('manifest.json', raw)
    print(json.dumps(dict(fingerprint=hashlib.sha256(raw).hexdigest(), files=sum(e['type'] == 'file' for e in entries), bytes=total, missing=missing)))


def restore(archive, expected_roots):
    with zipfile.ZipFile(archive) as source:
        if source.getinfo('manifest.json').file_size > 4 * 1024 * 1024:
            raise ValueError('版本清单过大')
        manifest = json.loads(source.read('manifest.json'))
        if manifest['roots'] != expected_roots:
            raise ValueError('版本保护范围不匹配')
        entries = manifest['entries']
        if not entries or len(entries) > MAX_ITEMS:
            raise ValueError('该版本没有可恢复的文件，或文件数超限')
        total, seen = 0, set()
        # Validate every payload and every existing parent before changing any file.
        for item in entries:
            target = path(item['path'])
            if target in seen or not any(target == root or target.startswith(root + '/') for root in expected_roots):
                raise ValueError('版本含有重复或越界路径')
            seen.add(target)
            if item['type'] not in ('dir', 'file', 'link'):
                raise ValueError('版本含有不支持的文件类型')
            if item['type'] == 'file':
                size = source.getinfo(item['key']).file_size
                total += size
                if size != item['size'] or total > MAX_BYTES or hashlib.sha256(source.read(item['key'])).hexdigest() != item['sha256']:
                    raise ValueError('版本文件损坏或超过大小限制')
            try:
                fd, name = parent(target)
            except FileNotFoundError:
                continue
            try:
                try:
                    info = os.stat(name, dir_fd=fd, follow_symlinks=False)
                except FileNotFoundError:
                    continue
                # Refuse type swaps and symlink replacement: review these explicitly on the host.
                expected = {'dir': stat.S_ISDIR, 'file': stat.S_ISREG, 'link': stat.S_ISLNK}[item['type']]
                if not expected(info.st_mode) or (stat.S_ISREG(info.st_mode) and info.st_nlink != 1):
                    raise ValueError('恢复目标的类型已改变：' + target)
            finally:
                os.close(fd)
        for item in entries:
            fd, name = parent(item['path'], create=True)
            try:
                if item['type'] == 'dir':
                    try:
                        os.mkdir(name, 0o700, dir_fd=fd)
                    except FileExistsError:
                        child = os.open(name, FLAGS, dir_fd=fd)
                        os.close(child)
                elif item['type'] == 'file':
                    temp = '.zops-restore-' + os.urandom(12).hex()
                    try:
                        out_fd = os.open(temp, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW, 0o600, dir_fd=fd)
                        with os.fdopen(out_fd, 'wb') as output:
                            output.write(source.read(item['key']))
                            output.flush()
                            os.fsync(output.fileno())
                            if os.geteuid() == 0:
                                os.fchown(output.fileno(), item['uid'], item['gid'])
                            os.fchmod(output.fileno(), item['mode'])
                        os.replace(temp, name, src_dir_fd=fd, dst_dir_fd=fd)
                    finally:
                        try:
                            os.unlink(temp, dir_fd=fd)
                        except FileNotFoundError:
                            pass
                    os.utime(name, ns=(item['mtime'], item['mtime']), dir_fd=fd, follow_symlinks=False)
                else:
                    try:
                        old = os.readlink(name, dir_fd=fd)
                        if old != item['target']:
                            raise ValueError('符号链接已指向其他位置，请先人工核对：' + item['path'])
                    except FileNotFoundError:
                        os.symlink(item['target'], name, dir_fd=fd)
            finally:
                os.close(fd)
        for item in reversed(entries):
            if item['type'] == 'dir':
                fd = directory(item['path'])
                try:
                    if os.geteuid() == 0:
                        os.fchown(fd, item['uid'], item['gid'])
                    os.fchmod(fd, item['mode'])
                    os.utime(fd, ns=(item['mtime'], item['mtime']))
                finally:
                    os.close(fd)
        print(json.dumps(dict(restored=len(entries), bytes=total)))


def main(request):
    action = request['action']
    archive = checked_archive(request['archive'])
    if action == 'prepare':
        os.mkdir(os.path.dirname(archive), 0o700)
        print('ready')
    elif action == 'cleanup':
        try:
            fd, name = parent(archive)
            try:
                try:
                    os.unlink(name, dir_fd=fd)
                except FileNotFoundError:
                    pass
            finally:
                os.close(fd)
            os.rmdir(os.path.dirname(archive))
        except FileNotFoundError:
            pass
        print('cleaned')
    else:
        roots = [path(p) for p in request['roots']]
        if not roots or len(roots) > 8 or len(set(roots)) != len(roots):
            raise ValueError('每台主机需选择 1–8 个不同的保护路径')
        if any(a != b and b.startswith(a + '/') for a in roots for b in roots):
            raise ValueError('保护路径不能相互包含')
        if action == 'snapshot':
            snapshot(roots, archive)
        elif action == 'restore':
            restore(archive, roots)
        else:
            raise ValueError('未知操作')


if __name__ == '__main__':
    try:
        main(json.loads(base64.b64decode(sys.argv[1])))
    except Exception as error:
        print(str(error), file=sys.stderr)
        sys.exit(1)
