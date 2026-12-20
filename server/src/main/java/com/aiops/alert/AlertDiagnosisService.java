package com.aiops.alert;

import com.aiops.agent.DutyDiagnosisService;
import com.aiops.common.BizException;
import com.aiops.config.DistributedLeaseService;
import com.aiops.config.DistributedLeaseService.LeaseHandle;
import com.aiops.metric.HostMetric;
import com.aiops.repo.AlertRepositories.AlertDiagnosisRepo;
import com.aiops.repo.AlertRepositories.OpsAlertRepo;
import com.aiops.repo.MetricRepositories.HostMetricRepo;
import com.aiops.user.SysUser;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.DependsOn;
import org.springframework.core.task.TaskExecutor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import static com.aiops.alert.AlertDiagnosis.Status.*;

/** 告警内的诊断结果随发起人隔离，复用排查会话的访问边界。 */
@Service
@DependsOn({"schemaStartupCheck", "singleInstanceGuard"})
public class AlertDiagnosisService {
    private static final Logger log = LoggerFactory.getLogger(AlertDiagnosisService.class);

    private final AlertDiagnosisRepo diagnoses;
    private final OpsAlertRepo alerts;
    private final HostMetricRepo metrics;
    private final DutyDiagnosisService duty;
    private final TaskExecutor executor;
    private final TransactionTemplate transactions;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DistributedLeaseService leases;
    private static final String INTERRUPTED = "服务中断，诊断未完成";

    public AlertDiagnosisService(AlertDiagnosisRepo diagnoses, OpsAlertRepo alerts, HostMetricRepo metrics,
                                 DutyDiagnosisService duty, @Qualifier("orchestratorExecutor") TaskExecutor executor,
                                 TransactionTemplate transactions) {
        this.diagnoses = diagnoses;
        this.alerts = alerts;
        this.metrics = metrics;
        this.duty = duty;
        this.executor = executor;
        this.transactions = transactions;
    }

    @PostConstruct
    void markInterrupted() {
        if (leases == null) diagnoses.markInterrupted(RUNNING, FAILED, INTERRUPTED);
        else recoverClusterDiagnoses();
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void recoverClusterDiagnoses() {
        if (leases != null) for (Long id : diagnoses.idsWithStatus(RUNNING))
            leases.recoverIfAbandoned("alert:diagnosis:" + id, () -> diagnoses.markInterruptedById(id, RUNNING, FAILED, INTERRUPTED));
    }

    Map<Long, AlertDiagnosis.View> views(List<OpsAlert> rows, SysUser user) {
        if (rows.isEmpty()) return Map.of();
        return diagnoses.findByUserIdAndAlertIdIn(user.getId(), rows.stream().map(OpsAlert::getId).toList())
            .stream().collect(Collectors.toMap(AlertDiagnosis::alertId, AlertDiagnosis::view));
    }

    AlertDiagnosis.View submit(Long alertId, SysUser user, Consumer<OpsAlert> authorize) {
        Submission submission = transactions.execute(tx -> {
            OpsAlert alert = alerts.lockById(alertId).orElseThrow(() -> new BizException(404, "告警不存在"));
            authorize.accept(alert);
            AlertDiagnosis record = diagnoses.findByUserIdAndAlertId(user.getId(), alertId)
                .orElseGet(() -> new AlertDiagnosis(alertId, user.getId()));
            if (record.status() == RUNNING || record.status() == COMPLETED) {
                return new Submission(record, false, null);
            }
            record.update(RUNNING, null, null);
            AlertDiagnosis saved = diagnoses.save(record);
            LeaseHandle lease = null;
            if (leases != null) {
                lease = leases.reserveWork("alert:diagnosis:" + saved.id())
                    .orElseThrow(() -> new BizException(409, "此告警诊断正在处理，请稍后刷新"));
                LeaseHandle acquired = lease;
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int status) {
                        if (status != STATUS_COMMITTED) leases.releaseWork(acquired);
                    }
                });
            }
            return new Submission(saved, true, lease);
        });
        var record = submission.record();
        var view = record.view();
        if (!submission.started()) return view;
        var lease = submission.lease();
        try {
            executor.execute(() -> {
                try {
                    if (lease == null) run(alertId, user.getUsername(), record, authorize, null);
                    else leases.runWhileOwned(lease, () -> {
                        run(alertId, user.getUsername(), record, authorize, lease);
                        return null;
                    });
                } finally { if (lease != null) leases.releaseWork(lease); }
            });
        } catch (RejectedExecutionException e) {
            record.update(FAILED, null, "诊断服务繁忙，请稍后重试");
            try { saveResult(record, lease); return record.view(); }
            finally { if (lease != null) leases.releaseWork(lease); }
        }
        return view;
    }

    private void run(Long alertId, String operator, AlertDiagnosis record, Consumer<OpsAlert> authorize, LeaseHandle lease) {
        try {
            OpsAlert alert = alerts.findById(alertId).orElseThrow(() -> new BizException(404, "告警不存在"));
            authorize.accept(alert);
            List<HostMetric> history = metrics.findByHostIdAndCollectedAtBetweenOrderByCollectedAtDesc(
                alert.getHostId(), alert.getFirstAt().minus(Duration.ofMinutes(15)), alert.getFirstAt(),
                PageRequest.of(0, 20));
            var outcome = duty.run(operator, alert.getHostId(), buildPrompt(alert, history),
                "告警诊断 · " + alert.getHostName() + " · " + alert.getRuleName());
            var status = !outcome.finished() ? FAILED
                : DutyDiagnosisService.isUnknown(outcome.severity()) ? INCONCLUSIVE : COMPLETED;
            String summary = status == FAILED && outcome.sessionId() != null
                ? "诊断未生成可用结论，请查看会话或重试" : outcome.summary();
            if (status == INCONCLUSIVE && (summary == null || summary.isBlank())) summary = "现有证据不足";
            record.update(status, outcome.sessionId(), DutyDiagnosisService.summarize(summary));
        } catch (BizException e) {
            record.update(FAILED, null, "无法读取告警或使用主机，请检查访问权限");
        } catch (RuntimeException e) {
            log.warn("告警诊断失败 alertId={}", alertId, e);
            record.update(FAILED, null, "诊断执行失败，请稍后重试");
        }
        saveResult(record, lease);
    }

    private void saveResult(AlertDiagnosis record, LeaseHandle lease) {
        if (lease == null) diagnoses.save(record);
        else leases.writeWhileOwned(lease, () -> diagnoses.save(record));
    }

    static String buildPrompt(OpsAlert alert, List<HostMetric> history) {
        String metric = switch (alert.getMetric()) {
            case AlertRule.METRIC_CPU -> "CPU 使用率 (%)";
            case AlertRule.METRIC_MEM -> "内存使用率 (%)";
            case AlertRule.METRIC_DISK -> "磁盘使用率 (%)";
            case AlertRule.METRIC_LOAD -> "1 分钟负载";
            default -> "未知指标";
        };
        String samples = history.reversed().stream()
            .map(sample -> sample.getCollectedAt() + " " + AlertEngine.valueOf(alert.getMetric(), sample))
            .collect(Collectors.joining("\n"));
        return """
            这是用户从告警中心发起的单主机只读诊断。只检查绑定的主机和告警指标。
            告警编号 %s，主机编号 %s，首次触发 %s，最后更新时间 %s。
            事故等级 %s，指标 %s，告警记录值 %s（可能随持续越线更新），阈值 %s，状态 %s。
            首次触发前 15 分钟的最近采样（UTC，最多 20 条，null 表示缺失）：
            %s

            执行与该指标相关的只读检查，区分触发时采样与当前观察。
            输出结构化报告，给出证据、可能原因和下一步建议。证据不足时使用 unknown。
            即使当前已经回落，仍需说明能否定位历史告警原因。
            禁止修改主机、扩大排查范围，或等待用户回答。
            """.formatted(alert.getId(), alert.getHostId(), alert.getFirstAt(), alert.getLastAt(),
                alert.getPriority(), metric, alert.getValue(), alert.getThreshold(), alert.getStatus(),
                samples.isEmpty() ? "没有采样" : samples);
    }

    private record Submission(AlertDiagnosis record, boolean started, LeaseHandle lease) {}
}
