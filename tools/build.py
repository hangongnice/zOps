"""Build the Vue site and verify the static entries inside the Spring Boot archive."""
from pathlib import Path
from zipfile import ZipFile
import os, shutil, subprocess as sp, hashlib, sys, json
from local import ROOT, JAVA, JAR, envbase, Service, PROFILES

def run(cmd,where,env):
    sp.run(cmd,cwd=ROOT/where,env=env,check=True)

def verify_archive(artifact,dist):
    files=[f for f in dist.rglob('*') if f.is_file()]
    with ZipFile(artifact) as z:
        paths=set(z.namelist())
        prefix='BOOT-INF/classes/static/'
        actual=[p[len(prefix):] for p in z.namelist() if p.startswith(prefix) and not p.endswith('/')]
        expected={f.relative_to(dist).as_posix() for f in files}
        if len(actual)!=len(expected) or set(actual)!=expected:
            raise SystemExit('打包静态资源集合不一致，请检查缺失、多余或重复文件')
        for name in ['static/index.html','static/team-index.html','com/aiops/config/DesktopLifecycle.class','com/aiops/monitor/MonitorController.class']:
            if 'BOOT-INF/classes/'+name not in paths:raise SystemExit('打包缺少 '+name)
        if any(Path(n).name.lower().startswith(('application-local','application-prod','.env')) or
               n.lower().endswith(('.jks','.pem','.key','.p12')) for n in paths):raise SystemExit('禁止打包本地私有配置')
        for f in files:
            if z.read('BOOT-INF/classes/static/'+f.relative_to(dist).as_posix())!=f.read_bytes():
                raise SystemExit('静态资源不一致 '+f.name)
    return len(files)

def main():
    for mode in PROFILES:
        if Service(mode).process('api'):raise SystemExit('请先用对应的停止脚本关闭 '+mode+'，再重新构建。')
    env=envbase()
    env['JAVA_HOME']=str(JAVA.parent.parent)
    env['PATH']=str(JAVA.parent)+os.pathsep+env['PATH']
    if not JAVA.is_file():raise SystemExit('找不到 JDK 25，请设置 ZOPS_JAVA_HOME')
    cached=sorted((Path.home()/'.m2/wrapper/dists/apache-maven-3.9.16').glob('*/bin/mvn.cmd'))
    mvn=os.getenv('ZOPS_MAVEN') or (str(cached[0]) if cached else str(ROOT/'server/mvnw.cmd'))
    pnpm=shutil.which('pnpm.cmd')
    if not pnpm:raise SystemExit('需要 pnpm 11')
    offline=['--offline'] if '--offline' in sys.argv else []
    run([pnpm,'install','--frozen-lockfile',*offline],'web',env)
    env['VITE_RELEASE']=json.loads((ROOT/'web/package.json').read_text(encoding='utf8'))['version']
    if '--tests' in sys.argv:
        run([sys.executable,'-B','tools/test_web_release.py'],'.',env)
        run([pnpm,'exec','vitest','run','--maxWorkers=5'],'web',env)
        run([sys.executable,'-B','-m','unittest','discover','-s','src/test/python','-p','test_*.py'],'server',env)
    run([pnpm,'build'],'web',env)
    run([sys.executable,'-B','tools/check_web_release.py'],'.',env)
    env.update(AIOPS_PROFILE='test',AIOPS_DB_URL='jdbc:h2:mem:ridge;MODE=MySQL;DB_CLOSE_DELAY=-1',AIOPS_DB_USER='sa',SPRING_DATASOURCE_DRIVER_CLASS_NAME='org.h2.Driver')
    run([mvn,'-B',*offline,'clean','package',*([] if '--tests' in sys.argv else ['-DskipTests'])],'server',env)
    artifact,=list((ROOT/'server/target').glob('aiops-server-*.jar'))
    count=verify_archive(artifact,ROOT/'web/dist')
    JAR.parent.mkdir(exist_ok=True)
    pending=JAR.with_suffix('.pending')
    shutil.copyfile(artifact,pending)
    pending.replace(JAR)
    print('打包完成，已校验',count,'个前端文件。SHA-256',hashlib.sha256(JAR.read_bytes()).hexdigest())

if __name__=='__main__':main()

