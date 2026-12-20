package com.aiops.managed.runtime;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 运行环境的探测、安装与环境实例管理（Node.js / Python / Java / Go / PHP / .NET）。
 *
 * <h3>能力边界</h3>
 * <ul>
 *   <li><b>探测</b>：一次 SSH 连读取六种解释器是否在、版本、可执行路径，外加
 *       包管理器与 npm / composer 这类包工具。</li>
 *   <li><b>安装</b>：只走发行版自带的包管理器（apt / dnf / yum），<b>先探测再装</b>。
 *       没有这三种包管理器、或该发行版没有对应版本的软件包时，明确报错——
 *       不替换系统源、不下载第三方二进制、不猜。</li>
 *   <li><b>实例</b>：一个解释器版本 + 一组依赖，目录固定在
 *       {@code /opt/aiops/runtimes/{name}}，写 {@code .aiops-managed} 标记文件，
 *       删除时只认这个标记（和防火墙的 {@code aiops-managed} 规则同一套思路）。</li>
 *   <li><b>依赖</b>：按类型分发到 npm / pip / go / composer，包名过白名单。</li>
 * </ul>
 *
 * <h3>安全</h3>
 * <p>命令全部由本类按模板拼装，经 {@link ManagedExecutor} 的写通道执行并落审计；
 * 用户能影响的只有「名字、类型、版本、包名」四个字段，逐个白名单校验，
 * 字符串再经 {@link ManagedArgs#quote} 包成单个 shell 参数。
 * 版本号不接受任意字符串，只能是 {@link #TYPES} 里列出的那几个。
 */
@Service
public class RuntimeService {
    private static final Logger log = LoggerFactory.getLogger(RuntimeService.class);

    /** 实例目录的固定根。实例名过 {@link ManagedArgs#name}，所以这里不会有第二个斜杠来源。 */
    static final String INSTANCE_ROOT = "/opt/aiops/runtimes";

    /** 平台写的标记文件：删除实例前必须看到它。 */
    static final String MARKER_FILE = ".aiops-managed";

    /** 包管理器与编译类安装可能的耗时，取执行层上限。 */
    static final int INSTALL_TIMEOUT_SECONDS = 300;

    /** 依赖安装同样是长任务。 */
    static final int DEPS_TIMEOUT_SECONDS = 300;

    // ==================== 类型与版本白名单 ====================

    /**
     * 一个可安装的版本：三个包管理器各自对应的软件包名，null 表示该发行版没有这个版本。
     *
     * <p>{@code dnf} 里的 {@code nodejs:20} 是 module 流，安装命令要写成
     * {@code dnf module install}，包名里带冒号即是这个意思。
     */
    record VersionOption(String version, String apt, String dnf, String yum) {}

    /** 一种运行环境：探测用的可执行名、版本号正则、可安装版本。 */
    record TypeDef(String key, String label, String bin, Pattern versionPattern,
                   String versionCommand, List<VersionOption> versions) {}

    static VersionOption v(String version, String apt, String dnf, String yum) {
        return new VersionOption(version, apt, dnf, yum);
    }

    /** 版本号提取规则。只取第一段数字，Java 的 {@code 17.0.2_8} 会把下划线归一成点。 */
    private static final Pattern NODE_VERSION = Pattern.compile("v?(\\d+\\.\\d+\\.\\d+)");
    private static final Pattern PYTHON_VERSION = Pattern.compile("Python\\s+(\\d+\\.\\d+(?:\\.\\d+)?)");
    private static final Pattern JAVA_VERSION = Pattern.compile("version\\s+\"([^\"]+)\"");
    private static final Pattern GO_VERSION = Pattern.compile("go(\\d+\\.\\d+(?:\\.\\d+)?)\\b");
    private static final Pattern PHP_VERSION = Pattern.compile("PHP\\s+(\\d+\\.\\d+(?:\\.\\d+)?)");

    static final List<TypeDef> TYPES = List.of(
        new TypeDef("node", "Node.js", "node", NODE_VERSION,
            "node --version 2>/dev/null || true",
            List.of(v("18", "nodejs", "nodejs:18", null),
                v("20", "nodejs", "nodejs:20", null),
                v("22", "nodejs", "nodejs:22", null))),
        new TypeDef("python", "Python", "python3", PYTHON_VERSION,
            "python3 --version 2>/dev/null || true",
            List.of(v("3.10", "python3.10 python3.10-venv", "python3.10", "python3.10"),
                v("3.11", "python3.11 python3.11-venv", "python3.11", "python3.11"),
                v("3.12", "python3.12 python3.12-venv", "python3.12", "python3.12"))),
        new TypeDef("java", "Java", "java", JAVA_VERSION,
            "java -version 2>&1 | head -1",
            List.of(v("17", "openjdk-17-jdk", "java-17-openjdk", "java-17-openjdk"),
                v("21", "openjdk-21-jdk", "java-21-openjdk", "java-21-openjdk"))),
        new TypeDef("go", "Go", "go", GO_VERSION,
            "go version 2>/dev/null || true",
            List.of(v("1.19", "golang-1.19-go", "golang", "golang"),
                v("1.21", "golang-1.21-go", "golang", "golang"),
                v("1.22", "golang-1.22-go", "golang", "golang"))),
        new TypeDef("php", "PHP", "php", PHP_VERSION,
            "php --version 2>/dev/null | head -1",
            List.of(v("8.1", "php8.1-cli", "php", "php"),
                v("8.2", "php8.2-cli", "php", "php"),
                v("8.3", "php8.3-cli", "php", "php"))),
        new TypeDef("dotnet", ".NET", "dotnet", Pattern.compile("(\\d+\\.\\d+\\.\\d+)"),
            "dotnet --version 2>/dev/null || true",
            List.of(v("8.0", "dotnet-sdk-8.0", "dotnet-sdk-8.0", null),
                v("10.0", "dotnet-sdk-10.0", "dotnet-sdk-10.0", null)))
    );

    /** 探测命令：一次建连取齐包管理器、系统名、包工具与六种解释器。 */
    static String probeCommand() {
        StringBuilder sb = new StringBuilder();
        sb.append("echo @@PM; ")
            .append("command -v apt-get 2>/dev/null || command -v dnf 2>/dev/null "
                + "|| command -v yum 2>/dev/null || true; ")
            .append("echo @@OS; ")
            .append("( . /etc/os-release 2>/dev/null && printf '%s' \"$PRETTY_NAME\" ) || true; ")
            .append("echo @@TOOLS; ")
            .append("command -v npm 2>/dev/null || true; ")
            .append("command -v composer 2>/dev/null || true; ")
            .append("command -v pip3 2>/dev/null || true");
        for (TypeDef t : TYPES) {
            sb.append("; echo @@").append(t.key().toUpperCase(Locale.ROOT)).append("; ")
                .append("command -v ").append(t.bin()).append(" 2>/dev/null || true; ")
                .append(t.versionCommand());
        }
        return sb.append("; echo @@RUNTIME_PROBE_COMPLETE").toString();
    }

    // ==================== 包名白名单 ====================

    /** npm：允许可选的 scope 前缀，其余只允许小写字母数字与 {@code . _ -}。 */
    private static final Pattern NPM_PKG =
        Pattern.compile("^(@[a-z0-9-]+/)?[a-z0-9._-]+$");

    /** pip：字母数字与 {@code . _ -}，必须以字母或数字开头（PyPI 的名称规范）。 */
    private static final Pattern PIP_PKG =
        Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]*$");

    /** Go module 路径：允许点、斜杠，但不能有 {@code ..}（下面单独判）。 */
    private static final Pattern GO_MODULE =
        Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._/-]*$");

    /** composer：{@code vendor/name}，两段都只允许小写字母数字与 {@code . _ -}。 */
    private static final Pattern COMPOSER_PKG =
        Pattern.compile("^[a-z0-9][a-z0-9._-]*/[a-z0-9][a-z0-9._-]*$");

    private final ManagedExecutor exec;
    private final RuntimeInstanceRepo repo;

    public RuntimeService(ManagedExecutor exec, RuntimeInstanceRepo repo) {
        this.exec = exec;
        this.repo = repo;
    }

    // ==================== 探测 ====================

    public RuntimeState probe(Long hostId, String operator) {
        Host h = exec.require(hostId, operator);
        return probe(h, operator);
    }

    private RuntimeState probe(Host h, String operator) {
        String raw = exec.read(h, operator, "读取运行环境", ManagedSource.RUNTIME, probeCommand());
        if (raw == null || !raw.stripTrailing().endsWith("@@RUNTIME_PROBE_COMPLETE")
            || TYPES.stream().anyMatch(t -> !raw.contains("@@" + t.key().toUpperCase(Locale.ROOT)))) {
            throw new BizException(502, "未能完整检测运行环境，请检查主机连接后重试");
        }
        return parse(h, raw.substring(0, raw.lastIndexOf("@@RUNTIME_PROBE_COMPLETE")));
    }

    /** package-private：单测直接喂命令输出验证解析。 */
    RuntimeState parse(Host h, String raw) {
        String pmPath = section(raw, "@@PM", "@@OS").trim();
        String osName = section(raw, "@@OS", "@@TOOLS").trim();
        String tools = section(raw, "@@TOOLS", "@@NODE");
        PackageManager pm = PackageManager.parse(pmPath);

        List<TypeState> states = new ArrayList<>();
        for (int i = 0; i < TYPES.size(); i++) {
            TypeDef t = TYPES.get(i);
            String start = "@@" + t.key().toUpperCase(Locale.ROOT);
            String end = i + 1 < TYPES.size()
                ? "@@" + TYPES.get(i + 1).key().toUpperCase(Locale.ROOT) : null;
            String body = section(raw, start, end);

            String binPath = "";
            String versionRaw = "";
            for (String line : body.split("\n")) {
                String s = line.trim();
                if (s.isEmpty()) {
                    continue;
                }
                if (binPath.isEmpty() && s.startsWith("/")) {
                    binPath = s;
                } else {
                    versionRaw = versionRaw.isEmpty() ? s : versionRaw + " " + s;
                }
            }
            String version = extract(t.versionPattern(), versionRaw);
            boolean installed = !binPath.isEmpty();
            List<String> installable = new ArrayList<>();
            for (VersionOption opt : t.versions()) {
                if (packageFor(pm, opt) != null) {
                    installable.add(opt.version());
                }
            }
            String note = "";
            if (!installed && pm == PackageManager.NONE) {
                note = "这台主机没有 apt / dnf / yum，平台不在这里安装运行环境";
            } else if (!installed && installable.isEmpty()) {
                note = "该发行版没有 " + t.label() + " 的可用软件包";
            }
            states.add(new TypeState(t.key(), t.label(), installed, binPath, version,
                List.copyOf(installable), note));
        }
        return new RuntimeState(h.getId(), h.getName(), osName, pm.key(),
            pm.label(), tools.contains("/npm"), tools.contains("/composer"), states);
    }

    private static String extract(Pattern p, String raw) {
        if (raw.isBlank()) {
            return "";
        }
        Matcher m = p.matcher(raw);
        if (!m.find()) {
            return "";
        }
        return m.group(1).replace('_', '.');
    }

    // ==================== 安装 ====================

    public RuntimeState install(Long hostId, String operator, String typeKey, String versionRaw) {
        exec.assertWritable(hostId, operator);
        Host h = exec.require(hostId, operator);
        TypeDef type = requireType(typeKey);
        VersionOption chosen = requireVersion(type, versionRaw);

        RuntimeState before = probe(h, operator);
        TypeState current = stateOf(before, type.key());
        if (current.installed()) {
            if (sameMajor(current.version(), chosen.version())) {
                // 已经是这个主版本：不重复跑包管理器，直接回当前状态
                return before;
            }
            throw new BizException(409,
                type.label() + " 已经装了 " + current.version() + "。包管理器不并存同一软件的两个主版本，"
                    + "要换版本请先在主机上卸载，或直接用它建环境实例");
        }

        PackageManager pm = PackageManager.parse(before.packageManager());
        String pkg = packageFor(pm, chosen);        if (pkg == null) {
            throw new BizException(400, unsupportedVersionMessage(type, pm));
        }

        String cmd = installCommand(pm, pkg);
        log.info("开始安装运行环境 host={} by={} type={} version={} pm={}",
            hostId, operator, type.key(), chosen.version(), pm);
        exec.write(h.getId(), operator, "安装 " + type.label() + " " + chosen.version(),
            ManagedSource.RUNTIME, cmd, INSTALL_TIMEOUT_SECONDS);

        // 装完必须复验：包管理器退出码为 0 不等于装上了请求的版本
        RuntimeState after = probe(h, operator);
        TypeState now = stateOf(after, type.key());
        if (!now.installed()) {
            throw new BizException(500,
                "安装命令已执行，但未检测到 " + type.bin() + "。请登录主机检查包管理器的输出");
        }
        if (!sameMajor(now.version(), chosen.version())) {
            throw new BizException(500,
                "装上的 " + type.label() + " 是 " + now.version() + "，与请求的 "
                    + chosen.version() + " 不一致。该发行版的软件包与版本强绑定，平台不会替换系统软件源");
        }
        return after;
    }

    /**
     * 拼安装命令。包名来自服务端常量表（{@link #TYPES}），不含任何用户输入。
     */
    static String installCommand(PackageManager pm, String pkg) {
        return switch (pm) {
            case APT -> "export DEBIAN_FRONTEND=noninteractive; apt-get update -qq"
                + " && apt-get install -y --no-install-recommends " + pkg + " && echo '@@OK'";
            case DNF -> pkg.contains(":")
                ? "dnf module install -y " + pkg + " && echo '@@OK'"
                : "dnf install -y " + pkg + " && echo '@@OK'";
            case YUM -> "yum install -y " + pkg + " && echo '@@OK'";
            case NONE -> throw new BizException(400,
                "这台主机没有 apt / dnf / yum，平台不在这里安装运行环境");
        };
    }

    /** 该包管理器下这个版本的软件包名；没有就返回 null。 */
    static String packageFor(PackageManager pm, VersionOption opt) {
        String pkg = switch (pm) {
            case APT -> opt.apt();
            case DNF -> opt.dnf();
            case YUM -> opt.yum();
            case NONE -> null;
        };
        return pkg == null || pkg.isBlank() ? null : pkg;
    }

    // ==================== 环境实例 ====================

    /** 列出主机上登记的实例（只读库，不连 SSH）。 */
    @Transactional(readOnly = true)
    public List<InstanceView> instances(Long hostId, String operator) {
        exec.require(hostId, operator);
        return repo.findByHostIdOrderByIdAsc(hostId).stream().map(RuntimeService::toView).toList();
    }

    /**
     * 创建实例。
     *
     * <p>刻意<b>不</b>开事务：中间要跑最长 5 分钟的 SSH 命令，
     * 把数据库事务（和连接）挂在那里等命令返回，会把连接池拖干。
     * 真正的写只有最后一行 {@code repo.save}，它自己是事务。
     */
    public InstanceView createInstance(Long hostId, String operator, CreateForm form) {
        exec.assertWritable(hostId, operator);
        Host h = exec.require(hostId, operator);
        String name = ManagedArgs.name(form == null ? null : form.name(), "环境名");
        TypeDef type = requireType(form == null ? null : form.type());
        VersionOption ver = requireVersion(type, form == null ? null : form.version());

        RuntimeState state = probe(h, operator);
        TypeState current = stateOf(state, type.key());
        if (!current.installed()) {
            throw new BizException(400, "这台主机还没装 " + type.label() + "，先在上面安装一个版本");
        }
        if (!sameMajor(current.version(), ver.version())) {
            throw new BizException(400,
                "主机上装的 " + type.label() + " 是 " + current.version()
                    + "，不能把实例登记成 " + ver.version() + "。实例必须使用主机上真实存在的版本");
        }
        if (repo.findByHostIdAndName(hostId, name).isPresent()) {
            throw new BizException(409, "这台主机上已经有同名环境：" + name);
        }

        String dir = INSTANCE_ROOT + "/" + name;
        String cmd = createInstanceCommand(type, name, ver.version(), operator);
        String out = exec.write(h.getId(), operator, "创建运行环境实例 " + name,
            ManagedSource.RUNTIME, cmd, INSTALL_TIMEOUT_SECONDS);
        if (out.contains("@@DIR_NOT_EMPTY")) {
            throw new BizException(409,
                dir + " 已存在且不是平台创建的目录，平台不覆盖它。请换个环境名");
        }
        if (!out.contains("@@OK")) {
            throw new BizException(500, "实例目录没有创建成功，请登录主机检查 " + dir);
        }

        RuntimeInstance row = new RuntimeInstance();
        row.setHostId(hostId);
        row.setName(name);
        row.setType(type.key());
        row.setVersion(ver.version());
        row.setPath(dir);
        row.setCreatedBy(operator);
        try {
            return toView(repo.save(row));
        } catch (DataIntegrityViolationException e) {
            // 先查后写有竞态窗口，(host_id, name) 唯一索引是最后一道兜底
            throw new BizException(409, "这台主机上已经有同名环境：" + name);
        }
    }

    static String createInstanceCommand(TypeDef type, String name, String version, String operator) {
        String dir = INSTANCE_ROOT + "/" + name;
        String qDir = ManagedArgs.quote(dir);
        String qMarker = ManagedArgs.quote(dir + "/" + MARKER_FILE);
        String content = "# " + ManagedExecutor.MARKER + " —— 本目录由智维平台创建，删除实例时只删带此标记的目录\n"
            + "type=" + type.key() + "\nversion=" + version + "\ncreated_by=" + operator + "\n";
        StringBuilder cmd = new StringBuilder("set -e; " + safePathCommand(dir));
        // 目录已存在、非空、且没有平台标记 → 不碰别人的目录
        cmd.append("if [ -d ").append(qDir).append(" ] && [ -n \"$(ls -A ").append(qDir)
            .append(" 2>/dev/null)\" ] && [ ! -f ").append(qMarker)
            .append(" ]; then echo '@@DIR_NOT_EMPTY'; exit 0; fi; ");
        cmd.append("mkdir -p ").append(qDir).append("; ");
        cmd.append("printf '%s' ").append(ManagedArgs.quote(content)).append(" > ").append(qMarker)
            .append("; ");
        if ("python".equals(type.key())) {
            // 有现成 venv 就复用；没有就建一个 —— 依赖装在实例目录里，不污染系统 Python
            cmd.append("[ -x ").append(ManagedArgs.quote(dir + "/bin/python"))
                .append(" ] || python3 -m venv ").append(qDir).append("; ");
        }
        cmd.append("echo '@@OK'");
        return cmd.toString();
    }

    /** 删除实例。同样不在事务里等 SSH：先删目录，再删登记行。 */
    public void deleteInstance(Long hostId, String operator, Long id) {
        exec.assertWritable(hostId, operator);
        Host h = exec.require(hostId, operator);
        RuntimeInstance row = requireInstance(hostId, id);
        String dir = row.getPath();
        // 路径来自库里，可能被手工改过；再校验一次，拒绝任何非本根目录下的路径
        if (!dir.equals(INSTANCE_ROOT + "/" + row.getName()) || dir.contains("..")) {
            throw new BizException(500, "实例目录记录不合法（" + dir + "），请人工核对后再删除");
        }
        String cmd = "set -e; " + safePathCommand(dir) + "D=" + ManagedArgs.quote(dir) + "; "
            + "if [ ! -d \"$D\" ]; then echo '@@GONE'; exit 0; fi; "
            + "if [ ! -f \"$D/" + MARKER_FILE + "\" ]; then echo '@@NOT_MANAGED'; exit 0; fi; "
            + "rm -rf \"$D\" && echo '@@OK'";
        String out = exec.write(h.getId(), operator, "删除运行环境实例 " + row.getName(),
            ManagedSource.RUNTIME, cmd, 60);
        if (out.contains("@@NOT_MANAGED")) {
            throw new BizException(409,
                dir + " 不是平台创建的目录（缺少 " + MARKER_FILE + " 标记），平台不删它。"
                    + "确认无用后请登录主机手动删除");
        }
        if (!out.contains("@@OK") && !out.contains("@@GONE")) {
            throw new BizException(500, "实例目录没有删除成功，请登录主机检查 " + dir);
        }
        repo.delete(row);
        log.info("运行环境实例已删除 host={} by={} name={}", hostId, operator, row.getName());
    }

    /** 安装依赖。同样不在事务里等 SSH。 */
    public InstanceView installDeps(Long hostId, String operator, Long id, String packageRaw) {
        exec.assertWritable(hostId, operator);
        Host h = exec.require(hostId, operator);
        RuntimeInstance row = requireInstance(hostId, id);
        TypeDef type = requireType(row.getType());
        String pkg = validatePackage(type.key(), packageRaw);

        RuntimeState state = probe(h, operator);
        TypeState current = stateOf(state, type.key());
        if (!current.installed()) {
            throw new BizException(400,
                "主机上检测不到 " + type.label() + "，实例的依赖装不上。先安装 " + type.label());
        }
        if ("node".equals(type.key()) && !state.hasNpm()) {
            throw new BizException(400,
                "主机上没有 npm（Debian/Ubuntu 下 npm 与 nodejs 分开打包），无法安装 Node 依赖");
        }
        if ("php".equals(type.key()) && !state.hasComposer()) {
            throw new BizException(400, "主机上没有 composer，无法安装 PHP 依赖");
        }

        String cmd = depsCommand(type.key(), row.getPath(), pkg);
        String out = exec.write(h.getId(), operator,
            "安装依赖 " + pkg + " 到 " + row.getName(), ManagedSource.RUNTIME, cmd,
            DEPS_TIMEOUT_SECONDS);
        if (out.contains("@@NO_PIP")) {
            throw new BizException(500,
                "实例目录里没有可用的 pip（创建时 venv 没建成）。删除实例重建一次");
        }
        if (!out.contains("@@OK")) {
            throw new BizException(500, "依赖安装命令未确认成功，请登录主机检查 " + row.getPath());
        }
        log.info("依赖已安装 host={} by={} instance={} pkg={}", hostId, operator,
            row.getName(), pkg);
        return toView(row);
    }

    /**
     * 拼依赖安装命令。
     *
     * <p>包名已过白名单并包成单个参数；命令本身仍是固定模板。
     */
    static String depsCommand(String typeKey, String path, String pkg) {
        String qPath = ManagedArgs.quote(path);
        String qPkg = ManagedArgs.quote(pkg);
        return "set -e; " + safePathCommand(path) + "[ -f " + ManagedArgs.quote(path + "/" + MARKER_FILE) + " ]; " + switch (typeKey) {
            case "node" -> "set -e; cd " + qPath
                + "; [ -f package.json ] || npm init -y; "
                + "npm install --no-audit --no-fund " + qPkg + "; "
                + "echo '@@OK'";
            case "python" -> "set -e; [ -x " + ManagedArgs.quote(path + "/bin/pip")
                + " ] || { echo '@@NO_PIP'; exit 1; }; "
                + ManagedArgs.quote(path + "/bin/pip") + " install " + qPkg + "; "
                + "echo '@@OK'";
            case "go" -> "set -e; cd " + qPath
                + "; [ -f go.mod ] || go mod init aiops-runtime; "
                + "go get " + qPkg + "; echo '@@OK'";
            case "php" -> "set -e; cd " + qPath + " && composer require --no-interaction "
                + qPkg + "; echo '@@OK'";
            default -> throw new BizException(400, "这个类型不支持安装依赖");
        };
    }

    // ==================== 校验 ====================

    private static String safePathCommand(String path) {
        if (path == null || !path.startsWith(INSTANCE_ROOT + "/")) throw new BizException(400, "实例目录不合法");
        String name = path.substring(INSTANCE_ROOT.length() + 1);
        ManagedArgs.name(name, "环境名");
        if (name.contains("..")) throw new BizException(400, "实例目录不合法");
        return "for p in /opt /opt/aiops " + INSTANCE_ROOT + " " + ManagedArgs.quote(path)
            + " " + ManagedArgs.quote(path + "/" + MARKER_FILE)
            + "; do [ ! -L \"$p\" ] || { echo '拒绝操作符号链接目录' >&2; exit 1; }; done; ";
    }

    static TypeDef requireType(String raw) {
        String key = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        for (TypeDef t : TYPES) {
            if (t.key().equals(key)) {
                return t;
            }
        }
        String allowed = String.join(" / ", TYPES.stream().map(TypeDef::key).toList());
        throw new BizException(400, "运行环境类型只能是：" + allowed);
    }

    /** 版本只接受白名单里的值，不做任何「就近匹配」。 */
    static VersionOption requireVersion(TypeDef type, String raw) {
        String[] allowed = type.versions().stream().map(VersionOption::version)
            .toArray(String[]::new);
        String v = ManagedArgs.oneOf(raw, type.label() + " 版本", allowed);
        for (VersionOption opt : type.versions()) {
            if (opt.version().equals(v)) {
                return opt;
            }
        }
        throw new BizException(400, type.label() + " 版本只能是：" + String.join(" / ", allowed));
    }

    /** 依赖包名按类型分别校验；任何以 {@code -} 开头的一律拒绝（防 {@code --registry=evil}）。 */
    static String validatePackage(String typeKey, String raw) {
        String v = raw == null ? "" : raw.trim();
        if (v.isEmpty()) {
            throw new BizException(400, "依赖名不能为空");
        }
        if (v.length() > 120) {
            throw new BizException(400, "依赖名最长 120 个字符");
        }
        if (v.startsWith("-")) {
            throw new BizException(400, "依赖名不能以 - 开头（会变成命令行参数）");
        }
        boolean ok = switch (typeKey) {
            case "node" -> NPM_PKG.matcher(v).matches();
            case "python" -> PIP_PKG.matcher(v).matches();
            case "go" -> GO_MODULE.matcher(v).matches() && !v.contains("..");
            case "php" -> COMPOSER_PKG.matcher(v).matches();
            default -> false;
        };
        if (!ok) {
            throw new BizException(400, switch (typeKey) {
                case "node" -> "npm 包名只能是小写字母、数字、点、下划线和短横线，可带 @scope/ 前缀";
                case "python" -> "pip 包名只能用字母、数字、点、下划线和短横线，且以字母或数字开头";
                case "go" -> "Go 模块路径只能用字母、数字、点、下划线和斜杠，不能含 ..";
                case "php" -> "composer 包名要写成 vendor/name";
                default -> "这个类型不支持安装依赖";
            });
        }
        return v;
    }

    private static String unsupportedVersionMessage(TypeDef type, PackageManager pm) {
        List<String> usable = new ArrayList<>();
        for (VersionOption opt : type.versions()) {
            if (packageFor(pm, opt) != null) {
                usable.add(opt.version());
            }
        }
        if (pm == PackageManager.NONE) {
            return "这台主机没有 apt / dnf / yum，平台不在这里安装运行环境";
        }
        if (usable.isEmpty()) {
            return "通过 " + pm.label() + " 装不了 " + type.label()
                + "（该发行版没有对应软件包）。请登录主机用发行版支持的方式安装";
        }
        return "通过 " + pm.label() + " 装不了 " + type.label() + " 的这个版本。可用的版本："
            + String.join(" / ", usable);
    }

    private RuntimeInstance requireInstance(Long hostId, Long id) {
        RuntimeInstance row = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "环境实例不存在"));
        if (!row.getHostId().equals(hostId)) {
            throw new BizException(404, "环境实例不存在");
        }
        return row;
    }

    private static TypeState stateOf(RuntimeState state, String typeKey) {
        return state.types().stream()
            .filter(t -> t.type().equals(typeKey))
            .findFirst()
            .orElseThrow(() -> new BizException(500, "探测结果里缺少 " + typeKey));
    }

    /** 请求的版本是主版本号（{@code 20} / {@code 3.11} / {@code 1.21}），装上的可能带补丁号。 */
    static boolean sameMajor(String installed, String requested) {
        if (installed == null || requested == null || installed.isBlank() || requested.isBlank()) {
            return false;
        }
        return installed.equals(requested) || installed.startsWith(requested + ".");
    }

    private static InstanceView toView(RuntimeInstance row) {
        return new InstanceView(row.getId(), row.getHostId(), row.getName(), row.getType(),
            row.getVersion(), row.getPath(), row.getCreatedBy(),
            row.getCreatedAt() == null ? null : row.getCreatedAt().toString());
    }

    private static String section(String raw, String start, String end) {
        int i = raw.indexOf(start);
        if (i < 0) {
            return "";
        }
        int from = i + start.length();
        int to = end == null ? raw.length() : raw.indexOf(end, from);
        return to < 0 ? raw.substring(from) : raw.substring(from, to);
    }

    // ==================== 对外形状 ====================

    /** 包管理器。探测不到就是 NONE，安装入口会明确报错。 */
    public enum PackageManager {
        APT, DNF, YUM, NONE;

        /**
         * 从探测输出（{@code /usr/bin/apt-get} 这类路径）或状态里的短键（{@code apt}）解析。
         *
         * <p>两种输入都要认：{@code probe()} 的返回值会被再次喂回来做后续判断。
         */
        static PackageManager parse(String raw) {
            String v = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            if (v.contains("apt")) {
                return APT;
            }
            if (v.contains("dnf")) {
                return DNF;
            }
            if (v.contains("yum")) {
                return YUM;
            }
            return NONE;
        }

        String label() {
            return switch (this) {
                case APT -> "apt";
                case DNF -> "dnf";
                case YUM -> "yum";
                case NONE -> "无";
            };
        }

        /** 给前端与后续判断用的稳定小写键（{@code name()} 是大写枚举名，别直接对外）。 */
        String key() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * @param installed          是否检测到可执行文件
     * @param installableVersions 当前包管理器下可安装的版本；空表示这个发行版装不了
     */
    public record TypeState(String type, String label, boolean installed, String path,
                            String version, List<String> installableVersions, String note) {
    }

    public record RuntimeState(Long hostId, String hostName, String osName, String packageManager,
                               String packageManagerLabel, boolean hasNpm, boolean hasComposer,
                               List<TypeState> types) {
    }

    public record InstanceView(Long id, Long hostId, String name, String type, String version,
                               String path, String createdBy, String createdAt) {
    }

    /** 创建实例的请求体。创建人由服务端从登录态写入。 */
    public record CreateForm(String name, String type, String version) {
    }
}
