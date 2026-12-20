package com.aiops.repo;

import com.aiops.metric.HostMetric;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 指标时序的数据库访问接口。 */
public final class MetricRepositories {

    public interface HostMetricRepo extends JpaRepository<HostMetric, Long> {
        List<HostMetric> findByHostIdAndCollectedAtBetweenOrderByCollectedAtDesc(
            Long hostId, Instant start, Instant end, Pageable page);


        /** 某台主机在时间窗内的采样，按时间正序（画曲线要正序）。 */
        List<HostMetric> findByHostIdAndCollectedAtAfterOrderByCollectedAtAsc(
            Long hostId, Instant after);

        /**
         * 导出与历史查询用：时间窗内最多取 limit 条（多取一条用来判断是否超上限）。
         *
         * <p>必须是「查询端限量」而不是先全量捞回再截断：7 天 × 10 秒间隔
         * 已是 6 万行，全量拉回内存再判上限，内存与耗时都不可控。
         */
        @Query(value = "select * from host_metric where host_id = :hostId "
            + "and collected_at >= :start and collected_at < :end "
            + "order by collected_at asc limit :limit", nativeQuery = true)
        List<HostMetric> window(@Param("hostId") Long hostId, @Param("start") Instant start,
                               @Param("end") Instant end, @Param("limit") int limit);

        /** 固定最大 ID，排除分页期间插入的历史采样。 */
        @Query(value = "select max(id) from host_metric where host_id = :hostId and collected_at >= :start and collected_at < :end", nativeQuery = true)
        Long windowMaxId(@Param("hostId") Long hostId, @Param("start") Instant start, @Param("end") Instant end);

        @Query(value = "select count(*) from host_metric where host_id = :hostId and collected_at >= :start and collected_at < :end and id <= :maxId", nativeQuery = true)
        long windowCount(@Param("hostId") Long hostId, @Param("start") Instant start, @Param("end") Instant end, @Param("maxId") Long maxId);

        @Query(value = "select * from host_metric where host_id = :hostId and collected_at >= :start and collected_at < :end "
            + "and id <= :maxId and (collected_at > :cursorTime or (collected_at = :cursorTime and id > :cursorId)) "
            + "order by collected_at asc, id asc limit :limit", nativeQuery = true)
        List<HostMetric> windowPage(@Param("hostId") Long hostId, @Param("start") Instant start,
            @Param("end") Instant end, @Param("maxId") Long maxId, @Param("cursorTime") Instant cursorTime,
            @Param("cursorId") Long cursorId, @Param("limit") int limit);

        /** 实时总览按可见主机批量取样，只返回曲线所需数值，不加载完整硬件信息。 */
        @Query("select m.hostId, m.collectedAt, m.cpuPct, m.memPct, m.diskPct "
             + "from HostMetric m where m.hostId in :ids and m.collectedAt >= :start "
             + "and m.collectedAt <= :end order by m.collectedAt, m.id")
        List<Object[]> liveSamples(@Param("ids") List<Long> ids, @Param("start") Instant start,
                                   @Param("end") Instant end);

        /** 最近一条采样（详情页首屏不用等一轮采集）。 */
        Optional<HostMetric> findFirstByHostIdOrderByCollectedAtDesc(Long hostId);

        /**
         * 监控总览：一次取回多台主机各自的最新采样，避免 1+N 次查询。
         *
         * <p>子查询按 host_id 取 max(collected_at)，外层再取整行；同一时刻重复采样时
         * 调用方按 host_id 去重即可。
         */
        @Query(value = "select m.* from host_metric m join ("
            + "select host_id, max(collected_at) as mx from host_metric "
            + "where host_id in (:hostIds) group by host_id"
            + ") x on m.host_id = x.host_id and m.collected_at = x.mx", nativeQuery = true)
        List<HostMetric> latestByHostIds(@Param("hostIds") List<Long> hostIds);

        // 先在每个时间段内对单台主机求均值，再给各主机相同权重，避免采集频率影响全局走势。
        @Query(value = """
            SELECT slot, AVG(cpu), AVG(mem), AVG(disk), COUNT(*)
            FROM (
                SELECT host_id, FLOOR(TIMESTAMPDIFF(SECOND, collected_at, :endTime) / :bucket) AS slot,
                       AVG(cpu_pct) AS cpu, AVG(mem_pct) AS mem, AVG(disk_pct) AS disk
                FROM host_metric
                WHERE host_id IN (:ids) AND collected_at > :startTime AND collected_at <= :endTime
                GROUP BY host_id, slot
            ) per_host GROUP BY slot ORDER BY slot DESC
            """, nativeQuery = true)
        List<Object[]> fleetTrend(@Param("ids") List<Long> ids, @Param("startTime") Instant startTime,
                                   @Param("endTime") Instant endTime, @Param("bucket") int bucket);

        /** 保留期清理。返回删除行数便于日志核对。 */
        @Modifying
        @Transactional
        @Query("delete from HostMetric m where m.collectedAt < :cutoff")
        int deleteOlderThan(@Param("cutoff") Instant cutoff);

        /** 按主机的保留期清理：只影响这一台，清空单台历史也走这条。 */
        @Modifying
        @Transactional
        @Query("delete from HostMetric m where m.hostId = :hostId and m.collectedAt < :cutoff")
        int deleteByHostIdOlderThan(@Param("hostId") Long hostId, @Param("cutoff") Instant cutoff);

        /** 每次最多删除一千行，每次调用独立提交，避免长事务拖慢采样写入。 */
        @Modifying
        @Transactional
        @Query(value = "delete from host_metric where collected_at < :cutoff order by collected_at limit 1000", nativeQuery = true)
        int deleteOlderThanBatch(@Param("cutoff") Instant cutoff);

        @Modifying
        @Transactional
        @Query(value = "delete from host_metric where host_id = :hostId and collected_at < :cutoff order by collected_at limit 1000", nativeQuery = true)
        int deleteByHostIdOlderThanBatch(@Param("hostId") Long hostId, @Param("cutoff") Instant cutoff);

        /** 清空某台主机的全部指标历史（仅指标，不碰告警/审计）。返回删除行数。 */
        @Modifying
        @Transactional
        @Query("delete from HostMetric m where m.hostId = :hostId")
        int deleteByHostId(@Param("hostId") Long hostId);

        /**
         * 某主机最近 N 条采样（告警连续性判定用）。
         *
         * <p>用 native 是因为 JPQL 不支持 limit；这条查询只在告警执行时跑，
         * 主机数 × 规则数都是个位数，直接 SQL 更省事。
         */
        @Query(value = "select * from host_metric where host_id = :hostId "
            + "order by collected_at desc limit :limit", nativeQuery = true)
        List<HostMetric> recent(@Param("hostId") Long hostId, @Param("limit") int limit);
    }
}
