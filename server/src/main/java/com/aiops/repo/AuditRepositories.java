package com.aiops.repo;

import com.aiops.audit.CommandAudit;
import com.aiops.ops.terminal.TerminalRecording;
import com.aiops.security.SecurityAlert;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Audit 的数据库访问接口（自 Repositories 按业务域拆出，接口本体未改）。 */
public final class AuditRepositories {

    public interface AuditRepo
            extends JpaRepository<CommandAudit, Long>, JpaSpecificationExecutor<CommandAudit> {
        boolean existsBySourceAndCommand(String source, String command);
        /** Legacy physical deletes/renames left no username tombstone; audit is immutable. */
        @Query("select count(a) > 0 from CommandAudit a where "
            + "a.source = 'SYSTEM' and a.hostId is null and a.allowed = 1 and ("
            + "lower(cast(a.command as string)) = lower(concat('[账号操作] 删除账号 ', :username)) "
            + "or locate(lower(concat('账号名 ', :username, '→')), "
            + "lower(cast(a.command as string))) > 0)")
        boolean wasUsernameRetired(@Param("username") String username);

        Page<CommandAudit> findByHostIdOrderByIdDesc(Long hostId, Pageable pageable);

        Page<CommandAudit> findAllByOrderByIdDesc(Pageable pageable);

        /** 哈希链校验：按 id 降序分页取已入链的记录（避免一次载入全部大字段）。 */
        @Query("select a from CommandAudit a where a.entryHash is not null order by a.id desc")
        org.springframework.data.domain.Slice<CommandAudit> findChained(Pageable pageable);

        /** 启动后初始化链尾，避免每次都从第一条开始扫。 */
        Optional<CommandAudit> findTopByEntryHashNotNullOrderByIdDesc();

        long countByEntryHashNotNull();

        // 这里刻意【没有】"按用户名批量改写 operator"的方法。
        // command_audit 的定位是「只增不改不删」的追溯依据（见 docs/设计文档/ARCHITECTURE.md），
        // 账号改名时改写历史审计会破坏这条性质：事后无法区分「改名前的操作」与
        // 「改名后的操作」，界面承诺给管理员的"审计不可篡改"也就落空了。
        // 改名动作本身仍会作为一条新的审计记录留下（见 UserService.update）。

        /**
         * 按操作者统计命令数、拦截数、操作者拒绝数和最后执行时间（管理员总览用）。
         *
         * <p>命令数只算 allowed=1 且来源为 AGENT/MANUAL；拦截数排除两类「审批前占位」：
         * 护栏不允许自动执行、危险操作需确认 —— 它们随后会走人工审批，不是最终拒绝。
         * 操作者拒绝单列一档，同时仍落在拦截数里（拦截 = 所有未执行的非占位记录）。
         */
        @Query("select a.operator, " +
               "sum(case when a.allowed = 1 then 1 else 0 end), " +
               "sum(case when a.allowed = 0 " +
               "  and coalesce(a.rejectReason, '') not like '护栏不允许自动执行%' " +
               "  and coalesce(a.rejectReason, '') not like '危险操作，任何模式下都需确认%' " +
               "  then 1 else 0 end), " +
               "sum(case when a.allowed = 0 " +
               "  and coalesce(a.rejectReason, '') like '操作者拒绝执行%' " +
               "  then 1 else 0 end), " +
               "max(a.createdAt) " +
               "from CommandAudit a " +
               "where a.source in ('AGENT', 'MANUAL', 'SCHEDULE', 'INSPECT') " +
               "group by a.operator")
        List<Object[]> statsByOperator();

        /** 近 30 天按天汇总：只取成功执行的命令，按操作者与时间戳聚合。 */
        @Query("select a.operator, a.createdAt from CommandAudit a " +
               "where a.createdAt >= :since and a.source in ('AGENT','MANUAL','SCHEDULE','INSPECT') and a.allowed = 1")
        List<Object[]> findOperatorAndCreatedAtSince(@Param("since") Instant since);

        /** 命令质量：实际执行数、成功数、平均耗时。不加载 stdout/stderr。 */
        @Query("select count(a), " +
               "sum(case when a.exitCode = 0 then 1 else 0 end), " +
               "avg(a.durationMs) " +
               "from CommandAudit a " +
               "where a.createdAt >= :since and a.source in ('AGENT','MANUAL','SCHEDULE','INSPECT') " +
               "and a.allowed = 1 and a.exitCode is not null")
        List<Object[]> qualitySince(@Param("since") Instant since);

        /** 失败最多的命令（近 7 天，不含未执行与无退出码的记录）。 */
        @Query("select a.command, count(a) from CommandAudit a " +
               "where a.createdAt >= :since and a.source in ('AGENT','MANUAL','SCHEDULE','INSPECT') " +
               "and a.allowed = 1 and a.exitCode is not null and a.exitCode <> 0 " +
               "group by a.command order by count(a) desc")
        List<Object[]> failedCommandsSince(@Param("since") Instant since, Pageable pageable);

        /** 被系统拦下的命令（排除审批前占位与操作者主动取消）。 */
        @Query("select a.command, count(a), max(a.createdAt) from CommandAudit a " +
               "where a.createdAt >= :since and a.source in ('AGENT','MANUAL','SCHEDULE','INSPECT') and a.allowed = 0 " +
               "and coalesce(a.rejectReason, '') not like '护栏不允许自动执行%' " +
               "and coalesce(a.rejectReason, '') not like '危险操作，任何模式下都需确认%' " +
               "and coalesce(a.rejectReason, '') not like '操作者拒绝执行%' " +
               "group by a.command order by count(a) desc")
        List<Object[]> blockedCommandsSince(@Param("since") Instant since, Pageable pageable);

        /** 最近动态：只取展示所需字段，不加载 stdout/stderr。 */
        @Query("select a.id, a.operator, a.hostId, a.command, a.source, a.allowed, " +
               "a.rejectReason, a.exitCode, a.createdAt " +
               "from CommandAudit a order by a.createdAt desc")
        List<Object[]> recentActivity(Pageable pageable);

        /** 某时间之后的成功执行数与真实拦截数（看板风险提示用）。 */
        @Query("select " +
               "sum(case when a.allowed = 1 then 1 else 0 end), " +
               "sum(case when a.allowed = 0 " +
               "  and coalesce(a.rejectReason, '') not like '护栏不允许自动执行%' " +
               "  and coalesce(a.rejectReason, '') not like '危险操作，任何模式下都需确认%' " +
               "  and coalesce(a.rejectReason, '') not like '操作者拒绝执行%' " +
               "  then 1 else 0 end) " +
               "from CommandAudit a " +
               "where a.createdAt >= :since and a.source in ('AGENT','MANUAL','SCHEDULE','INSPECT')")
        List<Object[]> commandCountsSince(@Param("since") Instant since);

        /** 管理与配置类操作（账号、设置、模型配置），用于安全中心流水。 */
        @Query("select a.id, a.operator, a.command, a.createdAt from CommandAudit a " +
               "where a.source = 'SYSTEM' and (" +
               "a.command like '[账号操作]%' or a.command like '[设置操作]%' " +
               "or a.command like '[配置操作]%') " +
               "order by a.createdAt desc")
        List<Object[]> sensitiveActions(Pageable pageable);

        /** 真实拦截原因分布（排除审批前占位和操作者主动取消）。 */
        @Query("select a.rejectReason, count(a) from CommandAudit a " +
               "where a.createdAt >= :since and a.source in ('AGENT','MANUAL','SCHEDULE','INSPECT') and a.allowed = 0 " +
               "and coalesce(a.rejectReason, '') not like '护栏不允许自动执行%' " +
               "and coalesce(a.rejectReason, '') not like '危险操作，任何模式下都需确认%' " +
               "and coalesce(a.rejectReason, '') not like '操作者拒绝执行%' " +
               "group by a.rejectReason order by count(a) desc")
        List<Object[]> rejectReasonsSince(@Param("since") Instant since, Pageable pageable);

        /** 最近窗口内被真实拦截次数达到阈值的操作人（排除审批前占位）。 */
        @Query("select a.operator, count(a) from CommandAudit a " +
               "where a.createdAt >= :since and a.allowed = 0 " +
               "and coalesce(a.rejectReason, '') not like '护栏不允许自动执行%' " +
               "and coalesce(a.rejectReason, '') not like '危险操作，任何模式下都需确认%' " +
               "and coalesce(a.rejectReason, '') not like '操作者拒绝执行%' " +
               "group by a.operator having count(a) >= :threshold")
        List<Object[]> operatorsWithRejectsSince(@Param("since") Instant since,
                                                 @Param("threshold") long threshold);

        /** 最近窗口内试探硬底线的操作人。 */
        @Query("select a.operator, count(a) from CommandAudit a " +
               "where a.createdAt >= :since and a.allowed = 0 " +
               "and coalesce(a.rejectReason, '') like '硬拒绝%' " +
               "group by a.operator having count(a) >= :threshold")
        List<Object[]> operatorsWithHardBlocksSince(@Param("since") Instant since,
                                                    @Param("threshold") long threshold);
    }

    public interface SecurityAlertRepo extends JpaRepository<SecurityAlert, Long> {        List<SecurityAlert> findTop50ByOrderByCreatedAtDesc();

        /** 同一用户同一类型 1 小时内是否已经告警过，避免刷屏。 */
        boolean existsByOperatorAndKindAndCreatedAtAfter(
            String operator, String kind, Instant since);
    }

    public interface TerminalRecordingRepo
        extends JpaRepository<TerminalRecording, Long>, JpaSpecificationExecutor<TerminalRecording> {
        /** 保留期清理：早于 cutoff 的录像（索引行 + 磁盘文件一起删）。 */
        List<TerminalRecording> findByStartedAtBefore(Instant cutoff);

        /** 启动时收尾上次异常退出遗留的 RUNNING 行。 */
        List<TerminalRecording> findByStatus(String status);
    }
}
