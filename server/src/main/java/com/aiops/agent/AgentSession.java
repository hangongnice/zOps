package com.aiops.agent;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Lob;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
import org.hibernate.annotations.DynamicUpdate;
/** 一次排查对话（数据库表 agent_session）。 */
@Entity
@Table(name = "agent_session")
@DynamicUpdate
public class AgentSession {
    public static final String STATUS_ACTIVE = "ACTIVE";
    public static final String STATUS_ARCHIVED = "ARCHIVED";
    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Getter @Setter
    @Column(nullable = false, length = 120)
    private String title;
    @Getter @Setter
    @Column(name = "host_id")
    private Long hostId;

    /** 所选业务对象。非空时 AI 只能在该对象的主机范围内排查。 */
    @Getter @Setter
    @Column(name = "group_id")
    private Long groupId;

    /** 所属工作区；NULL 表示未分组（升级前的历史会话）。 */
    @Getter @Setter
    @Column(name = "workspace_id")
    private Long workspaceId;
    /** 任务定位：DIAGNOSE 排查 / DEPLOY 部署。旧数据默认排查。 */
    @Getter @Setter
    @Column(name = "task_mode", nullable = false, length = 16)
    private String taskMode = TaskMode.DIAGNOSE.wire();
    /** 协作方式：SOLO 单人 / PANEL 智能体团队（部署智能体可被点名亲自执行）。 */
    @Getter @Setter
    @Column(name = "collab_mode", nullable = false, length = 16)
    private String collabMode = "SOLO";
    /**
     * 当前接管对话的专家 key（见 agents/*.yaml）。为空表示默认人格。
     * 召唤单个专家时由这位专家直接对话，其提示词作为系统人格；清除召唤则置空。
     */
    @Getter @Setter
    @Column(name = "active_expert_key", length = 64)
    private String activeExpertKey;
    @Getter @Setter
    @Column(name = "model_used", length = 64)
    private String modelUsed;
    @Getter @Setter
    @Lob
    @Column(columnDefinition = "MEDIUMTEXT")
    private String transcript;
    @Getter @Setter
    @Column(name = "message_format", nullable = false)
    private int messageFormat;
    @Getter @Setter
    @Column(name = "next_message_seq", nullable = false)
    private long nextMessageSeq;
    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String status = STATUS_ACTIVE;
    @Getter @Setter
    @Column(name = "round_count")
    private Integer roundCount;
    @Getter @Setter
    @Column(name = "created_by", nullable = false, length = 64)
    private String createdBy;
    @Getter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
    @Getter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }
}
