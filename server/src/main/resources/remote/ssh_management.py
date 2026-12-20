"""SSH 管理的固定操作：参数来自服务端白名单，不能执行请求提供的命令。"""
import base64
import fcntl
import hashlib
import ipaddress
import json
import os
import pathlib
import pwd
import re
import shutil
import signal
import stat
import subprocess
import sys
import tempfile

CONFIG = pathlib.Path('/etc/ssh/sshd_config')
DROP_DIR = pathlib.Path('/etc/ssh/sshd_config.d')
DROP_IN = DROP_DIR / '00-aiops-managed.conf'
LEGACY = DROP_DIR / 'aiops-managed.conf'
LIMIT = 65536
FIELDS = {'port': 'Port', 'listenaddress': 'ListenAddress', 'permitrootlogin': 'PermitRootLogin',
          'passwordauthentication': 'PasswordAuthentication', 'pubkeyauthentication': 'PubkeyAuthentication',
          'usedns': 'UseDNS'}


def run(args, check=True):
    result = subprocess.run(args, text=True, encoding='utf-8', errors='replace', capture_output=True, timeout=30)
    if check and result.returncode:
        raise ValueError((result.stderr or result.stdout or '命令执行失败').strip()[-2000:])
    return result.stdout.strip()


def read_file(path):
    try:
        fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    except FileNotFoundError:
        return ''
    with os.fdopen(fd, encoding='utf-8') as file:
        if not stat.S_ISREG(os.fstat(file.fileno()).st_mode):
            raise ValueError('只允许访问普通文件')
        content = file.read(LIMIT + 1)
        if len(content.encode('utf-8')) > LIMIT:
            raise ValueError('配置文件超过 64 KB')
        return content


def replace_file(path, content, mode=0o600):
    if path.is_symlink() or path.parent.is_symlink():
        raise ValueError('拒绝写入符号链接')
    fd, name = tempfile.mkstemp(prefix='.aiops-', dir=path.parent)
    try:
        with os.fdopen(fd, 'w', encoding='utf-8') as file:
            os.fchmod(file.fileno(), mode)
            file.write(content)
            file.flush()
            os.fsync(file.fileno())
        os.replace(name, path)
    finally:
        if os.path.exists(name):
            os.unlink(name)


def sshd():
    executable = shutil.which('sshd') or '/usr/sbin/sshd'
    if not os.path.isfile(executable):
        raise ValueError('未安装 OpenSSH 服务')
    return executable


def unit():
    for name in ('ssh.service', 'sshd.service'):
        if run(['systemctl', 'show', name, '--property=LoadState', '--value'], False) == 'loaded':
            return name
    raise ValueError('未找到 systemd 管理的 SSH 服务')


def socket_unit(service):
    name = service.replace('.service', '.socket')
    return name if run(['systemctl', 'show', name, '--property=LoadState', '--value'], False) == 'loaded' else None


def enabled_state(service):
    socket = socket_unit(service)
    if socket and run(['systemctl', 'is-enabled', socket], False) == 'enabled':
        return 'enabled'
    return run(['systemctl', 'is-enabled', service], False)


def config_values():
    rows = []
    for line in run([sshd(), '-T']).splitlines():
        parts = line.split(None, 1)
        if len(parts) == 2:
            rows.append({'key': parts[0], 'value': parts[1]})
    return rows


def setting_lines(key, value):
    if key not in FIELDS or not isinstance(value, str):
        raise ValueError('不支持的 SSH 配置项')
    if key == 'port':
        if not re.fullmatch(r'[0-9]{1,5}', value) or not 1 <= int(value) <= 65535:
            raise ValueError('SSH 端口必须在 1~65535 之间')
        values = [str(int(value))]
    elif key == 'listenaddress':
        values = [part.strip() for part in value.split(',')]
        if not 1 <= len(values) <= 8:
            raise ValueError('监听地址最多 8 个')
        for address in values:
            ipaddress.ip_address(address)
    else:
        allowed = ('yes', 'no', 'prohibit-password', 'forced-commands-only') if key == 'permitrootlogin' else ('yes', 'no')
        if value not in allowed:
            raise ValueError('SSH 配置取值无效')
        values = [value]
    return [FIELDS[key] + ' ' + value for value in values]


def transaction(path, content, validate, expected=None, mode=None):
    """并发保护由调用者持有；校验失败恢复原文件，不自动重载。"""
    if not isinstance(content, str) or len(content.encode('utf-8')) > LIMIT or '\0' in content:
        raise ValueError('配置内容无效或超过 64 KB')
    existed = path.exists()
    previous = read_file(path)
    if expected is not None and hashlib.sha256(previous.encode()).hexdigest() != expected:
        raise ValueError('配置已被其他操作修改，请重新读取后再保存')
    old_mode = stat.S_IMODE(path.stat().st_mode) if existed else 0o600
    if existed:
        replace_file(path.with_name(path.name + '.aiops.bak'), previous, 0o600)
    replace_file(path, content, old_mode if mode is None else mode)
    try:
        validate()
    except Exception:
        if existed:
            replace_file(path, previous, old_mode)
        else:
            path.unlink()
        raise


def save_setting(payload):
    key, value = payload['key'], payload['value']
    updated = setting_lines(key, value)
    main = read_file(CONFIG)
    if not re.search(r'^\s*Include\s+/etc/ssh/sshd_config\.d/\*\.conf(?:\s|$)', main, re.I | re.M):
        raise ValueError('sshd_config 未启用 Include /etc/ssh/sshd_config.d/*.conf')
    if key in ('port', 'listenaddress'):
        socket = socket_unit(unit())
        if socket and run(['systemctl', 'is-active', socket], False) == 'active':
            raise ValueError('目标机使用 SSH socket 激活，端口和监听地址由 socket 单元控制，请先在主机调整该单元')
    if DROP_DIR.is_symlink():
        raise ValueError('配置目录不能是符号链接')
    DROP_DIR.mkdir(mode=0o755, exist_ok=True)
    current = read_file(DROP_IN)
    if current and not current.startswith('# aiops-managed\n'):
        raise ValueError('配置文件不是平台创建的，拒绝覆盖')
    lines = [line for line in current.splitlines() if line and not line.startswith('#')
             and line.split(None, 1)[0].lower() != key]
    content = '# aiops-managed\n' + '\n'.join(lines + updated) + '\n'

    def validate():
        run([sshd(), '-t'])
        effective = [row['value'] for row in config_values() if row['key'] == key]
        if key != 'listenaddress' and set(effective) != {value}:
            raise ValueError('该配置被更早的主配置覆盖，已回滚；请在全部配置中调整 Include 顺序')
        if key == 'listenaddress':
            actual = {item.rsplit(':', 1)[0].strip('[]') for item in effective}
            if set(value.replace(' ', '').split(',')) != actual:
                raise ValueError('监听地址未出现在生效配置中，已回滚')

    transaction(DROP_IN, content, validate)
    return {'saved': True, 'needsReload': True}


def ssh_dir():
    directory = pathlib.Path(pwd.getpwuid(os.geteuid()).pw_dir) / '.ssh'
    if directory.is_symlink():
        raise ValueError('.ssh 目录不能是符号链接')
    return directory


def key_name(name):
    if not isinstance(name, str) or not re.fullmatch(r'[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}', name):
        raise ValueError('密钥名称只能使用字母、数字、点、短横线和下划线')
    return 'aiops-' + name


def keys():
    items = []
    for path in sorted(ssh_dir().glob('*.pub'))[:100]:
        public = read_file(path).strip()
        fingerprint = run(['ssh-keygen', '-lf', str(path)], False)
        if not public or not fingerprint:
            continue
        items.append({'name': path.stem, 'algorithm': public.split()[0], 'fingerprint': fingerprint,
                      'publicKey': public, 'managed': path.stem.startswith('aiops-')})
    return {'user': pwd.getpwuid(os.geteuid()).pw_name, 'items': items}


def sessions():
    items = []
    try:
        legacy = run(['who', '-u'], False)
    except FileNotFoundError:
        legacy = ''
    for line in legacy.splitlines():
        match = re.match(r'^(\S+)\s+(pts/\d+)\s+(\S+)\s+(\S+)\s+\S+\s+(\d+)\s+\(([^)]+)\)', line)
        if not match:
            continue
        user, terminal, date, time, pid, address = match.groups()
        try:
            ticks = process_identity(int(pid))
        except (OSError, ValueError):
            continue
        items.append({'user': user, 'terminal': terminal, 'address': address,
                      'loginTime': date + ' ' + time, 'pid': int(pid), 'identity': ticks})
    return items or logind_ssh_sessions()


def logind_ssh_sessions():
    try:
        rows = run(['loginctl', 'list-sessions', '--no-legend', '--no-pager'], False)
    except FileNotFoundError:
        return []
    items = []
    properties = ['Remote', 'Service', 'TTY', 'Leader', 'Name', 'RemoteHost', 'Timestamp']
    for row in rows.splitlines():
        columns = row.split(None, 1)
        if not columns or not re.fullmatch(r'[a-zA-Z0-9]{1,32}', columns[0]):
            continue
        fields = run(['loginctl', 'show-session', columns[0], '--no-pager',
                      *['--property=' + name for name in properties]], False)
        values = dict(line.split('=', 1) for line in fields.splitlines() if '=' in line)
        terminal, leader = values.get('TTY', ''), values.get('Leader', '')
        if values.get('Remote') != 'yes' or values.get('Service') != 'sshd':
            continue
        if not re.fullmatch(r'[0-9]{1,7}', leader):
            continue
        if terminal and not re.fullmatch(r'pts/[0-9]+', terminal):
            continue
        pid = int(leader)
        try:
            ticks = process_identity(pid)
        except (OSError, ValueError):
            continue
        user = values.get('Name', '')
        if not terminal:
            child = ssh_child_pty(pid, user)
            if child is None:
                continue
            pid, terminal, ticks = child
        items.append({'user': user, 'terminal': terminal,
                      'address': values.get('RemoteHost', ''), 'loginTime': values.get('Timestamp', ''),
                      'pid': pid, 'identity': ticks})
    return items


def ssh_child_pty(leader, user):
    if not user:
        return None
    try:
        children = pathlib.Path(f'/proc/{leader}/task/{leader}/children').read_text().split()
    except OSError:
        return None
    matches = []
    title_pattern = re.compile(r'(?:sshd|sshd-session): ' + re.escape(user) + r'@(pts/[0-9]+)')
    for child in children:
        if not re.fullmatch(r'[0-9]{1,7}', child):
            continue
        pid = int(child)
        try:
            if not os.path.samefile(f'/proc/{leader}/exe', f'/proc/{pid}/exe'):
                continue
            ticks = process_identity(pid)
            raw = pathlib.Path(f'/proc/{pid}/cmdline').read_bytes().split(b'\0', 1)[0]
        except (OSError, ValueError):
            continue
        title = title_pattern.fullmatch(raw.decode('utf-8', 'replace').strip())
        if title:
            matches.append((pid, title.group(1), ticks))
    return matches[0] if len(matches) == 1 else None


def process_identity(pid):
    if pid <= 1:
        raise ValueError('进程号无效')
    command = pathlib.Path('/proc/' + str(pid) + '/comm').read_text().strip()
    if not command.startswith('sshd'):
        raise ValueError('该进程不是 SSH 会话')
    fields = pathlib.Path('/proc/' + str(pid) + '/stat').read_text().rsplit(')', 1)[1].split()
    return fields[19]


def dispatch(action, payload):
    if action == 'state':
        service = unit()
        return {'active': run(['systemctl', 'is-active', service], False),
                'enabled': enabled_state(service),
                'config': config_values(), 'user': pwd.getpwuid(os.geteuid()).pw_name}
    if action == 'service':
        operation = payload['operation']
        if operation not in ('start', 'stop', 'restart', 'enable', 'disable', 'reload'):
            raise ValueError('服务操作无效')
        service = unit()
        socket = socket_unit(service)
        if operation in ('enable', 'disable'):
            target = socket if socket and run(['systemctl', 'is-active', socket], False) == 'active' else service
            targets = [service, socket] if operation == 'disable' and socket else [target]
            run(['systemctl', operation] + targets)
            if (enabled_state(service) == 'enabled') != (operation == 'enable'):
                raise ValueError('SSH 开机自启未达到所选状态，请检查服务与 socket 单元')
            return {'scheduled': False}
        if operation in ('start', 'restart', 'reload'):
            run([sshd(), '-t'])
        if operation in ('stop', 'restart'):
            # 延迟执行，让提交结果先经当前 SSH 通道返回；不能把“已提交”冒充完成。
            args = ['systemd-run', '--quiet', '--collect', '--on-active=3s', 'systemctl', operation, service]
            if operation == 'stop' and socket and run(['systemctl', 'is-active', socket], False) == 'active':
                args.append(socket)
            run(args)
            return {'scheduled': True}
        run(['systemctl', operation, service])
        return {'scheduled': False}
    if action == 'setting':
        return save_setting(payload)
    if action == 'config':
        content = read_file(CONFIG)
        return {'content': content, 'revision': hashlib.sha256(content.encode()).hexdigest()}
    if action == 'save-config':
        transaction(CONFIG, payload['content'], lambda: run([sshd(), '-t']), payload['revision'])
        return {'saved': True, 'needsReload': True}
    if action == 'keys':
        return keys()
    if action == 'create-key':
        name = key_name(payload['name'])
        algorithm = payload['algorithm']
        if algorithm not in ('ed25519', 'rsa'):
            raise ValueError('只支持 ed25519 / RSA')
        directory = ssh_dir()
        directory.mkdir(mode=0o700, exist_ok=True)
        target = directory / name
        if target.exists() or target.is_symlink() or target.with_suffix(target.suffix + '.pub').exists():
            raise ValueError('同名密钥已存在')
        # 在私有临时目录生成后，用硬链接原子发布，拒绝覆盖并发创建的文件。
        with tempfile.TemporaryDirectory(dir=directory) as temporary:
            private = pathlib.Path(temporary) / name
            args = ['ssh-keygen', '-q', '-t', algorithm, '-N', payload.get('passphrase', ''), '-C', 'aiops-managed', '-f', str(private)]
            if algorithm == 'rsa':
                args += ['-b', '4096']
            run(args)
            os.link(private, target)
            try:
                os.link(str(private) + '.pub', str(target) + '.pub')
            except Exception:
                target.unlink()
                raise
        return keys()
    if action in ('delete-key', 'private-key'):
        name = key_name(payload['name'])
        target = ssh_dir() / name
        if action == 'private-key':
            content = read_file(target)
            if not content:
                raise ValueError('密钥文件不存在或为空')
            return {'content': content}
        for path in (target, pathlib.Path(str(target) + '.pub')):
            if path.is_symlink():
                raise ValueError('密钥不能是符号链接')
        for path in (target, pathlib.Path(str(target) + '.pub')):
            path.unlink(missing_ok=True)
        return keys()
    if action == 'authorized-keys':
        content = read_file(ssh_dir() / 'authorized_keys')
        return {'content': content, 'revision': hashlib.sha256(content.encode()).hexdigest(),
                'user': pwd.getpwuid(os.geteuid()).pw_name}
    if action == 'save-authorized-keys':
        directory = ssh_dir()
        directory.mkdir(mode=0o700, exist_ok=True)
        def validate_keys():
            for line in payload['content'].splitlines():
                if line.strip() and not line.lstrip().startswith('#'):
                    with tempfile.TemporaryDirectory() as directory:
                        file = pathlib.Path(directory) / 'key.pub'
                        file.write_text(line + '\n', encoding='utf-8')
                        run(['ssh-keygen', '-lf', str(file)])
        transaction(directory / 'authorized_keys', payload['content'], validate_keys, payload['revision'], 0o600)
        return {'saved': True}
    if action == 'sessions':
        return {'items': sessions()}
    if action == 'disconnect':
        pid = int(payload['pid'])
        if not any(item['pid'] == pid and item['identity'] == payload['identity'] for item in sessions()):
            raise ValueError('SSH 会话已结束或进程已变化，请刷新列表')
        # pidfd 绑定原进程，不能在检查之后误杀复用同一 PID 的其它进程。
        fd = os.pidfd_open(pid)
        try:
            if process_identity(pid) != payload['identity']:
                raise ValueError('SSH 会话进程已变化，请刷新列表')
            signal.pidfd_send_signal(fd, signal.SIGTERM)
        finally:
            os.close(fd)
        return {'submitted': True}
    raise ValueError('不支持的 SSH 操作')


def main():
    request = json.loads(base64.b64decode(sys.argv[1]) if len(sys.argv) > 1 else sys.stdin.buffer.read(65537))
    action, payload = request['action'], request.get('payload', {})
    if action in ('state', 'config', 'keys', 'authorized-keys', 'sessions', 'private-key'):
        print(json.dumps(dispatch(action, payload), ensure_ascii=False))
        return
    # 锁位于已有 /tmp；不能通过请求指定锁名，也不跟随符号链接。
    lock_path = '/tmp/.aiops-ssh-management-' + str(os.geteuid()) + '.lock'
    fd = os.open(lock_path, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    with os.fdopen(fd, 'w') as lock:
        if os.fstat(lock.fileno()).st_uid != os.geteuid():
            raise ValueError('SSH 管理锁归属异常')
        fcntl.flock(lock, fcntl.LOCK_EX)
        print(json.dumps(dispatch(action, payload), ensure_ascii=False))


if __name__ == '__main__':
    try:
        main()
    except Exception as error:
        print(json.dumps({'error': str(error)}, ensure_ascii=False))
        print(str(error), file=sys.stderr)
        sys.exit(1)
