package com.aiops.maintenance;

import com.aiops.common.BizException;
import com.aiops.config.PlatformAccountService;
import com.aiops.config.SingleInstanceGuard;
import com.aiops.config.SystemConfigService;
import com.aiops.security.SecurityEntranceService;
import com.aiops.user.UserService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Locale;
import java.util.Properties;

/** 独立的部署者维护命令；不启动应用、调度器或 HTTP 接口。 */
public final class MaintenanceCommand {
    private MaintenanceCommand() {}

    public static int run(String[] args) {
        if (args.length < 3 || !validEdition(args[1])
                || !("password".equals(args[2]) && args.length == 4 || "entrance".equals(args[2]) && args.length == 3)) {
            System.err.println("用法：maintenance <personal|enterprise> <password 用户名|entrance>");
            return 2;
        }
        var console = System.console();
        if (console == null || !console.isTerminal()) {
            System.err.println("维护需要交互式终端，不接受命令参数或管道中的密码");
            return 2;
        }
        String expected = args[1];
        String declared = System.getenv("AIOPS_INSTANCE_EDITION");
        String url = System.getenv("AIOPS_DB_URL");
        String user = System.getenv("AIOPS_DB_USER");
        String secret = System.getenv("AIOPS_DB_PASSWORD");
        String expectedDatabase = System.getenv("AIOPS_MAINTENANCE_DB_ID");
        if (url == null || !url.startsWith("jdbc:mysql://") || user == null || user.isBlank()
                || secret == null || secret.isBlank() || expectedDatabase == null || expectedDatabase.isBlank()
                || declared != null && !declared.isBlank() && !expected.equals(declared)) {
            System.err.println("部署数据库配置或实例版本不符，未修改任何数据");
            return 2;
        }
        Properties props = new Properties();
        props.setProperty("user", user);
        props.setProperty("password", secret);
        props.setProperty("connectTimeout", "4000");
        props.setProperty("socketTimeout", "10000");
        props.setProperty("autoReconnect", "false");
        try (var c = DriverManager.getConnection(url, props)) {
            try (var q = c.prepareStatement("SELECT @@hostname, DATABASE(), @@server_uuid")) {
                q.setQueryTimeout(5);
                try (var rs = q.executeQuery()) {
                    if (!rs.next()) throw new SQLException("无法确认目标实例");
                    if (!expectedDatabase.equals(rs.getString(3) + "/" + rs.getString(2))) {
                        throw new BizException(409, "目标数据库标识不符，未修改任何数据");
                    }
                    console.printf("实例：%s / %s；版本：%s%n", rs.getString(1), rs.getString(2), expected.equals("personal") ? "个人版" : "团队版");
                }
            }
            lockOffline(c);
            requireEdition(c, expected, false);
            String target = "password".equals(args[2]) ? normalizedUsername(args[3]) : null;
            if (target != null) requireUser(c, target, false);
            console.printf("操作：%s%n", target == null ? "修改安全入口" : "重置账号 " + target + " 的密码");
            if (!"确认".equals(console.readLine("输入「确认」继续："))) return 3;
            if (target != null) {
                char[] first = console.readPassword("新密码：");
                char[] repeat = console.readPassword("再次输入：");
                try {
                    if (first == null || repeat == null || !Arrays.equals(first, repeat)) {
                        throw new BizException(400, "两次密码不一致，未修改");
                    }
                    resetPassword(c, expected, target, first);
                } finally {
                    if (first != null) Arrays.fill(first, '\0');
                    if (repeat != null) Arrays.fill(repeat, '\0');
                }
            } else {
                char[] entrance = console.readPassword("新的安全入口（不含域名）：");
                try { resetEntrance(c, expected, entrance == null ? "" : new String(entrance)); }
                finally { if (entrance != null) Arrays.fill(entrance, '\0'); }
            }
            console.printf("已更新。请使用新入口或新密码重新登录。%n");
            return 0;
        } catch (BizException e) {
            System.err.println(e.getMessage());
        } catch (SQLException | RuntimeException e) {
            System.err.println("维护未能确认完成。请核对目标库、维护迁移及服务状态，勿盲目重试。");
        }
        return 1;
    }

    static void resetPassword(Connection c, String edition, String username, char[] password) throws SQLException {
        String target = normalizedUsername(username);
        String raw = new String(password);
        UserService.validatePasswordStrength(raw);
        var encoder = new BCryptPasswordEncoder();
        String hash;
        try { hash = encoder.encode(raw); }
        catch (IllegalArgumentException e) { throw new BizException(400, "密码编码后过长，请缩短后重试"); }
        transaction(c, () -> {
            requireEdition(c, edition, true);
            var account = requireUser(c, target, true);
            if (account.hash() != null && account.hash().startsWith("$2") && encoder.matches(raw, account.hash())) {
                throw new BizException(400, "新密码不能与当前密码相同");
            }
            try (var q = c.prepareStatement("UPDATE sys_user SET password=?, pwd_version=COALESCE(pwd_version,0)+1 WHERE id=?")) {
                q.setString(1, hash); q.setLong(2, account.id());
                if (q.executeUpdate() != 1) throw new SQLException("目标账号未更新");
            }
            record(c, "password", target, edition);
        });
    }

    static void resetEntrance(Connection c, String edition, String path) throws SQLException {
        String normalized = SecurityEntranceService.validate(path);
        transaction(c, () -> {
            requireEdition(c, edition, true);
            if (normalized.equals(value(c, SecurityEntranceService.KEY_ENTRANCE, true))) {
                throw new BizException(400, "新入口不能与当前入口相同");
            }
            upsert(c, SecurityEntranceService.KEY_ENTRANCE, normalized);
            upsert(c, SecurityEntranceService.KEY_VERSION, SecurityEntranceService.newVersion());
            record(c, "entrance", "", edition);
        });
    }

    private static void lockOffline(Connection c) throws SQLException {
        String catalog = c.getCatalog();
        if (catalog == null || catalog.isBlank()) throw new BizException(400, "未指定数据库");
        try (var q = c.prepareStatement("SELECT GET_LOCK(?,0)")) {
            q.setQueryTimeout(5);
            q.setString(1, SingleInstanceGuard.lockName(catalog));
            try (var rs = q.executeQuery()) {
                if (!rs.next() || rs.getInt(1) != 1) {
                    throw new BizException(409, "该库中的应用仍在运行；请在确认的维护窗口停止后再试");
                }
            }
        }
    }

    private static void requireEdition(Connection c, String edition, boolean locking) throws SQLException {
        if (!validEdition(edition)
                || !edition.equals(value(c, SystemConfigService.KEY_DEPLOYMENT_MODE, locking))
                || !"true".equals(value(c, PlatformAccountService.INITIAL_SETUP_COMPLETED, locking))) {
            throw new BizException(409, "目标版本不符或尚未完成初始化，未修改任何数据");
        }
    }

    private static boolean validEdition(String value) { return "personal".equals(value) || "enterprise".equals(value); }

    private static String value(Connection c, String key, boolean locking) throws SQLException {
        try (var q = c.prepareStatement("SELECT config_value FROM sys_config WHERE config_key=?" + (locking ? " FOR UPDATE" : ""))) {
            q.setString(1, key);
            try (var rs = q.executeQuery()) { return rs.next() ? rs.getString(1) : ""; }
        }
    }

    private static String normalizedUsername(String raw) {
        String user = raw.trim().toLowerCase(Locale.ROOT);
        if (!user.matches("[a-z0-9_]{3,32}")) throw new BizException(400, "请输入完整的账号登录名");
        return user;
    }

    private record Account(long id, String hash) {}

    private static Account requireUser(Connection c, String username, boolean locking) throws SQLException {
        try (var q = c.prepareStatement("SELECT id, status, username, password FROM sys_user WHERE username=?" + (locking ? " FOR UPDATE" : ""))) {
            q.setString(1, username);
            try (var rs = q.executeQuery()) {
                if (rs.next() && rs.getInt(2) == 1 && username.equalsIgnoreCase(rs.getString(3))) {
                    return new Account(rs.getLong(1), rs.getString(4));
                }
                throw new BizException(404, "该账号不存在或未启用，不会创建或解封账号");
            }
        }
    }

    private static void upsert(Connection c, String key, String value) throws SQLException {
        try (var q = c.prepareStatement("INSERT INTO sys_config (config_key,config_value,updated_at) VALUES (?,?,CURRENT_TIMESTAMP) ON DUPLICATE KEY UPDATE config_value=?,updated_at=CURRENT_TIMESTAMP")) {
            q.setString(1, key); q.setString(2, value); q.setString(3, value); q.executeUpdate();
        }
    }

    private static void record(Connection c, String action, String target, String edition) throws SQLException {
        try (var q = c.prepareStatement("INSERT INTO maintenance_audit (action, target, edition) VALUES (?,?,?)")) {
            q.setString(1, action); q.setString(2, target); q.setString(3, edition); q.executeUpdate();
        }
    }

    private interface Operation { void apply() throws SQLException; }

    private static void transaction(Connection c, Operation task) throws SQLException {
        c.setAutoCommit(false);
        try {
            task.apply();
            c.commit();
        } catch (SQLException | RuntimeException | Error e) {
            try {
                c.rollback();
                c.setAutoCommit(true);
            } catch (SQLException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
                try { c.close(); }
                catch (SQLException closeFailure) { e.addSuppressed(closeFailure); }
            }
            throw e;
        }
        c.setAutoCommit(true);
    }
}
