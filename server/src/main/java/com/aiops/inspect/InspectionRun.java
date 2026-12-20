package com.aiops.inspect;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** 一次巡检执行记录（表 inspection_run）。 */
@Entity
@Table(name = "inspection_run")
public class InspectionRun {

    /** 正在执行：先落库一条，看板立刻能看到「执行中」，不用干等半分钟。 */
    public static final String STATUS_RUNNING = "RUNNING";
    public static final String STATUS_NORMAL = "NORMAL";
    public static final String STATUS_ABNORMAL = "ABNORMAL";
    /** 跑完了但证据不足、未能判定 —— 既不是异常也不是正常。 */
    public static final String STATUS_UNKNOWN = "UNKNOWN";
    public static final String STATUS_FAILED = "FAILED";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "policy_id", nullable = false)
    private Long policyId;

    @Getter @Setter
    @Column(name = "host_id", nullable = false)
    private Long hostId;

    @Getter @Setter
    @Column(name = "session_id")
    private Long sessionId;

    @Getter @Setter
    @Column(name = "started_at", nullable = false)
    private Instant startedAt;

    @Getter @Setter
    @Column(name = "finished_at")
    private Instant finishedAt;

    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String status;

    @Getter @Setter
    @Column(length = 16)
    private String severity;

    @Getter @Setter
    @Column(length = 1000)
    private String summary;

    @Getter @Setter
    @Column(name = "notified_at")
    private Instant notifiedAt;

    @Getter
    @Column(name = "problem_key", length = 1000)
    private String problemKey;

    @Getter
    @Column(name = "recovery_pending", nullable = false)
    private boolean recoveryPending;

    public void setRecoveryPending(boolean value) { recoveryPending = value; }

    public void setProblemKey(String value) { problemKey = value; }
}
