package com.aiops.gateway;

import jakarta.persistence.*;

/** IM 私聊线程与平台 AgentSession、当前锚定主机及最近推送告警的绑定状态。 */
@Entity
@Table(name = "message_gateway_thread",
    uniqueConstraints = @UniqueConstraint(columnNames = {"channel_id", "generation", "sender", "thread_id"}))
class GatewayThread {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) Long id;
    @Column(name = "channel_id", nullable = false, length = 36) String channelId;
    @Column(nullable = false) long generation;
    @Column(nullable = false) String sender;
    @Column(name = "thread_id", nullable = false) String thread;
    @Column(name = "agent_session_id") Long agentSessionId;
    @Column(name = "host_id") Long hostId;
    @Column(name = "group_id") Long groupId;
    @Column(name = "task_mode", nullable = false, length = 16) String taskMode = "DIAGNOSE";
    @Column(name = "last_alert_id") Long lastAlertId;
    @Column(name = "last_alert_host_id") Long lastAlertHostId;
    @Column(name = "last_alert_summary", columnDefinition = "TEXT") String lastAlertSummary;
    @Column(name = "last_alert_ms", nullable = false) long lastAlertMs;
    @Column(name = "updated_ms", nullable = false) long updatedMs;
}
