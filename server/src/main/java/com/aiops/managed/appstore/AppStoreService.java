package com.aiops.managed.appstore;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 应用商店：按内置清单把应用部署成 docker compose 项目。
 *
 * <h3>为什么用 compose 而不是 docker run</h3>
 * <p>compose 才有「一个项目」的概念：目录、项目名、数据卷、环境变量都在一处，
 * 卸载时 {@code docker compose down} 一条命令收干净。docker run 装出来的容器
 * 散在 docker 里，卸载要自己记住容器名和挂载点。
 *
 * <h3>写通道与审计</h3>
 * <p>部署、启停、卸载全部走 {@link ManagedExecutor}，与网站、文件共享同一条路：
 * 过主机使用权 + 部署授权两道关，命令落审计，失败原样报原因。
 *
 * <h3>平台只动自己建的</h3>
 * <p>应用目录在 {@code /opt/aiops-apps/<key>}，平台生成的 compose 带 {@code aiops-managed}
 * 标记。安装、列表、启停、卸载都以这份标记为准，不看目录在不在：卸载选择保留数据后
 * 目录里只会剩下 {@code data/}，那是用户的数据，不是「装好了」。
 * 没有标记的 compose、目录里的其他内容，一律拒绝覆盖和删除。
 */
@Service
public class AppStoreService {
    private static final Logger log = LoggerFactory.getLogger(AppStoreService.class);

    /**
     * 探测：docker 是否可用 + 已存在哪些平台应用 + 各自装的哪个版本。
     *
     * <p>「装过」的唯一依据是目录里的 compose 带 {@code aiops-managed} 标记，
     * 不是目录存在。卸载保留数据后目录里只剩 {@code data/}，那是用户数据，
     * 不能当成「已安装」——否则页面会一直显示装好、还拦着重装。
     * 目录或 compose 是符号链接时同样不算，避免顺着链接去动外部路径。
     */
    private static final Pattern RUN_ID = Pattern.compile("[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}");
    private static final String READ_EXIT = String.join("\n",
        "result=$(cat \"$r/install.exit\" 2>/dev/null || true)",
        "if [ -z \"$result\" ] && [ -n \"$id\" ]; then",
        "  started=$(cat \"$r/install.started\" 2>/dev/null || echo 0)",
        "  pid=$(cat \"$r/install.pid\" 2>/dev/null || echo 0)",
        "  case \"$started:$pid\" in *[!0-9:]*) started=0; pid=0 ;; esac",
        "  age=$(( $(date +%s) - started ))",
        "  if [ \"$age\" -gt 1980 ] || { [ \"$age\" -gt 10 ] && { [ \"$pid\" -le 1 ] || ! kill -0 \"$pid\" 2>/dev/null; }; }; then result=UNKNOWN; fi",
        "fi");

    static final String PROBE = String.join("\n",
        "echo '@@DOCKER'",
        "docker version --format '{{.Server.Version}}' 2>&1 || true",
        "is_managed() {",
        "  [ -d \"$1\" ] || return 1",
        "  [ -L \"$1\" ] && return 1",
        "  [ -f \"$1/docker-compose.yml\" ] || return 1",
        "  [ -L \"$1/docker-compose.yml\" ] && return 1",
        "  grep -q 'aiops-managed' \"$1/docker-compose.yml\" 2>/dev/null",
        "}",
        "echo '@@DIRS'",
        "for d in " + ComposeTemplate.APP_ROOT + "/*; do",
        "  is_managed \"$d\" || continue",
        "  echo \"$(basename \"$d\")\"",
        "done 2>/dev/null || true",
        "echo '@@TAGS'",
        "for d in " + ComposeTemplate.APP_ROOT + "/*; do",
        "  is_managed \"$d\" || continue",
        "  t=$(grep -o 'image: [^ ]*' \"$d/docker-compose.yml\" 2>/dev/null | head -1 | sed 's/image: //')",
        "  echo \"$(basename \"$d\")|$t\"",
        "done 2>/dev/null || true",
        "echo '@@RUNNING'",
        "docker ps --format '{{.Label \"com.docker.compose.project\"}}' 2>/dev/null || true",
        // 部署状态：0 = 装好了；非 0 = 上次部署失败；running = 还在拉镜像/起容器；
        // ok = 这次改动之前装的，没有进度文件，按装好处理
        "echo '@@INSTALL'",
        "for d in " + ComposeTemplate.APP_ROOT + "/*; do",
        "  is_managed \"$d\" || continue",
        "  n=$(basename \"$d\")",
        "  [ ! -L \"$d/install.run\" ] && [ ! -L \"$d/.runs\" ] || { echo \"$n|UNKNOWN\"; continue; }",
        "  r=\"$d\"; id=$(cat \"$d/install.run\" 2>/dev/null || true)",
        "  if [ -n \"$id\" ]; then case \"$id\" in *[!a-f0-9-]*) echo \"$n|UNKNOWN\"; continue ;; esac; [ \"${#id}\" -eq 36 ] || { echo \"$n|UNKNOWN\"; continue; }; r=\"$d/.runs/$id\"; fi",
        "  if [ -L \"$r\" ] || [ -L \"$r/install.exit\" ] || [ -L \"$r/install.started\" ] || [ -L \"$r/install.pid\" ]; then echo \"$n|UNKNOWN\"; continue; fi",
        READ_EXIT,
        "  if [ -z \"$result\" ]; then if [ -f \"$r/install.log\" ] || [ -n \"$id\" ]; then result=running; else result=ok; fi; fi",
        "  case \"$result\" in running|ok) ;; *[!0-9]*) result=UNKNOWN ;; esac",
        "  echo \"$n|$result|$id\"",
        "done 2>/dev/null || true");

    /** 单条 compose 项目状态查询；{@code @@PS} 后跟项目名。 */
    static final String PS_PREFIX = "docker compose -p ";

    private final ManagedExecutor exec;

    public AppStoreService(ManagedExecutor exec) {
        this.exec = exec;
    }

    // ==================== 读 ====================

    /**
     * 列出内置应用与它们在这台主机上的安装状态。
     *
     * <p>docker 读不到时仍然返回清单，只是 {@code dockerAvailable=false} —— 让用户
     * 能看到「这里有什么可装」，而不是一整页错误。
     */
    public AppStoreModels.State state(Long hostId, String operator) {
        Host h = exec.require(hostId, operator);
        String raw = exec.read(h, operator, "读取应用列表", ManagedSource.APP_STORE, PROBE);

        String dockerRaw = section(raw, "@@DOCKER", "@@DIRS").trim();
        boolean dockerOk = !dockerRaw.isEmpty()
            && !dockerRaw.contains("command not found")
            && !dockerRaw.contains("Cannot connect")
            && !dockerRaw.contains("permission denied");
        List<String> installedDirs = lines(section(raw, "@@DIRS", "@@TAGS"));
        Map<String, String> installedTags = parseTags(section(raw, "@@TAGS", "@@RUNNING"));
        List<String> runningProjects = lines(section(raw, "@@RUNNING", "@@INSTALL"));
        Map<String, String> installStates = parsePairs(section(raw, "@@INSTALL", null));

        List<AppStoreModels.AppView> views = new ArrayList<>();
        for (AppCatalog.App app : AppCatalog.CATALOG) {
            String[] receipt = installStates.getOrDefault(app.key(), "").split("\\|", 2);
            String installState = receipt[0];
            String runId = receipt.length == 2 && RUN_ID.matcher(receipt[1]).matches() ? receipt[1] : null;
            // 目录在、但上次部署失败或还在部署时不算装好 —— 否则卡片会显示「已安装」，容器其实不存在
            boolean installed = installedDirs.contains(app.key())
                && (installState.isEmpty() || "ok".equals(installState) || "0".equals(installState));
            boolean running = installed && runningProjects.contains(app.key());
            List<AppStoreModels.VersionView> versions = new ArrayList<>();
            for (AppCatalog.Version v : AppCatalog.versionsOf(app.key())) {
                versions.add(new AppStoreModels.VersionView(v.tag(), v.label(), v.note()));
            }
            views.add(new AppStoreModels.AppView(
                app.key(), app.name(), app.summary(),
                app.category().name(), app.category().label(),
                String.valueOf(app.containerPort()), app.defaultPort(),
                installed, running, 0, app.note(), versions,
                installed ? installedTags.get(app.key()) : null,
                !installedDirs.contains(app.key()) ? "none" : switch (installState) {
                    case "", "ok" -> "legacy";
                    case "0" -> "done";
                    case "running" -> "running";
                    default -> installState.matches("[0-9]+") ? "failed" : "unknown";
                }, runId, app.envFields()));
        }
        return new AppStoreModels.State(dockerOk,
            dockerOk ? null : (dockerRaw.isEmpty() ? "目标主机上没有安装 docker" : dockerRaw),
            views);
    }

    // ==================== 写 ====================

    /**
     * 部署一个应用。
     *
     * <p>步骤：校验参数 → 生成 compose → 写文件（base64 传输，避开 shell 转义）
     * → {@code docker compose up -d}。任何一步失败都按原样报原因，不留半截状态。
     */
    public AppStoreModels.Installed install(Long hostId, String operator,
                                            String appKey, AppStoreModels.InstallForm form) {
        AppCatalog.App app = AppCatalog.find(appKey);
        if (app == null) {
            throw new BizException(404, "没有这个应用：" + appKey);
        }
        exec.assertWritable(hostId, operator);

        int port = form == null ? app.defaultPort() : form.hostPort();
        // 没传 tag 时用目录里的第一条（默认版本），传了必须是登记过的
        List<AppCatalog.Version> vers = AppCatalog.versionsOf(app.key());
        String tag = form == null || form.tag() == null || form.tag().isBlank()
            ? (vers.isEmpty() ? null : vers.get(0).tag())
            : form.tag().trim();
        if (tag == null) {
            throw new BizException(500, app.name() + " 没有配置可用版本");
        }

        Map<String, String> env = new LinkedHashMap<>();
        if (form != null && form.env() != null) {
            for (AppStoreModels.EnvValue e : form.env()) {
                if (e != null && e.key() != null) {
                    env.put(e.key(), e.value());
                }
            }
        }

        AppAdvanced advanced = form == null || form.advanced() == null
            ? AppAdvanced.defaults()
            : form.advanced().toAdvanced();

        String compose = ComposeTemplate.render(app, tag, port, env, advanced);
        String dir = ComposeTemplate.dirOf(app.key());
        String file = ComposeTemplate.composeFileOf(app.key());
        String encoded = Base64.getEncoder().encodeToString(compose.getBytes(StandardCharsets.UTF_8));
        String script = Base64.getEncoder().encodeToString(
            installScript(app, port).getBytes(StandardCharsets.UTF_8));

        // 写文件用 base64：compose 里有引号、花括号、换行，直接 heredoc 会在
        // 边界字符出现在内容里时被提前截断。base64 只有 [A-Za-z0-9+/=]。
        //
        // 部署放到后台跑：拉镜像动辄几分钟，占着一次 HTTP 请求既看不到过程，
        // 也容易被网关超时掐断。输出写进应用目录的 install.log，前端轮询 progress()。
        //
        // 覆盖前先认门：只接管带平台标记的 compose。卸载时保留数据会留下一个
        // 只有 data/ 的目录，那种状态允许重装并直接复用原有数据；除此之外
        // 目录里任何不是平台生成的内容都拒绝覆盖。目录或 compose 是符号链接时
        // 不跟随 —— 跟随等于把文件写到应用目录外面去。
        String runId = java.util.UUID.randomUUID().toString();
        String command = lockCommand(app) + String.join("\n",
            "umask 077",
            "command -v timeout >/dev/null || { echo '主机缺少 timeout' >&2; exit 3; }",
            "d=" + shellQuote(dir), "f=" + shellQuote(file),
            "if [ -L \"$d\" ] || [ -L \"$f\" ]; then echo '应用目录或compose是链接，拒绝写入' >&2; exit 4; fi",
            "for p in data .runs .aiops-managed install.run; do [ ! -L \"$d/$p\" ] || { echo '应用内部路径是链接，拒绝写入' >&2; exit 4; }; done",
            "if [ -e \"$d\" ] && [ ! -d \"$d\" ]; then echo '应用目录被文件占用' >&2; exit 4; fi",
            "if [ -e \"$f\" ]; then",
            "  [ -f \"$f\" ] && grep -q 'aiops-managed' \"$f\" || { echo '未标记compose，拒绝覆盖' >&2; exit 4; }",
            "elif [ -d \"$d\" ] && ! grep -qx 'aiops-managed' \"$d/.aiops-managed\" 2>/dev/null; then",
            "  for e in \"$d\"/* \"$d\"/.[!.]* \"$d\"/..?*; do",
            "    [ -e \"$e\" ] || [ -L \"$e\" ] || continue",
            "    case \"${e##*/}\" in data|install.sh|install.log|install.exit) ;; *) echo '应用目录里有不是平台建的内容，拒绝覆盖' >&2; exit 4 ;; esac",
            "  done",
            "fi",
            "mkdir -p \"$d/.runs\"",
            "r=\"$d/.runs/" + runId + "\"",
            "mkdir \"$r\"",
            "echo " + shellQuote(encoded) + " | base64 -d > \"$r/compose.new\"",
            "mv -f -- \"$r/compose.new\" \"$f\"",
            "echo 'aiops-managed' > \"$r/marker.new\"",
            "mv -f -- \"$r/marker.new\" \"$d/.aiops-managed\"",
            "echo " + shellQuote(script) + " | base64 -d > \"$r/install.sh\"",
            "date +%s > \"$r/install.started\"",
            "echo " + shellQuote(runId) + " > \"$r/current.new\"",
            "mv -f -- \"$r/current.new\" \"$d/install.run\"",
            // FD 9由后台子进程继承，直到安装结束才释放；不是只锁住启动请求。
            "nohup sh \"$r/install.sh\" > /dev/null 2>&1 < /dev/null &",
            "echo '@@STARTED'");

        String summary = "部署应用 " + app.name() + "；版本=" + tag + "；端口=" + port + "；任务=" + runId;
        String output = exec.write(hostId, operator, summary, ManagedSource.APP_STORE, command, 60);
        if (!output.contains("@@STARTED")) throw new BizException(500, "未能启动部署，请检查目标主机上的 docker");
        return new AppStoreModels.Installed(app.key(), app.key(), dir, summary, runId);

    }

    /**
     * 目标机上实际执行的部署脚本。
     *
     * <p>写成脚本再后台执行，而不是拼一串 {@code sh -c}：引号、退出码、时间戳
     * 放在文件里一目了然，也免得 compose 的输出被外壳吞掉。
     */
    static String installScript(AppCatalog.App app, int port) {
        String probe = switch (app.key()) {
            case "mysql" -> "timeout 5 docker exec \"$cid\" sh -c 'MYSQL_PWD=\"$MYSQL_ROOT_PASSWORD\" mysql --protocol=tcp -h127.0.0.1 -uroot -N -e \"SELECT 1\"' 2>/dev/null | grep -qx 1";
            case "redis" -> "timeout 5 docker exec \"$cid\" sh -c 'REDISCLI_AUTH=\"$REDIS_PASSWORD\" redis-cli --raw ping' 2>/dev/null | grep -qx PONG";
            case "postgres" -> "timeout 5 docker exec \"$cid\" pg_isready -h 127.0.0.1 -U postgres";
            case "mariadb" -> "timeout 5 docker exec \"$cid\" healthcheck.sh --connect --innodb_initialized";
            case "rabbitmq" -> "timeout 5 docker exec \"$cid\" rabbitmq-diagnostics -q check_port_connectivity";
            case "frps", "php", "zabbix-proxy", "mongo", "memcached" -> "timeout 3 bash -c ': </dev/tcp/127.0.0.1/" + port + "' 2>/dev/null";
            case "nodejs", "python", "java", "golang", "dotnet", "frpc" -> ":";
            case "meilisearch", "qdrant", "prometheus", "grafana" -> {
                String path = switch (app.key()) {
                    case "meilisearch" -> "/health";
                    case "qdrant" -> "/readyz";
                    case "grafana" -> "/api/health";
                    default -> "/-/ready";
                };
                yield "code=$(curl --noproxy '*' -s --max-time 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:"
                    + port + path + ") && [ \"$code\" = 200 ]";
            }
            case "caddy" -> "code=$(curl --noproxy '*' -s --max-time 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:" + port
                + "/) && { case \"$code\" in 2??|3??|401|403|404) true ;; *) false ;; esac; }";
            default -> "code=$(curl --noproxy '*' -s --max-time 3 -o /dev/null -w '%{http_code}' http://127.0.0.1:" + port
                + "/) && { case \"$code\" in 2??|3??|401|403) true ;; *) false ;; esac; }";
        };
        String scope = probe.equals(":") ? "process" : probe.startsWith("code=") ? "http"
            : probe.contains("/dev/tcp/") ? "tcp" : "query";
        String preUp = "caddy".equals(app.key())
            ? String.join("\n",
                "if [ -L /etc/caddy ] || [ -L /etc/caddy/Caddyfile ] || [ -L /etc/caddy/aiops-sites ]; then echo 'Caddy 配置路径是符号链接，拒绝初始化' >> \"$r/install.log\"; exit 4; fi",
                "mkdir -p /etc/caddy/aiops-sites >> \"$r/install.log\" 2>&1 || { echo '无法创建 /etc/caddy/aiops-sites 目录' >> \"$r/install.log\"; exit 4; }",
                "if [ ! -e /etc/caddy/Caddyfile ]; then printf ':80 {\\n    respond \"Caddy is running\" 200\\n}\\nimport /etc/caddy/aiops-sites/*.caddy\\n' > /etc/caddy/Caddyfile; fi")
            : ":";
        return String.join("\n",
            "#!/bin/sh",
            "r=$(CDPATH= cd -- \"$(dirname -- \"$0\")\" && pwd -P) || exit 1",
            "cd \"$r/../..\" || exit 1",
            "finish() {",
            "  code=$?; trap - EXIT",
            "  echo \"$code\" > \"$r/install.exit.tmp\"",
            "  mv -f -- \"$r/install.exit.tmp\" \"$r/install.exit\"",
            "}",
            "trap finish EXIT",
            "echo $$ > \"$r/install.pid\"",
            "echo '开始部署 " + app.name() + "' > \"$r/install.log\"",
            preUp,
            "timeout --kill-after=10s 1800 docker compose --ansi never --progress plain -p " + app.key()
                + " up -d >> \"$r/install.log\" 2>&1",
            "code=$?",
            "if [ \"$code\" -ne 0 ]; then echo \"部署失败（退出码 $code）\" >> \"$r/install.log\"; exit \"$code\"; fi",
            "echo '正在验收服务' >> \"$r/install.log\"",
            "echo " + scope + " > \"$r/install.check\"",
            "ready() { " + probe + "; }",
            "deadline=$(( $(date +%s) + 120 )); stable=0; last=''",
            "while [ \"$(date +%s)\" -lt \"$deadline\" ]; do",
            "  cid=$(timeout 4 docker compose -p " + app.key() + " ps -q " + app.key() + " 2>/dev/null)",
            "  state=$(timeout 4 docker inspect --format '{{.State.Status}} {{if .State.Health}}{{.State.Health.Status}}{{else}}none{{end}} {{.RestartCount}}' \"$cid\" 2>/dev/null)",
            "  case \"$state\" in 'running healthy '*|'running none '*)",
            "    if ready; then key=\"$cid:$state\"; [ \"$key\" = \"$last\" ] || stable=0; stable=$((stable+1)); last=$key;",
            "      if [ \"$stable\" -ge 3 ]; then echo '就绪验收通过：" + scope + "' >> \"$r/install.log\"; exit 0; fi",
            "    else stable=0; fi ;; *) stable=0 ;; esac",
            "  sleep 2",
            "done",
            "echo '服务未通过就绪验收，请检查容器状态与业务日志' >> \"$r/install.log\"; exit 1", "");
    }

    /** 锁保存在独立目录，卸载应用目录不会删除锁文件的inode。 */
    static String lockCommand(AppCatalog.App app) {
        return String.join("\n", "set -e", "umask 077",
            "root=" + shellQuote(ComposeTemplate.APP_ROOT),
            "[ ! -L \"$root\" ] && [ ! -L \"$root/.locks\" ] || { echo '应用根路径是链接' >&2; exit 3; }",
            "command -v flock >/dev/null || { echo '主机缺少 flock' >&2; exit 3; }",
            "mkdir -p \"$root/.locks\"",
            "lock=\"$root/.locks/" + app.key() + ".lock\"",
            "[ ! -L \"$lock\" ] || { echo '应用锁是链接' >&2; exit 3; }",
            "exec 9>>\"$lock\"",
            "flock -n 9 || { echo '应用正在安装或变更，请等待任务结束' >&2; exit 75; }", "");
    }

    /**
     * 一次部署的进度快照。
     *
     * <p>{@code log} 是目标机上 install.log 的尾部（拉取进度、创建容器、启动结果都在里面）；
     * {@code done=false} 表示还在跑。部署失败时 {@code success=false}，日志就是失败原因。
     */
    public AppStoreModels.InstallProgress progress(Long hostId, String operator, String appKey) {
        return progress(hostId, operator, appKey, null);
    }

    public AppStoreModels.InstallProgress progress(Long hostId, String operator, String appKey, String runId) {
        AppCatalog.App app = AppCatalog.find(appKey);
        if (app == null) throw new BizException(404, "没有这个应用：" + appKey);
        if (runId != null && !RUN_ID.matcher(runId).matches())
            throw new BizException(400, "部署任务标识无效");
        Host h = exec.require(hostId, operator);
        String cmd = String.join("\n",
            "d=" + shellQuote(ComposeTemplate.dirOf(app.key())),
            "[ ! -L \"$d\" ] && [ ! -L \"$d/.runs\" ] && [ ! -L \"$d/install.run\" ] || exit 3",
            runId == null ? "id=$(cat \"$d/install.run\" 2>/dev/null || true)" : "id=" + shellQuote(runId),
            "r=\"$d\"",
            "if [ -n \"$id\" ]; then",
            "  case \"$id\" in *[!a-f0-9-]*) exit 3 ;; esac",
            "  [ \"${#id}\" -eq 36 ] || exit 3",
            "  r=\"$d/.runs/$id\"",
            "fi",
            "[ -d \"$r\" ] && [ ! -L \"$r\" ] || { echo '@@LOG'; echo '部署任务不存在或已清理'; echo '@@EXIT'; echo UNKNOWN; echo '@@STATE'; exit 0; }",
            "for p in install.log install.exit install.pid install.started install.check; do [ ! -L \"$r/$p\" ] || exit 3; done",
            "echo '@@LOG'",
            "tail -n 200 \"$r/install.log\" 2>/dev/null || true",
            READ_EXIT,
            "[ \"$result\" != UNKNOWN ] || echo '部署已中断或超时，结果未知，请核对目标主机'",
            "echo '@@EXIT'; echo \"$result\"",
            "echo '@@STATE'",
            "cd \"$d\" && docker compose -p " + shellQuote(app.key()) + " ps --format '{{.State}}' 2>/dev/null | head -n1 || true",
            "echo '@@CHECK'; cat \"$r/install.check\" 2>/dev/null || true");
        String raw = exec.read(h, operator, "读取部署进度", ManagedSource.APP_STORE, cmd);
        if (!raw.contains("@@LOG")) throw new BizException(502, "暂时无法读取部署进度，请核对主机连接");
        String exit = section(raw, "@@EXIT", "@@STATE").trim();
        return new AppStoreModels.InstallProgress(lines(section(raw, "@@LOG", "@@EXIT")),
            !exit.isEmpty(), "0".equals(exit), "running".equalsIgnoreCase(section(raw, "@@STATE", "@@CHECK").trim()),
            !exit.isEmpty() && !exit.matches("[0-9]+"), section(raw, "@@CHECK", null).trim());
    }

    /** 启动 / 停止 / 重启。只允许这三个动作，不开放任意 compose 子命令。 */
    public String control(Long hostId, String operator, String appKey, String action) {
        AppCatalog.App app = requireInstalledApp(hostId, operator, appKey);
        String verb = switch (action == null ? "" : action) {
            case "start" -> "start";
            case "stop" -> "stop";
            case "restart" -> "restart";
            default -> throw new BizException(400, "不支持的操作：" + action);
        };
        String command = lockCommand(app)
            + "[ ! -L " + shellQuote(ComposeTemplate.dirOf(app.key())) + " ] && grep -q 'aiops-managed' "
            + shellQuote(ComposeTemplate.composeFileOf(app.key())) + " && cd " + shellQuote(ComposeTemplate.dirOf(app.key()))
            + " && docker compose -p " + shellQuote(app.key()) + " " + verb + " 2>&1";
        exec.write(hostId, operator, verb + " 应用 " + app.name(), ManagedSource.APP_STORE, command, 180);
        return verb + " 完成";
    }

    /**
     * 卸载。
     *
     * <p>{@code purgeVolume=false}（默认）只清平台建的那几个文件，并 {@code docker compose down}
     * 收起容器 —— <b>不删应用目录、不删 {@code data/}</b>。compose 默认把数据 bind 到
     * {@code ./data}，而 {@code down -v} 对 bind 挂载本来就不起作用，真正会毁数据的是
     * 顺手 {@code rm -rf} 整个目录。数据留下后目录里只剩 {@code data/} 等用户内容，
     * 列表按 compose 标记判定，所以会显示未安装；重装时同一目录直接复用这份数据。
     *
     * <p>{@code purgeVolume=true} 才是「连数据一起删」：先核标记再删整个受管目录。
     * 目录或 compose 是符号链接时一律不跟随 —— 跟随会把删除动作带到应用目录外面。
     */
    public String uninstall(Long hostId, String operator, String appKey, boolean purgeVolume) {
        AppCatalog.App app = requireInstalledApp(hostId, operator, appKey);
        String dir = ComposeTemplate.dirOf(app.key());
        String marker = ComposeTemplate.composeFileOf(app.key());

        List<String> lines = new ArrayList<>();
        lines.add(lockCommand(app));
        lines.add("d=" + shellQuote(dir));
        lines.add("f=" + shellQuote(marker));
        lines.add("if [ -L \"$d\" ] || [ -L \"$f\" ]; then");
        lines.add("  echo '应用目录或 compose 是符号链接，拒绝操作' >&2");
        lines.add("  exit 3");
        lines.add("fi");
        lines.add("if ! grep -q '" + ManagedExecutor.MARKER + "' \"$f\" 2>/dev/null; then");
        lines.add("  echo '目录里没有平台标记，拒绝删除' >&2");
        lines.add("  exit 3");
        lines.add("fi");
        lines.add("cd \"$d\"");
        lines.add("[ ! -L \"$d/.aiops-managed\" ] || exit 3");
        lines.add("echo 'aiops-managed' > \"$d/.aiops-managed\"");
        if (purgeVolume) {
            lines.add("docker compose -p " + shellQuote(app.key()) + " down -v 2>&1");
            // 先删自己写的文件再删目录：目录里若有我们没预料到的内容，rm -rf 也会带走，
            // 这正是 purge=true 的语义（用户已明确选择连数据一起删）。
            lines.add("rm -rf -- \"$d\"");
        } else {
            lines.add("docker compose -p " + shellQuote(app.key()) + " down 2>&1");
            // 只删平台生成的文件，data/ 与用户放进去的东西原样留着
            lines.add("rm -f -- \"$f\" \"$d/install.sh\" \"$d/install.log\" \"$d/install.exit\"");
            // 目录空就收掉；还留着 data/ 时 rmdir 会失败，属预期，不当成错误
            lines.add("rmdir -- \"$d\" 2>/dev/null || true");
        }

        exec.write(hostId, operator, "卸载应用 " + app.name() + "；删除数据=" + purgeVolume, ManagedSource.APP_STORE,
            String.join("\n", lines), 300);
        log.info("应用已卸载 host={} app={} purge={} by={}", hostId, app.key(), purgeVolume, operator);
        return purgeVolume ? app.name() + " 已卸载并删除数据" : app.name() + " 已卸载，数据已保留";
    }

    // ==================== 内部 ====================

    /**
     * 确认应用是这台主机上平台装的；没装过就拦下。
     *
     * <p>判据是 compose 带标记，不是「目录在」。卸载保留数据后目录会剩下来，
     * 只看目录会让「已卸载」的应用还能被 stop/restart，也会让卸载重复删东西。
     * 目录或 compose 是符号链接时按未安装处理，不去跟随链接。
     */
    private AppCatalog.App requireInstalledApp(Long hostId, String operator, String appKey) {
        AppCatalog.App app = AppCatalog.find(appKey);
        if (app == null) {
            throw new BizException(404, "没有这个应用：" + appKey);
        }
        exec.assertWritable(hostId, operator);
        String dir = shellQuote(ComposeTemplate.dirOf(app.key()));
        String file = shellQuote(ComposeTemplate.composeFileOf(app.key()));
        String probe = String.join("\n",
            "if [ -L " + dir + " ] || [ -L " + file + " ]; then echo no; exit 0; fi",
            "if [ -f " + file + " ] && grep -q '" + ManagedExecutor.MARKER + "' " + file
                + " 2>/dev/null; then echo yes; else echo no; fi");
        String raw = exec.read(exec.require(hostId, operator), operator,
            "确认应用状态", ManagedSource.APP_STORE, probe);
        if (!lines(raw).contains("yes")) {
            throw new BizException(400, app.name() + " 还没有安装");
        }
        return app;
    }

    /** 解析 {@code key|value} 形式的行表。 */
    static Map<String, String> parsePairs(String section) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : lines(section)) {
            int bar = line.indexOf('|');
            if (bar <= 0) {
                continue;
            }
            out.put(line.substring(0, bar).trim(), line.substring(bar + 1).trim());
        }
        return out;
    }

    /** 解析 {@code app|repo:tag} 形式的已安装版本表。 */
    static Map<String, String> parseTags(String section) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : lines(section)) {
            int bar = line.indexOf('|');
            if (bar <= 0) {
                continue;
            }
            String key = line.substring(0, bar).trim();
            String image = line.substring(bar + 1).trim();
            int colon = image.lastIndexOf(':');
            if (colon > 0 && colon < image.length() - 1) {
                out.put(key, image.substring(colon + 1));
            }
        }
        return out;
    }

    /** 取两个标记之间的文本；end 为 null 时取到末尾。 */
    static String section(String raw, String start, String end) {
        String text = raw == null ? "" : raw;
        int i = text.indexOf(start);
        if (i < 0) {
            return "";
        }
        int from = i + start.length();
        int to = end == null ? text.length() : text.indexOf(end, from);
        return text.substring(from, to < 0 ? text.length() : to);
    }

    /** 去掉空行与首尾空白的行列表。 */
    static List<String> lines(String section) {
        List<String> out = new ArrayList<>();
        for (String line : (section == null ? "" : section).split("\\n")) {
            String t = line.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    /** 单引号包住一段文本；内部的单引号用 {@code '\''} 转义。 */
    static String shellQuote(String raw) {
        return "'" + (raw == null ? "" : raw).replace("'", "'\\''") + "'";
    }

    /** 从 {@code docker compose ls --format json} 的一行里取项目名，测试与诊断用。 */
    static String projectNameOf(String jsonLine) {
        Matcher m = Pattern.compile("\"Name\"\\s*:\\s*\"([^\"]+)\"").matcher(jsonLine);
        return m.find() ? m.group(1) : "";
    }
}
