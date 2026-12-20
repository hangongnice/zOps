package com.aiops.audit;

import lombok.Getter;
import lombok.Setter;

import com.aiops.repo.AuditRepositories;
import com.aiops.common.BizException;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
/** 审计记录的组合查询与统计（按人、按机器、按结果过滤）。 */
@Service
public class AuditQueryService {
    public void business(Long hostId, Long teamId, String actor, String action) {
        Runnable record = () -> {
            try {
                recordWithTeam(hostId,teamId,actor,action,CommandAudit.SOURCE_SYSTEM,true,null,0,null,null,0);
            } catch (RuntimeException ex) {
                org.slf4j.LoggerFactory.getLogger(AuditQueryService.class)
                    .warn("操作已完成，但审计写入失败 type={}",ex.getClass().getSimpleName());
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                new org.springframework.transaction.support.TransactionSynchronization() {
                    @Override public void afterCommit() { record.run(); }
                });
        } else record.run();
    }

    static final int MAX_PAGE_SIZE = 100;

    /** 哈希链单次校验的条数上限：审计实体带 MEDIUMTEXT 输出列，载太多会占大量内存。 */
    static final int CHAIN_VERIFY_MAX = 5000;
    /** 哈希链校验每页条数：限制单页驻留的完整实体数量，避免大字段把堆撑爆。 */
    static final int CHAIN_PAGE_SIZE = 200;

    private final AuditRepositories.AuditRepo repo;
    private AuditChainCoordinator chainCoordinator;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setChainCoordinator(AuditChainCoordinator chainCoordinator) {
        this.chainCoordinator = chainCoordinator;
    }

    /** 高危操作实时告警：可选注入，未装配时只写审计。 */
    private com.aiops.security.SecurityAlertService securityAlerts;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setSecurityAlerts(com.aiops.security.SecurityAlertService securityAlerts) {
        this.securityAlerts = securityAlerts;
    }

    /** 轻堡垒机的审计哈希链开关：可选注入，未装配时按关闭处理。 */
    private com.aiops.config.SystemConfigService config;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setConfig(com.aiops.config.SystemConfigService config) {
        this.config = config;
    }

    /** 写入审计时读取主机的团队归属快照。 */
    private com.aiops.repo.HostRepositories.HostRepo hostRepo;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setHostRepo(com.aiops.repo.HostRepositories.HostRepo hostRepo) {
        this.hostRepo = hostRepo;
    }

    /** 串行化链尾更新，保证并发写入时链不断。 */
    private final Object chainLock = new Object();
    private TransactionTemplate writeTransaction;

    @org.springframework.beans.factory.annotation.Autowired
    void setTransactionManager(PlatformTransactionManager manager) {
        writeTransaction = new TransactionTemplate(manager);
        writeTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public AuditQueryService(AuditRepositories.AuditRepo repo) {
        this.repo = repo;
    }

    /** Block reuse of names deleted or renamed before tombstones were introduced. */
    @Transactional(readOnly = true)
    public boolean wasUsernameRetired(String username) {
        return repo.wasUsernameRetired(username);
    }

    public static class Filters {
        @Getter
        private final String result;
        @Getter
        private final String source;
        @Getter
        private final Long hostId;
        @Getter
        private final String operator;
        @Getter
        private final String keyword;
        @Getter
        private final Instant from;
        @Getter
        private final Instant to;
        /** 企业版：按审计记录保存的团队快照筛选。 */
        @Getter @Setter
        private Long teamId;

        public Filters(String result, String source, Long hostId, String operator,
                       String keyword, Instant from, Instant to) {
            this.result = result;
            this.source = source;
            this.hostId = hostId;
            this.operator = operator;
            this.keyword = keyword;
            this.from = from;
            this.to = to;
        }

        public static Filters none() {
            return new Filters(null, null, null, null, null, null, null);
        }
    }

    public static class AuditPage {
        @Getter
        private final long total;
        @Getter
        private final int page;
        @Getter
        private final int size;
        @Getter
        private final List<CommandAudit> items;

        public AuditPage(long total, int page, int size, List<CommandAudit> items) {
            this.total = total;
            this.page = page;
            this.size = size;
            this.items = items;
        }
    }

    public static class Stats {
        @Getter
        private final long total;
        @Getter
        private final long blocked;
        @Getter
        private final long operatorRejected;
        @Getter
        private final long agent;
        @Getter
        private final long manual;
        /** 定时任务与系统操作：无人值守、非人工输入。 */
        @Getter
        private final long scheduled;

        public Stats(long total, long blocked, long operatorRejected, long agent,
                     long manual, long scheduled) {
            this.total = total;
            this.blocked = blocked;
            this.operatorRejected = operatorRejected;
            this.agent = agent;
            this.manual = manual;
            this.scheduled = scheduled;
        }
    }

    @Transactional(readOnly = true)
    public AuditPage query(String username, boolean admin, Filters f, int page, int size) {
        Specification<CommandAudit> spec = withFilters(scope(username, admin), admin, f);
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        Page<CommandAudit> result = repo.findAll(spec,
            PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "id")));
        return new AuditPage(result.getTotalElements(), safePage, safeSize, result.getContent());
    }

    @Transactional(readOnly = true)
    public Stats stats(String username, boolean admin) {
        Specification<CommandAudit> s = scope(username, admin);
        return new Stats(
            repo.count(s),
            repo.count(s.and(blockedBySystem())),
            repo.count(s.and(operatorRejected())),
            // AI 自主 = 人工诊断发起的命令 + AI 巡检发起的命令 + 消息网关发起的命令
            repo.count(s.and((root, q, cb) -> root.get("source").in(
                java.util.List.of(CommandAudit.SOURCE_AGENT, CommandAudit.SOURCE_INSPECT, CommandAudit.SOURCE_GATEWAY)))),
            repo.count(s.and((root, q, cb) ->
                root.get("source").in(java.util.List.of(
                    CommandAudit.SOURCE_MANUAL, CommandAudit.SOURCE_SCRIPT)))),
            // 自动任务 = 定时任务 + 账号/设置等系统操作
            repo.count(s.and((root, q, cb) -> root.get("source").in(
                java.util.List.of(CommandAudit.SOURCE_SCHEDULE, CommandAudit.SOURCE_SYSTEM)))));
    }

    @Transactional(readOnly = true)
    public CommandAudit requireOne(String username, boolean admin, Long id) {
        CommandAudit a = repo.findById(id).orElse(null);
        if (a == null) {
            throw new BizException(404, "审计记录不存在");
        }
        if (!admin && !username.equals(a.getOperator())) {
            throw new BizException(403, "这条审计记录不属于你");
        }
        return a;
    }

    // 作用域过滤必须由服务端强制注入，非管理员一律 operator=当前用户。
    // 列表 / 统计 / 详情三个出口都走这里 —— 只保护列表不保护另外两个等于白做。
    static Specification<CommandAudit> scope(String username, boolean admin) {
        if (admin) {
            return (root, q, cb) -> cb.conjunction();
        }
        return (root, q, cb) -> cb.equal(root.get("operator"), username);
    }

    private Specification<CommandAudit> withFilters(Specification<CommandAudit> base,
                                                    boolean admin, Filters f) {
        Specification<CommandAudit> spec = base;
        if (f == null) {
            return spec;
        }
        if ("allowed".equals(f.getResult())) {
            spec = spec.and((root, q, cb) -> cb.equal(root.get("allowed"), 1));
        } else if ("blocked".equals(f.getResult())) {
            spec = spec.and((root, q, cb) -> cb.equal(root.get("allowed"), 0));
        }
        if (f.getSource() != null && !"all".equals(f.getSource())) {
            spec = spec.and((root, q, cb) -> cb.equal(root.get("source"), f.getSource()));
        }
        if (f.getHostId() != null) {
            spec = spec.and((root, q, cb) -> cb.equal(root.get("hostId"), f.getHostId()));
        }
        // 不能用主机当前归属反推历史，否则主机迁组会改写旧记录的归属。
        if (f.getTeamId() != null) {
            spec = spec.and((root, q, cb) -> cb.equal(root.get("teamId"), f.getTeamId()));
        }

        // 客户端传的 operator：管理员才生效，非管理员是【丢弃而非合并】，
        // 否则改个 URL 参数就能越权读别人的记录。
        if (admin && f.getOperator() != null && !f.getOperator().isBlank()) {
            spec = spec.and((root, q, cb) -> cb.equal(root.get("operator"), f.getOperator()));
        }
        if (f.getKeyword() != null && !f.getKeyword().isBlank()) {
            String pattern = "%" + escapeLike(f.getKeyword()) + "%";
            spec = spec.and((root, q, cb) -> cb.like(root.get("command"), pattern, '\\'));
        }
        if (f.getFrom() != null) {
            spec = spec.and((root, q, cb) ->
                cb.greaterThanOrEqualTo(root.get("createdAt"), f.getFrom()));
        }
        if (f.getTo() != null) {
            spec = spec.and((root, q, cb) -> cb.lessThanOrEqualTo(root.get("createdAt"), f.getTo()));
        }
        return spec;
    }

    private static Specification<CommandAudit> blockedBySystem() {
        return (root, q, cb) -> cb.and(
            cb.equal(root.get("allowed"), 0),
            cb.not(operatorRejectedPredicate(root, cb)),
            // 与 AuditRepositories.AuditRepo#statsByOperator 保持同一口径：
            // 「审批前占位」随后会走人工审批，不是最终拒绝，不能算进拦截数。
            // 两处口径不一致时，总览页与逐人统计会对不上同一个时间段。
            cb.not(preApprovalPlaceholderPredicate(root, cb)));
    }

    /**
     * 「审批前占位」：护栏不允许自动执行 / 危险操作需确认。
     *
     * <p>与 {@link #operatorRejectedPredicate} 同样要显式 isNotNull：
     * 字段为 NULL 时 LIKE 求值为 NULL，整条 and 变 NULL，
     * 那条记录会既不算拦下也不算拒执行，从统计里凭空消失。
     */
    private static Predicate preApprovalPlaceholderPredicate(Root<CommandAudit> root,
                                                             CriteriaBuilder cb) {
        Expression<String> reason = root.get("rejectReason");
        return cb.and(cb.isNotNull(reason),
            cb.or(
                cb.like(reason, CommandAudit.REASON_NEEDS_APPROVAL_PREFIX + "%"),
                cb.like(reason, CommandAudit.REASON_DANGEROUS_PREFIX + "%")));
    }

    private static Specification<CommandAudit> operatorRejected() {
        return (root, q, cb) -> operatorRejectedPredicate(root, cb);
    }

        // 注意：`NOT (reject_reason LIKE ...)` 在字段为 NULL 时求值是 NULL 而不是 true，
        // 那条记录会既不算「拦下」也不算「拒执行」，从统计里凭空消失 → 必须显式 isNotNull。
    private static Predicate operatorRejectedPredicate(Root<CommandAudit> root,
                                                       CriteriaBuilder cb) {
        Expression<String> reason = root.get("rejectReason");
        return cb.and(cb.isNotNull(reason),
            cb.like(reason, CommandAudit.REASON_OPERATOR_REJECTED_PREFIX + "%"));
    }

    static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    // ---------------- 写入 ----------------

    @Transactional(readOnly = true)
    public boolean hasFileVersionCreation(String id) {
        return hasFileVersionAction("创建文件版本 " + id);
    }

    public boolean hasFileVersionAction(String action) {
        return repo.existsBySourceAndCommand("FILE_VERSION", "[文件版本] " + action);
    }

    /** 写审计记录的唯一入口，独立事务，不受主流程回滚影响。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public CommandAudit record(Long hostId, String operator, String command, String source,
                               boolean allowed, String rejectReason,
                               Integer exitCode, String stdout, String stderr, long durationMs) {
        Long teamId = null;
        if (hostId != null && hostRepo != null && (config == null || !config.personalMode())) {
            teamId = hostRepo.findById(hostId).map(com.aiops.host.Host::getTeamId).orElse(null);
        }
        return writeRecord(hostId, teamId, operator, command, source, allowed, rejectReason,
            exitCode, stdout, stderr, durationMs);
    }

    /** 已在执行前取得归属时，使用该快照，避免执行期间迁组造成错账。 */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public CommandAudit recordWithTeam(Long hostId, Long teamId, String operator, String command, String source,
                                      boolean allowed, String rejectReason, Integer exitCode,
                                      String stdout, String stderr, long durationMs) {
        Long snapshot = config != null && config.personalMode() ? null : teamId;
        return writeRecord(hostId, snapshot, operator, command, source, allowed, rejectReason,
            exitCode, stdout, stderr, durationMs);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public CommandAudit recordForHost(com.aiops.host.Host host, String operator, String command, String source,
                                     boolean allowed, String rejectReason, Integer exitCode,
                                     String stdout, String stderr, long durationMs) {
        Long snapshot = config != null && config.personalMode() ? null : host.getTeamId();
        return writeRecord(host.getId(), snapshot, operator, command, source, allowed, rejectReason,
            exitCode, stdout, stderr, durationMs);
    }

    private CommandAudit writeRecord(Long hostId, Long teamId, String operator, String command, String source,
                                     boolean allowed, String rejectReason, Integer exitCode,
                                     String stdout, String stderr, long durationMs) {
        CommandAudit a = new CommandAudit();
        a.setHostId(hostId);
        a.setTeamId(teamId);
        a.setOperator(operator);
        a.setCommand(redactOnly(command));
        a.setSource(source);
        a.setAllowed(allowed ? 1 : 0);
        a.setRejectReason(truncateReason(redactOnly(rejectReason)));
        a.setExitCode(exitCode);
        // 命令输出可能带口令/密钥/私钥，落库前脱敏并限行
        a.setStdout(sanitize(stdout));
        a.setStderr(sanitize(stderr));
        a.setDurationMs((int) Math.min(durationMs, Integer.MAX_VALUE));

        CommandAudit saved;
        if (config != null && config.fortressAuditChain()) {
            a.setHashVersion(2);
            /*
             * 哈希链：每条记录带上「上一条的哈希 + 本条内容」的 SHA-256。
             * 任何一条被改、或者中间被删，下一条的 prev_hash 就对不上。
             * 局限：删掉链尾本身发现不了（没有外部锚点），所以只宣称「可发现中间篡改」。
             */
            // Match the precision of command_audit.created_at before hashing.
            a.setCreatedAt((a.getCreatedAt() == null ? Instant.now() : a.getCreatedAt())
                .truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
            if (chainCoordinator != null) {
                saved = chainCoordinator.append(a);
            } else {
                synchronized (chainLock) {
                    saved = persist(a, true);
                }
            }
        } else {
            saved = persist(a, false);
        }

        // 单条高危操作实时通知管理员；失败不能影响审计本身
        if (!allowed && securityAlerts != null && isHighRisk(rejectReason)) {
            try {
                securityAlerts.notifyHighRisk(operator, hostId, command, rejectReason);
            } catch (RuntimeException ignored) {
                // 告警失败只丢告警，不丢审计
            }
        }
        return saved;
    }

    private CommandAudit persist(CommandAudit audit, boolean chained) {
        if (writeTransaction == null) return append(audit, chained);
        return writeTransaction.execute(status -> append(audit, chained));
    }

    private CommandAudit append(CommandAudit audit, boolean chained) {
        if (chained) {
            String prev = repo.findTopByEntryHashNotNullOrderByIdDesc()
                .map(CommandAudit::getEntryHash).orElse(null);
            audit.setPrevHash(prev);
            audit.setEntryHash(chainHash(prev, audit));
        }
        return repo.save(audit);
    }

    /** 计算一条记录的哈希；包级可见，便于单测直接验证。 */
    static String chainHash(String prev, CommandAudit a) {
        return sha256Hex((prev == null ? "" : prev) + "|" + canonical(a));
    }

    /** 参与哈希的字段：除 id 外的全部关键信息，输出用摘要代替原文。 */
    static String canonical(CommandAudit a) {
        String original = String.join("\u0001",
            nz(a.getOperator()),
            nz(a.getCommand()),
            nz(a.getSource()),
            String.valueOf(a.getAllowed()),
            nz(a.getRejectReason()),
            a.getHostId() == null ? "" : a.getHostId().toString(),
            a.getExitCode() == null ? "" : a.getExitCode().toString(),
            a.getCreatedAt() == null ? ""
                : String.valueOf(a.getCreatedAt().truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toEpochMilli()),
            sha256Hex(nz(a.getStdout())),
            sha256Hex(nz(a.getStderr())),
            a.getDurationMs() == null ? "" : a.getDurationMs().toString());
        return a.getHashVersion() != null && a.getHashVersion() >= 2
            ? original + "\u0001team:" + (a.getTeamId() == null ? "" : a.getTeamId()) : original;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    static String sha256Hex(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * 校验哈希链；返回检查条数、是否完整、第一处断点。
     *
     * <p>校验的是<b>最新</b>的 N 条入链记录（篡改高发的正是近期记录）。
     * 审计实体带 MEDIUMTEXT 输出列，一次载入过多记录会占大量内存，
     * 上限钉在 {@link #CHAIN_VERIFY_MAX}。窗口未覆盖到的更早记录本次不校验，
     * 返回值里如实说明。
     */
    @Transactional(readOnly = true)
    public java.util.Map<String, Object> verifyChain(int limit) {
        int max = Math.min(Math.max(limit, 1), CHAIN_VERIFY_MAX);
        long total = repo.countByEntryHashNotNull();
        int checked = 0;
        Long brokenAt = null;
        String reason = null;
        // 分页读取，每页处理完即可释放这一页的大字段，避免 5000 条完整实体同时驻留堆。
        // 按 id 降序处理：相邻两条中，较高 id 的 prev_hash 必须等于较低 id 的 entry_hash。
        String higherPrevHash = null;
        Long higherId = null;
        CommandAudit lastProcessed = null;
        int size = Math.min(CHAIN_PAGE_SIZE, max);
        for (int page = 0; checked < max && brokenAt == null; page++) {
            org.springframework.data.domain.Slice<CommandAudit> result =
                repo.findChained(PageRequest.of(page, size));
            if (result.isEmpty()) {
                break;
            }
            for (CommandAudit a : result.getContent()) {
                if (checked == max) break;
                checked++;
                if (!chainHash(a.getPrevHash(), a).equals(a.getEntryHash())) {
                    brokenAt = a.getId();
                    reason = "这条记录的内容与哈希不一致：记录被修改过";
                    break;
                }
                if (higherId != null
                    && !java.util.Objects.equals(higherPrevHash, a.getEntryHash())) {
                    // 较高 id 记录的 prev_hash 接不上当前这条的 entry_hash，断点在高 id 那侧
                    brokenAt = higherId;
                    reason = "上一条的哈希对不上：可能有记录被删除或被改动";
                    break;
                }
                higherPrevHash = a.getPrevHash();
                higherId = a.getId();
                lastProcessed = a;
            }
        }
        if (brokenAt == null && checked == total && lastProcessed != null
            && lastProcessed.getPrevHash() != null) {
            // 窗口盖住了全链，最低 id 就该是链首；带着前置哈希说明更早的记录被删过
            brokenAt = lastProcessed.getId();
            reason = "链首记录的前置哈希不为空：链上更早的记录可能被删除";
        }
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("enabled", config != null && config.fortressAuditChain());
        out.put("checked", checked);
        out.put("totalChained", total);
        out.put("valid", brokenAt == null);
        out.put("brokenAt", brokenAt);
        out.put("message", reason);
        out.put("note", "只校验已入链记录；链尾本身被删除无法由链自身发现。"
            + (checked < total ? " 本次校验最新的 " + checked + " 条，更早的 " + (total - checked) + " 条未校验。" : ""));
        return out;
    }

    private static boolean isHighRisk(String reason) {
        if (reason == null) {
            return false;
        }
        return reason.contains("硬拒绝") || reason.contains("危险");
    }

    private static String truncateReason(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= 255 ? s : s.substring(0, 250) + "...";
    }

    // ---------------- 输出脱敏 ----------------
    // AI 排查时 cat/grep 出的内容可能包含数据库口令、API key、私钥等，
    // 若随 stdout 明文入库，会使审计页成为敏感信息汇聚点。
    // 宁可漏杀不可误杀过度：脱敏是兜底而非内容审查，规则宁窄勿宽。
    // 新审计记录的命令、原因和输出均做规则脱敏；历史哈希链不原地改写。

    static final String MASK = "***";
    static final int MAX_LINES = 200;

    /**
     * 赋值/冒号形态的敏感键：password=xxx、PASSWORD: xxx、db_pass=xxx、apiKey: xxx。
     * 支持普通赋值与 JSON 中带引号的键和值；未加引号的短值保持原样。
     */
    private static final Pattern ASSIGNMENT = Pattern.compile(
        "(?i)((?:password|passwd|pwd|secret|token|api[-_]?key)[\\w-]*[\"']?\\s*(?:=>|[:=])\\s*)"
        + "(?:\"((?:\\\\.|[^\"\\\\\\r\\n])*)\"|'((?:\\\\.|[^'\\\\\\r\\n])*)'|([^\\s,;\"'}]{4,}))");

    /** PEM 私钥块：BEGIN 到 END 整块替换（含头尾行）。 */
    private static final Pattern PEM_BLOCK = Pattern.compile(
        "-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?(?:-----END [A-Z ]*PRIVATE KEY-----|\\z)");

    /** Authorization 标头可能使用全小写令牌，不能依赖高熵检测。 */
    private static final Pattern AUTHORIZATION = Pattern.compile(
        "(?i)(authorization[\"']?\\s*[:=]\\s*[\"']?(?:bearer|basic)\\s+)([^\\s\"',}]+)");

    private static final Pattern SECRET_OPTION = Pattern.compile(
        "(?i)(--(?:password|passwd|secret|token|api[-_]?key)(?:=|\\s+))"
            + "(?:\"[^\"\\r\\n]*\"|'[^'\\r\\n]*'|[^\\s;]+)");

    /**
     * 短选项形式的凭据：{@code mysql -pSecret}、{@code redis-cli -a Pass}、
     * {@code curl -u user:pass}、{@code sshpass -p Pass}。
     *
     * <p>为什么必须绑命令名判：{@code -p} 在 ssh/scp 上是端口、在 mysql 上是口令。
     * 一刀切会把 {@code ssh -p 22} 抹成 {@code ssh -p ***}，反而丢掉有用信息。
     * 这里只认确实承载口令的几条命令，宁可少认也不误伤。
     */
    private static final Pattern SHORT_CRED_SEGMENT = Pattern.compile(
        "(?i)\\b(mysql|mysqldump|mysqladmin|mariadb|mariadb-dump|redis-cli|curl|sshpass)\\b"
            + "([^|;&\\n]*)");

    /** 连接串凭据：scheme://user:pass@host 的 user:pass@ 部分。 */
    private static final Pattern URL_CREDENTIALS = Pattern.compile(
        "(\\w+://)([^/\\s:@]+):([^/\\s:@]+)@");

    /**
     * 高熵疑似密钥：≥20 位的大小写+数字（可含 -_）混合串，以及 JWT 形态 eyJ 开头三段式。
     * 要求同时含字母和数字且不是纯小写单词，压误伤。
     */
    private static final Pattern HIGH_ENTROPY = Pattern.compile(
        "(?<![\\w.-])(?:eyJ[\\w-]+\\.[\\w-]+\\.[\\w-]+|[A-Za-z0-9_-]{20,})(?![\\w.-])");
    private static final Pattern HAS_UPPER = Pattern.compile("[A-Z]");
    private static final Pattern HAS_LOWER = Pattern.compile("[a-z]");
    private static final Pattern HAS_DIGIT = Pattern.compile("[0-9]");

    /** 脱敏 + 截断，stdout/stderr 落库前唯一入口。 */
    public static String sanitize(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return truncate(redact(text));
    }

    /**
     * 只脱敏、不截行。
     *
     * <p>给批量结果这类「每台主机各存一份、本就分段」的存档用：它们不需要
     * 200 行的总量截断（截了模型就看不到全貌），但同样不能把明文凭据落库。
     */
    public static String redactOnly(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return redact(text);
    }

    private static String redact(String text) {
        String out = text;

        Matcher pem = PEM_BLOCK.matcher(out);
        if (pem.find()) {
            out = pem.replaceAll(Matcher.quoteReplacement(MASK));
        }

        StringBuilder sb = new StringBuilder();
        Matcher m = ASSIGNMENT.matcher(out);
        while (m.find()) {
            // 保留引号，避免把 JSON 的敏感字段替换成非法 JSON。
            String replacement = m.group(1) + (m.group(2) != null ? "\"" + MASK + "\""
                : m.group(3) != null ? "'" + MASK + "'" : MASK);
            m.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        m.appendTail(sb);
        out = sb.toString();

        out = AUTHORIZATION.matcher(out).replaceAll("$1" + Matcher.quoteReplacement(MASK));
        out = SECRET_OPTION.matcher(out).replaceAll("$1" + Matcher.quoteReplacement(MASK));
        // 短选项凭据：mysql/mysqldump -pX、redis-cli -a X、curl -u user:pass、sshpass -p X。
        // SECRET_OPTION 只认 --password= 这类长写法，`mysql -uroot -pSecret123`
        // 会原样落库 —— 审计表里躺明文口令，正好和"审计可追溯"的定位相反。
        out = redactShortCredentialOptions(out);

        out = URL_CREDENTIALS.matcher(out).replaceAll("$1" + Matcher.quoteReplacement(MASK) + "@");

        // 高熵串：逐个候选判断字符构成，替换值本身（保留前缀键，前面已处理）
        StringBuilder sb2 = new StringBuilder();
        Matcher h = HIGH_ENTROPY.matcher(out);
        while (h.find()) {
            String candidate = h.group();
            String replacement = isHighEntropy(candidate) ? MASK : candidate;
            h.appendReplacement(sb2, Matcher.quoteReplacement(replacement));
        }
        h.appendTail(sb2);
        return sb2.toString();
    }

    /** 按命令名把短选项承载的口令抹成掩码。 */
    private static String redactShortCredentialOptions(String text) {
        Matcher m = SHORT_CRED_SEGMENT.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String exe = m.group(1).toLowerCase(java.util.Locale.ROOT);
            m.appendReplacement(sb,
                Matcher.quoteReplacement(m.group(1) + maskShortOptions(exe, m.group(2))));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String maskShortOptions(String exe, String args) {
        String mask = Matcher.quoteReplacement(MASK);
        return switch (exe) {
            // mysql 系与 sshpass：-pX（粘连）和 -p X（分开）都是口令；
            // 裸 -p 表示交互输入，不动；-p 后紧跟另一个选项说明没带值，也不动。
            case "mysql", "mysqldump", "mysqladmin", "mariadb", "mariadb-dump", "sshpass" ->
                args.replaceAll("(?<=\\s)-p(\\S+)", "-p" + mask)
                    .replaceAll("(?<=\\s)-p\\s+(?!-)(\\S+)", "-p " + mask);
            case "redis-cli" ->
                args.replaceAll("(?<=\\s)-a(\\S+)", "-a" + mask)
                    .replaceAll("(?<=\\s)-a\\s+(?!-)(\\S+)", "-a " + mask);
            case "curl" ->
                args.replaceAll("(?<=\\s)-u(\\S+)", "-u" + mask)
                    .replaceAll("(?<=\\s)-u\\s+(?!-)(\\S+)", "-u " + mask)
                    .replaceAll("(?<=\\s)--user(?:=|\\s+)(?!-)(\\S+)", "--user=" + mask);
            default -> args;
        };
    }

    private static boolean isHighEntropy(String s) {
        if (s.startsWith("eyJ")) {
            return true; // JWT 三段式已由正则保证形态
        }
        return HAS_UPPER.matcher(s).find() && HAS_LOWER.matcher(s).find()
            && HAS_DIGIT.matcher(s).find();
    }

    /** stdout/stderr 仅存前 200 行，超出加截断标记（保留既有截断语义的行数版）。 */
    private static String truncate(String text) {
        if (text == null) {
            return null;
        }
        String[] lines = text.split("\n", -1);
        if (lines.length <= MAX_LINES) {
            return text;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < MAX_LINES; i++) {
            sb.append(lines[i]).append('\n');
        }
        sb.append("...[截断，共 ").append(lines.length).append(" 行]");
        return sb.toString();
    }
}
