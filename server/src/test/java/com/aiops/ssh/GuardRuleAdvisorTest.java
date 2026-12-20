package com.aiops.ssh;

import com.aiops.llm.LlmClient;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 护栏规则助手：只产出建议、不落库。
 *
 * <p>模型很爱把 JSON 包在 ```json 代码块里，或者前面加一句"好的，这是规则"。
 * 解析必须能从这类回复里把 JSON 抠出来，否则管理员点一次失败一次。
 */
class GuardRuleAdvisorTest {

    private GuardRuleAdvisor advisor(String reply) {
        LlmClient llm = mock(LlmClient.class);
        when(llm.chat(anyList())).thenReturn(reply);
        return new GuardRuleAdvisor(llm);
    }

    @Test
    void parsesPlainJson() {
        var s = advisor("""
            {"explain":"禁止重启 nginx","deny":["systemctl restart nginx"],"ask":[],"allow":[]}
            """).advise("不许重启 nginx");

        assertEquals("禁止重启 nginx", s.explain());
        assertEquals(List.of("systemctl restart nginx"), s.deny());
        assertTrue(s.ask().isEmpty());
    }

    @Test
    void parsesJsonInsideCodeFence() {
        var s = advisor("""
            好的，这是规则：
            ```json
            {"explain":"删除数据库要确认","deny":[],"ask":["rm -rf /var/lib/mysql"],"allow":[]}
            ```
            需要的话可以再调整。
            """).advise("删数据库要先问我");

        assertEquals("删除数据库要确认", s.explain());
        assertEquals(List.of("rm -rf /var/lib/mysql"), s.ask());
        assertTrue(s.deny().isEmpty());
    }

    @Test
    void dropsEmptyAndUnknownShapes() {
        var s = advisor("""
            {"explain":"","deny":["  ","ok"],"ask":"不是数组","allow":null}
            """).advise("随便");

        assertEquals(List.of("ok"), s.deny());
        assertTrue(s.ask().isEmpty());
        assertTrue(s.allow().isEmpty());
    }

    @Test
    void rejectsReplyWithoutJson() {
        assertThrows(IllegalStateException.class,
            () -> advisor("我建议你把 nginx 停了").advise("停掉 nginx"));
    }

    @Test
    void rejectsEmptyRequirement() {
        assertThrows(IllegalArgumentException.class,
            () -> advisor("{}").advise("   "));
    }
}
