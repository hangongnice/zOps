package com.aiops.agent;

import com.aiops.repo.MemoryRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.config.AppProperties;
import com.aiops.common.BizException;
import com.aiops.memory.UserMemory;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 会话服务的集成测试，走 H2 内存库（测试环境配置见 application-test.yaml）。
 *
 * <p>为什么在这里用 @SpringBootTest 而不是纯 mock：会话的读写全靠 transcript 这个
 * JSON 字段的落库/读回，只有真接数据库才能验证"存进去再读出来是不是同一条"。
 * 用 mock 的 repository 会把最该测的那一步测没了。
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "spring.jpa.properties.hibernate.session_factory.statement_inspector=com.aiops.agent.SessionSqlCapture")
class AgentSessionServiceTest {

    /** 与 AppProperties.Agent 的默认值保持一致，@BeforeEach 里恢复它避免污染其他用例 */
    private static final int DEFAULT_MAX_HISTORY = 60;

    @Autowired AgentSessionService service;
    @Autowired SessionRepositories.SessionRepo repo;
    @Autowired SessionRepositories.MessageRepo messageRepo;
    @Autowired AppProperties.Agent agentProps;

    @BeforeEach
    void clean() {
        messageRepo.deleteAll();
        repo.deleteAll();
        agentProps.setMaxHistoryMessages(DEFAULT_MAX_HISTORY);
    }

    @Test void todayDiagnosesIsOwnerScopedAndNotLimitedBySidebar() {
        for (int i = 0; i < 51; i++) service.create("today", null, "sample");
        service.create("other", null, "sample");
        var deployment = service.create("today", null, "publish");
        deployment.setTaskMode("DEPLOY");
        repo.saveAndFlush(deployment);
        var now = java.time.Instant.now();
        assertEquals(0, repo.countDiagnoses("today", now.plusSeconds(1), now.plusSeconds(86401)));
        assertEquals(51, service.todayDiagnoses("today"));
    }

    @Test void sidebarNeverFetchesTheTranscriptRegardlessOfLengthOrWorkspace() {
        for (int n : new int[]{1, 127, 4096, 65536}) {
            String user = "list" + n;
            AgentSession row = service.create(user, null, "sample");
            row.setWorkspaceId((long) n);
            row.setTranscript("x".repeat(n));
            repo.saveAndFlush(row);
            SessionSqlCapture.SQL.clear();
            var page = org.springframework.data.domain.PageRequest.of(0, 50);
            for (var rows : java.util.List.of(repo.listRowsByOwner(user, page),
                    repo.listRowsByOwnerAndWorkspace(user, (long) n, page))) {
                assertEquals(1, rows.size());
                assertEquals(11, rows.getFirst().length);
                assertEquals(row.getId(), rows.getFirst()[0]);
            }
            var sql = String.join(" ", SessionSqlCapture.SQL).toLowerCase(java.util.Locale.ROOT);
            assertTrue(sql.contains("agent_session"));
            assertFalse(sql.contains("transcript"));
        }
    }

    // ==================== 创建与标题 ====================

    @Test
    void createSession_shortQuestion_usesQuestionAsTitle() {
        AgentSession s = service.create("tester", 1L, "磁盘满了怎么办");

        assertEquals("磁盘满了怎么办", s.getTitle(), "短提问应原样作为标题");
        assertEquals("tester", s.getCreatedBy());
        assertEquals(1L, s.getHostId());
        assertEquals(AgentSession.STATUS_ACTIVE, s.getStatus());
        assertEquals(0, s.getRoundCount());
    }

    @Test
    void createSession_longQuestion_truncatesTo24CharsWithEllipsis() {
        String question = "123456789012345678901234567890"; // 30 个字符

        AgentSession s = service.create("tester", null, question);

        assertEquals("123456789012345678901234…", s.getTitle(),
            "超长提问应截成前 24 字并加省略号");
        assertEquals(25, s.getTitle().length(), "截断后长度应为 24 + 1 个省略号");
    }

    @Test
    void createSession_blankQuestion_fallsBackToDefaultTitle() {
        AgentSession s = service.create("tester", null, "   ");

        assertEquals("新对话", s.getTitle(), "空白提问不应产生空标题");
    }

    @Test
    void createSession_questionWithWhitespace_titleIsCollapsed() {
        // 标题会去掉所有空白：会话列表一行显示，换行和多余空格会让排版乱掉
        AgentSession s = service.create("tester", null, "  磁盘  满了 \n 怎么办  ");

        assertEquals("磁盘满了怎么办", s.getTitle());
    }

    // ==================== 追加与读回 ====================

    @Test
    void appendMessage_thenToMessages_readsItBack() {
        AgentSession s = service.create("tester", 1L, "问题");
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "磁盘满了吗"));

        List<AgentLoop.Msg> msgs = service.toMessages(s.getId(), 1L);

        assertEquals(2, msgs.size(), "应为 1 条 system 提示 + 1 条用户消息");
        assertEquals("system", msgs.get(0).role, "第一条必须是 system 提示");
        assertEquals("user", msgs.get(1).role);
        assertEquals("磁盘满了吗", msgs.get(1).content);
    }

    @Test
    void toolResultsAreRedactedBeforePersistenceWhileUserTextIsPreserved() {
        AgentSession s = service.create("tester", 1L, "问题");
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "password=typed-by-user"));
        service.appendMessages(s.getId(), List.of(AgentLoop.Msg.tool("call-1", "password=example-secret")));
        String stored = messageRepo.findBySessionIdOrderBySeqAsc(s.getId()).stream().map(AgentMessage::getMessageJson).reduce("", String::concat);
        assertTrue(stored.contains("typed-by-user"));
        assertFalse(stored.contains("example-secret"));
        assertTrue(stored.contains("***"));
    }

    @Test
    void legacyToolContentIsRedactedOnReadWithoutRewritingHistory() {
        AgentSession s = service.create("tester", 1L, "问题");
        String old = "[{\"role\":\"assistant\",\"content\":\"检查\"},{\"role\":\"tool\",\"content\":\"password=legacy-secret\",\"toolCallId\":\"call-1\"}]";
        s.setMessageFormat(0);
        s.setTranscript(old);
        repo.saveAndFlush(s);

        assertFalse(service.toMessages(s.getId(), 1L).getLast().content.contains("legacy-secret"));
        assertFalse(service.viewMessages(s.getId()).toString().contains("legacy-secret"));
        assertFalse(service.auditMessages(s.getId()).toString().contains("legacy-secret"));
        assertTrue(repo.findById(s.getId()).orElseThrow().getTranscript().contains("legacy-secret"));
    }

    @Test
    void appendMessage_preservesToolCallFields_whenRoundTripped() {
        // 工具调用相关的字段（callId / toolCallsJson / reasoningContent）如果读回时丢了，
        // 推理模型下一轮请求会直接 400 —— 这是必须守住的字段完整性。
        // 顺序按协议来：assistant(带 tool_calls) → tool(结果)。
        AgentSession s = service.create("tester", 1L, "问题");

        AgentLoop.Msg assistant = new AgentLoop.Msg("assistant", "我要查一下");
        assistant.toolCallsJson = "[{\"id\":\"call-1\"}]";
        assistant.reasoningContent = "先看磁盘";
        service.appendMessage(s.getId(), assistant);

        AgentLoop.Msg tool = AgentLoop.Msg.tool("call-1", "命令结果");
        service.appendMessage(s.getId(), tool);

        List<AgentLoop.Msg> msgs = service.toMessages(s.getId(), 1L);

        assertEquals("[{\"id\":\"call-1\"}]", msgs.get(1).toolCallsJson, "tool_calls 读回后不能丢");
        assertEquals("先看磁盘", msgs.get(1).reasoningContent, "reasoning_content 读回后不能丢");
        assertEquals("call-1", msgs.get(2).toolCallId, "tool_call_id 读回后不能丢");
    }

    // ==================== 损坏容错 ====================

    @Test
    void corruptedTranscript_reportsDamageWithoutPretendingItIsEmpty() {
        AgentSession s = service.create("tester", 1L, "问题");
        // 模拟库里存了非法 JSON（比如手工改库、或历史版本格式不兼容）
        s.setTranscript("{这不是合法 JSON");
        s.setMessageFormat(0);
        repo.save(s);

        assertTrue(assertThrows(BizException.class, () -> service.viewMessages(s.getId())).getMessage().contains("旧记录损坏"));
        assertThrows(BizException.class, () -> service.toMessages(s.getId(), 1L));
        assertEquals("{这不是合法 JSON", repo.findById(s.getId()).orElseThrow().getTranscript());
    }

    @Test
    void appendMessage_afterCorruption_preservesLegacyData() {
        AgentSession s = service.create("tester", 1L, "问题");
        s.setTranscript("不是数组");
        s.setMessageFormat(0);
        repo.save(s);
        assertThrows(BizException.class, () -> service.appendMessage(s.getId(), new AgentLoop.Msg("user", "继续问")));
        assertEquals("不是数组", repo.findById(s.getId()).orElseThrow().getTranscript());
    }

    @Test
    void legacyMigrationKeepsOrderDuplicateMessagesAndOriginalColumn() {
        AgentSession s = service.create("tester", null, "legacy");
        String legacy = "[{\"role\":\"user\",\"content\":\"相同\",\"images\":[\"data:image/png;base64,AA==\"]},{\"role\":\"user\",\"content\":\"相同\"},{\"role\":\"assistant\",\"content\":null,\"toolCallsJson\":\"[]\"}]";
        s.setMessageFormat(0); s.setTranscript(legacy); repo.saveAndFlush(s);
        service.appendMessage(s.getId(), new AgentLoop.Msg("assistant", "新消息"));
        var stored = repo.findById(s.getId()).orElseThrow();
        assertEquals(1, stored.getMessageFormat());
        assertEquals(4, stored.getNextMessageSeq());
        assertEquals(legacy, stored.getTranscript());
        var view = service.viewMessages(s.getId());
        assertEquals(4, view.size());
        assertTrue(view.get(0).toString().contains("data:image/png;base64,AA=="));
        assertEquals("相同", ((java.util.Map<?, ?>) view.get(1)).get("content"));
        assertEquals("新消息", ((java.util.Map<?, ?>) view.get(3)).get("content"));
        service.appendMessage(s.getId(), new AgentLoop.Msg("assistant", "再次追加"));
        assertEquals(5, messageRepo.findBySessionIdOrderBySeqAsc(s.getId()).size());
    }

    @Test
    void longHistoryIsStoredAsIndependentRows() {
        AgentSession s = service.create("tester", null, "long");
        String text = "长".repeat(3_000_000);
        service.appendMessages(s.getId(), List.of(new AgentLoop.Msg("user", text), new AgentLoop.Msg("user", text)));
        assertEquals("[]", repo.findById(s.getId()).orElseThrow().getTranscript());
        assertEquals(2, messageRepo.findBySessionIdOrderBySeqAsc(s.getId()).size());
        assertEquals(2, service.viewMessages(s.getId()).size());
    }

    @Test
    void oversizedMessageFailsBeforeChangingHistory() {
        AgentSession s = service.create("tester", null, "long");
        assertThrows(BizException.class, () -> service.appendMessage(s.getId(), new AgentLoop.Msg("user", "长".repeat(5_300_000))));
        assertTrue(messageRepo.findBySessionIdOrderBySeqAsc(s.getId()).isEmpty());
        assertEquals(0, repo.findById(s.getId()).orElseThrow().getNextMessageSeq());
    }

    @Test
    void concurrentFirstAppendsMigrateOnceAndPreserveBothMessages() throws Exception {
        AgentSession s = service.create("tester", null, "legacy");
        s.setMessageFormat(0); s.setTranscript("[{\"role\":\"user\",\"content\":\"旧消息\"}]"); repo.saveAndFlush(s);
        var start = new java.util.concurrent.CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var one = executor.submit(() -> { start.await(); service.appendMessage(s.getId(), new AgentLoop.Msg("user", "并发甲")); return null; });
            var two = executor.submit(() -> { start.await(); service.appendMessage(s.getId(), new AgentLoop.Msg("user", "并发乙")); return null; });
            start.countDown();
            one.get(15, java.util.concurrent.TimeUnit.SECONDS);
            two.get(15, java.util.concurrent.TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
        var rows = messageRepo.findBySessionIdOrderBySeqAsc(s.getId());
        assertEquals(List.of(0L, 1L, 2L), rows.stream().map(AgentMessage::getSeq).toList());
        String joined = rows.stream().map(AgentMessage::getMessageJson).reduce("", String::concat);
        assertTrue(joined.contains("旧消息")); assertTrue(joined.contains("并发甲")); assertTrue(joined.contains("并发乙"));
        assertEquals(3, repo.findById(s.getId()).orElseThrow().getNextMessageSeq());
    }

    @Test
    void failedMigrationRollsBackEarlierRowsAndCanBeRetried() {
        AgentSession s = service.create("tester", null, "legacy");
        String legacy = "[{\"role\":\"user\",\"content\":\"保留\"},123]";
        s.setMessageFormat(0); s.setTranscript(legacy); repo.saveAndFlush(s);
        assertThrows(BizException.class, () -> service.appendMessage(s.getId(), new AgentLoop.Msg("user", "新消息")));
        assertTrue(messageRepo.findBySessionIdOrderBySeqAsc(s.getId()).isEmpty());
        var unchanged = repo.findById(s.getId()).orElseThrow();
        assertEquals(0, unchanged.getMessageFormat()); assertEquals(legacy, unchanged.getTranscript());
        unchanged.setTranscript("[{\"role\":\"user\",\"content\":\"保留\"}]"); repo.saveAndFlush(unchanged);
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "新消息"));
        assertEquals(2, messageRepo.findBySessionIdOrderBySeqAsc(s.getId()).size());
    }

    @Test
    void appendingNewFormatNeverLoadsOrUpdatesTheLegacyTranscriptColumn() {
        AgentSession s = service.create("tester", null, "new");
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "第一条"));
        SessionSqlCapture.SQL.clear();
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "第二条"));
        String sql = String.join("\n", SessionSqlCapture.SQL).toLowerCase(java.util.Locale.ROOT);
        assertTrue(sql.contains("agent_message"));
        assertFalse(sql.contains("transcript"), sql);
    }

    @Test
    void messageCursorKeepsOrderWhenMessagesAreAppendedBetweenPages() {
        AgentSession s = service.create("tester", null, "pages");
        for (int i = 0; i < 7; i++) service.appendMessage(s.getId(), new AgentLoop.Msg("user", "消息" + i));
        var recent = service.viewMessagePage(s.getId(), null);
        assertEquals("3", recent.nextBefore());
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "后来追加"));
        var older = service.viewMessagePage(s.getId(), Long.valueOf(recent.nextBefore()));
        assertEquals(null, older.nextBefore());
        var joined = new java.util.ArrayList<>(older.messages()); joined.addAll(recent.messages());
        assertEquals(7, joined.size());
        for (int i = 0; i < 7; i++) assertEquals("消息" + i, ((java.util.Map<?, ?>) joined.get(i)).get("content"));
        assertEquals(8, service.viewMessages(s.getId()).size());
    }

    @Test
    void cursorContinuesAcrossLegacyMigration() {
        AgentSession s = service.create("tester", null, "legacy pages");
        s.setMessageFormat(0);
        s.setTranscript("[{\"role\":\"user\",\"content\":\"0\"},{\"role\":\"user\",\"content\":\"1\"},{\"role\":\"user\",\"content\":\"2\"},{\"role\":\"user\",\"content\":\"3\"},{\"role\":\"user\",\"content\":\"4\"}]");
        repo.saveAndFlush(s);
        var recent = service.viewMessagePage(s.getId(), null);
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "new"));
        var older = service.viewMessagePage(s.getId(), Long.valueOf(recent.nextBefore()));
        assertEquals("0", ((java.util.Map<?, ?>) older.messages().getFirst()).get("content"));
        assertEquals(null, older.nextBefore());
    }

    @Test
    void deletingSessionAlsoRemovesItsMessageRows() {
        AgentSession s = service.create("tester", null, "delete");
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "消息"));
        service.delete(s.getId());
        assertTrue(messageRepo.findBySessionIdOrderBySeqAsc(s.getId()).isEmpty());
        assertTrue(repo.findById(s.getId()).isEmpty());
    }

    @Test
    void auditSummaryProjectionNeverSelectsTranscript() {
        service.create("summary-test", null, "summary");
        SessionSqlCapture.SQL.clear();
        org.springframework.data.jpa.domain.Specification<AgentSession> spec = (root, query, cb) -> cb.equal(root.get("createdBy"), "summary-test");
        var page = repo.findBy(spec, query -> query.as(SessionRepositories.AuditSessionSummary.class)
            .page(org.springframework.data.domain.PageRequest.of(0, 10)));
        assertEquals(1, page.getTotalElements());
        assertEquals("summary", page.getContent().getFirst().getTitle());
        String sql = String.join("\n", SessionSqlCapture.SQL).toLowerCase(java.util.Locale.ROOT);
        assertFalse(sql.contains("transcript"), sql);
    }

    @Test
    void pagedNewFormatAvoidsReadingRetainedLegacyTranscript() {
        AgentSession s = service.create("tester", null, "page");
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "消息"));
        SessionSqlCapture.SQL.clear();
        assertEquals("tester", service.requireSummary(s.getId()).getCreatedBy());
        assertEquals(1, service.viewMessagePage(s.getId(), null).messages().size());
        String sql = String.join("\n", SessionSqlCapture.SQL).toLowerCase(java.util.Locale.ROOT);
        assertFalse(sql.contains("transcript"), sql);
    }

    @Test
    void unknownFutureFormatDoesNotExposeStaleLegacyHistory() {
        AgentSession s = service.create("tester", null, "future");
        s.setMessageFormat(2); s.setTranscript("[{\"role\":\"user\",\"content\":\"旧数据\"}]"); repo.saveAndFlush(s);
        assertThrows(BizException.class, () -> service.viewMessages(s.getId()));
        assertThrows(BizException.class, () -> service.viewMessagePage(s.getId(), null));
        assertThrows(BizException.class, () -> service.appendMessage(s.getId(), new AgentLoop.Msg("user", "新数据")));
    }

    @Test
    void auditPagesPreserveRedactionAndOriginalAuditFields() {
        AgentSession s = service.create("tester", null, "audit");
        for (int i = 0; i < 4; i++) service.appendMessage(s.getId(), new AgentLoop.Msg("user", "q" + i));
        AgentLoop.Msg tool = AgentLoop.Msg.tool("call-1", "password=example-secret");
        tool.images = List.of("image-is-not-an-audit-field");
        service.appendMessage(s.getId(), tool);
        var recent = service.auditMessagePage(s.getId(), null);
        assertEquals("1", recent.nextBefore());
        var toolRow = recent.messages().getLast();
        assertEquals("call-1", toolRow.get("toolCallId"));
        assertFalse(toolRow.toString().contains("example-secret"));
        assertFalse(toolRow.containsKey("images"));
        assertEquals("q0", service.auditMessagePage(s.getId(), 1L).messages().getFirst().get("content"));
    }

    // ==================== 历史上限 ====================

    @Test
    void toMessages_exceedingHistoryLimit_keepsOnlyMostRecent() {
        agentProps.setMaxHistoryMessages(5);
        AgentSession s = service.create("tester", 1L, "问题");
        for (int i = 0; i < 8; i++) {
            service.appendMessage(s.getId(), new AgentLoop.Msg("user", "m" + i));
        }

        List<AgentLoop.Msg> msgs = service.toMessages(s.getId(), 1L);

        assertEquals(6, msgs.size(), "应为 1 条 system + 最近 5 条，共 6 条");
        assertEquals("system", msgs.get(0).role);
        // 丢弃最早的三条，保留 m3~m7
        for (int i = 0; i < 5; i++) {
            assertEquals("m" + (i + 3), msgs.get(i + 1).content,
                "应保留最近的消息，实际第 " + (i + 1) + " 条不是 m" + (i + 3));
        }
    }

    /**
     * 裁剪点落在 tool 消息上时必须跳过它。
     *
     * <p>tool 消息的父 assistant（带 tool_calls）已被裁掉，OpenAI 兼容接口会直接 400，
     * 表现为"这个会话聊久了突然坏了"。
     */
    @Test
    void toMessages_trimBoundaryOnToolMessage_skipsOrphanTool() {
        agentProps.setMaxHistoryMessages(4);
        AgentSession s = service.create("tester", 1L, "问题");

        // 拼一个标准的两轮工具调用序列：
        // [user, assistant(tool_calls), tool, user, assistant(tool_calls), tool]
        // 裁掉前 2 条后，切点正好落在第 3 条 tool 上。
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "q1"));
        AgentLoop.Msg a1 = new AgentLoop.Msg("assistant", null);
        a1.toolCallsJson = "[{\"id\":\"c1\",\"function\":{\"name\":\"exec_command\"}}]";
        service.appendMessage(s.getId(), a1);
        AgentLoop.Msg t1 = new AgentLoop.Msg("tool", "退出码：0");
        t1.toolCallId = "c1";
        service.appendMessage(s.getId(), t1);
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "q2"));
        AgentLoop.Msg a2 = new AgentLoop.Msg("assistant", null);
        a2.toolCallsJson = "[{\"id\":\"c2\",\"function\":{\"name\":\"exec_command\"}}]";
        service.appendMessage(s.getId(), a2);
        AgentLoop.Msg t2 = new AgentLoop.Msg("tool", "退出码：0");
        t2.toolCallId = "c2";
        service.appendMessage(s.getId(), t2);

        List<AgentLoop.Msg> msgs = service.toMessages(s.getId(), 1L);

        assertEquals("system", msgs.get(0).role);
        assertFalse("tool".equals(msgs.get(1).role),
            "裁剪后的首条不能是孤儿 tool（它的父 assistant 已被裁掉），实际=" + msgs.get(1).role);
        assertEquals("q2", msgs.get(1).content, "应从下一条完整消息开始");
        // 被裁掉的是最初那条 tool；后面的 tool 仍然保留（它有对应的 assistant）
        assertEquals("tool", msgs.get(msgs.size() - 1).role);
    }

    /** 末尾孤儿 assistant（上一轮在工具结果写回前崩了）要补占位结果，否则下一次提问 400 */
    @Test
    void toMessages_trailingOrphanAssistant_getsPlaceholderToolResult() {
        AgentSession s = service.create("tester", 1L, "问题");
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "重启 nginx"));
        AgentLoop.Msg orphan = new AgentLoop.Msg("assistant", null);
        orphan.toolCallsJson = "[{\"id\":\"cx\",\"function\":{\"name\":\"exec_command\"}}]";
        service.appendMessage(s.getId(), orphan);   // 没有对应的 tool 结果

        List<AgentLoop.Msg> msgs = service.toMessages(s.getId(), 1L);

        assertEquals("tool", msgs.get(msgs.size() - 1).role,
            "末尾带 tool_calls 的 assistant 后应有占位的 tool 结果");
        assertEquals("cx", msgs.get(msgs.size() - 1).toolCallId);
    }

    // ==================== 删除与不存在 ====================

    @Test
    void delete_removesSession() {
        AgentSession s = service.create("tester", 1L, "问题");

        service.delete(s.getId());

        assertTrue(repo.findById(s.getId()).isEmpty(), "删除后库里不应再有这条会话");
    }

    @Test
    void require_unknownId_throws404() {
        BizException e = assertThrows(BizException.class, () -> service.require(999999L));

        assertEquals(404, e.getCode(), "查不到会话应返回 404 而不是 500");
    }

    @Test
    void delete_unknownId_throws404() {
        BizException e = assertThrows(BizException.class, () -> service.delete(999999L));

        assertEquals(404, e.getCode());
    }

    // ==================== 「全部主机」模式 ====================

    /**
     * 批量范围的会话（host_id 为空）要在提示词里说清三件事：
     * 当前范围是全部主机，但批量工具只读，变更必须明确单台目标。
     */
    @Test
    void toMessages_batchScope_guidesBatchToolAndKeepsDangerousGate() {
        AgentSession s = service.create("tester", null, "把三台机器的 nginx 都重启一下");
        service.appendMessage(s.getId(),
            new AgentLoop.Msg("user", "把三台机器的 nginx 都重启一下"));

        List<AgentLoop.Msg> msgs = service.toMessages(s.getId(), null);

        assertEquals("system", msgs.get(0).role);
        String sys = msgs.get(0).content;
        assertTrue(sys.contains("全部主机"), "要写明当前是全部主机范围");
        assertTrue(sys.contains("exec_on_multiple_hosts"), "批量要引导到批量工具");
        assertTrue(sys.contains("危险命令"), "危险操作的模式差异应写明");
        assertTrue(sys.contains("批量通道只允许只读排查"));
        assertFalse(sys.contains("一次确认覆盖全部目标主机"));
    }

    // ==================== 记忆注入：每轮都要有 ====================

    @Autowired UserRepositories.UserRepo userRepo;
    @Autowired MemoryRepositories.UserMemoryRepo userMemoryRepo;
    @Autowired com.aiops.config.SystemConfigService memoryConfig;
    private String previousMemoryMode;

    @org.junit.jupiter.api.AfterEach
    void restoreMemoryMode() {
        if (previousMemoryMode != null) memoryConfig.set(com.aiops.config.SystemConfigService.KEY_DEPLOYMENT_MODE, previousMemoryMode);
    }

    @Test
    void toMessages_injectsMemoryOnEveryTurn() {
        previousMemoryMode = memoryConfig.deploymentMode();
        memoryConfig.set(com.aiops.config.SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        userRepo.findByUsername("mem-tester").ifPresent(userRepo::delete);
        SysUser u = new SysUser();
        u.setUsername("mem-tester");
        u.setPassword("x");
        u.setRole("USER");
        u.setStatus(1);
        userRepo.save(u);

        UserMemory m = new UserMemory();
        m.setUserId(u.getId());
        m.setContent("测试记忆标记 7391");
        m.setEnabled(1);
        userMemoryRepo.save(m);

        AgentSession s = service.create("mem-tester", null, "第一问");
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "第一问"));

        List<AgentLoop.Msg> first = service.toMessages(s.getId(), null);
        assertTrue(first.get(0).content.contains("测试记忆标记 7391"),
            "首轮应注入用户记忆");

        service.appendMessage(s.getId(), new AgentLoop.Msg("assistant", "答"));
        service.appendMessage(s.getId(), new AgentLoop.Msg("user", "第二问"));

        List<AgentLoop.Msg> second = service.toMessages(s.getId(), null);
        assertTrue(second.get(0).content.contains("测试记忆标记 7391"),
            "第二轮也必须重新注入：用户中途新增/修改的记忆要能立刻生效");

        AtomicInteger count = new AtomicInteger();
        service.toMessages(s.getId(), null, count::set);
        assertTrue(count.get() >= 1, "应回报注入的记忆条数，供界面提示");

        AgentSession material = service.create("mem-tester", 1L, null, "解读", TaskMode.MATERIAL);
        AgentLoop.Msg question = new AgentLoop.Msg("user", "选中的日志");
        question.images = List.of("旧会话图片");
        service.appendMessage(material.getId(), question);
        service.appendMessage(material.getId(), AgentLoop.Msg.tool("legacy", "旧工具输出"));
        List<AgentLoop.Msg> textOnly = service.toMessages(material.getId(), 1L, count::set);
        assertEquals(0, count.get());
        assertFalse(textOnly.getFirst().content.contains("测试记忆标记 7391"));
        assertEquals(2, textOnly.size());
        assertEquals("选中的日志", textOnly.getLast().content);
        assertNull(textOnly.getLast().images);
    }

    /** 召唤专家后，系统提示词换成这位专家的人格，并明确「这次你亲自查」。 */
    @Test
    void summonedExpertTakesOverSystemPrompt() {
        AgentSession s = service.create("alice", null, "查看容器情况");
        service.setActiveExpert(s.getId(), "container");

        String sys = service.toMessages(s.getId(), null).get(0).content;
        assertTrue(sys.contains("容器方向的运维专家"), "应当带上名片里的人格：" + sys.substring(0, Math.min(200, sys.length())));
        assertTrue(sys.contains("专家接管模式"), "应当说明这次由专家亲自执行");
        assertTrue(sys.contains("只读诊断"), "平台的安全规则不能因为换了人格而消失");
    }

    /** 清除召唤后回到默认人格。 */
    @Test
    void clearingExpertRestoresDefaultPersona() {
        AgentSession s = service.create("alice", null, "查看容器情况");
        service.setActiveExpert(s.getId(), "container");
        service.setActiveExpert(s.getId(), null);

        String sys = service.toMessages(s.getId(), null).get(0).content;
        assertFalse(sys.contains("专家接管模式"), "清除后不应再是专家人格");
        assertTrue(sys.contains("你是一个服务器运维助手"), "应当回到默认人格");
    }

    /** 名片被删除或改名后不能把会话卡死，退回默认人格。 */
    @Test
    void unknownExpertFallsBackToDefaultPersona() {
        AgentSession s = service.create("alice", null, "查看容器情况");
        service.setActiveExpert(s.getId(), "no-such-expert");

        String sys = service.toMessages(s.getId(), null).get(0).content;
        assertTrue(sys.contains("你是一个服务器运维助手"), "未知专家应退回默认人格");
    }
}
