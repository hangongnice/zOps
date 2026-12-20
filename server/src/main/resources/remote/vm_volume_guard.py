"""Read-only preflight for a standalone libvirt volume. Fail closed on incomplete inventory."""
import os
import subprocess
import sys
import xml.etree.ElementTree as ET


def virsh(*args):
    return subprocess.run(["virsh", *args], check=True, stdout=subprocess.PIPE,
                          stderr=subprocess.PIPE, text=True, timeout=10).stdout.strip()


def check_volume(pool, volume):
    if not pool or not volume or pool.startswith("-") or volume.startswith("-"):
        raise ValueError("invalid name")
    path = virsh("vol-path", "--pool", pool, volume)
    if not os.path.isabs(path) or not os.path.isfile(path) or os.path.islink(path):
        raise ValueError("unknown storage")
    for guest in virsh("list", "--all", "--uuid").splitlines():
        for flags in ((), ("--inactive",)):
            domain = ET.fromstring(virsh("dumpxml", guest, *flags))
            if domain.tag != "domain" or domain.find("devices") is None:
                raise ValueError("unknown domain")
            for source in domain.findall("./devices/disk//source"):
                other = source.get("file") or source.get("dev")
                if source.get("volume"):
                    other = virsh("vol-path", "--pool", source.attrib["pool"], source.attrib["volume"])
                if not other or not os.path.isabs(other):
                    raise ValueError("unknown disk")
                if os.path.samefile(path, other):
                    raise SystemExit("存储卷仍被虚拟机引用，不能删除")


if __name__ == "__main__":
    try:
        check_volume(*sys.argv[1:])
    except (OSError, KeyError, ValueError, ET.ParseError, subprocess.SubprocessError):
        raise SystemExit("无法完整核对存储卷引用，已取消删除")
