package com.aiops.k8s;

import com.aiops.common.BizException;
import com.aiops.managed.ManagedArgs;
import com.aiops.managed.ManagedExecutor;
import com.aiops.managed.ManagedSource;
import org.springframework.stereotype.Service;

/** Read-only inventory: never read kubeconfig, tokens, service environments or logs. */
@Service
class K3sDetection {
    record Detection(long hostId, String state, String message) {}
    private final ManagedExecutor managed;
    K3sDetection(ManagedExecutor managed) { this.managed = managed; }

    static final String SCRIPT = """
        export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
        export LC_ALL=C
        [ "$(uname -s 2>/dev/null)" = Linux ] || { echo UNCERTAIN; exit; }
        command -v systemctl >/dev/null && [ -d /run/systemd/system ] || { echo UNCERTAIN; exit; }
        server=0; agent=0; other=0; traces=0
        for service in k3s k3s-agent kubelet rke2-server rke2-agent; do
            state=$(systemctl show -p LoadState --value "$service.service" 2>&1)
            case "$state" in
                not-found) ;;
                loaded) case "$service" in k3s) server=1;; k3s-agent) agent=1;; *) other=1;; esac ;;
                *"Access denied"*|*"Permission denied"*) echo FORBIDDEN; exit ;;
                *) traces=1 ;;
            esac
        done
        for parent in /etc /etc/rancher /var/lib /var/lib/rancher /usr/local/bin; do
            if [ -d "$parent" ] && [ ! -x "$parent" ]; then echo FORBIDDEN; exit; fi
        done
        for path in /etc/rancher/k3s /var/lib/rancher/k3s /usr/local/bin/k3s /var/lib/opsmind-k3s /var/lib/kubelet; do
            if [ -e "$path" ] || [ -L "$path" ]; then traces=1; fi
        done
        for path in /etc/kubernetes /etc/rancher/rke2 /snap/microk8s /var/snap/microk8s; do
            if [ -e "$path" ] || [ -L "$path" ]; then other=1; fi
        done
        for tool in k3s kubeadm microk8s; do
            if command -v "$tool" >/dev/null 2>&1; then traces=1; fi
        done
        if [ "$server$agent$other" = 100 ]; then echo K3S_SERVER
        elif [ "$server$agent$other" = 010 ]; then echo K3S_AGENT
        elif [ "$server$agent$other" = 001 ]; then echo OTHER_KUBERNETES
        elif [ "$server$agent$other$traces" = 0000 ]; then echo NOT_INSTALLED
        else echo UNCERTAIN; fi
        """;

    Detection detect(long hostId, String user) {
        // require enforces real host access, without the managed write switch.
        var host = managed.require(hostId, user);
        if (host.getHostKeyFp() == null || host.getHostKeyFp().isBlank())
            return result(hostId, "UNCONFIRMED");
        try {
            return result(hostId, managed.read(host, user, "只读检测 Kubernetes 安装", ManagedSource.K3S_INSTALL,
                "sh -c " + ManagedArgs.quote(SCRIPT)).strip());
        } catch (BizException e) {
            return result(hostId, e.getCode() == 403 || e.getCode() == 400 ? "FORBIDDEN" : "OFFLINE");
        }
    }

    static Detection result(long hostId, String state) {
        String message = switch (state) {
            case "NOT_INSTALLED" -> "未发现 Kubernetes 安装；安装前仍需逐台预检";
            case "K3S_SERVER" -> "发现 K3s 控制节点服务；运行及集群健康状态尚未验证，请接入已有集群，勿覆盖安装";
            case "K3S_AGENT" -> "发现 K3s 工作节点服务；运行及集群归属尚未验证，勿覆盖安装";
            case "OTHER_KUBERNETES" -> "发现其他 Kubernetes 服务或数据目录，请核实已有集群";
            case "FORBIDDEN" -> "读取安装状态的权限不足，不能判定为未安装";
            case "UNCONFIRMED" -> "尚未确认主机指纹，请先在主机管理测试连接";
            case "UNCERTAIN" -> "存在安装痕迹或检测条件不足，请人工核实，不能判定为未安装";
            default -> "主机离线或检测未完成，不能判定为未安装";
        };
        return new Detection(hostId, java.util.Set.of("NOT_INSTALLED", "K3S_SERVER", "K3S_AGENT", "OTHER_KUBERNETES",
            "FORBIDDEN", "UNCONFIRMED", "UNCERTAIN").contains(state) ? state : "OFFLINE", message);
    }
}
