package com.aiops.ssh;
import com.aiops.ssh.CommandGuard.GuardDecision;

import com.aiops.audit.CommandAudit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code -o} 的两种语义必须分开：输出格式（只读）vs 写文件（硬拒）。
 *
 * <p>真误拦：写盘参数按整词匹配、一律当写文件，于是 grep -o、journalctl -o json、
 * lsblk -o NAME、ps -o pid 这些最常用的只读命令全被判「会写文件」直接拒绝。
 * 排查时一半的命令因此跑不了 —— 误拦和安全一样是缺陷。
 *
 * <p>对照：sort / sar / curl 的 -o 确实是写文件，必须继续硬拒。
 */
class GuardOutputOptionTest {

    private final CommandGuard guard = new CommandGuard();

    private GuardDecision check(String cmd) {
        return guard.check(cmd, CommandAudit.SOURCE_MANUAL);
    }

    @ParameterizedTest
    @DisplayName("只读命令的 -o 是输出格式，不能当写盘拒绝")
    @ValueSource(strings = {
        "grep -o root /etc/passwd",
        "egrep -o 'root|daemon' /etc/passwd",
        "journalctl -o json -n 50",
        "journalctl -o short-precise -u nginx",
        "od -o /etc/passwd",
        "mpstat -o JSON 1 1",
        "lsblk -o NAME,SIZE",
        "findmnt -o TARGET,SOURCE",
        "ps -o pid,cmd",
        "kubectl get pods -o wide",
    })
    void readOnlyOutputFormats_areAllowed(String cmd) {
        assertEquals(GuardDecision.Level.READ_ONLY, check(cmd).getLevel(),
            "只读命令的 -o 被判成写盘了：" + cmd);
    }

    @ParameterizedTest
    @DisplayName("真正用 -o 写文件的命令仍然硬拒")
    @ValueSource(strings = {
        "sort -o /etc/passwd /tmp/x",
        "sort -o/tmp/out.txt /tmp/x",
        "sar -o /tmp/sar.log 1 5",
        "curl -o /tmp/x http://a.com",
        "curl --output /tmp/x http://a.com",
        "curl http://a.com -o /tmp/x",
    })
    void realFileWrites_areStillBlocked(String cmd) {
        assertEquals(GuardDecision.Level.HARD_BLOCK, check(cmd).getLevel(),
            "写文件命令被放过了：" + cmd);
    }
}
