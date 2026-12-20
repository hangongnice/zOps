package com.aiops.alert;

import lombok.Getter;
import lombok.Setter;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.repo.AlertRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Set;

/** 告警规则：团队平台管理员管理全局规则，个人账号管理自己的主机规则。 */
@RestController
@RequestMapping("/api/alert-rules")
public class AlertRuleController {
    private final com.aiops.user.IdentityPolicy identity;
    private final com.aiops.host.HostService hosts;

    private boolean personal() { return identity.personalMode(); }

    private static final Set<String> METRICS = Set.of(
        AlertRule.METRIC_CPU, AlertRule.METRIC_MEM, AlertRule.METRIC_DISK, AlertRule.METRIC_LOAD);
    private static final Set<String> COMPARATORS = Set.of(
        AlertRule.OP_GT, AlertRule.OP_GE, AlertRule.OP_LT, AlertRule.OP_LE);
    private static final Set<String> LEVELS = Set.of(
        AlertRule.LEVEL_WARNING, AlertRule.LEVEL_CRITICAL);

    private final AlertRepositories.AlertRuleRepo ruleRepo;
    private final AlertRepositories.OpsAlertRepo alertRepo;
    private final UserRepositories.UserRepo userRepo;
    private final AlertRuleAiService aiService;

    public AlertRuleController(AlertRepositories.AlertRuleRepo ruleRepo,
                               AlertRepositories.OpsAlertRepo alertRepo,
                               UserRepositories.UserRepo userRepo,
                               com.aiops.user.IdentityPolicy identity,
                               com.aiops.host.HostService hosts,
                               AlertRuleAiService aiService) {
        this.ruleRepo = ruleRepo;
        this.alertRepo = alertRepo;
        this.userRepo = userRepo;
        this.identity = identity;
        this.hosts = hosts;
        this.aiService = aiService;
    }

    @PostMapping("/ai-draft")
    public ApiResponse<AlertRuleAiService.DraftResponse> aiDraft(
        @RequestBody(required = false) AlertRuleAiService.DraftRequest body,
        HttpServletRequest req) {
        boolean personalMode = personal();
        SysUser user = requireEditor(req, personalMode);
        if (aiService == null) {
            throw new BizException(503, "AI 规则生成服务暂未就绪");
        }
        return ApiResponse.ok(aiService.draft(user, personalMode, body));
    }

    @GetMapping
    public ApiResponse<List<RuleView>> list(HttpServletRequest req) {
        boolean personalMode = personal();
        SysUser user = requireEditor(req, personalMode);
        return ApiResponse.ok(ruleRepo.findAllByOrderByIdAsc().stream()
            .filter(r -> !personalMode || (r.personalRule()
                ? user.getUsername().equals(r.getCreatedBy()) : "system".equals(r.getCreatedBy())))
            .map(r -> view(r, user, personalMode)).toList());
    }

    @PostMapping
    public ApiResponse<RuleView> create(@RequestBody RuleRequest body, HttpServletRequest req) {
        boolean personalMode = personal();
        SysUser admin = requireEditor(req, personalMode);
        AlertRule rule = new AlertRule();
        rule.setCreatedBy(admin.getUsername());
        apply(rule, body);
        constrain(rule, admin, personalMode);
        return ApiResponse.ok(view(ruleRepo.save(rule), admin, personalMode));
    }

    @PutMapping("/{id}")
    @Transactional
    public ApiResponse<RuleView> update(@PathVariable Long id, @RequestBody RuleRequest body,
                                        HttpServletRequest req) {
        boolean personalMode = personal();
        SysUser user = requireEditor(req, personalMode);
        AlertRule rule = ruleRepo.lockById(id)
            .orElseThrow(() -> new BizException(404, "规则不存在：" + id));
        requireOwned(rule, user, personalMode);
        boolean wasPersonal = rule.personalRule();
        RuleView previous = view(rule, user, personalMode);
        apply(rule, body);
        constrain(rule, user, personalMode || wasPersonal);
        if (!previous.equals(view(rule, user, personalMode))) {
            alertRepo.resolveForRule(id, Instant.now());
        }
        return ApiResponse.ok(view(ruleRepo.save(rule), user, personalMode));
    }

    /**
     * 删规则不删告警：历史告警留着，ops_alert 里已经拷了一份规则名与阈值，
     * 删掉规则也不会让过去的记录变成"无主"。
     */
    @DeleteMapping("/{id}")
    @Transactional
    public ApiResponse<Void> delete(@PathVariable Long id, HttpServletRequest req) {
        boolean personalMode = personal();
        SysUser user = requireEditor(req, personalMode);
        AlertRule rule = ruleRepo.lockById(id)
            .orElseThrow(() -> new BizException(404, "规则不存在"));
        requireOwned(rule, user, personalMode);
        alertRepo.resolveForRule(id, Instant.now());
        ruleRepo.deleteById(id);
        return ApiResponse.ok(null);
    }

    private void apply(AlertRule rule, RuleRequest body) {
        if (body == null) {
            throw new BizException(400, "缺少规则内容");
        }
        String name = body.getName() == null ? "" : body.getName().trim();
        if (name.isEmpty()) {
            throw new BizException(400, "规则名称不能为空");
        }
        if (name.length() > 64) {
            throw new BizException(400, "规则名称太长（最多 64 字）");
        }
        String metric = body.getMetric() == null ? "" : body.getMetric().trim();
        if (!METRICS.contains(metric)) {
            throw new BizException(400, "不支持的指标：" + metric);
        }
        String comparator = body.getComparator() == null ? AlertRule.OP_GT : body.getComparator().trim();
        if (!COMPARATORS.contains(comparator)) {
            throw new BizException(400, "不支持的比较方式：" + comparator);
        }
        if (body.getThreshold() == null) {
            throw new BizException(400, "阈值不能为空");
        }
        double upperBound = AlertRule.METRIC_LOAD.equals(metric) ? 100000 : 100;
        if (!Double.isFinite(body.getThreshold()) || body.getThreshold() < 0 || body.getThreshold() > upperBound) {
            throw new BizException(400, "阈值超出合理范围：" + body.getThreshold());
        }
        int duration = body.getDurationCount() == null ? 1 : body.getDurationCount();
        if (duration < 1 || duration > 60) {
            throw new BizException(400, "连续次数要在 1~60 之间");
        }
        String level = body.getLevel() == null ? AlertRule.LEVEL_WARNING : body.getLevel().trim();
        if (!LEVELS.contains(level)) {
            throw new BizException(400, "不支持的告警级别：" + level);
        }
        String scope = body.getScope() == null ? AlertRule.SCOPE_ALL : body.getScope().trim();
        if (!AlertRule.SCOPE_ALL.equals(scope) && !AlertRule.SCOPE_HOSTS.equals(scope)) {
            throw new BizException(400, "不支持的作用范围：" + scope);
        }
        String targetIds = null;
        if (AlertRule.SCOPE_HOSTS.equals(scope)) {
            targetIds = normalizeHostIds(body.getTargetIds());
            if (targetIds == null) {
                throw new BizException(400, "作用范围选了指定主机，但没填主机 ID");
            }
        }

        rule.setName(name);
        rule.setMetric(metric);
        rule.setComparator(comparator);
        rule.setThreshold(body.getThreshold());
        rule.setDurationCount(duration);
        AlertPriority priority = body.priority == null && level.equals(rule.getLevel())
            ? AlertPriority.of(rule.getPriority(),level) : AlertPriority.of(body.priority,level);
        rule.setLevel(priority.level());
        rule.setPriority(priority.name());
        rule.setScope(scope);
        rule.setTargetIds(targetIds);
        rule.setEnabled(body.getEnabled() == null || body.getEnabled() != 0 ? 1 : 0);
    }

    /** "1, 2,3" → "1,2,3"；非数字直接拒绝，避免拼进 SQL 之外的匹配逻辑时静默失效。 */
    private static String normalizeHostIds(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (String part : raw.split(",")) {
            String p = part.trim();
            if (p.isEmpty()) {
                continue;
            }
            try {
                long id = Long.parseLong(p);
                if (id <= 0) {
                    throw new NumberFormatException();
                }
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(id);
            } catch (NumberFormatException e) {
                throw new BizException(400, "主机 ID 只能填数字：" + p);
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private SysUser requireEditor(HttpServletRequest req, boolean personalMode) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null || !Integer.valueOf(1).equals(u.getStatus())) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        if (!personalMode && !identity.isPlatformAdmin(u)) {
            throw new BizException(403, "只有管理员可以修改告警规则");
        }
        return u;
    }

    private void requireOwned(AlertRule rule, SysUser user, boolean personalMode) {
        if ((personalMode || rule.personalRule()) && (!rule.personalRule() || !user.getUsername().equals(rule.getCreatedBy()))) {
            throw new BizException(403, "只能管理自己创建的主机规则，预置规则只读");
        }
    }

    private void constrain(AlertRule rule, SysUser user, boolean owned) {
        // 私有规则即使由团队平台管理员修改也保留归属，不能升级成全局规则。
        if (!owned) return;
        if (AlertRule.SCOPE_HOSTS.equals(rule.getScope())) {
            for (String id : rule.getTargetIds().split(",")) {
                com.aiops.host.Host host = hosts.require(Long.parseLong(id));
                if (!user.getUsername().equals(host.getCreatedBy())) {
                    throw new BizException(403, "只能选择自己添加的主机");
                }
                hosts.assertCanManageHost(host, user.getUsername());
            }
            rule.setScope(AlertRule.SCOPE_OWNED_HOSTS);
        } else {
            rule.setScope(AlertRule.SCOPE_OWNED);
        }
    }

    private RuleView view(AlertRule rule, SysUser user, boolean personalMode) {
        return toView(rule, rule.personalRule() ? user.getUsername().equals(rule.getCreatedBy()) : !personalMode);
    }

    private static RuleView toView(AlertRule r, boolean editable) {
        return new RuleView(r.getId(), r.getName(), r.getMetric(), r.getComparator(),
            r.getThreshold(), r.getDurationCount(), r.getLevel(),
            AlertRule.SCOPE_OWNED.equals(r.getScope()) ? "all" : AlertRule.SCOPE_OWNED_HOSTS.equals(r.getScope()) ? "hosts" : r.getScope(),
            r.getTargetIds(), r.getEnabled(), r.getCreatedBy(),
            str(r.getCreatedAt()), str(r.getUpdatedAt()), editable, r.getPriority());
    }

    private static String str(Instant t) {
        return t == null ? null : t.toString();
    }

    /** 请求体：字段名与前端表单一致，全部可空（由 apply 逐项校验并给中文错误）。 */
    public static class RuleRequest {
        @Getter @Setter
        private String name;
        @Getter @Setter
        private String metric;
        @Getter @Setter
        private String comparator;
        @Getter @Setter
        private Double threshold;
        @Getter @Setter
        private Integer durationCount;
        @Getter @Setter
        private String level;
        @Getter @Setter
        private String priority;
        @Getter @Setter
        private String scope;
        @Getter @Setter
        private String targetIds;
        @Getter @Setter
        private Integer enabled;
    }

    public record RuleView(Long id, String name, String metric, String comparator,
                           Double threshold, Integer durationCount, String level, String scope,
                           String targetIds, Integer enabled, String createdBy,
                           String createdAt, String updatedAt, boolean editable, String priority) {
    }
}
