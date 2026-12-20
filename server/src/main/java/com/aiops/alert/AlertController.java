package com.aiops.alert;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.domain.PageRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/** 告警中心的接口：列表、统计、确认与关闭。 */
@RestController
@RequestMapping("/api/alerts")
public class AlertController {
    /**
     * 有效平台身份：个人版没有管理员，遗留 ADMIN/OWNER 数据不产生特权。
     *
     * <p>可选注入：单测直接 new 出来时不装配，按「团队版真实角色」处理。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;

    private boolean effectiveAdmin(com.aiops.user.SysUser u) {
        return identity != null
            ? identity.isPlatformAdmin(u)
            : (u != null && com.aiops.user.SysUser.ROLE_ADMIN.equals(u.getRole()));
    }


    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.team.work.WorkLedger work;
    private final AlertRepositories.OpsAlertRepo alertRepo;
    private final HostService hostService;
    private final UserRepositories.UserRepo userRepo;
    private final com.aiops.config.SystemConfigService config;
    private final com.aiops.team.TeamMemberRepository teamMembers;
    private final AlertDiagnosisService diagnosis;

    public AlertController(AlertRepositories.OpsAlertRepo alertRepo, HostService hostService,
                           UserRepositories.UserRepo userRepo, com.aiops.config.SystemConfigService config,
                           com.aiops.team.TeamMemberRepository teamMembers, AlertDiagnosisService diagnosis) {
        this.alertRepo = alertRepo;
        this.hostService = hostService;
        this.userRepo = userRepo;
        this.config = config;
        this.teamMembers = teamMembers;
        this.diagnosis = diagnosis;
    }

    /**
     * 告警列表。
     *
     * <p>管理员看全平台；普通用户在数据库层按「主机归属」过滤后再分页，
     * 主机被删除后的历史告警只有管理员可见。status / level 可单独或组合筛选。
     */
    @GetMapping
    public ApiResponse<List<AlertView>> list(@RequestParam(required = false) String status,
                                             @RequestParam(required = false) String level,
                                             @RequestParam(defaultValue = "100") int limit,
                                             @RequestParam(defaultValue = "0") int page,
                                             HttpServletRequest req) {
        SysUser u = operator(req);
        String s = normalize(status, "状态", java.util.Set.of(
            OpsAlert.STATUS_OPEN, OpsAlert.STATUS_ACK, OpsAlert.STATUS_RESOLVED));
        String l = normalize(level, "级别", AlertPriority.FILTERS);
        if (page < 0 || page > 100_000) throw new BizException(400, "页码超出范围");
        PageRequest paging = PageRequest.of(page, Math.max(1, Math.min(limit, 500)));
        List<OpsAlert> rows;
        if (!effectiveAdmin(u)) {
            rows = alertRepo.findScopedVisible(visibleHostIds(u), u.getUsername(), u.getId(),
                !config.personalMode(), null, s, l, paging);
        } else {
            rows = alertRepo.findGlobalMatching(s, l, paging);
        }
        return ApiResponse.ok(toViews(rows, u));
    }

    @GetMapping("/overview")
    public ApiResponse<List<AlertView>> overview(HttpServletRequest req) {
        SysUser u = operator(req);
        var top = PageRequest.of(0, 3);
        var rows = effectiveAdmin(u) ? alertRepo.overviewGlobal(top)
            : alertRepo.overviewVisible(visibleHostIds(u), u.getUsername(), u.getId(), !config.personalMode(), top);
        return ApiResponse.ok(toViews(rows, u));
    }

    @GetMapping("/stats")
    public ApiResponse<Stats> stats(@RequestParam(required = false) String status,
                                    @RequestParam(required = false) String level, HttpServletRequest req) {
        SysUser u = operator(req);
        String s = normalize(status, "状态", java.util.Set.of(OpsAlert.STATUS_OPEN, OpsAlert.STATUS_ACK, OpsAlert.STATUS_RESOLVED));
        String l = normalize(level, "级别", AlertPriority.FILTERS);
        String severe = l == null || "critical".equals(l) ? "critical" : ("P0".equals(l) || "P1".equals(l) ? l : null);
        Instant since = Instant.now().minus(Duration.ofHours(24));
        if (effectiveAdmin(u)) {
            return ApiResponse.ok(new Stats(
                l == null ? alertRepo.countByStatus(OpsAlert.STATUS_OPEN) : alertRepo.countByStatusAndLevel(OpsAlert.STATUS_OPEN, l),
                severe != null ? alertRepo.countByStatusAndLevel(OpsAlert.STATUS_OPEN, severe) : 0,
                l == null ? alertRepo.countByStatus(OpsAlert.STATUS_ACK) : alertRepo.countByStatusAndLevel(OpsAlert.STATUS_ACK, l),
                l == null ? alertRepo.countResolvedSince(OpsAlert.STATUS_RESOLVED, since) : alertRepo.countResolvedSinceByLevel(OpsAlert.STATUS_RESOLVED, l, since),
                alertRepo.countGlobalMatching(s, l)));
        }
        List<Long> hostIds = visibleHostIds(u);
        boolean teamMode = !config.personalMode();
        return ApiResponse.ok(new Stats(
            alertRepo.countScopedVisible(hostIds, u.getUsername(), u.getId(), teamMode, OpsAlert.STATUS_OPEN, l, false, since),
            severe != null ? alertRepo.countScopedVisible(hostIds, u.getUsername(), u.getId(), teamMode, OpsAlert.STATUS_OPEN, severe, false, since) : 0,
            alertRepo.countScopedVisible(hostIds, u.getUsername(), u.getId(), teamMode, OpsAlert.STATUS_ACK, l, false, since),
            alertRepo.countScopedVisible(hostIds, u.getUsername(), u.getId(), teamMode, OpsAlert.STATUS_RESOLVED, l, true, since),
            alertRepo.countScopedMatching(hostIds, u.getUsername(), u.getId(), teamMode, s, l)));
    }

    /** 空字符串规范化为 null；非法枚举明确 400，避免静默返回空结果。 */
    private static String normalize(String value, String label, java.util.Set<String> allowed) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String v = value.strip();
        if (!allowed.contains(v)) {
            throw new BizException(400, label + "只能是 " + String.join(" / ", allowed));
        }
        return v;
    }

    /** 某台主机的告警（主机详情页用）。 */
    @GetMapping("/host/{hostId}")
    public ApiResponse<List<AlertView>> byHost(@PathVariable Long hostId,
                                               @RequestParam(defaultValue = "20") int limit,
                                               HttpServletRequest req) {
        SysUser u = operator(req);
        Host h = hostService.require(hostId);
        PageRequest page = PageRequest.of(0, Math.max(1, Math.min(limit, 200)));
        List<OpsAlert> rows;
        if (effectiveAdmin(u)) {
            rows = alertRepo.findByHostIdOrderByLastAtDesc(hostId, page);
        } else {
            hostService.assertCanView(h, u.getUsername());
            rows = alertRepo.findScopedVisible(List.of(hostId), u.getUsername(), u.getId(),
                !config.personalMode(), hostId, null, null, page);
        }
        return ApiResponse.ok(toViews(rows, u));
    }

    @PostMapping("/{id}/ack")
    @Transactional
    public ApiResponse<AlertView> ack(@PathVariable Long id, HttpServletRequest req) {
        SysUser u = operator(req);
        OpsAlert a = requireLocked(id);
        requireOperator(a, u);
        if (OpsAlert.STATUS_RESOLVED.equals(a.getStatus())) {
            throw new BizException(400, "这条告警已经恢复了，不需要再确认");
        }
        if (OpsAlert.STATUS_ACK.equals(a.getStatus())) return ApiResponse.ok(toView(a, u));
        a.setStatus(OpsAlert.STATUS_ACK);
        a.setAckBy(u.getUsername());
        a.setAckAt(Instant.now());
        return ApiResponse.ok(toView(alertRepo.save(a), u));
    }

    @PostMapping("/{id}/resolve")
    @Transactional
    public ApiResponse<AlertView> resolve(@PathVariable Long id, HttpServletRequest req) {
        SysUser u = operator(req);
        OpsAlert a = requireLocked(id);
        requireOperator(a, u);
        if (!OpsAlert.STATUS_RESOLVED.equals(a.getStatus())) {
            if (work != null && OpsAlert.SCOPE_TEAM.equals(a.getAlertScope()) && !config.personalMode()) {
                var role = teamMembers.findByTeamIdAndUserId(a.getScopeTeamId(),u.getId())
                    .map(com.aiops.team.TeamMember::getRole).orElse(null);
                work.checkResolution(a.getId(),a.getScopeTeamId(),u,role == com.aiops.team.TeamRole.ADMIN);
            }
            a.setStatus(OpsAlert.STATUS_RESOLVED);
            a.setResolvedAt(Instant.now());
            a = alertRepo.save(a);
        }
        return ApiResponse.ok(toView(a, u));
    }

    @PostMapping("/{id}/diagnose")
    public ApiResponse<AlertDiagnosis.View> diagnose(@PathVariable Long id, HttpServletRequest req) {
        SysUser u = operator(req);
        if (effectiveAdmin(u)) throw new BizException(403, "请使用有主机操作权限的运维账号发起诊断");
        return ApiResponse.ok(diagnosis.submit(id, u, a -> requireOperator(a, u)));
    }

    private OpsAlert requireLocked(Long id) {
        return alertRepo.lockById(id).orElseThrow(() -> new BizException(404, "告警不存在：" + id));
    }

    /**
     * 谁能处置一条告警：管理员，或这台主机的登记人。
     * 主机已被删除时只剩管理员能动——没有归属人可依据。
     */
    private void requireOperator(OpsAlert a, SysUser u) {
        if (effectiveAdmin(u)) {
            return;
        }
        Host h = hostService.find(a.getHostId()).orElseThrow(() -> new BizException(403, "主机不存在，无法处理告警"));
        hostService.assertCanUse(h, u.getUsername());
        if (!scopeVisible(a, h, u)) throw new BizException(403, "无权处理这条告警");
    }

    private SysUser operator(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    private List<Long> visibleHostIds(SysUser user) {
        List<Long> ids = hostService.listVisibleIds(user.getUsername());
        return ids.isEmpty() ? List.of(-1L) : ids;
    }

    private boolean scopeVisible(OpsAlert a, Host h, SysUser u) {
        if (a.getAlertScope() == null) return u.getUsername().equals(h.getCreatedBy());
        if (OpsAlert.SCOPE_PERSONAL.equals(a.getAlertScope()) || OpsAlert.SCOPE_OWNER.equals(a.getAlertScope())) {
            return u.getId().equals(a.getScopeOwnerId());
        }
        return OpsAlert.SCOPE_TEAM.equals(a.getAlertScope()) && !config.personalMode()
            && a.getScopeTeamId() != null && a.getScopeTeamId().equals(h.getTeamId());
    }

    private boolean canOperate(OpsAlert a, SysUser u) {
        if (effectiveAdmin(u)) return true;
        try { requireOperator(a, u); return true; }
        catch (BizException e) { return false; }
    }

    /** 列表使用批量快照计算展示权限；确认/关闭仍在写入时再次鉴权。 */
    private List<AlertView> toViews(List<OpsAlert> rows, SysUser user) {
        if (rows.isEmpty()) return List.of();
        if (effectiveAdmin(user)) return rows.stream().map(a -> toView(a, true, null)).toList();
        var results = diagnosis.views(rows, user);
        var ids = rows.stream().map(OpsAlert::getHostId).filter(java.util.Objects::nonNull).distinct().toList();
        var hosts = hostService.listByIds(ids).stream()
            .collect(java.util.stream.Collectors.toMap(Host::getId, java.util.function.Function.identity()));
        boolean teamMode = !config.personalMode();
        var teamIds = hosts.values().stream().map(Host::getTeamId).filter(java.util.Objects::nonNull).distinct().toList();
        var roles = teamMode && !teamIds.isEmpty()
            ? teamMembers.findActiveByUserIdAndTeamIdIn(user.getId(), teamIds).stream()
                .collect(java.util.stream.Collectors.toMap(com.aiops.team.TeamMember::getTeamId,
                    com.aiops.team.TeamMember::getRole))
            : java.util.Map.<Long, com.aiops.team.TeamRole>of();
        return rows.stream().map(a -> {
            Host host = hosts.get(a.getHostId());
            if (host == null) return toView(a, false, null);
            var role = host.getTeamId() == null ? null : roles.get(host.getTeamId());
            boolean canUse = "system".equals(user.getUsername()) || (teamMode && host.getTeamId() != null
                ? role != null && role.canOperate()
                : user.getUsername() != null && user.getUsername().equals(host.getCreatedBy()));
            boolean canOperate = canUse && scopeVisible(a, host, user);
            return toView(a, canOperate, canOperate ? results.get(a.getId()) : null);
        }).toList();
    }

    private AlertView toView(OpsAlert a, SysUser u) {
        boolean canOperate = canOperate(a, u);
        var result = canOperate && !effectiveAdmin(u) ? diagnosis.views(List.of(a), u).get(a.getId()) : null;
        return toView(a, canOperate, result);
    }

    private AlertView toView(OpsAlert a, boolean canOperate, AlertDiagnosis.View diagnosis) {
        return new AlertView(a.getId(), a.getRuleId(), a.getRuleName(), a.getHostId(), a.getHostName(),
            a.getMetric(), a.getValue(), a.getThreshold(), a.getLevel(), a.getStatus(),
            a.getFireCount(),
            str(a.getFirstAt()), str(a.getLastAt()), str(a.getResolvedAt()),
            a.getAckBy(), str(a.getAckAt()), a.getNote(), canOperate, diagnosis,a.getPriority(),a.getComparator(),
            OpsAlert.SCOPE_TEAM.equals(a.getAlertScope()) ? a.getScopeTeamId() : null);
    }

    private static String str(Instant t) {
        return t == null ? null : t.toString();
    }

    public record AlertView(Long id, Long ruleId, String ruleName, Long hostId, String hostName,
                            String metric, Double value, Double threshold, String level,
                            String status, Integer fireCount, String firstAt, String lastAt,
                            String resolvedAt, String ackBy, String ackAt, String note, boolean canOperate,
                            AlertDiagnosis.View diagnosis,String priority,String comparator, Long teamId) {
    }

    public record Stats(long open, long critical, long ack, long resolvedToday, long matched) {
    }
}
