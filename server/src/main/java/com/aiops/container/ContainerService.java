package com.aiops.container;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 容器与镜像的读写。
 *
 * <p>读取路径执行的全是平台写死的只读命令（{@code docker ps} / {@code docker images} /
 * {@code docker version} / {@code docker logs}），命令文本不由外部输入决定，不经过命令护栏；
 * 写路径（创建、拉取、删除镜像、重命名）走 {@link ManagedExecutor}，参数逐个白名单校验后
 * 由服务端拼命令，同样不拼用户原文、不经过模型。
 *
 * <p>启停与删除容器在早期版本直接走只读通道自带的 SSH 执行；新增的写能力一律改走
 * {@link ManagedExecutor}，好处是统一审计来源（{@code CONTAINER_WRITE}）、统一超时上限。
 */
@Service
public class ContainerService {

    private static final Logger log = LoggerFactory.getLogger(ContainerService.class);

    private static final int SSH_TIMEOUT_SECONDS = 25;
    private static final int LOG_TAIL_MIN = 20;
    private static final int LOG_TAIL_MAX = 2000;

    /** 创建与拉取可能跑很久（下载镜像），给到写通道的上限。 */
    private static final int SLOW_TIMEOUT_SECONDS = 300;
    /** 删除镜像 / 清理 / 改名的耗时接近只读命令。 */
    private static final int FAST_TIMEOUT_SECONDS = 120;

    /**
     * 镜像名：{@code [registry/]repo[:tag]}，只允许小写仓库名。
     *
     * <p>注意这条规则**不接受**带端口的仓库地址（{@code localhost:5000/app}）——
     * 冒号被当成标签分隔符。私有仓库带端口时，请先在目标机上 {@code docker login}
     * 并用完整名拉取，创建容器时可直接用已拉下来的本地镜像名。
     */
    /**
     * 镜像引用：{@code [registry[:port]/]repo[/repo...][:tag]}。
     *
     * <p>允许注册表带端口（{@code 127.0.0.1:5000/app}）—— 自建私有仓库基本都是这个形态，
     * 不允许的话等于把这个功能排除在私有仓库之外。
     *
     * <p>段的规则与 docker 一致：小写字母数字开头，中间允许 {@code . _ -}（仓库路径还允许 {@code /}），
     * 不能以符号结尾。冒号只允许出现两处：注册表端口，或末尾的标签。
     */
    private static final Pattern IMAGE_REF = Pattern.compile(
        "^[a-z0-9]([a-z0-9._-]*[a-z0-9])?"          // 注册表主机名（可省略）
            + "(:[0-9]{1,5})?"                        // 注册表端口（可省略）
            + "(/[a-z0-9]([a-z0-9._-]*[a-z0-9])?)*"   // 仓库路径，可多段
            + "(:[a-zA-Z0-9][a-zA-Z0-9._-]{0,127})?$"); // 标签

    /** 镜像标签。 */
    private static final Pattern IMAGE_TAG = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9._-]{0,127}$");

    /** 删除镜像时接受的引用：镜像 ID（{@code sha256:...}）或 仓库:标签。 */
    private static final Pattern IMAGE_ANY = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._/:@-]{0,254}$");

    /** 环境变量名。 */
    private static final Pattern ENV_KEY = Pattern.compile("^[A-Za-z_][A-Za-z0-9_]*$");


    private static final int MAX_ITEMS = 32;
    private static final int MAX_COMMAND_CHARS = 512;
    private static final int MAX_ITEM_CHARS = 256;
    private static final int MAX_ENV_VALUE_CHARS = 1024;

    /**
     * 一律拒绝挂载的宿主机路径。
     *
     * <p>前六项是需求指定的系统关键目录；{@code /} 与 {@code /var/lib/docker}
     * 等价于整台宿主机（能改 /etc/shadow、能读容器密钥），单独列出是因为它们不在
     * "系统目录"的直觉范围内，却是最常见的提权写法。
     */
    private static final Set<String> DENY_MOUNT = Set.of(
        "/", "/etc", "/boot", "/dev", "/proc", "/sys", "/root",
        "/var/lib/docker", "/var/run", "/run", "/usr", "/bin", "/sbin", "/lib", "/lib64",
        "/var/lib/kubelet", "/var/spool", "/var/lib/mysql", "/var/lib/postgresql", "/home");

    /**
     * 一条复合命令取三样东西：容器列表、镜像列表、docker 版本。
     *
     * <p>和指标采集同一个理由：建连成本远高于命令本身，分三次取会把一次
     * 页面打开拖成三个往返。标记行用来切段，标记本身不会出现在 docker
     * 的输出里。
     *
     * <p>容器走 {@code {{json .}}}：{@code docker ps --format} 支持的占位符里
     * **没有** {@code .State}（只有 .Status），写成 {@code {{.State}}} 会让整条
     * 命令模板解析失败、一个容器都出不来——镜像却能正常列出，很容易误判成
     * "机器上没有容器"。JSON 输出同时带来 State 与 Status 两个字段，更稳。
     */
    static final String OVERVIEW_COMMAND =
        "echo @@PS; docker ps -a --format '{{json .}}' 2>&1; "
            + "echo @@IMG; docker images --format "
            + "'{{.ID}}|{{.Repository}}|{{.Tag}}|{{.Size}}|{{.CreatedSince}}' 2>&1; "
            + "echo @@DF; docker system df --format '{{.Type}}|{{.Size}}|{{.Reclaimable}}' 2>&1; "
            + "echo @@NET; docker network ls -q 2>/dev/null | wc -l; "
            + "echo @@VOL; docker volume ls -q 2>/dev/null | wc -l; "
            + "echo @@CMP; docker compose ls --format json 2>&1; "
            + "echo @@MIRROR; docker info --format '{{json .RegistryConfig.Mirrors}}' 2>&1; "
            + "echo @@NETLS; docker network inspect $(docker network ls -q 2>/dev/null) "
            + "--format '{{.Name}}|{{.Driver}}|{{range .IPAM.Config}}{{.Subnet}}{{end}}|{{range .IPAM.Config}}{{.Gateway}}{{end}}' 2>&1; "
            + "echo @@VOLLS; docker volume ls --format '{{.Name}}|{{.Driver}}|{{.Mountpoint}}' 2>&1; "
            + "echo @@VER; docker version --format '{{.Server.Version}}' 2>&1";

    private final HostService hostService;
    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;
    private final ManagedExecutor managed;
    private final ContainerRecordRepo recordRepo;

    public ContainerService(HostService hostService, SshExecutor ssh, SshReadGate gate,
                            AuditQueryService audit, ManagedExecutor managed,
                            ContainerRecordRepo recordRepo) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
        this.managed = managed;
        this.recordRepo = recordRepo;
    }

    public ContainerModels.Overview overview(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        SshExecutor.SshExecResult r = exec(h, OVERVIEW_COMMAND, "容器概览", operator);
        // 即使命令整体判失败，输出里也可能已经有可用内容（比如 docker 不存在时
        // 的报错文本），交给解析层判断，避免把"没装 docker"说成"连不上主机"。
        return buildOverview(h, r.stdout() == null ? "" : r.stdout());
    }

    /**
     * 启停容器。
     *
     * <p>命令里只出现校验过的十六进制 ID 和固定动作词，不接受任意字符串。
     * 这是平台少数会改变被管机器状态的操作，所以单独写审计、失败原样抛出。
     */
    public String control(Long hostId, String containerId, String action, String operator) {
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);
        if (!ContainerParsers.isValidContainerId(containerId)) {
            throw new com.aiops.common.BizException(400, "容器 ID 不合法");
        }
        String act = switch (action == null ? "" : action.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "start", "stop", "restart", "pause", "unpause" ->
                action.trim().toLowerCase(java.util.Locale.ROOT);
            default -> throw new com.aiops.common.BizException(400,
                "只支持 start / stop / restart / pause / unpause");
        };
        SshExecutor.SshExecResult r = exec(h,
            "docker " + act + " " + containerId + " 2>&1", "容器" + act + " " + containerId, operator);
        if (r == null || !r.isSuccess()) {
            throw new com.aiops.common.BizException(502,
                r == null ? "连接主机失败" : trim(r.stdout() + " " + r.errorMessage()));
        }
        return r.stdout() == null ? "" : r.stdout().trim();
    }

    /** 删除容器；force=true 时连运行中的一起删（与 docker rm -f 一致）。 */
    public String remove(Long hostId, String containerId, boolean force, String operator) {
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);
        if (!ContainerParsers.isValidContainerId(containerId)) {
            throw new com.aiops.common.BizException(400, "容器 ID 不合法");
        }
        SshExecutor.SshExecResult r = exec(h,
            "docker rm " + (force ? "-f " : "") + containerId + " 2>&1", "容器删除 " + containerId, operator);
        if (r == null || !r.isSuccess()) {
            throw new com.aiops.common.BizException(502,
                r == null ? "连接主机失败" : trim(r.stdout() + " " + r.errorMessage()));
        }
        return r.stdout() == null ? "" : r.stdout().trim();
    }

    // ================= 写操作：创建 / 拉取 / 删除镜像 / 重命名 =================
    //
    // 与上面的只读方法分成两段，是因为它们的执行通道不同：
    // 只读走本类自带的 exec()（不落完整审计），写走 ManagedExecutor（统一审计
    // 来源 CONTAINER_WRITE、统一超时上限、统一失败处理）。混在一起写会让人以为
    // 它们在安全等级上一样。

    /**
     * 创建容器的表单：严格白名单，不是全部 docker run 参数。
     *
     * <p>刻意**不开放**的几项，原因都是同一个 —— 它们能把容器变成宿主机的 root：
     * {@code --privileged}、{@code --pid=host}、{@code --network=host}、
     * {@code --cap-add}、{@code --security-opt}，以及挂载宿主机的 docker socket。
     * 这些不是「还没做」，是不做。
     */
    public record CreateForm(String name, String image, List<String> ports, List<String> volumes,
                             List<String> env, String restart, String command, String note) {
    }

    /**
     * 创建容器：{@code docker run -d}。
     *
     * <p>成功后再往 {@code container_record} 写一条记录。记录失败不回滚容器 ——
     * 容器已经起来了，假装失败只会让人重复创建。这里把「已创建但没记录」如实返回。
     */
    public ContainerModels.CreatedContainer createContainer(Long hostId, String operator,
                                                            CreateForm form) {
        Host h = managed.require(hostId, operator);
        CreateForm f = form == null
            ? new CreateForm(null, null, List.of(), List.of(), List.of(), null, null, null)
            : form;
        String command = buildRunCommand(f);
        String out = managed.write(h.getId(), operator, "创建容器 " + f.name(),
            ManagedSource.CONTAINER_WRITE, command, SLOW_TIMEOUT_SECONDS);
        String containerId = firstLine(out);
        boolean recorded = record(hostId, operator, f);
        log.info("容器已创建 host={} name={} by={}", hostId, f.name(), operator);
        return new ContainerModels.CreatedContainer(containerId, f.name(),
            normalizeImage(f.image()), command, recorded);
    }

    /**
     * 拉取镜像：{@code docker pull}。
     *
     * @param image {@code [registry/]repo}，不带标签
     * @param tag   标签；为空表示默认 latest
     */
    public String pullImage(Long hostId, String operator, String image, String tag) {
        Host h = managed.require(hostId, operator);
        String ref = pullRef(image, tag);
        String command = "docker pull " + ManagedArgs.quote(ref) + " 2>&1";
        String out = managed.write(h.getId(), operator, "拉取镜像 " + ref,
            ManagedSource.CONTAINER_WRITE, command, SLOW_TIMEOUT_SECONDS);
        log.info("镜像已拉取 host={} image={} by={}", hostId, ref, operator);
        return out;
    }

    /** 删除镜像：{@code docker rmi}；force=true 时带 {@code -f}。 */
    public String removeImage(Long hostId, String operator, String imageId, boolean force) {
        Host h = managed.require(hostId, operator);
        String ref = imageId == null ? "" : imageId.trim();
        if (!IMAGE_ANY.matcher(ref).matches()) {
            throw new BizException(400, "镜像 ID 或名称不合法");
        }
        String command = "docker rmi " + (force ? "-f " : "") + ManagedArgs.quote(ref) + " 2>&1";
        String out = managed.write(h.getId(), operator, "删除镜像 " + ref,
            ManagedSource.CONTAINER_WRITE, command, FAST_TIMEOUT_SECONDS);
        log.info("镜像已删除 host={} image={} by={}", hostId, ref, operator);
        return out;
    }

    /** 清理悬空镜像：{@code docker image prune -f}（只清 dangling，按 docker 的默认语义）。 */
    public String pruneImages(Long hostId, String operator) {
        Host h = managed.require(hostId, operator);
        String out = managed.write(h.getId(), operator, "清理悬空镜像",
            ManagedSource.CONTAINER_WRITE, "docker image prune -f 2>&1", FAST_TIMEOUT_SECONDS);
        log.info("悬空镜像已清理 host={} by={}", hostId, operator);
        return out;
    }

    /** 重命名容器：{@code docker rename}。 */
    public String renameContainer(Long hostId, String operator, String containerId,
                                  String newName) {
        Host h = managed.require(hostId, operator);
        if (!ContainerParsers.isValidContainerId(containerId)) {
            throw new BizException(400, "容器 ID 不合法");
        }
        String name = ManagedArgs.name(newName, "容器名");
        String command = "docker rename " + containerId.strip() + " " + ManagedArgs.quote(name)
            + " 2>&1";
        String out = managed.write(h.getId(), operator, "重命名容器 " + containerId,
            ManagedSource.CONTAINER_WRITE, command, FAST_TIMEOUT_SECONDS);
        log.info("容器已重命名 host={} id={} name={} by={}", hostId, containerId, name, operator);
        return out;
    }

    /**
     * 拼 {@code docker run -d} 命令。**所有参数在拼接前逐个校验**，没有一个原样透传。
     *
     * <p>启动命令的处理方式是 {@code sh -c '<command>'}：用户填的那串字符被
     * {@link ManagedArgs#quote} 包成**一个**参数交给 docker CLI，宿主机 shell 不会
     * 展开它；容器内的 sh 再把它当脚本执行。这正对应界面上的说明
     * 「等价于在容器内执行任意命令」—— 能力留在容器内，宿主机命令行不受影响。
     *
     * <p>package-private 是为了单测能直接比对拼出来的字符串，不需要连主机。
     */
    static String buildRunCommand(CreateForm form) {
        if (form == null) {
            throw new BizException(400, "请求体不能为空");
        }
        String name = ManagedArgs.name(form.name(), "容器名");
        String image = normalizeImage(form.image());
        String restart = ManagedArgs.oneOf(
            isBlank(form.restart()) ? "no" : form.restart(), "重启策略",
            "no", "always", "unless-stopped", "on-failure");

        List<String> parts = new ArrayList<>();
        parts.add("docker");
        parts.add("run");
        parts.add("-d");
        parts.add("--name");
        parts.add(ManagedArgs.quote(name));
        parts.add("--restart");
        parts.add(restart);

        List<String> ports = bounded(form.ports(), "端口映射");
        for (String raw : ports) {
            parts.add("-p");
            parts.add(ManagedArgs.quote(portMapping(raw)));
        }

        List<String> volumes = bounded(form.volumes(), "挂载");
        for (String raw : volumes) {
            parts.add("-v");
            parts.add(ManagedArgs.quote(volumeMapping(raw)));
        }

        List<String> envs = bounded(form.env(), "环境变量");
        for (String raw : envs) {
            parts.add("-e");
            parts.add(ManagedArgs.quote(envEntry(raw)));
        }

        parts.add(ManagedArgs.quote(image));

        String command = form.command() == null ? "" : form.command().trim();
        if (!command.isEmpty()) {
            String cmd = ManagedArgs.line(command, "启动命令", MAX_COMMAND_CHARS);
            if (!cmd.isEmpty()) {
                parts.add("sh");
                parts.add("-c");
                parts.add(ManagedArgs.quote(cmd));
            }
        }
        // stderr 合并进 stdout：docker 的报错常在 stderr，ManagedExecutor 只回 stdout
        return String.join(" ", parts) + " 2>&1";
    }

    /** 端口映射：{@code hostPort:containerPort}，两端都过 {@link ManagedArgs#port}。 */
    private static String portMapping(String raw) {
        String v = raw == null ? "" : raw.trim();
        String[] p = v.split(":", -1);
        if (p.length != 2) {
            throw new BizException(400, "端口映射要写成 主机端口:容器端口，例如 8080:80");
        }
        int host = ManagedArgs.port(parsePort(p[0]), "主机端口");
        int container = ManagedArgs.port(parsePort(p[1]), "容器端口");
        return host + ":" + container;
    }

    /**
     * 挂载：{@code hostPath:containerPath}。
     *
     * <p>宿主机路径先按 docker socket 专门判一次（报错要能让人看懂「等于把宿主机交给容器」），
     * 再过系统关键目录黑名单，最后才走 {@link ManagedArgs#absPath}。
     */
    private static String volumeMapping(String raw) {
        String v = raw == null ? "" : raw.trim();
        String[] p = v.split(":", -1);
        if (p.length != 2) {
            throw new BizException(400, "挂载要写成 宿主机路径:容器路径，例如 /srv/web:/usr/share/nginx/html");
        }
        String host = ManagedArgs.absPath(p[0], "宿主机路径");
        String container = ManagedArgs.absPath(p[1], "容器路径");
        if (host.equals("/var/run/docker.sock") || host.equals("/run/docker.sock")) {
            throw new BizException(400,
                "不能挂载 docker socket（/var/run/docker.sock 或 /run/docker.sock）——"
                    + "挂载它等于把宿主机交给容器，容器内可以直接控制整台机器上的所有容器");
        }
        if (host.equals("/var") || host.equals("/var/lib")) throw new BizException(400, "不能挂载系统数据目录");
        for (String denied : DENY_MOUNT) {
            if (host.equals(denied) || host.startsWith(denied.equals("/") ? "//" : denied + "/")) {
                throw new BizException(400, "不能挂载系统关键路径 " + denied
                    + "（会暴露或覆盖宿主机系统文件）");
            }
        }
        return host + ":" + container;
    }

    /** 环境变量：{@code KEY=VALUE}，KEY 走白名单正则，VALUE 过 {@link ManagedArgs#line}。 */
    private static String envEntry(String raw) {
        String v = raw == null ? "" : raw.trim();
        int eq = v.indexOf('=');
        if (eq <= 0) {
            throw new BizException(400, "环境变量要写成 KEY=VALUE");
        }
        String key = v.substring(0, eq);
        if (!ENV_KEY.matcher(key).matches()) {
            throw new BizException(400, "环境变量名只能用字母、数字和下划线，且不能以数字开头：" + key);
        }
        String value = ManagedArgs.line(v.substring(eq + 1), "环境变量 " + key + " 的值",
            MAX_ENV_VALUE_CHARS);
        /*
         * 值里允许出现 `--xxx`：整串在单引号里是 docker 的**一个**参数，
         * shell 不会再拆，docker 也不会把参数内部按空格重新分词。
         *
         * <p>真正需要拒绝的是「值跑到参数位置之外」—— 那些路径（名字、镜像、
         * 端口、卷）各自有更严的校验，且都不允许空格。这里如果也拒 `--`，
         * 会误伤 `PATH=/opt/--bin` 这类正常值，收益为零。
         */
        return key + "=" + value;
    }

    private static List<String> bounded(List<String> raw, String label) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (String item : raw) {
            if (item == null || item.trim().isEmpty()) {
                continue;
            }
            if (item.length() > MAX_ITEM_CHARS) {
                throw new BizException(400, label + "的每一项最多 " + MAX_ITEM_CHARS + " 个字符");
            }
            out.add(item);
        }
        if (out.size() > MAX_ITEMS) {
            throw new BizException(400, label + "最多 " + MAX_ITEMS + " 项");
        }
        return out;
    }

    /** 镜像名：先过正则，再按是否有标签返回规范写法。 */
    static String normalizeImage(String raw) {
        String v = raw == null ? "" : raw.trim();
        if (!IMAGE_REF.matcher(v).matches()) {
            throw new BizException(400,
                "镜像名格式不对，示例：nginx、nginx:1.27、halohub/halo:2.26、127.0.0.1:5000/app:v1");
        }
        /*
         * 正则里的端口是 1~5 位数字，挡不住 99999 这种写法。
         * 注册表端口和 TCP 端口是同一套取值范围，按 65535 卡一道。
         * 判据：第一个冒号前面不含斜杠时，那段是「主机:端口」。
         */
        int colon = v.indexOf(':');
        int slash = v.indexOf('/');
        if (colon > 0 && (slash < 0 || colon < slash)) {
            String portText = v.substring(colon + 1, slash < 0 ? v.length() : slash);
            if (portText.chars().allMatch(Character::isDigit)) {
                int port = Integer.parseInt(portText);
                if (port < 1 || port > 65535) {
                    throw new BizException(400, "镜像仓库端口必须在 1~65535 之间：" + portText);
                }
            }
        }
        return v;
    }

    /** pull 用的完整引用：image 不带标签，tag 为空表示 latest。 */
    static String pullRef(String image, String tag) {
        String img = normalizeImage(image);
        String t = tag == null ? "" : tag.trim();
        if (t.isEmpty()) {
            return img;
        }
        if (!IMAGE_TAG.matcher(t).matches()) {
            throw new BizException(400, "标签格式不对，只能用字母、数字、点、下划线和短横线");
        }
        if (img.contains(":")) {
            throw new BizException(400, "镜像名里已经带了标签，不要再单独填标签");
        }
        return img + ":" + t;
    }

    private static Integer parsePort(String raw) {
        try {
            return Integer.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            throw new BizException(400, "端口必须是数字");
        }
    }

    /** 记录「谁通过平台建的」；写库失败只记日志，不影响已创建的容器。 */
    private boolean record(Long hostId, String operator, CreateForm form) {
        try {
            ContainerRecord r = new ContainerRecord();
            r.setHostId(hostId);
            r.setName(ManagedArgs.name(form.name(), "容器名"));
            r.setImage(normalizeImage(form.image()));
            r.setPorts(String.join("\n", bounded(form.ports(), "端口映射")));
            r.setVolumes(String.join("\n", bounded(form.volumes(), "挂载")));
            r.setEnv(String.join("\n", bounded(form.env(), "环境变量")));
            r.setCreatedBy(operator);
            String note = form.note() == null ? "" : form.note().trim();
            r.setNote(note.isEmpty() ? null : ManagedArgs.line(note, "备注", 255));
            recordRepo.save(r);
            return true;
        } catch (RuntimeException e) {
            log.warn("容器已创建但记录失败 host={} name={}: {}", hostId, form.name(), e.toString());
            return false;
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String firstLine(String s) {
        return s == null ? "" : s.lines().findFirst().orElse("").trim();
    }

    /** 镜像仓库配置：加速器地址 + 已登录的仓库（不含任何凭据）。 */
    static final String REGISTRY_COMMAND =        "echo @@MIRRORS; docker info --format '{{json .RegistryConfig.Mirrors}}' 2>&1; "
            + "echo @@AUTHS; "
            + "(cat ~/.docker/config.json 2>/dev/null || echo '{}') | tr ',' '\\n' "
            + "| grep -o '\"[a-zA-Z0-9._:/-]*\"[ ]*:' | tr -d '\": ' | head -20; "
            + "echo @@END";

    public ContainerModels.Registry registry(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        SshExecutor.SshExecResult r = exec(h, REGISTRY_COMMAND, "镜像仓库配置", operator);
        String raw = r.stdout() == null ? "" : r.stdout();

        List<String> mirrors = new ArrayList<>();
        String mirrorJson = ContainerParsers.between(raw, "@@MIRRORS", "@@AUTHS").trim();
        for (String part : mirrorJson.replace("[", "").replace("]", "").replace("\"", "").split(",")) {
            String t = part.trim();
            if (!t.isEmpty() && !t.equals("null")) {
                mirrors.add(t);
            }
        }

        List<String> auths = new ArrayList<>();
        for (String line : ContainerParsers.between(raw, "@@AUTHS", "@@END").split("\n")) {
            String t = line.trim();
            if (!t.isEmpty() && !t.startsWith("auths") && !t.equals("{}")) {
                auths.add(t);
            }
        }

        boolean available = !mirrorJson.startsWith("Cannot connect")
            && !mirrorJson.startsWith("error");
        return new ContainerModels.Registry(mirrors, auths, available,
            available ? null : "读不到 docker 配置（可能没有运行 docker 守护进程）");
    }

    private static String trim(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > 300 ? t.substring(0, 300) : t;
    }

    /**
     * Docker 守护进程的当前配置。
     *
     * <p>{@code daemon.json} 用 cat 直接读：普通用户通常没有读权限，读不到就把
     * 报错原文留给页面展示，而不是假装文件不存在。
     *
     * <p>IPv6 不取 {@code docker info} 的字段：Docker 29 已经删掉 {@code .EnableIPv6}，
     * 模板里写一个不存在的字段会让 Go 模板在那一处直接中断，后面的字段全部丢失
     * （表现为「默认运行时」莫名其妙变成空）。改读 bridge 网络的同名字段。
     */
    static final String SETTING_COMMAND =
        "echo @@VER; docker version --format '{{.Server.Version}}' 2>&1; "
            + "echo @@INFO; docker info --format "
            + "'driver={{.Driver}}|root={{.DockerRootDir}}|log={{.LoggingDriver}}"
            + "|cgroup={{.CgroupDriver}}|runtime={{.DefaultRuntime}}' 2>&1; "
            + "echo @@IPV6; docker network inspect bridge "
            + "--format '{{json .EnableIPv6}}' 2>&1; "
            + "echo @@MIRROR; docker info --format '{{json .RegistryConfig.Mirrors}}' 2>&1; "
            + "echo @@DF; docker system df --format '{{.Type}}|{{.Size}}|{{.Reclaimable}}' 2>&1; "
            + "echo @@DAEMON; cat /etc/docker/daemon.json 2>&1; "
            + "echo @@SOCK; ls -l /var/run/docker.sock 2>&1; "
            + "echo @@END";

    public ContainerModels.DaemonSetting setting(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        SshExecutor.SshExecResult r = exec(h, SETTING_COMMAND, "容器守护进程配置", operator);
        return parseSetting(r.stdout() == null ? "" : r.stdout());
    }

    /** 解析层与 SSH 解耦：daemon.json 读不到时保留原文，便于区分"没权限"和"没文件"。 */
    static ContainerModels.DaemonSetting parseSetting(String raw) {
        String ver = ContainerParsers.between(raw, "@@VER", "@@INFO").trim();
        String info = ContainerParsers.between(raw, "@@INFO", "@@IPV6").trim();

        java.util.Map<String, String> kv = new java.util.HashMap<>();
        if (info.contains("driver=")) {
            for (String part : info.split("\\|")) {
                int eq = part.indexOf('=');
                if (eq > 0) {
                    kv.put(part.substring(0, eq).trim(), part.substring(eq + 1).trim());
                }
            }
        }

        String ipv6 = ContainerParsers.between(raw, "@@IPV6", "@@MIRROR").trim();

        List<String> mirrors = new ArrayList<>();
        String mirrorJson = ContainerParsers.between(raw, "@@MIRROR", "@@DF").trim();
        for (String part : mirrorJson.replace("[", "").replace("]", "").replace("\"", "").split(",")) {
            String t = part.trim();
            if (!t.isEmpty() && !t.equals("null")) {
                mirrors.add(t);
            }
        }

        List<ContainerModels.DiskUse> disk = new ArrayList<>();
        for (String line : ContainerParsers.between(raw, "@@DF", "@@DAEMON").split("\n")) {
            String[] p = line.trim().split("\\|", -1);
            if (p.length >= 3 && !p[0].isBlank()) {
                disk.add(new ContainerModels.DiskUse(p[0], p[1],
                    p[2].isBlank() ? "-" : p[2]));
            }
        }

        String daemonRaw = ContainerParsers.between(raw, "@@DAEMON", "@@SOCK").trim();
        boolean daemonReadable = !daemonRaw.isEmpty() && !daemonRaw.contains("Permission denied")
            && !daemonRaw.contains("No such file") && !daemonRaw.startsWith("cat:");
        String daemonReason = null;
        if (!daemonReadable) {
            daemonReason = daemonRaw.isEmpty() ? "目标机上没有这个文件"
                : trim(daemonRaw);
        }

        // socket 段是 ls -l 的输出：能列出文件说明路径存在且当前账号可访问。
        String sockRaw = ContainerParsers.between(raw, "@@SOCK", "@@END").trim();
        boolean socketExists = !sockRaw.isEmpty() && sockRaw.contains("docker.sock")
            && !sockRaw.contains("No such file") && !sockRaw.contains("Permission denied");
        String socketPath = socketExists ? "/var/run/docker.sock" : null;

        // 版本段拿到的一定是版本号；没装 docker 或守护进程没起时这里会是报错原文。
        boolean available = !ver.isBlank() && !ver.startsWith("docker")
            && !ver.contains("command not found") && !ver.startsWith("error")
            && !ver.contains("Cannot connect") && !ver.contains("permission denied");
        return new ContainerModels.DaemonSetting(available,
            available ? null : trim(ver.isBlank() ? info : ver),
            ver, value(kv, "driver"), value(kv, "root"), value(kv, "log"),
            value(kv, "cgroup"), cleanIpv6(ipv6), value(kv, "runtime"),
            mirrors, disk, daemonReadable ? daemonRaw : null, daemonReason,
            boolFromJson(daemonReadable ? daemonRaw : null, "iptables"),
            boolFromJson(daemonReadable ? daemonRaw : null, "live-restore"),
            socketPath, socketExists);
    }

    /**
     * 从 daemon.json 原文里读一个布尔键。
     *
     * <p>三项状态：true / false / null（未配置）。未配置不等于 false —— docker 对
     * iptables 与 live-restore 的默认值不同，界面要能区分「显式关掉」和「没写」。
     */
    static Boolean boolFromJson(String json, String key) {
        if (json == null || json.isBlank()) {
            return null;
        }
        String needle = "\"" + key + "\"";
        int i = json.indexOf(needle);
        if (i < 0) {
            return null;
        }
        int colon = json.indexOf(':', i + needle.length());
        if (colon < 0) {
            return null;
        }
        String rest = json.substring(colon + 1).trim();
        if (rest.startsWith("true")) {
            return Boolean.TRUE;
        }
        if (rest.startsWith("false")) {
            return Boolean.FALSE;
        }
        return null;
    }

    /** bridge 网络的 EnableIPv6 只有 true/false/报错三种；报错时不假装是 false。 */
    private static String cleanIpv6(String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.equals("true") || t.equals("false")) {
            return t;
        }
        return "-";
    }

    private static String value(java.util.Map<String, String> kv, String key) {
        String v = kv.get(key);
        return v == null || v.isBlank() || v.equals("<no value>") ? "-" : v;
    }

    /**
     * 只读诊断：确认 SSH 会话里到底是哪个 docker。
     *
     * <p>命令是平台写死的，不接受任何外部输入。当"镜像看得到、容器却是空的"时，
     * 常见原因是 SSH 用户的 docker context / DOCKER_HOST 指向了另一个守护进程
     * （面板自带 docker、rootless docker、或远程 docker host）。
     */
    static final String DIAGNOSTIC_COMMAND =
        "echo @@WHO; id -un 2>&1; id -Gn 2>&1; "
            + "echo @@WHICH; which docker 2>&1; docker --version 2>&1; "
            + "echo @@ENV; echo DOCKER_HOST=${DOCKER_HOST:-<unset>} 2>&1; "
            + "echo @@CTX; docker context ls --format '{{.Name}}|{{.DockerEndpoint}}|{{.Current}}' 2>&1; "
            + "echo @@INFO; docker info --format "
            + "'name={{.Name}} containers={{.Containers}} running={{.ContainersRunning}} images={{.Images}}' 2>&1";

    public String diagnostics(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        SshExecutor.SshExecResult r = exec(h, DIAGNOSTIC_COMMAND, "容器诊断", operator);
        return r.stdout() == null ? "" : r.stdout();
    }

    /**
     * 原样返回一次概览命令的输出，用于排查"为什么列表是空的"。
     *
     * <p>只看不改，和概览走同一条权限校验；输出里可能有容器名与镜像地址，
     * 因此同样只对能使用这台主机的账号开放。
     */
    public String rawOutput(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        SshExecutor.SshExecResult r = exec(h, OVERVIEW_COMMAND, "容器原始输出", operator);
        return r.stdout() == null ? "" : r.stdout();
    }

    /**
     * 把一次复合命令的输出变成概览对象；解析层与 SSH 解耦，便于单测。
     */
    static ContainerModels.Overview buildOverview(Host h, String raw) {
        ContainerParsers.Sections sec = ContainerParsers.split(raw);
        String reason = ContainerParsers.unavailableReason(sec.ps(), sec.images());
        List<ContainerModels.ContainerItem> containers = ContainerParsers.containers(sec.ps());
        List<ContainerModels.ImageItem> images = ContainerParsers.images(sec.images());

        if (reason == null && containers.isEmpty() && images.isEmpty()
            && ContainerParsers.version(sec.version()).isEmpty()) {
            reason = "没有读到任何 docker 信息（目标主机可能没有运行容器）";
        }

        int running = 0;
        int stopped = 0;
        for (ContainerModels.ContainerItem c : containers) {
            if ("running".equalsIgnoreCase(c.state())) {
                running++;
            } else {
                stopped++;
            }
        }
        List<ContainerModels.ComposeItem> composeList = new ArrayList<>();
        // 拿不到 docker（没权限/没装）时这一段只会是报错文本，不能当成「编排项目」统计，
        // 否则概览里会出现「编排 1 个」，点进去却是一行 permission denied。
        if (reason == null) {
            composeList = ContainerParsers.composeProjects(
                ContainerParsers.between(raw, "@@CMP", "@@MIRROR"));
        }

        List<ContainerModels.DiskUse> disk = new ArrayList<>();
        for (String line : ContainerParsers.between(raw, "@@DF", "@@NET").split("\n")) {
            String[] p2 = line.trim().split("\\|");
            if (p2.length >= 3 && !p2[0].isEmpty()) {
                disk.add(new ContainerModels.DiskUse(p2[0], p2[1], p2[2]));
            }
        }
        return new ContainerModels.Overview(
            h.getId(), h.getName(), reason == null, reason,
            ContainerParsers.version(sec.version()),
            containers.size(), running, stopped,
            ContainerParsers.count(ContainerParsers.between(raw, "@@NET", "@@VOL")),
            ContainerParsers.count(ContainerParsers.between(raw, "@@VOL", "@@CMP")),
            composeList.size(),
            disk,
            ContainerParsers.between(raw, "@@MIRROR", "@@NETLS").trim(),
            containers, images,
            parseNetworks(ContainerParsers.between(raw, "@@NETLS", "@@VOLLS")),
            parseVolumes(ContainerParsers.between(raw, "@@VOLLS", "@@VER")),
            composeList);
    }

    private static List<ContainerModels.NetworkItem> parseNetworks(String section) {
        List<ContainerModels.NetworkItem> out = new ArrayList<>();
        for (String line : section.split("\\n")) {
            String[] p = line.trim().split("\\|", -1);
            if (p.length >= 4 && !p[0].isBlank()) {
                out.add(new ContainerModels.NetworkItem(p[0], p[1],
                    p[2].isBlank() ? "-" : p[2], p[3].isBlank() ? "-" : p[3]));
            }
        }
        return out;
    }

    private static List<ContainerModels.VolumeItem> parseVolumes(String section) {
        List<ContainerModels.VolumeItem> out = new ArrayList<>();
        for (String line : section.split("\\n")) {
            String[] p = line.trim().split("\\|", -1);
            if (p.length >= 2 && !p[0].isBlank()) {
                out.add(new ContainerModels.VolumeItem(p[0], p[1],
                    p.length >= 3 && !p[2].isBlank() ? p[2] : "-"));
            }
        }
        return out;
    }

    /**
     * 读取容器最近若干行日志。命令里只出现校验过的十六进制 ID，
     * 不接受任意字符串，避免把用户输入拼进命令行。
     */
    public String logs(Long hostId, String containerId, int tail, String operator) {
        if (!ContainerParsers.isValidContainerId(containerId)) {
            throw new BizException(400, "容器 ID 格式不正确");
        }
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        int n = Math.max(LOG_TAIL_MIN, Math.min(tail, LOG_TAIL_MAX));
        String cmd = "docker logs --tail " + n + " " + containerId.strip() + " 2>&1";
        SshExecutor.SshExecResult r = exec(h, cmd, "容器日志", operator);
        String output = java.util.Objects.toString(r.stdout(), "");
        if (r.stderr() != null && !r.stderr().isEmpty()) {
            output += (output.isEmpty() || output.endsWith("\n") ? "" : "\n") + r.stderr();
        }
        if (!r.isSuccess()) {
            String reason = r.errorMessage() == null || r.errorMessage().isBlank() ? output : r.errorMessage();
            if (reason.isBlank()) reason = r.timedOut() ? "请求超时" : "退出码 " + r.exitCode();
            throw new BizException(502, "读取容器日志失败：" + trim(AuditQueryService.redactOnly(reason)));
        }
        // 日志里可能有连接串/口令；展示前复用既有脱敏规则，原文不写审计。
        return AuditQueryService.redactOnly(output);
    }

    /**
     * 统一执行只读命令：有界准入 + 最小审计（操作者/主机/类别/状态/耗时）。
     * 输出不写审计，避免把容器日志或进程参数里的敏感信息落库。
     */
    private SshExecutor.SshExecResult exec(Host h, String command, String kind, String operator) {
        String password = hostService.decryptPassword(h);
        if (password == null) {
            throw new BizException(400, "这台主机没有可用的登录口令");
        }
        try (SshReadGate.Permit ignored = gate.acquire(h.getId())) {
            long started = System.nanoTime();
            SshExecutor.SshExecResult r = ssh.exec(h, password, command, SSH_TIMEOUT_SECONDS);
            long ms = r == null ? (System.nanoTime() - started) / 1_000_000 : r.durationMs();
            boolean ok = r != null && r.isSuccess();
            String reason = ok ? null : (r == null ? "连接主机失败"
                : (r.errorMessage() == null || r.errorMessage().isBlank()
                    ? "退出码 " + r.exitCode() : r.errorMessage()));
            try {
                audit.recordForHost(h, operator, kind, CommandAudit.SOURCE_CONTAINER,
                    ok, reason, r == null ? null : r.exitCode(), null, null, ms);
            } catch (RuntimeException ex) {
                // 审计失败不改变读取结果。
            }
            if (r == null) {
                throw new BizException(502, "连接主机失败");
            }
            return r;
        }
    }
}
