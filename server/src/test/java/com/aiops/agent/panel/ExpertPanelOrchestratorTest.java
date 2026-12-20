package com.aiops.agent.panel;

import com.aiops.agent.TaskMode;
import com.aiops.llm.LlmClient;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ExpertPanelOrchestratorTest {

    private final PanelPlanner planner = new PanelPlanner(new AgentRoleRegistry());

    @Test
    void conveneRunsChecksOnceAndSummarizes() {
        LlmClient llm = mock(LlmClient.class);
        when(llm.chat(anyList())).thenAnswer(inv -> {
            List<LlmClient.ChatMessage> msgs = inv.getArgument(0);
            String system = msgs.get(0).getContent();
            String user = msgs.get(msgs.size() - 1).getContent();
            if (system.contains("会诊主持人")) {
                return "SUMMARY";
            }
            if (user.contains("补充证据后的最终分析")) {
                return "最终结论：网络层正常";
            }
            return "初步需要补查\n---CHECK---\nss -tlnp\n---END---";
        });

        AtomicInteger calls = new AtomicInteger();
        ExpertPanelOrchestrator.CheckRunner runner = (cmd, hostId) -> {
            calls.incrementAndGet();
            return "LISTEN 0 128 0.0.0.0:3306";
        };

        var result = new ExpertPanelOrchestrator(llm, planner)
            .convene("mysql 连不上", TaskMode.DIAGNOSE, new EvidencePool(), runner);

        assertEquals("SUMMARY", result.summary());
        assertTrue(result.opinions().size() >= 2, "至少两个专家参与");
        assertEquals(1, calls.get(), "两个专家提的同一条补查只执行一次");
        assertEquals(List.of(new ExpertPanelOrchestrator.Check(null, "ss -tlnp")),
            result.checks());
    }

    @Test
    void oneExpertFailureDoesNotBreakConvene() {
        LlmClient llm = mock(LlmClient.class);
        when(llm.chat(anyList())).thenAnswer(inv -> {
            List<LlmClient.ChatMessage> msgs = inv.getArgument(0);
            String system = msgs.get(0).getContent();
            if (system.contains("会诊主持人")) {
                return "SUMMARY";
            }
            if (system.contains("网络方向")) {
                throw new LlmClient.LlmException(LlmClient.LlmException.Kind.TRANSIENT, "boom");
            }
            return "结论";
        });

        var result = new ExpertPanelOrchestrator(llm, planner)
            .convene("网络连接超时，系统负载高", TaskMode.DIAGNOSE, new EvidencePool(), (cmd, hostId) -> "");

        assertTrue(result.opinions().stream().anyMatch(o -> !o.ok()), "失败的专家要标记出来");
        assertTrue(result.opinions().stream().anyMatch(ExpertPanelOrchestrator.ExpertOpinion::ok));
        assertTrue(result.summary().contains("未完成") && result.summary().endsWith("SUMMARY"));
    }

    // ==================== 取消与最后一轮补查 ====================

    @Test
    void cancelStopsFurtherExperts() {
        LlmClient llm = mock(LlmClient.class);
        AtomicInteger calls = new AtomicInteger();
        AtomicBoolean cancelled = new AtomicBoolean(false);
        when(llm.chat(anyList())).thenAnswer(inv -> {
            calls.incrementAndGet();
            cancelled.set(true); // 第一位专家说完就点了停止
            return "初步结论";
        });

        new ExpertPanelOrchestrator(llm, planner)
            .convene("磁盘满了", TaskMode.DIAGNOSE, new EvidencePool(), (cmd, hostId) -> "",
                new ExpertPanelOrchestrator.ConveneOptions(List.of(), cancelled::get, null, null));

        assertEquals(1, calls.get(), "停止后不能再叫下一位专家，也不能再调模型汇总");
    }

    @Test
    void cancelledPanelReportsStopInsteadOfSummary() {
        LlmClient llm = mock(LlmClient.class);
        AtomicBoolean cancelled = new AtomicBoolean(true);
        when(llm.chat(anyList())).thenReturn("不该被调用");

        var result = new ExpertPanelOrchestrator(llm, planner)
            .convene("磁盘满了", TaskMode.DIAGNOSE, new EvidencePool(), (cmd, hostId) -> "",
                new ExpertPanelOrchestrator.ConveneOptions(List.of(), cancelled::get, null, null));

        assertTrue(result.summary().contains("已停止"), "取消后应明确说明已停止");
        assertTrue(result.opinions().isEmpty());
    }

    @Test
    void lastRoundDoesNotRunChecks() {
        LlmClient llm = mock(LlmClient.class);
        AtomicInteger seq = new AtomicInteger();
        AtomicInteger runnerCalls = new AtomicInteger();
        when(llm.chat(anyList())).thenAnswer(inv -> {
            List<LlmClient.ChatMessage> msgs = inv.getArgument(0);
            String system = msgs.get(0).getContent();
            String user = msgs.get(msgs.size() - 1).getContent();
            if (system.contains("会诊主持人")) {
                return "SUMMARY";
            }
            if (user.contains("补充证据后的最终分析")) {
                // 最后一轮即使模型又提了补查，也不能执行 —— 执行了也没人再分析
                return "最终结论\n---CHECK---\nshould-not-run\n---END---";
            }
            return "需要补查\n---CHECK---\nround1-" + seq.incrementAndGet() + "\n---END---";
        });

        var result = new ExpertPanelOrchestrator(llm, planner)
            .convene("磁盘满了", TaskMode.DIAGNOSE, new EvidencePool(), (cmd, hostId) -> {
                runnerCalls.incrementAndGet();
                return "out";
            });

        assertTrue(result.checks().stream().noneMatch(c -> c.command().equals("should-not-run")),
            "最后一轮提出的补查不能执行");
        assertEquals(result.checks().size(), runnerCalls.get(),
            "实际执行条数应与记录一致");
    }

    @Test
    void listenerReceivesStartBeforeEachOpinion() {
        LlmClient llm = mock(LlmClient.class);
        when(llm.chat(anyList())).thenAnswer(inv -> {
            List<LlmClient.ChatMessage> msgs = inv.getArgument(0);
            return msgs.get(0).getContent().contains("会诊主持人") ? "SUMMARY" : "结论";
        });

        List<String> events = new java.util.ArrayList<>();
        new ExpertPanelOrchestrator(llm, planner)
            .convene("磁盘满了", TaskMode.DIAGNOSE, new EvidencePool(), (cmd, hostId) -> "",
                new ExpertPanelOrchestrator.ConveneOptions(List.of(), () -> false, null,
                    new ExpertPanelOrchestrator.PanelListener() {
                        @Override
                        public void onStart(AgentRole role) {
                            events.add("start:" + role.key());
                        }

                        @Override
                        public void onOpinion(
                                ExpertPanelOrchestrator.ExpertOpinion opinion) {
                            events.add("done:" + opinion.roleKey());
                        }
                    }));

        assertEquals(4, events.size(), "两位专家各发一次 start 与 done");
        assertTrue(events.get(0).startsWith("start:"), "先报「开始」再报「结论」");
        assertTrue(events.get(1).startsWith("done:"),
            "start 与 done 必须成对且按专家顺序交替");
    }

    @Test
    void extractChecksHandlesMultipleBlocks() {
        String text = "a\n---CHECK---\ndf -h\nfree -m\n---END---\nb\n"
            + "---CHECK---\nss -tlnp\n---END---";
        assertEquals(List.of(
                new ExpertPanelOrchestrator.Check(null, "df -h"),
                new ExpertPanelOrchestrator.Check(null, "free -m"),
                new ExpertPanelOrchestrator.Check(null, "ss -tlnp")),
            ExpertPanelOrchestrator.extractChecks(text));
    }

    @Test
    void extractChecksParsesHostPrefix() {
        String text = "---CHECK---\n@2 df -h\n@7 systemctl status nginx\nfree -m\n---END---";

        assertEquals(List.of(
                new ExpertPanelOrchestrator.Check(2L, "df -h"),
                new ExpertPanelOrchestrator.Check(7L, "systemctl status nginx"),
                new ExpertPanelOrchestrator.Check(null, "free -m")),
            ExpertPanelOrchestrator.extractChecks(text));
    }

    @Test
    void checkRunnerReceivesHostId() {
        LlmClient llm = mock(LlmClient.class);
        when(llm.chat(anyList())).thenAnswer(inv -> {
            List<LlmClient.ChatMessage> msgs = inv.getArgument(0);
            if (msgs.get(0).getContent().contains("会诊主持人")) {
                return "SUMMARY";
            }
            return "补查\n---CHECK---\n@2 df -h\n---END---";
        });

        List<Long> seen = new java.util.ArrayList<>();
        new ExpertPanelOrchestrator(llm, planner)
            .convene("磁盘满了", TaskMode.DIAGNOSE, new EvidencePool(),
                (cmd, hostId) -> {
                    seen.add(hostId);
                    return "out";
                });

        assertTrue(seen.contains(2L), "补查必须把 @2 的主机 id 传给执行层");
    }

    @Test
    void listenerReceivesPlanAndEachOpinion() {
        LlmClient llm = mock(LlmClient.class);
        when(llm.chat(anyList())).thenAnswer(inv -> {
            List<LlmClient.ChatMessage> msgs = inv.getArgument(0);
            return msgs.get(0).getContent().contains("会诊主持人") ? "SUMMARY" : "结论";
        });

        int[] plans = {0};
        List<String> opinionKeys = new java.util.ArrayList<>();
        new ExpertPanelOrchestrator(llm, planner)
            .convene("磁盘满了", TaskMode.DIAGNOSE, new EvidencePool(), (cmd, hostId) -> "",
                new ExpertPanelOrchestrator.ConveneOptions(List.of(), () -> false, null,
                    new ExpertPanelOrchestrator.PanelListener() {
                        @Override
                        public void onPlan(PanelPlan plan) {
                            plans[0]++;
                        }

                        @Override
                        public void onOpinion(
                                ExpertPanelOrchestrator.ExpertOpinion opinion) {
                            opinionKeys.add(opinion.roleKey());
                        }
                    }));

        assertEquals(1, plans[0], "计划只推一次");
        assertEquals(2, opinionKeys.size(), "每位专家出结论都要即时推送");
    }

    @Test
    void extractChecksIgnoresPlainText() {
        assertTrue(ExpertPanelOrchestrator.extractChecks("没有补查").isEmpty());
        assertTrue(ExpertPanelOrchestrator.extractChecks(null).isEmpty());
    }

    @Test
    void summaryFallsBackWhenModelFails() {
        LlmClient llm = mock(LlmClient.class);
        when(llm.chat(anyList())).thenAnswer(inv -> {
            List<LlmClient.ChatMessage> msgs = inv.getArgument(0);
            if (msgs.get(0).getContent().contains("会诊主持人")) {
                throw new LlmClient.LlmException(LlmClient.LlmException.Kind.PERMANENT, "down");
            }
            return "我的结论";
        });

        var result = new ExpertPanelOrchestrator(llm, planner)
            .convene("磁盘满了", TaskMode.DIAGNOSE, new EvidencePool(), (cmd, hostId) -> "");

        assertTrue(result.summary().contains("我的结论"), "汇总失败时退回原始意见");
        assertFalse(result.summary().isBlank());
    }

    @Test
    void genericDeploymentKeepsThreeRoles() {
        LlmClient llm = mock(LlmClient.class);
        when(llm.chat(anyList())).thenAnswer(inv -> {
            List<LlmClient.ChatMessage> msgs = inv.getArgument(0);
            return msgs.get(0).getContent().contains("会诊主持人") ? "S" : "结论";
        });

        var result = new ExpertPanelOrchestrator(llm, planner)
            .convene("部署一个服务", TaskMode.DEPLOY, new EvidencePool(), (cmd, hostId) -> "");

        assertEquals(3, result.plan().roles().size());
    }

    // ==================== 点名专家亲自执行 ====================

    private ExpertPanelOrchestrator orchestrator() {
        return new ExpertPanelOrchestrator(mock(LlmClient.class), planner);
    }

    @Test
    void deployExpertCanLeadExecution() {
        var lead = orchestrator().executionLead(List.of("deploy-fullstack"), TaskMode.DEPLOY);
        assertTrue(lead.isPresent(), "部署专家被点名后应能亲自执行");
        assertEquals("deploy-fullstack", lead.get().key());
    }

    @Test
    void diagnoseExpertNeverLeadsExecution() {
        assertTrue(orchestrator().executionLead(List.of("network"), TaskMode.DIAGNOSE).isEmpty(),
            "排查专家只做会诊");
        assertTrue(orchestrator().executionLead(List.of("network"), TaskMode.DEPLOY).isEmpty(),
            "方向不匹配的名片不执行");
    }

    @Test
    void firstExecutableExpertLeadsTeam() {
        var lead = orchestrator().executionLead(
            List.of("architect", "deploy-container"), TaskMode.DEPLOY);
        assertEquals("architect", lead.map(AgentRole::key).orElse(""),
            "多人召唤时由第一位部署专家带队");
    }

    @Test
    void noSummonMeansNoLead() {
        assertTrue(orchestrator().executionLead(List.of(), TaskMode.DEPLOY).isEmpty());
        assertTrue(orchestrator().executionLead(null, TaskMode.DEPLOY).isEmpty());
    }

    /** 补查提示必须要求先探测环境：命令不存在（127）时不许再发同类命令。 */
    @Test
    void checkPromptForbidsRepeatingMissingCommands() throws Exception {
        var method = ExpertPanelOrchestrator.class.getDeclaredMethod(
            "promptFor", String.class, String.class, int.class, boolean.class, String.class);
        method.setAccessible(true);
        String prompt = (String) method.invoke(null, "查看容器情况", "（暂无）", 0, true, null);
        assertTrue(prompt.contains("127"), "应当提到退出码 127：" + prompt);
        assertTrue(prompt.contains("command -v kubectl"), "应当要求先探测环境：" + prompt);
        assertTrue(prompt.contains("未找到命令"), "应当识别「未找到命令」：" + prompt);
    }

    /** 容器专家名片不能再默认按 Kubernetes 排查。 */
    @Test
    void containerExpertProbesEnvironmentBeforeKubernetes() {
        String prompt = new AgentRoleRegistry().byKey("container")
            .orElseThrow(() -> new AssertionError("缺少 container 名片"))
            .prompt();
        int probe = prompt.indexOf("command -v kubectl");
        int kube = prompt.indexOf("CrashLoopBackOff");
        assertTrue(probe > 0, "容器名片应先探测环境：" + prompt);
        assertTrue(kube < 0 || probe < kube, "探测必须排在 Kubernetes 细节之前：" + prompt);
        assertTrue(prompt.contains("docker ps -a"), "纯 Docker 环境要有排查路径：" + prompt);
    }
}
