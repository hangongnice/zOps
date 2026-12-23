package com.aiops.inspect;

import com.aiops.common.BizException;
import com.aiops.common.CronSupport;
import com.aiops.config.DistributedLeaseService;
import com.aiops.host.HostService;
import com.aiops.repo.InspectRepositories;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZonedDateTime;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** 巡检策略的增删改查与调度。 */
@Service
public class InspectionService {
    private static final Logger log = LoggerFactory.getLogger(InspectionService.class);

    private final InspectRepositories.InspectionPolicyRepo repo;
    private final HostService hostService;
    private final InspectionEngine engine;
    @Autowired(required = false)
    private DistributedLeaseService leases;

    /** 测试用：不注入执行引擎。 */
    public InspectionService(InspectRepositories.InspectionPolicyRepo repo, HostService hostService) {
        this(repo, hostService, null);
    }

    @Autowired
    public InspectionService(InspectRepositories.InspectionPolicyRepo repo, HostService hostService,
                             InspectionEngine engine) {
        this.repo = repo;
        this.hostService = hostService;
        this.engine = engine;
    }

    @Transactional(readOnly = true)
    public List<InspectionPolicy> list(String username, boolean admin) {
        if (admin) {
            return repo.findAllByOrderByIdAsc();
        }
        // 用户名缺失时不能按 created_by = null 查，否则会带出归属为空的历史脏数据
        if (username == null) {
            return List.of();
        }
        return repo.findByCreatedByOrderByIdAsc(username);
    }

    @Transactional
    public InspectionPolicy create(InspectionPolicy req, String operator) {
        return create(req, operator, null);
    }

    @Transactional
    public InspectionPolicy create(InspectionPolicy req, String operator, String requestKey) {
        validate(req);
        String key = normalizeRequestKey(requestKey);
        String fingerprint = key == null ? null : creationFingerprint(req);
        if (key != null) {
            InspectionPolicy existing = matchingCreation(req, operator, key);
            if (existing != null) return existing;
        }
        assertHostsUsable(req, operator);
        InspectionPolicy p = new InspectionPolicy();
        apply(p, req);
        p.setCreatedBy(operator);
        p.setCreationKey(key);
        p.setCreationFingerprint(fingerprint);
        // 尽早触发唯一索引；并发冲突由事务外的控制器查询已提交结果。
        return repo.saveAndFlush(p);
    }

    /** 创建前查询或并发冲突后读取；冲突恢复必须在失败事务结束后调用。 */
    @Transactional(readOnly = true)
    public InspectionPolicy matchingCreation(InspectionPolicy req, String operator, String requestKey) {
        String key = normalizeRequestKey(requestKey);
        if (key == null) return null;
        InspectionPolicy existing = repo.findByCreatedByAndCreationKey(operator, key).orElse(null);
        if (existing == null) return null;
        validate(req);
        if (!creationFingerprint(req).equals(existing.getCreationFingerprint())) {
            throw new BizException(409, "这次创建请求的内容已变化，请先刷新策略列表确认原请求是否成功");
        }
        return existing;
    }

    private static String normalizeRequestKey(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.trim();
        try {
            String normalized = UUID.fromString(value).toString();
            if (!normalized.equalsIgnoreCase(value)) throw new IllegalArgumentException();
            return normalized;
        } catch (IllegalArgumentException e) {
            throw new BizException(400, "创建请求标识格式不正确");
        }
    }

    private static String creationFingerprint(InspectionPolicy req) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : List.of(req.getName().trim(), joinHostIds(parseHostIds(req.getHostIds())),
                    req.getFocus().trim(), CronSupport.normalize(req.getCronExpr()),
                    String.valueOf(req.getEnabled() == null ? 1 : req.getEnabled()),
                    String.valueOf(req.getMailNotify() == null ? 1 : req.getMailNotify()))) {
                byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    @Transactional
    public InspectionPolicy update(Long id, InspectionPolicy req, String operator) {
        InspectionPolicy p = requireOwned(id, operator);
        validate(req);
        assertHostsUsable(req, operator);
        apply(p, req);
        return repo.save(p);
    }

    @Transactional
    public void delete(Long id, String operator) {
        repo.delete(requireOwned(id, operator));
    }

    private org.springframework.core.task.TaskExecutor executor = Runnable::run;

    @Autowired
    public void setScheduledExecutor(@org.springframework.beans.factory.annotation.Qualifier("scheduledWorkExecutor")
                                     org.springframework.core.task.TaskExecutor executor) { this.executor = executor; }

    /**
     * 同一策略不重入；其他策略由有界工作池独立执行。
     *
     * <p>各实例扫描启用策略，执行前持有策略租约并重新检查到期时间。
     */
    @Scheduled(fixedRate = 1000, initialDelay = 20_000)
    public void tick() {
        if (engine == null) {
            return;
        }
        ZonedDateTime now = ZonedDateTime.now();
        for (InspectionPolicy candidate : repo.findByEnabled(1)) {
            if (!CronSupport.due(candidate.getCronExpr(), candidate.getLastRunAt(), candidate.getCreatedAt(), now)
                    || !engine.reserve(candidate.getId())) continue;
            try {
                executor.execute(() -> {
                    try {
                        InspectionPolicy p = repo.findById(candidate.getId()).orElse(null);
                        if (p == null || !Integer.valueOf(1).equals(p.getEnabled())
                                || !CronSupport.due(p.getCronExpr(), p.getLastRunAt(), p.getCreatedAt(), ZonedDateTime.now())) return;
                        var started = java.time.Instant.now();
                        if (leases != null) {
                            engine.checkLease(p.getId());
                            // Record the occurrence before executing so a crashed replica cannot replay it.
                            if (repo.claimScheduledRun(p.getId(), p.getLastRunAt(), started) == 1) engine.runWhileReserved(p);
                        } else {
                            try { engine.runWhileReserved(p); }
                            finally { repo.updateLastRun(p.getId(), started); }
                        }
                    } catch (RuntimeException e) { log.warn("巡检策略 {} 调度失败：{}", candidate.getId(), e.getMessage()); }
                    finally { engine.release(candidate.getId()); }
                });
            } catch (RuntimeException e) {
                engine.release(candidate.getId());
                log.warn("巡检执行队列已满，稍后重试：{}", candidate.getId());
            }
        }
    }

    void validate(InspectionPolicy req) {
        if (req.getName() == null || req.getName().isBlank()) {
            throw new BizException(400, "请填写策略名");
        }
        if (parseHostIds(req.getHostIds()).isEmpty()) {
            throw new BizException(400, "请至少选择一台主机");
        }
        if (req.getFocus() == null || req.getFocus().isBlank()) {
            throw new BizException(400, "请填写关注点");
        }
        try {
            CronExpression.parse(CronSupport.normalize(req.getCronExpr()));
        } catch (RuntimeException e) {
            throw new BizException(400, "cron 表达式不合法：" + req.getCronExpr());
        }
    }

    private void assertHostsUsable(InspectionPolicy req, String operator) {
        for (Long hostId : parseHostIds(req.getHostIds())) {
            var host = hostService.require(hostId);
            hostService.assertCanUse(host, operator);
            if (!Integer.valueOf(0).equals(req.getEnabled())) host.requireFingerprint();
        }
    }

    private InspectionPolicy requireOwned(Long id, String operator) {
        return requireOwned(id, operator, "只有创建这个策略的人可以修改或删除它");
    }

    /** 执行入口同样按创建人判定：管理员可以查看全部策略，但不能替别人跑巡检、花别人的模型额度。 */
    public InspectionPolicy requireExecutable(Long id, String username) {
        return requireOwned(id, username, "只有创建这个策略的人可以执行它");
    }

    private InspectionPolicy requireOwned(Long id, String operator, String forbiddenMessage) {
        InspectionPolicy p = repo.findById(id)
            .orElseThrow(() -> new BizException(404, "找不到这个巡检策略"));
        if (p.getCreatedBy() == null || !p.getCreatedBy().equals(operator)) {
            throw new BizException(403, forbiddenMessage);
        }
        return p;
    }

    private void apply(InspectionPolicy target, InspectionPolicy req) {
        target.setName(req.getName().trim());
        target.setHostIds(joinHostIds(parseHostIds(req.getHostIds())));
        target.setFocus(req.getFocus().trim());
        target.setCronExpr(CronSupport.normalize(req.getCronExpr()));
        target.setEnabled(req.getEnabled() == null ? 1 : req.getEnabled());
        target.setMailNotify(req.getMailNotify() == null ? 1 : req.getMailNotify());
    }

    public static List<Long> parseHostIds(String raw) {
        List<Long> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String s : raw.split(",")) {
            String t = s.trim();
            if (t.isEmpty()) {
                continue;
            }
            try {
                out.add(Long.parseLong(t));
            } catch (NumberFormatException ignored) {
                // 脏数据跳过，不让一条坏 ID 拖垮整个策略
            }
        }
        return out;
    }

    public static String joinHostIds(List<Long> ids) {
        StringBuilder sb = new StringBuilder();
        for (Long id : ids) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(id);
        }
        return sb.toString();
    }
}
