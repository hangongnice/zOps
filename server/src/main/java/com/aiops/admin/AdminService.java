package com.aiops.admin;

import com.aiops.audit.CommandAudit;
import com.aiops.config.PermissionMode;
import com.aiops.config.SystemConfigService;
import com.aiops.llm.FreeModelConfigService;
import com.aiops.llm.LlmConfigService;
import com.aiops.llm.UserLlmUsage;
import com.aiops.repo.AuditRepositories;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 管理台的全部聚合查询。
 *
 * <p>四块看板合在一个服务里：用户使用总览、运营分析、安全中心、模型管理。
 * 它们都是只读聚合、共享同一组仓储，拆成四个类只会让管理台模块更难追踪。
 *
 * <p>只用聚合查询取计数与时间戳，不加载 transcript / stdout 这类大字段：
 * 管理台一次要看全部用户，逐行拉实体会把内存和响应体一起撑大。
 */
@Service
public class AdminService {

    private static final Logger log = LoggerFactory.getLogger(AdminService.class);

    private static final int TOP_USERS = 20;
    private static final int RECENT_LIMIT = 10;
    private static final int TOP_LIMIT = 5;
    private static final int FAILED_TOP_LIMIT = 3;
    private static final int ACTION_LIMIT = 20;

    private final UserRepositories.UserRepo userRepo;
    private final HostRepositories.HostRepo hostRepo;
    private final SessionRepositories.SessionRepo sessionRepo;
    private final AuditRepositories.AuditRepo auditRepo;
    private final UserRepositories.UsageRepo usageRepo;
    private final FreeModelConfigService freeConfig;
    private final SystemConfigService configService;

    public AdminService(UserRepositories.UserRepo userRepo,
                        HostRepositories.HostRepo hostRepo,
                        SessionRepositories.SessionRepo sessionRepo,
                        AuditRepositories.AuditRepo auditRepo,
                        UserRepositories.UsageRepo usageRepo,
                        FreeModelConfigService freeConfig,
                        SystemConfigService configService) {
        this.userRepo = userRepo;
        this.hostRepo = hostRepo;
        this.sessionRepo = sessionRepo;
        this.auditRepo = auditRepo;
        this.usageRepo = usageRepo;
        this.freeConfig = freeConfig;
        this.configService = configService;
    }

    // ==================== 一、用户使用总览 ====================

    @Transactional(readOnly = true)
    public Map<String, Object> overview() {
        List<SysUser> users = currentUsers();

        Map<String, Long> hostCounts = new HashMap<>();
        for (Object[] row : hostRepo.countByOwner()) {
            hostCounts.put((String) row[0], longOf(row[1]));
        }

        Map<String, SessionStat> sessionStats = new HashMap<>();
        for (Object[] row : sessionRepo.statsByOwner()) {
            sessionStats.put((String) row[0],
                new SessionStat(longOf(row[1]), longOf(row[2]), instantOf(row[3])));
        }

        Map<String, AuditStat> auditStats = new HashMap<>();
        for (Object[] row : auditRepo.statsByOperator()) {
            auditStats.put((String) row[0],
                new AuditStat(longOf(row[1]), longOf(row[2]), longOf(row[3]), instantOf(row[4])));
        }

        Instant todayStart = LocalDate.now()
            .atStartOfDay(ZoneId.systemDefault()).toInstant();

        long userCount = users.size();
        long enabledUserCount = 0;
        long activeToday = 0;
        long hostCount = 0;
        long sessionCount = 0;
        long roundCount = 0;
        long commandCount = 0;
        long deniedCommandCount = 0;
        long operatorRejectedCommandCount = 0;
        long pendingPasswordChangeCount = 0;
        long disabledUserCount = 0;

        List<Map<String, Object>> rows = new ArrayList<>(users.size());
        for (SysUser u : users) {
            boolean enabled = u.getStatus() != null && u.getStatus() == 1;
            if (enabled) {
                enabledUserCount++;
            }
            if (!enabled) {
                disabledUserCount++;
            }
            if (enabled && u.getMustChangePassword() != null && u.getMustChangePassword() == 1) {
                pendingPasswordChangeCount++;
            }

            SessionStat session = sessionStats.get(u.getUsername());
            AuditStat audit = auditStats.get(u.getUsername());

            long userSessionCount = session == null ? 0 : session.sessions();
            long userRoundCount = session == null ? 0 : session.rounds();
            long userCommandCount = audit == null ? 0 : audit.commands();
            long userDeniedCount = audit == null ? 0 : audit.denied();
            long userOperatorRejectedCount = audit == null ? 0 : audit.operatorRejected();
            long userHostCount = hostCounts.getOrDefault(u.getUsername(), 0L);

            Instant lastActivityAt = laterOf(
                session == null ? null : session.lastAt(),
                audit == null ? null : audit.lastAt());
            // 登录、排查会话、命令执行任一发生在今天就算活跃；停用账号也保留真实活动痕迹。
            Instant lastSeen = laterOf(u.getLastLoginAt(), lastActivityAt);
            if (lastSeen != null && !lastSeen.isBefore(todayStart)) {
                activeToday++;
            }

            hostCount += userHostCount;
            sessionCount += userSessionCount;
            roundCount += userRoundCount;
            commandCount += userCommandCount;
            deniedCommandCount += userDeniedCount;
            operatorRejectedCommandCount += userOperatorRejectedCount;

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", u.getId());
            row.put("username", u.getUsername());
            row.put("nickname", u.getNickname());
            row.put("role", u.getRole());
            row.put("status", u.getStatus());
            row.put("lastLoginAt", u.getLastLoginAt());
            row.put("createdAt", u.getCreatedAt());
            row.put("hostCount", userHostCount);
            row.put("sessionCount", userSessionCount);
            row.put("roundCount", userRoundCount);
            row.put("commandCount", userCommandCount);
            row.put("deniedCount", userDeniedCount);
            row.put("operatorRejectedCount", userOperatorRejectedCount);
            row.put("lastActivityAt", lastActivityAt);
            rows.add(row);
        }

        // 最近活动的排前面；都没有活动的按 id 升序，保证顺序稳定。
        rows.sort(Comparator
            .comparing((Map<String, Object> r) -> (Instant) r.get("lastActivityAt"),
                Comparator.nullsLast(Comparator.reverseOrder()))
            .thenComparingLong(r -> (Long) r.get("id")));

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("userCount", userCount);
        totals.put("enabledUserCount", enabledUserCount);
        totals.put("hostCount", hostCount);
        totals.put("sessionCount", sessionCount);
        totals.put("roundCount", roundCount);
        totals.put("commandCount", commandCount);
        totals.put("deniedCommandCount", deniedCommandCount);
        totals.put("operatorRejectedCommandCount", operatorRejectedCommandCount);
        totals.put("activeToday", activeToday);
        totals.put("pendingPasswordChangeCount", pendingPasswordChangeCount);
        totals.put("disabledUserCount", disabledUserCount);

        Map<String, Object> freeUsage = freeUsage();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totals", totals);
        result.put("users", rows);
        result.put("daily", dailyStats());
        result.put("freeUsage", freeUsage);
        result.put("riskAlerts", riskAlerts(pendingPasswordChangeCount, freeUsage, todayStart));
        result.put("commandQuality", commandQuality(todayStart));
        result.put("blockedTop", blockedTop());
        result.put("recentActivity", recentActivity());
        return result;
    }

    /**
     * 平台免费模型用量（所有用户合计）。
     *
     * 查询失败的统计返回 null，成功读取的另一组数据仍然保留。
     */
    private Map<String, Object> freeUsage() {
        long todayRequests = 0;
        long todayTokens = 0;
        long todayUsers = 0;
        long totalRequests = 0;
        long totalTokens = 0;
        long maxRequests = 0;
        long maxTokens = 0;
        boolean todayAvailable = true;
        boolean totalsAvailable = true;
        try {
            LocalDate today = LocalDate.now(ZoneId.systemDefault());
            for (UserLlmUsage usage : usageRepo.findByUsageDate(today)) {
                if (usage.getRequests() > 0 || usage.getTokens() > 0) {
                    todayUsers++;
                }
                todayRequests += usage.getRequests();
                todayTokens += usage.getTokens();
                maxRequests = Math.max(maxRequests, usage.getRequests());
                maxTokens = Math.max(maxTokens, usage.getTokens());
            }
        } catch (RuntimeException e) {
            todayAvailable = false;
            log.warn("读取当日模型用量失败", e);
        }
        try {
            List<Object[]> sums = usageRepo.sumAllTime();
            if (sums != null && !sums.isEmpty() && sums.get(0) != null) {
                Object[] row = sums.get(0);
                totalRequests = row.length > 0 ? longOf(row[0]) : 0;
                totalTokens = row.length > 1 ? longOf(row[1]) : 0;
            }
        } catch (RuntimeException e) {
            totalsAvailable = false;
            log.warn("读取累计模型用量失败", e);
        }

        Map<String, Object> freeUsage = new LinkedHashMap<>();
        freeUsage.put("todayRequests", todayAvailable ? todayRequests : null);
        freeUsage.put("todayTokens", todayAvailable ? todayTokens : null);
        freeUsage.put("todayUsers", todayAvailable ? todayUsers : null);
        freeUsage.put("totalRequests", totalsAvailable ? totalRequests : null);
        freeUsage.put("totalTokens", totalsAvailable ? totalTokens : null);
        freeUsage.put("dailyRequestLimit", freeConfig.dailyRequests());
        freeUsage.put("dailyTokenLimit", freeConfig.dailyTokens());
        freeUsage.put("ratePerMinute", freeConfig.ratePerMinute());
        // 限额是「每个用户每天」的，不是平台总额：比例必须按个人用量算，
        // 否则两个用户各用 60 次（个人上限 100）会被合计成 120/100，误报成额度已满。
        freeUsage.put("maxUserRequests", todayAvailable ? maxRequests : null);
        freeUsage.put("maxUserTokens", todayAvailable ? maxTokens : null);
        freeUsage.put("maxUserUsagePct", todayAvailable ? usagePct(maxRequests, maxTokens, freeConfig) : null);
        return freeUsage;
    }

    /** 单人最高用量占个人每日限额的百分比（请求与 token 取较大者）。 */
    private static double usagePct(long requests, long tokens, FreeModelConfigService cfg) {
        double pct = 0;
        long requestLimit = cfg.dailyRequests();
        long tokenLimit = cfg.dailyTokens();
        if (requestLimit > 0) pct = Math.max(pct, (double) requests / requestLimit * 100);
        if (tokenLimit > 0) pct = Math.max(pct, (double) tokens / tokenLimit * 100);
        return Math.round(pct * 10.0) / 10.0;
    }

    private static Map<String, Object> alert(String level, String title,
                                             String detail, String route) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("level", level);
        m.put("title", title);
        m.put("detail", detail);
        m.put("route", route);
        return m;
    }

    private List<Map<String, Object>> riskAlerts(long pendingPasswordChangeCount,
                                                 Map<String, Object> freeUsage,
                                                 Instant todayStart) {
        List<Map<String, Object>> alerts = new ArrayList<>();

        if (configService.globalPermissionMode() == PermissionMode.FULL_AUTO) {
            alerts.add(alert("danger", "当前默认模式为全自动完全放行", "请核对全局默认值和成员授权", "settings"));
        } else if (configService.globalPermissionMode() == PermissionMode.AUTO) {
            alerts.add(alert("warning", "AI 可在自审后跳过人工确认直接执行命令",
                "审批模式为「自动 + AI 自审」，可在「设置 → 执行与插件」改回默认模式",
                "settings"));
        }
        if (pendingPasswordChangeCount > 0) {
            alerts.add(alert("warning",
                "有 " + pendingPasswordChangeCount + " 个账号仍在使用管理员重置的密码",
                "提醒对方尽快修改", "users"));
        }

        // 与后台「今日用量」同口径：按最高个人占比，不拿平台合计除以单人限额
        double maxPct = doubleOf(freeUsage.get("maxUserUsagePct")) / 100.0;
        if (freeUsage.get("todayRequests") == null || freeUsage.get("totalRequests") == null) {
            alerts.add(alert("warning", "部分模型用量暂不可用", "检查用量数据服务后刷新", "models"));
        }
        if (maxPct >= 0.8) {
            alerts.add(alert("warning",
                "有一个账号今日免费模型额度已使用 " + Math.round(maxPct * 100) + "%",
                "接近上限时该账号会被拒绝，可提前调整额度", "models"));
        }

        Object[] counts = firstRow(auditRepo.commandCountsSince(todayStart));
        long allowed = counts == null ? 0 : longOf(counts[0]);
        long denied = counts == null ? 0 : longOf(counts[1]);
        long total = allowed + denied;
        if (total >= 10 && denied * 100 / total >= 20) {
            alerts.add(alert("warning",
                "今日命令拦截率偏高（" + (denied * 100 / total) + "%）",
                "建议去操作审计看看是什么命令被拦下", "audit"));
        }

        if (alerts.isEmpty()) {
            alerts.add(alert("ok", "平台运行正常，无待处理风险", "", null));
        }
        return alerts;
    }

    private Map<String, Object> commandQuality(Instant todayStart) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("today", qualitySince(todayStart));
        m.put("last7d", qualitySince(Instant.now().minus(Duration.ofDays(7))));
        m.put("failedTop", failedTop());
        return m;
    }

    private Map<String, Object> qualitySince(Instant since) {
        Object[] row = firstRow(auditRepo.qualitySince(since));
        long executed = row == null ? 0 : longOf(row[0]);
        long succeeded = row == null ? 0 : longOf(row[1]);
        double avg = row == null || row[2] == null ? 0 : ((Number) row[2]).doubleValue();

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("executed", executed);
        m.put("succeeded", succeeded);
        m.put("successRate", executed == 0
            ? 0 : Math.round(succeeded * 1000.0 / executed) / 10.0);
        m.put("avgDurationMs", Math.round(avg));
        return m;
    }

    private List<Map<String, Object>> failedTop() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Object[] row : auditRepo.failedCommandsSince(
                Instant.now().minus(Duration.ofDays(7)), PageRequest.of(0, FAILED_TOP_LIMIT))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("command", row[0]);
            m.put("count", longOf(row[1]));
            list.add(m);
        }
        return list;
    }

    private List<Map<String, Object>> blockedTop() {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Object[] row : auditRepo.blockedCommandsSince(
                Instant.now().minus(Duration.ofDays(7)), PageRequest.of(0, TOP_LIMIT))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("command", row[0]);
            m.put("count", longOf(row[1]));
            m.put("lastAt", row[2]);
            list.add(m);
        }
        return list;
    }

    private List<Map<String, Object>> recentActivity() {
        Map<Long, String> hostNames = new HashMap<>();
        for (Object[] row : hostRepo.idAndName()) {
            hostNames.put(longOf(row[0]), (String) row[1]);
        }

        List<Map<String, Object>> list = new ArrayList<>();
        for (Object[] row : auditRepo.recentActivity(PageRequest.of(0, RECENT_LIMIT))) {
            Long hostId = row[2] == null ? null : ((Number) row[2]).longValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("auditId", longOf(row[0]));
            m.put("operator", row[1]);
            m.put("hostName", hostId == null
                ? "" : hostNames.getOrDefault(hostId, "已删除主机"));
            m.put("command", row[3]);
            m.put("result", resultOf(row[5], row[6], row[7]));
            m.put("createdAt", row[8]);
            list.add(m);
        }
        return list;
    }

    private static String resultOf(Object allowed, Object rejectReason, Object exitCode) {
        boolean executed = allowed != null && ((Number) allowed).intValue() == 1;
        if (!executed) {
            String reason = rejectReason == null ? "" : rejectReason.toString();
            return reason.startsWith(CommandAudit.REASON_OPERATOR_REJECTED_PREFIX)
                ? "OPERATOR_REJECTED" : "BLOCKED";
        }
        if (exitCode == null) {
            return "RECORDED";
        }
        return ((Number) exitCode).intValue() == 0 ? "SUCCESS" : "FAILED";
    }

    /** 近 30 天（含今天）按天汇总会话数、命令数与去重活跃用户数。 */
    private List<Map<String, Object>> dailyStats() {
        ZoneId zone = ZoneId.systemDefault();
        LocalDate end = LocalDate.now(zone);
        LocalDate start = end.minusDays(29);
        Instant since = start.atStartOfDay(zone).toInstant();

        Map<LocalDate, DayAgg> byDay = new LinkedHashMap<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            byDay.put(d, new DayAgg());
        }

        Map<LocalDate, Long> tokensByDay = new HashMap<>();
        try {
            for (Object[] row : usageRepo.sumTokensByDay(start, end)) {
                tokensByDay.put((LocalDate) row[0], longOf(row[1]));
            }
        } catch (RuntimeException e) {
            log.warn("读取每日 Token 失败（可能未执行 sql/012）：{}", e.getMessage());
        }

        for (Object[] row : sessionRepo.findOwnerAndCreatedAtSince(since)) {
            DayAgg agg = byDay.get(dayOf(row[1], zone));
            if (agg == null) {
                continue;
            }
            agg.sessions++;
            addUser(agg, row[0]);
        }
        for (Object[] row : auditRepo.findOperatorAndCreatedAtSince(since)) {
            DayAgg agg = byDay.get(dayOf(row[1], zone));
            if (agg == null) {
                continue;
            }
            agg.commands++;
            addUser(agg, row[0]);
        }

        List<Map<String, Object>> daily = new ArrayList<>(byDay.size());
        for (Map.Entry<LocalDate, DayAgg> entry : byDay.entrySet()) {
            DayAgg agg = entry.getValue();
            Map<String, Object> day = new LinkedHashMap<>();
            day.put("date", entry.getKey().format(DateTimeFormatter.ISO_LOCAL_DATE));
            day.put("sessions", agg.sessions);
            day.put("commands", agg.commands);
            day.put("activeUsers", agg.users.size());
            day.put("tokens", tokensByDay.getOrDefault(entry.getKey(), 0L));
            daily.add(day);
        }
        return daily;
    }

    private static LocalDate dayOf(Object value, ZoneId zone) {
        Instant instant = instantOf(value);
        return instant == null ? null : LocalDate.ofInstant(instant, zone);
    }

    private static void addUser(DayAgg agg, Object user) {
        if (user != null) {
            agg.users.add((String) user);
        }
    }

    // ==================== 二、运营分析 ====================

    /**
     * 用量趋势、用户排行、额度、用户漏斗、模型分布。
     *
     * <p>Token 只统计平台免费模型（user_llm_usage 记录的范围），用户自带 Key 不在其中。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> analytics(int days) {
        int span = days == 30 ? 30 : 7;
        LocalDate end = LocalDate.now(ZoneId.systemDefault());
        LocalDate start = end.minusDays(span - 1L);
        Instant weekAgo = Instant.now().minus(Duration.ofDays(7));

        List<SysUser> users = currentUsers();
        Set<String> registered = new HashSet<>();
        for (SysUser u : users) {
            registered.add(u.getUsername());
        }

        List<Map<String, Object>> usageTrend = usageTrend(start, end);

        List<Map<String, Object>> userUsageTop = userUsageTop(start, end, users, span);

        long peakRequests = 0, peakTokens = 0;
        boolean usageKnown = true;
        long todayRequests = 0;
        long todayTokens = 0;
        try {
            for (UserLlmUsage u : usageRepo.findByUsageDate(end)) {
                todayRequests += u.getRequests();
                todayTokens += u.getTokens();
                peakRequests = Math.max(peakRequests, u.getRequests());
                peakTokens = Math.max(peakTokens, u.getTokens());
            }
        } catch (RuntimeException e) {
            usageKnown = false;
            // 同上
        }
        Map<String, Object> quota = new LinkedHashMap<>();
        quota.put("maxUserRequests", usageKnown ? peakRequests : null);
        quota.put("maxUserTokens", usageKnown ? peakTokens : null);
        quota.put("dailyRequests", freeConfig.dailyRequests());
        quota.put("dailyTokens", freeConfig.dailyTokens());
        quota.put("ratePerMinute", freeConfig.ratePerMinute());
        quota.put("todayRequests", todayRequests);
        quota.put("todayTokens", todayTokens);

        Set<String> withHost = distinctIntersect(registered, hostRepo.distinctOwners());
        Set<String> withSession = distinctIntersect(registered, sessionRepo.distinctOwners());

        Set<String> active7d = activeUsers7d(users, registered, weekAgo);

        Map<String, Object> funnel = new LinkedHashMap<>();
        funnel.put("registered", (long) registered.size());
        funnel.put("withHost", (long) withHost.size());
        funnel.put("withSession", (long) withSession.size());
        funnel.put("active7d", (long) active7d.size());

        List<Map<String, Object>> modelDistribution = modelDistribution();

        long sessionCount = 0;
        long roundCount = 0;
        for (Object[] row : sessionRepo.statsByOwner()) {
            sessionCount += longOf(row[1]);
            roundCount += longOf(row[2]);
        }
        Map<String, Object> sessionDepth = new LinkedHashMap<>();
        sessionDepth.put("sessionCount", sessionCount);
        sessionDepth.put("roundCount", roundCount);
        sessionDepth.put("avgRounds", sessionCount == 0
            ? 0 : Math.round(roundCount * 10.0 / sessionCount) / 10.0);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("days", span);
        result.put("usageTrend", usageTrend);
        result.put("userUsageTop", userUsageTop);
        result.put("quota", quota);
        result.put("funnel", funnel);
        result.put("modelDistribution", modelDistribution);
        result.put("sessionDepth", sessionDepth);
        return result;
    }

    /** 按天用量趋势；sql/012 未执行时整段降级为 0，不影响其他看板。 */
    private List<Map<String, Object>> usageTrend(LocalDate start, LocalDate end) {
        Map<LocalDate, long[]> byDay = new LinkedHashMap<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            byDay.put(d, new long[]{0, 0});
        }
        try {
            for (Object[] row : usageRepo.sumByDay(start, end)) {
                LocalDate d = (LocalDate) row[0];
                long[] agg = byDay.get(d);
                if (agg != null) {
                    agg[0] = longOf(row[1]);
                    agg[1] = longOf(row[2]);
                }
            }
        } catch (RuntimeException e) {
            // sql/012 未执行时趋势整段降级为 0
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<LocalDate, long[]> e : byDay.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("date", e.getKey().toString());
            m.put("requests", e.getValue()[0]);
            m.put("tokens", e.getValue()[1]);
            out.add(m);
        }
        return out;
    }

    /** 按用户汇总的用量排行；只保留有实际用量的账号，最多 {@link #TOP_USERS} 个。 */
    private List<Map<String, Object>> userUsageTop(LocalDate start, LocalDate end,
                                                   List<SysUser> users, int span) {
        Map<Long, long[]> usageByUser = new HashMap<>();
        try {
            for (Object[] row : usageRepo.sumByUserSince(start, end)) {
                usageByUser.put(((Number) row[0]).longValue(),
                    new long[]{longOf(row[1]), longOf(row[2])});
            }
        } catch (RuntimeException e) {
            // 同上：用量表缺失时不影响其他统计
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (SysUser u : users) {
            long[] v = usageByUser.get(u.getId());
            if (v == null || (v[0] == 0 && v[1] == 0)) {
                continue;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("username", u.getUsername());
            m.put("nickname", u.getNickname());
            m.put("requests", v[0]);
            m.put("tokens", v[1]);
            m.put("avgDailyTokens", v[1] / span);
            out.add(m);
        }
        out.sort(Comparator.comparingLong(
            (Map<String, Object> m) -> (Long) m.get("tokens")).reversed());
        if (out.size() > TOP_USERS) {
            out = new ArrayList<>(out.subList(0, TOP_USERS));
        }
        return out;
    }

    /** 最近 7 天活跃账号：最后登录、会话或审计任一发生即算；只统计当前已注册账号。 */
    private Set<String> activeUsers7d(List<SysUser> users, Set<String> registered,
                                      Instant weekAgo) {
        Set<String> active = new HashSet<>();
        for (SysUser u : users) {
            if (u.getLastLoginAt() != null && !u.getLastLoginAt().isBefore(weekAgo)) {
                active.add(u.getUsername());
            }
        }
        try {
            for (Object[] row : sessionRepo.findOwnerAndCreatedAtSince(weekAgo)) {
                if (row[0] != null) {
                    active.add((String) row[0]);
                }
            }
            for (Object[] row : auditRepo.findOperatorAndCreatedAtSince(weekAgo)) {
                if (row[0] != null) {
                    active.add((String) row[0]);
                }
            }
        } catch (RuntimeException e) {
            // 活跃统计降级为只看最后登录时间
        }
        active.retainAll(registered);
        return active;
    }

    /** 会话使用的模型分布；空值统一归到「未记录」。 */
    private List<Map<String, Object>> modelDistribution() {
        List<Map<String, Object>> out = new ArrayList<>();
        Map<String, Long> modelCounts = new LinkedHashMap<>();
        for (Object[] row : sessionRepo.countByModel()) {
            String model = row[0] == null || row[0].toString().isBlank()
                ? "未记录" : row[0].toString();
            modelCounts.merge(model, longOf(row[1]), Long::sum);
        }
        modelCounts.entrySet().stream()
            .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
            .forEach(e -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("model", e.getKey());
                m.put("sessions", e.getValue());
                out.add(m);
            });
        return out;
    }

    // ==================== 三、安全中心 ====================

    /**
     * 平台安全体检、账号风险、命令风险与敏感操作流水。只做聚合读取，不加载命令输出等大字段。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> security() {
        List<SysUser> users = currentUsers();
        Instant now = Instant.now();
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        Instant weekAgo = now.minus(Duration.ofDays(7));
        Instant monthAgo = now.minus(Duration.ofDays(30));
        Instant createdBefore = now.minus(Duration.ofDays(7));

        List<Map<String, Object>> pending = new ArrayList<>();
        List<Map<String, Object>> longInactive = new ArrayList<>();
        List<Map<String, Object>> disabled = new ArrayList<>();
        long adminCount = 0;

        for (SysUser u : users) {
            boolean enabled = u.getStatus() != null && u.getStatus() == 1;
            // 个人版没有管理员：遗留 ADMIN 数据不计入平台管理员数
            if (enabled && !configService.personalMode() && u.isAdmin()) {
                adminCount++;
            }
            if (enabled && u.getMustChangePassword() != null && u.getMustChangePassword() == 1) {
                pending.add(account(u));
            }
            if (!enabled) {
                disabled.add(account(u));
            }
            boolean oldEnough = u.getCreatedAt() != null && u.getCreatedAt().isBefore(createdBefore);
            boolean neverOrLongAgo = u.getLastLoginAt() == null
                || u.getLastLoginAt().isBefore(monthAgo);
            if (enabled && oldEnough && neverOrLongAgo) {
                longInactive.add(account(u));
            }
        }

        List<Map<String, Object>> blockedTop = new ArrayList<>();
        for (Object[] row : auditRepo.blockedCommandsSince(weekAgo, PageRequest.of(0, TOP_LIMIT))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("command", row[0]);
            m.put("count", longOf(row[1]));
            blockedTop.add(m);
        }

        List<Map<String, Object>> rejectReasons = new ArrayList<>();
        for (Object[] row : auditRepo.rejectReasonsSince(weekAgo, PageRequest.of(0, TOP_LIMIT))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("reason", row[0] == null ? "" : row[0]);
            m.put("count", longOf(row[1]));
            rejectReasons.add(m);
        }

        List<Map<String, Object>> sensitiveActions = new ArrayList<>();
        for (Object[] row : auditRepo.sensitiveActions(PageRequest.of(0, ACTION_LIMIT))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("auditId", longOf(row[0]));
            m.put("operator", row[1]);
            m.put("action", row[2]);
            m.put("createdAt", row[3]);
            sensitiveActions.add(m);
        }

        Map<String, Object> quota = quota(today);

        List<Map<String, Object>> issues = new ArrayList<>();
        int score = 100;

        if (configService.globalPermissionMode() == PermissionMode.FULL_AUTO) {
            score -= 25;
            issues.add(issue("danger", "当前默认模式为全自动完全放行", "请核对全局默认值和成员授权", "settings"));
        } else if (configService.globalPermissionMode() == PermissionMode.AUTO) {
            score -= 25;
            issues.add(issue("danger", "审批模式为自动 + AI 自审",
                "AI 会在自审后直接执行命令，可在「设置 → 执行与插件」改回默认模式",
                "settings"));
        }
        if (!pending.isEmpty()) {
            score -= Math.min(15, pending.size() * 5);
            issues.add(issue("warning", "有 " + pending.size() + " 个账号仍在使用管理员重置的密码",
                "提醒对方尽快修改", "users"));
        }

        double quotaPct = (double) quota.get("maxUsagePct");
        if (quotaPct >= 90) {
            score -= 10;
            issues.add(issue("warning", "今日免费模型额度已使用 " + Math.round(quotaPct) + "%",
                "接近上限时用户会被拒绝，可提前调整额度", "models"));
        }

        Object[] counts = firstRow(auditRepo.commandCountsSince(weekAgo));
        long allowed = counts == null ? 0 : longOf(counts[0]);
        long denied = counts == null ? 0 : longOf(counts[1]);
        long total = allowed + denied;
        if (total >= 10 && denied * 100 / total >= 20) {
            score -= 10;
            issues.add(issue("warning",
                "近 7 天命令拦截率偏高（" + (denied * 100 / total) + "%）",
                "建议去操作审计看看是什么命令被拦下", "audit"));
        }

        score = Math.max(0, score);
        String grade = score >= 90 ? "优秀"
            : score >= 70 ? "良好"
            : score >= 50 ? "需关注" : "有风险";

        Map<String, Object> accounts = new LinkedHashMap<>();
        accounts.put("pendingPasswordChange", pending);
        accounts.put("longInactive", longInactive);
        accounts.put("disabled", disabled);
        accounts.put("adminCount", adminCount);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("score", score);
        result.put("grade", grade);
        result.put("issues", issues);
        result.put("blockedTop", blockedTop);
        result.put("rejectReasons", rejectReasons);
        result.put("accounts", accounts);
        result.put("sensitiveActions", sensitiveActions);
        result.put("quota", quota);
        return result;
    }

    private Map<String, Object> quota(LocalDate today) {
        long requests = 0;
        long tokens = 0;
        long maxRequests = 0;
        long maxTokens = 0;
        try {
            for (UserLlmUsage u : usageRepo.findByUsageDate(today)) {
                requests += u.getRequests();
                tokens += u.getTokens();
                maxRequests = Math.max(maxRequests, u.getRequests());
                maxTokens = Math.max(maxTokens, u.getTokens());
            }
        } catch (RuntimeException e) {
            // sql/012 未执行时整块降级为 0，不影响安全体检的其他部分
        }
        long requestLimit = freeConfig.dailyRequests();
        long tokenLimit = freeConfig.dailyTokens();
        int ratePerMinute = freeConfig.ratePerMinute();

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("todayRequests", requests);
        m.put("todayTokens", tokens);
        m.put("requestLimit", requestLimit);
        m.put("tokenLimit", tokenLimit);
        m.put("ratePerMinute", ratePerMinute);
        // 平台合计单列；占比按单人最高用量算，与前台「今日用量」一致
        m.put("maxUserRequests", maxRequests);
        m.put("maxUserTokens", maxTokens);
        m.put("maxUsagePct", usagePct(maxRequests, maxTokens, freeConfig));
        return m;
    }

    private static Map<String, Object> account(SysUser u) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("username", u.getUsername());
        m.put("nickname", u.getNickname());
        m.put("role", u.getRole());
        m.put("status", u.getStatus());
        m.put("lastLoginAt", u.getLastLoginAt());
        m.put("createdAt", u.getCreatedAt());
        return m;
    }

    private static Map<String, Object> issue(String level, String title,
                                             String detail, String route) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("level", level);
        m.put("title", title);
        m.put("detail", detail);
        m.put("route", route);
        return m;
    }

    // ==================== 四、模型管理 ====================

    /**
     * 平台免费模型配置 + 今日用量 + 每个用户的模型配置概览。
     *
     * <p>只返回「是否配置了 Key」，不返回明文，也不返回密文。
     */
    @Transactional(readOnly = true)
    public Map<String, Object> models() {
        Map<String, Object> free = new LinkedHashMap<>(freeConfig.snapshot());
        free.put("contextWindow", freeConfig.contextWindow());
        free.put("effort", freeConfig.effort());

        long todayRequests = 0;
        long todayTokens = 0;
        long maxRequests = 0;
        long maxTokens = 0;
        try {
            for (UserLlmUsage u : usageRepo.findByUsageDate(LocalDate.now())) {
                todayRequests += u.getRequests();
                todayTokens += u.getTokens();
                maxRequests = Math.max(maxRequests, u.getRequests());
                maxTokens = Math.max(maxTokens, u.getTokens());
            }
        } catch (RuntimeException e) {
            // sql/012 未执行时用量整段降级为 0
        }
        Map<String, Object> today = new LinkedHashMap<>();
        today.put("requests", todayRequests);
        today.put("tokens", todayTokens);
        // 额度按人发放：这里给单人最高用量，前端不能用合计除单人限额
        today.put("maxUserRequests", maxRequests);
        today.put("maxUserTokens", maxTokens);
        today.put("maxUserUsagePct", usagePct(maxRequests, maxTokens, freeConfig));

        List<Map<String, Object>> users = new ArrayList<>();
        for (SysUser u : currentUsers()) {
            users.add(userRow(u));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("free", free);
        result.put("today", today);
        result.put("users", users);
        return result;
    }

    private Map<String, Object> userRow(SysUser u) {
        String provider = trim(configService.get(
            LlmConfigService.userKey(u.getId(), LlmConfigService.KEY_PROVIDER)));
        String model = provider.isEmpty() ? "" : trim(configService.get(
            LlmConfigService.userKey(u.getId(), LlmConfigService.modelKey(provider))));
        String keyEnc = provider.isEmpty() ? null : configService.get(
            LlmConfigService.userKey(u.getId(), LlmConfigService.keyKey(provider)));
        boolean hasOwnKey = keyEnc != null && !keyEnc.isBlank();
        boolean webSearch = "true".equalsIgnoreCase(configService.get(
            LlmConfigService.userKey(u.getId(), LlmConfigService.KEY_WEB_SEARCH)));

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("username", u.getUsername());
        m.put("nickname", u.getNickname());
        m.put("hasOwnKey", hasOwnKey);
        m.put("provider", provider);
        m.put("model", model);
        m.put("webSearch", webSearch);
        m.put("complete", hasOwnKey && !model.isEmpty());
        return m;
    }

    /** Deleted accounts and old-name reservations are hidden from live account metrics. */
    private List<SysUser> currentUsers() {
        return userRepo.findAllByOrderByIdAsc().stream()
            .filter(u -> !Integer.valueOf(SysUser.STATUS_RETIRED).equals(u.getStatus()))
            .toList();
    }

    // ==================== 共用辅助 ====================

    private static Set<String> distinctIntersect(Set<String> registered, List<String> owners) {
        Set<String> out = new HashSet<>(owners);
        out.retainAll(registered);
        return out;
    }

    private static Object[] firstRow(List<Object[]> rows) {
        return rows == null || rows.isEmpty() ? null : rows.get(0);
    }

    private static long longOf(Object v) {
        return v instanceof Number ? ((Number) v).longValue() : 0L;
    }

    private static double doubleOf(Object v) {
        return v instanceof Number ? ((Number) v).doubleValue() : 0d;
    }

    private static Instant instantOf(Object value) {
        return value == null ? null : (Instant) value;
    }

    private static Instant laterOf(Instant a, Instant b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.isAfter(b) ? a : b;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private record SessionStat(long sessions, long rounds, Instant lastAt) {
    }

    private record AuditStat(long commands, long denied, long operatorRejected, Instant lastAt) {
    }

    private static final class DayAgg {
        long sessions;
        long commands;
        final Set<String> users = new HashSet<>();
    }
}
