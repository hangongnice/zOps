package com.aiops.database;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 只读 SQL 准入与输出解析：不连数据库、不需要目标机。 */
class DatabaseSqlGuardTest {

    @Test
    void allowsReadOnlyStatements() {
        assertNull(DatabaseSqlGuard.rejectReason("SELECT * FROM users"));
        assertNull(DatabaseSqlGuard.rejectReason("select 1"));
        assertNull(DatabaseSqlGuard.rejectReason("SELECT COUNT(*) FROM numbers"));
        assertNull(DatabaseSqlGuard.rejectReason("SHOW DATABASES"));
        assertNull(DatabaseSqlGuard.rejectReason("DESC users"));
        assertNull(DatabaseSqlGuard.rejectReason("SELECT * FROM t;"));   // 结尾分号允许
        // 单引号里出现函数名只是普通文本，不应被当成函数调用。
        assertNull(DatabaseSqlGuard.rejectReason("SELECT 'pg_sleep(5)' AS value"));
    }

    @Test
    void rejectsCteAndExplain() {
        // 只读语句白名单是 fail-closed：WITH / EXPLAIN 一律不进入词法校验。
        assertNotNull(DatabaseSqlGuard.rejectReason("WITH x AS (SELECT 1) SELECT * FROM x"));
        assertNotNull(DatabaseSqlGuard.rejectReason("EXPLAIN SELECT * FROM t"));
        assertNotNull(DatabaseSqlGuard.rejectReason("EXPLAIN ANALYZE DELETE FROM t"));
        assertNotNull(DatabaseSqlGuard.rejectReason("WITH x AS (SELECT 1) DELETE FROM t"));
    }

    @Test
    void rejectsQuotedFunctionBypass() {
        // PostgreSQL 双引号是标识符，不是字符串；带引号函数必须保守拒绝。
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT \"pg_sleep\"(1)"));
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT \"pg_catalog\".\"lo_export\"(1,'/tmp/x')"));
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT \"pg_sleep\" (1)"));
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT pg_catalog.pg_sleep(1)"));
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT user_write_function()"));
        assertNotNull(DatabaseSqlGuard.rejectReason(
            "SELECT set_config('transaction_read_only','off',false)"));
        // 普通带引号列名仍然可用。
        assertNull(DatabaseSqlGuard.rejectReason("SELECT \"name\" FROM users"));
    }

    @Test
    void rejectsWritesAndMultipleStatements() {
        assertNotNull(DatabaseSqlGuard.rejectReason("DELETE FROM users"));
        assertNotNull(DatabaseSqlGuard.rejectReason("UPDATE t SET a = 1"));
        assertNotNull(DatabaseSqlGuard.rejectReason("DROP TABLE t"));
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT 1; DROP TABLE t"));
        assertNotNull(DatabaseSqlGuard.rejectReason(""));
        assertNotNull(DatabaseSqlGuard.rejectReason(null));
    }

    @Test
    void rejectsSideEffectFragments() {
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT * FROM t INTO OUTFILE '/tmp/x'"));
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT 1 INTO\nOUTFILE '/tmp/x'"));
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT * FROM t FOR UPDATE"));
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT SLEEP(10)"));
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT 1\\g\n\\! echo REVIEW_MARKER"));
        assertNotNull(DatabaseSqlGuard.rejectReason("SELECT 1 # comment"));
    }

    @Test
    void validatesIdentifiers() {
        assertTrue(DatabaseSqlGuard.validIdentifier("aiops"));
        assertTrue(DatabaseSqlGuard.validIdentifier("db_1$"));
        assertFalse(DatabaseSqlGuard.validIdentifier("db;drop"));
        assertFalse(DatabaseSqlGuard.validIdentifier("db-name"));
        assertFalse(DatabaseSqlGuard.validIdentifier(""));
        assertFalse(DatabaseSqlGuard.validIdentifier(null));
    }

    @Test
    void shellQuotesSingleQuotes() {
        assertEquals("'abc'", DatabaseSqlGuard.shellQuote("abc"));
        assertEquals("'a'\\''b'", DatabaseSqlGuard.shellQuote("a'b"));
        assertEquals("''", DatabaseSqlGuard.shellQuote(null));
    }

    @Test
    void parsesTabularOutput() {
        String out = "id\tname\n1\talice\n2\tbob\n";
        DatabaseQueryService.QueryResult r = DatabaseQueryService.parseTabular("mysql", out);
        assertEquals(List.of("id", "name"), r.columns());
        assertEquals(2, r.rowCount());
        assertEquals("alice", r.rows().get(0).get(1));
        assertFalse(r.truncated());
    }

    @Test
    void parsesEscapedCellsAndRaggedRows() {
        String out = "a\tb\n1\tline1\\nline2\n3\n";
        DatabaseQueryService.QueryResult r = DatabaseQueryService.parseTabular("mysql", out);
        assertEquals("line1 line2", r.rows().get(0).get(1));
        assertEquals("", r.rows().get(1).get(1));   // 缺列补空，不抛错
    }

    @Test
    void collectsFirstColumn() {
        DatabaseQueryService.QueryResult r = DatabaseQueryService.parseTabular("mysql",
            "Database\ninformation_schema\naiops\n");
        assertEquals(List.of("information_schema", "aiops"),
            DatabaseQueryService.firstColumn(r));
    }

    @Test
    void skipsClientWarningBeforeHeader() {
        String out = "WARNING: option --ssl-verify-server-cert is disabled, "
            + "because of an insecure passwordless login.\n"
            + "VERSION()\n26.10.0\n";
        DatabaseQueryService.QueryResult r = DatabaseQueryService.parseTabular("mysql", out);
        assertEquals(List.of("VERSION()"), r.columns());
        assertEquals(1, r.rowCount());
        assertEquals("26.10.0", r.rows().get(0).get(0));
    }

    @Test
    void keepsWarningTextInsideARow() {
        String out = "note\nWARNING: not first line\n";
        DatabaseQueryService.QueryResult r = DatabaseQueryService.parseTabular("mysql", out);
        assertEquals(1, r.rowCount());
        assertEquals("WARNING: not first line", r.rows().get(0).get(0));
    }

    @org.junit.jupiter.api.Test void limitsWithoutWhitespace() {
        org.junit.jupiter.api.Assertions.assertTrue(DatabaseSqlGuard.withRowLimit("select(1)", 500).endsWith("LIMIT 501"));
    }
}
