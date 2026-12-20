"""Resolve a newly created volume and grant only QEMU the required pool access."""
import base64
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET


def output(*args):
    return subprocess.check_output(args, text=True).strip()


def grant_pool_access(path, pool, uid, rights):
    if not path.is_relative_to(pool):
        return False
    directory = path.parent
    while directory.is_relative_to(pool):
        subprocess.run(["setfacl", "-m", f"u:{uid}:--x", str(directory)], check=True)
        if directory == pool:
            break
        directory = directory.parent
    subprocess.run(["setfacl", "-m", f"u:{uid}:{rights}", str(path)], check=True)
    return True


def prepare_domain(template, target):
    root = ET.fromstring(template)
    disk = root.find("./devices/disk[@device='disk']")
    source = disk.find("source")
    volume = source.get("volume")
    pool_name = source.get("pool", "")
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}", pool_name) or volume != root.findtext("name") + ".qcow2":
        raise ValueError("新建磁盘卷与虚拟机名称不一致")
    disk_path = Path(output("virsh", "vol-path", "--pool", pool_name, volume)).resolve(strict=True)
    pool_xml = ET.fromstring(output("virsh", "pool-dumpxml", pool_name))
    pool = Path(pool_xml.findtext("./target/path")).resolve(strict=True)
    if not disk_path.is_relative_to(pool):
        raise ValueError("新建磁盘路径不在所选存储池内，拒绝修改权限")
    capabilities = ET.fromstring(output("virsh", "capabilities"))
    label = capabilities.findtext("./host/secmodel[model='dac']/baselabel[@type='kvm']", "")
    account = re.fullmatch(r"\+?(\d+):\+?(\d+)", label.strip())
    if not account:
        raise ValueError("无法确认 libvirt 的 QEMU 运行账户，请检查虚拟化环境")
    uid, gid = map(int, account.groups())
    for iso_source in root.findall("./devices/disk[@device='cdrom']/source"):
        iso = Path(iso_source.get("file")).resolve(strict=True)
        if not grant_pool_access(iso, pool, uid, "r--"):
            readable = subprocess.run(["test", "-r", str(iso)], user=uid, group=gid, extra_groups=[])
            if readable.returncode:
                raise PermissionError("QEMU 无法读取存储池外的 ISO；请使用 QEMU 可读的镜像")
    grant_pool_access(disk_path, pool, uid, "rw-")
    disk.set("type", "file")
    source.attrib.clear()
    source.set("file", str(disk_path))
    ET.ElementTree(root).write(target, encoding="unicode")


if __name__ == "__main__":
    try:
        prepare_domain(base64.b64decode(sys.argv[1]), sys.argv[2])
    except Exception as exc:
        print(f"准备虚拟机存储失败：{exc}", file=sys.stderr)
        sys.exit(1)
