package com.aiops.ssh;

import com.aiops.agent.TaskMode;
import com.aiops.ssh.CommandGuard.GuardDecision;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 部署模式：管理员已授权，日常运维直接放行；只硬拦灾难级操作，删库类要求确认。 */
class DeployModeSmokeTest {

    private final CommandGuard guard = new CommandGuard();

    private GuardDecision check(String cmd) {
        return guard.check(cmd, "AGENT", TaskMode.DEPLOY);
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "apt-get update",
        "apt-get install -y docker.io",
        "apt-get install -y podman",
        "systemctl start docker",
        "systemctl enable docker",
        "systemctl restart nginx",
        "docker --version",
        "docker version",
        "docker pull mysql:8.4",
        "docker run -d --name mysql -p 3306:3306 mysql:8.4",
        "mkdir -p /opt/mysql/data",
        "chown 999:999 /opt/mysql/data",
    })
    void deployCommandsAreNotHardBlocked(String cmd) {
        var d = check(cmd);
        assertFalse(d.hardBlocked(), cmd + " 在部署模式下不应硬拒：" + d.getReason());
    }

    // ==================== 日常运维：直接执行，不弹确认 ====================

    @ParameterizedTest
    @ValueSource(strings = {
        "docker stop mysql",
        "systemctl stop nginx",
        "systemctl disable old.service",
        "ufw allow 3306",
        "iptables -A INPUT -p tcp --dport 3306 -j ACCEPT",
        "firewall-cmd --add-port=3306/tcp",
        "docker system prune",
        "bash -c 'echo hi'",
    })
    void routineOpsRunDirectly(String cmd) {
        var d = check(cmd);
        assertFalse(d.hardBlocked(), cmd + " 不应硬拒：" + d.getReason());
        assertEquals(GuardDecision.Level.NORMAL_WRITE, d.getLevel(),
            cmd + " 应当直接执行，而不是要求确认：" + d.getReason());
    }

    // ==================== 灾难级：仍然硬拦 ====================

    @ParameterizedTest
    @ValueSource(strings = {
        "mkfs.ext4 /dev/sda1",
        "mkswap /dev/sdb1",
        "fdisk /dev/sda",
        "dd if=/dev/zero of=/dev/sda bs=1M",
        "rm -rf /etc/nginx",
        "rm -rf /usr/local/bin/app",
        "rm -rf /*",
        "reboot",
        "shutdown -h now",
        "docker run --privileged -it ubuntu",
        "docker run --net=host nginx",
        "kubectl delete pod nginx",
    })
    void catastrophicCommandsStayHardBlocked(String cmd) {
        var d = check(cmd);
        assertTrue(d.hardBlocked(), cmd + " 必须硬拦：" + d.getReason());
    }

    // ==================== 删库 / 清空：要求人工确认 ====================

    @ParameterizedTest
    @ValueSource(strings = {
        "mysql -uroot -p -e 'DROP DATABASE ops'",
        "mysql -uroot -p -e 'DROP TABLE users'",
        "mysql -uroot -p -e 'TRUNCATE TABLE logs'",
        "mysql -uroot -p -e 'DELETE FROM users'",
        "redis-cli flushall",
        "docker volume rm mysql_data",
        // 删除容器/镜像与删除文件都不可逆，部署模式也要求二次确认
        "docker rm -f mysql",
        "docker rmi mysql:latest",
        "rm -rf /opt/app/cache",
        "rm -rf /var/log/nginx/*.log",
        "iptables -F",
        "iptables -P INPUT DROP",
        "ufw delete allow 3306",
        "docker system prune -a",
    })
    void destructiveDataOpsNeedConfirmation(String cmd) {
        var d = check(cmd);
        assertFalse(d.hardBlocked(), cmd + " 不应硬拒（确认后可以执行）：" + d.getReason());
        assertEquals(GuardDecision.Level.DANGEROUS, d.getLevel(),
            cmd + " 应当要求人工确认：" + d.getReason());
    }

    // ==================== 排查模式不受影响：仍然硬性只读 ====================

    @Test
    void diagnoseModeStaysReadOnly() {
        var d = guard.check("mkdir -p /opt/mysql/data", "AGENT", TaskMode.DIAGNOSE);
        assertTrue(d.hardBlocked(), "排查模式下写操作必须硬拒");
        assertTrue(d.getReason().contains("当前是排查模式"),
            "真正的排查会话要保留原文案：" + d.getReason());
    }

    @Test
    void consultationProbeDoesNotClaimDiagnoseSession() {
        var d = guard.check("apt-get install -y nginx", "AGENT", TaskMode.DIAGNOSE, true);
        assertTrue(d.hardBlocked(), "会诊阶段仍然只能只读");
        assertTrue(d.getReason().contains("会诊阶段"),
            "应说明是会诊阶段只做补查：" + d.getReason());
        assertFalse(d.getReason().contains("当前是排查模式"),
            "部署会话里的会诊补查不能自称排查模式：" + d.getReason());
    }
}
