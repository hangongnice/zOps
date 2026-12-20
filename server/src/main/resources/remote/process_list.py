import os
import subprocess
import sys


def ticks(pid):
    try:
        with open('/proc/%s/stat' % pid, encoding='utf-8', errors='replace') as f:
            return f.read().rsplit(')', 1)[1].split()[19]
    except (OSError, IndexError):
        return None


def boot():
    try:
        with open('/proc/sys/kernel/random/boot_id', encoding='ascii') as f:
            return f.read().strip()
    except OSError:
        return ''

before_boot = boot()
before = {p: ticks(p) for p in os.listdir('/proc') if p.isdigit()}
sort = '-pmem' if len(sys.argv) > 1 and sys.argv[1] == 'mem' else '-pcpu'
result = subprocess.run(['ps', '-eo', 'pid=,ppid=,user=,pcpu=,pmem=,rss=,stat=,etimes=,comm=,args=', '--sort=' + sort], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors='replace')
lines = result.stdout.splitlines()[:80]
print('@@PS')
print('\n'.join(lines))
print('@@LOAD')
try:
    print(open('/proc/loadavg', encoding='ascii').read())
except OSError:
    pass
print('@@UP')
try:
    print(open('/proc/uptime', encoding='ascii').read())
except OSError:
    pass
print('@@IDENT')
if before_boot and before_boot == boot():
    for line in lines:
        parts = line.split(None, 1)
        if not parts or not parts[0].isdigit():
            continue
        pid = parts[0]
        after = ticks(pid)
        if after and before.get(pid) == after:
            print(pid, before_boot, after)
