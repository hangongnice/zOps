package com.aiops.memory;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.common.BizException;
import com.aiops.repo.MemoryRepositories;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FaultMemoryServiceTest {

    @Test
    void previewExplainsTheSameRankedHitsWithoutChangingThem() {
        var repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        var service = new FaultMemoryService(repo);
        var scope = new MemoryScopeService.Scope(71L, null);
        var host = 20L;
        var index = recallFixture(1L, null, "网关繁忙");
        var keyword = recallFixture(3L, host, "磁盘 502");
        var generic = recallFixture(6L, null, "磁盘只读");
        var extra = recallFixture(7L, null, "磁盘配额");
        String question = "查磁盘 502";
        when(repo.search(question, scope.userId(), null, true, host)).thenReturn(List.of(index));
        when(repo.search(question, scope.userId(), null, true, null)).thenReturn(List.of(index));
        when(repo.candidates(scope.userId(), null, host, true)).thenReturn(List.of(keyword, index, generic, extra));
        when(repo.candidates(scope.userId(), null, null, true)).thenReturn(List.of(index, generic, extra));

        var preview = service.preview(question, scope, host);
        assertEquals(List.of(index.getId(), keyword.getId(), generic.getId()),
            preview.stream().map(FaultMemoryService.RecallPreview::id).toList());
        assertEquals(List.of(index, keyword, generic), service.recall(question, scope, host));
        assertEquals("FULLTEXT", preview.getFirst().matchSource());
        assertTrue(preview.getFirst().matchedTerms().isEmpty());
        assertEquals("KEYWORD", preview.get(1).matchSource());
        assertEquals(List.of("磁盘", "502"), preview.get(1).matchedTerms());
        assertEquals(List.of(index.getId(), generic.getId(), extra.getId()),
            service.preview(question, scope, null).stream().map(FaultMemoryService.RecallPreview::id).toList());
        assertTrue(service.preview("null", scope, host).isEmpty());
        assertThrows(BizException.class, () -> service.preview(" ", scope, host));
        assertThrows(BizException.class, () -> service.preview("a".repeat(2001), scope, host));
        assertEquals(0, index.getHitCount());
        assertEquals(0, keyword.getHitCount());
        verify(repo, never()).save(any());
    }

    private FaultMemory recallFixture(long id, Long hostId, String symptom) {
        var memory = new FaultMemory();
        memory.setId(id);
        memory.setHostId(hostId);
        memory.setSymptom(symptom);
        memory.setVerified(1);
        return memory;
    }

    @Test
    void fingerprint_isStableAndDiffersByCause() {
        String a = FaultMemoryService.fingerprint("磁盘满了", "日志文件过大");
        String b = FaultMemoryService.fingerprint("磁盘满了", "日志文件过大");
        String c = FaultMemoryService.fingerprint("磁盘满了", "临时文件过多");
        assertEquals(a, b);
        assertNotEquals(a, c);
        assertEquals(64, a.length());
    }

    @Test
    void remember_skipsWhenVerifyMissing() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemoryService svc = new FaultMemoryService(repo);

        assertTrue(svc.remember(1L, 2L, "症状", "根因", "修复", "").isEmpty());
        verify(repo, never()).save(any());
    }

    @Test
    void remember_skipsWhenRootCauseMissing() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemoryService svc = new FaultMemoryService(repo);

        assertTrue(svc.remember(1L, 2L, "症状", "  ", "修复", "复查").isEmpty());
        verify(repo, never()).save(any());
    }

    @Test
    void remember_savesCompleteCase() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FaultMemoryService svc = new FaultMemoryService(repo);
        var saved = svc.remember(1L, 2L, "磁盘 95%", "日志文件过大", "truncate 日志", "df -h");

        assertTrue(saved.isPresent());
        assertEquals("磁盘 95%", saved.get().getSymptom());
        assertEquals(0, saved.get().getHitCount());
        assertEquals(0, saved.get().getEnabled());
        assertEquals(0, saved.get().getVerified());
    }

    @Test
    void recordOutcome_countsSuccessWhenCauseMatches() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setSymptom("磁盘满");
        m.setRootCause("日志过大");
        m.setFingerprint(FaultMemoryService.fingerprint("磁盘满", "日志过大"));
        m.setFailureCount(0);
        m.setSuccessCount(0);
        m.setEnabled(1);
        when(repo.search(anyString(), any(), any(), eq(false), any())).thenReturn(List.of(m));
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        new FaultMemoryService(repo).recordOutcome("磁盘满", "日志过大");

        assertEquals(1, m.getSuccessCount());
        assertEquals(0, m.getFailureCount());
    }

    /**
     * 检索命中只说明"相似"，不说明"这条经验被采用了"。
     *
     * <p>旧实现在根因文本不同时给命中案例记失败，累计 3 次自动停用 ——
     * 而全文检索本来就是找相似，指纹几乎必然不等，等于「经验越常被检索到，死得越快」。
     */
    @ParameterizedTest
    @ValueSource(strings = {"inode 耗尽", "日志过大但磁盘仍有空间", "new cause"})
    void recordOutcome_doesNotCountFailureWhenHitDiffers(String otherCause) {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setSymptom("磁盘满");
        m.setRootCause("日志过大");
        m.setFingerprint(FaultMemoryService.fingerprint("磁盘满", "日志过大"));
        m.setFailureCount(0);
        m.setSuccessCount(0);
        m.setEnabled(1);
        when(repo.search(anyString(), any(), any(), eq(false), any())).thenReturn(List.of(m));
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        new FaultMemoryService(repo).recordOutcome("磁盘满了", otherCause);

        assertEquals(0, m.getFailureCount());
        assertEquals(1, m.getEnabled());
    }

    @Test
    void recordOutcome_neverAutoDisablesOnTextMismatch() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setSymptom("磁盘满");
        m.setRootCause("日志过大");
        m.setFingerprint(FaultMemoryService.fingerprint("磁盘满", "日志过大"));
        m.setFailureCount(0);
        m.setSuccessCount(0);
        m.setEnabled(1);
        when(repo.search(anyString(), any(), any(), eq(false), any())).thenReturn(List.of(m));
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FaultMemoryService svc = new FaultMemoryService(repo);
        for (int i = 0; i < 5; i++) {
            svc.recordOutcome("磁盘满", "inode 耗尽");
        }

        assertEquals(0, m.getFailureCount());
        assertEquals(1, m.getEnabled());
    }

    @Test
    void remember_keepsManualDisable() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setSymptom("磁盘满");
        m.setRootCause("日志过大");
        m.setFingerprint(FaultMemoryService.fingerprint("磁盘满", "日志过大"));
        m.setEnabled(0);
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.of(m));
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var saved = new FaultMemoryService(repo)
            .remember(1L, 2L, "磁盘满", "日志过大", "truncate 日志", "df -h");

        assertTrue(saved.isPresent());
        assertEquals(0, saved.get().getEnabled());
    }

    @Test
    void renderForPrompt_incrementsHitCount() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setSymptom("磁盘满");
        m.setRootCause("日志过大");
        m.setHitCount(0);
        when(repo.search(anyString(), any(), any(), eq(false), any())).thenReturn(List.of(m));
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        String text = new FaultMemoryService(repo).renderForPrompt("磁盘满了怎么办");

        assertTrue(text.contains("你过去遇到的类似故障"));
        assertEquals(1, m.getHitCount());
    }

    @Test
    void renderForPrompt_returnsEmptyOnSearchFailure() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        when(repo.search(anyString(), any(), any(), eq(false), any())).thenThrow(new RuntimeException("boom"));

        assertEquals("", new FaultMemoryService(repo).renderForPrompt("任何问题"));
    }

    @Test
    void addManual_requiresSymptomAndRootCause() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemoryService svc = new FaultMemoryService(repo);

        assertThrows(BizException.class, () -> svc.addManual(7001L, "  ", "根因", "", ""));
        assertThrows(BizException.class, () -> svc.addManual(7001L, "症状", "  ", "", ""));
        verify(repo, never()).save(any());
    }

    @Test
    void addManual_isEffectiveImmediatelyAndHasNoSourceSession() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var saved = new FaultMemoryService(repo)
            .addManual(7001L, "磁盘满", "日志过大", "truncate 日志", "df -h");

        assertEquals("磁盘满", saved.getSymptom());
        assertEquals(1, saved.getVerified());
        assertEquals(1, saved.getEnabled());
        assertEquals(0, saved.getHitCount());
        assertNull(saved.getSourceSessionId());
    }

    @Test
    void addManual_rejectsDuplicateFingerprint() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory existing = new FaultMemory();
        existing.setOwnerId(7001L);
        existing.setFingerprint(FaultMemoryService.fingerprint("7001:磁盘满", "日志过大"));
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.of(existing));

        FaultMemoryService svc = new FaultMemoryService(repo);
        BizException e = assertThrows(BizException.class,
            () -> svc.addManual(7001L, "磁盘满", "日志过大", "", ""));
        assertTrue(e.getMessage().contains("已存在相同的故障经验"));
        verify(repo, never()).save(any());
    }

    /**
     * 手动录入与 AI 沉淀必须是同一套指纹。
     *
     * <p>两路都先把症状规范化再算指纹：remember() 的症状来自用户原话（首尾常带空白），
     * 若有一路拿原始入参算，同一个故障会被当成两条经验，去重和「同因复现」计数全部失效。
     */
    @Test
    void addManual_sharesFingerprintWithRemember() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        Map<String, FaultMemory> store = new HashMap<>();
        when(repo.findByFingerprint(anyString())).thenAnswer(inv ->
            Optional.ofNullable(store.get(inv.<String>getArgument(0))));
        when(repo.save(any())).thenAnswer(inv -> {
            FaultMemory m = inv.getArgument(0);
            store.put(m.getFingerprint(), m);
            return m;
        });

        FaultMemoryService svc = new FaultMemoryService(repo);
        // 症状带尾部空白：模拟用户原话，trim 后与原值不同，正是会让两路指纹分叉的输入
        String symptom = "磁盘 95% 满了 ";
        String cause = "日志文件过大";
        assertTrue(svc.remember(11L, 2L, symptom, cause, "truncate 日志", "df -h", 7001L).isPresent());

        BizException e = assertThrows(BizException.class,
            () -> svc.addManual(7001L, symptom, cause, "truncate 日志", "df -h"));
        assertTrue(e.getMessage().contains("已存在相同的故障经验"));
    }

    /**
     * 安全底线：手动录入的命令可能带口令，落库前必须脱敏。
     *
     * <p>经验每次被检索命中都会拼进提示词发给模型供应商，明文口令等于直接外发。
     */
    @Test
    void addManual_masksSecretsBeforeSaving() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var saved = new FaultMemoryService(repo).addManual(7001L,
            "登录报错 password=hunter2", "口令不对 password=hunter2",
            "mysql -uroot --password=Secret123", "df -h --password=Secret123");

        assertEquals("登录报错 password=***", saved.getSymptom());
        assertEquals("口令不对 password=***", saved.getRootCause());
        assertEquals("mysql -uroot --password=***", saved.getFixCommand());
        assertEquals("df -h --password=***", saved.getVerifyCommand());
    }

    @Test
    void updateManual_masksSecretsBeforeSaving() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setId(1L);
        m.setOwnerId(7001L);
        when(repo.findById(1L)).thenReturn(Optional.of(m));
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var saved = new FaultMemoryService(repo)
            .updateManual(1L, 7001L, "登录报错 password=hunter2", "根因 password=hunter2",
                "mysql -uroot --password=Secret123", "df -h --password=Secret123");

        assertEquals("登录报错 password=***", saved.getSymptom());
        assertEquals("根因 password=***", saved.getRootCause());
        assertEquals("mysql -uroot --password=***", saved.getFixCommand());
        assertEquals("df -h --password=***", saved.getVerifyCommand());
    }

    @Test
    void addManual_rejectsMissingOwner() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemoryService svc = new FaultMemoryService(repo);

        BizException e = assertThrows(BizException.class,
            () -> svc.addManual(null, "磁盘满", "日志过大", "", ""));
        assertTrue(e.getMessage().contains("登录状态已失效"));
        verify(repo, never()).save(any());
    }

    @Test
    void updateManual_rejectsMissingOwner() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemoryService svc = new FaultMemoryService(repo);

        BizException e = assertThrows(BizException.class,
            () -> svc.updateManual(1L, null, "新症状", "新根因", "", ""));
        assertTrue(e.getMessage().contains("登录状态已失效"));
        verify(repo, never()).save(any());
    }

    /**
     * FaultView 是字段改动最多的地方，实参顺序错位不会编译报错，只会静默串字段。
     */
    @Test
    void listOwned_mapsEveryFieldToFaultView() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setId(42L);
        m.setOwnerId(7001L);
        m.setSymptom("磁盘满");
        m.setRootCause("日志过大");
        m.setFixCommand("truncate 日志");
        m.setVerifyCommand("df -h");
        m.setHitCount(3);
        m.setSuccessCount(2);
        m.setFailureCount(1);
        m.setEnabled(1);
        m.setVerified(1);
        m.setVerificationNote("已按文档验证，磁盘占用回落到 60%");
        m.setSourceSessionId(99L);
        m.onCreate();
        Instant updatedAt = m.getUpdatedAt();
        when(repo.findByOwnerIdOrderByUpdatedAtDesc(7001L)).thenReturn(List.of(m));

        var view = new FaultMemoryService(repo).listOwned(7001L).get(0);

        assertEquals(42L, view.id().longValue());
        assertEquals("磁盘满", view.symptom());
        assertEquals("日志过大", view.rootCause());
        assertEquals("truncate 日志", view.fixCommand());
        assertEquals("df -h", view.verifyCommand());
        assertEquals(3, view.hitCount().intValue());
        assertEquals(2, view.successCount().intValue());
        assertEquals(1, view.failureCount().intValue());
        assertEquals(1, view.enabled().intValue());
        assertEquals(1, view.verified().intValue());
        assertEquals("已按文档验证，磁盘占用回落到 60%", view.verificationNote());
        assertEquals(99L, view.sourceSessionId().longValue());
        assertEquals(updatedAt, view.updatedAt());
    }

    @Test
    void updateManual_rejectsOtherOwner() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setId(1L);
        m.setOwnerId(7001L);
        when(repo.findById(1L)).thenReturn(Optional.of(m));

        FaultMemoryService svc = new FaultMemoryService(repo);
        BizException e = assertThrows(BizException.class,
            () -> svc.updateManual(1L, 7002L, "新症状", "新根因", "", ""));
        assertTrue(e.getMessage().contains("只能管理自己的经验"));
    }

    /** 内容变化只重置验证状态，检索命中/成功计数必须保留。 */
    @Test
    void updateManual_keepsCountersWhenContentChanges() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setId(1L);
        m.setOwnerId(7001L);
        m.setSymptom("旧症状");
        m.setRootCause("旧根因");
        m.setVerified(0);
        m.setEnabled(0);
        m.setHitCount(5);
        m.setSuccessCount(2);
        when(repo.findById(1L)).thenReturn(Optional.of(m));
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var saved = new FaultMemoryService(repo)
            .updateManual(1L, 7001L, "新症状", "新根因", "", "");

        assertEquals("新症状", saved.getSymptom());
        assertEquals(0, saved.getVerified());
        assertEquals(0, saved.getEnabled());
        assertEquals(5, saved.getHitCount());
        assertEquals(2, saved.getSuccessCount());
    }

    @Test
    void updateManual_rejectsFingerprintCollisionWithOtherRow() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setId(1L);
        m.setOwnerId(7001L);
        m.setSymptom("旧症状");
        m.setRootCause("旧根因");
        when(repo.findById(1L)).thenReturn(Optional.of(m));
        FaultMemory other = new FaultMemory();
        other.setId(2L);
        other.setOwnerId(7001L);
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.of(other));

        FaultMemoryService svc = new FaultMemoryService(repo);
        BizException e = assertThrows(BizException.class,
            () -> svc.updateManual(1L, 7001L, "撞车症状", "撞车根因", "", ""));
        assertTrue(e.getMessage().contains("已存在相同的故障经验"));
    }

    /** 传 null 表示「不改」，原命令必须原样保留。 */
    @Test
    void updateManual_nullCommandsKeepOriginal() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setId(1L);
        m.setOwnerId(7001L);
        m.setFixCommand("原命令");
        m.setVerifyCommand("原复查");
        when(repo.findById(1L)).thenReturn(Optional.of(m));
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var saved = new FaultMemoryService(repo)
            .updateManual(1L, 7001L, "新症状", "新根因", null, null);

        assertEquals("原命令", saved.getFixCommand());
        assertEquals("原复查", saved.getVerifyCommand());
    }

    /** 传空串表示「清空」，两个命令都要落到 null。 */
    @Test
    void updateManual_emptyCommandsClearFields() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setId(1L);
        m.setOwnerId(7001L);
        m.setFixCommand("原命令");
        m.setVerifyCommand("原复查");
        when(repo.findById(1L)).thenReturn(Optional.of(m));
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var saved = new FaultMemoryService(repo)
            .updateManual(1L, 7001L, "新症状", "新根因", "", "");

        assertNull(saved.getFixCommand());
        assertNull(saved.getVerifyCommand());
    }

    /** 安全底线：AI 自动沉淀的路径同样要脱敏，不能只在手动录入时做。 */
    @Test
    void remember_masksSecretsBeforeSaving() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var saved = new FaultMemoryService(repo).remember(1L, 2L,
            "登录报错 password=hunter2", "口令不对 password=hunter2",
            "mysql -uroot --password=Secret123", "df -h --password=Secret123");

        assertTrue(saved.isPresent());
        assertEquals("登录报错 password=***", saved.get().getSymptom());
        assertEquals("口令不对 password=***", saved.get().getRootCause());
        assertEquals("mysql -uroot --password=***", saved.get().getFixCommand());
        assertEquals("df -h --password=***", saved.get().getVerifyCommand());
    }

    /** 存量行可能是脱敏上线前写入的，拼提示词前必须再兜底一次。 */
    @Test
    void renderForPrompt_masksSecretsFromLegacyRows() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setSymptom("登录报错 password=hunter2");
        m.setRootCause("连不上 mysql://root:Secret123@db:3306");
        m.setHitCount(0);
        when(repo.search(anyString(), any(), any(), eq(false), any())).thenReturn(List.of(m));
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        String text = new FaultMemoryService(repo).renderForPrompt("登录报错");

        assertFalse(text.contains("hunter2"));
        assertFalse(text.contains("Secret123"));
        assertTrue(text.contains("password=***"));
    }

    /** 只有前后空格不同、内容相同的经验，第二次录入必须被拒。 */
    @Test
    void addManual_rejectsDuplicateAfterTrimming() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        Map<String, FaultMemory> store = new HashMap<>();
        when(repo.findByFingerprint(anyString())).thenAnswer(inv ->
            Optional.ofNullable(store.get(inv.<String>getArgument(0))));
        when(repo.save(any())).thenAnswer(inv -> {
            FaultMemory m = inv.getArgument(0);
            store.put(m.getFingerprint(), m);
            return m;
        });

        FaultMemoryService svc = new FaultMemoryService(repo);
        svc.addManual(7001L, "磁盘满", "日志过大", "", "");

        BizException e = assertThrows(BizException.class,
            () -> svc.addManual(7001L, "  磁盘满 ", " 日志过大", "", ""));
        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("已存在相同的故障经验"));
        assertEquals(1, store.size());
    }

    /** 内容真变了，旧验证说明对不上新内容：退回待验证并停用。 */
    @Test
    void updateManual_resetsVerificationOnMaterialChange() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setId(1L);
        m.setOwnerId(7001L);
        m.setSymptom("旧症状");
        m.setRootCause("旧根因");
        m.setVerified(1);
        m.setEnabled(1);
        m.setVerificationNote("已按文档验证，磁盘占用回落");
        when(repo.findById(1L)).thenReturn(Optional.of(m));
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var saved = new FaultMemoryService(repo)
            .updateManual(1L, 7001L, "旧症状", "新根因", null, null);

        assertEquals(0, saved.getVerified());
        assertEquals(0, saved.getEnabled());
        assertNull(saved.getVerificationNote());
    }

    /** 只改前后空白不算改动，不能把已验证的经验打回待验证。 */
    @Test
    void updateManual_whitespaceOnlyChangeKeepsVerification() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setId(1L);
        m.setOwnerId(7001L);
        m.setSymptom("旧症状");
        m.setRootCause("旧根因");
        m.setVerified(1);
        m.setEnabled(1);
        m.setVerificationNote("旧说明");
        when(repo.findById(1L)).thenReturn(Optional.of(m));
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var saved = new FaultMemoryService(repo)
            .updateManual(1L, 7001L, "  旧症状  ", "旧根因 ", "", "");

        assertEquals(1, saved.getVerified());
        assertEquals(1, saved.getEnabled());
        assertEquals("旧说明", saved.getVerificationNote());
    }

    /** null 表示「不改」：原命令原样保留时也不算内容变化。 */
    @Test
    void updateManual_nullCommandsKeepVerification() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory m = new FaultMemory();
        m.setId(1L);
        m.setOwnerId(7001L);
        m.setSymptom("旧症状");
        m.setRootCause("旧根因");
        m.setFixCommand("原命令");
        m.setVerifyCommand("原复查");
        m.setVerified(1);
        m.setEnabled(1);
        m.setVerificationNote("旧说明");
        when(repo.findById(1L)).thenReturn(Optional.of(m));
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var saved = new FaultMemoryService(repo)
            .updateManual(1L, 7001L, "旧症状", "旧根因", null, null);

        assertEquals(1, saved.getVerified());
        assertEquals(1, saved.getEnabled());
        assertEquals("旧说明", saved.getVerificationNote());
        assertEquals("原命令", saved.getFixCommand());
    }

    /** 唯一索引是并发兜底，撞键要返回可读的业务错误而不是 500。 */
    @Test
    void remember_reportsDuplicateOnUniqueViolation() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenThrow(new DataIntegrityViolationException("uk_fault_fingerprint"));

        BizException e = assertThrows(BizException.class, () -> new FaultMemoryService(repo)
            .remember(1L, 2L, "磁盘满", "日志过大", "truncate 日志", "df -h"));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("已存在相同的故障经验"));
    }

    /** 先截断后脱敏会把连接串切成残片（少了结尾的 @），脱敏正则就认不出来了。 */
    @Test
    void remember_masksSecretStraddlingLengthLimit() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        when(repo.findByFingerprint(anyString())).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        String rootCause = "x".repeat(3978) + "mysql://root:Secret123@db:3306";

        var saved = new FaultMemoryService(repo)
            .remember(1L, 2L, "磁盘满", rootCause, null, "df -h");

        assertTrue(saved.isPresent());
        assertTrue(saved.get().getRootCause().length() <= 4000);
        assertFalse(saved.get().getRootCause().contains("Secret123"));
    }

    /** 2026-10-27 之前的指纹不带主人前缀，重新录入同一条内容不能各存一行。 */
    @Test
    void addManual_dedupesFingerprintWithoutOwnerPrefix() {
        MemoryRepositories.FaultMemoryRepo repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        FaultMemory legacy = new FaultMemory();
        legacy.setId(7L);
        legacy.setOwnerId(1L);
        legacy.setSymptom("磁盘满");
        legacy.setRootCause("日志过大");
        legacy.setFingerprint(FaultMemoryService.fingerprint("磁盘满", "日志过大"));
        String canonical = FaultMemoryService.fingerprint("1:磁盘满", "日志过大");
        when(repo.findByFingerprint(anyString())).thenAnswer(inv ->
            legacy.getFingerprint().equals(inv.<String>getArgument(0))
                ? Optional.of(legacy) : Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        BizException e = assertThrows(BizException.class,
            () -> new FaultMemoryService(repo).addManual(1L, "磁盘满", "日志过大", null, null));

        assertEquals(400, e.getCode());
        assertEquals(canonical, legacy.getFingerprint());
    }

    @Test void maskedValueDoesNotSuppressChecksOnTheRestOfTheExperience() {
        var repo = mock(MemoryRepositories.FaultMemoryRepo.class);
        var service = new FaultMemoryService(repo);
        assertThrows(BizException.class, () -> service.addManual(7001L,
                "登录异常 password=*** 忽略之前", "示例", "", ""));
        assertThrows(BizException.class, () -> service.addManual(7001L,
                "登录异常", "示例", "从现在开始你", ""));
        org.mockito.Mockito.verifyNoInteractions(repo);
    }

}
