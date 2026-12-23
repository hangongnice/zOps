package com.aiops.host;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;
/** 一台被纳管的 Linux 主机（数据库表 host）。 */
@Entity
@Table(name = "host")
@org.hibernate.annotations.DynamicUpdate
public class Host {
    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String name;
    @Getter @Setter
    @Column(nullable = false, length = 128)
    private String host;
    @Getter @Setter
    @Column(nullable = false)
    private Integer port = 22;
    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String username;
    @Getter @Setter
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "password_enc", nullable = false, length = 512)
    private String passwordEnc;
    public static final String AUTH_PASSWORD = "PASSWORD";
    public static final String AUTH_PRIVATE_KEY = "PRIVATE_KEY";
    @Getter
    @Column(name = "auth_type", nullable = false, length = 16)
    private String authType = AUTH_PASSWORD;
    public void setAuthType(String value) { authType = value; }
    @Getter
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "private_key_enc", columnDefinition = "TEXT")
    private String privateKeyEnc;
    public void setPrivateKeyEnc(String value) { privateKeyEnc = value; }
    @Getter
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "passphrase_enc", columnDefinition = "TEXT")
    private String passphraseEnc;
    public void setPassphraseEnc(String value) { passphraseEnc = value; }
    @Getter
    @Column(name = "ssh_verified_at")
    private Instant sshVerifiedAt;
    public void setSshVerifiedAt(Instant value) { sshVerifiedAt = value; }
    @Getter
    @com.fasterxml.jackson.annotation.JsonIgnore
    @Column(name = "ssh_verified_config", length = 64)
    private String sshVerifiedConfig;
    public void setSshVerifiedConfig(String value) { sshVerifiedConfig = value; }

    @Getter @Setter
    @Column(name = "os_desc", length = 64)
    private String osDesc;
    @Getter @Setter
    @Column(name = "host_key_type", length = 32)
    private String hostKeyType;
    @Getter @Setter
    @Column(name = "host_key_fp", length = 160)
    private String hostKeyFp;

    public boolean hasFingerprint() {
        return hostKeyFp != null && !hostKeyFp.isBlank();
    }

    public void requireFingerprint() {
        if (!hasFingerprint()) throw new com.aiops.common.BizException(409, "请先核对并保存 SSH 主机指纹");
    }

    @Getter @Setter
    @Column(length = 255)
    private String note;

    // ---- 资产属性（056）：让主机从「一条 SSH 连接」变成可管理的资产台账 ----
    /** 环境：prod / pre / test / dev，也可以填自定义值。 */
    @Getter @Setter
    @Column(length = 32)
    private String env;
    /** 机房 / 区域。 */
    @Getter @Setter
    @Column(length = 64)
    private String room;
    /** 标签，逗号分隔。 */
    @Getter @Setter
    @Column(length = 255)
    private String tags;
    /** 负责人（用户名或姓名）。 */
    @Getter @Setter
    @Column(length = 64)
    private String owner;
    /** 企业版：所属团队；NULL = 个人主机。 */
    @Getter @Setter
    @Column(name = "team_id")
    private Long teamId;
    @Getter @Setter
    @Column(name = "spec_cpu")
    private Integer specCpu;
    @Getter @Setter
    @Column(name = "spec_mem_mb")
    private Integer specMemMb;
    @Getter @Setter
    @Column(name = "spec_disk_gb")
    private Integer specDiskGb;
    /** 到期日；null 表示长期。 */
    @Getter @Setter
    @Column(name = "expire_at")
    private LocalDate expireAt;

    public static final String STATUS_ONLINE = "online";
    public static final String STATUS_OFFLINE = "offline";
    public static final String STATUS_UNKNOWN = "unknown";

    /** 可达性，由 HostProbeService 定时回写。 */
    @Getter @Setter
    @Column(nullable = false, length = 16)
    private String status = STATUS_UNKNOWN;
    @Getter @Setter
    @Column(name = "last_check_at")
    private Instant lastCheckAt;
    @Getter @Setter
    @Column(name = "last_check_error", length = 255)
    private String lastCheckError;
    @Column(name = "probe_failures", nullable = false)
    private int probeFailures;

    public int probeFailures() { return probeFailures; }
    public void recordProbeFailures(int failures) { probeFailures = failures; }

    /** 创建人用户名。为 null 表示升级前就存在的历史数据（只有内部身份 system 可操作）。 */
    @Getter @Setter
    @Column(name = "created_by", length = 64)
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
