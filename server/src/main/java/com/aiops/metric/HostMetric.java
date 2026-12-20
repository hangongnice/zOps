package com.aiops.metric;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * 一台主机在某一时刻的指标采样（表 host_metric）。
 *
 * <p>只存百分比与累计字节，不存原始 /proc 文本：前者已经足够画曲线与判阈值，
 * 后者会把表撑大十倍且没有查询场景。
 */
@Entity
@Table(name = "host_metric")
public class HostMetric {
    @Getter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(name = "collected_at", nullable = false)
    private Instant collectedAt;

    @Getter @Setter
    @Column(name = "cpu_pct")
    private Double cpuPct;

    @Getter @Setter
    @Column(name = "mem_pct")
    private Double memPct;

    @Getter @Setter
    @Column(name = "disk_pct")
    private Double diskPct;

    @Getter @Setter
    @Column(name = "load1")
    private Double load1;

    @Getter @Setter
    @Column(name = "net_rx_bytes")
    private Long netRxBytes;

    @Getter @Setter
    @Column(name = "net_tx_bytes")
    private Long netTxBytes;

    // ---- 065/066 明细：给总览的环形指标做悬停详情 ----

    @Getter
    @Column(name = "load5")
    private Double load5;

    @Getter
    @Column(name = "load15")
    private Double load15;

    @Getter
    @Column(name = "mem_total_bytes")
    private Long memTotalBytes;

    @Getter
    @Column(name = "mem_used_bytes")
    private Long memUsedBytes;

    @Getter
    @Column(name = "mem_available_bytes")
    private Long memAvailableBytes;

    @Getter
    @Column(name = "swap_total_bytes")
    private Long swapTotalBytes;

    @Getter
    @Column(name = "swap_used_bytes")
    private Long swapUsedBytes;

    @Getter
    @Column(name = "disk_total_bytes")
    private Long diskTotalBytes;

    @Getter
    @Column(name = "disk_used_bytes")
    private Long diskUsedBytes;

    @Getter
    @Column(name = "cpu_model")
    private String cpuModel;

    @Getter
    @Column(name = "cpu_cores")
    private Integer cpuCores;

    // ---- 086 历史明细：整盘累计 I/O 与按设备计数快照 ----

    @Getter
    @Column(name = "disk_read_bytes")
    private Long diskReadBytes;

    @Getter
    @Column(name = "disk_write_bytes")
    private Long diskWriteBytes;

    @Getter
    @Column(name = "disk_reads")
    private Long diskReads;

    @Getter
    @Column(name = "disk_writes")
    private Long diskWrites;

    /** 设备名 → 累计收发字节的 JSON 快照；空表示老记录没有该明细。 */
    @Getter
    @Column(name = "net_json", columnDefinition = "TEXT")
    private String netJson;

    /** 整盘设备名 → 累计读写字节/次数的 JSON 快照。 */
    @Getter
    @Column(name = "disk_json", columnDefinition = "TEXT")
    private String diskJson;

    public void setLoad5(Double v) { this.load5 = v; }

    public void setLoad15(Double v) { this.load15 = v; }

    public void setMemTotalBytes(Long v) { this.memTotalBytes = v; }

    public void setMemUsedBytes(Long v) { this.memUsedBytes = v; }

    public void setMemAvailableBytes(Long v) { this.memAvailableBytes = v; }

    public void setSwapTotalBytes(Long v) { this.swapTotalBytes = v; }

    public void setSwapUsedBytes(Long v) { this.swapUsedBytes = v; }

    public void setDiskTotalBytes(Long v) { this.diskTotalBytes = v; }

    public void setDiskUsedBytes(Long v) { this.diskUsedBytes = v; }

    public void setCpuModel(String v) { this.cpuModel = v; }

    public void setCpuCores(Integer v) { this.cpuCores = v; }

    public void setDiskReadBytes(Long v) { this.diskReadBytes = v; }

    public void setDiskWriteBytes(Long v) { this.diskWriteBytes = v; }

    public void setDiskReads(Long v) { this.diskReads = v; }

    public void setDiskWrites(Long v) { this.diskWrites = v; }

    public void setNetJson(String v) { this.netJson = v; }

    public void setDiskJson(String v) { this.diskJson = v; }
}
