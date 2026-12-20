package com.aiops.batch;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;
/** 批量任务里单台主机的执行结果（数据库表 batch_host_result）。 */
@Entity
@Table(name = "batch_host_result")
public class BatchHostResult {
    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Getter @Setter
    @Column(name = "batch_id", nullable = false)
    private Long batchId;
    @Getter @Setter
    @Column(name = "host_id")
    private Long hostId;
    @Getter @Setter
    @Column(name = "host_name", nullable = false, length = 64)
    private String hostName;
    @Getter @Setter
    @Column(name = "host_addr", nullable = false, length = 160)
    private String hostAddr;
    @Getter @Setter
    @Column(nullable = false)
    private Integer ok = 0;
    @Column(name = "run_state", length = 12)
    private String runState;
    public String getRunState() {
        return runState != null ? runState : Integer.valueOf(1).equals(ok) ? "SUCCESS" : "FAILED";
    }
    public void setRunState(String value) { runState = value; }
    @Getter @Setter
    @Column(name = "exit_code")
    private Integer exitCode;
    @Getter @Setter
    @Lob
    @Column(columnDefinition = "MEDIUMTEXT")
    private String stdout;
    @Getter @Setter
    @Lob
    @Column(columnDefinition = "MEDIUMTEXT")
    private String stderr;
    @Getter @Setter
    @Column(name = "exec_ms")
    private Integer execMs;
    @Getter @Setter
    @Column(name = "error_message", length = 500)
    private String errorMessage;
    @Getter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }
}
