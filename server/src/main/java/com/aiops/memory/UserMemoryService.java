package com.aiops.memory;

import com.aiops.common.BizException;
import com.aiops.repo.MemoryRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** 个人画像及由运维组长维护的团队规范。 */
@Service
public class UserMemoryService {

    private static final int MAX_ITEMS = 50;
    private static final int MAX_CONTENT = 200;
    private static final int PROMPT_LIMIT = 20;

    private final MemoryRepositories.UserMemoryRepo repo;
    private final UserRepositories.UserRepo userRepo;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private MemoryScopeService scopes;

    public UserMemoryService(MemoryRepositories.UserMemoryRepo repo, UserRepositories.UserRepo userRepo) {
        this.repo = repo;
        this.userRepo = userRepo;
    }

    @Transactional(readOnly = true)
    public List<UserMemory> list(Long userId) {
        return repo.findByUserIdOrderByUpdatedAtDesc(userId);
    }

    public List<UserMemory> listForScope(MemoryScopeService.Scope scope) {
        return scope.shared() ? repo.findByTeamIdOrderByUpdatedAtDesc(scope.teamId()) : list(scope.userId());
    }

    @Transactional
    public UserMemory add(Long userId, String content, String category, Long sessionId) {
        return addForScope(new MemoryScopeService.Scope(userId, null), content, category, sessionId);
    }

    @Transactional
    public UserMemory addForScope(MemoryScopeService.Scope scope, String content, String category, Long sessionId) {
        return addForScope(scope, content, category, sessionId, null);
    }

    @Transactional
    public UserMemory addForScope(MemoryScopeService.Scope scope, String content, String category, Long sessionId, Long hostId) {
        MemoryContent.requireSafe(content);
        String text = clean(content);
        if (text.isEmpty()) {
            throw new BizException(400, "请填写偏好内容");
        }
        UserMemory m = new UserMemory();
        m.setUserId(scope.userId());
        m.setTeamId(scope.teamId());
        m.setHostId(hostId);
        m.setContent(text);
        m.setCategory(normalizeCategory(category));
        m.setSourceSessionId(sessionId);
        m.setEnabled(1);
        var saved = repo.save(m);
        enforceLimit(scope);
        return saved;
    }

    /**
     * 模型主动保存一条长期偏好：相似条目只更新、不新增，避免记忆越堆越多。
     * 返回给模型/用户可读的处理结果。
     */
    @Transactional
    public String saveManual(Long userId, String content, String category) {
        return saveForScope(new MemoryScopeService.Scope(userId, null), content, category);
    }

    @Transactional
    public String saveForScope(MemoryScopeService.Scope scope, String content, String category) {
        return saveForScope(scope, content, category, null);
    }

    @Transactional
    public String saveForScope(MemoryScopeService.Scope scope, String content, String category, Long hostId) {
        MemoryContent.requireSafe(content);
        String text = clean(content);
        if (text.isEmpty()) {
            throw new BizException(400, "记忆内容不能为空");
        }
        List<UserMemory> existing = listForScope(scope);
        UserMemory same = existing.stream()
            .filter(m -> Objects.equals(m.getHostId(), hostId))
            .filter(m -> similar(m.getContent(), text))
            .findFirst()
            .orElse(null);
        if (same != null) {
            boolean changed = false;
            if (!text.equals(same.getContent())) {
                same.setContent(text);
                changed = true;
            }
            if (!Integer.valueOf(1).equals(same.getEnabled())) {
                same.setEnabled(1);
                changed = true;
            }
            if (changed) {
                repo.save(same);
                return "已更新已有记忆：" + text;
            }
            return "这条记忆已经存在，无需重复保存。";
        }
        UserMemory m = new UserMemory();
        m.setUserId(scope.userId());
        m.setTeamId(scope.teamId());
        m.setContent(text);
        m.setCategory(normalizeCategory(category));
        m.setSourceSessionId(null);
        m.setHostId(hostId);
        m.setEnabled(1);
        repo.save(m);
        enforceLimit(scope);
        return "已记住：" + text;
    }

    /** 工具检索用：按关键词匹配启用条目；关键词为空时返回最近条目。 */
    @Transactional(readOnly = true)
    public List<UserMemory> search(Long userId, String query, int limit) {
        return searchForScope(new MemoryScopeService.Scope(userId, null), query, limit);
    }

    public List<UserMemory> searchForScope(MemoryScopeService.Scope scope, String query, int limit) {
        return searchForScope(scope, query, limit, null);
    }

    public List<UserMemory> searchForScope(MemoryScopeService.Scope scope, String query, int limit, Long hostId) {
        List<UserMemory> all = applicable(scope, hostId);
        if (all == null || all.isEmpty()) {
            return List.of();
        }
        int max = Math.max(1, Math.min(limit, PROMPT_LIMIT));
        if (query == null || query.isBlank()) {
            return all.stream().limit(max).toList();
        }
        String q = query.toLowerCase(Locale.ROOT);
        String[] terms = q.split("[\\s,，。；;、]+");
        return all.stream().filter(m -> {
            String c = m.getContent() == null ? "" : m.getContent().toLowerCase(Locale.ROOT);
            for (String t : terms) {
                if (!t.isBlank() && c.contains(t)) {
                    return true;
                }
            }
            return false;
        }).limit(max).toList();
    }

    @Transactional
    public UserMemory update(Long id, Long userId, String content, String category,
                             Integer enabled) {
        return updateForScope(id, new MemoryScopeService.Scope(userId, null), content, category, enabled);
    }

    @Transactional
    public UserMemory updateForScope(Long id, MemoryScopeService.Scope scope, String content, String category,
                                     Integer enabled) {
        return updateForScope(id, scope, content, category, enabled, false, null);
    }

    @Transactional
    public UserMemory updateForScope(Long id, MemoryScopeService.Scope scope, String content, String category,
                                     Integer enabled, boolean changeHost, Long hostId) {
        UserMemory m = requireInScope(id, scope);
        if (changeHost) m.setHostId(hostId);
        if (content != null) {
            MemoryContent.requireSafe(content);
        String text = clean(content);
            if (text.isEmpty()) {
                throw new BizException(400, "偏好内容不能为空");
            }
            m.setContent(text);
        }
        if (category != null) {
            m.setCategory(normalizeCategory(category));
        }
        if (enabled != null) {
            m.setEnabled(enabled == 0 ? 0 : 1);
        }
        return repo.save(m);
    }

    @Transactional
    public void delete(Long id, Long userId) {
        deleteForScope(id, new MemoryScopeService.Scope(userId, null));
    }

    @Transactional
    public void deleteForScope(Long id, MemoryScopeService.Scope scope) {
        repo.delete(requireInScope(id, scope));
    }

    /**
     * 渲染给提示词用。只取启用条目，最多 20 条，按最近更新排序。
     */
    @Transactional(readOnly = true)
    public String renderForPrompt(String username) {
        if (scopes != null) return renderForSession(username, null, null);
        SysUser u = userRepo.findByUsername(username).orElse(null);
        if (u == null) {
            return "";
        }
        return renderScope(new MemoryScopeService.Scope(u.getId(), null), null);
    }

    @Transactional(readOnly = true)
    public String renderForSession(String username, Long sessionId, Long hostId) {
        if (scopes == null) return renderForPrompt(username);
        return scopes.forAgent(username, hostId, null, sessionId).map(scope -> renderScope(scope, hostId)).orElse("");
    }

    private List<UserMemory> applicable(MemoryScopeService.Scope scope, Long hostId) {
        return enabledItems(scope).stream()
            .filter(m -> m.getHostId() == null || Objects.equals(m.getHostId(), hostId))
            .sorted(java.util.Comparator.comparing(m -> m.getHostId() == null)).toList();
    }

    private String renderScope(MemoryScopeService.Scope scope, Long hostId) {
        List<UserMemory> items = applicable(scope, hostId).stream().limit(PROMPT_LIMIT).toList();
        if (items.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(scope.shared() ? "## 本运维组的团队规范" : "## 用户偏好");
        sb.append("（请遵循，但不要因此跳过必要验证）\n");
        for (UserMemory m : items) {
            sb.append(m.getHostId() == null ? "- " : "- [当前主机] ").append(clean(m.getContent())).append('\n');
        }
        return sb.toString();
    }

    /**
     * 自动提取的候选条目入库：内容相同或互相包含即视为重复，只更新不新增。
     */
    @Transactional
    public int mergeExtracted(Long userId, Long sessionId, List<String> candidates) {
        return mergeExtracted(userId, sessionId, candidates, null);
    }

    @Transactional
    public int mergeExtracted(Long userId, Long sessionId, List<String> candidates, Long hostId) {
        // 团队规范由组长明确维护，不把某位成员的个人习惯自动升为全组规则。
        if (!allowsExtraction()) return 0;
        if (candidates == null || candidates.isEmpty()) {
            return 0;
        }
        List<UserMemory> existing = new java.util.ArrayList<>(repo.findByUserIdOrderByUpdatedAtDesc(userId).stream()
            .filter(m -> m.getTeamId() == null).toList());
        int added = 0;
        for (String raw : candidates) {
            if (raw == null || MemoryContent.rejection(raw) != null) continue;
            int sep = raw.indexOf('|');
            String category = sep > 0 ? normalizeCategory(raw.substring(0, sep)) : UserMemory.CATEGORY_HABIT;
            boolean tagged = sep > 0 && category.equals(raw.substring(0, sep));
            Long target = tagged && !UserMemory.CATEGORY_ENV.equals(category) ? null : hostId;
            if (tagged && UserMemory.CATEGORY_ENV.equals(category) && target == null) continue;
            String text = clean(tagged ? raw.substring(sep + 1) : raw);
            if (text.isEmpty()) {
                continue;
            }
            UserMemory same = existing.stream()
                .filter(m -> Objects.equals(m.getHostId(),target))
                .filter(m -> similar(m.getContent(), text))
                .findFirst()
                .orElse(null);
            if (same != null) {
                if (!text.equals(same.getContent())) {
                    if (!Integer.valueOf(1).equals(same.getEnabled()) || same.getSourceSessionId() == null) continue;
                    same.setContent(text);
                    same.setCategory(category);
                    same.setSourceSessionId(sessionId);
                    repo.save(same);
                }
                continue;
            }
            UserMemory m = new UserMemory();
            m.setUserId(userId);
            m.setHostId(target);
            m.setContent(text);
            m.setCategory(category);
            m.setSourceSessionId(sessionId);
            m.setEnabled(1);
            repo.save(m);
            existing.add(m);
            added++;
            enforceLimit(new MemoryScopeService.Scope(userId, null));
        }
        return added;
    }

    /** 超过上限时停用最久未更新的条目（不直接删，用户还能在页面看到）。 */
    public boolean allowsExtraction() { return scopes == null || scopes.personal(); }

    private List<UserMemory> enabledItems(MemoryScopeService.Scope scope) {
        return scope.shared() ? repo.findByTeamIdAndEnabledOrderByUpdatedAtDesc(scope.teamId(), 1)
            : repo.findByUserIdAndEnabledOrderByUpdatedAtDesc(scope.userId(), 1);
    }

    private void enforceLimit(MemoryScopeService.Scope scope) {
        List<UserMemory> all = enabledItems(scope).stream().sorted(
            java.util.Comparator.comparing((UserMemory m) -> m.getSourceSessionId() != null)
                .thenComparing(UserMemory::getUpdatedAt, java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder()))
                .thenComparing(UserMemory::getId, java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder()))).toList();
        if (all.size() <= MAX_ITEMS) {
            return;
        }
        // 列表按 updated_at 倒序，末尾就是最久没更新的
        for (int i = MAX_ITEMS; i < all.size(); i++) {
            UserMemory m = all.get(i);
            m.setEnabled(0);
            repo.save(m);
        }
    }

    UserMemory requireInScope(Long id, MemoryScopeService.Scope scope) {
        UserMemory m = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "找不到这条记忆"));
        boolean allowed = scope.shared() ? scope.teamId().equals(m.getTeamId())
            : m.getTeamId() == null && scope.userId().equals(m.getUserId());
        if (!allowed) {
            throw new BizException(403, scope.shared() ? "只能管理本运维组的团队规范" : "只能修改自己的画像");
        }
        return m;
    }

    private static String clean(String s) {
        if (s == null) {
            return "";
        }
        String t = com.aiops.audit.AuditQueryService.sanitize(s).replaceAll("\\s+", " ").trim();
        return t.length() > MAX_CONTENT ? t.substring(0, MAX_CONTENT) : t;
    }

    private static String normalizeCategory(String c) {
        if (UserMemory.CATEGORY_ENV.equalsIgnoreCase(c)) {
            return UserMemory.CATEGORY_ENV;
        }
        if (UserMemory.CATEGORY_STYLE.equalsIgnoreCase(c)) {
            return UserMemory.CATEGORY_STYLE;
        }
        return UserMemory.CATEGORY_HABIT;
    }

    /**
     * 判断两条记忆是否在说同一件事。
     *
     * <p>只做「完全相同 / 包含」太严：「回答先给结论，再给细节」和
     * 「表达偏好是先给结论，再展开细节」语义相同却互相不包含，会各存一条。
     * 这里再加一层字符二元组 Jaccard 相似度（中文没有空格，二元组比词更稳），
     * 阈值 0.4 在「同义改写」和「不同主题」之间比较稳。
     */
    private static boolean similar(String a, String b) {
        if (a == null || b == null) {
            return false;
        }
        String x = normalizeForCompare(a);
        String y = normalizeForCompare(b);
        if (x.isEmpty() || y.isEmpty()) {
            return false;
        }
        if (x.equals(y) || x.contains(y) || y.contains(x)) {
            return true;
        }
        // 太短的句子用 LCS 容易误判（「偏好先结论」和「偏好先看日志」共享大半），
        // 只做完全/包含判断。
        if (Math.min(x.length(), y.length()) < 8) {
            return false;
        }
        // 最长公共子序列比例：能容忍「表达偏好是」「展开」这类插入，
        // 比字符二元组 Jaccard 更接近「说的是同一件事」。
        return lcsRatio(x, y) >= 0.55;
    }

    private static String normalizeForCompare(String s) {
        return s.toLowerCase(Locale.ROOT)
            .replaceAll("[\\s，。！？、,.!?~～…：:；;\"'“”‘’()（）\\[\\]【】]+", "");
    }

    /** 2 * LCS / (len(a)+len(b))，0~1。 */
    private static double lcsRatio(String a, String b) {
        int n = a.length();
        int m = b.length();
        int[] prev = new int[m + 1];
        int[] cur = new int[m + 1];
        for (int i = 1; i <= n; i++) {
            char ca = a.charAt(i - 1);
            cur[0] = 0;
            for (int j = 1; j <= m; j++) {
                if (ca == b.charAt(j - 1)) {
                    cur[j] = prev[j - 1] + 1;
                } else {
                    cur[j] = Math.max(prev[j], cur[j - 1]);
                }
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        int lcs = prev[m];
        return (2.0 * lcs) / (n + m);
    }
}
