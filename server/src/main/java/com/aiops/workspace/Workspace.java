package com.aiops.workspace;

import lombok.Getter;
import lombok.Setter;

import jakarta.persistence.*;

import java.time.Instant;

/**
 * 工作区：把对话按业务线 / 环境分开。
 *
 * <p>这是<b>会话分组</b>，不是多租户隔离 —— 主机和资源对象仍然是账号级共享。
 * 切换工作区只改变「看到哪些会话」，不改变「能操作哪些机器」。
 */
@Entity
@Table(name = "workspace", uniqueConstraints = @UniqueConstraint(
    name = "uk_workspace_owner_name", columnNames = {"owner_id", "name"}))
public class Workspace {

    @Getter @Setter
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Getter @Setter
    @Column(nullable = false, length = 64)
    private String name;

    /** 归属账号：每个人管自己的工作区，互不可见。 */
    @Getter @Setter
    @Column(name = "owner_id", nullable = false)
    private Long ownerId;

    @Getter @Setter
    @Column(name = "created_at", nullable = false)
    private Instant createdAt = Instant.now();

    @Getter @Setter
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();
}
