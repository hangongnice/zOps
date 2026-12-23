"""Windows 本地双版启动器。数据库由 MySQL80 服务管理。"""
import sys, os, subprocess as sp, ctypes as ct, time, json, socket, argparse
from pathlib import Path
from urllib.request import build_opener, ProxyHandler
import msvcrt
import psutil
import pymysql

ROOT = Path(__file__).resolve().parents[1]
JAVA = Path(os.getenv("ZOPS_JAVA_HOME",r"C:\Program Files\Java\jdk-25.0.5-temurin"))/"bin/java.exe"
JAR = ROOT/"deploy/zops.jar"
HIDDEN = sp.CREATE_NO_WINDOW
PROFILES = {"personal":48081, "enterprise":48082}
HTTP = build_opener(ProxyHandler({}))

class Blob(ct.Structure):
    _fields_=[('size',ct.c_uint32),('data',ct.c_void_p)]

def protect(data, decrypt=False):
    buf=ct.create_string_buffer(data)
    source=Blob(len(data),ct.addressof(buf)); dest=Blob()
    method=ct.windll.crypt32.CryptUnprotectData if decrypt else ct.windll.crypt32.CryptProtectData
    if not method(ct.byref(source),None,None,None,None,1,ct.byref(dest)):
        raise OSError("无法使用当前 Windows 账户读取或保存本地密钥")
    try:
        return ct.string_at(dest.data,dest.size)
    finally:
        ct.windll.kernel32.LocalFree(ct.c_void_p(dest.data))

def free(port):
    with socket.socket() as s:
        s.setsockopt(socket.SOL_SOCKET,socket.SO_EXCLUSIVEADDRUSE,1)
        try:s.bind(('127.0.0.1',port))
        except OSError:raise RuntimeError(f"本机端口 {port} 被占用，未连接或停止占用它的进程。")

def envbase():
    return {k:v for k,v in os.environ.items() if not k.upper().startswith(('AIOPS_', 'SPRING_', 'MYSQL_', 'JAVA_TOOL_', 'JDK_JAVA_')) and k.upper() not in ('_JAVA_OPTIONS','CLASSPATH','MAVEN_OPTS','MAVEN_ARGS')}

class Service:
    def __init__(self, edition):
        self.mode = edition
        self.http = PROFILES[edition]
        self.path = (ROOT/'deploy/local'/edition).resolve()
        self.schema = 'zops_' + edition
        self.base = f'http://127.0.0.1:{self.http}'
        self.url = f'http://localhost:{self.http}' if edition=='enterprise' else self.base
        self.keyfile = self.path/'settings.dpapi'

    def init(self):
        if not self.keyfile.is_file():
            raise RuntimeError('缺少本机配置，请还原对应版本的 settings.dpapi，不能重新初始化。')
        self.lock = (self.path/'launch.lock').open('a+b')
        self.lock.seek(0)
        try:
            msvcrt.locking(self.lock.fileno(), msvcrt.LK_NBLCK, 1)
        except OSError:
            raise RuntimeError('该版本正在启动或停止，稍后重试。')

    def check_db(self):
        try:
            self.cfg = json.loads(protect(self.keyfile.read_bytes(),True))
            if (self.cfg.get('schema') != self.schema or
                    not all(self.cfg.get(k) for k in ('db','jwt','credential','setup','server_uuid'))):
                raise ValueError()
        except (OSError,ValueError,AttributeError):
            raise RuntimeError('本机配置不匹配，请使用原 Windows 账户和对应版本的备份。') from None
        try:
            with pymysql.connect(host='127.0.0.1',port=3306,user=self.schema,
                    password=self.cfg['db'],database=self.schema,charset='utf8mb4',
                    connect_timeout=4,read_timeout=6) as db, db.cursor() as c:
                c.execute("SELECT @@server_uuid, @@port, DATABASE(), CURRENT_USER()")
                expected = (self.cfg['server_uuid'],3306,self.schema,self.schema+'@127.0.0.1')
                if c.fetchone() != expected:
                    raise RuntimeError('实例或授权账号与本版本不符，拒绝启动。')
                c.execute("SELECT EXISTS(SELECT 1 FROM sys_user), EXISTS(SELECT 1 FROM flyway_schema_history WHERE success=1)")
                if c.fetchone() != (1,1):
                    raise RuntimeError('缺少已有账号或迁移记录，拒绝启动空库。')
        except pymysql.MySQLError as exc:
            raise RuntimeError(f'无法校验 MySQL80 的 {self.schema}（错误 {exc.args[0]}）。请检查服务、权限与库结构。') from None

    def process(self,name='api'):
        if name != 'api':
            raise ValueError('仅支持管理应用')
        f = self.path/'api.pid.json'
        if not f.is_file():return None
        try:
            data = json.loads(f.read_text(encoding='ascii'))
            proc = psutil.Process(data['pid'])
            if (abs(proc.create_time()-data['created']) >= .01
                    or Path(proc.exe()).name.lower() not in ('java.exe','javaw.exe')
                    or Path(proc.cwd()).resolve()!=self.path):
                return None
            args = proc.cmdline()
            if data.get('idea'):
                if f'-Dzops.idea.edition={self.mode}' in args or 'dev.zops.IdeaLauncher' in args:
                    return proc
            elif str(JAR) in args and f'--server.port={self.http}' in args:
                return proc
        except (psutil.NoSuchProcess,psutil.AccessDenied,ValueError,KeyError):
            pass
        return None

    def spawn(self,cmd,env):
        output=self.path/'api.log'
        if output.is_file() and output.stat().st_size>=16*1024**2:
            output.rename(self.path/f'api-{time.time_ns()}.log')
        with output.open('ab') as log:
            child = sp.Popen(cmd,cwd=self.path,stdin=sp.DEVNULL,stdout=log,stderr=sp.STDOUT,
                           env=env,creationflags=HIDDEN|sp.CREATE_NEW_PROCESS_GROUP)
        proc = psutil.Process(child.pid)
        (self.path/'api.pid.json').write_text(json.dumps({'pid':proc.pid,'created':proc.create_time()}))
        return proc

    def public(self):
        with HTTP.open(self.base+'/api/ready',timeout=3) as r:
            if json.load(r).get('status')!='ready':raise RuntimeError('未就绪')
        with HTTP.open(self.base+'/api/settings/public',timeout=5) as r:
            info = json.load(r)['data']
            if info.get('deploymentMode') != self.mode or info.get('initialSetupRequired') is not False:
                raise RuntimeError('版本或账号状态不符。')
            return info

    def app_settings(self):
        settings=dict(AIOPS_PROFILE='prod',AIOPS_BIND_ADDRESS='127.0.0.1',AIOPS_INSTANCE_EDITION=self.mode,AIOPS_TEAM_WORKSPACE='false',AIOPS_DB_URL=f'jdbc:mysql://127.0.0.1:3306/{self.schema}?useUnicode=true&characterEncoding=utf8&useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai&connectTimeout=5000&socketTimeout=60000', AIOPS_DB_USER=self.schema,AIOPS_DB_PASSWORD=self.cfg['db'],AIOPS_JWT_SECRET=self.cfg['jwt'],AIOPS_CREDENTIAL_KEY=self.cfg['credential'],AIOPS_INITIAL_SETUP_TOKEN=self.cfg['setup'],AIOPS_UPLOAD_DIR=str(self.path/'uploads'),AIOPS_LOG_DIR=str(self.path/'logs'),AIOPS_LEGACY_UPLOAD_TEMP=str(self.path/'legacy'))
        # envbase 会过滤 AIOPS_*，仅传递用户显式指定的托管开关。默认值由应用配置提供。
        if os.getenv('AIOPS_TRUST_PROXY_DNS', '').lower() == 'true':
            settings['AIOPS_TRUST_PROXY_DNS'] = 'true'
        if os.getenv('AIOPS_LLM_PROXY_HOSTS'):
            settings['AIOPS_LLM_PROXY_HOSTS'] = os.environ['AIOPS_LLM_PROXY_HOSTS']
        if 'AIOPS_MANAGED_ENABLED' in os.environ:
            settings['AIOPS_MANAGED_ENABLED'] = os.environ['AIOPS_MANAGED_ENABLED']
        settings['AIOPS_RELEASE_ENABLED'] = os.environ.get('AIOPS_RELEASE_ENABLED', settings.get('AIOPS_MANAGED_ENABLED','true'))
        # Only the paired desktop instances have a separate localhost portal.
        if self.mode == 'personal':
            settings['ZOPS_DESKTOP_TEAM_PORT'] = str(PROFILES['enterprise'])
        return settings

    def start(self,jar=JAR):
        if not JAVA.exists():raise RuntimeError('请指定本机 JDK 25 路径，参见使用说明。')
        if not jar.is_file():raise RuntimeError('找不到应用包，请先执行重新构建。')
        p=self.process('api')
        if not p:
            free(self.http)
            self.check_db()
            print('启动 Spring Boot 并检查数据库结构…',flush=True)
            env=envbase()
            env.update(self.app_settings())
            (self.path/'stop.request').unlink(missing_ok=True)
            p=self.spawn([str(JAVA),'-Xms96m','-Xmx768m','-Dfile.encoding=UTF-8','-jar',str(jar),'--zops.desktop.lifecycle=true',f'--server.port={self.http}',f'--aiops.recording.dir={self.path/"recordings"}'],env)
        deadline=time.monotonic()+150
        reason='进程退出'
        while p.is_running() and time.monotonic()<deadline:
            try:return self.public()
            except (OSError,ValueError,RuntimeError) as exc:
                reason=type(exc).__name__
                time.sleep(.6)
        if not p.is_running():reason='进程退出'
        raise RuntimeError(f'{self.mode} 后端未就绪（{reason}），请检查 '+str(self.path/'api.log'))

    def stop(self):
        api=self.process('api')
        if api:
            if self.process('api') != api:
                raise RuntimeError('进程已变化，请重新检查运行状态。')
            (self.path/'stop.request').touch()
            try:api.wait(timeout=65)
            except psutil.TimeoutExpired:raise RuntimeError('应用仍在退出。保留数据库，稍后请重试。')
        else:
            free(self.http)
        print(self.mode,'已停止')

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('action',choices=['start','stop','status'])
    parser.add_argument('mode',choices=list(PROFILES))
    parser.add_argument('--open',action='store_true')
    args=parser.parse_args()
    service=Service(args.mode)
    if args.action!='start' and not service.path.exists():print('尚未运行');return
    service.init()
    if args.action=='stop':return service.stop()
    if args.action=='status':
        print('已运行' if service.process('api') and service.public() else '未运行');return
    service.start()
    print('服务已就绪',service.url)
    if args.open:
        import webbrowser
        webbrowser.open(service.url+'/login')

if __name__=='__main__':
    try:main()
    except Exception as e:
        print('启动器：',str(e));sys.exit(1)
