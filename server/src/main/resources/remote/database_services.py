"""Read local database processes, Docker containers, systemd units, versions, ports and config paths."""
import json
import os
from pathlib import Path
import re
import shutil
import subprocess


ENGINES = {
    "mysqld": "mysql",
    "mariadbd": "mysql",
    "postgres": "postgres",
    "postmaster": "postgres",
    "redis-server": "redis",
    "valkey-server": "redis",
    "mongod": "mongodb",
    "mongos": "mongodb",
}
IMAGES = {
    "mysql": "mysql",
    "mysql-server": "mysql",
    "mariadb": "mysql",
    "percona": "mysql",
    "percona-server": "mysql",
    "postgres": "postgres",
    "postgresql": "postgres",
    "postgis": "postgres",
    "timescaledb": "postgres",
    "pgvector": "postgres",
    "redis": "redis",
    "redis-stack": "redis",
    "redis-stack-server": "redis",
    "valkey": "redis",
    "mongo": "mongodb",
    "mongodb": "mongodb",
    "mongodb-community-server": "mongodb",
    "percona-server-mongodb": "mongodb",
}
DEFAULT = {"mysql": 3306, "postgres": 5432, "redis": 6379, "mongodb": 27017}
SYSTEMD_UNITS = {
    "mysql": ("mysql", "mysql"),
    "mysqld": ("mysql", "mysql"),
    "mariadb": ("mysql", "mariadb"),
    "postgresql": ("postgres", "postgres"),
    "redis-server": ("redis", "redis"),
    "redis": ("redis", "redis"),
    "valkey-server": ("redis", "redis"),
    "mongod": ("mongodb", "mongodb"),
    "mongodb": ("mongodb", "mongodb"),
}
VERSION_RE = re.compile(r"(?:Ver\s+|v=|version\s+|v)?(\d+\.\d+(?:\.\d+)?)", re.IGNORECASE)
IMAGE_TAG_VER_RE = re.compile(r"^v?(\d+(?:\.\d+){1,2})")


def read_listeners(proc, inodes):
    found = set()
    for table in ("tcp", "tcp6"):
        path = proc / "net" / table
        if not path.exists():
            continue
        for line in path.read_text().splitlines()[1:]:
            cols = line.split()
            if len(cols) >= 10 and cols[3] == "0A" and cols[9] in inodes:
                address, port = cols[1].split(":")
                local = (
                    int(address, 16) == 0
                    or address == "0100007F"
                    or address == "00000000000000000000000001000000"
                )
                found.add((int(port, 16), local))
    return found


def process_inventory(warnings):
    groups = {}
    for proc in Path("/proc").iterdir():
        if not proc.name.isdecimal():
            continue
        try:
            name = (proc / "comm").read_text().strip()
            engine = ENGINES.get(name)
            if not engine:
                continue
            ns = os.readlink(proc / "ns/pid")
            entry = groups.setdefault(
                (ns, engine),
                {"name": name, "ports": set(), "pid": int(proc.name), "exe": ""},
            )
            if not entry.get("exe"):
                try:
                    entry["exe"] = os.readlink(proc / "exe")
                except OSError:
                    pass
            sockets = set()
            for fd in (proc / "fd").iterdir():
                try:
                    target = os.readlink(fd)
                except FileNotFoundError:
                    continue
                if target.startswith("socket:["):
                    sockets.add(target[8:-1])
            if sockets:
                entry["ports"].update(read_listeners(proc, sockets))
        except (FileNotFoundError, ProcessLookupError):
            continue
        except PermissionError:
            warnings.add("部分进程的监听信息无权读取")
    return groups


def docker_rows():
    def run(args):
        return subprocess.run(
            ["docker", *args],
            check=True,
            timeout=6,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
        ).stdout.splitlines()

    ids = run(["ps", "-a", "-q"])
    if not ids:
        return []
    fmt = (
        "{{.Name}}\t{{.State.Pid}}\t{{.Config.Image}}\t{{json .NetworkSettings.Ports}}"
        "\t{{.HostConfig.NetworkMode}}\t{{.Id}}\t{{.State.Running}}\t{{.State.Status}}"
        "\t{{json .Mounts}}\t{{json .Config.Labels}}"
    )
    return [line.split("\t") for line in run(["inspect", "--format", fmt, *ids])]


def _image_repo_and_tag(image):
    clean = (image or "").split("@")[0]
    last = clean.rsplit("/", 1)[-1]
    if ":" in last:
        repo, tag = last.split(":", 1)
    else:
        repo, tag = last, ""
    return repo.lower(), tag


def _match_image_engine(image):
    repo, _ = _image_repo_and_tag(image)
    if repo in IMAGES:
        return IMAGES[repo]
    for key, engine in IMAGES.items():
        if repo.startswith(key + "-") or repo.endswith("-" + key):
            return engine
    return None


def _vendor_for(engine, image="", proc_name=""):
    low_img = (image or "").lower()
    low_proc = (proc_name or "").lower()
    if engine == "mysql":
        if "mariadb" in low_img or "mariadb" in low_proc:
            return "mariadb"
        return "mysql"
    return engine


def _extract_version_from_image_or_labels(image, labels):
    if isinstance(labels, dict):
        for k in ("org.opencontainers.image.version", "version", "MYSQL_VERSION", "PG_VERSION", "REDIS_VERSION"):
            v = labels.get(k)
            if v:
                m = VERSION_RE.search(str(v))
                if m:
                    return m.group(1)
    _, tag = _image_repo_and_tag(image)
    if tag:
        m = IMAGE_TAG_VER_RE.match(tag)
        if m:
            return m.group(1)
    return ""


def _probe_binary_version(cmd):
    try:
        out = subprocess.run(
            cmd,
            timeout=2,
            text=True,
            stdout=subprocess.PIPE,
            stderr=subprocess.STDOUT,
        ).stdout
        m = VERSION_RE.search(out or "")
        return m.group(1) if m else ""
    except (OSError, subprocess.SubprocessError):
        return ""


def _probe_container_version(cid, engine, vendor):
    if not cid:
        return ""
    bins = {
        "mysql": [["mariadbd", "--version"], ["mysqld", "--version"], ["mysql", "--version"]]
        if vendor == "mariadb"
        else [["mysqld", "--version"], ["mariadbd", "--version"], ["mysql", "--version"]],
        "postgres": [["postgres", "--version"], ["psql", "--version"]],
        "redis": [["redis-server", "--version"], ["valkey-server", "--version"]],
        "mongodb": [["mongod", "--version"]],
    }.get(engine, [])
    for b in bins:
        ver = _probe_binary_version(["docker", "exec", cid, *b])
        if ver:
            return ver
    return ""


def _probe_host_version(engine, exe="", proc_name=""):
    candidates = []
    if exe and os.path.isfile(exe):
        candidates.append([exe, "--version"])
    fallbacks = {
        "mysql": ["mariadbd", "mysqld", "mysql"] if "mariadb" in (proc_name or "") else ["mysqld", "mariadbd", "mysql"],
        "postgres": ["postgres", "psql"],
        "redis": ["redis-server", "valkey-server"],
        "mongodb": ["mongod"],
    }.get(engine, [])
    for fb in fallbacks:
        p = shutil.which(fb)
        if p and p != "docker":
            candidates.append([p, "--version"])
    for cmd in candidates:
        ver = _probe_binary_version(cmd)
        if ver:
            return ver
    return ""


def _detect_docker_paths(engine, mounts):
    config_path = ""
    data_dir = ""
    if not isinstance(mounts, list):
        return config_path, data_dir
    cfg_names = {
        "mysql": ("my.cnf", "mysqld.cnf", "50-server.cnf"),
        "postgres": ("postgresql.conf",),
        "redis": ("redis.conf",),
        "mongodb": ("mongod.conf",),
    }.get(engine, ())
    cfg_dests = {
        "mysql": ("/etc/mysql", "/etc/my.cnf"),
        "postgres": ("/etc/postgresql", "/var/lib/postgresql/data"),
        "redis": ("/usr/local/etc/redis", "/etc/redis"),
        "mongodb": ("/etc/mongod.conf", "/etc/mongo"),
    }.get(engine, ())
    data_dests = {
        "mysql": ("/var/lib/mysql",),
        "postgres": ("/var/lib/postgresql",),
        "redis": ("/data",),
        "mongodb": ("/data/db",),
    }.get(engine, ())

    for m in mounts:
        if not isinstance(m, dict):
            continue
        src = str(m.get("Source") or "")
        dst = str(m.get("Destination") or "")
        if not src or not dst:
            continue
        if not config_path:
            if any(dst.endswith("/" + n) or dst == "/" + n for n in cfg_names):
                config_path = src
            elif any(dst == d or dst.startswith(d + "/") for d in cfg_dests):
                if os.path.isfile(src):
                    config_path = src
                elif os.path.isdir(src):
                    for n in cfg_names:
                        cand = os.path.join(src, n)
                        if os.path.isfile(cand):
                            config_path = cand
                            break
        if not data_dir and any(dst == d or dst.startswith(d + "/") for d in data_dests):
            data_dir = src
    return config_path, data_dir


def _detect_host_config_path(engine):
    candidates = {
        "mysql": [
            "/etc/mysql/my.cnf",
            "/etc/mysql/mysql.conf.d/mysqld.cnf",
            "/etc/mysql/mariadb.conf.d/50-server.cnf",
            "/etc/my.cnf",
        ],
        "postgres": [
            "/etc/postgresql/17/main/postgresql.conf",
            "/etc/postgresql/16/main/postgresql.conf",
            "/etc/postgresql/15/main/postgresql.conf",
            "/etc/postgresql/14/main/postgresql.conf",
            "/var/lib/pgsql/data/postgresql.conf",
        ],
        "redis": ["/etc/redis/redis.conf", "/etc/redis.conf"],
        "mongodb": ["/etc/mongod.conf", "/etc/mongodb.conf"],
    }.get(engine, [])
    for p in candidates:
        if os.path.isfile(p):
            return p
    if engine == "postgres" and os.path.isdir("/etc/postgresql"):
        try:
            for found in sorted(Path("/etc/postgresql").glob("*/main/postgresql.conf"), reverse=True):
                if found.is_file():
                    return str(found)
        except OSError:
            pass
    return ""


def _detect_host_systemd_unit(engine, vendor=""):
    candidates = {
        "mysql": ["mariadb", "mysql", "mysqld"] if vendor == "mariadb" else ["mysql", "mysqld", "mariadb"],
        "postgres": ["postgresql"],
        "redis": ["redis-server", "redis", "valkey-server"],
        "mongodb": ["mongod", "mongodb"],
    }.get(engine, [])
    for unit in candidates:
        try:
            r = subprocess.run(
                ["systemctl", "show", "-p", "LoadState", "-p", "ActiveState", "--value", unit],
                timeout=2,
                text=True,
                stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL,
            )
            lines = [ln.strip() for ln in (r.stdout or "").splitlines() if ln.strip()]
            if len(lines) >= 2 and lines[0] == "loaded":
                return unit, lines[1]
        except (OSError, subprocess.SubprocessError):
            return "", ""
    return "", ""


def systemd_stopped_units(active_native_engines):
    found = []
    if not shutil.which("systemctl") or shutil.which("systemctl") == "docker":
        return found
    seen_engines = set(active_native_engines)
    for unit, (engine, vendor) in SYSTEMD_UNITS.items():
        if engine in seen_engines:
            continue
        try:
            r = subprocess.run(
                ["systemctl", "show", "-p", "LoadState", "-p", "ActiveState", "--value", unit],
                timeout=2,
                text=True,
                stdout=subprocess.PIPE,
                stderr=subprocess.DEVNULL,
            )
            lines = [ln.strip() for ln in (r.stdout or "").splitlines() if ln.strip()]
            if len(lines) >= 2 and lines[0] == "loaded" and lines[1] != "active":
                seen_engines.add(engine)
                found.append((engine, vendor, unit, lines[1]))
        except (OSError, subprocess.SubprocessError):
            break
    return found


def discover():
    warnings = set()
    groups = process_inventory(warnings)
    native = os.readlink("/proc/self/ns/pid")
    records = {}
    try:
        containers = docker_rows() if shutil.which("docker") else []
    except (OSError, subprocess.SubprocessError):
        containers = []
        warnings.add("无法读取 Docker 容器信息")

    for row in containers:
        if len(row) < 5:
            continue
        name, pid, image, ports_json, network = row[:5]
        cid = row[5][:12] if len(row) > 5 else ""
        is_running = (row[6].lower() == "true") if len(row) > 6 else (pid != "0")
        state_status = row[7] if len(row) > 7 else ("running" if is_running else "exited")
        try:
            mounts = json.loads(row[8]) if len(row) > 8 and row[8] else []
        except ValueError:
            mounts = []
        try:
            labels = json.loads(row[9]) if len(row) > 9 and row[9] else {}
        except ValueError:
            labels = {}

        clean_name = name.lstrip("/")
        image_engine = _match_image_engine(image)

        if is_running:
            try:
                ns = os.readlink("/proc/" + pid + "/ns/pid")
            except OSError:
                ns = None
            running = {e: info for (n, e), info in groups.items() if n == ns and ns != native}
            if not running and image_engine and (ns is None or "部分进程的监听信息无权读取" in warnings):
                warnings.add(clean_name + " 仅能核对镜像，数据库进程待确认")
                running[image_engine] = {"ports": set(), "name": ""}
            target_engines = running
        else:
            if not image_engine:
                continue
            target_engines = {image_engine: {"ports": set(), "name": ""}}

        for engine, info in target_engines.items():
            vendor = _vendor_for(engine, image, info.get("name", ""))
            internal_ports = {p for p, _ in info.get("ports", set()) if not (engine == "mysql" and p == 33060)}
            internal_port = min(internal_ports) if internal_ports else DEFAULT[engine]
            published = set()
            bind_ips = {}
            if network == "host" and is_running:
                for p, local in info.get("ports", set()):
                    if p in internal_ports:
                        published.add((p, local))
                        bind_ips[p] = "0.0.0.0" if local else ""
            else:
                try:
                    parsed_ports = json.loads(ports_json) or {}
                except ValueError:
                    parsed_ports = {}
                for port in internal_ports or {DEFAULT[engine]}:
                    for bind in parsed_ports.get(str(port) + "/tcp") or []:
                        hp = int(bind["HostPort"])
                        hip = bind.get("HostIp", "")
                        is_loc = hip in ("", "0.0.0.0", "127.0.0.1", "::", "::1")
                        published.add((hp, is_loc))
                        bind_ips[hp] = hip or "0.0.0.0"

            version = _extract_version_from_image_or_labels(image, labels)
            if not version and is_running and cid:
                version = _probe_container_version(cid, engine, vendor)
            config_path, data_dir = _detect_docker_paths(engine, mounts)
            status = "running" if is_running else "stopped"
            pid_int = int(pid) if pid and pid.isdigit() and int(pid) > 0 else None

            for port in sorted({p for p, _ in published}) or [None]:
                key = (engine, clean_name, "docker", port)
                records[key] = {
                    "engine": engine,
                    "vendor": vendor,
                    "name": clean_name,
                    "source": "docker",
                    "port": port,
                    "internalPort": internal_port,
                    "local": (port, True) in published,
                    "bindIp": bind_ips.get(port, "") if port is not None else "",
                    "status": status,
                    "statusDetail": state_status,
                    "version": version,
                    "containerId": cid,
                    "containerName": clean_name,
                    "image": image,
                    "unit": "",
                    "configPath": config_path,
                    "dataDir": data_dir,
                    "pid": pid_int,
                }

    native_engines = set()
    for (ns, engine), info in groups.items():
        if ns == native:
            native_engines.add(engine)
            proc_name = info.get("name", engine)
            vendor = _vendor_for(engine, "", proc_name)
            sockets = {(p, local) for p, local in info.get("ports", set()) if not (engine == "mysql" and p == 33060)}
            version = _probe_host_version(engine, info.get("exe", ""), proc_name)
            config_path = _detect_host_config_path(engine)
            unit, _ = _detect_host_systemd_unit(engine, vendor)
            for port in sorted({p for p, _ in sockets}) or [None]:
                key = (engine, proc_name, "process", port)
                records[key] = {
                    "engine": engine,
                    "vendor": vendor,
                    "name": proc_name,
                    "source": "process",
                    "port": port,
                    "internalPort": port or DEFAULT[engine],
                    "local": (port, True) in sockets,
                    "bindIp": "127.0.0.1" if (port, True) in sockets else "",
                    "status": "running",
                    "statusDetail": "running",
                    "version": version,
                    "containerId": "",
                    "containerName": "",
                    "image": "",
                    "unit": unit,
                    "configPath": config_path,
                    "dataDir": "",
                    "pid": info.get("pid"),
                }

    for engine, vendor, unit, active_state in systemd_stopped_units(native_engines):
        config_path = _detect_host_config_path(engine)
        version = _probe_host_version(engine, "", vendor)
        key = (engine, unit, "systemd", DEFAULT[engine])
        records[key] = {
            "engine": engine,
            "vendor": vendor,
            "name": unit,
            "source": "systemd",
            "port": DEFAULT[engine],
            "internalPort": DEFAULT[engine],
            "local": True,
            "bindIp": "127.0.0.1",
            "status": "stopped",
            "statusDetail": active_state,
            "version": version,
            "containerId": "",
            "containerName": "",
            "image": "",
            "unit": unit,
            "configPath": config_path,
            "dataDir": "",
            "pid": None,
        }

    ordered = [records[k] for k in sorted(records.keys(), key=lambda row: (row[0], row[1], row[3] or 0))]
    return {"services": ordered, "warnings": sorted(warnings)}


if __name__ == "__main__":
    print(json.dumps(discover(), ensure_ascii=False))
