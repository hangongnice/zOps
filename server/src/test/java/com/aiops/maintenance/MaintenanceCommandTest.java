package com.aiops.maintenance;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.lang.reflect.InvocationTargetException;
import java.sql.Connection;
import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.*;

class MaintenanceCommandTest {
    private Connection database(String mode) throws Exception {
        var connection = DriverManager.getConnection("jdbc:h2:mem:;MODE=MySQL");
        try (var s = connection.createStatement()) {
            s.execute("CREATE TABLE sys_config (config_key VARCHAR(64) PRIMARY KEY, config_value VARCHAR(255), updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP)");
            s.execute("CREATE TABLE sys_user (id BIGINT PRIMARY KEY, username VARCHAR(64), password VARCHAR(100), status INT, pwd_version INT, role VARCHAR(32))");
            s.execute("CREATE TABLE maintenance_audit (action VARCHAR(32), target VARCHAR(64), edition VARCHAR(16))");
            s.execute("INSERT INTO sys_config VALUES ('system.deployment_mode', '" + mode + "', CURRENT_TIMESTAMP), ('system.initial_setup_completed','true',CURRENT_TIMESTAMP), ('system.security_entrance','old-entry',CURRENT_TIMESTAMP), ('system.security_entrance_version','old-version',CURRENT_TIMESTAMP)");
            s.execute("INSERT INTO sys_user VALUES (1,'target','old',1,2,'ADMIN'), (2,'other','other-hash',1,1,'USER'), (3,'disabled','disabled-hash',0,0,'USER')");
        }
        return connection;
    }

    @Test void passwordChangesOnlyTheChosenInstanceAndAccount() throws Exception {
        try (var personal = database("personal"); var team = database("enterprise")) {
            assertThrows(BizException.class, () -> password(team, "personal", "target"));
            assertThrows(BizException.class, () -> password(team, "enterprise", "disabled"));
            password(team, "enterprise", "target");
            try (var s = team.createStatement(); var rs = s.executeQuery("SELECT password,pwd_version,role FROM sys_user ORDER BY id")) {
                assertTrue(rs.next());
                assertTrue(new BCryptPasswordEncoder().matches("New-password-2026.", rs.getString(1)));
                assertEquals(3, rs.getInt(2));
                assertEquals("ADMIN", rs.getString(3));
                assertTrue(rs.next()); assertEquals("other-hash", rs.getString(1));
            }
            try (var s = personal.createStatement(); var rs = s.executeQuery("SELECT password FROM sys_user WHERE id=1")) {
                assertTrue(rs.next()); assertEquals("old", rs.getString(1));
            }
            try (var s = team.createStatement(); var rs = s.executeQuery("SELECT action,target,edition FROM maintenance_audit")) {
                assertTrue(rs.next()); assertEquals("password", rs.getString(1)); assertEquals("target", rs.getString(2)); assertEquals("enterprise", rs.getString(3)); assertFalse(rs.next());
            }
        }
    }

    @Test void personalMemberAndTeamMemberCanRecoverWithoutChangingOtherAccounts() throws Exception {
        try (var personal = database("personal"); var team = database("enterprise")) {
            password(personal, "personal", "other");
            password(team, "enterprise", "other");
            for (var c : new Connection[]{personal, team}) {
                try (var s = c.createStatement(); var rs = s.executeQuery("SELECT password, pwd_version, role FROM sys_user ORDER BY id")) {
                    assertTrue(rs.next());
                    assertEquals("old", rs.getString(1));
                    assertTrue(rs.next());
                    assertTrue(new BCryptPasswordEncoder().matches("New-password-2026.", rs.getString(1)));
                    assertEquals(2, rs.getInt(2));
                    assertEquals("USER", rs.getString(3));
                }
            }
        }
    }

    @Test void failedAuditRollsBackPasswordAndEntranceChanges() throws Exception {
        try (var c = database("enterprise"); var s = c.createStatement()) {
            s.execute("DROP TABLE maintenance_audit");
            assertThrows(java.sql.SQLException.class, () -> password(c, "enterprise", "target"));
            try (var rs = s.executeQuery("SELECT password, pwd_version FROM sys_user WHERE id=1")) {
                assertTrue(rs.next()); assertEquals("old", rs.getString(1)); assertEquals(2, rs.getInt(2));
            }
            assertThrows(java.sql.SQLException.class, () -> entrance(c, "enterprise", "new-entry"));
            try (var rs = s.executeQuery("SELECT config_value FROM sys_config WHERE config_key LIKE 'system.security_entrance%' ORDER BY config_key")) {
                assertTrue(rs.next()); assertEquals("old-entry", rs.getString(1));
                assertTrue(rs.next()); assertEquals("old-version", rs.getString(1));
            }
        }
    }

    @Test void samePasswordIsNotARecovery() throws Exception {
        try (var c = database("personal")) {
            password(c, "personal", "target");
            assertThrows(BizException.class, () -> password(c, "personal", "target"));
            try (var s = c.createStatement(); var rs = s.executeQuery("SELECT pwd_version FROM sys_user WHERE id=1")) {
                assertTrue(rs.next()); assertEquals(3, rs.getInt(1));
            }
        }
    }

    @Test void resettingEntranceRevalidatesAndInvalidatesOldGrants() throws Exception {
        try (var c = database("personal")) {
            assertThrows(BizException.class, () -> entrance(c, "personal", "login"));
            assertThrows(BizException.class, () -> entrance(c, "personal", ""));
            entrance(c, "personal", "new-entry");
            try (var s = c.createStatement(); var rs = s.executeQuery("SELECT config_value FROM sys_config WHERE config_key LIKE 'system.security_entrance%' ORDER BY config_key")) {
                assertTrue(rs.next()); assertEquals("new-entry", rs.getString(1));
                assertTrue(rs.next()); assertNotEquals("old-version", rs.getString(1));
            }
        }
    }

    private void password(Connection c, String mode, String user) throws Exception {
        invoke("resetPassword", new Class<?>[]{Connection.class, String.class, String.class, char[].class}, c, mode, user, "New-password-2026.".toCharArray());
    }

    private void entrance(Connection c, String mode, String path) throws Exception {
        invoke("resetEntrance", new Class<?>[]{Connection.class, String.class, String.class}, c, mode, path);
    }

    private void invoke(String method, Class<?>[] types, Object... args) throws Exception {
        var operation = Class.forName("com.aiops.maintenance.MaintenanceCommand").getDeclaredMethod(method, types);
        operation.setAccessible(true);
        try { operation.invoke(null, args); }
        catch (InvocationTargetException e) { throw (Exception) e.getCause(); }
    }
}
