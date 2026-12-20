package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import com.aiops.security.SecurityService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

@Service
class K3sRemote {
    static final String VERSION = "v1.37.3+k3s1";
    private static final String AMD64 = "08ff1663d3e1aa392785c3d8928a33b296ccb6753037e00b490ce35a9810ec3c";
    private static final String ARM64 = "7bbdc4f00188922273a26ab6309a9faa5ae197bd9665a2c30f9449a51693af84";
    private final ManagedExecutor managed;
    private final K3sNetworkDiscovery networks;
    private final SecurityService crypto;
    private final String script;

    K3sRemote(ManagedExecutor managed, SecurityService crypto, K3sNetworkDiscovery networks) throws IOException {
        this.networks = networks;
        this.managed = managed;
        this.crypto = crypto;
        script = new ClassPathResource("remote/k3s_install.sh").getContentAsString(StandardCharsets.UTF_8);
    }

    Host authorized(long hostId, String user) {
        managed.assertManageable(hostId, user);
        Host host = managed.require(hostId, user);
        if (host.getHostKeyFp() == null || host.getHostKeyFp().isBlank())
            throw new BizException(409, "请先在主机管理中测试连接并确认主机指纹");
        return host;
    }

    private Host confirm(K3sJob job, K3sNode node, String user) {
        var host = authorized(node.hostId, user);
        if (!node.fingerprint.equals(host.getHostKeyFp()) || !java.util.Objects.equals(job.teamId, host.getTeamId()))
            throw new BizException(409, "主机身份或归属已变化，请重新核对");
        return host;
    }

    void check(K3sJob job, K3sNode node, String user) {
        if (!"OK".equals(invoke("check", job, node, user, "", "", "")))
            throw new BizException(409, "未收到主机预检结果，请重新测试连接");
    }

    void verifyNetwork(K3sJob job, K3sNode node, List<K3sNode> peers, String user) {
        if (job.networkVersion != null) {
            if (job.networkVersion != 2 || !K3sNetwork.MODES.contains(job.networkMode))
                throw new BizException(409, "当前版本无法处理此任务的网络配置");
            K3sNetwork.validate(job,node);
            networks.verify(confirm(job, node, user), job, node, peers, user);
        }
    }

    String observe(K3sJob job, K3sNode node, String user) {
        return invoke("observe", job, node, user, "", "", "");
    }

    void install(K3sJob job, K3sNode node, K3sNode server, String user) {
        if (!VERSION.equals(job.version)) throw new BizException(409, "此安装版本已变更，请核对任务");
        if (job.networkVersion != null) {
            String target = server.externalAddress == null ? server.address : server.externalAddress;
            if (!K3sNetworkDiscovery.validIp(target) || !("https://" + target + ":6443").equals(job.joinEndpoint))
                throw new BizException(409,"控制节点入口与已确认的计划不符");
        }
        String ca = "";
        if (!node.hostId.equals(server.hostId)) {
            ca = controlRead(job, server, user,
                "sha256sum /var/lib/rancher/k3s/server/tls/server-ca.crt | awk '{print $1}'");
            if (!ca.matches("[0-9a-f]{64}")) throw new BizException(409, "尚未取得控制节点证书，请检查节点状态");
        }
        String result = invoke("install", job, node, user, job.networkVersion == null ? "https://" + server.address + ":6443" : job.joinEndpoint, ca,
            crypto.decrypt(job.agentSecret));
        if (!"STARTED".equals(result)) throw new BizException(502, "未取得服务启动结果，请核对节点状态");
    }

    boolean ready(K3sJob job, K3sNode server, K3sNode node, String user) {
        String fields = "{.metadata.labels.opsmind\\.local/install-id}{'|'}{.status.conditions[?(@.type==\"Ready\")].status}{'|'}{.status.addresses[?(@.type==\"InternalIP\")].address}";
        if (node.externalAddress != null) fields += "{'|'}{.status.addresses[?(@.type==\"ExternalIP\")].address}";
        String status = controlRead(job, server, user, "/usr/local/bin/k3s kubectl --request-timeout=8s get node "
            + ManagedArgs.quote(node.nodeName) + " -o jsonpath=" + ManagedArgs.quote(fields));
        return (job.id + "|True|" + node.address + (node.externalAddress==null ? "" : "|" + node.externalAddress)).equals(status);
    }

    /** Passive evidence only. Never create pods, open ports, export peer keys or claim application connectivity. */
    String transport(K3sJob job, K3sNode node, int peers, String user) {
        confirm(job,node,user);
        String test = "PUBLIC_WG".equals(job.networkMode) ? """
            command -v wg >/dev/null || { echo UNKNOWN; exit; }
            wg show flannel-wg latest-handshakes 2>/dev/null |
              awk -v need="$peers" -v now="$(date +%s)" '$2>0 && now>=$2 && now-$2<240{n++}
                END {print (n>=need ? "HANDSHAKES" : "PENDING")}'
            """ : """
            if ip -4 route show dev flannel.1 2>/dev/null | grep -q ' via '; then echo ROUTES; else echo PENDING; fi
            """;
        String script = "set -eu\npeers=" + peers + "\n[ \"$(cat /var/lib/opsmind-k3s/install-id)\" = "
            + ManagedArgs.quote(K3sNetwork.receipt(job,node)) + " ] || exit 1\n" + test;
        return managed.runReadScript(node.hostId,user,node.fingerprint,job.teamId,"核对 K3s 节点传输状态",
            ManagedSource.K3S_INSTALL,script.getBytes(StandardCharsets.UTF_8),15).strip();
    }

    private String controlRead(K3sJob job, K3sNode server, String user, String command) {
        String receipt = K3sNetwork.receipt(job, server);
        String guarded = "test \"$(cat /var/lib/opsmind-k3s/install-id)\" = " + ManagedArgs.quote(receipt) + " && " + command;
        return managed.read(confirm(job, server, user), user, "核对 K3s 控制节点",
            ManagedSource.K3S_INSTALL, guarded).strip();
    }

    private String invoke(String op, K3sJob job, K3sNode node, String user, String endpoint, String ca, String secret) {
        StringBuilder input = new StringBuilder();
        Map.ofEntries(Map.entry("operation", op), Map.entry("job", job.id), Map.entry("nodename", node.nodeName),
            Map.entry("receipt", K3sNetwork.receipt(job,node)), Map.entry("mode", job.networkMode==null ? "LEGACY" : job.networkMode),
            Map.entry("nic", node.interfaceName==null ? "" : node.interfaceName),
            Map.entry("external", node.externalAddress==null ? "" : node.externalAddress),
            Map.entry("address", node.address), Map.entry("role", job.controllerId.equals(node.hostId) ? "SERVER" : "AGENT"),
            Map.entry("schedule", Boolean.toString(job.allowServerWorkloads)), Map.entry("endpoint", endpoint),
            Map.entry("secret", secret), Map.entry("ca_hash", ca), Map.entry("version", VERSION),
            Map.entry("sha_amd", AMD64), Map.entry("sha_arm", ARM64))
            .forEach((key, value) -> input.append(key).append('=').append(ManagedArgs.quote(value)).append('\n'));
        byte[] bytes = input.append(script).toString().replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8);
        try {
            return managed.runAdminScript(node.hostId, user, node.fingerprint, job.teamId, switch (op) {
                case "install" -> "安装 K3s 节点";
                case "observe" -> "核对 K3s 安装状态";
                default -> "检查 K3s 安装条件";
            }, ManagedSource.K3S_INSTALL, bytes, op.equals("install") ? 270 : 45).strip();
        } catch (BizException e) {
            if (e.getMessage()!=null && e.getMessage().lines().anyMatch(line -> line.matches("ERROR:[A-Z_]+")))
                throw new StepRejected(safeError(e.getMessage()));
            throw new BizException(e.getCode(), safeError(e.getMessage()));
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }
    /** The fixed remote template reported a definite rejection, as distinct from a dropped SSH response. */
    static final class StepRejected extends BizException {
        StepRejected(String message) { super(409, message); }
    }

    static String safeError(String message) {
        if (message == null) return "主机操作未完成，请检查连接和执行记录";
        for (String line : message.split("\\R")) {
            if (!line.startsWith("ERROR:")) continue;
            return switch (line.substring(6).strip()) {
                case "NEED_ROOT" -> "安装需要可管理系统服务的 root 登录账号";
                case "NEED_SYSTEMD" -> "主机需要运行 Linux 和 systemd 服务管理器";
                case "UNSUPPORTED_ARCH" -> "仅支持 x86_64 或 arm64 架构";
                case "NEED_CGROUP" -> "主机未提供 cgroup，无法启动 K3s 自带的容器运行时";
                case "MISSING_TOOL" -> "主机缺少 curl、sha256sum、ip、ss、flock 或其他必要系统工具，请先安装系统工具包";
                case "WRONG_NODE_ADDRESS" -> "节点地址未配置在这台主机的网卡上";
                case "NETWORK_CHANGED" -> "网卡、隧道或地址已变化，请重新预检";
                case "WG_UNAVAILABLE" -> "主机尚未确认 WireGuard 内核支持";
                case "UDP_BUSY" -> "组网所需的 UDP 端口已被占用，请核对网络模式";
                case "LOW_CPU","LOW_MEMORY","LOW_DISK" -> "处理器、可用磁盘或内存容量未达到节点要求";
                case "EXISTING_INSTALL","CONFIG_CHANGED","BINARY_CHANGED" -> "检测到已有安装或配置变化，已停止写入";
                case "PORT_IN_USE" -> "集群服务所需的端口已被占用";
                case "CA_MISMATCH","API_TLS","API_UNREACHABLE" -> "工作节点无法验证控制节点的 HTTPS 服务，请检查地址、证书和网络";
                case "DOWNLOAD","CHECKSUM" -> "安装文件下载或完整性校验失败";
                case "DOWNLOAD_NETWORK" -> "无法通过 HTTPS 访问官方 K3s 安装文件，请检查主机的 DNS、证书和 GitHub 下载网络";
                case "SERVICE_START" -> "K3s 服务注册或启动失败，请在主机上核对 systemd 状态";
                case "INSTALL_BUSY" -> "该主机正在处理另一个安装步骤";
                default -> "主机未完成安装步骤，请在主机上检查服务状态";
            };
        }
        return "主机操作未完成，请检查管理权限、连接和服务状态";
    }
}
