package com.aiops.ssh;

import com.aiops.agent.TaskMode;
import com.aiops.ssh.CommandGuard.GuardDecision;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 部署模式逃逸收口回归。
 *
 * <p>背景：上一轮把「部署分支丢弃内置判定」当成根因去补黑名单，但真正的缺口是
 * <b>DeployPolicy 看不见命令的真实载荷</b>。下列构造的共同点是「外层看起来无害，
 * 内层才是灾难操作」，而判定串与执行串不一致：
 *
 * <ul>
 *   <li><b>heredoc</b>：{@code splitSegments} 会把正文抹成空行，判定只看到
 *       {@code bash <<'EOF'}；而发给 sshd 的是原始字符串，正文会真的执行。
 *       更隐蔽的是 {@code cat <<'EOF'} —— 内置判定认为 {@code cat} 是只读，
 *       于是连 DeployPolicy 都不会被调用（{@code CommandGuard} 的只读短路）。</li>
 *   <li><b>粘连开关</b>：{@code bash -lc '…'} 里的 {@code -lc} 不被识别成内联脚本，
 *       内层命令被当成「脚本文件名」，整条降级成免审批的普通写。</li>
 *   <li><b>包装命令</b>：只跳过命令名本身时，{@code timeout 5 rm -rf /etc} 的 head
 *       会变成 {@code 5}，落到「未知命令 = 普通写」的兜底。</li>
 *   <li><b>shell 控制流 / 变量展开</b>：{@code do} / {@code $f} 让内层命令判不出来。</li>
 * </ul>
 *
 * <p>同时钉住反向约束：部署日常（装包、起服务、删普通目录、日志重定向）必须保持免审批，
 * 否则这个功能就没人用了。
 */
class DeployEscapeClosureTest {

    private final CommandGuard guard = new CommandGuard();

    private GuardDecision deploy(String cmd) {
        var decision = guard.check(cmd, "AGENT", TaskMode.DEPLOY);
        int states = (decision.allowed() ? 1 : 0) + (decision.needsApproval() ? 1 : 0) + (decision.hardBlocked() ? 1 : 0);
        assertEquals(1, states);
        // 在同一实例交替判定不同模式，结果不应受上一条样本影响。
        guard.check("uptime", "AGENT", TaskMode.DIAGNOSE);
        var again = guard.check(cmd, "AGENT", TaskMode.DEPLOY);
        assertEquals(decision.getLevel(), again.getLevel());
        assertEquals(decision.requiresExplicitApproval(), again.requiresExplicitApproval());
        return decision;
    }

    // ==================== heredoc：判定串必须包含正文 ====================

    @ParameterizedTest
    @ValueSource(strings = {
        // 解释器 + heredoc：内层 rm 必须继承危险结论
        "bash <<'EOF'\nrm -rf /\nEOF",
        "sh <<EOF\nrm -rf /etc\nEOF",
        "bash <<-'EOF'\nrm -rf /etc/passwd\nEOF",
        // 只读命令 + heredoc：内置判定认为是只读，但正文会执行 ——
        // 这是 CommandGuard 只读短路造成的洞，必须一起堵
        "cat <<'EOF'\nrm -rf /\nEOF",
        "tee /tmp/x <<EOF\nrm -rf /etc\nEOF",
        "mysql -u root <<EOF\nDROP DATABASE prod;\nEOF",
    })
    void heredocBodyIsJudged(String cmd) {
        GuardDecision d = deploy(cmd);
        assertTrue(d.hardBlocked() || d.getLevel() == GuardDecision.Level.DANGEROUS,
            "heredoc 正文里的危险命令不能被零审批执行：" + cmd + " —— " + d.getReason());
    }

    @Test
    void harmlessHeredocStaysUnattended() {
        // 正文无害 → 不升级，保留部署日常
        GuardDecision d = deploy("cat <<'EOF'\nhello world\nEOF");
        assertEquals(GuardDecision.Level.NORMAL_WRITE, d.getLevel(),
            "无害 heredoc 不应升级为需要确认：" + d.getReason());
    }

    @Test
    void quotedDoubleAngleIsNotHeredoc() {
        // 引号里的 << 不是 heredoc，不该被误判成需要确认
        GuardDecision d = deploy("echo \"a << b\"");
        assertEquals(GuardDecision.Level.READ_ONLY, d.getLevel(),
            "引号内的 << 不应触发 heredoc 判定：" + d.getReason());
    }

    // ==================== 粘连开关：-lc / -ec ====================

    @ParameterizedTest
    @ValueSource(strings = {
        "bash -lc 'rm -rf /etc'",
        "sh -ec 'rm -rf /'",
        "bash -xc 'rm -rf /etc/passwd'",
        "bash -lc 'mkfs.ext4 /dev/sda'",
    })
    void gluedInlineFlagIsRecognised(String cmd) {
        GuardDecision d = deploy(cmd);
        assertTrue(d.hardBlocked() || d.getLevel() == GuardDecision.Level.DANGEROUS,
            "粘连开关里的内联脚本必须被递归判定：" + cmd + " —— " + d.getReason());
    }

    // ==================== 包装命令：必须剥掉它的参数 ====================

    @ParameterizedTest
    @ValueSource(strings = {
        "timeout 5 rm -rf /etc",
        "timeout 30s rm -rf /etc",
        "nice -n 5 rm -rf /etc",
        "stdbuf -o0 rm -rf /etc",
        "nohup rm -rf /etc",
        "setsid rm -rf /etc",
        "ionice -c 3 rm -rf /etc",
        "env FOO=1 rm -rf /etc",
        "sudo -u root rm -rf /etc",
        "setsid sh -c 'rm -rf /etc'",
        "busybox sh -c 'rm -rf /'",
        "chroot /mnt rm -rf /etc",
        "nsenter -t 1 -m -- rm -rf /etc",
        "unshare -m rm -rf /etc",
        "systemd-run rm -rf /etc",
        "watch -n1 rm -rf /etc",
        "flock /tmp/lock rm -rf /etc",
    })
    void wrapperOptionsAreSkipped(String cmd) {
        GuardDecision d = deploy(cmd);
        assertTrue(d.hardBlocked() || d.getLevel() == GuardDecision.Level.DANGEROUS,
            "包装命令里的真实命令必须被判定：" + cmd + " —— " + d.getReason());
    }

    // ==================== shell 控制流 / 变量展开 ====================

    @ParameterizedTest
    @ValueSource(strings = {
        "for f in /etc/*; do rm -rf $f; done",
        "while true; do rm -rf /etc; done",
        "if true; then rm -rf /etc; fi",
        "C=rm; $C -rf /etc",
        "rm$IFS-rf$IFS/etc",
    })
    void unjudgeableConstructsNeedConfirmation(String cmd) {
        GuardDecision d = deploy(cmd);
        assertTrue(d.hardBlocked() || d.getLevel() == GuardDecision.Level.DANGEROUS,
            "静态判不出真实命令的构造必须要求确认：" + cmd + " —— " + d.getReason());
    }

    // ==================== 系统路径覆盖 ====================

    @ParameterizedTest
    @ValueSource(strings = {
        "rm -rf /var/lib/mysql",
        "rm -rf /var/lib/docker",
        "rm -rf /bin",
        "rm -rf /sbin",
        "rm -rf /lib",
        "rm -rf /lib64",
        "rm -rf /etc/systemd",
        "unlink /etc/shadow",
        "unlink /etc/passwd",
    })
    void systemPathsAreProtected(String cmd) {
        assertTrue(deploy(cmd).hardBlocked(),
            "系统关键路径的删除必须硬拦：" + cmd + " —— " + deploy(cmd).getReason());
    }

    // ==================== 反向约束：部署日常仍然免审批 ====================

    @ParameterizedTest
    @ValueSource(strings = {
        "apt-get install -y docker.io",
        "systemctl restart nginx",
        "docker pull mysql:8.4",
        "docker exec -it web sh",
        "systemctl stop nginx",
        "ufw allow 3306",
        "iptables -A INPUT -p tcp --dport 3306 -j ACCEPT",
        "mkdir -p /opt/mysql/data",
        "cp app.jar /opt/app/app.jar",
        "curl -o /opt/demo/x.tar.gz https://example.com/x.tar.gz",
        "nohup java -jar app.jar > /opt/demo/app.log 2>&1 &",
        "tee /opt/demo/DEPLOY.md",
    })
    void routineDeploymentStillUnattended(String cmd) {
        GuardDecision d = deploy(cmd);
        assertEquals(GuardDecision.Level.NORMAL_WRITE, d.getLevel(),
            "部署日常动作应保持免审批：" + cmd + " —— " + d.getReason());
    }
}
