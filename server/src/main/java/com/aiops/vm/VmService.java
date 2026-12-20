package com.aiops.vm;

import com.aiops.managed.ManagedExecutor;
import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.managed.ManagedArgs;
import com.aiops.ops.RemotePathPolicy;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 虚拟机管理：通过 SSH 调用目标主机上的 {@code virsh}。
 *
 * <p>与容器模块同一套前提——平台不假设自己跑在宿主机上，所有信息都从被管主机读。
 * 只读的列表/详情不经过命令护栏（命令文本由平台写死）；
 * 启停、删除、改名会改变宿主机状态，参数一律先白名单校验再拼进命令行。
 */
@Service
public class VmService {

    /** virsh 要连 libvirtd，比普通命令慢；建连 + 查询留足余量。 */
    private static final int SSH_TIMEOUT_SECONDS = 40;

    /** 单块磁盘扩容后的总容量上限（GB）。前后端同一口径，超限拒绝而不是截断。 */
    static final int MAX_DISK_GB = 4096;
    private static final String PREPARE_DOMAIN_COMMAND = remoteScript("vm_domain_prepare.py");
    private static final String VOLUME_CHECK = remoteScript("vm_volume_guard.py");

    private static String remoteScript(String name) {
        try (var in = VmService.class.getResourceAsStream("/remote/" + name)) {
            if (in == null) throw new IllegalStateException("缺少虚拟机存储准备脚本");
            String encoded = java.util.Base64.getEncoder().encodeToString(in.readAllBytes());
            return "python3 -c 'import base64;exec(base64.b64decode(\"" + encoded + "\"))'";
        } catch (java.io.IOException e) {
            throw new IllegalStateException("无法读取虚拟机存储准备脚本", e);
        }
    }

    /**
     * 一次取齐环境与虚拟机列表。
     *
     * <p>标记行 @@VM| 后接名字，再跟 dominfo 的输出：名字单独成行，
     * 这样即使 dominfo 因权限失败，这台虚拟机仍然会出现在列表里。
     */
    static final String OVERVIEW_COMMAND =
        """
        export LC_ALL=C
        echo @@ENV
        if command -v virsh >/dev/null 2>&1; then available=YES; else available=NO; fi
        service=$(systemctl is-active libvirtd 2>/dev/null)
        printf '%s\n' "$available" "${service:-unknown}"
        virsh --version 2>/dev/null
        echo @@LIST
        if [ "$available" = YES ] && [ "$service" = active ]; then
          names=$(virsh list --all --name) || exit 1
          printf '%s\n' "$names" | while IFS= read -r d; do
            [ -n "$d" ] || continue
            printf '@@VM|%s\n' "$d"
            if info=$(virsh dominfo "$d" 2>/dev/null); then printf '%s\n' "$info"; fi
          done
        fi
        echo @@END
        printf 'CPU(s): '; getconf _NPROCESSORS_ONLN 2>/dev/null || echo ''
        grep '^MemAvailable:' /proc/meminfo 2>/dev/null; echo @@CAPACITY_END
        """;

    private final HostService hostService;    private final SshExecutor ssh;
    private final SshReadGate gate;
    private final AuditQueryService audit;

    /**
     * 部署授权：写操作（创建/改配置/开关机/删）要过这道关，只读不受影响。
     *
     * <p>可选注入：单测里不装配时跳过检查。
     */
    private com.aiops.deploy.DeployGrantService deployGrants;
    private VmQuotaService vmQuota;
    private final com.aiops.repo.UserRepositories.UserRepo userRepo;
    private final ManagedExecutor managed;
    private final SystemConfigService settings;
    public static final String POOL_DESCRIPTION_PREFIX = "vm.pool.";

    public VmService(HostService hostService, SshExecutor ssh, SshReadGate gate,
                     AuditQueryService audit,
                     com.aiops.repo.UserRepositories.UserRepo userRepo, SystemConfigService settings, ManagedExecutor managed) {
        this.hostService = hostService;
        this.ssh = ssh;
        this.gate = gate;
        this.audit = audit;
        this.userRepo = userRepo;
        this.settings = settings;
        this.managed = managed;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setDeployGrants(com.aiops.deploy.DeployGrantService deployGrants) {
        this.deployGrants = deployGrants;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setVmQuota(VmQuotaService vmQuota) {
        this.vmQuota = vmQuota;
    }

    public VmModels.Overview overview(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        SshExecutor.SshExecResult r = exec(h, OVERVIEW_COMMAND, "虚拟机列表", operator);
        String raw = r.stdout() == null ? "" : r.stdout();
        if (!r.isSuccess() || !raw.stripTrailing().endsWith("\n@@CAPACITY_END")
                || !raw.contains("\n@@LIST\n") || !raw.contains("\n@@END\n")) {
            String reason = r.errorMessage() == null ? r.stderr() : r.errorMessage();
            throw new BizException(502, "无法取得完整的虚拟机清单，请刷新重试"
                + (reason == null || reason.isBlank() ? "" : "：" + shortText(reason)));
        }
        VmModels.Environment env = VmParsers.environment(
            VmParsers.between(raw, "@@ENV", "@@LIST"));
        List<VmModels.VmItem> items = env.available()
            ? VmParsers.vms(VmParsers.between(raw, "@@LIST", "@@END"))
            : List.of();
        if (vmQuota != null && env.available()) {
            vmQuota.syncHostOverview(h, items);
        }
        var capacity = VmParsers.info(VmParsers.between(raw, "@@END", "@@CAPACITY_END"));
        int cpuCount = VmParsers.intOf(capacity.get("cpu(s)"), 0);
        String memory = capacity.get("memavailable");
        return new VmModels.Overview(h.getId(), h.getName(), env, items,
            cpuCount > 0 ? cpuCount : null, memory == null ? null : VmParsers.kbOf(memory));
    }

    private static final String NETWORK_ATTACHMENTS = """
        network_attachments() {
            domains=$(virsh list --all --name) || return 1
            active_persistent=$(virsh list --persistent --name) || return 1
            while IFS= read -r vm; do
                [ -n "$vm" ] || continue
                live=$(virsh domiflist "$vm") || return 1
                if printf '%s\\n' "$active_persistent" | grep -Fxq -- "$vm"; then
                    config=$(virsh domiflist "$vm" --inactive 2>/dev/null) || return 1
                else
                    config=
                fi
                printf '%s\\n%s\\n' "$live" "$config" | awk '$2=="network" {print $3}' | sort -u
            done <<EOF
        $domains
        EOF
            echo @@OK
        }
        """;

    static final String RESOURCES_COMMAND = NETWORK_ATTACHMENTS + """
        export LC_ALL=C
        echo @@NET
        virsh net-list --all 2>&1 || exit 1
        echo @@NETXML
        virsh net-list --all --name | while IFS= read -r n; do
            [ -n "$n" ] || continue
            xml=$(virsh net-dumpxml "$n" --inactive 2>/dev/null || virsh net-dumpxml "$n" 2>/dev/null) || continue
            count=
            if leases=$(virsh net-dhcp-leases "$n" 2>/dev/null); then
                count=$(printf '%s\\n' "$leases" | awk '$4=="ipv4" {print $5}' | sort -u | wc -l | tr -d ' ')
            fi
            printf '%s|%s|%s\\n' "$n" "$(printf '%s' "$xml" | base64 -w0)" "$count"
        done
        echo @@ATTACH
        network_attachments 2>/dev/null
        echo @@POOL
        virsh pool-list --all 2>&1 || exit 1
        echo @@POOLXML
        virsh pool-list --all --name | while IFS= read -r p; do
            [ -n "$p" ] || continue
            xml=$(virsh pool-dumpxml "$p" 2>/dev/null) || continue
            printf '%s|%s\\n' "$p" "$(printf '%s' "$xml" | base64 -w0)"
        done
        echo @@VOL
        virsh pool-list --name | while IFS= read -r p; do
            [ -n "$p" ] || continue
            virsh vol-list "$p" 2>/dev/null | awk -v pool="$p" 'NR>2 && NF>=2 {name=$1; $1=""; sub(/^ +/,""); print pool"|"name"|"$0}'
        done
        echo @@END
        """;

    public VmModels.VmResources resources(Long hostId, String operator) {
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        SshExecutor.SshExecResult r = exec(h, RESOURCES_COMMAND, "虚拟机资源", operator);
        String raw = r.stdout() == null ? "" : r.stdout();
        if (!r.isSuccess()) throw new BizException(502, "读取虚拟机资源失败：" + shortText(raw + " " + r.stderr()));

        var pools = VmParsers.resourceRows(VmParsers.between(raw, "@@POOLXML", "@@VOL"));
        var networks = VmParsers.resourceRows(VmParsers.between(raw, "@@NETXML", "@@ATTACH"));
        var attachments = VmParsers.between(raw, "@@ATTACH", "@@POOL");
        List<VmModels.VmStorage> storages = VmParsers.storages(
                VmParsers.between(raw, "@@POOL", "@@POOLXML")).stream()
            .map(p -> {
                var xml = VmResourceXml.read(pools.get(p.name()));
                String uuid = VmResourceXml.value(xml, "uuid");
                String description = uuid.matches("[0-9a-fA-F-]{36}") && settings != null
                    ? settings.get(poolDescriptionKey(hostId, uuid)) : "";
                return new VmModels.VmStorage(p.name(), p.state(), p.autostart(),
                    VmResourceXml.value(xml, "@type"), VmResourceXml.value(xml, "target/path"), description);
            })
            .toList();

        return new VmModels.VmResources(
            VmParsers.networks(VmParsers.between(raw, "@@NET", "@@NETXML")).stream()
                .map(n -> VmParsers.networkDetails(n, networks.getOrDefault(n.name(), ""), attachments)).toList(),
            storages,
            VmParsers.volumes(VmParsers.between(raw, "@@VOL", "@@END")));
    }

    public record CreateNetworkRequest(String name, String type, String cidr, String gateway,
                                       String dhcpStart, String dhcpEnd, String device,
                                       boolean autostart, String description) {}

    public record CreatePoolRequest(String name, String path, boolean autostart, String description) {}

    public String createNetwork(Long hostId, CreateNetworkRequest request, String operator) {
        String name = ManagedArgs.name(request.name(), "网络名称");
        String description = description(request.description());
        String body = VmResourceXml.networkBody(request);
        String preflight = switch (request.type().toLowerCase(Locale.ROOT).trim()) {
            case "bridge" -> "[ -d /sys/class/net/" + request.device()
                + "/bridge ] || { echo '目标主机上没有这个 Linux 网桥'; exit 1; }\n";
            case "macvtap" -> "[ -d /sys/class/net/" + request.device()
                + " ] || { echo '目标主机上没有这张网卡'; exit 1; }\n";
            default -> "";
        };
        String metadata = "<metadata><opsmind:description xmlns:opsmind='" + VmResourceXml.NETWORK_METADATA_URI
            + "'>" + VmResourceXml.escape(description) + "</opsmind:description></metadata>";
        return defineResource(hostId, "net", name, UUID.randomUUID(), metadata + body,
            request.autostart(), preflight, operator, "创建虚拟网络");
    }

    public String createPool(Long hostId, CreatePoolRequest request, String operator) {
        String name = ManagedArgs.name(request.name(), "存储池名称");
        String rawPath = request.path();
        if (rawPath == null || rawPath.length() > 1024 || rawPath.chars().anyMatch(Character::isISOControl)) {
            throw new BizException(400, "请输入有效的目标主机目录路径");
        }
        String path = RemotePathPolicy.uploadTarget(rawPath);
        RemotePathPolicy.downloadSource(path);
        if (!path.matches("/(?:var/lib/libvirt/images|data/[^/]+|mnt/[^/]+|srv/[^/]+|opt/[^/]+|home/[^/]+/[^/]+|var/tmp/[^/]+|tmp/[^/]+)(?:/.*)?")) {
            throw new BizException(400, "请选择独立的数据目录，例如 /var/lib/libvirt/images 或 /data/vms");
        }
        String quoted = ManagedArgs.quote(path);
        String preflight = "[ -d " + quoted + " ] && [ \"$(realpath -e -- " + quoted + ")\" = " + quoted
            + " ] || { echo '目录不存在、不可访问或经过符号链接'; exit 1; }\n";
        UUID uuid = UUID.randomUUID();
        String description = description(request.description());
        String result = defineResource(hostId, "pool", name, uuid,
            "<target><path>" + VmResourceXml.escape(path) + "</path></target>", request.autostart(),
            preflight, operator, "创建存储池");
        if (!description.isEmpty()) {
            try {
                settings.set(poolDescriptionKey(hostId, uuid.toString()), description);
            } catch (RuntimeException e) {
                return "存储池已创建，描述保存失败";
            }
        }
        return result;
    }

    private static String poolDescriptionKey(Long hostId, String uuid) {
        return POOL_DESCRIPTION_PREFIX + hostId + "." + uuid;
    }

    private static String description(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.length() > 500 || text.codePoints().anyMatch(cp ->
            cp < 32 && cp != '\n' && cp != '\r' && cp != '\t' || cp >= 0xd800 && cp <= 0xdfff
                || cp == 0xfffe || cp == 0xffff)) {
            throw new BizException(400, "描述最多 500 字，且不能包含控制字符");
        }
        return text;
    }

    private String defineResource(Long hostId, String kind, String name, UUID uuid, String body,
                                  boolean autostart, String preflight, String operator, String label) {
        String tag = kind.equals("net") ? "network" : "pool";
        String xml = "<" + tag + (kind.equals("pool") ? " type='dir'" : "") + "><name>" + name
            + "</name><uuid>" + uuid + "</uuid>" + body + "</" + tag + ">";
        String virsh = "virsh " + kind + "-";
        String command = "set -e\n" + preflight + "TMPF=$(mktemp)\ntrap 'rm -f \"$TMPF\"' EXIT\n"
            + "printf '%s' " + ManagedArgs.quote(VmResourceXml.encode(xml)) + " | base64 -d > \"$TMPF\"\n"
            + virsh + "define \"$TMPF\"\n"
            + (autostart ? "if ! " + virsh + "autostart " + uuid + "; then\n  "
                + virsh + "undefine " + uuid + " || echo '回滚定义失败，请检查资源列表'\n  exit 1\nfi\n" : "")
            + "if ! " + virsh + "start " + uuid + "; then\n"
            + "  " + virsh + "undefine " + uuid + " || echo '回滚定义失败，请检查资源列表'\n  exit 1\nfi";
        return changeResource(hostId, command, operator, label);
    }

    public String setNetworkAutostart(Long hostId, String name, boolean enabled, String operator) {
        return changeResource(hostId, "virsh net-autostart " + ManagedArgs.name(name, "网络名称")
            + (enabled ? "" : " --disable"), operator, "设置虚拟网络开机自启");
    }

    public String updateNetworkDescription(Long hostId, String name, String text, String operator) {
        String metadata = "<description>" + VmResourceXml.escape(description(text)) + "</description>";
        return changeResource(hostId, "virsh net-metadata " + ManagedArgs.name(name, "网络名称")
            + " " + VmResourceXml.NETWORK_METADATA_URI + " --config --key opsmind --set " + ManagedArgs.quote(metadata),
            operator, "修改虚拟网络描述");
    }

    public String deleteNetwork(Long hostId, String rawName, String operator) {
        String name = ManagedArgs.name(rawName, "网络名称");
        String command = NETWORK_ATTACHMENTS + """
            set -e
            export LC_ALL=C
            refs=$(network_attachments) || { echo '无法核实关联虚拟机'; exit 1; }
            if printf '%%s\\n' "$refs" | grep -Fxq -- %1$s; then
                echo '该网络仍有关联虚拟机'; exit 1
            fi
            uuid=$(virsh net-uuid %1$s)
            persistent=$(virsh net-list --all --persistent --uuid)
            printf '%%s\\n' "$persistent" | grep -Fxq -- "$uuid" || { echo '只支持删除持久网络'; exit 1; }
            active=$(virsh net-list --uuid)
            if printf '%%s\\n' "$active" | grep -Fxq -- "$uuid"; then
                virsh net-destroy "$uuid"
            fi
            virsh net-undefine "$uuid"
            """.formatted(name);
        return changeResource(hostId, command, operator, "删除虚拟网络");
    }

    private String changeResource(Long hostId, String command, String operator, String label) {
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);
        var result = exec(h, command, label, operator);
        if (!result.isSuccess()) {
            String why = shortText((result.stdout() == null ? "" : result.stdout()) + " "
                + (result.stderr() == null ? "" : result.stderr()));
            throw new BizException(502, why.isBlank() ? label + "失败" : label + "失败：" + why);
        }
        return "";
    }

    /**
     * 取虚拟机的 VNC 端口。
     *
     * <p>{@code virsh vncdisplay} 输出形如 {@code 127.0.0.1:0}，端口 = 5900 + 显示号。
     * 输出为空或没有冒号说明这台虚拟机没开机、或者没配置图形显示。
     */
    public int consolePort(Long hostId, String name, String operator) {
        requireName(name);
        Host h = assertConsoleAccess(hostId, operator);
        if (vmQuota != null) {
            vmQuota.assertCanOperateVm(h, name, operator);
        }

        SshExecutor.SshExecResult r = exec(h,
            "virsh vncdisplay " + name + " 2>&1", "虚拟机控制台", operator);
        String out = r.stdout() == null ? "" : r.stdout().trim();
        int colon = out.lastIndexOf(':');
        if (colon < 0) {
            throw new BizException(400, "这台虚拟机没有可用的图形控制台（可能未开机或未配置 VNC）");
        }
        String digits = out.substring(colon + 1).replaceAll("[^0-9]", "");
        if (digits.isEmpty()) {
            throw new BizException(400, "这台虚拟机没有可用的图形控制台（可能未开机或未配置 VNC）");
        }
        try {
            return 5900 + Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            throw new BizException(400, "无法解析 VNC 端口");
        }
    }

    /** 控制台允许输入，按变更授权复核；本方法不发起任何远端查询。 */
    public Host assertConsoleAccess(Long hostId, String operator) {
        var user = userRepo.findByUsername(operator)
            .orElseThrow(() -> new BizException(403, "控制台账号已不可用"));
        if (!Integer.valueOf(1).equals(user.getStatus())) {
            throw new BizException(403, "控制台账号已停用");
        }
        Host host = hostService.require(hostId);
        hostService.assertCanUse(host, operator);
        assertConsoleGrant(host, operator);
        return host;
    }

    /** 新建虚拟机的入参；下标越界在服务端夹紧，不信任前端。 */
    public record CreateVmRequest(String name, int vcpus, int memoryMb, int diskGb, String isoPath,
                                  List<String> isoPaths, String osType, String diskBus, String network,
                                  String pool, boolean start, boolean autostart, String description,
                                  Long ownerUserId) {
        public CreateVmRequest(String name, int vcpus, int memoryMb, int diskGb, String isoPath) {
            this(name, vcpus, memoryMb, diskGb, isoPath, null, null, null, null, null, false, false, null, null);
        }

        public CreateVmRequest(String name, int vcpus, int memoryMb, int diskGb, String isoPath,
                               List<String> isoPaths, String osType, String diskBus, String network,
                               String pool, boolean start, boolean autostart, String description) {
            this(name, vcpus, memoryMb, diskGb, isoPath, isoPaths, osType, diskBus, network,
                pool, start, autostart, description, null);
        }
    }

    /**
     * 新建一台虚拟机。
     *
     * <p>磁盘用 {@code virsh vol-create-as} 建在所选存储池里，XML 用
     * 目标机解析真实卷路径后以文件引用，并为 QEMU 准备最小访问权限。
     */
    public String create(Long hostId, CreateVmRequest req, String operator) {
        if (req == null) {
            throw new BizException(400, "缺少创建参数");
        }
        requireName(req.name());
        int vcpus = Math.max(1, Math.min(req.vcpus(), 64));
        int memoryMb = Math.max(128, Math.min(req.memoryMb(), 262144));
        int diskGb = Math.max(1, Math.min(req.diskGb(), 1024));
        String iso = req.isoPath() == null ? "" : req.isoPath().trim();
        List<String> isos = req.isoPaths() == null ? (iso.isEmpty() ? List.of() : List.of(iso)) : req.isoPaths();
        if (isos.size() > 4) throw new BizException(400, "最多挂载四张 ISO");
        isos = isos.stream().map(path -> {
            if (path == null || path.length() > 1024 || path.chars().anyMatch(Character::isISOControl)) {
                throw new BizException(400, "镜像路径无效");
            }
            return VmIsoService.requireIsoPath(path);
        }).toList();
        if (isos.stream().distinct().count() != isos.size()) throw new BizException(400, "不能重复挂载同一张 ISO");
        String pool = req.pool() == null ? "default" : ManagedArgs.name(req.pool(), "存储池");
        String network = req.network() == null ? "default" : ManagedArgs.name(req.network(), "网络");
        String os = req.osType() == null ? "linux" : ManagedArgs.oneOf(req.osType(), "操作系统", "linux", "windows");
        String bus = req.diskBus() == null ? "virtio" : ManagedArgs.oneOf(req.diskBus(), "磁盘总线", "virtio", "sata");
        UUID uuid = UUID.randomUUID();
        String description = description(req.description());

        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);

        VmQuotaService.CreateReservation reservation = vmQuota == null ? null
            : vmQuota.reserveForCreate(h, req.name(), vcpus, memoryMb, diskGb, req.ownerUserId(), operator);

        String xml = buildDomainXml(req.name(), uuid, vcpus, memoryMb, isos, os, bus, network, pool, description);
        String b64 = VmResourceXml.encode(xml);
        String volume = req.name() + ".qcow2";
        String removeVolume = "virsh vol-delete --pool " + pool + " " + volume + " >/dev/null 2>&1 || true";
        /*
         * 分步执行 + 失败回滚，不再用 `;` 一路串到底。
         *
         * <p>原来的写法有三个问题：① 卷建失败但 virsh define 成功，会留下一个引用
         * 不存在磁盘的虚拟机定义；② 同名卷会静默复用别人的盘；③ 临时文件路径固定，
         * 并发创建同名虚拟机会互相覆盖。
         *
         * <p>现在的顺序：先查重 → 建卷 → 写 XML（mktemp）→ define → 失败则删卷。
         *
         * <p><b>分隔符必须是换行，不能用 `"; "`</b>。`String.join("; ", "if ...; then",
         * "  echo x", "fi")` 会生成 `if ...; then; echo x; fi` —— `then;` 是语法错误，
         * 整条命令一行都跑不起来（实测返回 502、错误文本为空，因为 stderr 没被带回）。
         */
        String cmd = String.join("\n",
            "set -e",
            // 预检：域已存在就直接失败，不要重定义别人的配置
            "if virsh dominfo " + req.name() + " >/dev/null 2>&1; then",
            "  echo '@@VM_EXISTS'; exit 1",
            "fi",
            req.network() == null ? ":" : "virsh net-info " + network + " >/dev/null 2>&1 || { echo '@@NET_MISSING'; exit 1; }",
            "if virsh vol-info " + volume + " " + pool + " >/dev/null 2>&1; then",
            "  echo '@@VOL_EXISTS'; exit 1",
            "fi",
            "TMPF=$(mktemp)",
            "trap 'rm -f \"$TMPF\"' EXIT",
            "virsh vol-create-as " + pool + " " + volume + " " + diskGb
                + "G --format qcow2 2>&1 || { echo '@@VOL_FAIL'; exit 1; }",
            "if ! " + PREPARE_DOMAIN_COMMAND + " " + ManagedArgs.quote(b64) + " \"$TMPF\" 2>&1; then",
            "  echo '@@PREPARE_FAIL'",
            "  " + removeVolume,
            "  exit 1",
            "fi",
            "if ! virsh define \"$TMPF\" 2>&1; then",
            "  echo '@@DEFINE_FAIL'",
            "  " + removeVolume,
            "  exit 1",
            "fi",
            "echo '@@DEFINED'",
            req.autostart() ? "virsh autostart " + uuid + " 2>&1 || echo '@@AUTOSTART_FAIL'" : ":",
            req.start() ? "virsh start " + uuid + " 2>&1 || echo '@@START_FAIL'" : ":");

        try {
            SshExecutor.SshExecResult r = exec(h, cmd, "创建虚拟机", operator);
            if (r == null || !r.isSuccess()) {
                /*
                 * 失败原因优先从 stdout 的标记行取；都没有时才回落到 stderr。
                 * 只看 stdout 会把 shell 语法错误 / 权限拒绝这类「stderr 才有内容」
                 * 的失败报成空消息 —— 用户看到的是一个没有原因的 502。
                 */
                String raw = r == null ? "" : shortText(r.stdout());
                String err = r == null ? "" : shortText(r.stderr());
                String why = raw.contains("@@VM_EXISTS") ? "同名虚拟机已存在"
                    : raw.contains("@@VOL_EXISTS") ? "同名磁盘卷已存在，换一个虚拟机名再试"
                    : raw.contains("@@NET_MISSING") ? "所选网络不存在或不可访问"
                    : raw.contains("@@VOL_FAIL") ? "创建磁盘卷失败（池 " + pool + "）：" + raw
                    : raw.contains("@@PREPARE_FAIL") ? "准备虚拟机存储失败：" + raw
                    : raw.contains("@@DEFINE_FAIL") ? "写入虚拟机定义失败：" + raw
                    : r == null ? "连接主机失败"
                    : !raw.isBlank() ? raw : err;
                throw new BizException(502, why.isBlank()
                    ? "创建虚拟机失败，目标主机没有返回任何输出" : why);
            }
            String out = r.stdout() == null ? "" : r.stdout();
            if (!out.contains("@@DEFINED")) {
                throw new BizException(502, shortText(out));
            }
            if (vmQuota != null) {
                vmQuota.confirmCreate(reservation);
            }
            if (out.contains("@@AUTOSTART_FAIL") || out.contains("@@START_FAIL")) {
                String reason = out.substring(out.indexOf("@@DEFINED") + "@@DEFINED".length())
                    .replace("@@AUTOSTART_FAIL", "设置开机自启失败").replace("@@START_FAIL", "启动失败");
                return "虚拟机已创建：" + shortText(reason);
            }
            return "";
        } catch (RuntimeException ex) {
            if (vmQuota != null) {
                vmQuota.releaseReservation(reservation);
            }
            throw ex;
        }
    }

    // 控制台沿用独立的身份和部署授权，托管开关只控制资源变更。
    private void assertConsoleGrant(Host h, String operator) {
        if (deployGrants == null || userRepo == null) {
            return;
        }
        var user = userRepo.findByUsername(operator).orElse(null);
        if (user == null) {
            throw new BizException(403, "找不到操作者账号，拒绝变更");
        }
        if (!deployGrants.canMakeChanges(user.getId(), h.getId())) {
            throw new BizException(403,
                "当前账号没有这台主机的部署授权，不能创建或修改虚拟机");
        }
    }

    private static String buildDomainXml(String name, UUID uuid, int vcpus, int memoryMb, List<String> isos,
                                         String os, String bus, String network, String pool, String description) {
        StringBuilder sb = new StringBuilder();
        sb.append("<domain type='kvm'>\n")
            .append("  <name>").append(name).append("</name>\n")
            .append("  <uuid>").append(uuid).append("</uuid>\n")
            .append("  <description>").append(VmResourceXml.escape(description)).append("</description>\n")
            .append("  <metadata><opsmind:guest xmlns:opsmind='urn:opsmind:vm' type='")
            .append(os).append("'/></metadata>\n")
            .append("  <memory unit='MiB'>").append(memoryMb).append("</memory>\n")
            .append("  <vcpu>").append(vcpus).append("</vcpu>\n")
            .append("  <os><type arch='x86_64'>hvm</type>");
        if (!isos.isEmpty()) {
            sb.append("<boot dev='cdrom'/>");
        }
        sb.append("<boot dev='hd'/></os>\n")
            .append("  <features><acpi/><apic/></features>\n")
            .append("  <clock offset='").append(os.equals("windows") ? "localtime" : "utc").append("'/>\n")
            .append("  <devices>\n")
            .append("    <disk type='volume' device='disk'>\n")
            .append("      <driver name='qemu' type='qcow2'/>\n")
            .append("      <source pool='").append(pool).append("' volume='").append(name).append(".qcow2'/>\n")
            .append("      <target dev='").append(bus.equals("sata") ? "sda" : "vda")
            .append("' bus='").append(bus).append("'/>\n")
            .append("    </disk>\n");
        char cdromIndex = bus.equals("sata") ? 'b' : 'a';
        for (String iso : isos) {
            sb.append("    <disk type='file' device='cdrom'>\n")
                .append("      <driver name='qemu' type='raw'/>\n")
                .append("      <source file='").append(VmResourceXml.escape(iso)).append("'/>\n")
                .append("      <target dev='sd").append(cdromIndex++).append("' bus='sata'/>\n")
                .append("      <readonly/>\n")
                .append("    </disk>\n");
        }
        sb.append("    <interface type='network'>\n")
            .append("      <source network='").append(network).append("'/>\n")
            .append("      <model type='virtio'/>\n")
            .append("    </interface>\n")
            .append("    <graphics type='vnc' port='-1' autoport='yes'/>\n")
            .append("  </devices>\n")
            .append("</domain>\n");
        return sb.toString();
    }

    /**
     * 调整 CPU 与内存。
     *
     * <p>只对关机状态的虚拟机生效（{@code --config} 写进持久配置，下次开机才生效）；
     * 运行中的热调整需要 balloon 驱动，不同发行版差异大，这里不做。
     */
    public String updateConfig(Long hostId, String name, int vcpus, int memoryMb, String operator) {
        requireName(name);
        int cpu = Math.max(1, Math.min(vcpus, 64));
        int memMb = Math.max(128, Math.min(memoryMb, 262144));
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);

        VmQuotaService.SpecChange change = vmQuota == null ? null
            : vmQuota.beginConfigUpdate(h, name, cpu, memMb, operator);

        try {
            // 运行中的虚拟机改持久配置会与 live 配置分叉，页面读到的还是旧值，
            // 看起来像「点了没反应」。统一要求先关机。
            SshExecutor.SshExecResult state = exec(h,
                "virsh domstate " + name + " 2>&1", "读取虚拟机状态", operator);
            String st = state.stdout() == null ? "" : state.stdout().trim();
            if (!st.contains("shut off")) {
                throw new BizException(400, "请先关机再调整 CPU 与内存（当前状态：" + st + "）");
            }

            String cmd = "virsh setmaxmem " + name + " " + memMb + "M --config 2>&1; "
                + "virsh setmem " + name + " " + memMb + "M --config 2>&1; "
                + "virsh setvcpus " + name + " " + cpu + " --config --maximum 2>&1; "
                + "virsh setvcpus " + name + " " + cpu + " --config 2>&1";
            SshExecutor.SshExecResult r = exec(h, cmd, "调整虚拟机配置", operator);
            String out = r.stdout() == null ? "" : r.stdout();
            if (out.contains("error:")) {
                throw new BizException(502, shortText(out));
            }
            return "配置已更新（下次开机生效）";
        } catch (RuntimeException ex) {
            if (vmQuota != null) {
                vmQuota.rollbackChange(change);
            }
            throw ex;
        }
    }

    /**
     * 磁盘扩容。
     *
     * <p>只用 {@code qemu-img resize} 扩镜像，不回缩（qemu-img 回缩会丢数据）。
     * 扩容后还需要虚拟机内部扩展文件系统，这一步不能替用户做。
     */
    public String resizeDisk(Long hostId, String name, String target, int diskGb, String operator) {
        requireName(name);
        // 超限直接拒绝而不是悄悄截断：用户填了 8192 却只扩到 4096，界面上看不出差别，
        // 但磁盘实际容量和预期不一致，事后很难发现。上限与前端 1~4096 保持一致。
        if (diskGb < 1 || diskGb > MAX_DISK_GB) {
            throw new BizException(400, "扩容后的总容量要在 1~" + MAX_DISK_GB + " GB 之间");
        }
        int sizeGb = diskGb;
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);

        VmQuotaService.SpecChange change = vmQuota == null ? null
            : vmQuota.beginDiskResize(h, name, sizeGb, operator);

        try {
            // 先取盘符对应的镜像路径，避免让前端传路径进来
            SshExecutor.SshExecResult info = exec(h,
                "virsh domblklist " + name + " --details 2>&1", "读取磁盘信息", operator);
            String path = null;
            for (String line : (info.stdout() == null ? "" : info.stdout()).split("\n")) {
                String[] p = line.trim().split("\\s+");
                if (p.length >= 4 && p[2].equals(target) && p[1].equals("disk")) {
                    path = p[3];
                    break;
                }
            }
            if (path == null) {
                throw new BizException(404, "没有找到盘符 " + target + " 对应的磁盘");
            }
            /*
             * 关机状态下 `domblklist --details` 的 Source 列给的是**卷名**（snaptest.qcow2），
             * 不是绝对路径 —— 因为域里引用的是 <source pool='default' volume='...'/>。
             * 直接把它交给 qemu-img，会在服务端当前目录里找一个同名文件，报
             * "Could not open 'snaptest.qcow2': No such file or directory"。
             *
             * <p>所以非绝对路径要先反查存储池的真实目录。用 `vol-path` 而不是拼
             * /var/lib/libvirt/images，是因为存储池目录可以被改成别处。
             */
            if (!path.startsWith("/")) {
                String vol = path;
                SshExecutor.SshExecResult p = exec(h,
                    "for pool in $(virsh pool-list --all --name 2>/dev/null); do "
                        + "[ -n \"$pool\" ] || continue; "
                        + "v=$(virsh vol-path --pool \"$pool\" " + ManagedArgs.quote(vol) + " 2>/dev/null) "
                        + "&& [ -n \"$v\" ] && { echo \"$v\"; break; }; done",
                    "解析卷的真实路径", operator);
                String resolved = p == null || p.stdout() == null ? "" : p.stdout().trim();
                if (resolved.isEmpty() || !resolved.startsWith("/")) {
                    throw new BizException(502,
                        "无法解析卷 " + vol + " 的真实路径，请确认它还在某个存储池里");
                }
                path = resolved;
            }
            if (!path.matches("[A-Za-z0-9/._,+~-]+")) {
                throw new BizException(400, "磁盘路径包含不支持的字符，已拒绝执行");
            }

            // 按状态选命令：运行中用 blockresize（在线扩容），关机用 qemu-img。
            // 混在一条 || 链里会让 blockresize 的报错混进成功输出，被误判成失败。
            String cmd = "if virsh domstate " + name + " 2>/dev/null | grep -q running; then "
                + "virsh blockresize " + name + " " + target + " " + sizeGb + "G 2>&1; "
                + "else qemu-img resize " + path + " " + sizeGb + "G 2>&1; fi";
            SshExecutor.SshExecResult r = exec(h, cmd, "磁盘扩容", operator);
            if (r == null || !r.isSuccess()) {
                throw new BizException(502, r == null ? "连接主机失败" : shortText(r.stdout()));
            }
            String out = r.stdout() == null ? "" : r.stdout().trim();
            if (out.startsWith("error:") || out.contains("Could not open")) {
                throw new BizException(502, shortText(out));
            }
            return "磁盘已扩容到 " + sizeGb + " GB；还需在虚拟机内部扩展分区与文件系统";
        } catch (RuntimeException ex) {
            if (vmQuota != null) {
                vmQuota.rollbackChange(change);
            }
            throw ex;
        }
    }

    /** 删除存储池里的一个卷（通常是 ISO）。 */
    public String deleteVolume(Long hostId, String pool, String volume, String operator) {
        requireName(pool);
        requireName(volume);
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);
        // 裸卷不具备可靠的 VM 归属映射，不能按文件名推断所有者。
        hostService.assertCanManageHost(h, operator);
        String args = ManagedArgs.quote(pool) + " " + ManagedArgs.quote(volume);
        SshExecutor.SshExecResult r = exec(h, VOLUME_CHECK + " " + args + " 2>&1 && "
            + "virsh vol-delete --pool " + ManagedArgs.quote(pool) + " " + ManagedArgs.quote(volume) + " 2>&1",
            "删除存储卷 " + pool + "/" + volume, operator);
        if (r == null || !r.isSuccess()) {
            throw new BizException(502, r == null ? "连接主机失败" : shortText(r.stdout()));
        }
        return r.stdout() == null ? "" : r.stdout().trim();
    }

    /** 快照列表。 */
    public List<VmModels.VmSnapshot> snapshots(Long hostId, String name, String operator) {
        requireName(name);
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);
        SshExecutor.SshExecResult r = exec(h,
            "virsh snapshot-list " + name + " 2>&1", "虚拟机快照列表", operator);
        return VmParsers.snapshots(r.stdout() == null ? "" : r.stdout());
    }

    /** 建快照；描述只作为参数传给 virsh，不做任何解释。 */
    public String createSnapshot(Long hostId, String name, String snapName, String description,
                                 String operator) {
        requireName(name);
        requireName(snapName);
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);
        if (vmQuota != null) {
            vmQuota.assertCanOperateVm(h, name, operator);
        }

        String cmd = "virsh snapshot-create-as " + name + " " + snapName;
        if (description != null && !description.isBlank()) {
            cmd += " --description " + shellQuote(description.trim());
        }
        SshExecutor.SshExecResult r = exec(h, cmd + " 2>&1", "创建虚拟机快照", operator);
        if (r == null || !r.isSuccess()) {
            throw new BizException(502, r == null ? "连接主机失败" : shortText(r.stdout()));
        }
        return r.stdout() == null ? "" : r.stdout().trim();
    }

    /** 回滚到快照：不可逆，会把当前状态覆盖掉。 */
    public String revertSnapshot(Long hostId, String name, String snapName, String operator) {
        requireName(name);
        requireName(snapName);
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);
        if (vmQuota != null) {
            vmQuota.assertCanOperateVm(h, name, operator);
        }
        SshExecutor.SshExecResult r = exec(h,
            "virsh snapshot-revert " + name + " " + snapName + " 2>&1",
            "回滚虚拟机快照", operator);
        if (r == null || !r.isSuccess()) {
            throw new BizException(502, r == null ? "连接主机失败" : shortText(r.stdout()));
        }
        return r.stdout() == null ? "" : r.stdout().trim();
    }

    public String deleteSnapshot(Long hostId, String name, String snapName, String operator) {
        requireName(name);
        requireName(snapName);
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);
        if (vmQuota != null) {
            vmQuota.assertCanOperateVm(h, name, operator);
        }
        SshExecutor.SshExecResult r = exec(h,
            "virsh snapshot-delete " + name + " " + snapName + " 2>&1",
            "删除虚拟机快照", operator);
        if (r == null || !r.isSuccess()) {
            throw new BizException(502, r == null ? "连接主机失败" : shortText(r.stdout()));
        }
        return r.stdout() == null ? "" : r.stdout().trim();
    }

    /** 把参数包成单引号字符串：描述文本可能含空格、中文和引号。 */
    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    public VmModels.VmDetail detail(Long hostId, String name, String operator) {
        requireName(name);
        Host h = hostService.require(hostId);
        hostService.assertCanUse(h, operator);

        String cmd = "echo @@INFO; virsh dominfo " + name + " 2>&1; "
            + "echo @@DISK; virsh domblklist " + name + " --details 2>&1; "
            + "echo @@NIC; virsh domiflist " + name + " 2>&1";
        SshExecutor.SshExecResult r = exec(h, cmd, "虚拟机详情", operator);
        String raw = r.stdout() == null ? "" : r.stdout();

        String infoBlock = VmParsers.between(raw, "@@INFO", "@@DISK");
        if (!r.isSuccess()) {
            String lower = infoBlock.toLowerCase(Locale.ROOT);
            if (lower.contains("failed to get domain") || lower.contains("domain not found")) {
                throw new BizException(404, "主机上没有名为 " + name + " 的虚拟机");
            }
            String reason = r.errorMessage() != null && !r.errorMessage().isBlank()
                ? r.errorMessage() : shortText(raw + "\n" + (r.stderr() == null ? "" : r.stderr()));
            throw new BizException(502, "读取虚拟机详情失败：" + reason);
        }
        List<VmModels.VmItem> parsed = VmParsers.vms("@@VM|" + name + "\n" + infoBlock);
        if (parsed.isEmpty()) {
            throw new BizException(404, "主机上没有名为 " + name + " 的虚拟机");
        }
        VmModels.VmItem item = parsed.get(0);
        if (item.uuid() == null || item.uuid().isBlank()) {
            throw new BizException(502, "虚拟机详情缺少 UUID，无法确认读取结果，请重试");
        }

        return new VmModels.VmDetail(
            item,
            VmParsers.disks(VmParsers.between(raw, "@@DISK", "@@NIC")),
            VmParsers.nics(VmParsers.between(raw, "@@NIC", "@@NIC-END")),
            "",
            "",
            (int) VmParsers.kbOf(VmParsers.info(infoBlock).get("used memory")));
    }

    /** 开机 / 关机 / 重启 / 强制断电 / 暂停 / 恢复。只接受固定动作词。 */
    public String operate(Long hostId, String name, String action, String operator) {
        requireName(name);
        String act = switch (action == null ? "" : action.trim().toLowerCase(Locale.ROOT)) {
            case "start", "shutdown", "reboot", "destroy", "suspend", "resume" -> action.trim()
                .toLowerCase(Locale.ROOT);
            default -> throw new BizException(400,
                "只支持 start / shutdown / reboot / destroy / suspend / resume");
        };
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);
        if (vmQuota != null) {
            vmQuota.assertCanOperateVm(h, name, operator);
        }

        SshExecutor.SshExecResult r = exec(h,
            "virsh " + act + " " + name + " 2>&1", "虚拟机" + act, operator);
        if (r == null || !r.isSuccess()) {
            throw new BizException(502, r == null ? "连接主机失败" : shortText(r.stdout()));
        }
        return r.stdout() == null ? "" : r.stdout().trim();
    }

    /**
     * 删除虚拟机定义。
     *
     * <p>{@code removeStorage} 为真时连磁盘镜像一起删，这是不可逆操作，
     * 默认保留磁盘（与 virsh undefine 的默认行为一致）。
     */
    public String remove(Long hostId, String name, boolean removeStorage, String operator) {
        requireName(name);
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);
        if (vmQuota != null) {
            vmQuota.assertCanOperateVm(h, name, operator);
        }

        String cmd = "virsh undefine " + name
            + (removeStorage ? " --remove-all-storage" : "") + " 2>&1";
        SshExecutor.SshExecResult r = exec(h, cmd, "虚拟机删除", operator);
        if (r == null || !r.isSuccess()) {
            throw new BizException(502, "删除虚拟机失败：" + deletionFailure(r));
        }
        if (vmQuota != null) {
            vmQuota.onVmRemoved(h, name);
        }
        return r.stdout() == null ? "" : r.stdout().trim();
    }

    public String rename(Long hostId, String name, String newName, String operator) {
        requireName(name);
        requireName(newName);
        Host h = hostService.require(hostId);
        managed.assertHostWritable(h, operator);
        if (vmQuota != null) {
            vmQuota.assertCanOperateVm(h, name, operator);
        }

        SshExecutor.SshExecResult r = exec(h,
            "virsh domrename " + name + " " + newName + " 2>&1", "虚拟机改名", operator);
        if (r == null || !r.isSuccess()) {
            throw new BizException(502, r == null ? "连接主机失败" : shortText(r.stdout()));
        }
        if (vmQuota != null) {
            vmQuota.onVmRenamed(h, name, newName);
        }
        return r.stdout() == null ? "" : r.stdout().trim();
    }

    private static void requireName(String name) {
        if (!VmParsers.isValidName(name)) {
            throw new BizException(400, "虚拟机名称只能包含字母、数字、点、下划线和短横线");
        }
    }

    private static String deletionFailure(SshExecutor.SshExecResult result) {
        if (result == null) return "连接主机失败";
        String output = java.util.stream.Stream.of(result.stderr(), result.stdout(), result.errorMessage())
            .filter(v -> v != null && !v.isBlank()).findFirst().orElse("退出码 " + result.exitCode());
        return shortText(AuditQueryService.redactOnly(output));
    }

    private static String shortText(String s) {
        String t = s == null ? "" : s.replaceAll("\\s+", " ").trim();
        return t.length() > 1200 ? t.substring(0, 300) + " … " + t.substring(t.length() - 900) : t;
    }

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
            if (!ok && "虚拟机删除".equals(kind)) {
                String detail = deletionFailure(r);
                reason = detail.substring(0, Math.min(detail.length(), 250));
            }
            try {
                audit.recordForHost(h, operator, kind, CommandAudit.SOURCE_VM,
                    ok, reason, r == null ? null : r.exitCode(), null, null, ms);
            } catch (RuntimeException ex) {
                // 审计失败不改变操作结果
            }
            if (r == null) {
                throw new BizException(502, "连接主机失败");
            }
            return r;
        }
    }
}
