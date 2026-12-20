package com.aiops.alert;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.llm.LlmClient;
import com.aiops.metric.HostMetric;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.MetricRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AlertRuleAiServiceTest {

    private final LlmClient llm = mock(LlmClient.class);
    private final HostService hosts = mock(HostService.class);
    private final MetricRepositories.HostMetricRepo metrics = mock(MetricRepositories.HostMetricRepo.class);
    private final AlertRepositories.AlertRuleRepo rules = mock(AlertRepositories.AlertRuleRepo.class);
    private final AlertRuleAiService service = new AlertRuleAiService(llm, hosts, metrics, rules, new ObjectMapper());

    private static SysUser user(long id, String name, boolean admin) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setRole(admin ? "ADMIN" : "USER");
        u.setStatus(1);
        return u;
    }

    private static Host host(long id, String name, String owner) {
        Host h = new Host();
        h.setId(id);
        h.setName(name);
        h.setCreatedBy(owner);
        h.setSpecCpu(4);
        return h;
    }

    @Test
    void draftsRuleUsingHostBaselinesAndStripsThinkAndFences() {
        SysUser alice = user(1L, "alice", false);
        Host h = host(3L, "Debian 12-2", "alice");
        HostMetric m = new HostMetric();
        m.setHostId(3L);
        m.setCpuPct(12.5);
        m.setMemPct(68.2);
        m.setDiskPct(71.0);
        m.setLoad1(0.85);

        when(hosts.listVisible("alice")).thenReturn(List.of(h));
        when(metrics.latestByHostIds(List.of(3L))).thenReturn(List.of(m));
        when(metrics.recent(3L, 60)).thenReturn(List.of(m));
        when(rules.findAllByOrderByIdAsc()).thenReturn(List.of());
        when(llm.chat(anyList())).thenReturn("""
            <think>分析 Debian 12-2 内存均值</think>
            ```json
            {
              "name": "Debian 12-2 内存高水位告警",
              "metric": "mem",
              "comparator": "ge",
              "threshold": 82.45,
              "durationCount": 4,
              "priority": "P1",
              "scope": "hosts",
              "targetHostIds": [3, 999],
              "reason": "Debian 12-2 当前内存已达 68.2%，建议设置 82.5% 连续 4 次采样作为 P1 预警线。"
            }
            ```
            """);

        AlertRuleAiService.DraftRequest req = new AlertRuleAiService.DraftRequest();
        req.setPrompt("给 Debian 12-2 配一条内存告警");
        AlertRuleAiService.DraftResponse res = service.draft(alice, true, req);

        assertEquals("Debian 12-2 内存高水位告警", res.name());
        assertEquals("mem", res.metric());
        assertEquals("ge", res.comparator());
        assertEquals(82.5, res.threshold());
        assertEquals(4, res.durationCount());
        assertEquals("P1", res.priority());
        assertEquals("critical", res.level());
        assertEquals("hosts", res.scope());
        assertEquals("3", res.targetIds(), "未授权的 hostId=999 必须被过滤掉");
        assertEquals(1, res.analyzedHosts());
        assertTrue(res.reason().contains("68.2%"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LlmClient.ChatMessage>> cap = ArgumentCaptor.forClass(List.class);
        verify(llm).chat(cap.capture());
        String promptSent = cap.getValue().get(1).getContent();
        assertTrue(promptSent.contains("Debian 12-2"));
        assertTrue(promptSent.contains("68.2%"));
    }

    @Test
    void clampsInvalidValuesAndFallsBackScopeWhenNoValidHost() {
        SysUser admin = user(2L, "admin", true);
        when(hosts.listEntities()).thenReturn(List.of(host(10L, "prod-1", "admin")));
        when(metrics.latestByHostIds(List.of(10L))).thenReturn(List.of());
        when(metrics.recent(10L, 60)).thenReturn(List.of());
        when(rules.findAllByOrderByIdAsc()).thenReturn(List.of());
        when(llm.chat(anyList())).thenReturn("""
            {"name":"","metric":"unknown_metric","comparator":"neq","threshold":180,"durationCount":0,"priority":"P9","scope":"hosts","targetHostIds":[777],"reason":""}
            """);

        AlertRuleAiService.DraftResponse res = service.draft(admin, false, new AlertRuleAiService.DraftRequest());
        assertEquals("cpu", res.metric());
        assertEquals("gt", res.comparator());
        assertEquals(100.0, res.threshold());
        assertEquals(1, res.durationCount());
        assertEquals("P2", res.priority());
        assertEquals("warning", res.level());
        assertEquals("all", res.scope());
        assertNull(res.targetIds());
        assertFalse(res.name().isBlank());
    }

    @Test
    void translatesLlmExceptionToBizException() {
        SysUser admin = user(2L, "admin", true);
        when(hosts.listEntities()).thenReturn(List.of());
        when(rules.findAllByOrderByIdAsc()).thenReturn(List.of());
        when(llm.chat(anyList())).thenThrow(
            new LlmClient.LlmException(LlmClient.LlmException.Kind.PERMANENT, "请先在模型设置中配置 API Key"));

        BizException ex = assertThrows(BizException.class,
            () -> service.draft(admin, false, new AlertRuleAiService.DraftRequest()));
        assertEquals(400, ex.getCode());
        assertTrue(ex.getMessage().contains("模型设置"));
    }
}
