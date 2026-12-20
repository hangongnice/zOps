package com.aiops.ssh;

import com.aiops.ssh.CommandGuard.GuardDecision;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeployPolicyTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "docker pull mysql:8.4",
        "docker run -d --name mysql mysql:8.4",
        "docker compose up -d",
        "apt install -y nginx",
        "apt-get install -y mysql-server",
        "systemctl start nginx",
        "mkdir -p /opt/mysql/data",
        "curl -o /opt/demo/x.tar.gz https://example.com/x.tar.gz",
        "nohup java -jar app.jar > /opt/demo/app.log 2>&1 &",
        "tee /opt/demo/DEPLOY.md",
    })
    void deploymentActionsAreNormalWrite(String cmd) {
        GuardDecision d = DeployPolicy.decide(cmd);
        assertEquals(GuardDecision.Level.NORMAL_WRITE, d.getLevel(),
            "部署动作应为普通写：" + cmd + " —— " + d.getReason());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "systemctl stop kubelet",
        "systemctl restart etcd",
        "systemctl stop containerd",
        "killall calico-node",
        "kubectl delete pod x",
        "docker run --privileged -v /:/host alpine",
        "docker run --net=host nginx",
        "rm -rf /etc",
        "rm -rf /",
        "reboot",
        "shutdown -h now",
    })
    void absoluteForbiddenActionsAreHardBlocked(String cmd) {
        GuardDecision d = DeployPolicy.decide(cmd);
        assertTrue(d.hardBlocked(), "应硬拒绝：" + cmd + " —— " + d.getReason());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "systemctl stop nginx",
        "docker stop mysql",
        "docker restart mysql",
    })
    void routineDestructiveActionsRunDirectly(String cmd) {
        GuardDecision d = DeployPolicy.decide(cmd);
        assertEquals(GuardDecision.Level.NORMAL_WRITE, d.getLevel(),
            "部署日常动作应直接执行：" + cmd + " —— " + d.getReason());
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "mysql -uroot -e 'DROP DATABASE ops'",
        "mysql -uroot -e 'TRUNCATE TABLE logs'",
        "redis-cli flushall",
        "docker volume rm data",
        "docker rm mysql",
        "docker rmi nginx:latest",
        "docker system prune -a",
        "rm -rf /opt/mysql/data",
        "rm -rf /123/",
        "rm notes.txt",
        "rmdir /tmp/x",
        "shred -u secret.txt",
        "unlink /tmp/a",
        "iptables -F",
        "ufw delete allow 3306",
    })
    void dataDestructiveActionsNeedConfirmation(String cmd) {
        GuardDecision d = DeployPolicy.decide(cmd);
        assertEquals(GuardDecision.Level.DANGEROUS, d.getLevel(),
            "删库类动作应要求确认：" + cmd + " —— " + d.getReason());
    }

    @Test
    void commandSubstitutionStillBlocked() {
        assertTrue(DeployPolicy.decide("echo $(rm -rf /)").hardBlocked());
    }

    @Test
    void kubectlAndCrictlReadOnlyAreAllowed() {
        assertEquals(GuardDecision.Level.READ_ONLY,
            DeployPolicy.decide("kubectl get nodes").getLevel());
        assertEquals(GuardDecision.Level.READ_ONLY,
            DeployPolicy.decide("crictl ps").getLevel());
        assertTrue(DeployPolicy.decide("kubectl delete pod x").hardBlocked());
    }
}
