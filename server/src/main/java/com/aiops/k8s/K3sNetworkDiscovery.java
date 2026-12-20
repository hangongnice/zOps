package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostAddressGuard;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

@Service
class K3sNetworkDiscovery {
    record Nic(String name, String ipv4, int prefix, boolean up, int mtu, String kind, boolean usable) {}
    record Inventory(long hostId, List<Nic> interfaces, String defaultInterface, String externalAddress,
                     String externalSource, String wireguardSupport, List<String> warnings, List<String> conflicts) {}
    private final ManagedExecutor managed;
    private final byte[] script;
    private final String mappings;

    K3sNetworkDiscovery(ManagedExecutor managed, @Value("${aiops.k8s.external-mappings:}") String mappings) throws IOException {
        this.managed = managed;
        this.mappings = mappings;
        script = new ClassPathResource("remote/k3s_network.sh").getContentAsString(StandardCharsets.UTF_8)
            .replace("\r\n", "\n").getBytes(StandardCharsets.UTF_8);
    }

    static boolean validIp(String ip) {
        if (ip == null || !ip.matches("[0-9.]{7,15}")) return false;
        try {
            var a = InetAddress.ofLiteral(ip);
            return a.getAddress().length == 4 && a.getHostAddress().equals(ip) && !HostAddressGuard.isBlocked(a);
        } catch (IllegalArgumentException ex) { return false; }
    }
    static boolean privateIp(String ip) {
        return validIp(ip) && InetAddress.ofLiteral(ip).isSiteLocalAddress();
    }
    static boolean publicIp(String ip) {
        return validIp(ip) && !privateIp(ip) && !ip.startsWith("192.0.0.") && !ip.startsWith("192.88.99.");
    }
    static boolean validInterface(String name) {
        return name != null && name.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,14}");
    }

    // An administrator may attest a static one-to-one NAT mapping. Bind it to the SSH identity,
    // not just the database ID. A caller-supplied URL, DNS answer or shared egress IP is not proof.
    String mapping(Host host) {
        String key = host.getId() + "@" + host.getHostKeyFp() + "=";
        String match = null;
        for (String item : mappings.split(",")) {
            String entry = item.strip();
            if (!entry.startsWith(key)) continue;
            String address = entry.substring(key.length()).strip();
            if (!publicIp(address) || match != null) throw new BizException(409, "公网映射配置重复或地址无效，请联系管理员核对");
            match = address;
        }
        return match;
    }

    Inventory discover(long id, String user) {
        var h = managed.require(id, user);
        if (h.getHostKeyFp() == null || h.getHostKeyFp().isBlank())
            throw new BizException(409, "请先在主机管理核对 SSH 指纹");
        return inspect(h, user);
    }

    Inventory inspect(Host h, String user) {
        String result;
        try {
            result = managed.runReadScript(h.getId(), user, h.getHostKeyFp(), h.getTeamId(),
                "读取 K3s 网卡和路由摘要", ManagedSource.K3S_INSTALL, script.clone(), 15);
        } catch (BizException e) {
            if (e.getCode() == 403 || e.getCode() == 409) throw e;
            throw new BizException(502, "读取网卡失败，请核对 SSH、iproute2 和主机状态后重试");
        }
        return parse(h.getId(), result, mapping(h));
    }

    static Inventory parse(long id, String raw, String mapping) {
        if (raw == null || raw.length() > 32768) throw incomplete();
        var lines = raw.strip().lines().toList();
        if (lines.size() < 2 || !lines.getLast().equals("END")) throw incomplete();
        var head = lines.getFirst().split(" ");
        if (head.length != 3 || !head[0].equals("META") ||
            !Set.of("SUPPORTED","UNAVAILABLE","UNKNOWN").contains(head[1])) throw incomplete();
        String preferred = validInterface(head[2]) ? head[2] : null;
        var list = new ArrayList<Nic>();
        var warnings = new ArrayList<String>();
        var conflicts = new LinkedHashSet<String>();
        for (String line : lines.subList(1, lines.size()-1)) {
            if (line.matches("CONFLICT [0-9.]{7,15}/[0-9]{1,2}")) {
                conflicts.add(line.substring(9));
                continue;
            }
            String[] f = line.split(" ");
            if (f.length != 6 || !"IP".equals(f[0]) || !validInterface(f[1]) || !f[2].matches("[0-9.]{7,15}/[0-9]{1,2}")
                || !f[3].matches("[01]") || !f[4].matches("[0-9]{1,6}") || !Set.of("LAN","BRIDGE","VPN").contains(f[5]))
                throw incomplete();
            String[] cidr = f[2].split("/");
            int prefix = Integer.parseInt(cidr[1]), mtu = Integer.parseInt(f[4]);
            if (prefix > 32) throw incomplete();
            boolean up = f[3].equals("1");
            if (!validIp(cidr[0])) {
                warnings.add(f[1]+" 的地址属于平台保留范围，不能用于集群");
                continue;
            }
            list.add(new Nic(f[1],cidr[0],prefix,up,mtu,f[5],up && !f[5].equals("BRIDGE") && mtu >= 1280));
        }
        list.sort(Comparator.comparing((Nic n) -> !n.usable()).thenComparing(n -> !n.name().equals(preferred)).thenComparing(Nic::name));
        if (list.stream().noneMatch(Nic::usable)) warnings.add("未找到可用的 IPv4 网卡，请检查网卡状态和 MTU");
        if (!conflicts.isEmpty()) warnings.add("路由与 K3s 默认网段冲突：" + String.join("、", conflicts));
        var publicIps = list.stream().filter(n -> n.usable() && n.kind().equals("LAN") && publicIp(n.ipv4())).toList();
        String external = mapping != null ? mapping : publicIps.size()==1 ? publicIps.getFirst().ipv4() : null;
        return new Inventory(id,list,preferred,external,mapping!=null ? "ADMIN_MAPPING" : external!=null ? "INTERFACE" : "UNKNOWN",
            head[1],warnings,List.copyOf(conflicts));
    }
    private static BizException incomplete() { return new BizException(502, "未读取到完整的主机网络信息，请重新读取"); }

    static void checkInventory(K3sJob job, K3sNode node, Inventory inv) {
        if (inv.hostId()!=node.hostId) throw new BizException(409, "网卡信息与主机不一致");
        if (!inv.conflicts().isEmpty()) throw new BizException(409,"路由与 Pod 或 Service 网段冲突：" + String.join("、",inv.conflicts()));
        var matches = inv.interfaces().stream().filter(i -> i.ipv4().equals(node.address)
            && (node.interfaceName==null || node.interfaceName.equals(i.name()))).toList();
        if (matches.size()!=1) throw new BizException(409,"节点地址未唯一匹配本机网卡，请重新读取并选择");
        Nic nic=matches.getFirst();
        if (!nic.usable()) throw new BizException(409,"网卡不可用，请检查接口状态、网卡类型和 MTU（至少 1280）");
        if ("VPN".equals(job.networkMode) != "VPN".equals(nic.kind()))
            throw new BizException(409, "所选网卡与网络模式不符，请确认隧道接口");
        if ("PUBLIC_WG".equals(job.networkMode)) {
            if (!"SUPPORTED".equals(inv.wireguardSupport())) throw new BizException(409,"尚未确认 WireGuard 内核支持");
            boolean mapped="ADMIN_MAPPING".equals(inv.externalSource());
            if (mapped ? !Objects.equals(inv.externalAddress(),node.externalAddress) : !node.address.equals(node.externalAddress))
                throw new BizException(409,"公网地址未绑定此网卡或未经管理员确认映射");
            node.externalSource = mapped ? "ADMIN_MAPPING" : "INTERFACE";
        }
    }

    void verify(Host h, K3sJob job, K3sNode node, List<K3sNode> all, String user) {
        if (job.networkVersion == null) return;
        var inv=inspect(h,user);
        checkInventory(job,node,inv);
        String nic=inv.interfaces().stream().filter(n -> n.ipv4().equals(node.address)
            && (node.interfaceName==null || node.interfaceName.equals(n.name()))).findFirst().orElseThrow().name();
        var peers = all.stream().filter(p -> !p.hostId.equals(node.hostId) && !"CANCELLED".equals(p.state))
            .map(p -> "PUBLIC_WG".equals(job.networkMode) ? p.externalAddress : p.address).toList();
        if (peers.isEmpty()) return;
        if (!validInterface(nic) || !peers.stream().allMatch(K3sNetworkDiscovery::validIp)) throw incomplete();
        String probe = "nic="+ManagedArgs.quote(nic)+"\naddress="+ManagedArgs.quote(node.address)
            +"\npeers="+ManagedArgs.quote(String.join(" ",peers))+"\n"+ROUTES;
        String result;
        try {
            result = managed.runReadScript(h.getId(),user,node.fingerprint,job.teamId,
                "核对 K3s 节点路由",ManagedSource.K3S_INSTALL,probe.getBytes(StandardCharsets.UTF_8),15).strip();
        } catch (BizException e) {
            if (e.getCode()==403 || e.getCode()==409) throw e;
            throw new BizException(502,"无法读取节点路由，请核对 SSH 连接后重试");
        }
        if (!result.equals("OK")) throw new BizException(409,"到其他节点的路由与所选网卡或源地址不符，请核对路由和网络模式");
    }

    private static final String ROUTES = """
        set -eu
        export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin LC_ALL=C
        for peer in $peers; do
            route=$(ip -4 route get "$peer" 2>/dev/null) || { echo NO_ROUTE; exit; }
            printf '%s\\n' "$route" | awk -v dev="$nic" -v src="$address" '
              { for (i=1;i<NF;i++) { if ($i=="dev" && $(i+1)==dev) d=1; if ($i=="src" && $(i+1)==src) s=1 } }
              END { exit !(s && d) }' || { echo WRONG_ROUTE; exit; }
        done
        echo OK
        """;
}

