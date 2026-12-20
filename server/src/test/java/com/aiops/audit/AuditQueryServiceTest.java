package com.aiops.audit;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.repo.AuditRepositories;
import com.aiops.common.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审计查询服务的作用域过滤与筛选测试。
 *
 * <h3>为什么必须接真库（@SpringBootTest）</h3>
 * 作用域与筛选是用 JPA Specification 拼出来的 SQL 条件，只有真的跑一遍
 * 才知道它到底过滤掉了什么。用 mock 的 repository 测这个，等于把最该测的
 * 那一步测没了 —— 跟 AgentSessionServiceTest 是同一个理由。
 */
@SpringBootTest
@ActiveProfiles("test")
class AuditQueryServiceTest {

    @Autowired AuditQueryService service;
    @Autowired AuditRepositories.AuditRepo repo;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;

    @Test
    void truncatingFractionalSecondsNeverChangesTheStoredDigest() {
        var audit = new CommandAudit();
        var random = new java.util.Random(108);
        for (int i = 0; i < 256; i++) {
            var instant = java.time.Instant.ofEpochSecond(random.nextInt(2_000_000_000), random.nextInt(1_000_000_000));
            audit.setCreatedAt(instant);
            String hash = AuditQueryService.chainHash("previous", audit);
            audit.setCreatedAt(instant.truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
            assertEquals(hash, AuditQueryService.chainHash("previous", audit));
            audit.setCreatedAt(instant.plusSeconds(1));
            org.junit.jupiter.api.Assertions.assertNotEquals(hash, AuditQueryService.chainHash("previous", audit));
        }
    }

    @BeforeEach
    void clean() {
        repo.deleteAll();
    }

    private CommandAudit seed(String operator, String command, String source,
                              boolean allowed, String rejectReason) {
        CommandAudit a = new CommandAudit();
        a.setHostId(1L);
        a.setOperator(operator);
        a.setCommand(command);
        a.setSource(source);
        a.setAllowed(allowed ? 1 : 0);
        a.setRejectReason(rejectReason);
        a.setExitCode(allowed ? Integer.valueOf(0) : null);
        a.setDurationMs(10);
        return repo.save(a);
    }

    private static AuditQueryService.Filters filters(String result, String source,
                                                     String operator, String keyword) {
        return new AuditQueryService.Filters(result, source, null, operator, keyword, null, null);
    }

    // ==================== 作用域过滤（本设计的核心）====================

    /**
     * 核心用例：普通用户即使显式传 operator=别人，也只能看到自己的记录。
     *
     * <p>若 {@code AuditQueryService.scope()} 的非管理员分支不做过滤，本用例应失败。
     */
    @Test
    void normalUser_cannotSeeOthers_evenWhenAskingForThem() {
        seed("alice", "df -h", CommandAudit.SOURCE_MANUAL, true, null);
        seed("bob", "rm -rf /tmp/x", CommandAudit.SOURCE_MANUAL, false, "危险命令");

        AuditQueryService.AuditPage page = service.query("alice", false,
            filters("all", "all", "bob", null), 0, 20);

        assertEquals(1, page.getTotal(), "普通用户不该看到 bob 的记录");
        assertEquals("alice", page.getItems().get(0).getOperator());
    }

    @Test
    void admin_seesEverything_andCanFilterByOperator() {
        seed("alice", "df -h", CommandAudit.SOURCE_MANUAL, true, null);
        seed("bob", "free -m", CommandAudit.SOURCE_MANUAL, true, null);

        assertEquals(2, service.query("root", true,
            AuditQueryService.Filters.none(), 0, 20).getTotal());

        AuditQueryService.AuditPage onlyBob = service.query("root", true, filters("all", "all", "bob", null), 0, 20);
        assertEquals(1, onlyBob.getTotal());
        assertEquals("bob", onlyBob.getItems().get(0).getOperator());
    }

    // ==================== 筛选维度 ====================

    @Test
    void filters_resultAndSource() {
        seed("alice", "df -h", CommandAudit.SOURCE_AGENT, true, null);
        seed("alice", "rm -rf /", CommandAudit.SOURCE_AGENT, false, "删除系统目录");
        seed("alice", "free -m", CommandAudit.SOURCE_MANUAL, true, null);

        assertEquals(1, service.query("alice", false,
            filters("blocked", "all", null, null), 0, 20).getTotal());
        assertEquals(2, service.query("alice", false,
            filters("all", "AGENT", null, null), 0, 20).getTotal());
        assertEquals(1, service.query("alice", false,
            filters("all", "MANUAL", null, null), 0, 20).getTotal());
        // result=allowed 口径更窄：只数真的跑成的
        assertEquals(2, service.query("alice", false,
            filters("allowed", "all", null, null), 0, 20).getTotal());
    }

    /**
     * 关键词是数据，不是查询语法。
     *
     * <p>若不转义，搜 "%" 会命中<b>全部</b>记录（LIKE 通配符），
     * 搜 "_" 会命中任意单字符 —— 用户看到的是「搜什么都能搜到」。
     */
    @Test
    void keyword_isTreatedAsData_notAsWildcard() {
        seed("alice", "df -h", CommandAudit.SOURCE_MANUAL, true, null);
        seed("alice", "echo 100%", CommandAudit.SOURCE_MANUAL, true, null);
        seed("alice", "ls_thing", CommandAudit.SOURCE_MANUAL, true, null);

        assertEquals(1, service.query("alice", false,
                filters("all", "all", null, "%"), 0, 20).getTotal(),
            "百分号只该命中真的含 % 的那条");
        assertEquals(1, service.query("alice", false,
                filters("all", "all", null, "_"), 0, 20).getTotal(),
            "下划线只该命中真的含下划线的那条");
    }

    // ==================== 统计口径 ====================

    @Test
    void stats_respectScope_andSplitBlockedFromOperatorRejected() {
        seed("alice", "df -h", CommandAudit.SOURCE_AGENT, true, null);
        seed("alice", "rm -rf /", CommandAudit.SOURCE_AGENT, false, "删除系统目录（硬拒绝）");
        seed("alice", "reboot", CommandAudit.SOURCE_AGENT, false,
            CommandAudit.REASON_OPERATOR_REJECTED_PREFIX + "现在不能重启");
        seed("bob", "free -m", CommandAudit.SOURCE_MANUAL, true, null);

        AuditQueryService.Stats alice = service.stats("alice", false);
        assertEquals(3, alice.getTotal());
        assertEquals(1, alice.getBlocked(), "拦下 = 被系统拦的，不含操作者拒执行");
        assertEquals(1, alice.getOperatorRejected());
        assertEquals(3, alice.getAgent());
        assertEquals(0, alice.getManual());
        // 划分检查：拦下 + 操作者拒执行 == 所有没跑成的
        assertEquals(2, alice.getBlocked() + alice.getOperatorRejected());

        assertEquals(4, service.stats("root", true).getTotal(), "管理员口径是全部");
    }

    /**
     * 边界：allowed=0 但 reject_reason 为 NULL 的记录，必须计入「拦下」。
     *
     * <p>这是 SQL 三值逻辑：{@code NOT (reject_reason LIKE 'x%')} 在
     * reject_reason 为 NULL 时结果是 NULL 而不是 true，那条记录就会
     * 既不算「拦下」也不算「操作者拒执行」，从统计里凭空消失。
     */
    @Test
    void stats_nullRejectReason_stillCountsAsBlocked() {
        seed("alice", "kill -9 1", CommandAudit.SOURCE_AGENT, false, null);

        AuditQueryService.Stats s = service.stats("alice", false);
        assertEquals(1, s.getBlocked());
        assertEquals(0, s.getOperatorRejected());
    }

    // ==================== 详情归属 ====================

    @Test
    void detail_deniesOthersRecord_butAdminCanRead() {
        CommandAudit bob = seed("bob", "df -h", CommandAudit.SOURCE_MANUAL, true, null);

        BizException ex = assertThrows(BizException.class,
            () -> service.requireOne("alice", false, bob.getId()));
        assertEquals(403, ex.getCode());

        assertEquals(bob.getId(), service.requireOne("root", true, bob.getId()).getId());
    }

    @Test
    void pageSize_isCappedAtHundred() {
        AuditQueryService.AuditPage page = service.query("alice", false, AuditQueryService.Filters.none(), 0, 5000);
        assertEquals(100, page.getSize());
    }

    // ==================== 哈希链 ====================

    /**
     * 写入后立刻校验：哈希必须经得起「内存 → 数据库 → 回读重算」的往返。
     *
     * <p>回归背景：created_at 列是 DATETIME（秒精度），写入时曾直接拿带毫秒的
     * Instant 参与哈希，落库截掉毫秒后回读重算必不一致 —— 每条记录都被误报篡改。
     */
    @ParameterizedTest
    @ValueSource(longs = {0L, 5L, 999L, 1000L, 1001L})
    void chain_writeThenVerify_roundTripsThroughDatabase(long duration) {
        service.record(1L, "alice", "df -h", CommandAudit.SOURCE_AGENT, true, null, 0, "ok", null, duration);
        service.record(1L, "alice", "free -m", CommandAudit.SOURCE_AGENT, true, null, 0, null, null, 3);

        java.util.Map<String, Object> out = service.verifyChain(100);
        assertEquals(Boolean.TRUE, out.get("valid"),
            () -> "写后即校验必须通过：" + out.get("message"));
        assertEquals(2, out.get("checked"));
        assertEquals(2L, out.get("totalChained"));
    }

    @Test
    void concurrentWriterCommitsWhileHighRiskAlertIsBlockedAndThenThrows() throws Exception {
        var alerts = org.mockito.Mockito.mock(com.aiops.security.SecurityAlertService.class);
        var writer = chainedWriter(repo);
        writer.setSecurityAlerts(alerts);
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            assertEquals(1L, repo.count(), "审计应先提交再告警");
            entered.countDown();
            await(release);
            throw new IllegalStateException("alert unavailable");
        }).when(alerts).notifyHighRisk("alice", null, "blocked", "硬拒绝");

        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> writer.record(null, "alice", "blocked", CommandAudit.SOURCE_MANUAL,
                false, "硬拒绝", null, null, null, 0));
            try {
                await(entered);
                var second = pool.submit(() -> append(writer, "second")).get(5, java.util.concurrent.TimeUnit.SECONDS);
                assertNotNull(second.getPrevHash());
                assertEquals(true, service.verifyChain(100).get("valid"));
            } finally {
                release.countDown();
            }
            assertNotNull(first.get(5, java.util.concurrent.TimeUnit.SECONDS));
        }
    }

    @Test
    void failedPredecessorCommitCannotLeakHashToConcurrentWriter() throws Exception {
        var writes = org.mockito.Mockito.mock(AuditRepositories.AuditRepo.class,
            org.mockito.AdditionalAnswers.delegatesTo(repo));
        var writer = chainedWriter(writes);
        var root = append(writer, "root");
        var beforeRollback = new java.util.concurrent.CountDownLatch(1);
        var allowRollback = new java.util.concurrent.CountDownLatch(1);
        org.mockito.Mockito.doAnswer(invocation -> {
            CommandAudit row = invocation.getArgument(0);
            var saved = repo.saveAndFlush(row);
            if ("rollback".equals(row.getCommand())) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void beforeCommit(boolean readOnly) {
                            beforeRollback.countDown();
                            await(allowRollback);
                            throw new IllegalStateException("rollback fixture");
                        }
                    });
            }
            return saved;
        }).when(writes).save(org.mockito.ArgumentMatchers.any(CommandAudit.class));

        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var failed = pool.submit(() -> assertThrows(IllegalStateException.class, () -> append(writer, "rollback")));
            var waiting = new java.util.concurrent.CountDownLatch(1);
            try {
                await(beforeRollback);
                var second = pool.submit(() -> { waiting.countDown(); return append(writer, "after"); });
                await(waiting);
                assertThrows(java.util.concurrent.TimeoutException.class,
                    () -> second.get(100, java.util.concurrent.TimeUnit.MILLISECONDS));
                allowRollback.countDown();
                assertEquals(root.getEntryHash(), second.get(5, java.util.concurrent.TimeUnit.SECONDS).getPrevHash());
            } finally {
                allowRollback.countDown();
            }
            failed.get(5, java.util.concurrent.TimeUnit.SECONDS);
        }
        assertEquals(2L, repo.count());
        assertEquals(true, service.verifyChain(100).get("valid"));
    }

    private AuditQueryService chainedWriter(AuditRepositories.AuditRepo writes) {
        var writer = new AuditQueryService(writes);
        writer.setTransactionManager(transactionManager);
        var config = org.mockito.Mockito.mock(com.aiops.config.SystemConfigService.class);
        org.mockito.Mockito.when(config.fortressAuditChain()).thenReturn(true);
        writer.setConfig(config);
        return writer;
    }

    private static CommandAudit append(AuditQueryService writer, String text) {
        return writer.record(null, "alice", text, CommandAudit.SOURCE_MANUAL, true, null, 0, null, null, 0);
    }

    private static void await(java.util.concurrent.CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    @Test
    void commandAndReasonAreRedactedBeforePersistence() {
        CommandAudit row = service.record(1L, "alice", "client --password synthetic-secret",
            CommandAudit.SOURCE_MANUAL, false, "token=synthetic-token", null, null, null, 0);
        assertTrue(!row.getCommand().contains("synthetic-secret"));
        assertTrue(!row.getRejectReason().contains("synthetic-token"));
    }

    /** 参与哈希的时间戳必须是整秒，否则在秒精度的 DATETIME 列上活不过回读。 */
    @Test
    void chain_timestampIsTruncatedToSeconds_beforeHashing() {
        CommandAudit a = service.record(1L, "alice", "df -h", CommandAudit.SOURCE_AGENT, true, null, 0, null, null, 5);
        assertEquals(0, a.getCreatedAt().toEpochMilli() % 1000,
            "createdAt 入链前必须截断到整秒（列是 DATETIME 秒精度）");
        assertEquals(AuditQueryService.chainHash(a.getPrevHash(), a), a.getEntryHash());
    }

    /** 校验的是「最新的 N 条」：limit 小于总量时，窗口应落在 id 最大的记录上且自洽通过。 */
    @Test
    void chain_verifyChecksNewestWindow() {
        for (int i = 0; i < 3; i++) {
            service.record(1L, "alice", "cmd-" + i, CommandAudit.SOURCE_AGENT, true, null, 0, null, null, 1);
        }

        java.util.Map<String, Object> out = service.verifyChain(2);
        assertEquals(Boolean.TRUE, out.get("valid"), () -> String.valueOf(out.get("message")));
        assertEquals(2, out.get("checked"), "窗口条数应等于 limit");
        assertEquals(3L, out.get("totalChained"));
        assertTrue(((String) out.get("note")).contains("未校验"), "部分覆盖时 note 应说明有记录未校验");
    }

    @Test
    void chainVerificationDoesNotOverlapTheLastPartialPage() {
        for (int i = 0; i < 403; i++)
            service.record(1L, "alice", "cmd-" + i, CommandAudit.SOURCE_MANUAL, true, null, 0, null, null, 1);
        for (int limit : java.util.List.of(199, 200, 201, 401)) {
            var result = service.verifyChain(limit);
            assertEquals(true, result.get("valid"));
            assertEquals(limit, result.get("checked"));
        }
    }

    /** 被改过的记录必须被校验发现：绕过 record() 直接改库里的命令原文。 */
    @Test
    void chain_detectsTamperedRow() {
        service.record(1L, "alice", "df -h", CommandAudit.SOURCE_AGENT, true, null, 0, null, null, 5);
        CommandAudit row = repo.findAll().get(0);
        row.setCommand("cat /etc/shadow");
        repo.save(row);

        java.util.Map<String, Object> out = service.verifyChain(100);
        assertEquals(Boolean.FALSE, out.get("valid"));
        assertEquals(row.getId(), out.get("brokenAt"));
    }

    @Test
    void chainVersionTwoDetectsTeamChangesWhileLegacyHashRemainsCompatible() {
        CommandAudit old = new CommandAudit();
        old.setOperator("alice"); old.setCommand("uptime"); old.setSource(CommandAudit.SOURCE_AGENT);
        old.setAllowed(1); old.setDurationMs(1);
        String legacy = AuditQueryService.chainHash(null, old);
        old.setTeamId(42L);
        assertEquals(legacy, AuditQueryService.chainHash(null, old), "旧版哈希不能因新增字段改变");
        old.setHashVersion(2);
        String current = AuditQueryService.chainHash(null, old);
        old.setTeamId(43L);
        assertTrue(!current.equals(AuditQueryService.chainHash(null, old)), "新链应保护团队归属");
    }

    @Test
    void oldAndNewChainEntriesVerifyTogether() {
        CommandAudit old = new CommandAudit();
        old.setOperator("alice"); old.setCommand("uptime"); old.setSource(CommandAudit.SOURCE_AGENT);
        old.setAllowed(1); old.setDurationMs(1);
        old.setCreatedAt(java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
        old.setEntryHash(AuditQueryService.chainHash(null, old));
        repo.saveAndFlush(old);
        service.recordWithTeam(1L, 42L, "alice", "df -h", CommandAudit.SOURCE_AGENT,
            true, null, 0, "ok", null, 1);
        var result = service.verifyChain(100);
        assertEquals(Boolean.TRUE, result.get("valid"));
        assertEquals(2, result.get("checked"));
    }
}
