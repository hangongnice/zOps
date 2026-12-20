"""Manage OpsMind website-cluster vhosts in an existing Nginx HTTP conf.d include."""
import base64
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import hashlib
import http.client
import ipaddress
import json
import os
from pathlib import Path
import re
import shlex
import shutil
import socket
import stat
import subprocess
import sys
import tempfile
import time
import uuid


CONTROL = "/.opsmind-cluster-revision"
VERSION = "/opsmind-release-id.txt"
OWNER = "# OpsMind website cluster v1 "
PORT = {"relay": "nodePort", "gateway": "listenPort", "origin": "targetPort"}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def fields(value, expected):
    require(isinstance(value, dict) and set(value) == set(expected.split()), "集群请求字段无效")


def address(value):
    require(isinstance(value, str), "节点地址必须为 IPv4")
    ip = ipaddress.IPv4Address(value)
    require(not (ip.is_unspecified or ip.is_multicast or ip.is_link_local or int(ip) == 0xffffffff),
            "节点地址必须为单播 IPv4")
    return str(ip)


def port(value):
    require(type(value) is int and 1 <= value <= 65535, "端口无效")


def canonical_id(value):
    require(isinstance(value, str) and str(uuid.UUID(value)) == value, "标识必须是规范的小写 UUID")


def validate(req):
    require(isinstance(req, dict), "集群请求必须为对象")
    action, role = req.get("action"), req.get("role")
    if action == "source":
        fields(req, "action backendIp")
        address(req["backendIp"])
        return
    require(role in PORT, "不支持的集群角色")
    if action in ("probe", "remove"):
        require(role == "gateway" or (role == "relay" and action == "remove"), "不支持查询或撤下此角色")
        optional = " requestId" if role == "relay" else ""
        if role == "gateway" and action == "remove" and "expectedRequestId" in req:
            optional = " expectedRequestId"
        fields(req, "action role clusterId" + optional)
    else:
        require(action == "apply", "不支持的集群操作")
        extra = {"origin": "targetId targetPort",
                 "relay": "requestId targetId runId digest listenIp nodePort sourceIp",
                 "gateway": "requestId expectedRequestId digest listenPort domain members"}[role]
        fields(req, "action role clusterId " + extra)
        port(req[PORT[role]])
    for key in ("clusterId", "requestId", "targetId", "runId", "expectedRequestId"):
        if key in req and not (key == "expectedRequestId" and req[key] is None and action == "apply"):
            canonical_id(req[key])
    if "digest" in req:
        require(isinstance(req["digest"], str) and re.fullmatch("[0-9a-f]{64}", req["digest"]), "业务包摘要无效")
    for key in ("listenIp", "sourceIp"):
        if key in req:
            address(req[key])
    if "members" in req:
        domain, members = req["domain"], req["members"]
        require(isinstance(domain, str) and len(domain) <= 253 and (not domain or
                all(re.fullmatch(r"[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?", part)
                    for part in domain.split("."))), "入口域名无效")
        require(isinstance(members, list) and 2 <= len(members) <= 32, "集群需要 2 至 32 个节点")
        for node in members:
            fields(node, "address nodePort healthPath")
            ip = address(node["address"])
            port(node["nodePort"])
            hp = node["healthPath"]
            require(isinstance(hp, str) and re.fullmatch(r"/[A-Za-z0-9_./~-]{0,158}", hp)
                    and not hp.startswith("//") and ".." not in hp.split("/") and hp != CONTROL, "健康路径无效")
            require(not (req["listenPort"] == node["nodePort"] and source_ip(ip) == ip), "入口不可指向自身")
        require(len({(n["address"], n["nodePort"]) for n in members}) == len(members), "节点地址与端口不能重复")


def source_ip(remote):
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as sock:
        sock.connect((remote, 9))
        return sock.getsockname()[0]


def key(req):
    if req["role"] == "origin":
        return "origin-" + req["targetId"]
    suffix = "-" + req["requestId"] if req["role"] == "relay" else ""
    return req["role"] + "-" + req["clusterId"] + suffix


def encoded(req):
    return json.dumps(req, sort_keys=True, separators=(",", ":"), ensure_ascii=True)


def revision(req):
    return hashlib.sha256(encoded(req).encode("ascii")).hexdigest()


def version_host(req):
    return "r-" + req["requestId"] + ".opsmind.invalid"


def endpoint(req):
    return req.get("listenIp", "127.0.0.1"), req[PORT[req["role"]]]


def host_header(req):
    return version_host(req) if req["role"] == "relay" else (req.get("domain") or "localhost")


def quoted_path(path):
    text = Path(path).as_posix()
    require(not re.search(r'["$\r\n\\]', text), "Nginx 配置目录名称无效")
    return '"' + text + '"'


def fetch(ip, number, host, path, local_ip=None, timeout=2.5):
    conn = http.client.HTTPConnection(ip, number, timeout=timeout, source_address=(local_ip, 0) if local_ip else None)
    try:
        conn.request("GET", path, headers={"Host": host, "Connection": "close", "Cache-Control": "no-cache"})
        response = conn.getresponse()
        return response.status, response.read(128)
    finally:
        conn.close()


def checked_response(ip, number, host, path, expected=None):
    status, body = fetch(ip, number, host, path)
    require(200 <= status < 300, f"{ip}:{number} {path} 返回 HTTP {status}")
    if expected is not None:
        require(body == expected.encode("ascii"), f"{ip}:{number} 版本标识不匹配")


def check_members(req, strict=True):
    def check(node):
        ip, number = node["address"], node["nodePort"]
        try:
            checked_response(ip, number, version_host(req), VERSION, req["digest"])
            checked_response(ip, number, version_host(req), node["healthPath"])
        except (ValueError, OSError, http.client.HTTPException) as e:
            return f"节点 {ip}:{number} 验收失败：{e}"
        return None
    with ThreadPoolExecutor(max_workers=min(8, len(req["members"]))) as pool:
        errors = [e for e in pool.map(check, req["members"]) if e]
    if strict and errors:
        raise ValueError(errors[0])
    return len(req["members"]) - len(errors), errors


def trusted(path, directory=False):
    st = path.lstat()
    require((stat.S_ISDIR if directory else stat.S_ISREG)(st.st_mode), "托管路径含链接或类型不符")
    if os.name == "posix":
        require(st.st_uid == os.geteuid() and not st.st_mode & 0o022, "托管路径归属或权限异常")


def atomic(path, text):
    with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", newline="\n", dir=path.parent,
                                     prefix=".opsmind-write-", delete=False) as handle:
        tmp = Path(handle.name)
        try:
            handle.write(text)
            handle.flush()
            os.fsync(handle.fileno())
        except BaseException:
            handle.close()
            tmp.unlink(missing_ok=True)
            raise
    try:
        os.replace(tmp, path)
    finally:
        tmp.unlink(missing_ok=True)


@contextmanager
def mutex(path):
    if os.path.lexists(path):
        trusted(path)
    with path.open("a+b") as handle:
        if os.name == "nt":
            import msvcrt
            if not path.stat().st_size:
                handle.write(b"0")
                handle.flush()
            handle.seek(0)
            msvcrt.locking(handle.fileno(), msvcrt.LK_LOCK, 1)
        else:
            import fcntl
            fcntl.flock(handle.fileno(), fcntl.LOCK_EX)
        yield


class WebsiteNginx:
    def __init__(self, config_dir=Path("/etc/nginx/conf.d"), releases=Path("/opt/opsmind-publish"),
                 command=None):
        self.conf = Path(config_dir)
        self.releases = Path(releases)
        self.command = command or [shutil.which("nginx") or "/usr/sbin/nginx", "-c", "/etc/nginx/nginx.conf"]
        self._peer = None

    def peer_address(self):
        if self._peer is None:
            build = subprocess.run([self.command[0], "-V"], capture_output=True, timeout=10, check=True)
            self._peer = "$realip_remote_addr" if b"--with-http_realip_module" in build.stderr else "$remote_addr"
        return self._peer

    def nginx(self, *flags):
        result = subprocess.run([*self.command, *flags], stdin=subprocess.DEVNULL, capture_output=True, timeout=15)
        require(result.returncode == 0, "Nginx " + " ".join(flags) + " 失败，请检查本机 Nginx 错误日志")
        return result.stdout.decode("utf-8", "replace")

    def file(self, req):
        return self.conf / ("opsmind-website-" + key(req) + ".conf")

    def old(self, path):
        if not os.path.lexists(path):
            return None
        trusted(path)
        lines = path.read_text(encoding="utf-8").splitlines()
        require(len(lines) >= 2 and lines[0] == OWNER + path.name and lines[1].startswith("# request "),
                "同名配置不属于 OpsMind，拒绝修改")
        req = json.loads(lines[1][10:])
        validate(req)
        require(self.file(req) == path and req["action"] == "apply", "配置归属标记不匹配")
        require(path.read_text(encoding="utf-8") == self.config(req), "托管配置已被外部修改，拒绝覆盖")
        return req

    def config(self, req):
        role = req["role"]
        ip, number = endpoint(req)
        host = host_header(req)
        blocks = [OWNER + self.file(req).name, "# request " + encoded(req)]
        if role == "gateway":
            upstream = "opsmind_" + uuid.UUID(req["clusterId"]).hex
            blocks.extend(["upstream " + upstream + " {"] + [
                f'    server {n["address"]}:{n["nodePort"]} max_fails=1 fail_timeout=5s;'
                for n in req["members"]] + ["}"])
        addr = "0.0.0.0" if role == "gateway" else ip
        # An exact anchored regex avoids a global server_names_hash_bucket_size change for the long revision name.
        name = "~^" + host.replace(".", "[.]") + "$" if role == "relay" else (req.get("domain") or "_")
        blocks += ["server {", f"    listen {addr}:{number};", f"    server_name {name};"]
        if role == "relay" or req.get("domain"):
            blocks.append(f'    if ($host != "{host.lower()}") {{ return 404; }}')
        blocks += ["    location = " + CONTROL + " {",
                   f'        if ({self.peer_address()} != "{ip}") {{ return 403; }}',
                   f'        return 200 "{revision(req)}";', "    }"]
        if role == "gateway":
            blocks += ["    location / {", f"        proxy_pass http://{upstream};",
                       f"        proxy_set_header Host {version_host(req)};",
                       '        proxy_set_header X-Forwarded-For "";',
                       '        proxy_set_header X-Real-IP "";',
                       '        proxy_set_header Forwarded "";',
                       "        proxy_connect_timeout 2s;", "        proxy_read_timeout 15s;",
                       "        proxy_next_upstream error timeout invalid_header http_500 http_502 http_503 http_504;",
                       "        proxy_next_upstream_timeout 12s;", "    }"]
        else:
            site = self.releases / req["targetId"] / req.get("runId", "current") / "site"
            blocks += ["    root " + quoted_path(site) + ";", "    index index.html;", "    absolute_redirect off;",
                       "    autoindex off;", "    location / {"]
            if role == "relay":
                # The TCP peer remains authoritative even when the global HTTP configuration trusts a real-IP header.
                blocks += [f'        if ({self.peer_address()} != "{req["sourceIp"]}") {{ return 403; }}']
            blocks += ["        try_files $uri $uri/ =404;", "    }"]
        return "\n".join(blocks + ["}", ""])

    def check_site(self, req):
        root = self.releases / req["targetId"]
        run = root / req["runId"]
        proof = root / (req["runId"] + ".json")
        marker = run / "site" / VERSION[1:]
        for directory in (self.releases, root, run, run / "site"):
            trusted(directory, True)
        for path in (proof, marker, run / "site/index.html"):
            trusted(path)
        require(json.loads(proof.read_text(encoding="utf-8")).get("status") == "SUCCESS",
                "节点尚未完成该运行的业务验收")
        require(marker.read_text(encoding="ascii") == req["digest"], "已验收节点的不可变版本标识不匹配")

    def dumps(self):
        chunks = re.split(r"(?m)^# configuration file (.+?):\r?$", self.nginx("-T"))
        require(len(chunks) > 2, "无法检查 Nginx 的已加载配置")
        return {Path(chunks[i]).resolve(): chunks[i+1] for i in range(1, len(chunks)-1, 2)}

    @staticmethod
    def listeners(text):
        # nginx -T lists each included file separately; tokenizing also handles inline server blocks.
        lexer = shlex.shlex(text, posix=True, punctuation_chars="{};")
        lexer.whitespace_split = True
        start = True
        for token in lexer:
            if start and token == "listen":
                sock = next(lexer, "")
                if not sock.startswith("unix:"):
                    port_value = sock.rsplit(":", 1)[-1]
                    yield int(port_value) if port_value.isdigit() else 80
            start = token[-1:] in ("{", "}", ";")

    def ensure_available(self, req, previous, dump):
        path, number = self.file(req), endpoint(req)[1]
        shared = previous is not None and endpoint(req) == endpoint(previous)
        for other, contents in dump.items():
            if other == path.resolve() or number not in self.listeners(contents):
                continue
            sibling = None
            if (req["role"] == "relay" and other.parent == self.conf.resolve()
                    and other.name.startswith("opsmind-website-relay-")):
                sibling = self.old(other)
            require(sibling is not None and sibling["role"] == "relay" and endpoint(sibling) == endpoint(req),
                    f"端口 {number} 已被其他 Nginx 配置占用")
            require(version_host(sibling) != version_host(req), "同一监听端口已有相同的节点版本域名")
            shared = True
        if not shared:
            with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as test:
                if os.name == "nt":
                    test.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
                else:
                    test.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
                try:
                    test.bind(("0.0.0.0" if req["role"] == "gateway" else endpoint(req)[0], number))
                    test.listen(1)
                except OSError as e:
                    raise ValueError(f"监听地址或端口 {number} 已占用或不可用") from e

    def active(self, req):
        ip, number = endpoint(req)
        try:
            status, body = fetch(ip, number, host_header(req), CONTROL, local_ip=ip, timeout=.45)
        except (OSError, http.client.HTTPException):
            return False
        return status == 200 and body == revision(req).encode("ascii")

    def wait_active(self, req, expected):
        deadline = time.monotonic() + 5
        while time.monotonic() < deadline:
            if self.active(req) == expected:
                return
            time.sleep(.10)
        raise ValueError("Nginx 未按预期启用或撤下指定版本的配置")

    def sync(self, path, desired, other, verify_business=False):
        if desired is None:
            path.unlink(missing_ok=True)
        else:
            atomic(path, self.config(desired))
        dump = self.dumps()
        require((path.resolve() in dump) == (desired is not None), "Nginx 主配置未按预期加载 conf.d 片段")
        self.nginx("-t")
        self.nginx("-s", "reload")
        if desired is None:
            self.wait_active(other, False)
        else:
            self.wait_active(desired, True)
            if verify_business and desired["role"] == "gateway":
                self.verify_gateway(desired)

    def verify_gateway(self, req):
        check_members(req)
        ip, number = endpoint(req)
        checked_response(ip, number, host_header(req), VERSION, req["digest"])
        checked_response(ip, number, host_header(req), "/")

    def rollback(self, path, pending, old, new):
        self.sync(path, old, new)
        pending.unlink()

    def transact(self, path, pending, old, new):
        atomic(pending, encoded({"old": old, "new": new}))
        try:
            self.sync(path, new, old, verify_business=True)
        except Exception:
            self.rollback(path, pending, old, new)
            raise
        pending.unlink()

    def run(self, req):
        validate(req)
        if req["action"] == "source":
            return {"sourceIp": source_ip(req["backendIp"])}
        trusted(self.conf, True)
        with mutex(self.conf / ".opsmind-website.lock"):
            path = self.file(req)
            # One Nginx reload activates all snippets, including one left by another interrupted cluster request.
            pending = self.conf / ".opsmind-website.pending"
            if os.path.lexists(pending):
                trusted(pending)
                interrupted = json.loads(pending.read_text(encoding="utf-8"))
                old, new = interrupted["old"], interrupted["new"]
                require(old is not None or new is not None, "事务缺少配置归属")
                validate(old or new)
                affected = self.file(old or new)
                for spec in (old, new):
                    if spec is not None:
                        validate(spec)
                        require(self.file(spec) == affected, "事务标记与配置归属不一致")
                require(self.old(affected) in (old, new, None), "中断事务的配置已被独立修改")
                self.rollback(affected, pending, old, new)
            old = self.old(path)
            if req["action"] == "remove":
                if not old:
                    return {"removed": False, "present": False}
                require(not req.get("expectedRequestId") or req["expectedRequestId"] == old["requestId"],
                        "入口当前版本已改变，拒绝撤下")
                self.transact(path, pending, old, None)
                return {"removed": True, "present": False}
            if req["action"] == "probe":
                if old is None:
                    return {"present": False}
                self.wait_active(old, True)
                count, issues = check_members(old, strict=False)
                try:
                    checked_response(*endpoint(old), host_header(old), VERSION, old["digest"])
                    checked_response(*endpoint(old), host_header(old), "/")
                except (ValueError, OSError, http.client.HTTPException) as e:
                    issues.append(str(e))
                return {"present": True, "requestId": old["requestId"], "digest": old["digest"],
                        "verifiedNodes": count, "healthy": not issues, "error": "；".join(issues)}
            if req["role"] == "relay":
                self.check_site(req)
                require(old is None or old == req, "同一发布请求已绑定其他不可变版本或节点配置")
            if req["role"] == "gateway":
                if old and old["requestId"] == req["requestId"]:
                    require({**req, "expectedRequestId": old["expectedRequestId"]} == old,
                            "同一入口请求不能绑定其他配置")
                    req = old
                else:
                    require((old["requestId"] if old else None) == req["expectedRequestId"],
                            "入口当前版本已改变，拒绝覆盖")
            if req["role"] == "origin":
                if old:
                    require(old["targetPort"] == req["targetPort"], "此发布环境已绑定其他本机业务端口")
                    req = old
                else:
                    try:
                        with socket.create_connection(endpoint(req), timeout=1):
                            return {"managed": False}
                    except (ConnectionRefusedError, TimeoutError):
                        pass
            if old != req or not self.active(req):
                if req["role"] == "gateway":
                    check_members(req)
                self.ensure_available(req, old, self.dumps())
                self.transact(path, pending, old, req)
            elif req["role"] == "gateway":
                self.verify_gateway(req)
            if req["role"] == "gateway":
                return {"present": True, "requestId": req["requestId"], "digest": req["digest"],
                        "verifiedNodes": len(req["members"]), "healthy": True}
            return {"versionHost": version_host(req)} if req["role"] == "relay" else {"managed": True}


def unique_keys(pairs):
    out = dict(pairs)
    require(len(out) == len(pairs), "集群请求含重复字段")
    return out


if __name__ == "__main__":
    try:
        require(len(sys.argv) == 2 and len(sys.argv[1]) <= 32768, "集群参数长度无效")
        payload = json.loads(base64.b64decode(sys.argv[1], validate=True).decode("utf-8"), object_pairs_hook=unique_keys)
        print(json.dumps({"ok": True, **WebsiteNginx().run(payload)}))
    except Exception as e:
        print(json.dumps({"ok": False, "error": str(e)[:320]}))
        sys.exit(1)
