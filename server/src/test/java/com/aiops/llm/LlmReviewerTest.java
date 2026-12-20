package com.aiops.llm;
import com.aiops.llm.LlmClient.LlmException;

import com.aiops.audit.CommandAudit;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.ssh.CommandGuard;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * AI 自审。
 *
 * <p>测试重点是<b>失败时的行为</b>：模型返回无效内容、半截 JSON、报错或超时，
 * 都必须落到「不放行」（fail closed）。
 */
class LlmReviewerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void unseenScriptSkipsModelReviewAndRemainsForHumanApproval() {
        LlmClient llm = mock(LlmClient.class);
        SystemConfigService cfg = mock(SystemConfigService.class);
        when(cfg.permissionMode()).thenReturn(PermissionMode.AUTO);
        LlmReviewer reviewer = new LlmReviewer(llm, mapper, new CommandGuard(), cfg);
        assertNull(reviewer.reviewIfRequired("bash /tmp/deploy.sh", "部署", "执行部署", "host-a",
            com.aiops.agent.TaskMode.DEPLOY));
        verifyNoInteractions(llm);
    }

    private LlmReviewer reviewerReturning(String modelAnswer) {
        LlmClient llm = mock(LlmClient.class);
        when(llm.chat(any())).thenReturn(modelAnswer);
        SystemConfigService cfg = mock(SystemConfigService.class);
        when(cfg.permissionMode()).thenReturn(PermissionMode.AUTO);
        return new LlmReviewer(llm, mapper, new CommandGuard(), cfg);
    }

    private LlmReviewer reviewerFailing(LlmException e) {
        LlmClient llm = mock(LlmClient.class);
        when(llm.chat(any())).thenThrow(e);
        SystemConfigService cfg = mock(SystemConfigService.class);
        when(cfg.permissionMode()).thenReturn(PermissionMode.AUTO);
        return new LlmReviewer(llm, mapper, new CommandGuard(), cfg);
    }

    // ==================== 正常解析 ====================

    @Test
    void lowRisk_isAllowed() {
        LlmReviewer.Verdict v = reviewerReturning("{\"risk\":\"low\",\"decision\":\"allow\"}")
            .review("systemctl restart nginx", "重启服务", "帮我重启下 nginx", "host-a");

        assertEquals(LlmReviewer.Risk.LOW, v.getRisk());
        assertTrue(v.isAllow());
    }

    @Test
    void mediumWithAuthorization_isAllowed() {
        LlmReviewer.Verdict v = reviewerReturning(
            "{\"risk\":\"medium\",\"decision\":\"allow\"}")
            .review("rm -f /tmp/app.log", "清理临时日志", "删掉 /tmp/app.log", "host-a");

        assertEquals(LlmReviewer.Risk.MEDIUM, v.getRisk());
        assertTrue(v.isAllow(), "中风险 + 用户明确授权 → 放行");
    }

    @Test
    void mediumWithoutAuthorization_isDenied_withReason() {
        LlmReviewer.Verdict v = reviewerReturning(
            "{\"risk\":\"medium\",\"decision\":\"deny\",\"reason\":\"用户只提到查看，没有让删除\"}")
            .review("rm -rf /var/log/app", "清理日志", "看看日志多大", "host-a");

        assertFalse(v.isAllow());
        assertTrue(v.getReason().contains("没有让删除"), "理由要原样带回来给用户看：" + v.getReason());
    }

    @Test
    void highRisk_isDenied() {
        LlmReviewer.Verdict v = reviewerReturning(
            "{\"risk\":\"high\",\"decision\":\"deny\",\"reason\":\"会格式化磁盘\"}")
            .review("mkfs.ext4 /dev/sdb", "重建文件系统", "帮我处理下这块盘", "host-a");

        assertEquals(LlmReviewer.Risk.HIGH, v.getRisk());
        assertFalse(v.isAllow());
    }

    // ==================== 模型不老实 / 格式不标准时的兜底 ====================

    @Test
    void highWithAllow_stillDenied() {
        // 提示词要求 high 只能 deny，但代码自己也兜一层 —— 不能指望模型永远守规矩
        LlmReviewer.Verdict v = reviewerReturning("{\"risk\":\"high\",\"decision\":\"allow\"}")
            .review("dd if=/dev/zero of=/dev/sda", "清盘", "随便弄", "host-a");

        assertFalse(v.isAllow(), "判成 high 就必须拒绝，模型写 allow 也不算数");
    }

    @Test
    void jsonWrappedInProseOrFence_stillParsed() {
        LlmReviewer.Verdict v = reviewerReturning("""
            我判断这条命令风险不高：
            ```json
            {"risk":"low","decision":"allow"}
            ```
            以上。
            """).review("systemctl restart nginx", "", "重启 nginx", "host-a");

        assertEquals(LlmReviewer.Risk.LOW, v.getRisk());
        assertTrue(v.isAllow(), "模型常会包一层说明，要能挑出 JSON 来");
    }

    @Test
    void garbageAnswer_failsClosed() {
        LlmReviewer.Verdict v = reviewerReturning("我不知道该不该放行。")
            .review("systemctl restart nginx", "", "重启", "host-a");

        assertEquals(LlmReviewer.Risk.UNKNOWN, v.getRisk());
        assertFalse(v.isAllow(), "解析不出结论时绝不默认放行");
    }

    @Test
    void unknownRiskValue_failsClosed() {
        LlmReviewer.Verdict v = reviewerReturning("{\"risk\":\"中等偏上\",\"decision\":\"allow\"}")
            .review("systemctl restart nginx", "", "重启", "host-a");

        assertFalse(v.isAllow(), "风险等级不认识时按不放行处理");
    }

    @Test
    void missingRiskField_failsClosed() {
        LlmReviewer.Verdict v = reviewerReturning("{\"decision\":\"allow\"}")
            .review("systemctl restart nginx", "", "重启", "host-a");

        assertFalse(v.isAllow());
    }

    @Test
    void modelCallFails_failsClosed() {
        LlmReviewer.Verdict v = reviewerFailing(new LlmException(LlmException.Kind.PERMANENT, "额度用尽", 2056, null))
            .review("systemctl restart nginx", "", "重启", "host-a");

        assertFalse(v.isAllow(), "自审调不通时交给用户决定，而不是当作通过");
        assertTrue(v.getReason().contains("需要你确认"));
    }

    // ==================== 什么时候不该审 ====================

    @Test
    void readOnlyCommand_isNotReviewed() {
        // 只读命令不该浪费一次模型调用
        assertNull(reviewerReturning("{\"risk\":\"low\",\"decision\":\"allow\"}")
            .reviewIfRequired("df -h", "", "看看磁盘", "host-a"));
    }

    @Test
    void otherModes_areNotReviewed() {
        LlmClient llm = mock(LlmClient.class);
        SystemConfigService cfg = mock(SystemConfigService.class);
        when(cfg.permissionMode()).thenReturn(PermissionMode.BYPASS_PERMISSIONS);
        LlmReviewer r = new LlmReviewer(llm, mapper, new CommandGuard(), cfg);

        assertNull(r.reviewIfRequired("systemctl restart nginx", "", "重启", "host-a"),
            "全自动模式（不自审）不该触发审阅");
    }

    @Test
    void normalWrite_inReviewMode_isReviewed() {
        LlmReviewer.Verdict v = reviewerReturning("{\"risk\":\"low\",\"decision\":\"allow\"}")
            .reviewIfRequired("systemctl restart nginx", "重启服务", "帮我重启 nginx", "host-a");

        assertNotNull(v, "自审模式下，普通写操作应当过审");
        assertTrue(v.isAllow());
    }

    // ==================== 危险档也过自审 ====================

    /**
     * auto 模式下，<b>危险档也要过自审</b>。
     *
     * <p>由 AI 分级：高风险直接拒绝、中风险询问用户、低风险放行，
     * 无法判断时按中风险处理（fail closed）。
     *
     * <p>注意这不等于"放开"：{@code plan}/{@code dontAsk} 的拒绝、
     * 以及硬拒绝两类，都在到这一层之前就已经被决定了。
     */
    @Test
    void autoReviews_dangerousCommandsToo() {
        LlmReviewer.Verdict v = reviewerReturning("{\"risk\":\"high\",\"decision\":\"deny\"}")
            .reviewIfRequired("rm -rf /tmp/x", "清理临时文件", "清理一下临时文件", "host-a");

        assertNotNull(v, "auto 模式下危险命令也应当进自审");
        assertEquals(LlmReviewer.Risk.HIGH, v.getRisk());
        assertFalse(v.isAllow(), "高风险仍然直接拒绝 —— 只是改由 AI 判定，不是放开");
    }

    /** 非 auto 模式：危险命令**不进**自审（回归保护） */
    @Test
    void otherModes_doNotReviewDangerous() {
        for (PermissionMode mode : PermissionMode.values()) {
            if (mode == PermissionMode.AUTO) continue;
            LlmClient llm = mock(LlmClient.class);
            SystemConfigService cfg = mock(SystemConfigService.class);
            when(cfg.permissionMode()).thenReturn(mode);
            LlmReviewer r = new LlmReviewer(llm, mapper, new CommandGuard(), cfg);

            assertNull(r.reviewIfRequired("rm -rf /tmp/x", "清理", "清理一下", "host-a"),
                mode + " 模式不该让危险命令走自审");
            org.mockito.Mockito.verifyNoInteractions(llm);
        }
    }

    /** 只读命令任何模式下都不进自审（省一次模型调用） */
    @Test
    void readOnly_neverReviewed() {
        assertNull(reviewerReturning("{\"risk\":\"low\",\"decision\":\"allow\"}")
                .reviewIfRequired("df -h", null, "看看磁盘", "host-a"),
            "只读命令不用审 —— 否则每条查询都要多花一次模型调用");
    }

    /** 硬拒绝连自审都不进（那一档连审批机会都没有） */
    @Test
    void hardBlocked_neverReviewed() {
        assertNull(reviewerReturning("{\"risk\":\"low\",\"decision\":\"allow\"}")
                .reviewIfRequired("kubectl delete pod nginx", null, "删个 pod", "host-a"),
            "硬拒绝不该进自审");
    }
}
