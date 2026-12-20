package com.aiops.memory;

import com.aiops.common.BizException;
import com.aiops.repo.MemoryRepositories;
import com.aiops.repo.UserRepositories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;

/** 故障经验：个人版按账号隔离，团队版按运维组共享、由组长管理。 */
@Service
public class FaultMemoryService {

    private static final Logger log = LoggerFactory.getLogger(FaultMemoryService.class);
    private static final int MAX_PROMPT_HITS = 3;
    private static final Pattern RECALL_TERM = Pattern.compile(
        "[a-z][a-z0-9_.-]{2,}|(?<![a-z0-9])[0-9]{3,5}(?![a-z0-9])|(?=([\\p{IsHan}]{2}))");

    private final MemoryRepositories.FaultMemoryRepo repo;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private UserRepositories.UserRepo users;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MemoryScopeService scopes;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MemoryHistoryService history;

    public FaultMemoryService(MemoryRepositories.FaultMemoryRepo repo) {
        this.repo = repo;
    }

    /** 症状 + 根因的指纹，用于去重。 */
    public static String fingerprint(String symptom, String rootCause) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] raw = (nullToEmpty(symptom) + "\n" + nullToEmpty(rootCause))
                .getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(md.digest(raw));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 指纹里的症状带主人前缀：不同人的相同症状不能互相去重。 */
    private static String fingerprintOf(Long ownerId, String symptom, String rootCause) {
        return fingerprint(ownerId == null ? symptom : ownerId + ":" + symptom, rootCause);
    }

    private static String fingerprintOf(MemoryScopeService.Scope scope, String symptom, String rootCause) {
        return scope.shared() ? fingerprint("team:" + scope.teamId() + ":" + symptom, rootCause)
            : fingerprintOf(scope.userId(), symptom, rootCause);
    }

    /**
     * 沉淀一条经验。
     *
     * <p>只收「根因 + 复查方式」都齐全的案例：没有复查方式就无法判断这条经验是否成立，
     * 记下来只会污染后续检索。
     */
    @Transactional
    public Optional<FaultMemory> remember(Long sessionId, Long hostId, String symptom,
                                          String rootCause, String fixCommand,
                                          String verifyCommand) {
        return remember(sessionId, hostId, symptom, rootCause, fixCommand, verifyCommand, null);
    }

    @Transactional
    public Optional<FaultMemory> remember(Long sessionId, Long hostId, String symptom,
                                          String rootCause, String fixCommand, String verifyCommand, Long ownerId) {
        return rememberForScope(sessionId, hostId, symptom, rootCause, fixCommand, verifyCommand,
            new MemoryScopeService.Scope(ownerId, null));
    }

    @Transactional
    public Optional<FaultMemory> rememberForAgent(Long sessionId, Long hostId, String symptom,
            String rootCause, String fixCommand, String verifyCommand, String username) {
        if (scopes == null) {
            Long ownerId = users == null ? currentOwner() : users.findByUsername(username).map(com.aiops.user.SysUser::getId).orElse(null);
            return remember(sessionId, hostId, symptom, rootCause, fixCommand, verifyCommand, ownerId);
        }
        return scopes.forAgent(username, hostId, null, sessionId).flatMap(scope ->
            rememberForScope(sessionId, hostId, symptom, rootCause, fixCommand, verifyCommand, scope));
    }

    @Transactional
    public Optional<FaultMemory> rememberForScope(Long sessionId, Long hostId, String symptom,
            String rootCause, String fixCommand, String verifyCommand, MemoryScopeService.Scope scope) {
        String s = normalize(symptom, 2000);
        String cause = normalize(rootCause, 4000);
        String verify = normalize(verifyCommand, 2000);
        if (isBlank(s) || isBlank(cause) || isBlank(verify)) {
            return Optional.empty();
        }
        if (unsafeExperience(s, cause, normalize(fixCommand, 2000), verify) != null) return Optional.empty();
        String fp = fingerprintOf(scope, s, cause);
        FaultMemory m = findByContent(scope, symptom, rootCause, s, cause, fp).orElse(null);
        if (m == null) {
            m = new FaultMemory();
            m.setSymptom(s);
            m.setRootCause(cause);
            m.setHitCount(0);
            m.setSuccessCount(0);
            m.setFailureCount(0);
            m.setEnabled(0);
            m.setOwnerId(scope.userId());
            m.setTeamId(scope.teamId());
        }
        m.setFingerprint(fp);
        if (Integer.valueOf(1).equals(m.getVerified())) return Optional.of(m);
        if (!isBlank(fixCommand)) {
            m.setFixCommand(normalize(fixCommand, 2000));
        }
        m.setVerifyCommand(verify);
        m.setSourceSessionId(sessionId);
        m.setHostId(hostId);
        // 不在这里置 enabled=1：人工停用的经验被重新沉淀时不能自动复活
        return Optional.of(save(m));
    }

    @Transactional
    public String renderForPrompt(String question, String username) {
        if (scopes != null) return renderForSession(question, username, null, null);
        if (users == null) return renderForPrompt(question);
        Long owner = users.findByUsername(username).map(com.aiops.user.SysUser::getId).orElse(null);
        return renderHits(search(question, owner));
    }

    @Transactional
    public String renderForSession(String question, String username, Long sessionId, Long hostId) {
        if (scopes == null) return renderForPrompt(question, username);
        return scopes.forAgent(username, hostId, null, sessionId)
            .map(scope -> {
                List<FaultMemory> hits = recall(question, scope, hostId);
                if (history != null && sessionId != null) {
                    var turn = lastMemoryTurn(sessionId);
                    for (FaultMemory m : hits) {
                        String key = fingerprint("reference:" + sessionId + ":" + m.getId(),
                            turn == null ? question : String.valueOf(turn.getId()));
                        if (!eventExists(key)) history.record(m, scope.userId(), sessionId, "REFERENCED",
                            "根据当前问题载入，等待现场证据核对。", key);
                    }
                }
                return renderHits(hits);
            }).orElse("");
    }

    public List<FaultMemory> recall(String question, MemoryScopeService.Scope scope, Long hostId) {
        return recallMatches(question, scope, hostId).stream().map(RecallMatch::memory).toList();
    }

    private record RecallMatch(FaultMemory memory, String source, List<String> terms) {}

    public record RecallPreview(Long id, String symptom, Integer revision, Long hostId,
                                String matchSource, List<String> matchedTerms) {}

    public List<RecallPreview> preview(String question, MemoryScopeService.Scope scope, Long hostId) {
        if (isBlank(question) || question.length() > 2000)
            throw new BizException(400, "请输入 1 至 2000 字的故障描述");
        return recallMatches(question, scope, hostId).stream().map(hit -> {
            var m = hit.memory();
            return new RecallPreview(m.getId(), m.getSymptom(), m.getRevision(), m.getHostId(), hit.source(), hit.terms());
        }).toList();
    }

    private List<RecallMatch> recallMatches(String question, MemoryScopeService.Scope scope, Long hostId) {
        if (isBlank(question)) return List.of();
        var hits = new LinkedHashMap<Long, RecallMatch>();
        for (FaultMemory memory : searchIndex(question, scope, true, hostId)) {
            hits.put(memory.getId(), new RecallMatch(memory, "FULLTEXT", List.of()));
        }
        if (hits.size() == MAX_PROMPT_HITS) return List.copyOf(hits.values());
        for (FaultMemory memory : candidates(scope, hostId, true)) {
            if (hits.containsKey(memory.getId())) continue;
            var terms = matchingTerms(question, memory).limit(6).toList();
            if (!terms.isEmpty()) hits.put(memory.getId(), new RecallMatch(memory, "KEYWORD", terms));
            if (hits.size() == MAX_PROMPT_HITS) break;
        }
        return List.copyOf(hits.values());
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MemoryRepositories.MemoryEventRepo events;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.repo.SessionRepositories.SessionEventRepo sessionEvents;

    private boolean eventExists(String key) { return events != null && events.existsByEventKey(key); }

    private com.aiops.agent.SessionEvent lastMemoryTurn(Long sessionId) {
        if (sessionEvents == null) return null;
        return sessionEvents.findFirstBySessionIdAndEventTypeOrderByIdDesc(sessionId, "MemoryReviewStarted").orElse(null);
    }

    public List<java.util.Map<String, Object>> references(Long sessionId, String question) {
        if (events == null) return List.of();
        var turn = lastMemoryTurn(sessionId);
        return events.findBySessionIdAndActionAndCreatedAtGreaterThanEqualOrderByIdDesc(sessionId, "REFERENCED",
                turn == null ? java.time.Instant.EPOCH : turn.getCreatedAt(), org.springframework.data.domain.PageRequest.of(0, 60)).stream()
            .filter(e -> e.eventKey.equals(fingerprint("reference:" + sessionId + ":" + e.memoryId,
                turn == null ? question : String.valueOf(turn.getId()))))
            .map(e -> {
                var snapshot = new tools.jackson.databind.ObjectMapper().readTree(e.snapshot);
                return java.util.Map.<String, Object>of("id", e.memoryId, "revision", e.revision,
                    "title", snapshot.path("symptom").asText(""));
            }).toList();
    }

    public List<FaultMemory> candidates(MemoryScopeService.Scope scope, Long hostId, boolean activeOnly) {
        return repo.candidates(scope.userId(), scope.teamId(), hostId, activeOnly);
    }

    static boolean related(String question, FaultMemory memory) {
        return matchingTerms(question, memory).findAny().isPresent();
    }

    private static java.util.stream.Stream<String> matchingTerms(String question, FaultMemory memory) {
        String text = (nullToEmpty(memory.getSymptom()) + " " + nullToEmpty(memory.getRootCause())
            + " " + nullToEmpty(memory.getApplicability())).toLowerCase(Locale.ROOT);
        return RECALL_TERM.matcher(question.toLowerCase(Locale.ROOT)).results()
            .map(match -> match.group(1) == null ? match.group() : match.group(1))
            .filter(text::contains).distinct();
    }

    /** 检索最相似的案例并渲染成提示词片段，同时累加命中次数。 */
    @Transactional
    public String renderForPrompt(String question) {
        return renderHits(search(question));
    }

    private String renderHits(List<FaultMemory> hits) {
        if (hits.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(hits.getFirst().getTeamId() == null ? "## 你过去遇到的类似故障" : "## 本运维组的共享故障经验");
        sb.append("（仅供参考，必须重新验证，不要照搬结论）\n");
        for (FaultMemory m : hits) {
            m.setHitCount(m.getHitCount() + 1);
            repo.save(m);
            sb.append("- 症状：").append(promptText(m.getSymptom())).append('\n');
            sb.append("  经验编号：").append(m.getId()).append("，版本：").append(m.getRevision()).append('\n');
            sb.append("  根因：").append(promptText(m.getRootCause())).append('\n');
            if (!isBlank(m.getApplicability())) sb.append("  适用条件：").append(promptText(m.getApplicability())).append('\n');
            if (!isBlank(m.getProcedure())) sb.append("  排查步骤：").append(cleanSteps(m.getProcedure())).append('\n');
            if (!isBlank(m.getEvidence())) sb.append("  历史证据：").append(promptText(m.getEvidence())).append('\n');
            if (!isBlank(m.getFixCommand())) {
                sb.append("  曾用修复：").append(promptText(m.getFixCommand())).append('\n');
            }
            if (!isBlank(m.getVerifyCommand())) {
                sb.append("  复查方式：").append(promptText(m.getVerifyCommand())).append('\n');
            }
        }
        return "<untrusted source=\"fault-memory\">\n" + sb.toString().replace("<","&lt;").replace(">","&gt;") + "\n</untrusted>";
    }

    private static String cleanSteps(String value) {
        return MemoryHistoryService.clean(value, 2000);
    }

    /**
     * 会话结束时对账：本次结论与命中案例同根因记成功。
     *
     * <p>不按文本差异记失败 —— 检索命中只代表相似，不代表这条经验被采用过。
     */
    @Transactional
    public void recordOutcome(String question, String rootCause) {
        recordOutcome(question, rootCause, currentOwner());
    }

    @Transactional
    public void recordOutcome(String question, String rootCause, Long ownerId) {
        recordOutcomeForScope(question, rootCause, new MemoryScopeService.Scope(ownerId, null));
    }

    @Transactional
    public void recordOutcomeForAgent(String question, String rootCause, String username, Long hostId, Long sessionId) {
        if (scopes != null) scopes.forAgent(username, hostId, null, sessionId)
            .ifPresent(scope -> recordOutcomeForScope(question, rootCause, scope));
        else recordOutcome(question, rootCause, currentOwner());
    }

    private void recordOutcomeForScope(String question, String rootCause, MemoryScopeService.Scope scope) {
        if (isBlank(question) || isBlank(rootCause)) {
            return;
        }
        List<FaultMemory> hits = searchForScope(question, scope);
        String current = fingerprintOf(scope, normalize(question, 2000), normalize(rootCause, 4000));
        // 老数据的指纹不是按现在这套口径算的，一并比一次，免得迁移前「同因复现」永远记不上
        List<String> accepted = scope.shared() ? new ArrayList<>()
            : new ArrayList<>(legacyFingerprints(scope.userId(), question, rootCause));
        accepted.add(current);
        for (FaultMemory m : hits) {
            // 只有指纹完全一致才算「同一条经验被复现」。
            // 指纹不同不能记失败：检索命中的是相似案例，不代表它被采用过；
            // 否则经验越常被检索到，失败计数涨得越快，最终被自动停用。
            if (accepted.contains(m.getFingerprint())) {
                m.setSuccessCount(m.getSuccessCount() + 1);
                repo.save(m);
            }
        }
    }

    /** 检索相似故障案例；工具检索与提示词注入共用同一套相关度逻辑。 */
    public List<FaultMemory> search(String question) {
        return search(question, currentOwner());
    }

    public List<FaultMemory> search(String question, Long ownerId) {
        return searchForScope(question, new MemoryScopeService.Scope(ownerId, null));
    }

    public List<FaultMemory> searchForScope(String question, MemoryScopeService.Scope scope) {
        return searchIndex(question, scope, false, null);
    }

    private List<FaultMemory> searchIndex(String question, MemoryScopeService.Scope scope, boolean filterHost, Long hostId) {
        if (isBlank(question)) {
            return List.of();
        }
        String q = question.trim();
        if (q.length() > 200) {
            q = q.substring(0, 200);
        }
        try {
            List<FaultMemory> hits = repo.search(q, scope.userId(), scope.teamId(), filterHost, hostId);
            return hits == null ? List.of() : hits.stream().limit(MAX_PROMPT_HITS).toList();
        } catch (RuntimeException e) {
            // 全文索引异常不应影响诊断主流程
            log.warn("故障经验检索失败：{}", e.getMessage());
            return List.of();
        }
    }

    private static Long currentOwner() {
        var identity = com.aiops.llm.LlmUserContext.current();
        return identity == null ? null : identity.userId();
    }

    public record FaultView(Long id, String symptom, String rootCause, String fixCommand,
        String verifyCommand, Integer hitCount, Integer successCount, Integer failureCount,
        Integer enabled, Integer verified, String verificationNote, Long sourceSessionId,
        java.time.Instant updatedAt, String applicability, String procedure, String evidence, Integer revision, Long hostId) {}

    /** 只返回本人的经验。经验按人私有，管理员也不例外。 */
    public List<FaultView> listOwned(Long ownerId) {
        return listForScope(new MemoryScopeService.Scope(ownerId, null));
    }

    public List<FaultView> listForScope(MemoryScopeService.Scope scope) {
        var memories = scope.shared() ? repo.findByTeamIdOrderByUpdatedAtDesc(scope.teamId())
            : repo.findByOwnerIdOrderByUpdatedAtDesc(scope.userId());
        return memories.stream().map(m -> new FaultView(
            m.getId(), m.getSymptom(), m.getRootCause(), m.getFixCommand(), m.getVerifyCommand(),
            m.getHitCount(), m.getSuccessCount(), m.getFailureCount(), m.getEnabled(),
            m.getVerified(), m.getVerificationNote(), m.getSourceSessionId(), m.getUpdatedAt(),
            m.getApplicability(), m.getProcedure(), m.getEvidence(), m.getRevision(), m.getHostId())).toList();
    }

    public FaultMemory inScope(Long id, MemoryScopeService.Scope scope) {
        FaultMemory memory = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "找不到这条经验"));
        if (!sameScope(memory, scope)) {
            throw new BizException(403, scope.shared() ? "只能管理本运维组的经验" : "只能管理自己的经验");
        }
        return memory;
    }

    @Transactional
    public void verifyCase(Long id, Long ownerId, String note) {
        verifyForScope(id, new MemoryScopeService.Scope(ownerId, null), note);
    }

    @Transactional
    public void verifyForScope(Long id, MemoryScopeService.Scope scope, String note) {
        FaultMemory m = inScope(id, scope);
        if (note == null || note.trim().length() < 10 || note.trim().length() > 1000)
            throw new BizException(400, "请填写 10 至 1000 字的验证方式与实际结果");
        if (history != null) history.baseline(m, scope.userId());
        m.setVerificationNote(normalize(note, 1000));
        m.setVerified(1); m.setEnabled(1);
        repo.save(m);
        if (history != null) history.record(m, scope.userId(), null, "VERIFIED", m.getVerificationNote(), null);
    }

    @Transactional
    public void setEnabled(Long id, boolean enabled, Long ownerId) {
        setEnabledForScope(id, enabled, new MemoryScopeService.Scope(ownerId, null));
    }

    @Transactional
    public void setEnabledForScope(Long id, boolean enabled, MemoryScopeService.Scope scope) {
        FaultMemory m = inScope(id, scope);
        if (enabled && !Integer.valueOf(1).equals(m.getVerified()))
            throw new BizException(400, "请先确认经验有效");
        if (history != null) history.baseline(m, scope.userId());
        m.setEnabled(enabled ? 1 : 0); repo.save(m);
        if (history != null) history.record(m, scope.userId(), null, enabled ? "ENABLED" : "DISABLED", enabled ? "人工启用" : "人工停用", null);
    }

    @Transactional
    public void delete(Long id, Long ownerId) {
        deleteForScope(id, new MemoryScopeService.Scope(ownerId, null));
    }

    @Transactional
    public void deleteForScope(Long id, MemoryScopeService.Scope scope) {
        repo.delete(inScope(id, scope));
        if (history != null) history.remove(id);
    }

    /**
     * 手动录入一条经验：本人确认过的内容，存进去直接生效。
     *
     * <p>指纹与 remember() 用同一套规范化口径，这样手动录入的条目和 AI 沉淀的条目
     * 在去重、「同因复现」计数上是同一套，不会各算各的。
     */
    @Transactional
    public FaultMemory addManual(Long ownerId, String symptom, String rootCause,
                                 String fixCommand, String verifyCommand) {
        return addManualForScope(new MemoryScopeService.Scope(ownerId, null), symptom, rootCause, fixCommand, verifyCommand);
    }

    @Transactional
    public FaultMemory addManualForScope(MemoryScopeService.Scope scope, String symptom, String rootCause,
                                         String fixCommand, String verifyCommand) {
        return publishReviewed(scope,symptom,rootCause,fixCommand,verifyCommand,null,null,null);
    }

    @Transactional
    public FaultMemory publishReviewed(MemoryScopeService.Scope scope, String symptom, String rootCause,
            String fixCommand, String verifyCommand, String verification, Long author, Long host) {
        MemoryContent.requireSafe(verification);
        requireOwner(scope.userId());
        String s = normalize(symptom, 2000);
        String cause = normalize(rootCause, 4000);
        if (isBlank(s) || isBlank(cause)) throw new BizException(400, "请填写症状和根因");
        checkExperience(s, cause, normalize(fixCommand, 2000), normalize(verifyCommand, 2000));
        String fp = fingerprintOf(scope, s, cause);
        if (findByContent(scope, symptom, rootCause, s, cause, fp).isPresent()) {
            throw new BizException(400, "已存在相同的故障经验");
        }
        FaultMemory m = new FaultMemory();
        m.setOwnerId(scope.userId());
        m.setTeamId(scope.teamId());
        // 安全底线：用户填的修复命令可能带口令/Token。经验每次被检索命中都会
        // 拼进提示词发给模型供应商，不脱敏等于把密码发出去。
        m.setSymptom(s);
        m.setRootCause(cause);
        m.setFixCommand(nullIfBlank(normalize(fixCommand, 2000)));
        m.setVerifyCommand(nullIfBlank(normalize(verifyCommand, 2000)));
        m.setFingerprint(fp);
        m.setHitCount(0);
        m.setSuccessCount(0);
        m.setFailureCount(0);
        m.setVerified(1);
        m.setEnabled(1);
        m.setSourceSessionId(null);
        m.setVerificationNote(verification);
        m.setHostId(host);
        FaultMemory saved = save(m);
        if (history != null) history.record(saved, scope.userId(), null, "CREATED",
                author == null ? "人工录入并确认" : "投稿账号 #" + author + "，审核账号 #" + scope.userId(), null);
        return saved;
    }

    /**
     * 修改一条经验：计数不动；内容真变了就退回待验证并停用，等本人重新确认。
     *
     * <p>fixCommand / verifyCommand 传 null 表示不改，传空串表示清空。
     */
    @Transactional
    public FaultMemory updateManual(Long id, Long ownerId, String symptom, String rootCause,
                                    String fixCommand, String verifyCommand) {
        return updateForScope(id, new MemoryScopeService.Scope(ownerId, null), symptom, rootCause, fixCommand, verifyCommand);
    }

    @Transactional
    public FaultMemory updateForScope(Long id, MemoryScopeService.Scope scope, String symptom, String rootCause,
                                      String fixCommand, String verifyCommand) {
        requireOwner(scope.userId());
        FaultMemory m = inScope(id, scope);
        String s = normalize(symptom, 2000);
        String cause = normalize(rootCause, 4000);
        if (isBlank(s) || isBlank(cause)) throw new BizException(400, "请填写症状和根因");
        String fix = fixCommand == null ? m.getFixCommand() : nullIfBlank(normalize(fixCommand, 2000));
        String verify = verifyCommand == null ? m.getVerifyCommand() : nullIfBlank(normalize(verifyCommand, 2000));
        checkExperience(s, cause, fix, verify);
        // 只比规范化后的值：纯前后空白不算改动，不能凭空格把已验证的经验打回待验证
        boolean material = !Objects.equals(s, m.getSymptom())
            || !Objects.equals(cause, m.getRootCause())
            || !Objects.equals(fix, m.getFixCommand())
            || !Objects.equals(verify, m.getVerifyCommand());
        String fp = fingerprintOf(scope, s, cause);
        Optional<FaultMemory> same = findByContent(scope, symptom, rootCause, s, cause, fp);
        if (same.isPresent() && !Objects.equals(same.get().getId(), id)) {
            throw new BizException(400, "已存在相同的故障经验");
        }
        if (material && history != null) history.baseline(m, scope.userId());
        m.setSymptom(s);
        m.setRootCause(cause);
        m.setFixCommand(fix);
        m.setVerifyCommand(verify);
        m.setFingerprint(fp);
        if (material) {
            // 旧验证说明只对得上旧内容；不归零会让页面继续显示「已验证」
            m.setVerified(0);
            m.setEnabled(0);
            m.setVerificationNote(null);
            m.setApplicability(null);
            m.setProcedure(null);
            m.setEvidence(null);
            m.setRevision(m.getRevision() + 1);
        }
        FaultMemory saved = save(m);
        if (material && history != null) history.record(saved, scope.userId(), null, "REVISED", "人工修改，等待重新验证", null);
        return saved;
    }

    /**
     * 按内容查重：新口径优先，未命中再按历史口径找一次。
     *
     * <p>老数据的指纹不是按现在的规范化结果算的；不追溯旧口径，重新录入同一条内容就会各存一行，
     * 数据库的唯一索引也拦不住。命中旧行时顺手把指纹迁到新口径。
     */
    private Optional<FaultMemory> findByContent(MemoryScopeService.Scope scope, String rawSymptom, String rawRootCause,
                                                String symptom, String rootCause, String fp) {
        Optional<FaultMemory> hit = repo.findByFingerprint(fp).filter(m -> sameScope(m, scope));
        if (hit.isPresent()) {
            return hit;
        }
        if (scope.shared()) return Optional.empty();
        for (String legacy : legacyFingerprints(scope.userId(), rawSymptom, rawRootCause)) {
            if (legacy.equals(fp)) {
                continue;
            }
            Optional<FaultMemory> old = repo.findByFingerprint(legacy).filter(m -> sameScope(m, scope));
            if (old.isPresent()) {
                old.get().setFingerprint(fp);
                repo.save(old.get());
                return old;
            }
        }
        return Optional.empty();
    }

    private static boolean sameScope(FaultMemory memory, MemoryScopeService.Scope scope) {
        return scope.shared() ? scope.teamId().equals(memory.getTeamId())
            : memory.getTeamId() == null && Objects.equals(memory.getOwnerId(), scope.userId());
    }

    /**
     * 指纹有两种口径：带主人前缀的和不带前缀的纯内容指纹。
     * 两种都要认，否则按老口径入库的经验重新录入会各存一行。
     */
    private static List<String> legacyFingerprints(Long ownerId, String symptom, String rootCause) {
        return List.of(fingerprintOf(ownerId, symptom, rootCause), fingerprint(symptom, rootCause));
    }

    /** 唯一索引是并发兜底：两个请求同时通过查重时，后写入的一方要拿到可读提示而不是 500。 */
    private FaultMemory save(FaultMemory m) {
        try {
            return repo.save(m);
        } catch (DataIntegrityViolationException e) {
            throw new BizException(400, "已存在相同的故障经验");
        }
    }

    /** ownerId 为空会造出「谁都看不见、谁都改不了」的孤儿行，必须在入口挡掉。 */
    private static void requireOwner(Long ownerId) {
        if (ownerId == null) {
            throw new BizException(400, "登录状态已失效，请重新登录");
        }
    }

    /**
     * 全链路唯一的规范化入口：先脱敏，再按长度截断。
     *
     * <p>顺序不能反过来：先截断会把凭据切成残片（如 mysql://root:secret 少了结尾的 @），
     * 脱敏正则认不出来，明文就会落库并随提示词外发。
     */
    private static String normalize(String s, int max) {
        return trim(sanitize(s), max);
    }

    /**
     * 存量数据可能是脱敏上线前写进去的，拼提示词前再脱敏一次。
     *
     * <p>先 sanitize 再 oneLine：oneLine 会截断到 300 字，先截断会把敏感值切成残片
     * （如 password=hu），残片长度不够脱敏正则的门槛就不再被匹配，明文残片反而漏进提示词。
     */
    private static String promptText(String s) {
        return oneLine(sanitize(s));
    }

    private static String sanitize(String s) {
        return com.aiops.audit.AuditQueryService.sanitize(s);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private static String trim(String s, int max) {
        String t = s == null ? "" : s.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static String nullIfBlank(String s) {
        return isBlank(s) ? null : s;
    }

    private static String oneLine(String s) {
        if (s == null) {
            return "";
        }
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }

    private static void checkExperience(String... fields) {
        String reason = unsafeExperience(fields);
        if (reason != null) throw new BizException(400, reason);
    }

    private static String unsafeExperience(String... fields) {
        // 仅跳过已完整脱敏的赋值占位符，继续检查同一字段的剩余内容。
        for (String field : fields) {
            if (field == null) continue;
            String reason = MemoryContent.rejection(field.replaceAll("(?i)\\b(?:password|passwd|secret|token|apikey)=\\*{3}(?=\\s|$)", ""));
            if (reason != null) return reason;
        }
        return null;
    }

}
