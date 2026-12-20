package com.aiops.config;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;

/** 单机模式由专用连接持有 MySQL 命名锁，集群模式检查共享协调设施。 */
@Component
@org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization
public class SingleInstanceGuard {

    private static final Logger log = LoggerFactory.getLogger(SingleInstanceGuard.class);

    /** 网络黑洞时健康检查不能跟着挂死：连接、读写和查询都要有上限。 */
    private static final int CONNECT_TIMEOUT_MS = 3_000;
    private static final int SOCKET_TIMEOUT_MS = 8_000;
    private static final int QUERY_TIMEOUT_SECONDS = 3;
    /** MySQL GET_LOCK 名称上限 64 字节；opsmind: + MD5 = 40 字节。 */
    private static final String LOCK_PREFIX = "opsmind:";

    private final Environment env;
    private final ApplicationContext context;
    private final boolean multiInstance;
    private final ClusterReadinessCheck clusterReadiness;
    private final AtomicBoolean shuttingDown = new AtomicBoolean();

    private volatile boolean enabled;
    private volatile boolean available = true;
    private volatile String unavailableReason;
    private volatile Connection lockConnection;
    private volatile String lockName;
    private volatile long lockConnectionId = -1;

    public SingleInstanceGuard(Environment env, ApplicationContext context) {
        this(env, context, (ClusterReadinessCheck) null);
    }

    @Autowired
    public SingleInstanceGuard(Environment env, ApplicationContext context, ObjectProvider<ClusterReadinessCheck> readiness) {
        this(env, context, readiness.getIfAvailable());
    }

    SingleInstanceGuard(Environment env, ApplicationContext context, ClusterReadinessCheck clusterReadiness) {
        this.env = env;
        this.context = context;
        this.multiInstance = env.getProperty("aiops.cluster.multi-instance-enabled", Boolean.class, false);
        this.clusterReadiness = clusterReadiness;
    }

    @PostConstruct
    void acquire() {
        if (multiInstance) {
            if (clusterReadiness == null) throw new IllegalStateException("已启用多实例，但集群协调组件未装配");
            clusterReadiness.verifyStartup();
            log.info("多实例协调已就绪");
            return;
        }
        String url = env.getProperty("spring.datasource.url");
        if (url == null || url.isBlank() || !url.startsWith("jdbc:mysql:")) {
            // H2 单测与不支持的数据库不启用；正式环境默认是 MySQL。
            enabled = false;
            return;
        }
        String user = env.getProperty("spring.datasource.username");
        String password = env.getProperty("spring.datasource.password");
        Connection connection = null;
        try {
            connection = dedicatedConnection(url, user, password);
            String schema = connection.getCatalog();
            String name = lockName(schema);
            int acquired;
            try (PreparedStatement ps = query(connection, "SELECT GET_LOCK(?, 0)")) {
                ps.setString(1, name);
                try (ResultSet rs = ps.executeQuery()) {
                    acquired = rs.next() ? rs.getInt(1) : 0;
                }
            }
            if (acquired != 1) {
                throw new IllegalStateException(
                    "同一数据库已有另一个 zOps 实例在运行（命名锁 " + name + " 被占用），拒绝启动。"
                        + "当前版本不支持同库多实例；请先停止另一个实例。");
            }
            if (hasActiveClusterNode(connection)) {
                throw new IllegalStateException("同一数据库已有集群节点，拒绝启动单实例节点");
            }
            long connectionId;
            try (PreparedStatement ps = query(connection, "SELECT CONNECTION_ID()");
                 ResultSet rs = ps.executeQuery()) {
                connectionId = rs.next() ? rs.getLong(1) : -1;
            }
            this.lockConnection = connection;
            this.lockName = name;
            this.lockConnectionId = connectionId;
            this.enabled = true;
            this.available = true;
            // 只记录锁名与库名，不记录连接串、用户名或口令。
            log.info("单实例保护已启用：持有数据库命名锁 {}（schema {}）", name, schema);
        } catch (SQLException e) {
            throw new IllegalStateException("无法获取单实例数据库锁，拒绝启动", e);
        } finally {
            if (connection != null && lockConnection != connection) closeQuietly(connection);
        }
    }

    private static boolean hasActiveClusterNode(Connection connection) throws SQLException {
        try (PreparedStatement ps = query(connection, """
                SELECT 1 FROM distributed_task_lease WHERE lease_key LIKE 'cluster-node:%'
                  AND lease_until > CURRENT_TIMESTAMP(3) LIMIT 1
                """); ResultSet rs = ps.executeQuery()) {
            return rs.next();
        } catch (SQLException e) {
            if (e.getErrorCode() == 1146 && "42S02".equals(e.getSQLState())) return false;
            throw e;
        }
    }

    /**
     * 专用连接：不由连接池回收，并设置有限的连接/读写超时。
     * 不设置 autoReconnect：锁属于连接，重连后旧锁已经无效，必须走健康检查。
     */
    Connection dedicatedConnection(String url, String user, String password)
            throws SQLException {
        Properties props = new Properties();
        props.setProperty("user", user == null ? "" : user);
        props.setProperty("password", password == null ? "" : password);
        props.setProperty("connectTimeout", String.valueOf(CONNECT_TIMEOUT_MS));
        props.setProperty("socketTimeout", String.valueOf(SOCKET_TIMEOUT_MS));
        props.setProperty("autoReconnect", "false");
        return DriverManager.getConnection(url, props);
    }

    /** 所有锁查询都带查询超时，避免网络黑洞把定时健康检查永久挂住。 */
    private static PreparedStatement query(Connection connection, String sql) throws SQLException {
        PreparedStatement ps = connection.prepareStatement(sql);
        ps.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
        return ps;
    }

    /**
     * 锁名必须短于 MySQL 的 64 字节限制。用 schema 的 MD5 保持稳定且不含特殊字符；
     * 与既有 QA 的 opsmind:+MD5(schema) 约定一致。
     */
    public static String lockName(String schema) {
        String key = schema == null || schema.isBlank() ? "default" : schema;
        return LOCK_PREFIX + md5Hex(key);
    }

    private static String md5Hex(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            // 所有 JVM 都必须提供 MD5；走到这里说明运行环境异常。
            throw new IllegalStateException("无法计算单实例锁名", e);
        }
    }

    /** 每 5 秒确认专用连接与命名锁仍然有效。 */
    @Scheduled(fixedDelay = 5000)
    public void healthCheck() {
        if (multiInstance) {
            checkCluster();
            return;
        }
        if (!enabled || !available) {
            return;
        }
        try {
            if (lockConnection == null || lockConnection.isClosed()) {
                loseLock("锁专用连接已断开", "锁专用连接已关闭");
                return;
            }
            try (PreparedStatement ps = query(lockConnection,
                "SELECT IS_USED_LOCK(?), CONNECTION_ID()")) {
                ps.setString(1, lockName);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next() || rs.getLong(1) != lockConnectionId) {
                        loseLock("单实例命名锁已丢失", "命名锁已不属于当前连接");
                    }
                }
            }
        } catch (SQLException e) {
            loseLock("单实例锁健康检查失败", "健康检查异常：" + e.getMessage());
        }
    }

    private void checkCluster() {
        if (shuttingDown.get()) return;
        try {
            if (clusterReadiness.heartbeatLost()) {
                loseLock("集群节点租约已丢失", "节点心跳已过期");
                return;
            }
        } catch (RuntimeException e) {
            unavailableReason = "集群数据库协调不可用";
            available = false;
            return;
        }
        try {
            clusterReadiness.probeRedis();
            if (!available) {
                available = true;
                log.info("集群 Redis 已恢复，实例可继续接流量");
            }
        } catch (RuntimeException e) {
            if (available) {
                log.warn("集群 Redis 不可用，实例就绪检查将返回 503（{}）", e.getClass().getSimpleName());
            }
            unavailableReason = "集群 Redis 不可用";
            available = false;
        }
    }

    /**
     * @param safeReason readiness 对外可见的固定文案，不含 SQL/连接细节
     * @param detail     仅写入日志的内部诊断
     */
    private void loseLock(String safeReason, String detail) {
        available = false;
        unavailableReason = safeReason;
        log.error("单实例锁已丢失，实例进入不可用并准备退出：{}", detail);
        if (shuttingDown.compareAndSet(false, true)) {
            Thread exit = new Thread(() -> {
                try {
                    SpringApplication.exit(context, () -> 1);
                } finally {
                    System.exit(1);
                }
            }, "single-instance-lock-lost");
            exit.setDaemon(false);
            exit.start();
        }
    }

    /** readiness 必须综合此状态，不能只查 select 1。 */
    public boolean isAvailable() {
        return !(enabled || multiInstance) || available;
    }

    public boolean isMultiInstance() { return multiInstance; }

    public String unavailableReason() {
        return available ? null : unavailableReason;
    }

    @PreDestroy
    void release() {
        if (multiInstance && clusterReadiness != null) clusterReadiness.release();
        Connection connection = lockConnection;
        lockConnection = null;
        if (connection == null) {
            return;
        }
        try {
            if (lockName != null && !connection.isClosed()) {
                try (PreparedStatement ps = query(connection, "SELECT RELEASE_LOCK(?)")) {
                    ps.setString(1, lockName);
                    ps.executeQuery().close();
                }
            }
        } catch (SQLException ignored) {
            // 连接已断开时锁会随连接释放。
        } finally {
            closeQuietly(connection);
        }
    }

    private static void closeQuietly(Connection connection) {
        try {
            connection.close();
        } catch (SQLException ignored) {
            // 已关闭。
        }
    }
}
