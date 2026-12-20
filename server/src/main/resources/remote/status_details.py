"""固定的Linux只读状态采样；不接受外部命令或文件路径。"""
import json
import os
import time


def read(path):
    with open(path, encoding="utf-8", errors="replace") as source:
        return source.read(2 * 1024 * 1024)


def cpu_info(text):
    blocks = []
    for block in text.strip().split("\n\n"):
        fields = dict(line.split(":", 1) for line in block.splitlines() if ":" in line)
        blocks.append({k.strip(): v.strip() for k, v in fields.items()})
    physical = {(b["physical id"], b["core id"]) for b in blocks if "physical id" in b and "core id" in b}
    frequencies = [float(b["cpu MHz"]) for b in blocks if b.get("cpu MHz")]
    return {
        "model": next((b.get("model name") or b.get("Processor") for b in blocks if b.get("model name") or b.get("Processor")), "—"),
        "physicalCores": len(physical) if physical else None,
        "frequencyMHz": sum(frequencies) / len(frequencies) if frequencies else None,
    }


def cpu_counters(text):
    result = {}
    for line in text.splitlines():
        fields = line.split()
        if fields and fields[0].startswith("cpu") and fields[0][3:].isdigit():
            numbers = [int(n) for n in fields[1:9]]
            result[fields[0]] = (sum(numbers), numbers[3] + (numbers[4] if len(numbers) > 4 else 0))
    return result


def cpu_usage(before, after):
    result = []
    for key in sorted(after, key=lambda name: int(name[3:])):
        old = before.get(key)
        total, idle = after[key]
        delta = total - old[0] if old else 0
        value = max(0, min(100, (delta - (idle - old[1])) * 100 / delta)) if delta > 0 else None
        result.append(None if value is None else round(value, 2))
    return result


def memory_info(text):
    values = {}
    for line in text.splitlines():
        fields = line.split()
        if len(fields) >= 2 and fields[1].isdigit():
            values[fields[0].rstrip(":")] = int(fields[1]) * 1024
    total = values.get("MemTotal", 0)
    if not total:
        raise ValueError("没有读到系统内存信息")
    cached = max(0, values.get("Cached", 0) + values.get("SReclaimable", 0) - values.get("Shmem", 0))
    available = values.get("MemAvailable", min(total, values.get("MemFree", 0) + values.get("Buffers", 0) + cached))
    return {"total": total, "used": max(0, total - available), "free": values.get("MemFree", 0),
            "available": available, "shared": values.get("Shmem", 0), "cached": cached,
            "swapTotal": values.get("SwapTotal", 0),
            "swapUsed": max(0, values.get("SwapTotal", 0) - values.get("SwapFree", 0))}


def collect():
    first = cpu_counters(read("/proc/stat"))
    time.sleep(0.2)
    usage = cpu_usage(first, cpu_counters(read("/proc/stat")))
    if not usage:
        raise ValueError("没有读到CPU采样")
    cpu = cpu_info(read("/proc/cpuinfo"))
    cpu.update({"logicalCores": len(usage), "usage": usage})
    load = os.getloadavg()
    cpu.update({"load1": load[0], "load5": load[1], "load15": load[2]})
    fs = os.statvfs("/")
    mount = next((line.split() for line in read("/proc/mounts").splitlines() if len(line.split()) > 2 and line.split()[1] == "/"), ["—", "/", "—"])
    disk = {"device": mount[0], "mount": "/", "type": mount[2],
            "total": fs.f_blocks * fs.f_frsize, "used": (fs.f_blocks - fs.f_bfree) * fs.f_frsize,
            "free": fs.f_bfree * fs.f_frsize, "available": fs.f_bavail * fs.f_frsize,
            "inodesTotal": fs.f_files, "inodesUsed": fs.f_files - fs.f_ffree, "inodesFree": fs.f_ffree}
    return {"cpu": cpu, "memory": memory_info(read("/proc/meminfo")), "disk": disk}


if __name__ == "__main__":
    print(json.dumps(collect(), ensure_ascii=False))
