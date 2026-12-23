"""Host-native database management helper executed over SSH with JSON payload on stdin."""
import base64
from contextlib import contextmanager
from datetime import datetime, timedelta
import json
import math
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import hashlib
import stat
import uuid


BACKUP_DIR = "/var/backups/opsmind-db"
SYSTEM_MYSQL_DBS = {"mysql", "information_schema", "performance_schema", "sys"}
SYSTEM_MYSQL_USERS = {
    "root", "mysql.session", "mysql.sys", "mysql.infoschema", "mysqlxsys",
    "mariadb.sys", "mariadb-sys", "debian-sys-maint", "healthcheck",
}
SYSTEM_PG_DBS = {"template0", "template1"}
SYSTEM_MONGO_DBS = {"admin", "config", "local"}
SAFE_REDIS_CMDS = {
    "PING", "DBSIZE", "INFO", "CLIENT", "SLOWLOG", "CONFIG", "MEMORY",
    "KEYS", "SCAN", "TYPE", "TTL", "PTTL", "GET", "MGET", "HGETALL", "HGET",
    "HLEN", "LRANGE", "LLEN", "SMEMBERS", "SCARD", "ZRANGE", "ZCARD",
    "EXISTS", "TIME", "LASTSAVE", "CLUSTER", "ROLE", "COMMAND",
}
TUNABLE_MYSQL_VARS = {
    "key_buffer_size", "query_cache_size", "tmp_table_size",
    "innodb_buffer_pool_size", "innodb_log_buffer_size", "sort_buffer_size",
    "read_buffer_size", "read_rnd_buffer_size", "join_buffer_size",
    "thread_stack", "binlog_cache_size", "thread_cache_size",
    "table_open_cache", "max_connections", "slow_query_log", "long_query_time",
}
IDENT_RE = re.compile(r"^[A-Za-z0-9_$]{1,64}$")
EXISTING_DB_RE = re.compile(r"^[A-Za-z0-9_$][A-Za-z0-9_$-]{0,63}$")
HOST_RE = re.compile(r"^[A-Za-z0-9_.%-]{1,64}$")
BACKUP_FILE_RE = re.compile(r"^[A-Za-z0-9_.$-]{1,120}\.sql$")


def fail(msg, code=400, **extra):
    out = {"ok": False, "code": code, "error": str(msg)}
    out.update(extra)
    print(json.dumps(out, ensure_ascii=False))
    sys.exit(0)


def ok(data):
    print(json.dumps({"ok": True, "data": data}, ensure_ascii=False))
    sys.exit(0)


def run_cmd(args, env=None, stdin_text=None, timeout=30):
    full_env = os.environ.copy()
    if env:
        full_env.update(env)
    return subprocess.run(
        args,
        input=stdin_text,
        timeout=timeout,
        text=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        env=full_env,
    )


def strip_mysql_warnings(text):
    out = []
    for line in (text or "").splitlines():
        t = line.strip()
        if t.startswith("WARNING:") or t.startswith("mysql: [Warning]") or t.startswith("mysqldump: [Warning]") or t.startswith("mariadb: [Warning]"):
            continue
        out.append(line)
    return "\n".join(out)


def is_auth_error(text):
    low = (text or "").lower()
    return any(k in low for k in (
        "access denied", "authentication failed", "noauth", "wrongpass",
        "password authentication failed", "requires authentication", "not authorized",
    ))


def inspect_docker(container):
    if not container or not shutil.which("docker"):
        return None
    r = run_cmd(["docker", "inspect", container], timeout=8)
    if r.returncode != 0:
        return None
    try:
        arr = json.loads(r.stdout)
        return arr[0] if arr else None
    except ValueError:
        return None


def docker_env_map(info):
    res = {}
    for item in ((info or {}).get("Config") or {}).get("Env") or []:
        if "=" in item:
            k, v = item.split("=", 1)
            res[k] = v
    return res


def docker_config_path(engine, info):
    mounts = (info or {}).get("Mounts") or []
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
    for m in mounts:
        src = str(m.get("Source") or "")
        dst = str(m.get("Destination") or "")
        if not src or not dst:
            continue
        if any(dst.endswith("/" + n) or dst == "/" + n for n in cfg_names):
            return src
        if any(dst == d or dst.startswith(d + "/") for d in cfg_dests):
            if os.path.isfile(src):
                return src
            if os.path.isdir(src):
                for n in cfg_names:
                    cand = os.path.join(src, n)
                    if os.path.isfile(cand):
                        return cand
    return ""


def host_config_path(engine):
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
        for found in sorted(Path("/etc/postgresql").glob("*/main/postgresql.conf"), reverse=True):
            if found.is_file():
                return str(found)
    return ""


def resolve_mysql_creds(target, info):
    user = target.get("dbUser") or ""
    pw = target.get("dbPassword")
    if user and pw is not None:
        return user, pw, "explicit"
    if target.get("source") == "docker" and info:
        env = docker_env_map(info)
        for key in ("MYSQL_ROOT_PASSWORD", "MARIADB_ROOT_PASSWORD"):
            if key in env and env[key]:
                return "root", env[key], "container-env"
        for key in ("MYSQL_ALLOW_EMPTY_PASSWORD", "MARIADB_ALLOW_EMPTY_PASSWORD"):
            if str(env.get(key, "")).lower() in ("1", "yes", "true"):
                return "root", "", "container-env"
        return "root", None, "container-socket"
    return user or "root", pw, "host-socket"


@contextmanager
def client_login(target, password, program, args):
    """Keep credentials out of client arguments and environment, including streamed restores."""
    docker = target.get("source") == "docker"
    prefix = ["docker", "exec", "-i", target["name"]] if docker else []
    if password is None:
        yield prefix + [program, *args]
        return
    if "\0" in password:
        fail("数据库口令不能包含空字符")
    pg = target["engine"] == "postgres"
    mongo = target["engine"] == "mongodb"
    if mongo:
        data = json.dumps(password)
    elif pg:
        if "\n" in password or "\r" in password:
            fail("PostgreSQL 口令不能包含换行")
        data = "*:*:*:*:" + password.replace("\\", "\\\\").replace(":", "\\:") + "\n"
    else:
        escaped = (password.replace("\\", "\\\\").replace('"', '\\"')
                   .replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t"))
        data = '[client]\npassword="' + escaped + '"\n'

    def command(path):
        if mongo:
            filename = json.dumps(path)
            read = (f"require('fs').readFileSync({filename}, 'utf8')" if Path(program).name == "mongosh"
                    else f"cat({filename})")
            user, expression = args[-2:]
            auth = (f"var authResult = db.getSiblingDB('admin').auth({json.dumps(user)}, JSON.parse({read})); "
                    "if (!authResult || authResult.ok === 0) { print('Authentication failed'); quit(1); } ")
            return prefix + [program, *args[:-2], "--eval", auth + expression]
        if pg:
            return prefix + ["env", "PGPASSFILE=" + path, program, *args]
        return prefix + [program, "--defaults-file=" + path, *args]

    if not docker:
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf8", prefix="zops-db-") as fp:
            fp.write(data)
            fp.flush()
            yield command(fp.name)
        return
    create = ('umask 077; f=$(mktemp /tmp/zops-db.XXXXXXXXXX) || exit 1; '
              'cat > "$f" || { rm -f -- "$f"; exit 1; }; printf %s "$f"')
    result = run_cmd(prefix + ["sh", "-c", create], stdin_text=data, timeout=10)
    path = result.stdout
    if result.returncode or not re.fullmatch(r"/tmp/zops-db\.[A-Za-z0-9]{10}", path):
        fail("无法创建容器内数据库临时凭据", 502)
    try:
        yield command(path)
    finally:
        try:
            cleaned = run_cmd(prefix + ["rm", "-f", "--", path], timeout=10).returncode == 0
        except (OSError, subprocess.TimeoutExpired):
            cleaned = False
        if not cleaned:
            print("数据库临时凭据清理失败，请检查容器临时目录", file=sys.stderr)


def mysql_exec(target, info, sql, database=None, batch=True, skip_names=True, timeout=25):
    user, pw, mode = resolve_mysql_creds(target, info)
    common_flags = ["--binary-mode", "--default-character-set=utf8mb4", "--connect-timeout=8"]
    monitor_port = target.get("monitorPort")
    if monitor_port:
        if target.get("monitorSocket"):
            common_flags.extend(["--protocol=SOCKET", "-h", "localhost"])
        else:
            common_flags.append("--protocol=TCP")
            if mode == "host-socket" or target.get("source") == "docker":
                common_flags.extend(["-h", "127.0.0.1", "-P", str(monitor_port)])
    if batch:
        common_flags.append("--batch")
    if skip_names:
        common_flags.append("-N")

    if target.get("source") == "docker":
        last_err = ""
        for binary in ("mysql", "mariadb"):
            args = (["-u", user] if user else []) + common_flags + ([database] if database else [])
            with client_login(target, pw, binary, args) as cmd:
                r = run_cmd(cmd, stdin_text=sql + "\n", timeout=timeout)
            if r.returncode == 0:
                return True, strip_mysql_warnings(r.stdout), ""
            err_text = strip_mysql_warnings(r.stderr or r.stdout)
            if "executable file not found" in err_text.lower() or "not found" in err_text.lower():
                last_err = err_text
                continue
            return False, "", err_text
        return False, "", last_err or "容器内未找到 mysql 客户端"

    binary = shutil.which("mysql") or shutil.which("mariadb")
    if not binary:
        return False, "", "目标主机未安装 mysql 客户端"
    port = target.get("port") or 3306
    if mode == "host-socket" and pw is None:
        attempts = [[binary, *common_flags, *([database] if database else [])]]
        if os.path.isfile("/etc/mysql/debian.cnf"):
            attempts.append([binary, "--defaults-file=/etc/mysql/debian.cnf", *common_flags, *([database] if database else [])])
        last_err = ""
        for args in attempts:
            r = run_cmd(args, stdin_text=sql + "\n", timeout=timeout)
            if r.returncode == 0:
                return True, strip_mysql_warnings(r.stdout), ""
            last_err = strip_mysql_warnings(r.stderr or r.stdout)
        return False, "", last_err
    args = ["-h", "127.0.0.1", "-P", str(port), "-u", user, *common_flags]
    if database:
        args.append(database)
    with client_login(target, pw or "", binary, args) as cmd:
        r = run_cmd(cmd, stdin_text=sql + "\n", timeout=timeout)
    if r.returncode == 0:
        return True, strip_mysql_warnings(r.stdout), ""
    return False, "", strip_mysql_warnings(r.stderr or r.stdout)


def pg_exec(target, info, sql, database="postgres", timeout=25):
    user = target.get("dbUser") or ""
    pw = target.get("dbPassword")
    if target.get("source") == "docker":
        env = docker_env_map(info)
        if not user:
            user = env.get("POSTGRES_USER") or "postgres"
        if pw is None:
            pw = env.get("POSTGRES_PASSWORD")
        args = ["-X", "-q", "-w", "-v", "ON_ERROR_STOP=1", "-U", user,
                "-d", database or "postgres", "-A", "-F", "\t", "-t"]
        if target.get("monitorPort"):
            args.extend(["-h", "127.0.0.1", "-p", str(target["monitorPort"])])
        args.extend(["-c", sql])
        with client_login(target, pw, "psql", args) as cmd:
            if target.get("monitorPort"):
                cmd[3:3] = ["-e", "PGHOSTADDR=127.0.0.1"]
            r = run_cmd(cmd, timeout=timeout)
        if r.returncode == 0:
            return True, r.stdout or "", ""
        return False, "", (r.stderr or r.stdout or "").strip()

    psql = shutil.which("psql")
    if not psql:
        return False, "", "目标主机未安装 psql 客户端"
    port = target.get("port") or 5432
    if not user and pw is None and shutil.which("su"):
        client = "env -u PGHOST -u PGHOSTADDR -u PGSERVICE psql" if target.get("monitorPort") else "psql"
        r = run_cmd(
            ["su", "-", "postgres", "-c",
             f"{client} -X -q -v ON_ERROR_STOP=1 -p {int(port)} -d {database or 'postgres'} -A -F $'\\t' -t"],
            stdin_text=sql + "\n",
            timeout=timeout,
        )
        if r.returncode == 0:
            return True, r.stdout or "", ""
        return False, "", (r.stderr or r.stdout or "").strip()
    env = {"PGCONNECT_TIMEOUT": "8"}
    if target.get("monitorPort"):
        env["PGHOSTADDR"] = "127.0.0.1"
    args = [
        "-X", "-q", "-w", "-v", "ON_ERROR_STOP=1",
        "-h", "127.0.0.1", "-p", str(port), "-U", user or "postgres",
        "-d", database or "postgres", "-A", "-F", "\t", "-t", "-c", sql,
    ]
    with client_login(target, pw or "", psql, args) as cmd:
        r = run_cmd(cmd, env=env, timeout=timeout)
    if r.returncode == 0:
        return True, r.stdout or "", ""
    return False, "", (r.stderr or r.stdout or "").strip()


def redis_password(target, info):
    pw = target.get("dbPassword")
    if pw:
        return pw
    if target.get("source") == "docker" and info:
        env = docker_env_map(info)
        for k in ("REDIS_PASSWORD", "REDIS_PASS", "ALLOW_EMPTY_PASSWORD"):
            if k != "ALLOW_EMPTY_PASSWORD" and env.get(k):
                return env[k]
        args = ((info.get("Config") or {}).get("Cmd") or []) + ((info.get("Args") or []))
        for i, a in enumerate(args):
            if a == "--requirepass" and i + 1 < len(args):
                return args[i + 1]
    cfg = docker_config_path("redis", info) if target.get("source") == "docker" else host_config_path("redis")
    if cfg and os.path.isfile(cfg):
        try:
            for line in Path(cfg).read_text(errors="ignore").splitlines():
                s = line.strip()
                if s.startswith("requirepass "):
                    parts = s.split(None, 1)
                    if len(parts) == 2:
                        return parts[1].strip().strip('"').strip("'")
        except OSError:
            pass
    return ""


def redis_exec(target, info, tokens, timeout=15):
    pw = redis_password(target, info)
    user = target.get("dbUser") or ""
    if target.get("source") == "docker":
        cmd = ["docker", "exec", "-i", target["name"], "redis-cli"]
        if target.get("monitorPort"):
            cmd.extend(["-p", str(target["monitorPort"])])
    else:
        cli = shutil.which("redis-cli") or shutil.which("valkey-cli")
        if not cli:
            return False, "", "目标主机未安装 redis-cli"
        cmd = [cli, "-h", "127.0.0.1", "-p", str(target.get("port") or 6379)]
    if pw:
        if any(ch in pw for ch in "\0\r\n"):
            return False, "", "Redis 客户端口令不能包含空字符或换行"
        cmd.append("--askpass")
        if user:
            cmd.extend(["--user", user])
    r = run_cmd(cmd + ["--raw", *tokens], stdin_text=pw + "\n" if pw else None, timeout=timeout)
    if r.returncode == 0 and not (r.stdout or "").startswith(("NOAUTH", "WRONGPASS")):
        return True, r.stdout or "", ""
    return False, "", (r.stderr or r.stdout or "").strip()


def mongo_exec(target, info, js_expr, timeout=20):
    user = target.get("dbUser") or ""
    pw = target.get("dbPassword")
    args = ["--quiet", "--norc"]
    if target.get("source") == "docker":
        env = docker_env_map(info) if info else {}
        user = user or env.get("MONGO_INITDB_ROOT_USERNAME") or ""
        if pw is None:
            pw = env.get("MONGO_INITDB_ROOT_PASSWORD")
        programs = ["mongosh", "mongo"]
        if target.get("monitorPort"):
            args.extend(["--host", "127.0.0.1", "--port", str(target["monitorPort"])])
    else:
        binary = shutil.which("mongosh") or shutil.which("mongo")
        if not binary:
            return False, "", "目标主机未安装 mongosh 客户端"
        programs = [binary]
        args.extend(["--host", "127.0.0.1", "--port", str(target.get("port") or 27017)])
    password = pw if user and pw else None
    args.extend([user if password else "--eval", js_expr])
    for program in programs:
        with client_login(target, password, program, args) as cmd:
            r = run_cmd(cmd, timeout=timeout)
        if r.returncode == 0:
            return True, r.stdout or "", ""
        err = (r.stderr or r.stdout or "").strip()
        if program == programs[-1] or "not found" not in err.lower():
            return False, "", err
    return False, "", "容器内未找到 mongosh 客户端"


def sql_literal(val):
    return "'" + str(val).replace("\\", "\\\\").replace("'", "''") + "'"


def do_overview(target, info):
    engine = target["engine"]
    if engine == "mysql":
        ok_v, ver_out, err = mysql_exec(target, info, "SELECT VERSION()")
        if not ok_v:
            return {
                "connected": False,
                "authRequired": is_auth_error(err),
                "authHint": err[:240],
                "version": "",
                "remoteAccess": False,
                "databases": [],
            }
        version = (ver_out or "").strip().splitlines()[0].strip() if (ver_out or "").strip() else ""
        ok_d, db_out, _ = mysql_exec(target, info, "SHOW DATABASES")
        names = [ln.strip() for ln in (db_out or "").splitlines() if ln.strip() and ln.strip().lower() not in SYSTEM_MYSQL_DBS]
        tables = {}
        ok_t, t_out, _ = mysql_exec(target, info, "SELECT table_schema, COUNT(*) FROM information_schema.tables GROUP BY table_schema")
        if ok_t:
            for ln in t_out.splitlines():
                parts = ln.split("\t")
                if len(parts) >= 2 and parts[1].strip().isdigit():
                    tables[parts[0].strip()] = int(parts[1].strip())
        grants = {}
        ok_g, g_out, _ = mysql_exec(target, info, "SELECT Db, User, Host FROM mysql.db")
        if ok_g:
            for ln in g_out.splitlines():
                parts = ln.split("\t")
                if len(parts) >= 3:
                    dbn, u, h = parts[0].strip(), parts[1].strip(), parts[2].strip()
                    if u.lower() in SYSTEM_MYSQL_USERS:
                        continue
                    ident = f"{u}@{h}"
                    for key in (dbn, dbn.replace("\\_", "_")):
                        grants.setdefault(key, [])
                        if ident not in grants[key]:
                            grants[key].append(ident)
        remote_access = False
        ok_r, r_out, _ = mysql_exec(target, info, "SELECT host FROM mysql.user WHERE user='root'")
        if ok_r:
            remote_access = any(ln.strip() == "%" for ln in r_out.splitlines())
        dbs = [
            {
                "name": n,
                "tables": tables.get(n, -1),
                "users": grants.get(n, []),
                "owner": "",
                "size": "",
            }
            for n in names
        ]
        return {
            "connected": True,
            "authRequired": False,
            "authHint": "",
            "version": version,
            "remoteAccess": remote_access,
            "databases": dbs,
        }

    if engine == "postgres":
        ok_v, ver_out, err = pg_exec(target, info, "SHOW server_version")
        if not ok_v:
            return {
                "connected": False,
                "authRequired": is_auth_error(err),
                "authHint": err[:240],
                "version": "",
                "remoteAccess": False,
                "databases": [],
            }
        version = (ver_out or "").strip().splitlines()[0].strip() if (ver_out or "").strip() else ""
        ok_d, db_out, _ = pg_exec(
            target, info,
            "SELECT d.datname, pg_get_userbyid(d.datdba), pg_size_pretty(pg_database_size(d.datname)) "
            "FROM pg_database d WHERE d.datistemplate = false ORDER BY d.datname",
        )
        dbs = []
        if ok_d:
            for ln in db_out.splitlines():
                parts = ln.split("\t")
                if parts and parts[0].strip() and parts[0].strip() not in SYSTEM_PG_DBS:
                    dbs.append({
                        "name": parts[0].strip(),
                        "tables": -1,
                        "users": [parts[1].strip()] if len(parts) > 1 and parts[1].strip() else [],
                        "owner": parts[1].strip() if len(parts) > 1 else "",
                        "size": parts[2].strip() if len(parts) > 2 else "",
                    })
        return {
            "connected": True,
            "authRequired": False,
            "authHint": "",
            "version": version,
            "remoteAccess": False,
            "databases": dbs,
        }

    if engine == "redis":
        ok_i, info_out, err = redis_exec(target, info, ["INFO"])
        if not ok_i:
            return {
                "connected": False,
                "authRequired": is_auth_error(err),
                "authHint": err[:240],
                "version": "",
                "remoteAccess": False,
                "databases": [],
            }
        kv = {}
        for ln in info_out.splitlines():
            if ":" in ln and not ln.startswith("#"):
                k, v = ln.split(":", 1)
                kv[k.strip()] = v.strip()
        return {
            "connected": True,
            "authRequired": False,
            "authHint": "",
            "version": kv.get("redis_version", ""),
            "remoteAccess": False,
            "databases": [],
            "redisSummary": {
                "uptime": kv.get("uptime_in_seconds", "0"),
                "connectedClients": kv.get("connected_clients", "0"),
                "usedMemoryHuman": kv.get("used_memory_human", "0B"),
                "role": kv.get("role", "master"),
            },
        }

    if engine == "mongodb":
        ok_m, m_out, err = mongo_exec(
            target, info,
            "JSON.stringify({version: db.version(), dbs: db.adminCommand({listDatabases: 1}).databases || []})",
        )
        if not ok_m:
            return {
                "connected": False,
                "authRequired": is_auth_error(err),
                "authHint": err[:240],
                "version": "",
                "remoteAccess": False,
                "databases": [],
            }
        try:
            lines = [ln.strip() for ln in m_out.splitlines() if ln.strip().startswith("{")]
            parsed = json.loads(lines[-1]) if lines else {}
        except ValueError:
            parsed = {}
        dbs = []
        for item in parsed.get("dbs") or []:
            n = str(item.get("name") or "")
            if not n or n in SYSTEM_MONGO_DBS:
                continue
            sz = item.get("sizeOnDisk")
            size_txt = f"{round(float(sz) / 1024 / 1024, 2)} MB" if isinstance(sz, (int, float)) else ""
            dbs.append({"name": n, "tables": -1, "users": [], "owner": "", "size": size_txt})
        return {
            "connected": True,
            "authRequired": False,
            "authHint": "",
            "version": str(parsed.get("version") or ""),
            "remoteAccess": False,
            "databases": dbs,
        }
    fail("不支持的数据库引擎")


def database_samples(target, info, output):
    engine = target["engine"]
    if engine == "mysql":
        def query(sql):
            return mysql_exec(target, info, sql, timeout=5)

        # 仅从当前账号可见的 schema 枚举库，HEX 保留名称中的特殊字符。
        sql = "SELECT HEX(SCHEMA_NAME) FROM information_schema.SCHEMATA ORDER BY SCHEMA_NAME"
        if target["monitorSocket"]:
            sql = "SELECT @@port; " + sql
        names = output(query(sql)).splitlines()
        if target["monitorSocket"] and (not names or names.pop(0) != str(target["port"])):
            fail("连接的数据库端口与目标实例不一致", 502)
        rows = {}
        for key in names:
            name = bytes.fromhex(key).decode()
            if name.lower() not in SYSTEM_MYSQL_DBS:
                rows[key] = {"name": name}
        # 缺少 Performance Schema 读取权限或关闭统计时保留空值。
        ok, raw, _ = query("SELECT HEX(PROCESSLIST_DB), COUNT(*), SUM(IF(PROCESSLIST_COMMAND='Sleep',0,1)) "
                           "FROM performance_schema.threads WHERE TYPE='FOREGROUND' AND PROCESSLIST_DB IS NOT NULL "
                           "AND PROCESSLIST_ID <> CONNECTION_ID() GROUP BY PROCESSLIST_DB")
        enabled = output(query("SELECT @@performance_schema")).strip() == "1"
        if ok and enabled:
            for row in rows.values():
                row.update(connections=0, active=0)
            for line in raw.splitlines():
                key, clients, active = line.split("\t")
                if key in rows:
                    rows[key].update(connections=int(clients), active=int(active))
        ok, raw, _ = query("SELECT 'enabled',COUNT(*) FROM performance_schema.setup_consumers "
                           "WHERE NAME='statements_digest' AND ENABLED='YES'; "
                           "SELECT HEX(SCHEMA_NAME), SUM(COUNT_STAR) FROM performance_schema.events_statements_summary_by_digest "
                           "WHERE SCHEMA_NAME IS NOT NULL GROUP BY SCHEMA_NAME")
        lines = raw.splitlines()
        if ok and enabled and lines and lines[0] == "enabled\t1":
            for row in rows.values():
                row["total"] = 0
            for line in lines[1:]:
                key, total = line.split("\t")
                if key in rows:
                    rows[key]["total"] = int(total)
        return list(rows.values())

    if engine == "postgres":
        raw = output(pg_exec(target, info, """SELECT json_build_object('name', d.datname,
            'connections', s.numbackends, 'active', CASE WHEN pg_has_role(current_user,'pg_read_all_stats','USAGE')
            AND current_setting('track_activities')='on' THEN (SELECT count(*) FROM pg_stat_activity a
            WHERE a.datid=d.oid AND a.state='active' AND a.pid<>pg_backend_pid()) END,
            'total', CASE WHEN current_setting('track_counts')='on' THEN s.xact_commit+s.xact_rollback END,
            'epoch', concat(d.oid, '/', s.stats_reset, '/', pg_postmaster_start_time()))
            FROM pg_database d JOIN pg_stat_database s ON s.datid=d.oid
            WHERE NOT d.datistemplate AND d.datname <> 'postgres' AND has_database_privilege(d.oid,'CONNECT')
            ORDER BY d.datname""", timeout=5))
        return [json.loads(line) for line in raw.splitlines() if line.strip()]

    if engine == "redis":
        raw = output(redis_exec(target, info, ["INFO", "keyspace"], timeout=5))
        rows = {}
        for name, keys, expires in re.findall(r"^(db\d+):keys=(\d+),expires=(\d+)", raw, re.M):
            rows[name] = {"name": name, "keys": int(keys), "expires": int(expires)}
        ok, clients, _ = redis_exec(target, info, ["CLIENT", "LIST"], timeout=5)
        if ok and not clients.lstrip().startswith(("NOPERM", "ERR", "NOAUTH")):
            for row in rows.values():
                row["connections"] = 0
            for line in clients.splitlines():
                fields = dict(token.split("=", 1) for token in line.split() if "=" in token)
                name = "db" + fields.get("db", "")
                if name[2:].isdigit() and fields.get("cmd") not in ("client|list", "client"):
                    rows.setdefault(name, {"name": name, "keys": 0, "expires": 0, "connections": 0})
                    rows[name]["connections"] += 1
        return list(rows.values())

    if engine == "mongodb":
        js = """var admin=db.getSiblingDB('admin'), l=admin.runCommand({listDatabases:1,authorizedDatabases:true});
        if(!l.ok) throw Error(l.errmsg);
        var t; try {t=admin.runCommand({top:1})} catch(e) {t=null}
        var rows=l.databases.filter(function(d){return ['admin','config','local'].indexOf(d.name)<0})
          .map(function(d){return {name:d.name,bytes:Number(d.sizeOnDisk),total:t&&t.ok?0:null}});
        var byName=Object.create(null); rows.forEach(function(r){byName[r.name]=r});
        if(t&&t.ok) Object.keys(t.totals).forEach(function(ns){
          var i=ns.indexOf('.'), r=byName[ns.slice(0,i)], v=t.totals[ns];
          if(i>0 && r && v.total) r.total+=Number(v.total.count);
        }); print(JSON.stringify(rows));"""
        raw = output(mongo_exec(target, info, js, timeout=5))
        return json.loads(next((line for line in reversed(raw.splitlines()) if line.strip().startswith("[")), ""))
    fail("不支持的数据库引擎")


def do_load(target, info, registered_port=None, per_database=False):
    def output(reply):
        success, raw, err = reply
        if success and not is_auth_error(raw) and not raw.lstrip().startswith("NOPERM"):
            return raw
        if is_auth_error(err or raw) or "noperm" in (err or raw).lower():
            fail("数据库凭据无效或缺少监控权限", 403)
        if "未安装" in err or "未找到" in err:
            fail("目标主机或容器缺少数据库客户端", 502)
        fail("无法连接数据库或读取运行指标", 502)

    engine = target["engine"]
    port = target.get("port")
    if target.get("source") == "docker" and not info:
        fail("无法核对目标数据库容器", 502)
    if not port:
        fail("缺少目标实例的监听端口", 400)
    if registered_port is not None:
        if (info.get("HostConfig") or {}).get("NetworkMode") == "host":
            if registered_port != port:
                fail("目标端口与登记实例不匹配", 400)
            # 共享主机网络不能凭端口确定容器归属，从登记时的主机回环地址连接。
            target = dict(target, source="process")
        else:
            bindings = (info.get("NetworkSettings") or {}).get("Ports") or {}
            matches = any(str(row.get("HostPort")) == str(registered_port)
                          and row.get("HostIp") in ("", "0.0.0.0", "127.0.0.1")
                          for row in bindings.get(f"{port}/tcp") or [])
            container_id = info.get("Id") or ""
            if not matches or not re.fullmatch(r"[0-9a-f]{64}", container_id):
                fail("容器映射端口与登记实例不匹配", 400)
            # 以已核对的容器 ID 执行，避免同名容器在 inspect 后被替换。
            target = dict(target, name=container_id)
    target = dict(target, monitorPort=port)
    if engine == "mysql":
        target["monitorSocket"] = port == 3306 and registered_port is None and (
            target.get("source") == "docker" or target.get("dbPassword") is None)
    if per_database:
        return database_samples(target, info, output)
    if engine == "mysql":
        sql = ("SHOW GLOBAL STATUS WHERE Variable_name IN "
               "('Threads_connected','Threads_running','Questions','Uptime')")
        if target["monitorSocket"]:
            sql += "; SELECT 'listen_port', @@port"
        raw = output(mysql_exec(target, info, sql, timeout=5))
        fields = dict(line.split("\t", 1) for line in raw.splitlines() if "\t" in line)
        # socket 未指定 TCP 端口；TCP 目标则可能是转发端口，与数据库内部端口不同。
        if target["monitorSocket"] and str(port) != fields.get("listen_port"):
            fail("连接的数据库端口与目标实例不一致", 502)
        result = {"connections": fields.get("Threads_connected"), "active": fields.get("Threads_running"),
                  "totalOperations": fields.get("Questions"), "uptimeSeconds": fields.get("Uptime")}
    elif engine == "postgres":
        sql = """SELECT json_build_object(
            'connections', sum(numbackends),
            'active', CASE WHEN pg_has_role(current_user, 'pg_read_all_stats', 'USAGE')
                AND current_setting('track_activities') = 'on'
                THEN (SELECT count(*) FROM pg_stat_activity WHERE backend_type = 'client backend' AND state = 'active') END,
            'totalOperations', CASE WHEN current_setting('track_counts') = 'on' THEN sum(xact_commit + xact_rollback) END,
            'uptimeSeconds', floor(extract(epoch FROM now() - pg_postmaster_start_time()))::bigint)
            FROM pg_stat_database"""
        result = json.loads(output(pg_exec(target, info, sql, timeout=5)).strip())
    elif engine == "redis":
        raw = output(redis_exec(target, info, ["INFO"], timeout=5))
        fields = dict(line.split(":", 1) for line in raw.splitlines() if ":" in line)
        result = {"connections": fields.get("connected_clients"), "opsPerSec": fields.get("instantaneous_ops_per_sec"),
                  "totalOperations": fields.get("total_commands_processed"), "memoryBytes": fields.get("used_memory"),
                  "uptimeSeconds": fields.get("uptime_in_seconds")}
    elif engine == "mongodb":
        js = """var s = db.serverStatus();
            if (Number(s.ok) !== 1) throw Error('not authorized or serverStatus unavailable');
            var c = s.connections || {}, m = s.mem || {}, ops = s.opcounters || {};
            var keys = ['insert', 'query', 'update', 'delete', 'getmore', 'command'];
            print(JSON.stringify({connections: Number(c.current), active: Number(c.active),
                memoryBytes: Number(m.resident) * 1048576, uptimeSeconds: Number(s.uptime),
                totalOperations: keys.reduce(function(n, k) { return n + Number(ops[k]); }, 0)}));"""
        raw = output(mongo_exec(target, info, js, timeout=5))
        result = json.loads(next((line for line in reversed(raw.splitlines()) if line.strip().startswith("{")), "{}"))
    else:
        fail("不支持的引擎")
    values = {key: int(value) for key, value in result.items() if value is not None and str(value).isdigit()}
    if not any(key != "uptimeSeconds" for key in values):
        fail("数据库未返回可用负载指标", 502)
    return values


def do_status(target, info):
    engine = target["engine"]
    if engine == "mysql":
        ok_s, out, err = mysql_exec(target, info, "SHOW GLOBAL STATUS")
        if not ok_s:
            fail(err or "无法读取运行状态", 502, authRequired=is_auth_error(err))
        kv = {}
        for ln in out.splitlines():
            parts = ln.split("\t")
            if len(parts) >= 2:
                kv[parts[0].strip()] = parts[1].strip()
        uptime = int(kv.get("Uptime", "0") or "0")
        run_at = (datetime.now() - timedelta(seconds=uptime)).strftime("%Y-%m-%d %H:%M:%S") if uptime > 0 else "—"
        bin_file = "OFF"
        bin_pos = "OFF"
        for q in ("SHOW BINARY LOG STATUS", "SHOW MASTER STATUS"):
            ok_b, b_out, _ = mysql_exec(target, info, q, skip_names=True)
            if ok_b and b_out.strip():
                cols = b_out.strip().splitlines()[0].split("\t")
                if len(cols) >= 2:
                    bin_file = cols[0].strip() or "OFF"
                    bin_pos = cols[1].strip() or "OFF"
                break
        return {
            "engine": "mysql",
            "run": run_at,
            "uptime": uptime,
            "connections": int(kv.get("Connections", "0") or "0"),
            "bytesSent": int(kv.get("Bytes_sent", "0") or "0"),
            "bytesReceived": int(kv.get("Bytes_received", "0") or "0"),
            "questions": int(kv.get("Questions", "0") or "0"),
            "comCommit": int(kv.get("Com_commit", "0") or "0"),
            "comRollback": int(kv.get("Com_rollback", "0") or "0"),
            "file": bin_file,
            "position": bin_pos,
            "threadsRunning": int(kv.get("Threads_running", "0") or "0"),
            "maxUsedConnections": int(kv.get("Max_used_connections", "0") or "0"),
            "threadsCreated": int(kv.get("Threads_created", "0") or "0"),
            "qcacheHits": int(kv.get("Qcache_hits", "0") or "0"),
            "qcacheInserts": int(kv.get("Qcache_inserts", "0") or "0"),
            "keyReads": int(kv.get("Key_reads", "0") or "0"),
            "keyReadRequests": int(kv.get("Key_read_requests", "0") or "0"),
            "innodbBufferPoolReads": int(kv.get("Innodb_buffer_pool_reads", "0") or "0"),
            "innodbBufferPoolReadRequests": int(kv.get("Innodb_buffer_pool_read_requests", "0") or "0"),
            "createdTmpDiskTables": int(kv.get("Created_tmp_disk_tables", "0") or "0"),
            "createdTmpTables": int(kv.get("Created_tmp_tables", "0") or "0"),
            "openTables": int(kv.get("Open_tables", "0") or "0"),
            "selectFullJoin": int(kv.get("Select_full_join", "0") or "0"),
            "selectRangeCheck": int(kv.get("Select_range_check", "0") or "0"),
            "sortMergePasses": int(kv.get("Sort_merge_passes", "0") or "0"),
            "tableLocksWaited": int(kv.get("Table_locks_waited", "0") or "0"),
        }

    if engine == "postgres":
        sql = (
            "SELECT to_char(pg_postmaster_start_time(), 'YYYY-MM-DD HH24:MI:SS'), "
            "EXTRACT(EPOCH FROM (now() - pg_postmaster_start_time()))::bigint, "
            "(SELECT count(*) FROM pg_stat_activity), "
            "COALESCE(sum(xact_commit),0), COALESCE(sum(xact_rollback),0), "
            "COALESCE(sum(blks_hit),0), COALESCE(sum(blks_read),0), "
            "COALESCE(sum(temp_bytes),0), COALESCE(sum(deadlocks),0) "
            "FROM pg_stat_database"
        )
        ok_s, out, err = pg_exec(target, info, sql)
        if not ok_s:
            fail(err or "无法读取 PostgreSQL 状态", 502, authRequired=is_auth_error(err))
        cols = (out.strip().splitlines()[0].split("\t") if out.strip() else [])
        def col(idx, default="0"):
            return cols[idx].strip() if idx < len(cols) and cols[idx].strip() else default
        blks_hit = int(col(5))
        blks_read = int(col(6))
        hit_ratio = round(blks_hit * 100.0 / (blks_hit + blks_read), 2) if (blks_hit + blks_read) > 0 else 100.0
        return {
            "engine": "postgres",
            "run": col(0, "—"),
            "uptime": int(col(1)),
            "connections": int(col(2)),
            "comCommit": int(col(3)),
            "comRollback": int(col(4)),
            "cacheHitRatio": f"{hit_ratio}%",
            "tempBytes": int(col(7)),
            "deadlocks": int(col(8)),
        }

    if engine == "redis":
        ok_s, out, err = redis_exec(target, info, ["INFO"])
        if not ok_s:
            fail(err or "无法读取 Redis 状态", 502, authRequired=is_auth_error(err))
        kv = {}
        for ln in out.splitlines():
            if ":" in ln and not ln.startswith("#"):
                k, v = ln.split(":", 1)
                kv[k.strip()] = v.strip()
        uptime = int(kv.get("uptime_in_seconds", "0") or "0")
        run_at = (datetime.now() - timedelta(seconds=uptime)).strftime("%Y-%m-%d %H:%M:%S") if uptime > 0 else "—"
        hits = int(kv.get("keyspace_hits", "0") or "0")
        misses = int(kv.get("keyspace_misses", "0") or "0")
        ratio = round(hits * 100.0 / (hits + misses), 2) if (hits + misses) > 0 else 0.0
        return {
            "engine": "redis",
            "run": run_at,
            "uptime": uptime,
            "connections": int(kv.get("connected_clients", "0") or "0"),
            "usedMemoryHuman": kv.get("used_memory_human", "0B"),
            "usedMemoryPeakHuman": kv.get("used_memory_peak_human", "0B"),
            "memFragmentationRatio": kv.get("mem_fragmentation_ratio", "0"),
            "totalCommandsProcessed": int(kv.get("total_commands_processed", "0") or "0"),
            "opsPerSec": int(kv.get("instantaneous_ops_per_sec", "0") or "0"),
            "keyspaceHitRatio": f"{ratio}%",
            "evictedKeys": int(kv.get("evicted_keys", "0") or "0"),
            "expiredKeys": int(kv.get("expired_keys", "0") or "0"),
            "role": kv.get("role", "master"),
            "aofEnabled": kv.get("aof_enabled", "0"),
            "rdbLastBgsaveStatus": kv.get("rdb_last_bgsave_status", "ok"),
        }

    if engine == "mongodb":
        ok_s, out, err = mongo_exec(
            target, info,
            "var s = db.serverStatus(); JSON.stringify({uptime: s.uptime, connections: s.connections, mem: s.mem, opcounters: s.opcounters})",
        )
        if not ok_s:
            fail(err or "无法读取 MongoDB 状态", 502, authRequired=is_auth_error(err))
        lines = [ln.strip() for ln in out.splitlines() if ln.strip().startswith("{")]
        parsed = json.loads(lines[-1]) if lines else {}
        uptime = int(parsed.get("uptime") or 0)
        run_at = (datetime.now() - timedelta(seconds=uptime)).strftime("%Y-%m-%d %H:%M:%S") if uptime > 0 else "—"
        return {
            "engine": "mongodb",
            "run": run_at,
            "uptime": uptime,
            "connections": int((parsed.get("connections") or {}).get("current") or 0),
            "availableConnections": int((parsed.get("connections") or {}).get("available") or 0),
            "residentMemMb": int((parsed.get("mem") or {}).get("resident") or 0),
            "opcounters": parsed.get("opcounters") or {},
        }
    fail("不支持的引擎")


def do_variables(target, info):
    engine = target["engine"]
    if engine == "mysql":
        ok_v, out, err = mysql_exec(target, info, "SHOW GLOBAL VARIABLES")
        if not ok_v:
            fail(err or "无法读取参数", 502, authRequired=is_auth_error(err))
        kv = {}
        for ln in out.splitlines():
            parts = ln.split("\t")
            if len(parts) >= 2:
                kv[parts[0].strip()] = parts[1].strip()
        keys = [
            "key_buffer_size", "query_cache_size", "tmp_table_size",
            "innodb_buffer_pool_size", "innodb_log_buffer_size", "sort_buffer_size",
            "read_buffer_size", "read_rnd_buffer_size", "join_buffer_size",
            "thread_stack", "binlog_cache_size", "thread_cache_size",
            "table_open_cache", "max_connections", "slow_query_log",
            "long_query_time", "slow_query_log_file", "port", "version",
        ]
        return {k: kv.get(k, "") for k in keys}

    if engine == "postgres":
        ok_v, out, err = pg_exec(
            target, info,
            "SELECT name, setting || CASE WHEN unit IS NOT NULL AND unit <> '' THEN unit ELSE '' END "
            "FROM pg_settings WHERE name IN ('max_connections','shared_buffers','effective_cache_size',"
            "'work_mem','maintenance_work_mem','port','log_min_duration_statement')",
        )
        if not ok_v:
            fail(err or "无法读取 PostgreSQL 参数", 502, authRequired=is_auth_error(err))
        kv = {}
        for ln in out.splitlines():
            parts = ln.split("\t")
            if len(parts) >= 2:
                kv[parts[0].strip()] = parts[1].strip()
        return kv

    if engine == "redis":
        kv = {}
        for param in ("maxmemory", "maxmemory-policy", "timeout", "databases", "appendonly", "appendfsync", "save", "port"):
            ok_r, out, _ = redis_exec(target, info, ["CONFIG", "GET", param])
            if ok_r:
                lines = [ln.strip() for ln in out.splitlines()]
                if len(lines) >= 2:
                    kv[lines[0]] = lines[1]
        return kv
    return {}


def do_config_read(target, info):
    engine = target["engine"]
    path = docker_config_path(engine, info) if target.get("source") == "docker" else host_config_path(engine)
    if path and os.path.isfile(path):
        try:
            if os.path.islink(path):
                fail("配置文件是链接，不能在线编辑", 400)
            data = Path(path).read_bytes()
            content = data.decode("utf-8", errors="replace")
            return {"path": path, "content": content, "writable": os.access(path, os.W_OK), "source": "host", "revision": hashlib.sha256(data).hexdigest()}
        except OSError as e:
            fail(f"读取配置文件失败: {e}", 500)

    if target.get("source") == "docker":
        inner_candidates = {
            "mysql": ["/etc/mysql/my.cnf", "/etc/my.cnf", "/etc/mysql/mysql.conf.d/mysqld.cnf", "/etc/mysql/mariadb.conf.d/50-server.cnf"],
            "postgres": ["/var/lib/postgresql/data/postgresql.conf", "/etc/postgresql/postgresql.conf"],
            "redis": ["/usr/local/etc/redis/redis.conf", "/etc/redis/redis.conf", "/etc/redis.conf"],
            "mongodb": ["/etc/mongod.conf", "/etc/mongo/mongod.conf"],
        }.get(engine, [])
        for cand in inner_candidates:
            r = run_cmd(["docker", "exec", target["name"], "cat", cand], timeout=10)
            if r.returncode == 0 and r.stdout is not None:
                return {"path": cand, "content": r.stdout, "writable": False, "source": "container"}
    return {"path": "", "content": "", "writable": False, "source": "none"}


def do_config_save(target, info, content, restart, revision):
    engine = target["engine"]
    path = docker_config_path(engine, info) if target.get("source") == "docker" else host_config_path(engine)
    if not path or not os.path.isfile(path):
        fail("当前数据库配置未挂载到宿主机文件，暂不支持直接在线覆写；请先通过卷挂载配置文件后再修改", 400)
    if len(content.encode("utf-8")) > 256 * 1024:
        fail("配置文件超过 256 KiB 上限", 400)
    import fcntl
    directory = os.path.dirname(path)
    with os.fdopen(os.open(path, os.O_RDONLY | os.O_NOFOLLOW), "rb") as source:
        fcntl.flock(source, fcntl.LOCK_EX)
        meta = os.fstat(source.fileno())
        original = source.read()
        if not stat.S_ISREG(meta.st_mode) or hashlib.sha256(original).hexdigest() != revision:
            fail("配置已变更，请刷新后重试", 409)
        with tempfile.NamedTemporaryFile(dir=directory, prefix=".opsmind-backup-", delete=False) as backup:
            backup.write(original)
            bak = backup.name
        fd, temp = tempfile.mkstemp(dir=directory, prefix=".opsmind-edit-")
        try:
            with os.fdopen(fd, "wb") as dst:
                dst.write(content.encode("utf-8"))
                dst.flush()
                os.fchown(fd, meta.st_uid, meta.st_gid)
                os.fchmod(fd, stat.S_IMODE(meta.st_mode))
                os.fsync(fd)
            if not os.path.samestat(meta, os.lstat(path)) or Path(path).read_bytes() != original:
                fail("文件已被修改，请重新读取", 409)
            os.replace(temp, path)
        finally:
            if os.path.exists(temp):
                os.unlink(temp)
    restarted = False
    if restart:
        do_service_control(target, "restart", return_only=True)
        restarted = True
    return {"path": path, "backup": bak, "restarted": restarted}


def do_logs(target, info, tail=100, timestamps=False):
    tail = max(10, min(int(tail or 100), 2000))
    if target.get("source") == "docker":
        cmd = ["docker", "logs", "--tail", str(tail)]
        if timestamps:
            cmd.append("--timestamps")
        cmd.append(target["name"])
        r = run_cmd(cmd, timeout=15)
        if r.returncode != 0:
            fail((r.stderr or r.stdout or "读取容器日志失败").strip(), 502)
        combined = "\n".join(part for part in (r.stdout, r.stderr) if part)
        return {"source": "docker", "content": combined}

    unit = target.get("unit") or ""
    if not unit:
        unit_map = {"mysql": "mysql", "postgres": "postgresql", "redis": "redis-server", "mongodb": "mongod"}
        unit = unit_map.get(target["engine"], "")
    if unit and shutil.which("journalctl"):
        r = run_cmd(["journalctl", "-u", unit, "-n", str(tail), "--no-pager"], timeout=15)
        if r.returncode == 0 and (r.stdout or "").strip():
            return {"source": "journalctl", "content": r.stdout}
    log_files = {
        "mysql": ["/var/log/mysql/error.log", "/var/log/mysqld.log", "/var/log/mariadb/mariadb.log"],
        "postgres": ["/var/log/postgresql/postgresql.log"],
        "redis": ["/var/log/redis/redis-server.log", "/var/log/redis/redis.log"],
        "mongodb": ["/var/log/mongodb/mongod.log"],
    }.get(target["engine"], [])
    for lf in log_files:
        if os.path.isfile(lf):
            lines = Path(lf).read_text(errors="replace").splitlines()[-tail:]
            return {"source": lf, "content": "\n".join(lines)}
    return {"source": "none", "content": ""}


def do_slow_logs(target, info, tail=200):
    if target["engine"] != "mysql":
        return {"enabled": False, "longQueryTime": 10, "logFile": "", "content": ""}
    vars_map = do_variables(target, info)
    enabled = str(vars_map.get("slow_query_log", "OFF")).upper() in ("ON", "1")
    try:
        lqt = float(vars_map.get("long_query_time") or 10)
    except ValueError:
        lqt = 10.0
    log_file = vars_map.get("slow_query_log_file") or ""
    content = ""
    if log_file:
        tail = max(10, min(int(tail or 200), 1000))
        if target.get("source") == "docker":
            r = run_cmd(["docker", "exec", target["name"], "tail", "-n", str(tail), log_file], timeout=10)
            if r.returncode == 0:
                content = r.stdout or ""
        elif os.path.isfile(log_file):
            try:
                content = "\n".join(Path(log_file).read_text(errors="replace").splitlines()[-tail:])
            except OSError:
                pass
    return {"enabled": enabled, "longQueryTime": lqt, "logFile": log_file, "content": content}


def do_users(target, info):
    engine = target["engine"]
    if engine == "mysql":
        ok_u, u_out, err = mysql_exec(target, info, "SELECT user, host FROM mysql.user ORDER BY user, host")
        if not ok_u:
            fail(err or "无法读取用户列表", 502, authRequired=is_auth_error(err))
        grants_by_user = {}
        ok_g, g_out, _ = mysql_exec(target, info, "SELECT User, Host, Db FROM mysql.db")
        if ok_g:
            for ln in g_out.splitlines():
                parts = ln.split("\t")
                if len(parts) >= 3:
                    key = (parts[0].strip(), parts[1].strip())
                    dbn = parts[2].strip().replace("\\_", "_")
                    grants_by_user.setdefault(key, [])
                    if dbn not in grants_by_user[key]:
                        grants_by_user[key].append(dbn)
        users = []
        for ln in u_out.splitlines():
            parts = ln.split("\t")
            if len(parts) < 2:
                continue
            u, h = parts[0].strip(), parts[1].strip()
            if u.lower() in SYSTEM_MYSQL_USERS:
                continue
            users.append({"user": u, "host": h, "databases": grants_by_user.get((u, h), [])})
        return users

    if engine == "postgres":
        ok_u, u_out, err = pg_exec(target, info, "SELECT rolname, rolsuper FROM pg_roles WHERE rolcanlogin = true ORDER BY rolname")
        if not ok_u:
            fail(err or "无法读取 PostgreSQL 用户", 502, authRequired=is_auth_error(err))
        users = []
        for ln in u_out.splitlines():
            parts = ln.split("\t")
            if parts and parts[0].strip():
                users.append({"user": parts[0].strip(), "host": "local", "databases": []})
        return users
    return []


def do_create_database(target, info, payload):
    engine = target["engine"]
    name = (payload.get("name") or "").strip()
    if not IDENT_RE.match(name):
        fail("库名只能是字母、数字、下划线或 $，最长 64 位")
    if engine == "mysql":
        if name.lower() in SYSTEM_MYSQL_DBS:
            fail("系统库不允许创建或覆盖", 403)
        charset = (payload.get("charset") or "utf8mb4").strip().lower()
        if charset not in ("utf8mb4", "utf8", "utf8mb3", "gbk", "latin1", "big5"):
            fail("不支持的字符集")
        collate = (payload.get("collation") or "").strip()
        if collate and not re.match(r"^[A-Za-z0-9_]{1,64}$", collate):
            fail("排序规则不合法")
        sql = f"CREATE DATABASE `{name}` DEFAULT CHARACTER SET {charset}" + (f" COLLATE {collate}" if collate else "")
        ok_c, _, err = mysql_exec(target, info, sql)
        if not ok_c:
            fail(err or "建库失败", 502)
        user_mode = payload.get("userMode") or "none"
        if user_mode == "select":
            u = (payload.get("username") or "").strip()
            h = (payload.get("host") or "%").strip()
            if IDENT_RE.match(u) and HOST_RE.match(h):
                ok_g, _, gerr = mysql_exec(target, info, f"GRANT ALL PRIVILEGES ON `{name}`.* TO `{u}`@'{h}'; FLUSH PRIVILEGES;")
                if not ok_g:
                    fail(f"库已创建，但授权失败: {gerr}", 502)
        elif user_mode == "create":
            u = (payload.get("username") or "").strip()
            h = (payload.get("host") or "%").strip()
            pw = payload.get("password") or ""
            if not IDENT_RE.match(u) or not HOST_RE.match(h) or len(pw) < 4:
                fail("库已创建，但新建账号参数不合法")
            ok_u, _, uerr = mysql_exec(
                target, info,
                f"CREATE USER `{u}`@'{h}' IDENTIFIED BY {sql_literal(pw)}; "
                f"GRANT ALL PRIVILEGES ON `{name}`.* TO `{u}`@'{h}'; FLUSH PRIVILEGES;",
            )
            if not ok_u:
                fail(f"库已创建，但创建用户失败: {uerr}", 502)
        return {"created": name}

    if engine == "postgres":
        if name.lower() in SYSTEM_PG_DBS or name.lower() == "postgres":
            fail("系统库不允许创建或覆盖", 403)
        ok_c, _, err = pg_exec(target, info, f'CREATE DATABASE "{name}"')
        if not ok_c:
            fail(err or "建库失败", 502)
        return {"created": name}

    if engine == "mongodb":
        if name.lower() in SYSTEM_MONGO_DBS:
            fail("系统库不允许创建", 403)
        ok_c, _, err = mongo_exec(target, info, f'db.getSiblingDB("{name}").createCollection("_init")')
        if not ok_c:
            fail(err or "建库失败", 502)
        return {"created": name}
    fail("当前引擎不支持建库")


def do_drop_database(target, info, payload):
    engine = target["engine"]
    name = (payload.get("name") or "").strip()
    if not EXISTING_DB_RE.match(name):
        fail("库名不合法")
    if engine == "mysql":
        if name.lower() in SYSTEM_MYSQL_DBS:
            fail("系统库不允许删除", 403)
        ok_d, _, err = mysql_exec(target, info, f"DROP DATABASE `{name}`")
        if not ok_d:
            fail(err or "删库失败", 502)
        return {"dropped": name}
    if engine == "postgres":
        if name.lower() in SYSTEM_PG_DBS or name.lower() == "postgres":
            fail("系统库不允许删除", 403)
        ok_d, _, err = pg_exec(target, info, f'DROP DATABASE "{name}"')
        if not ok_d:
            fail(err or "删库失败", 502)
        return {"dropped": name}
    if engine == "mongodb":
        if name.lower() in SYSTEM_MONGO_DBS:
            fail("系统库不允许删除", 403)
        ok_d, _, err = mongo_exec(target, info, f'db.getSiblingDB("{name}").dropDatabase()')
        if not ok_d:
            fail(err or "删库失败", 502)
        return {"dropped": name}
    fail("当前引擎不支持删库")


def do_create_user(target, info, payload):
    if target["engine"] != "mysql":
        fail("当前仅支持 MySQL 用户管理")
    u = (payload.get("user") or "").strip()
    h = (payload.get("host") or "%").strip()
    pw = payload.get("password") or ""
    dbs = payload.get("databases") or []
    priv = (payload.get("privilege") or "ALL PRIVILEGES").strip().upper()
    if not IDENT_RE.match(u) or u.lower() in SYSTEM_MYSQL_USERS:
        fail("账号不合法或为系统保留账号")
    if not HOST_RE.match(h):
        fail("允许来源主机不合法")
    if len(pw) < 4 or len(pw) > 128:
        fail("密码长度需在 4~128 位之间")
    if priv not in {"ALL PRIVILEGES", "SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "DROP", "ALTER", "INDEX", "EXECUTE"}:
        fail("不支持的权限类型")
    stmts = [f"CREATE USER `{u}`@'{h}' IDENTIFIED BY {sql_literal(pw)}"]
    for dbn in dbs:
        dbn = str(dbn).strip()
        if dbn and EXISTING_DB_RE.match(dbn) and dbn.lower() not in SYSTEM_MYSQL_DBS:
            stmts.append(f"GRANT {priv} ON `{dbn}`.* TO `{u}`@'{h}'")
    stmts.append("FLUSH PRIVILEGES")
    ok_u, _, err = mysql_exec(target, info, "; ".join(stmts))
    if not ok_u:
        fail(err or "创建用户失败", 502)
    return do_users(target, info)


def do_update_user(target, info, payload):
    if target["engine"] != "mysql":
        fail("当前仅支持 MySQL 用户管理")
    u = (payload.get("user") or "").strip()
    h = (payload.get("host") or "%").strip()
    pw = payload.get("password") or ""
    dbs = payload.get("databases")
    if not IDENT_RE.match(u) or u.lower() in SYSTEM_MYSQL_USERS:
        fail("账号不合法或为系统保留账号")
    if not HOST_RE.match(h):
        fail("主机名不合法")
    stmts = []
    if pw:
        if len(pw) < 4 or len(pw) > 128:
            fail("密码长度需在 4~128 位之间")
        stmts.append(f"ALTER USER `{u}`@'{h}' IDENTIFIED BY {sql_literal(pw)}")
    if isinstance(dbs, list):
        ok_g, g_out, _ = mysql_exec(target, info, f"SELECT Db FROM mysql.db WHERE User={sql_literal(u)} AND Host={sql_literal(h)}")
        old_dbs = {ln.strip().replace("\\_", "_") for ln in (g_out or "").splitlines() if ln.strip()} if ok_g else set()
        new_dbs = {str(d).strip() for d in dbs if str(d).strip() and EXISTING_DB_RE.match(str(d).strip()) and str(d).strip().lower() not in SYSTEM_MYSQL_DBS}
        for rem in old_dbs - new_dbs:
            if EXISTING_DB_RE.match(rem):
                stmts.append(f"REVOKE ALL PRIVILEGES ON `{rem}`.* FROM `{u}`@'{h}'")
        for add in new_dbs - old_dbs:
            stmts.append(f"GRANT ALL PRIVILEGES ON `{add}`.* TO `{u}`@'{h}'")
    if stmts:
        stmts.append("FLUSH PRIVILEGES")
        ok_u, _, err = mysql_exec(target, info, "; ".join(stmts))
        if not ok_u:
            fail(err or "更新用户失败", 502)
    return do_users(target, info)


def do_drop_user(target, info, payload):
    if target["engine"] != "mysql":
        fail("当前仅支持 MySQL 用户管理")
    u = (payload.get("user") or "").strip()
    h = (payload.get("host") or "%").strip()
    if not IDENT_RE.match(u) or u.lower() in SYSTEM_MYSQL_USERS:
        fail("账号不合法或为系统保留账号")
    if not HOST_RE.match(h):
        fail("主机名不合法")
    ok_u, _, err = mysql_exec(target, info, f"DROP USER `{u}`@'{h}'; FLUSH PRIVILEGES;")
    if not ok_u:
        fail(err or "删除用户失败", 502)
    return do_users(target, info)


def do_grant_change(target, info, payload, revoke=False):
    if target["engine"] != "mysql":
        fail("当前仅支持 MySQL 授权管理")
    u = (payload.get("user") or "").strip()
    h = (payload.get("host") or "%").strip()
    dbn = (payload.get("database") or "").strip()
    if not IDENT_RE.match(u) or u.lower() in SYSTEM_MYSQL_USERS:
        fail("账号不合法或为系统保留账号")
    if not HOST_RE.match(h) or not EXISTING_DB_RE.match(dbn) or dbn.lower() in SYSTEM_MYSQL_DBS:
        fail("主机或库名不合法")
    sql = (
        f"REVOKE ALL PRIVILEGES ON `{dbn}`.* FROM `{u}`@'{h}'; FLUSH PRIVILEGES;"
        if revoke
        else f"GRANT ALL PRIVILEGES ON `{dbn}`.* TO `{u}`@'{h}'; FLUSH PRIVILEGES;"
    )
    ok_g, _, err = mysql_exec(target, info, sql)
    if not ok_g:
        fail(err or ("取消授权失败" if revoke else "授权失败"), 502)
    return {"ok": True}


def do_remote_access(target, info, payload):
    if target["engine"] != "mysql":
        fail("仅支持 MySQL 远程访问设置")
    enable = bool(payload.get("enable"))
    ok_r, r_out, err = mysql_exec(target, info, "SELECT host FROM mysql.user WHERE user='root'")
    if not ok_r:
        fail(err or "读取 root 访问权限失败", 502)
    hosts = {ln.strip() for ln in r_out.splitlines() if ln.strip()}
    if enable:
        if "%" in hosts:
            return {"remoteAccess": True}
        _, pw, _ = resolve_mysql_creds(target, info)
        pw = payload.get("password") or pw
        if not pw:
            fail("开启 root 远程访问需要提供密码，请先填写 root 密码后再试", 400)
        sql = (
            f"CREATE USER IF NOT EXISTS 'root'@'%' IDENTIFIED BY {sql_literal(pw)}; "
            "GRANT ALL PRIVILEGES ON *.* TO 'root'@'%' WITH GRANT OPTION; FLUSH PRIVILEGES;"
        )
        ok_u, _, uerr = mysql_exec(target, info, sql)
        if not ok_u:
            fail(uerr or "开启远程访问失败", 502)
        return {"remoteAccess": True}
    if "localhost" not in hosts and "127.0.0.1" not in hosts:
        fail("未检测到 root@localhost，拒绝关闭远程访问以免锁定管理账号", 400)
    ok_u, _, uerr = mysql_exec(target, info, "DROP USER IF EXISTS 'root'@'%'; FLUSH PRIVILEGES;")
    if not ok_u:
        fail(uerr or "关闭远程访问失败", 502)
    return {"remoteAccess": False}


def do_root_password(target, info, payload):
    if target["engine"] != "mysql":
        fail("仅支持修改 MySQL root 密码")
    new_pw = payload.get("password") or ""
    if len(new_pw) < 6 or len(new_pw) > 128:
        fail("密码长度需在 6~128 位之间")
    ok_r, r_out, err = mysql_exec(target, info, "SELECT host FROM mysql.user WHERE user='root'")
    if not ok_r:
        fail(err or "读取 root 账号失败", 502)
    hosts = [ln.strip() for ln in r_out.splitlines() if ln.strip() and HOST_RE.match(ln.strip())]
    if not hosts:
        fail("未找到 root 账号")
    stmts = [f"ALTER USER 'root'@'{h}' IDENTIFIED BY {sql_literal(new_pw)}" for h in hosts]
    stmts.append("FLUSH PRIVILEGES")
    ok_u, _, uerr = mysql_exec(target, info, "; ".join(stmts))
    if not ok_u:
        fail(uerr or "修改密码失败", 502)
    return {"updated": True}


def do_update_variables(target, info, payload):
    if target["engine"] != "mysql":
        fail("当前仅支持 MySQL 性能参数调整")
    items = payload.get("variables") or []
    if not isinstance(items, list) or not items:
        fail("没有可保存的参数")
    cfg_path = docker_config_path("mysql", info) if target.get("source") == "docker" else host_config_path("mysql")
    requested = []
    for item in items:
        param = str(item.get("param") or "").strip()
        val = item.get("value")
        if param not in TUNABLE_MYSQL_VARS:
            fail(f"不允许修改参数 {param}")
        if param == "slow_query_log":
            setting = str(val).upper()
            if setting not in ("ON", "1", "TRUE", "OFF", "0", "FALSE"):
                fail("slow_query_log 需要开关值")
            sval = "ON" if setting in ("ON", "1", "TRUE") else "OFF"
        else:
            try:
                num = float(val) if param == "long_query_time" else int(val)
            except (TypeError, ValueError, OverflowError):
                fail(f"参数 {param} 必须为数字")
            if not math.isfinite(num) or not 0 <= num <= 1024 ** 4:
                fail(f"参数 {param} 超出范围")
            sval = str(num)
        requested.append((param, sval))

    applied = []
    failures = []
    for param, sval in requested:
        value = f"'{sval}'" if param == "slow_query_log" else sval
        ok_s, _, err = mysql_exec(target, info, f"SET GLOBAL {param} = {value}")
        if not ok_s:
            failures.append(f"{param}：{err or '数据库拒绝修改'}")
            continue
        ok_read, actual, _ = mysql_exec(target, info, f"SELECT @@GLOBAL.{param}")
        actual = actual.strip()
        if param == "slow_query_log":
            matches = actual.upper() in (("ON", "1") if sval == "ON" else ("OFF", "0"))
        else:
            try:
                matches = float(actual) == float(sval)
            except ValueError:
                matches = False
        if not ok_read or not matches:
            failures.append(f"{param}：已提交，回读值为 {actual if ok_read else '未知'}")
            continue
        applied.append((param, sval))

    persisted = False
    if applied and cfg_path and os.path.isfile(cfg_path) and os.access(cfg_path, os.W_OK):
        try:
            lines = Path(cfg_path).read_text(encoding="utf-8", errors="replace").splitlines()
            shutil.copy2(cfg_path, cfg_path + ".opsmind.bak")
            for param, sval in applied:
                updated = False
                in_mysqld = False
                out_lines = []
                for idx, ln in enumerate(lines):
                    st = ln.strip()
                    if st.startswith("["):
                        if in_mysqld and not updated:
                            out_lines.append(f"{param}={sval}")
                            updated = True
                        in_mysqld = (st.lower() == "[mysqld]")
                        out_lines.append(ln)
                        continue
                    if in_mysqld and (st.startswith(param + "=") or st.startswith(param + " ") or st.startswith("# " + param + "=")):
                        out_lines.append(f"{param}={sval}")
                        updated = True
                    else:
                        out_lines.append(ln)
                if not updated:
                    if not any(ln.strip().lower() == "[mysqld]" for ln in out_lines):
                        out_lines.append("[mysqld]")
                    out_lines.append(f"{param}={sval}")
                lines = out_lines
            Path(cfg_path).write_text("\n".join(lines) + "\n", encoding="utf-8")
            persisted = True
            if payload.get("restart"):
                do_service_control(target, "restart", return_only=True)
        except OSError as exc:
            failures.append(f"配置文件未能保存：{exc}")

    if failures:
        saved = "、".join(name for name, _ in applied) or "无"
        persistence = "；已写入配置文件" if persisted else ""
        fail("；".join(failures) + f"。确认运行时生效的参数：{saved}{persistence}", 502)
    return {"applied": len(applied), "persisted": persisted}


def do_service_control(target, action, return_only=False):
    if action not in ("start", "stop", "restart"):
        fail("只支持 start / stop / restart")
    src = target.get("source")
    if src == "docker":
        r = run_cmd(["docker", action, target["name"]], timeout=60)
        if r.returncode != 0:
            fail((r.stderr or r.stdout or f"容器 {action} 失败").strip(), 502)
        info = inspect_docker(target["name"])
        st = ((info or {}).get("State") or {}).get("Status") or "unknown"
        res = {"mode": "docker", "name": target["name"], "status": st}
        return res if return_only else res
    unit = target.get("unit") or target["name"]
    if not re.match(r"^[A-Za-z0-9_.@-]{1,80}$", unit):
        fail("服务名不合法")
    r = run_cmd(["systemctl", action, unit], timeout=60)
    if r.returncode != 0:
        fail((r.stderr or r.stdout or f"服务 {action} 失败").strip(), 502)
    st = run_cmd(["systemctl", "is-active", unit], timeout=10).stdout.strip() or "unknown"
    return {"mode": "systemd", "name": unit, "status": st}


def backup_engine(path):
    if path.is_symlink() or not path.is_file():
        return None
    with path.open("rb") as source:
        header = source.read(2048)
    if header.startswith(b"-- zOps backup v1 mysql ") or any(marker in header for marker in
            (b"-- MySQL dump ", b"-- MariaDB dump ", b"-- Current Database: `")):
        return "mysql"
    if header.startswith(b"-- zOps backup v1 postgres ") or b"-- PostgreSQL database dump" in header:
        return "postgres"
    return None


def do_backups_list(payload, engine=None):
    db_filter = (payload.get("database") or "").strip()
    if not os.path.isdir(BACKUP_DIR):
        return []
    out = []
    for p in Path(BACKUP_DIR).glob("*.sql"):
        if p.is_symlink() or not p.is_file():
            continue
        if db_filter and not p.name.startswith(db_filter + "-"):
            continue
        try:
            if engine is not None and backup_engine(p) != engine:
                continue
            st = p.stat()
        except FileNotFoundError:
            continue
        out.append({"name": p.name, "size": st.st_size, "mtime": int(st.st_mtime)})
    out.sort(key=lambda x: x["mtime"], reverse=True)
    return out


def do_backup_create(target, info, payload):
    dbn = (payload.get("database") or "").strip()
    if not EXISTING_DB_RE.fullmatch(dbn):
        fail("库名不合法")
    engine = target["engine"]
    docker = target.get("source") == "docker"
    connection = []
    if engine == "mysql":
        user, pw, _ = resolve_mysql_creds(target, info)
        if docker:
            programs = ["mysqldump", "mariadb-dump"]
        else:
            binary = shutil.which("mysqldump") or shutil.which("mariadb-dump")
            if not binary:
                fail("主机未安装 mysqldump", 502)
            programs = [binary]
            connection = ["-h", "127.0.0.1", "-P", str(target.get("port") or 3306)]
        options = connection + ["-u", user or "root", "--single-transaction", "--routines", "--events", dbn]
    elif engine == "postgres" and docker:
        user = target.get("dbUser") or docker_env_map(info).get("POSTGRES_USER") or "postgres"
        pw = target.get("dbPassword")
        if pw is None:
            pw = docker_env_map(info).get("POSTGRES_PASSWORD")
        programs = ["pg_dump"]
        options = ["-U", user, dbn]
    else:
        fail("宿主机 PostgreSQL 备份请先配置 pg_dump" if engine == "postgres" else "当前引擎暂不支持逻辑 SQL 备份")

    directory = Path(BACKUP_DIR)
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    final = directory / f"{dbn}-{stamp}-{uuid.uuid4().hex[:12]}.sql"
    # A hard-killed helper may leave an unpublished file. Normal dumps time out after five minutes.
    for old in directory.glob(".opsmind-dump-*.part"):
        try:
            if old.stat().st_mtime < (datetime.now() - timedelta(days=1)).timestamp():
                old.unlink()
        except FileNotFoundError:
            pass
    temporary = tempfile.NamedTemporaryFile(dir=directory, prefix=".opsmind-dump-", suffix=".part", delete=False)
    try:
        with temporary as fp:
            for program in programs:
                fp.seek(0)
                fp.truncate()
                header = f"-- zOps backup v1 {engine} {dbn}\n".encode("ascii")
                fp.write(header)
                fp.flush()
                with client_login(target, pw, program, options) as cmd:
                    r = subprocess.run(cmd, stdout=fp, stderr=subprocess.PIPE, timeout=300)
                if r.returncode == 0:
                    if fp.tell() <= len(header):
                        fail("备份工具未输出数据", 502)
                    break
                err = (r.stderr or b"").decode("utf-8", errors="replace").strip()
                if program == programs[-1] or "not found" not in err.lower():
                    fail(err or "备份失败", 502)
            fp.write(b"\n-- zOps backup complete\n")
            fp.flush()
            os.fsync(fp.fileno())
        os.replace(temporary.name, final)
    except subprocess.TimeoutExpired:
        fail("备份超时，未发布备份文件", 504)
    except OSError as exc:
        fail(f"备份写入失败：{exc}", 502)
    finally:
        Path(temporary.name).unlink(missing_ok=True)
    return do_backups_list({"database": payload.get("filterDatabase", dbn)}, engine)


def validate_restore_file(fp, database):
    # Catalog names can be renamed; the source must come from the dump itself.
    first = fp.readline(256)
    marker = re.fullmatch(rb"-- zOps backup v1 (mysql|postgres) ([A-Za-z0-9_$-]+)\r?\n", first)
    if marker:
        if marker[1] != b"mysql":
            fail("只能导入 MySQL 备份")
        source = marker[2].decode("ascii")
        fp.seek(max(0, fp.seek(0, os.SEEK_END) - 64))
        if not fp.read().rstrip().endswith(b"\n-- zOps backup complete"):
            fail("备份缺少完成标记，已停止导入")
    else:
        fp.seek(0)
        head = fp.read(65536)
        # Legacy platform backups used mysqldump --databases, which emits this header and USE.
        current = re.search(rb"(?m)^-- Current Database: `([A-Za-z0-9_$-]+)`\r?$", head)
        use = re.search(rb"(?m)^USE `([A-Za-z0-9_$-]+)`;\r?$", head)
        if not current or not use or current[1] != use[1]:
            fail("无法确认旧备份的来源数据库，已停止导入")
        fp.seek(max(0, fp.seek(0, os.SEEK_END) - 512))
        if not re.search(rb"(?m)^-- Dump completed(?: on [^\r\n]*)?\s*\Z", fp.read()):
            fail("旧备份缺少完成标记，已停止导入")
        source = use[1].decode("ascii")
        if source == database:
            # Bound memory even when extended INSERT statements are many megabytes long.
            fp.seek(0)
            starts_line = True
            selectors = {b"-- Current Database: `" + use[1] + b"`", b"USE `" + use[1] + b"`;"}
            for part in iter(lambda: fp.readline(65536), b""):
                if starts_line and part.startswith((b"-- Current Database:", b"USE ")):
                    if part.rstrip(b"\r\n") not in selectors:
                        fail("备份包含其他数据库，已停止导入")
                starts_line = part.endswith(b"\n")
    if source != database:
        fail(f"备份来自 {source}，仅允许恢复到同名数据库")
    fp.seek(0)


def do_backup_restore(target, info, payload):
    fname = (payload.get("file") or "").strip()
    dbn = (payload.get("database") or "").strip()
    if not BACKUP_FILE_RE.fullmatch(fname) or not EXISTING_DB_RE.fullmatch(dbn):
        fail("备份文件名或目标库名不合法")
    fpath = os.path.join(BACKUP_DIR, fname)
    if not os.path.isfile(fpath):
        fail("备份文件不存在", 404)
    if target["engine"] != "mysql":
        fail("目前仅支持导入 MySQL SQL 备份")
    user, pw, _ = resolve_mysql_creds(target, info)
    if target.get("source") == "docker":
        cmd = ["docker", "exec", "-i", target["name"]]
        for binary in ("mysql", "mariadb"):
            # 先确定客户端再读备份，导入失败后不能用另一客户端重放 SQL。
            r = subprocess.run([*cmd, binary, "--version"], stdin=subprocess.DEVNULL,
                               stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=15)
            if r.returncode == 0:
                with open(fpath, "rb") as fp:
                    validate_restore_file(fp, dbn)
                    with client_login(target, pw, binary, ["-u", user or "root", dbn]) as restore:
                        r = subprocess.run(restore, stdin=fp, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=300)
                break
        if r.returncode != 0:
            fail((r.stderr or r.stdout or b"").decode("utf-8", errors="replace").strip() or "导入失败", 502)
    else:
        mysql_bin = shutil.which("mysql") or shutil.which("mariadb")
        if not mysql_bin:
            fail("主机未安装 mysql 客户端", 502)
        args = ["-h", "127.0.0.1", "-P", str(target.get("port") or 3306), "-u", user or "root", dbn]
        with open(fpath, "rb") as fp, client_login(target, pw, mysql_bin, args) as cmd:
            validate_restore_file(fp, dbn)
            r = subprocess.run(cmd, stdin=fp, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=300)
        if r.returncode != 0:
            fail((r.stderr or r.stdout or b"").decode("utf-8", errors="replace").strip() or "导入失败", 502)
    return do_backups_list({"database": payload.get("filterDatabase") or ""}, target["engine"])


def do_backup_delete(payload, engine):
    fname = (payload.get("file") or "").strip()
    if not BACKUP_FILE_RE.match(fname):
        fail("备份文件名不合法")
    fpath = os.path.join(BACKUP_DIR, fname)
    if os.path.lexists(fpath):
        if backup_engine(Path(fpath)) != engine:
            fail("备份不属于当前数据库引擎或格式无法识别")
        os.remove(fpath)
    return do_backups_list({"database": payload.get("filterDatabase") or ""}, engine)


def do_redis_command(target, info, payload):
    raw = (payload.get("command") or "").strip()
    if not raw or len(raw) > 512:
        fail("请输入有效的 Redis 命令")
    import shlex
    try:
        tokens = shlex.split(raw)
    except ValueError:
        fail("命令引号未闭合")
    if not tokens:
        fail("命令不能为空")
    head = tokens[0].upper()
    if head not in SAFE_REDIS_CMDS:
        fail(f"控制台仅放行只读检查命令（如 INFO / DBSIZE / KEYS / GET / CONFIG GET），已拒绝 {head}；如需写操作请打开终端")
    if head == "CONFIG" and (len(tokens) != 3 or tokens[1].upper() != "GET" or tokens[2].lower() not in {"maxmemory", "maxmemory-policy", "timeout", "databases"}):
        fail("只读控制台仅展示非敏感的内存、超时和库数量配置")
    if head == "CLIENT" and (len(tokens) < 2 or tokens[1].upper() != "LIST"):
        fail("CLIENT 仅允许 LIST")
    if head == "SLOWLOG" and (len(tokens) < 2 or tokens[1].upper() not in ("GET", "LEN")):
        fail("SLOWLOG 仅允许 GET / LEN")
    ok_r, out, err = redis_exec(target, info, tokens)
    if not ok_r:
        fail(err or "命令执行失败", 502, authRequired=is_auth_error(err))
    return {"output": out}


def do_tables(target, info, payload):
    dbn = (payload.get("database") or "").strip()
    if not EXISTING_DB_RE.match(dbn):
        fail("库名不合法")
    if target["engine"] == "mysql":
        ok_t, out, err = mysql_exec(target, info, "SHOW TABLES", database=dbn)
        if not ok_t:
            fail(err or "读取表列表失败", 502)
        return [ln.strip() for ln in out.splitlines() if ln.strip()]
    if target["engine"] == "postgres":
        ok_t, out, err = pg_exec(target, info, "SELECT tablename FROM pg_tables WHERE schemaname = 'public' ORDER BY 1", database=dbn)
        if not ok_t:
            fail(err or "读取表列表失败", 502)
        return [ln.strip() for ln in out.splitlines() if ln.strip()]
    fail("当前引擎不支持表浏览")


def do_readonly_query(target, info, payload):
    sql = (payload.get("sql") or "").strip()
    dbn = (payload.get("database") or "").strip() or None
    if dbn and not EXISTING_DB_RE.match(dbn):
        fail("库名不合法")
    if target["engine"] == "mysql":
        script = "SET SESSION TRANSACTION READ ONLY; " + sql
        ok_q, out, err = mysql_exec(target, info, script, database=dbn, batch=True, skip_names=False)
        if not ok_q:
            fail(err or "查询失败", 502)
        lines = [ln for ln in out.splitlines() if ln.strip()]
        if not lines:
            return {"engine": "mysql", "columns": [], "rows": [], "rowCount": 0, "truncated": False, "raw": ""}
        cols = lines[0].split("\t")
        rows = []
        truncated = False
        for ln in lines[1:]:
            if len(rows) >= 500:
                truncated = True
                break
            cells = ln.split("\t")
            rows.append([cells[i] if i < len(cells) else "" for i in range(len(cols))])
        return {"engine": "mysql", "columns": cols, "rows": rows, "rowCount": len(rows), "truncated": truncated, "raw": ""}
    if target["engine"] == "postgres":
        ok_q, out, err = pg_exec(target, info, sql, database=dbn or "postgres")
        if not ok_q:
            fail(err or "查询失败", 502)
        all_lines = [ln for ln in out.splitlines() if ln.strip()]
        rows = [[ln] for ln in all_lines[:500]]
        return {"engine": "postgres", "columns": ["result"], "rows": rows, "rowCount": len(rows), "truncated": len(all_lines) > 500, "raw": ""}
    fail("当前引擎不支持 SQL 查询")


def main():
    raw_in = sys.stdin.read().strip()
    if not raw_in:
        fail("缺少请求载荷")
    try:
        req = json.loads(base64.b64decode(raw_in).decode("utf-8"))
    except Exception:
        fail("请求载荷解析失败")

    action = req.get("action") or ""
    target = req.get("target") or {}
    payload = req.get("payload") or {}
    info = inspect_docker(target.get("name")) if target.get("source") == "docker" else None

    if action == "overview":
        ok(do_overview(target, info))
    elif action in ("load", "database_loads"):
        try:
            ok(do_load(target, info, payload.get("registeredPort"), action == "database_loads"))
        except subprocess.TimeoutExpired:
            fail("读取数据库负载超时", 504)
        except (TypeError, ValueError, OSError):
            fail("数据库负载响应格式异常或客户端不可用", 502)
    elif action == "status":
        ok(do_status(target, info))
    elif action == "variables":
        ok(do_variables(target, info))
    elif action == "config_read":
        ok(do_config_read(target, info))
    elif action == "config_save":
        ok(do_config_save(target, info, payload.get("content") or "", bool(payload.get("restart")), payload.get("revision")))
    elif action == "logs":
        ok(do_logs(target, info, payload.get("tail", 100), bool(payload.get("timestamps"))))
    elif action == "slow_logs":
        ok(do_slow_logs(target, info, payload.get("tail", 200)))
    elif action == "users":
        ok(do_users(target, info))
    elif action == "create_database":
        ok(do_create_database(target, info, payload))
    elif action == "drop_database":
        ok(do_drop_database(target, info, payload))
    elif action == "create_user":
        ok(do_create_user(target, info, payload))
    elif action == "update_user":
        ok(do_update_user(target, info, payload))
    elif action == "drop_user":
        ok(do_drop_user(target, info, payload))
    elif action == "grant_add":
        ok(do_grant_change(target, info, payload, revoke=False))
    elif action == "grant_revoke":
        ok(do_grant_change(target, info, payload, revoke=True))
    elif action == "remote_access":
        ok(do_remote_access(target, info, payload))
    elif action == "root_password":
        ok(do_root_password(target, info, payload))
    elif action == "update_variables":
        ok(do_update_variables(target, info, payload))
    elif action == "service_control":
        ok(do_service_control(target, payload.get("operation")))
    elif action == "backups_list":
        ok(do_backups_list(payload, target["engine"]))
    elif action == "backup_create":
        ok(do_backup_create(target, info, payload))
    elif action == "backup_restore":
        ok(do_backup_restore(target, info, payload))
    elif action == "backup_delete":
        ok(do_backup_delete(payload, target["engine"]))
    elif action == "redis_exec":
        ok(do_redis_command(target, info, payload))
    elif action == "tables":
        ok(do_tables(target, info, payload))
    elif action == "readonly_query":
        ok(do_readonly_query(target, info, payload))
    else:
        fail(f"未知操作: {action}")


if __name__ == "__main__":
    main()
