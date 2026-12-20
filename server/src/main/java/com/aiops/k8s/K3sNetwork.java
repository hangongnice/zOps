package com.aiops.k8s;

import com.aiops.common.BizException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import static com.aiops.k8s.K3sNetworkDiscovery.*;

final class K3sNetwork {
    private K3sNetwork() {}
    static final List<String> MODES = List.of("PRIVATE", "VPN", "PUBLIC_WG");

    static void validate(K3sJob job, K3sNode n) {
        if (job.networkVersion == null) {
            if (n.externalAddress != null || n.interfaceName != null)
                throw new BizException(400, "历史任务使用原网络配置，不能增加外部地址或指定网卡");
            return;
        }
        if (n.interfaceName != null && !validInterface(n.interfaceName))
            throw new BizException(400, "网卡名称无效，请重新选择");
        if ("PUBLIC_WG".equals(job.networkMode)) {
            if (!publicIp(n.externalAddress)) throw new BizException(400,"公网加密需要独立的有效公网 IPv4");
            if (n.interfaceName == null) throw new BizException(400,"请指定公网节点的本机网卡");
        } else {
            if (n.externalAddress != null) throw new BizException(400,"此模式不能下发公网地址");
            if (!privateIp(n.address)) throw new BizException(400, "私网或 VPN 模式需使用私有网卡地址，公网部署请选择公网加密");
            if ("VPN".equals(job.networkMode) && n.interfaceName==null) throw new BizException(400,"请选择已互通的 VPN 网卡");
        }
    }

    static void configure(K3sJob job, List<K3sNode> nodes) {
        if (job.networkVersion == null) return;
        var publicIps=new HashSet<String>();
        for (var n:nodes) {
            if (n.externalAddress!=null && (!publicIps.add(n.externalAddress) ||
                nodes.stream().anyMatch(other -> !other.hostId.equals(n.hostId) && other.address.equals(n.externalAddress))))
                throw new BizException(400,"公网地址重复或与其他节点冲突，共用出口请改用私网或已有 VPN");
        }
        var server = K3sInstallation.server(job,nodes);
        String target = server.externalAddress!=null ? server.externalAddress : server.address;
        job.joinEndpoint = "https://" + target + ":6443";
        job.tlsSans = target.equals(server.address) ? target : server.address + "," + target;
    }

    static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    static String binding(K3sJob j, K3sNode n) {
        return digest(String.join("|",String.valueOf(j.ownerId),j.edition,String.valueOf(j.teamId),j.version,
            String.valueOf(j.controllerId),String.valueOf(j.allowServerWorkloads),String.valueOf(j.networkVersion),
            j.networkMode,j.joinEndpoint,j.tlsSans,String.valueOf(n.hostId),n.fingerprint,n.nodeName,
            n.address,Objects.toString(n.interfaceName,""),Objects.toString(n.externalAddress,"")));
    }
    static String receipt(K3sJob j,K3sNode n) {
        String role = j.controllerId.equals(n.hostId) ? "SERVER" : "AGENT";
        String old = j.id + " " + role + " " + n.nodeName + " " + n.address;
        return j.networkVersion==null ? old : old+" v"+j.networkVersion+" "+binding(j,n);
    }
}
