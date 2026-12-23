package com.aiops.database;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.ssh.SshExecutor;
import com.aiops.ssh.SshReadGate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 数据库只读入口的失败传播、厂商探测与命令构造。
 *
 * <p>这些用例不连数据库：SSH 层用桩返回真实 SshExecResult 形状，重点验证
 * 「失败绝不进入解析」「厂商探测不依赖自身变量」「缓存绑定连接身份」。
 */
class DatabaseQueryServiceTest {

    private DbInstanceService instances;
    private HostService hostService;
    private SshExecutor ssh;
    private AuditQueryService audit;
    private DatabaseQueryService service;
    private DbInstance instance;
    private Host host;

    @BeforeEach
    void setUp() {
        instances = mock(DbInstanceService.class);
        hostService = mock(HostService.class);
        ssh = mock(SshExecutor.class);
        audit = mock(AuditQueryService.class);
        service = new DatabaseQueryService(instances, hostService, ssh, audit, new SshReadGate(8));

        host = new Host();
        host.setId(11L);
        host.setName("db-host");
        host.setHost("10.0.0.11");
        host.setPort(22);
        host.setCreatedBy("alice");

        instance = new DbInstance();
        instance.setId(5L);
        instance.setName("orders");
        instance.setHostId(11L);
        instance.setEngine(DbInstance.ENGINE_MYSQL);
        instance.setPort(3306);
        instance.setDbUser("reader");
        instance.setPasswordEnc("enc");

        when(instances.require(5L, "alice")).thenReturn(instance);
        when(instances.decryptPassword(instance)).thenReturn("db-pass");
        when(hostService.require(11L)).thenReturn(host);
        when(hostService.decryptPassword(host)).thenReturn("ssh-pass");
    }

    @Test
    void credentialsStayOnStdinAndUseClientSpecificEscaping() {
        String secret = "x:\\\"#'测试";
        String input = new String(DatabaseClient.input(instance, secret, "SELECT 1"), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("password=\"x:\\\\\\\"#'测试\"\nSELECT 1\n", input);
        instance.setEngine(DbInstance.ENGINE_POSTGRES);
        instance.setDbUser("a:b");
        String pg = new String(DatabaseClient.input(instance, secret, null), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("127.0.0.1:" + instance.getPort() + ":*:a\\:b:x\\:\\\\\"#'测试\n", pg);
        assertThrows(BizException.class, () -> DatabaseClient.input(instance, "a\nb", null));
        instance.setEngine(DbInstance.ENGINE_REDIS);
        assertEquals(secret, new String(DatabaseClient.input(instance, secret, null), java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void redisTestRequiresActualPongAndNeverRunsSql() {
        instance.setEngine(DbInstance.ENGINE_REDIS);
        instance.setPort(16379);
        when(instances.decryptPassword(instance)).thenReturn("");
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenReturn(ok("PONG\n"));
        assertTrue(service.test(5L, "alice") > 0);
        ArgumentCaptor<String> command = ArgumentCaptor.forClass(String.class);
        verify(ssh).execWithInput(eq(host), eq("ssh-pass"), command.capture(), anyInt(), any(byte[].class));
        assertTrue(command.getValue().contains("PING"));
        assertFalse(command.getValue().contains("SELECT"));
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenReturn(ok("OK\n"));
        assertEquals(502, assertThrows(BizException.class,
            () -> service.test(5L, "alice")).getCode());
        assertEquals(400, assertThrows(BizException.class,
            () -> service.query(5L, null, "SELECT 1", "alice")).getCode());
    }

    @ParameterizedTest
    @ValueSource(strings = {"TOPSECRET", "Sample42", "测试数据"})
    void clientFailurePropagatesBeforeParsingAndAuditHasNoRawSql(String marker) {
        List<String> commands = new ArrayList<>();
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenAnswer(inv -> {
            String command = inv.getArgument(2);
            commands.add(command);
            if (command.contains("SELECT VERSION()")) {
                return ok("8.0.36");
            }
            // MySQL 语法错误：stdout 里带原始 SQL 常量，旧实现会把它当列名/数据返回。
            return new SshExecutor.SshExecResult(1,
                "ERROR 1064 (42000): You have an error ... near '" + marker + "' at line 1",
                "", 5, false, null);
        });

        BizException e = assertThrows(BizException.class, () ->
            service.query(5L, null, "SELECT * FROM users WHERE pwd='" + marker + "'", "alice"));
        assertEquals(502, e.getCode());
        assertTrue(e.getMessage().contains("退出码 1"));

        // 审计只允许固定类别与退出码，不能出现 SQL 原文或客户端错误行。
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(audit).recordForHost(org.mockito.ArgumentMatchers.argThat(h -> Long.valueOf(11L).equals(h.getId())), eq("alice"), eq("数据库查询（SELECT）"),
            eq(CommandAudit.SOURCE_DATABASE), eq(false), reason.capture(), eq(1),
            isNull(), isNull(), anyLong());
        assertEquals("命令执行失败", reason.getValue());
        assertFalse(reason.getValue().contains(marker));
        assertFalse(reason.getValue().contains("SELECT"));

        assertEquals(2, commands.size(), "一次探测 + 一次查询，失败后不得静默重试");
    }

    @Test
    void timeoutReturns504AndFixedAuditCategory() {
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenAnswer(inv -> {
            String command = inv.getArgument(2);
            if (command.contains("SELECT VERSION()")) {
                return ok("8.0.36");
            }
            return new SshExecutor.SshExecResult(null, "", "", 30_000, true, "命令执行超时");
        });

        BizException e = assertThrows(BizException.class, () ->
            service.query(5L, null, "SELECT * FROM huge", "alice"));
        assertEquals(504, e.getCode());
        verify(audit).recordForHost(org.mockito.ArgumentMatchers.argThat(h -> Long.valueOf(11L).equals(h.getId())), eq("alice"), eq("数据库查询（SELECT）"),
            eq(CommandAudit.SOURCE_DATABASE), eq(false), eq("命令执行超时"),
            isNull(), isNull(), isNull(), anyLong());
    }

    @Test
    void postgresUsesPgOptionsAndNoSetCommandTagInData() {
        instance.setEngine(DbInstance.ENGINE_POSTGRES);
        instance.setPort(5432);
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenReturn(ok("42"));

        DatabaseQueryService.QueryResult result = service.query(5L, null,
            "SELECT answer FROM t", "alice");
        assertEquals(1, result.rowCount());
        assertEquals("42", result.rows().get(0).get(0));

        ArgumentCaptor<String> command = ArgumentCaptor.forClass(String.class);
        verify(ssh).execWithInput(eq(host), eq("ssh-pass"), command.capture(), anyInt(), any(byte[].class));
        String c = command.getValue();
        assertTrue(c.contains("PGPASSFILE="), c);
        assertFalse(c.contains("PGPASSWORD=") || c.contains("db-pass"));
        assertTrue(c.contains("PGOPTIONS="), c);
        assertTrue(c.contains("default_transaction_read_only=on"), c);
        assertTrue(c.contains("statement_timeout=15000"), c);
        assertTrue(c.contains("psql -X -q"), c);
        assertTrue(c.contains("ON_ERROR_STOP=1"), c);
        assertTrue(c.contains("LIMIT 501"), c);
        assertFalse(c.contains("-c 'SET "), "SET 命令标签不能混进 -t 数据输出");
    }

    @Test
    void readsTablesAndRowsInADatabaseWithAnInternalHyphen() {
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenReturn(ok("result\nsamples"));
        assertEquals(List.of("samples"), service.tables(5L, "opsmind-e2e-data", "alice"));
        assertEquals(List.of(List.of("samples")), service.query(5L, "opsmind-e2e-data", "SELECT 1", "alice").rows());
        var commands = ArgumentCaptor.forClass(String.class);
        verify(ssh, atLeastOnce()).execWithInput(any(), anyString(), commands.capture(), anyInt(), any(byte[].class));
        assertTrue(commands.getAllValues().stream().anyMatch(c -> c.contains("'opsmind-e2e-data'") && c.contains("SHOW TABLES")));
        assertEquals(400, assertThrows(BizException.class,
            () -> service.tables(5L, "-invalid", "alice")).getCode());
    }

    @Test
    void mysqlSessionIsReadOnlyAndUsesExecutionBudget() {
        List<String> commands = new ArrayList<>();
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenAnswer(inv -> {
            String command = inv.getArgument(2);
            commands.add(command);
            return command.contains("SELECT VERSION()") ? ok("8.0.36") : ok("1\n1");
        });

        service.query(5L, null, "SELECT 1", "alice");

        String query = commands.get(commands.size() - 1);
        assertTrue(query.contains("SET SESSION TRANSACTION READ ONLY"), query);
        assertTrue(query.contains("--defaults-file=") && query.contains("umask 077") && query.contains("trap "));
        assertFalse(query.contains("MYSQL_PWD") || query.contains("db-pass"));
        assertTrue(query.contains("--binary-mode"), query);
        assertTrue(query.contains("MAX_EXECUTION_TIME=15000"), query);
        assertTrue(query.contains("LIMIT 501"), query);
    }

    @Test
    void mariadbUsesItsOwnStatementTimeoutVariable() {
        List<String> commands = new ArrayList<>();
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenAnswer(inv -> {
            String command = inv.getArgument(2);
            commands.add(command);
            return command.contains("SELECT VERSION()")
                ? ok("10.11.5-MariaDB") : ok("1\n1");
        });

        service.query(5L, null, "SELECT 1", "alice");

        String query = commands.get(commands.size() - 1);
        assertTrue(query.contains("max_statement_time=15.0"), query);
        assertFalse(query.contains("MAX_EXECUTION_TIME"), query);
    }

    @Test
    void probeFailureUsesNoVendorVariableAndDoesNotRetryLongQuery() {
        int[] calls = {0};
        List<String> commands = new ArrayList<>();
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenAnswer(inv -> {
            calls[0]++;
            String command = inv.getArgument(2);
            commands.add(command);
            if (command.contains("SELECT VERSION()")) {
                throw new IllegalStateException("ssh 探测超时");
            }
            return ok("1\n1");
        });

        service.query(5L, null, "SELECT 1", "alice");
        assertEquals(2, calls[0], "探测失败后只执行一次查询，不得隐式重试");
        String firstQuery = commands.get(1);
        assertFalse(firstQuery.contains("MAX_EXECUTION_TIME"), firstQuery);
        assertFalse(firstQuery.contains("max_statement_time"), firstQuery);

        // 60 秒内复用 unknown 结论，不重复探测。
        service.query(5L, null, "SELECT 1", "alice");
        assertEquals(3, calls[0]);
    }

    @Test
    void vendorCacheIsBoundToHostAndPort() {
        List<String> commands = new ArrayList<>();
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenAnswer(inv -> {
            String command = inv.getArgument(2);
            commands.add(command);
            return command.contains("SELECT VERSION()") ? ok("8.0.36") : ok("1\n1");
        });

        service.query(5L, null, "SELECT 1", "alice");
        service.query(5L, null, "SELECT 1", "alice");
        long probesBefore = commands.stream().filter(c -> c.contains("SELECT VERSION()")).count();
        assertEquals(1, probesBefore);

        // 实例被编辑到另一台主机/端口后，旧厂商结论不能复用。
        instance.setHostId(12L);
        instance.setPort(3307);
        Host other = new Host();
        other.setId(12L);
        other.setName("db-host-2");
        other.setHost("10.0.0.12");
        other.setPort(22);
        when(hostService.require(12L)).thenReturn(other);
        when(hostService.decryptPassword(other)).thenReturn("ssh-pass");

        service.query(5L, null, "SELECT 1", "alice");
        long probesAfter = commands.stream().filter(c -> c.contains("SELECT VERSION()")).count();
        assertEquals(2, probesAfter);
    }

    @Test
    void testRequiresExactSelectOneRow() {
        List<String> commands = new ArrayList<>();
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenAnswer(inv -> {
            String command = inv.getArgument(2);
            commands.add(command);
            if (command.contains("SELECT VERSION()")) {
                return ok("8.0.36");
            }
            return ok("1\n1");
        });

        assertTrue(service.test(5L, "alice") > 0);
        String command = commands.get(commands.size() - 1);
        assertTrue(command.contains("SELECT 1"), command);
        assertFalse(command.contains("LIMIT"), "连通性测试必须保持严格的单行 SELECT 1");
    }

    @Test
    void testRejectsSuccessWithNonSelectOneOutput() {
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenAnswer(inv -> {
            String command = inv.getArgument(2);
            return command.contains("SELECT VERSION()") ? ok("8.0.36") : ok("connection refused");
        });

        BizException e = assertThrows(BizException.class, () -> service.test(5L, "alice"));
        assertEquals(502, e.getCode());
    }

    @Test
    void zeroRowsAreValidSuccess() {
        when(ssh.execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class))).thenAnswer(inv -> {
            String command = inv.getArgument(2);
            return command.contains("SELECT VERSION()") ? ok("8.0.36") : ok("id\tname\n");
        });

        DatabaseQueryService.QueryResult r = service.query(5L, null,
            "SELECT id, name FROM empty_table", "alice");
        assertEquals(0, r.rowCount());
        assertFalse(r.truncated());
        assertEquals("", r.raw());
        assertEquals(List.of("id", "name"), r.columns());
    }

    @Test
    void rejectsNonReadOnlySqlBeforeOpeningSsh() {
        BizException e = assertThrows(BizException.class, () ->
            service.query(5L, null, "DELETE FROM users", "alice"));
        assertEquals(400, e.getCode());
        verify(ssh, never()).execWithInput(any(), anyString(), anyString(), anyInt(), any(byte[].class));
    }

    private static SshExecutor.SshExecResult ok(String stdout) {
        return new SshExecutor.SshExecResult(0, stdout, "", 1, false, null);
    }
}
