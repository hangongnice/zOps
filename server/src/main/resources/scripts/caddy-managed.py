"""Fixed remote script: only an explicitly imported, platform-owned Caddy snippet directory is writable."""
import base64
import fcntl
import hashlib
import http.client
import ipaddress
import socket
import ssl
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.request
import urllib.error
from urllib.parse import urlsplit

ROOT = Path('/etc/caddy/Caddyfile')
DIRECTORY = Path('/etc/caddy/aiops-sites')
IMPORT = 'import /etc/caddy/aiops-sites/*.caddy'
MARKER = '# aiops-managed-caddy-v1 '


def run(args, timeout=20):
    return subprocess.run(args, capture_output=True, timeout=timeout, text=True)


def spec_of(data):
    name = data.get('name', '')
    domain = data.get('domain', '').lower()
    upstream = data.get('upstream', '')
    scheme = data.get('scheme', 'https')
    if not re.fullmatch(r'[a-z][a-z0-9-]{0,39}', name):
        raise ValueError('站点名称应为小写字母开头的1至40位字母、数字或短横线')
    if len(domain) > 253 or not re.fullmatch(r'(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?', domain):
        raise ValueError('请输入完整域名，不支持通配符、路径或端口')
    uri = urlsplit(upstream)
    if scheme not in ('http', 'https') or uri.scheme not in ('http', 'https') or not uri.hostname or uri.username or uri.password or uri.query or uri.fragment or uri.path not in ('', '/'):
        raise ValueError('上游应为不含账号、路径或查询参数的HTTP(S)地址')
    if not re.fullmatch(r'[A-Za-z0-9.:-]+', uri.hostname) or any(ch in upstream for ch in '\n\r\t {}"\\') or len(upstream) > 300 or uri.port == 0:
        raise ValueError('上游地址格式不合法')
    result = {'name': name, 'domain': domain, 'upstream': upstream.rstrip('/'), 'scheme': scheme}
    if 'resolvedIp' in data:
        address = ipaddress.ip_address(data['resolvedIp'])
        check_address(address)
        result['resolvedIp'] = str(address)
    return result


def check_address(address):
    address = address.ipv4_mapped if isinstance(address, ipaddress.IPv6Address) and address.ipv4_mapped else address
    if address.is_link_local or address.is_unspecified or address.is_multicast or str(address) in ('100.100.100.200', 'fd00:ec2::254'):
        raise ValueError('上游不能指向链路本地、云元数据或保留地址')


def resolve_upstream(spec):
    uri = urlsplit(spec['upstream'])
    port = uri.port or (443 if uri.scheme == 'https' else 80)
    if port == 2019:
        raise ValueError('Caddy管理API端口不能作为公开反向代理上游')
    addresses = list(dict.fromkeys(item[4][0] for item in socket.getaddrinfo(uri.hostname, port, type=socket.SOCK_STREAM)))
    if not addresses:
        raise ValueError('无法在目标主机解析上游地址')
    for value in addresses:
        check_address(ipaddress.ip_address(value))
    spec['resolvedIp'] = addresses[0]
    return spec


def content(spec):
    header = base64.b64encode(json.dumps(spec, sort_keys=True, separators=(',', ':')).encode()).decode()
    uri = urlsplit(spec['upstream'])
    if 'resolvedIp' not in spec:
        body = '    reverse_proxy ' + spec['upstream'] + '\n'
    else:
        ip = spec['resolvedIp']
        target = '[' + ip + ']' if ':' in ip else ip
        target += ':' + str(uri.port or (443 if uri.scheme == 'https' else 80))
        body = '    reverse_proxy ' + uri.scheme + '://' + target + ' {\n        header_up Host ' + uri.netloc + '\n'
        if uri.scheme == 'https':
            body += '        transport http {\n            tls_server_name ' + uri.hostname + '\n        }\n'
        body += '    }\n'
    return MARKER + header + '\n' + spec['scheme'] + '://' + spec['domain'] + ' {\n' + body + '}\n'


def owned(path):
    if path.is_symlink() or not path.is_file() or path.stat().st_size > 2048:
        raise ValueError('站点文件不是可识别的平台代理配置')
    text = path.read_text()
    if not text.startswith(MARKER):
        raise ValueError('同名文件不属于平台管理，拒绝覆盖')
    try:
        spec = spec_of(json.loads(base64.b64decode(text.splitlines()[0][len(MARKER):])))
    except Exception:
        raise ValueError('站点归属标记不合法，拒绝接管')
    if path.name != 'aiops-' + spec['name'] + '.caddy' or text != content(spec):
        raise ValueError('站点已被外部修改，拒绝接管')
    return spec, text, hashlib.sha256(text.encode()).hexdigest()


def detect_runtime():
    binary = shutil.which('caddy')
    if binary:
        active = run(['systemctl', 'is-active', 'caddy']).stdout.strip() if shutil.which('systemctl') else 'unavailable'
        version = run([binary, 'version']).stdout.strip()[:160]
        return {'mode': 'host', 'binary': binary, 'container': '', 'active': active, 'version': version}
    if shutil.which('docker'):
        names = [line.strip() for line in run(['docker', 'ps', '-a', '--filter', 'label=com.docker.compose.project=caddy', '--format', '{{.Names}}']).stdout.splitlines() if line.strip()]
        if names:
            container = names[0]
            mounts = run(['docker', 'inspect', '-f', '{{range .Mounts}}|{{.Source}}:{{.Destination}}{{end}}|', container]).stdout
            if '|/etc/caddy:/etc/caddy|' in mounts:
                running = run(['docker', 'inspect', '-f', '{{.State.Running}}', container]).stdout.strip() == 'true'
                active = 'active' if running else 'inactive'
                version = run(['docker', 'exec', container, 'caddy', 'version']).stdout.strip()[:160] if running else ''
                return {'mode': 'container', 'binary': '', 'container': container, 'active': active, 'version': version}
    return {'mode': 'none', 'binary': '', 'container': '', 'active': 'inactive', 'version': ''}


def caddy_run(rt, *args):
    if rt['mode'] == 'container':
        return run(['docker', 'exec', rt['container'], 'caddy', *args])
    return run(['caddy', *args])


def caddy_reload(rt):
    if rt['mode'] == 'container':
        return run(['docker', 'exec', rt['container'], 'caddy', 'reload', '--config', str(ROOT), '--adapter', 'caddyfile'])
    return run(['systemctl', 'reload', 'caddy'])


def state():
    rt = detect_runtime()
    mode = rt['mode']
    active = rt['active']
    version = rt['version']
    ready, reason = False, ''
    if mode == 'none':
        reason = '此主机未安装Caddy，请先安装后刷新'
    elif not ROOT.is_file() or ROOT.is_symlink() or DIRECTORY.is_symlink():
        reason = '仅支持标准Caddyfile及非符号链接的平台代理目录'
    elif IMPORT not in [line.strip() for line in ROOT.read_text().splitlines()]:
        reason = '尚未授权平台代理目录；请由管理员在/etc/caddy/Caddyfile独立一行加入：' + IMPORT
    elif active != 'active':
        reason = 'Caddy容器未运行，请先确认容器状态' if mode == 'container' else 'Caddy systemd服务未运行，请先确认服务状态'
    elif mode == 'host':
        start = run(['systemctl', 'show', 'caddy', '--property=ExecStart', '--value']).stdout
        if '--config /etc/caddy/Caddyfile' not in start or '--resume' in start:
            reason = 'systemd未明确使用/etc/caddy/Caddyfile，平台不会接管此实例'
        else:
            ready = True
    else:
        ready = True
    sites, unknown = [], 0
    if DIRECTORY.is_dir() and not DIRECTORY.is_symlink():
        for path in sorted(DIRECTORY.glob('*.caddy')):
            try:
                spec, _, revision = owned(path)
                sites.append(dict({key: value for key, value in spec.items() if key != 'resolvedIp'}, revision=revision))
            except (ValueError, OSError):
                unknown += 1
    return {'installed': mode != 'none', 'version': version, 'active': active, 'ready': ready, 'reason': reason, 'sites': sites, 'unknownFiles': unknown}


def hosts(value):
    result = []
    if isinstance(value, dict):
        for key, item in value.items():
            if key == 'host' and isinstance(item, list):
                result.extend(item)
            else:
                result.extend(hosts(item))
    elif isinstance(value, list):
        for item in value:
            result.extend(hosts(item))
    return result


def upstream_ready(spec):
    # Connect to the exact checked IP; no environment proxy, redirect or second DNS resolution.
    uri = urlsplit(spec['upstream'])
    port = uri.port or (443 if uri.scheme == 'https' else 80)
    connection = None
    try:
        if uri.scheme == 'https':
            class PinnedHTTPS(http.client.HTTPSConnection):
                def connect(self):
                    raw = socket.create_connection((spec['resolvedIp'], port), self.timeout)
                    try:
                        self.sock = ssl.create_default_context().wrap_socket(raw, server_hostname=uri.hostname)
                    except Exception:
                        raw.close()
                        raise
            connection = PinnedHTTPS(uri.hostname, port, timeout=6)
        else:
            connection = http.client.HTTPConnection(spec['resolvedIp'], port, timeout=6)
        connection.request('HEAD', '/', headers={'Host': uri.netloc})
        return 200 <= connection.getresponse().status < 500
    except Exception:
        return False
    finally:
        if connection:
            connection.close()


def change(data):
    spec = spec_of(data)
    current = state()
    if not current['ready']:
        raise ValueError(current['reason'])
    DIRECTORY.mkdir(mode=0o755, exist_ok=True)
    if DIRECTORY.is_symlink():
        raise ValueError('平台代理目录不能为符号链接')
    lockpath = DIRECTORY / '.aiops.lock'
    descriptor = os.open(lockpath, os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    with os.fdopen(descriptor, 'w') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ValueError('Caddy配置正在变更，请稍后刷新再重试')
        current = state()
        if not current['ready']:
            raise ValueError(current['reason'])
        rt = detect_runtime()
        target = DIRECTORY / ('aiops-' + spec['name'] + '.caddy')
        before, oldspec, revision = None, None, None
        if target.exists() or target.is_symlink():
            oldspec, before, revision = owned(target)
        # Keep the checked address in the owned snippet so later DNS rebinding cannot expose metadata.
        spec = resolve_upstream(spec)
        after = content(spec)
        mode = data.get('operation')
        if mode == 'create' and before is not None:
            if oldspec is not None and all(oldspec.get(key) == spec.get(key) for key in ('name', 'domain', 'upstream', 'scheme')):
                if not upstream_ready(oldspec):
                    raise ValueError('原站点上游暂不可达，请核对后重试')
                if caddy_run(rt, 'validate', '--config', str(ROOT), '--adapter', 'caddyfile').returncode or caddy_reload(rt).returncode:
                    raise ValueError('同名草案已存在，但未确认重载成功，请检查服务后刷新')
                return state()
            raise ValueError('同名站点已存在，请刷新后使用编辑')
        if mode == 'update' and (before is None or data.get('revision') != revision):
            raise ValueError('站点已变化，请刷新后重新确认修改')
        if mode not in ('create', 'update'):
            raise ValueError('不支持的操作')
        if caddy_run(rt, 'validate', '--config', str(ROOT), '--adapter', 'caddyfile').returncode:
            raise ValueError('主机当前Caddy配置校验失败，请先修复原有配置')
        adapted = caddy_run(rt, 'adapt', '--config', str(ROOT), '--adapter', 'caddyfile')
        if adapted.returncode:
            raise ValueError('无法分析现有Caddy配置，未执行写入')
        existing = hosts(json.loads(adapted.stdout))
        if any(host.startswith('*.') and spec['domain'].endswith(host[1:]) for host in existing) or (spec['domain'] in existing and (oldspec is None or oldspec['domain'] != spec['domain'] or existing.count(spec['domain']) > 1)):
            raise ValueError('域名已存在于Caddy配置，拒绝覆盖或重复接管')
        if not upstream_ready(spec):
            raise ValueError('目标主机无法验证上游HTTP(S)响应，未写入配置')
        temp = None
        try:
            fd, temp = tempfile.mkstemp(prefix='.aiops-stage-', dir=DIRECTORY)
            with os.fdopen(fd, 'w') as output:
                output.write(after)
                output.flush()
                os.fsync(output.fileno())
            os.chmod(temp, 0o644)
            # Check external modifications again before replacing the owned snippet.
            if before is not None and owned(target)[1] != before:
                raise ValueError('站点已被外部修改，未执行替换')
            if before is None and (target.exists() or target.is_symlink()):
                raise ValueError('同名文件出现，未执行替换')
            os.replace(temp, target)
            temp = None
            if caddy_run(rt, 'validate', '--config', str(ROOT), '--adapter', 'caddyfile').returncode:
                raise RuntimeError('新配置校验失败')
            if caddy_reload(rt).returncode:
                raise RuntimeError('Caddy重载失败')
        except Exception:
            if temp is not None:
                Path(temp).unlink(missing_ok=True)
            if before is None:
                if target.exists() and not target.is_symlink() and target.read_text() == after:
                    target.unlink()
            else:
                # Never overwrite unrelated changes made during rollback.
                if target.is_symlink() or (target.exists() and target.read_text() not in (after, before)):
                    raise ValueError('回退时检测到外部改动，请管理员核对；平台未覆盖外部配置')
                rollback_fd, rollback_file = tempfile.mkstemp(prefix='.aiops-rollback-', dir=DIRECTORY)
                try:
                    with os.fdopen(rollback_fd, 'w') as output:
                        output.write(before)
                        output.flush()
                        os.fsync(output.fileno())
                    os.chmod(rollback_file, 0o644)
                    os.replace(rollback_file, target)
                finally:
                    Path(rollback_file).unlink(missing_ok=True)
            restored = caddy_run(rt, 'validate', '--config', str(ROOT), '--adapter', 'caddyfile').returncode == 0
            restored = restored and caddy_reload(rt).returncode == 0
            raise ValueError('变更失败，已恢复原配置并重载' if restored else '变更失败，文件已回退但恢复重载未确认，请管理员核对服务')
    return state()


def remove(data):
    name, revision = data.get('name', ''), data.get('revision', '')
    if not re.fullmatch(r'[a-z][a-z0-9-]{0,39}', name) or not re.fullmatch(r'[a-f0-9]{64}', revision):
        raise ValueError('删除需要有效的站点名称与当前配置版本，请刷新后确认')
    current = state()
    if not current['ready']:
        raise ValueError(current['reason'])
    DIRECTORY.mkdir(mode=0o755, exist_ok=True)
    if DIRECTORY.is_symlink():
        raise ValueError('平台代理目录不能为符号链接')
    descriptor = os.open(DIRECTORY / '.aiops.lock', os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    with os.fdopen(descriptor, 'w') as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ValueError('Caddy配置正在变更，请稍后刷新再重试')
        current = state()
        if not current['ready']:
            raise ValueError(current['reason'])
        rt = detect_runtime()
        target = DIRECTORY / ('aiops-' + name + '.caddy')
        receipt = DIRECTORY / ('.aiops-deleted-' + name)
        expected_receipt = MARKER + name + ' ' + revision + '\n'
        old_receipt = None
        if receipt.exists() or receipt.is_symlink():
            if receipt.is_symlink() or not receipt.is_file() or receipt.stat().st_size > 200:
                raise ValueError('删除回执不是平台文件，请管理员核对')
            old_receipt = receipt.read_text()
            if not re.fullmatch(re.escape(MARKER + name) + r' [a-f0-9]{64}\n', old_receipt):
                raise ValueError('删除回执已被外部修改，拒绝覆盖')
        if not target.exists() and not target.is_symlink():
            if old_receipt == expected_receipt:
                return current
            raise ValueError('站点不存在或已被其他操作移除，请刷新核对；未执行删除')
        _, before, actual_revision = owned(target)
        if actual_revision != revision:
            raise ValueError('站点已变化，请刷新后重新确认删除')
        if caddy_run(rt, 'validate', '--config', str(ROOT), '--adapter', 'caddyfile').returncode:
            raise ValueError('主机当前Caddy配置校验失败，请先修复原有配置')
        fd, backup = tempfile.mkstemp(prefix='.aiops-delete-', dir=DIRECTORY)
        os.close(fd)
        removed = False
        try:
            if owned(target)[1] != before:
                raise ValueError('站点已被外部修改，未执行删除')
            # Renaming under the configuration lock removes only this owned snippet from the import glob.
            os.replace(target, backup)
            removed = True
            if Path(backup).is_symlink() or Path(backup).read_text() != before:
                raise RuntimeError('站点在删除时发生外部变化')
            if caddy_run(rt, 'validate', '--config', str(ROOT), '--adapter', 'caddyfile').returncode:
                raise RuntimeError('删除后的配置校验失败')
            if caddy_reload(rt).returncode:
                raise RuntimeError('删除后的Caddy重载失败')
            # Commit a bounded durable receipt so a lost successful response can be retried safely.
            receipt_fd, staged = tempfile.mkstemp(prefix='.aiops-receipt-', dir=DIRECTORY)
            try:
                with os.fdopen(receipt_fd, 'w') as output:
                    output.write(expected_receipt); output.flush(); os.fsync(output.fileno())
                if receipt.is_symlink() or (receipt.exists() and receipt.read_text() != old_receipt):
                    raise ValueError('删除回执出现外部变化')
                os.replace(staged, receipt)
            finally:
                Path(staged).unlink(missing_ok=True)
        except Exception:
            if removed:
                if target.exists() or target.is_symlink():
                    raise ValueError('回退时发现同名外部文件，未覆盖；原配置备份保留在平台代理目录，请管理员核对')
                os.replace(backup, target)
                restored = caddy_run(rt, 'validate', '--config', str(ROOT), '--adapter', 'caddyfile').returncode == 0
                restored = restored and caddy_reload(rt).returncode == 0
                raise ValueError('删除失败，已恢复原配置并重载' if restored else '删除失败，原文件已恢复但服务恢复未确认，请管理员核对')
            raise
        finally:
            if not removed or not Path(backup).exists():
                Path(backup).unlink(missing_ok=True)
        Path(backup).unlink(missing_ok=True)
    return state()


def main():
    try:
        data = json.loads(base64.b64decode(sys.argv[1]))
        result = state() if data.get('operation') == 'state' else remove(data) if data.get('operation') == 'delete' else change(data)
        print(json.dumps(result, ensure_ascii=False))
    except ValueError as error:
        print(str(error))
        sys.exit(1)
    except Exception:
        print('未能完成Caddy操作，请检查主机权限、Python3、systemd与Caddy状态')
        sys.exit(1)


if __name__ == '__main__':
    main()
