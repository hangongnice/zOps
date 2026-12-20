package com.aiops.auth;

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
 * 一次登录尝试。
 *
 * <p>只记用户名、来源地址与结果，不记口令、不记令牌——
 * 审计需要的是「谁什么时候从哪来试过」，不是凭据本身。
 */
@Entity
@Table(name = "login_log")
public class LoginLog {

    @Getter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String username;

    @Getter @Setter
    @Column(length = 64)
    private String ip;

    /** 原始 UA 串，截断到 255。用来区分「本人浏览器」与「脚本撞库」。 */
    @Getter @Setter
    @Column(name = "user_agent", length = 255)
    private String userAgent;

    /** UA 解析后的可读名，例如「Chrome 141 · Windows」。 */
    @Getter @Setter
    @Column(name = "ua_name", length = 64)
    private String uaName;

    /** IP 归属地，「本机 / 内网 / 省 市 运营商」，由离线库解析。 */
    @Getter @Setter
    @Column(length = 64)
    private String address;

    @Getter @Setter
    @Column(nullable = false)
    private Integer success;

    @Getter @Setter
    @Column(length = 64)
    private String reason;

    @Getter @Setter
    @Column(name = "created_at", nullable = false)
    private Instant createdAt;
}
