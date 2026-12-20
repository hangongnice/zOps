package com.aiops.notice;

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

/** 一条站内通知（数据库表 notification）。 */
@Entity
@Table(name = "notification")
public class AppNotice {

    public static final String TYPE_DEPLOY_GRANT = "DEPLOY_GRANT";
    public static final String TYPE_ANNOUNCEMENT = "ANNOUNCEMENT";
    /** 团队高危操作审批（申请、批准、拒绝）。和部署授权区分开，前端可以给不同的跳转。 */
    public static final String TYPE_TEAM_APPROVAL = "TEAM_APPROVAL";

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(name = "user_id", nullable = false)
    private Long userId;

    @Getter @Setter
    @Column(nullable = false, length = 120)
    private String title;

    @Getter @Setter
    @Lob
    @Column(columnDefinition = "MEDIUMTEXT")
    private String content;

    @Getter @Setter
    @Column(nullable = false, length = 32)
    private String type = TYPE_ANNOUNCEMENT;

    /** 企业版：团队广播归属，NULL = 个人通知。 */
    @Getter @Setter
    @Column(name = "team_id")
    private Long teamId;

    /** 企业版：PERSONAL（个人）/ TEAM（团队广播）。 */
    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String scope = "PERSONAL";

    @Getter @Setter
    @Column(name = "announcement_id", length = 36)
    private String announcementId;

    @Column(name = "content_format", length = 16)
    private String contentFormat = "SAFE";

    @Getter @Setter
    @Column(name = "is_read", nullable = false)
    private Integer read = 0;

    @Getter
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Getter
    @Column(name="event_code", length=40) private String eventCode;
    @Getter
    @Column(name="ref_type", length=32) private String refType;
    @Getter
    @Column(name="ref_id") private Long refId;
    @Getter
    @Column(name="actor_user_id") private Long actorUserId;
    void link(String event, String kind, Long ref, Long actor) {
        eventCode = event;
        refType = kind;
        refId = ref;
        actorUserId = actor;
    }

    @PrePersist
    void onCreate() {
        this.createdAt = Instant.now();
    }
}
