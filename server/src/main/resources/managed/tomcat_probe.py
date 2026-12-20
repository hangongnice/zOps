import base64
import hashlib
import json
import os
import re
import shlex
import subprocess
import sys
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

args = json.loads(base64.b64decode(sys.argv[1]))
def command(*words):
    result = subprocess.run(words, capture_output=True, text=True, timeout=25)
    return result.stdout if result.returncode == 0 else ''

def inspect(unit):
    raw = command('systemctl', 'show', unit, '--property=Id,FragmentPath,ExecStart,Environment,ActiveState,SubState,MainPID')
    props = dict(line.split('=', 1) for line in raw.splitlines() if '=' in line)
    start = props.get('ExecStart', '')
    # Only external Catalina launchers qualify. A Spring Boot executable jar never does.
    if not re.search(r'(?:/catalina\.sh\b|org\.apache\.catalina\.startup\.Bootstrap\b)', start) or re.search(r'(?:-jar\s|JarLauncher|WarLauncher)', start):
        return None
    env = {}
    try:
        env = dict(item.split('=', 1) for item in shlex.split(props.get('Environment', '')) if '=' in item)
    except ValueError:
        return None
    pid = props.get('MainPID', '0')
    proc = ''
    if pid.isdigit() and int(pid) > 0:
        try:
            proc = open('/proc/' + pid + '/cmdline', 'rb').read(65536).decode(errors='replace').replace('\x00', ' ')
        except OSError:
            return None
        if 'org.apache.catalina.startup.Bootstrap' not in proc or re.search(r'(?:-jar\s|JarLauncher|WarLauncher)', proc):
            return None
    def location(key):
        match = re.search(r'-D' + key.lower().replace('_', '.') + r'=([^\s]+)', proc)
        value = match.group(1) if match else env.get(key, '')
        return os.path.realpath(value) if value.startswith('/') else ''
    base, home = location('CATALINA_BASE'), location('CATALINA_HOME')
    if not home:
        match = re.search(r'(/[^\s;{}]+?)/bin/catalina\.sh', start)
        if match: home = os.path.realpath(match.group(1))
    base = base or home
    home = home or base
    if not base or not home or not os.path.isfile(home + '/bin/bootstrap.jar') or not os.path.isfile(base + '/conf/server.xml'):
        return None
    identity = hashlib.sha256((unit + '\n' + props.get('FragmentPath', '') + '\n' + start + '\n' + base + '\n' + home).encode()).hexdigest()
    version = '未知'
    try:
        with zipfile.ZipFile(home + '/lib/catalina.jar') as jar:
            info = jar.read('org/apache/catalina/util/ServerInfo.properties').decode()
            match = re.search(r'^server.info=(.+)$', info, re.M)
            if match: version = match.group(1)
    except (OSError, KeyError, zipfile.BadZipFile):
        pass
    apps = []
    manager = '未验证应用运行状态：Manager text API 未开放匿名本地读取'
    try:
        config = ET.parse(base + '/conf/server.xml').getroot()
        for host in config.findall('.//Host'):
            app_base = host.get('appBase', 'webapps')
            folder = os.path.realpath(app_base if app_base.startswith('/') else base + '/' + app_base)
            if os.path.isdir(folder):
                for name in sorted(os.listdir(folder))[:100]:
                    if name.endswith('.war') or os.path.isdir(folder + '/' + name):
                        apps.append({'name': name, 'path': folder + '/' + name, 'state': 'UNKNOWN', 'source': '部署目录'})
        # No credentials, no redirects, no proxy and only loopback requests to this instance's connector.
        for connector in config.findall('.//Connector')[:2] if props.get('ActiveState') == 'active' else []:
            port = connector.get('port', '')
            if not port.isdigit() or not 1 <= int(port) <= 65535 or connector.get('SSLEnabled', 'false').lower() == 'true' or 'AJP' in connector.get('protocol', ''):
                continue
            class NoRedirect(urllib.request.HTTPRedirectHandler):
                def redirect_request(self, *unused): return None
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), NoRedirect())
            try:
                with opener.open('http://127.0.0.1:' + port + '/manager/text/list', timeout=2) as response:
                    text = response.read(65536).decode(errors='replace')
                if not text.startswith('OK -'): continue
                live = []
                for line in text.splitlines()[1:101]:
                    cells = line.split(':', 3)
                    if len(cells) == 4 and cells[1] in ('running', 'stopped'):
                        live.append({'name': cells[0], 'path': cells[3], 'state': cells[1].upper(), 'source': 'Manager text API'})
                apps = live
                manager = 'Manager text API 已读取实际应用状态'
                break
            except (OSError, ValueError):
                continue
    except (OSError, ET.ParseError):
        manager = '无法读取 server.xml，应用列表未验证'
    return {'unit': unit, 'identity': identity, 'base': base, 'home': home, 'version': version, 'state': props.get('ActiveState', 'unknown'), 'subState': props.get('SubState', 'unknown'), 'pid': pid, 'apps': apps, 'managerDetail': manager}

try:
    if sys.platform != 'linux': raise ValueError('仅支持 Linux systemd 外置 Tomcat')
    units = set()
    for line in command('systemctl', 'list-unit-files', '--type=service', '--no-legend', '--no-pager').splitlines():
        unit = line.split()[0] if line.split() else ''
        if re.fullmatch(r'tomcat[A-Za-z0-9_.@-]*\.service', unit): units.add(unit)
    instances = [item for unit in sorted(units)[:12] if (item := inspect(unit))]
    action = args.get('action')
    if action:
        target = next((x for x in instances if x['unit'] == args.get('unit')), None)
        if not target or target['identity'] != args.get('identity'):
            raise ValueError('实例身份已变化或不是受支持的外置 Tomcat，请重新检测')
        if action not in ('start', 'stop', 'restart'): raise ValueError('不支持的操作')
        result = subprocess.run(['systemctl', action, target['unit']], capture_output=True, text=True, timeout=35)
        if result.returncode: raise ValueError('systemd 操作失败，请检查主机服务权限与审计')
        refreshed = inspect(target['unit'])
        if not refreshed: raise ValueError('已发送操作，但无法回读实例身份，请人工核实')
        if (action == 'stop' and refreshed['state'] != 'inactive') or (action != 'stop' and refreshed['state'] != 'active'):
            raise ValueError('已发送操作，但服务未达到目标状态，请重新检测并查看系统日志')
        instances = [refreshed if x['unit'] == target['unit'] else x for x in instances]
    print(json.dumps({'instances': instances, 'detail': '仅列出具有可验证 Catalina 启动器、bootstrap.jar 与 server.xml 的 systemd 外置实例'}))
except Exception as error:
    print(json.dumps({'error': str(error)[:240]}))
    sys.exit(1)
