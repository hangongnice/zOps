package com.aiops.managed;

import com.aiops.ssh.SshExecutor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 托管写通道的失败原因拼装。
 *
 * <p>这条逻辑看着不起眼，但它决定了用户看到的是
 * 「端口 18090 已被占用」还是「命令执行失败（退出码 1）」——
 * 后者等于什么都没说，用户只能自己登机器猜。
 */
class ManagedExecutorFailureDetailTest {

    private static SshExecutor.SshExecResult result(int code, String out, String err, String msg) {
        return new SshExecutor.SshExecResult(code, out, err, 10, false, msg);
    }

    @Test
    @DisplayName("框架给了错误信息时以它为准")
    void prefersErrorMessage() {
        assertEquals("连接超时", ManagedExecutor.failureDetail(
            result(-1, "", "", "连接超时")));
    }

    @Test
    @DisplayName("stderr 有内容时取 stderr 末尾")
    void usesStderrWhenPresent() {
        String detail = ManagedExecutor.failureDetail(
            result(1, "无关输出", "第一行\n真正的错误：包找不到", null));
        assertTrue(detail.contains("真正的错误"), detail);
    }

    /**
     * 这条是真实故障换来的：{@code docker compose up -d 2>&1} 把
     * 「Bind for 0.0.0.0:18090 failed: port is already allocated」
     * 打进了 **stdout**，stderr 是空的。只读 stderr 就只剩一句退出码。
     */
    @Test
    @DisplayName("stderr 为空时回落到 stdout，否则命令里的 2>&1 等于白写")
    void fallsBackToStdoutWhenStderrEmpty() {
        String out = String.join("\n",
            " Container aiops-redis Starting",
            " Container aiops-redis Started",
            " Error response from daemon: Bind for 0.0.0.0:18090 failed: port is already allocated");
        String detail = ManagedExecutor.failureDetail(result(1, out, "", null));
        assertTrue(detail.contains("port is already allocated"), detail);
    }

    @Test
    @DisplayName("只保留末尾几行，不把整段进度日志甩给用户")
    void keepsTailOnly() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            sb.append("进度 ").append(i).append('\n');
        }
        sb.append("最后一行错误");
        String detail = ManagedExecutor.failureDetail(result(1, sb.toString(), "", null));
        assertTrue(detail.contains("最后一行错误"));
        assertTrue(detail.split("\n").length <= 6, "最多 6 行，实际：" + detail.split("\n").length);
    }

    @Test
    @DisplayName("什么都没有时返回空串，由调用方给出带退出码的兜底文案")
    void emptyWhenNothingAvailable() {
        assertEquals("", ManagedExecutor.failureDetail(result(1, "", "", null)));
        assertEquals("", ManagedExecutor.failureDetail(result(1, "   \n  ", "  ", null)));
    }
}
