package com.aiops.config;

import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchemaStartupCheckTest {
    @Test
    void monitorHistoryColumnsRequireMigration086() throws Exception {
        List<String> columns = List.of("disk_read_bytes", "disk_write_bytes", "disk_reads",
            "disk_writes", "net_json", "disk_json");
        try (Connection conn = DriverManager.getConnection(newDbUrl())) {
            createAll(conn);
            try (Statement st = conn.createStatement()) {
                for (String column : columns) {
                    st.execute("ALTER TABLE \"host_metric\" DROP COLUMN \"" + column + "\"");
                }
            }
            var missing = new SchemaStartupCheck(null).findMissing(conn);
            assertEquals(6, missing.size(), missing.toString());
            for (String column : columns) {
                assertTrue(missing.stream().anyMatch(m -> m.contains("host_metric." + column)
                    && m.contains("086")), column);
            }
        }
    }

    /**
     * 079 的 UA 列必须进自检。
     *
     * <p>漏执行 079 时登录写入会 {@code Unknown column 'user_agent'} 直接 500 ——
     * 那是「登录即全站不可用」的级别。自检不拦住它，部署脚本也拦不住。
     */
    @Test
    void loginLogUaColumnsAreRequired() throws Exception {
        try (Connection conn = DriverManager.getConnection(newDbUrl())) {
            createAll(conn);
            try (Statement st = conn.createStatement()) {
                st.execute("ALTER TABLE \"login_log\" DROP COLUMN \"user_agent\"");
                st.execute("ALTER TABLE \"login_log\" DROP COLUMN \"ua_name\"");
            }
            var missing = new SchemaStartupCheck(null).findMissing(conn);
            assertEquals(2, missing.size(), missing.toString());
            assertTrue(missing.stream().anyMatch(m -> m.contains("user_agent") && m.contains("079")));
            assertTrue(missing.stream().anyMatch(m -> m.contains("ua_name") && m.contains("079")));
        }
    }

    @Test
    void latestMigrationObjectsAreRequired() throws Exception {
        try (Connection conn = DriverManager.getConnection(newDbUrl())) {
            createAll(conn);
            try (Statement st = conn.createStatement()) {
                st.execute("DROP TABLE \"workspace\"");
                st.execute("ALTER TABLE \"agent_session\" DROP COLUMN \"workspace_id\"");
                st.execute("ALTER TABLE \"sys_user\" DROP COLUMN \"file_access\"");
                st.execute("ALTER TABLE \"sys_user\" DROP COLUMN \"file_perms\"");
            }
            var missing = new SchemaStartupCheck(null).findMissing(conn);
            assertEquals(4, missing.size(), missing.toString());
            assertTrue(missing.stream().anyMatch(m -> m.contains("workspace_id") && m.contains("046")));
        }
    }

    @Test void similarNamesNeverSatisfyAnExactRequirement() throws Exception {
        try (var conn = DriverManager.getConnection(newDbUrl()); var st = conn.createStatement()) {
            createAll(conn);
            var check = new SchemaStartupCheck(null);
            for (var entry : SchemaStartupCheck.REQUIRED.entrySet()) {
                String table = entry.getKey();
                String column = entry.getValue().columns().stream().filter(c -> c.contains("_")).findFirst().orElse(null);
                if (column == null) continue;
                String alias = column.replace('_', 'x');
                String rename = "ALTER TABLE \"" + table + "\" RENAME COLUMN ";
                st.execute(rename + "\"" + column + "\" TO \"" + alias + "\"");
                assertTrue(check.findMissing(conn).stream().anyMatch(s -> s.startsWith("缺列 " + table + "." + column + "（")),
                        table + "." + column);
                st.execute(rename + "\"" + alias + "\" TO \"" + column + "\"");
            }
            assertTrue(check.findMissing(conn).isEmpty());
        }
    }

    private static String newDbUrl() {
        return "jdbc:h2:mem:schema_" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1";
    }

    /** 按清单建出全部表和列；表名列名加引号保持小写，与 MySQL 一致。 */
    private static void createAll(Connection conn) throws Exception {
        try (Statement st = conn.createStatement()) {
            for (var e : SchemaStartupCheck.REQUIRED.entrySet()) {
                StringBuilder sql = new StringBuilder("CREATE TABLE \"" + e.getKey() + "\" (\"id\" INT");
                for (String col : e.getValue().columns()) {
                    sql.append(", \"").append(col).append("\" INT");
                }
                sql.append(")");
                st.execute(sql.toString());
            }
            st.execute("CREATE UNIQUE INDEX \"uq_work_alert\" ON \"team_work_change\" (\"alert_id\")");
            st.execute("CREATE UNIQUE INDEX \"uq_work_audit\" ON \"team_work_event\" (\"audit_id\")");
            st.execute("CREATE UNIQUE INDEX \"uq_work_ref\" ON \"team_work_event\" (\"kind\", \"ref_id\")");
            st.execute("CREATE UNIQUE INDEX \"uq_proposal_previous\" ON \"team_knowledge_proposal\" (\"previous_id\")");
            st.execute("CREATE UNIQUE INDEX \"uk_inspection_policy_owner_request\" ON \"inspection_policy\" (\"created_by\", \"creation_key\")");
            st.execute("CREATE INDEX \"idx_host_env_status\" ON \"host\" (\"env\", \"status\")");
            st.execute("CREATE INDEX \"idx_host_metric_time\" ON \"host_metric\" (\"host_id\", \"collected_at\")");
            st.execute("CREATE INDEX \"idx_host_metric_cleanup_time\" ON \"host_metric\" (\"collected_at\")");
            st.execute("CREATE INDEX \"idx_alert_rule_enabled\" ON \"alert_rule\" (\"enabled\", \"metric\")");
            st.execute("CREATE INDEX \"idx_alert_status\" ON \"ops_alert\" (\"status\", \"last_at\")");
            st.execute("CREATE INDEX \"idx_alert_rule_host\" ON \"ops_alert\" (\"rule_id\", \"host_id\", \"status\")");
            st.execute("CREATE UNIQUE INDEX \"uq_ops_alert_active\" ON \"ops_alert\" (\"rule_id\", \"host_id\", \"active_slot\")");
            st.execute("CREATE INDEX \"idx_db_instance_host\" ON \"db_instance\" (\"host_id\")");
            st.execute("CREATE INDEX \"idx_db_instance_owner\" ON \"db_instance\" (\"created_by\")");
            st.execute("CREATE UNIQUE INDEX \"uk_runtime_instance_name\" ON \"runtime_instance\" (\"host_id\", \"name\")");
            // 080：镜像路径唯一 + 按主机列镜像
            st.execute("CREATE UNIQUE INDEX \"uk_vm_iso_host_path\" ON \"vm_iso\" (\"host_id\",\"path\")");
            st.execute("CREATE INDEX \"idx_vm_iso_host\" ON \"vm_iso\" (\"host_id\", \"created_at\")");
            // 081/082：文件备注与收藏夹
            st.execute("CREATE UNIQUE INDEX \"uk_file_remark_path\" ON \"file_remark\" (\"host_id\", \"path\")");
            st.execute("CREATE UNIQUE INDEX \"uk_file_favorite_path\" ON \"file_favorite\" (\"username\", \"host_id\", \"path\")");
            st.execute("CREATE INDEX \"idx_file_favorite_user\" ON \"file_favorite\" (\"username\", \"host_id\", \"created_at\")");
            // 企业版 067—072
            st.execute("CREATE UNIQUE INDEX \"uk_team_name\" ON \"team\" (\"name\")");
            st.execute("CREATE UNIQUE INDEX \"uk_team_user\" ON \"team_member\" (\"team_id\", \"user_id\")");
            st.execute("CREATE UNIQUE INDEX \"uk_pending_invitation\" ON \"team_invitation\" (\"team_id\", \"invitee_id\", \"pending_slot\")");
            st.execute("CREATE INDEX \"idx_team_handoff_time\" ON \"team_handoff\" (\"team_id\", \"created_at\")");
            st.execute("ALTER TABLE \"fault_memory\" ADD COLUMN \"updated_at\" INT");
            st.execute("ALTER TABLE \"user_memory\" ADD COLUMN \"updated_at\" INT");
            st.execute("CREATE INDEX \"idx_fault_memory_team\" ON \"fault_memory\" (\"team_id\", \"updated_at\")");
            st.execute("CREATE INDEX \"idx_user_memory_team\" ON \"user_memory\" (\"team_id\", \"updated_at\")");
            st.execute("CREATE INDEX \"idx_host_team\" ON \"host\" (\"team_id\")");
            st.execute("CREATE INDEX \"idx_audit_team\" ON \"command_audit\" (\"team_id\")");
            st.execute("CREATE INDEX \"idx_notification_team\" ON \"notification\" (\"team_id\")");
            st.execute("CREATE UNIQUE INDEX \"uk_resource\" ON \"resource_lock\" (\"resource_type\", \"resource_id\")");
            st.execute("CREATE INDEX \"idx_lock_expires\" ON \"resource_lock\" (\"expires_at\")");
            st.execute("CREATE UNIQUE INDEX \"uq_script_library_scope_name\" ON \"script_library\" (\"name_scope\", \"name\")");
            st.execute("CREATE UNIQUE INDEX \"uq_compose_template_scope_name\" ON \"compose_template\" (\"name_scope\", \"name\")");
        }
    }

    @Test
    void completeSchemaReportsNothingMissing() throws Exception {
        try (Connection conn = DriverManager.getConnection(newDbUrl())) {
            createAll(conn);
            var check = new SchemaStartupCheck(null);
            assertEquals(List.of(), check.findMissing(conn));
        }
    }

    @Test
    void missingMetricCleanupIndexReportsMigration098() throws Exception {
        try (Connection conn = DriverManager.getConnection(newDbUrl())) {
            createAll(conn);
            try (Statement st = conn.createStatement()) {
                st.execute("DROP INDEX \"idx_host_metric_cleanup_time\"");
            }
            var missing = new SchemaStartupCheck(null).findMissing(conn);
            assertEquals(1, missing.size(), missing.toString());
            assertTrue(missing.get(0).contains("host_metric.idx_host_metric_cleanup_time(collected_at)")
                && missing.get(0).contains("098"), missing.toString());
        }
    }

    @Test
    void missingIdempotencyIndexIsReported() throws Exception {
        try (Connection conn = DriverManager.getConnection(newDbUrl())) {
            createAll(conn);
            try (Statement st = conn.createStatement()) {
                st.execute("DROP INDEX \"uk_inspection_policy_owner_request\"");
            }
            var missing = new SchemaStartupCheck(null).findMissing(conn);
            assertEquals(1, missing.size(), missing.toString());
            assertTrue(missing.get(0).contains("uk_inspection_policy_owner_request"));
        }
    }

    @Test
    void missingActiveAlertUniqueIndexIsReported() throws Exception {
        try (Connection conn = DriverManager.getConnection(newDbUrl())) {
            createAll(conn);
            try (Statement st = conn.createStatement()) {
                st.execute("DROP INDEX \"uq_ops_alert_active\"");
            }
            var missing = new SchemaStartupCheck(null).findMissing(conn);
            assertEquals(1, missing.size(), missing.toString());
            assertTrue(missing.get(0).contains("uq_ops_alert_active") && missing.get(0).contains("060"));
        }
    }

    @Test
    void missingNewModuleObjectsAreNamedWithScriptNumber() throws Exception {
        try (Connection conn = DriverManager.getConnection(newDbUrl())) {
            createAll(conn);
            try (Statement st = conn.createStatement()) {
                st.execute("ALTER TABLE \"host\" DROP COLUMN \"last_check_at\"");
                st.execute("DROP TABLE \"host_metric\"");
                st.execute("DROP TABLE \"db_instance\"");
            }
            var missing = new SchemaStartupCheck(null).findMissing(conn);
            assertEquals(3, missing.size(), missing.toString());
            assertTrue(missing.stream().anyMatch(m -> m.contains("host.last_check_at") && m.contains("056")));
            assertTrue(missing.stream().anyMatch(m -> m.contains("host_metric") && m.contains("057")));
            assertTrue(missing.stream().anyMatch(m -> m.contains("db_instance") && m.contains("059")));
        }
    }

    @Test
    void missingAlertRuleColumnAndMetricIndexAreNamedWithScriptNumber() throws Exception {
        try (Connection conn = DriverManager.getConnection(newDbUrl())) {
            createAll(conn);
            try (Statement st = conn.createStatement()) {
                st.execute("ALTER TABLE \"alert_rule\" DROP COLUMN \"created_by\"");
                st.execute("DROP INDEX \"idx_host_metric_time\"");
                st.execute("DROP INDEX \"idx_db_instance_owner\"");
            }
            var missing = new SchemaStartupCheck(null).findMissing(conn);
            assertEquals(3, missing.size(), missing.toString());
            assertTrue(missing.stream().anyMatch(m -> m.contains("alert_rule.created_by") && m.contains("058")));
            assertTrue(missing.stream().anyMatch(m -> m.contains("idx_host_metric_time") && m.contains("057")));
            assertTrue(missing.stream().anyMatch(m -> m.contains("idx_db_instance_owner") && m.contains("059")));
        }
    }

    @Test
    void missingColumnAndTableAreNamedWithScriptNumber() throws Exception {
        try (Connection conn = DriverManager.getConnection(newDbUrl())) {
            createAll(conn);
            try (Statement st = conn.createStatement()) {
                st.execute("ALTER TABLE \"command_audit\" DROP COLUMN \"entry_hash\"");
                st.execute("DROP TABLE \"terminal_recording\"");
            }
            var missing = new SchemaStartupCheck(null).findMissing(conn);
            assertEquals(2, missing.size(), missing.toString());
            assertTrue(missing.stream().anyMatch(m -> m.contains("command_audit.entry_hash") && m.contains("035")));
            assertTrue(missing.stream().anyMatch(m -> m.contains("terminal_recording") && m.contains("033")));
        }
    }

    @Test
    void h2InMemoryDatabaseIsSkippedEvenWhenTablesAreMissing() {
        var ds = new JdbcDataSource();
        ds.setURL(newDbUrl());
        assertDoesNotThrow(() -> new SchemaStartupCheck(ds).check());
    }

    @org.junit.jupiter.api.Test void detectIncompleteUpgradeAndMissingAuditUniqueness() throws Exception {
        try (var conn = java.sql.DriverManager.getConnection(newDbUrl())) {
            createAll(conn);
            var tables = List.of("distributed_task_lease","audit_chain_head","kube_cluster","kube_scale",
                "kube_case_record","kube_evidence","kube_workload","website_template");
            try (var st = conn.createStatement()) {
                for (String table : tables) st.execute("DROP TABLE \"" + table + "\"");
                st.execute("DROP INDEX \"uq_work_audit\"");
            }
            var missing = new SchemaStartupCheck(null).findMissing(conn);
            assertEquals(9, missing.size(), missing.toString());
            for (String table : tables) assertTrue(missing.stream().anyMatch(m -> m.contains(table)));
            assertTrue(missing.stream().anyMatch(m -> m.contains("uq_work_audit")));
        }
    }

}
