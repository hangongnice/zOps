package com.aiops.memory;

import com.aiops.common.BizException;
import com.aiops.repo.MemoryRepositories;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
class FaultMemoryPrivacyIntegrationTest {
    @Autowired FaultMemoryService service;
    @Autowired MemoryRepositories.FaultMemoryRepo repo;

    @Autowired MemoryHistoryService history;
    @Autowired MemoryRepositories.MemoryEventRepo events;
    @Autowired com.aiops.repo.SessionRepositories.SessionRepo sessions;
    @Autowired com.aiops.repo.SessionRepositories.SessionEventRepo sessionEvents;
    @Autowired org.springframework.transaction.support.TransactionTemplate transaction;
    @Autowired tools.jackson.databind.ObjectMapper mapper;

    @Test void reportlessTurnCreatesARealDraftAndCanBeRecalledOnlyAfterVerification() {
        var scope = new MemoryScopeService.Scope(7217L,null);
        var scopes = org.mockito.Mockito.mock(MemoryScopeService.class);
        var llm = org.mockito.Mockito.mock(com.aiops.llm.LlmClient.class);
        var learning = new MemoryLearningService(llm,mapper,scopes,service,history,repo,events,sessionEvents,transaction);
        var journal = new SessionMemoryReviews(sessionEvents,sessions,learning,scopes,transaction,mapper,Runnable::run);
        var session = new com.aiops.agent.AgentSession();
        session.setCreatedBy("qa-memory"); session.setTitle("工作区故障"); session.setHostId(33L);
        session.setTaskMode("DIAGNOSE"); session.setTranscript("[]"); sessions.saveAndFlush(session);
        long sid = session.getId();
        org.mockito.Mockito.when(scopes.forAgent("qa-memory",33L,null,sid)).thenReturn(java.util.Optional.of(scope));
        addEvent(sid,"MemoryReviewStarted","{}");
        addEvent(sid,"ToolCall","{\"callId\":\"c\",\"readOnly\":true,\"command\":\"df -h\"}");
        long observed = addEvent(sid,"ToolResult","{\"callId\":\"c\",\"ok\":true,\"exitCode\":0,\"stdout\":\"/data 100%\"}");
        org.mockito.Mockito.when(llm.chat(org.mockito.ArgumentMatchers.anyList())).thenReturn(
            "{\"learn\":true,\"symptom\":\"文件写入失败\",\"rootCause\":\"数据分区已满\",\"steps\":\"检查分区\",\"evidence\":\"/data 100%\",\"confirmed\":true,\"evidenceIds\":["+observed+"]}");
        journal.submit("qa-memory",33L,sid,"写入失败",null);
        var result = repo.findByOwnerIdOrderByUpdatedAtDesc(scope.userId()).getFirst();
        assertEquals(0,result.getEnabled());
        assertEquals(0,result.getVerified());
        assertEquals(result.getId(),events.findByMemoryIdOrderByIdDesc(result.getId(),
            org.springframework.data.domain.PageRequest.of(0,5)).getFirst().memoryId);
        assertEquals("RECORDED",journal.recent("qa-memory",scope).getFirst().status());
        assertTrue(journal.recent("qa-memory",new MemoryScopeService.Scope(7218L,null)).isEmpty());
        service.verifyCase(result.getId(),scope.userId(),"核对现场数据分区容量与应用恢复结果");
        assertEquals(1,repo.findById(result.getId()).orElseThrow().getEnabled());
    }

    private long addEvent(long session,String type,String payload) {
        var e=new com.aiops.agent.SessionEvent(); e.setSessionId(session); e.setEventType(type); e.setPayload(payload);
        return sessionEvents.saveAndFlush(e).getId();
    }

    @Test void keywordCandidatesApplyHostOwnerAndActiveStatusBeforeTheLimit() {
        var owner = new MemoryScopeService.Scope(7151L, null);
        var general = service.addManual(7151L, "磁盘空间", "日志轮转", "", "");
        var here = service.remember(12L, 32L, "磁盘只读", "文件系统", "", "mount", 7151L).orElseThrow();
        service.verifyCase(here.getId(), 7151L, "在目标主机复查了挂载状态与可用容量");
        service.remember(12L, 32L, "磁盘待复核", "写入失败", "", "mount", 7151L);
        var disabled = service.addManual(7151L, "磁盘停用", "历史状态", "", "");
        service.setEnabled(disabled.getId(), false, 7151L);
        service.addManual(7152L, "磁盘空间", "其他账号", "", "");
        for (int i = 0; i < 21; i++) {
            var other = service.remember(12L, 33L, "其他主机磁盘" + i, "只读", "", "mount", 7151L).orElseThrow();
            service.verifyCase(other.getId(), 7151L, "在另一台主机复查了挂载状态与可用容量");
        }

        assertEquals(java.util.List.of(here.getId(), general.getId()),
            service.candidates(owner, 32L, true).stream().map(FaultMemory::getId).toList());
        assertEquals(java.util.List.of(general.getId()),
            service.candidates(owner, null, true).stream().map(FaultMemory::getId).toList());
        assertEquals(20, service.candidates(owner, 33L, true).size());
    }

    @Test void experienceIsInvisibleAndUnmanageableByOthers() {
        FaultMemory m = service.remember(9L, 7L, "private disk fault", "logs filled disk",
            "truncate", "df -h", 7001L).orElseThrow();
        assertEquals(0, m.getEnabled());
        assertEquals(0, m.getVerified());

        assertTrue(service.listOwned(7002L).isEmpty());
        assertEquals(1, service.listOwned(7001L).size());

        assertThrows(BizException.class, () -> service.setEnabled(m.getId(), true, 7002L));
        assertThrows(BizException.class, () -> service.verifyCase(m.getId(), 7002L,
            "checked disk usage and health endpoint"));
        assertThrows(BizException.class, () -> service.delete(m.getId(), 7002L));
    }

    @Test void verifiedExperienceIsInvisibleToOthers() {
        FaultMemory m = service.remember(9L, 7L, "owner scoped fault", "root cause here",
            "cmd", "df -h", 7001L).orElseThrow();
        service.verifyCase(m.getId(), 7001L, "checked disk usage and application health successfully");

        // H2 建不出 FULLTEXT ... WITH PARSER ngram，原生检索语句在单元测试里跑不了。
        // 这里用「按主人列出」断言归属隔离；检索语句本身由 ops/verify.sh 在真实 MySQL 上验。
        assertEquals(1, service.listOwned(7001L).size());
        assertTrue(service.listOwned(7002L).isEmpty());
    }

    @Test void identicalCasesAreScopedByOwnerAndVerifiedCaseIsNotOverwritten() {
        FaultMemory alice = service.remember(9L, 7L, "same fault", "same cause", "old fix",
            "df -h", 7001L).orElseThrow();
        FaultMemory bob = service.remember(10L, 8L, "same fault", "same cause", "other fix",
            "df -h", 7002L).orElseThrow();
        assertNotEquals(alice.getId(), bob.getId());

        service.verifyCase(alice.getId(), 7001L, "verified with actual host observations");
        service.remember(11L, 7L, "same fault", "same cause", "model guessed new fix",
            "new verify", 7001L);
        assertEquals("old fix", repo.findById(alice.getId()).orElseThrow().getFixCommand());
    }

    @Test void manualEntrySharesFingerprintSchemeWithAiEntry() {
        var manual = service.addManual(7001L, "manual case", "manual cause", "fix", "df -h");
        assertEquals(FaultMemoryService.fingerprint("7001:manual case", "manual cause"),
            manual.getFingerprint());

        var ai = service.remember(9L, 7L, "manual case", "manual cause", "ai fix", "df -h", 7001L)
            .orElseThrow();
        assertEquals(manual.getId(), ai.getId());
        assertEquals("fix", ai.getFixCommand());
    }

    @Test void manualEntryIsVisibleOnlyToItsOwner() {
        var manual = service.addManual(7001L, "manual disk full", "logs too large", "", "");
        assertEquals(1, manual.getEnabled());
        assertEquals(1, manual.getVerified());
        assertEquals(1, service.listOwned(7001L).size());
        assertTrue(service.listOwned(7002L).isEmpty());
    }

    /** 安全底线：自动沉淀同样要脱敏，落库的必须是掩码值而不是明文口令。 */
    @Test void aiRememberMasksSecretsBeforeSaving() {
        FaultMemory m = service.remember(9L, 7L,
            "login failed password=hunter2", "auth rejected password=hunter2",
            "mysql -uroot --password=Secret123", "df -h --password=Secret123", 7001L).orElseThrow();

        assertEquals("login failed password=***", m.getSymptom());
        assertEquals("auth rejected password=***", m.getRootCause());
        assertEquals("mysql -uroot --password=***", m.getFixCommand());
        assertEquals("df -h --password=***", m.getVerifyCommand());
    }

    /** 前后空白不同、内容相同的手动录入必须被拒，列表里不能出现两条一样的。 */
    @Test void duplicateContentWithSurroundingSpacesIsRejected() {
        service.addManual(7001L, "dup case", "dup cause", "", "");

        BizException e = assertThrows(BizException.class, () ->
            service.addManual(7001L, "  dup case ", " dup cause ", "", ""));
        assertTrue(e.getMessage().contains("已存在相同的故障经验"));
    }

    /** 已验证的经验被改了根因，旧说明对不上新内容：退回待验证并停用。 */
    @Test void editingContentResetsVerification() {
        FaultMemory m = service.addManual(7001L, "reset case", "old cause", "old fix", "df -h");
        service.verifyCase(m.getId(), 7001L, "checked on the real host, disk usage dropped");

        FaultMemory updated = service.updateManual(m.getId(), 7001L, "reset case", "new cause", null, null);

        assertEquals(0, updated.getVerified());
        assertEquals(0, updated.getEnabled());
        assertNull(updated.getVerificationNote());
    }

    /** 只改前后空白不算内容变化，验证状态必须原样保留。 */
    @Test void whitespaceOnlyEditKeepsVerification() {
        FaultMemory m = service.addManual(7001L, "space case", "space cause", "", "");
        service.verifyCase(m.getId(), 7001L, "checked on the real host, disk usage dropped");

        FaultMemory updated = service.updateManual(m.getId(), 7001L,
            "  space case  ", " space cause ", "", "");

        assertEquals(1, updated.getVerified());
        assertEquals(1, updated.getEnabled());
    }

    /**
     * 存量指纹是用原始入参算的：同内容重新录入要落到原行并把指纹迁到新口径，
     * 不能因为旧口径对不上就新增第二行。
     */
    @Test void rememberMigratesLegacyFingerprintInsteadOfDuplicating() {
        String rawSymptom = "legacy disk fault ";
        FaultMemory legacy = new FaultMemory();
        legacy.setOwnerId(7001L);
        legacy.setSymptom(rawSymptom.trim());
        legacy.setRootCause("legacy cause");
        legacy.setVerifyCommand("df -h");
        legacy.setFingerprint(FaultMemoryService.fingerprint("7001:" + rawSymptom, "legacy cause"));
        legacy = repo.save(legacy);

        service.remember(9L, 7L, rawSymptom, "legacy cause", "truncate", "df -h", 7001L);

        assertEquals(1, repo.findByOwnerIdOrderByUpdatedAtDesc(7001L).size());
        assertEquals(FaultMemoryService.fingerprint("7001:legacy disk fault", "legacy cause"),
            repo.findById(legacy.getId()).orElseThrow().getFingerprint());
    }
}
