package com.aiops.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationInitializer;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.boot.flyway.autoconfigure.FlywayProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySourcesPropertyResolver;
import org.springframework.core.io.ClassPathResource;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class FlywayMigrationConfigTest {

    private static final String LOCATION = "classpath:db/migration";
    private static final String BASELINE = "V117__baseline_full_schema.sql";
    private static final String COORDINATION = "V118__distributed_coordination.sql";
    private static final String OUTCOME_REPAIR = "V119__restore_legacy_task_outcomes.sql";
    private static final String KUBE = "V120__kube_management.sql";
    private static final String INSTALL = "V121__k3s_install.sql";
    private static final String WORKLOAD = "V122__kube_workload.sql";
    private static final String WEBSITE_TEMPLATE = "V123__website_template.sql";
    private static final String ISO = "V127__vm_iso_host_path.sql";
    private static final String NETWORK = "V126__k3s_network.sql";
    private static final String TEAM_WORK = "V125__team_work.sql";
    private static final String HOST_SSH_AUTH = "V124__host_ssh_auth.sql";

    @Test
    void baselineContainsFullSchemaAndSeedsWithoutDatabaseSelection() throws Exception {
        ClassPathResource resource = new ClassPathResource("db/migration/" + BASELINE);
        assertThat(resource.exists()).isTrue();
        String sql = resource.getContentAsString(StandardCharsets.UTF_8);
        assertThat(Pattern.compile("(?im)^\\s*CREATE\\s+TABLE\\b").matcher(sql).results().count())
            .isEqualTo(81);
        for (String table : List.of("sys_config", "alert_rule")) {
            assertThat(sql).containsPattern("(?im)^\\s*INSERT\\s+INTO\\s+`?" + table + "`?\\s");
        }
        assertThat(sql).doesNotContainPattern("(?im)^\\s*(?:/\\*!\\d*\\s*)?(?:CREATE\\s+DATABASE\\b|USE\\s+)");
    }

    @Test
    void yamlBindsProductionDefaultsAndDisablesTestAutoConfiguration() throws Exception {
        MutablePropertySources sources = new MutablePropertySources();
        var loader = new YamlPropertySourceLoader();
        loader.load("main", new ClassPathResource("application.yaml")).forEach(sources::addLast);
        var binder = new Binder(ConfigurationPropertySources.from(sources),
            new PropertySourcesPlaceholdersResolver(sources));
        FlywayProperties main = binder.bind("spring.flyway", FlywayProperties.class).get();
        assertThat(main.isEnabled()).isTrue();
        assertThat(main.isBaselineOnMigrate()).isTrue();
        assertThat(main.getBaselineVersion()).isEqualTo("117");
        assertThat(main.getLocations()).containsExactly(LOCATION);

        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:flyway_config_" + UUID.randomUUID());
        var runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(FlywayAutoConfiguration.class))
            .withBean(DataSource.class, () -> dataSource)
            // This checks Boot wiring without executing MySQL DDL against H2.
            .withBean(FlywayMigrationStrategy.class, () -> flyway -> { });
        runner.withPropertyValues(flywayProperties(sources)).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(Flyway.class)
                .hasSingleBean(FlywayMigrationInitializer.class);
            assertThat(context.getBean(Flyway.class).getConfiguration().getBaselineVersion().toString())
                .isEqualTo("117");
        });

        loader.load("test", new ClassPathResource("application-test.yaml")).forEach(sources::addFirst);
        FlywayProperties test = binder.bind("spring.flyway", FlywayProperties.class).get();
        assertThat(test.isEnabled()).isFalse();
        var resolver = new PropertySourcesPropertyResolver(sources);
        assertThat(resolver.getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("create-drop");
        runner.withPropertyValues(flywayProperties(sources)).run(context ->
            assertThat(context).hasNotFailed().doesNotHaveBean(Flyway.class)
                .doesNotHaveBean(FlywayMigrationInitializer.class));
    }

    private static String[] flywayProperties(MutablePropertySources sources) {
        var resolver = new PropertySourcesPropertyResolver(sources);
        return List.of("enabled", "baseline-on-migrate", "baseline-version", "locations").stream()
            .map(key -> "spring.flyway." + key + "=" + resolver.getProperty("spring.flyway." + key))
            .toArray(String[]::new);
    }

    @Test
    void flywayDiscoversBaselineAndCoordinationMigrations() {
        Flyway flyway = Flyway.configure().locations(LOCATION).validateMigrationNaming(true)
            .dataSource("jdbc:h2:mem:flyway_discovery_" + UUID.randomUUID(), "sa", "").load();
        MigrationInfo[] migrations = flyway.info().all();
        assertThat(migrations).hasSize(12);
        assertThat(migrations[0].getVersion().toString()).isEqualTo("117");
        assertThat(migrations[0].getScript()).isEqualTo(BASELINE);
        assertThat(migrations[0].getState()).isEqualTo(MigrationState.PENDING);
        assertThat(migrations[0].getChecksum()).isNotNull();
        assertThat(migrations[1].getVersion().toString()).isEqualTo("118");
        assertThat(migrations[1].getScript()).isEqualTo(COORDINATION);
        assertThat(migrations[1].getState()).isEqualTo(MigrationState.PENDING);
        assertThat(migrations[2].getScript()).isEqualTo(OUTCOME_REPAIR);
        assertThat(migrations[3].getScript()).isEqualTo(KUBE);
        assertThat(migrations[4].getScript()).isEqualTo(INSTALL);
        assertThat(migrations[5].getScript()).isEqualTo(WORKLOAD);
        assertThat(migrations[6].getScript()).isEqualTo(WEBSITE_TEMPLATE);
        assertThat(migrations[7].getScript()).isEqualTo(HOST_SSH_AUTH);
        assertThat(migrations[8].getScript()).isEqualTo(TEAM_WORK);
        assertThat(migrations[9].getScript()).isEqualTo(NETWORK);
        assertThat(migrations[10].getScript()).isEqualTo(ISO);
    }

    @Test
    void coordinationMigrationMatchesHistoricalScriptAndManifest() throws Exception {
        Path sql = Path.of("..", "sql");
        assertThat(new ClassPathResource("db/migration/" + OUTCOME_REPAIR).getContentAsByteArray())
            .isEqualTo(Files.readAllBytes(sql.resolve("117_task_run_outcomes.sql")));
        byte[] historical = Files.readAllBytes(sql.resolve("118_distributed_coordination.sql"));
        byte[] flyway = new ClassPathResource("db/migration/" + COORDINATION).getContentAsByteArray();
        assertThat(flyway).isEqualTo(historical);
        assertThat(new String(historical, StandardCharsets.UTF_8)).endsWith("\n").doesNotContain("\r")
            .doesNotContainPattern("(?im)^\\s*(?:CREATE\\s+DATABASE\\b|USE\\s+)");
        String manifest = Files.readString(sql.resolve("migrations.list"));
        assertThat(manifest).doesNotContain("\r").endsWith("128_team_inbox.sql\n");
        for (String name : List.of(KUBE, INSTALL, WORKLOAD, WEBSITE_TEMPLATE, HOST_SSH_AUTH, TEAM_WORK, NETWORK, ISO, "V128__team_inbox.sql")) {
            assertThat(new ClassPathResource("db/migration/" + name).getContentAsByteArray())
                .isEqualTo(Files.readAllBytes(sql.resolve(name.substring(1).replace("__", "_"))));
        }
        try (var files = Files.list(sql)) {
            assertThat(manifest.lines().toList()).containsExactlyElementsOf(files.map(p -> p.getFileName().toString())
                .filter(name -> name.endsWith(".sql")).sorted().toList());
        }
    }

    /** Requires an explicitly supplied, empty, disposable MySQL 8 schema; never reads application credentials. */
    @Test
    @EnabledIfSystemProperty(named = "opsmind.flyway.mysql", matches = "true")
    void mysqlMigratesEmptyAndExisting117SchemasIdempotently(@TempDir Path migrations) throws Exception {
        String url = System.getProperty("opsmind.flyway.mysql.url");
        assertThat(url).as("-Dopsmind.flyway.mysql.url must select an empty test schema")
            .isNotNull().startsWith("jdbc:mysql:");
        String user = System.getProperty("opsmind.flyway.mysql.user", "root");
        String password = System.getProperty("opsmind.flyway.mysql.password", "");
        try (Connection connection = DriverManager.getConnection(url, user, password)) {
            assertThat(connection.getMetaData().getDatabaseProductName()).isEqualTo("MySQL");
            assertThat(connection.getMetaData().getDatabaseMajorVersion()).isEqualTo(8);
            assertThat(connection.getCatalog()).isNotBlank();
            assertThat(tables(connection)).as("Refuse to modify a nonempty schema").isEmpty();
            // Cleanup is permitted only after confirming this test owns every table in an empty schema.
            try {
                Flyway fresh = Flyway.configure().dataSource(url, user, password).locations(LOCATION)
                    .baselineOnMigrate(true).baselineVersion("117").load();
                var v125 = Flyway.configure().dataSource(url, user, password).locations(LOCATION).target("125").load();
                assertThat(v125.migrate().migrationsExecuted).isEqualTo(9);
                try (var stmt = connection.createStatement()) {
                    stmt.execute("INSERT INTO k3s_install_job(id,owner_id,edition,name,controller_id,allow_server_workloads,version,plan_hash,agent_secret,cancelled,created_at) VALUES('legacy',1,'personal','old',7,1,'v1','saved','fixture',0,NOW())");
                    stmt.execute("INSERT INTO k3s_install_node(job_id,host_id,claimed_host_id,node_name,address,fingerprint,state,message,attempts,changed_at) VALUES('legacy',7,7,'node-a','10.0.1.7','pinned','READY','ok',1,NOW())");
                }
                var beforeIso = Flyway.configure().dataSource(url, user, password).locations(LOCATION).target("126").load();
                assertThat(beforeIso.migrate().migrationsExecuted).isEqualTo(1);
                try (var stmt = connection.createStatement()) {
                    stmt.execute("INSERT INTO vm_iso(host_id,name,path) VALUES (7,'demo','/srv/shared.iso')");
                }
                assertThat(fresh.migrate().migrationsExecuted).isEqualTo(2);
                try (var stmt = connection.createStatement()) {
                    stmt.execute("INSERT INTO vm_iso(host_id,name,path) VALUES (8,'demo','/srv/shared.iso')");
                    org.junit.jupiter.api.Assertions.assertThrows(java.sql.SQLIntegrityConstraintViolationException.class,
                            () -> stmt.execute("INSERT INTO vm_iso(host_id,name,path) VALUES (7,'copy','/srv/shared.iso')"));
                    try (var rs = stmt.executeQuery("SELECT COUNT(DISTINCT host_id) FROM vm_iso WHERE path='/srv/shared.iso'")) {
                        assertThat(rs.next()).isTrue();
                        assertThat(rs.getInt(1)).isEqualTo(2);
                    }
                    stmt.execute("DELETE FROM vm_iso WHERE path='/srv/shared.iso'");
                }
                try (var stmt = connection.createStatement();
                     var row = stmt.executeQuery("SELECT plan_hash,network_version,address,external_address FROM k3s_install_job j JOIN k3s_install_node n ON j.id=n.job_id WHERE j.id='legacy'")) {
                    assertThat(row.next()).isTrue();
                    assertThat(row.getString(1)).isEqualTo("saved");
                    assertThat(row.getObject(2)).isNull();
                    assertThat(row.getString(3)).isEqualTo("10.0.1.7");
                    assertThat(row.getObject(4)).isNull();
                }
                assertThat(tables(connection)).hasSize(97).contains("team_announcement", "team_announcement_recipient").contains("team_work_change", "team_work_event", "team_knowledge_proposal", "website_template", "flyway_schema_history", "kube_workload", "kube_cluster",
                    "kube_scale", "kube_case_record", "kube_evidence", "k3s_install_job", "k3s_install_node");
                assertHistory(connection, "117", "SQL");
                assertHistory(connection, "118", "SQL");
                assertSeeds(connection);
                assertCoordinationTables(connection);
                assertThat(fresh.migrate().migrationsExecuted).isZero();
                var check = new SchemaStartupCheck(null);
                assertThat(check.findMissing(connection)).isEmpty();
                try (var statement = connection.createStatement()) {
                    statement.execute("ALTER TABLE team_work_event DROP INDEX uq_work_audit");
                    statement.execute("RENAME TABLE website_template TO website_template_hold");
                    assertThat(check.findMissing(connection)).anyMatch(s -> s.contains("uq_work_audit"))
                        .anyMatch(s -> s.contains("website_template"));
                    statement.execute("RENAME TABLE website_template_hold TO website_template");
                    statement.execute("ALTER TABLE team_work_event ADD UNIQUE INDEX uq_work_audit(audit_id)");
                }
                assertThat(check.findMissing(connection)).isEmpty();

                // Simulate an existing manually provisioned V117 schema, including its seed data.
                try (var statement = connection.createStatement()) {
                    statement.execute("DROP TABLE flyway_schema_history");
                    statement.execute("DROP TABLE team_announcement,team_announcement_recipient");
                    statement.execute("ALTER TABLE notification DROP COLUMN event_code, DROP COLUMN ref_type, DROP COLUMN ref_id, DROP COLUMN actor_user_id");
                    statement.execute("ALTER TABLE vm_iso DROP INDEX uk_vm_iso_host_path, ADD UNIQUE KEY uk_vm_iso_path(path(700))");
                    statement.execute("DROP TABLE audit_chain_head, distributed_task_lease");
                    statement.execute("DROP TABLE kube_evidence, kube_case_record, kube_scale, kube_cluster");
                    statement.execute("DROP TABLE k3s_install_node, k3s_install_job");
                    statement.execute("DROP TABLE kube_workload");
                    statement.execute("DROP TABLE website_template");
                    statement.execute("DROP TABLE team_knowledge_proposal, team_work_event, team_work_change");
                    statement.execute("ALTER TABLE host DROP COLUMN auth_type, DROP COLUMN private_key_enc, DROP COLUMN passphrase_enc, DROP COLUMN ssh_verified_at, DROP COLUMN ssh_verified_config");
                    statement.execute("INSERT INTO host(name,host,port,username,password_enc,created_at,updated_at) VALUES ('migration-fixture','10.9.8.7',22,'fixture','legacy-encrypted-password',NOW(),NOW())");
                    String manualAuth = Files.readString(Path.of("..", "sql", "124_host_ssh_auth.sql"));
                    for (int pass = 0; pass < 2; pass++) {
                        for (String sql : manualAuth.split(";")) {
                            if (!sql.isBlank()) statement.execute(sql);
                        }
                    }
                    try (var host = statement.executeQuery("SELECT auth_type,password_enc,ssh_verified_at FROM host WHERE username='fixture'")) {
                        assertThat(host.next()).isTrue();
                        assertThat(host.getString(1)).isEqualTo("PASSWORD");
                        assertThat(host.getString(2)).isEqualTo("legacy-encrypted-password");
                        assertThat(host.getTimestamp(3)).isNull();
                    }
                }
                Files.write(migrations.resolve(BASELINE),
                    new ClassPathResource("db/migration/" + BASELINE).getContentAsByteArray());
                Flyway existing = Flyway.configure().dataSource(url, user, password)
                    .locations("filesystem:" + migrations.toAbsolutePath())
                    .baselineOnMigrate(true).baselineVersion("117").load();
                assertThat(existing.migrate().migrationsExecuted).isZero();
                assertHistory(connection, "117", "BASELINE");
                assertThat(tables(connection)).hasSize(82);
                assertSeeds(connection);

                Flyway upgrade = Flyway.configure().dataSource(url, user, password)
                    .locations(LOCATION)
                    .baselineOnMigrate(true).baselineVersion("117").load();
                // A V116 database adopted at baseline 117 lacks exactly these three objects.
                try (var statement = connection.createStatement()) {
                    statement.execute("DROP TABLE schedule_run");
                    statement.execute("ALTER TABLE scheduled_task DROP COLUMN active_run_id");
                    statement.execute("ALTER TABLE batch_host_result DROP COLUMN run_state");
                }
                assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(11);
                assertThat(check.findMissing(connection)).isEmpty();
                assertThat(upgrade.migrate().migrationsExecuted).isZero();
                assertHistory(connection, "118", "SQL");
                assertCoordinationTables(connection);
                try (var statement = connection.createStatement()) {
                    statement.executeQuery("SELECT id FROM schedule_run LIMIT 0").close();
                    statement.executeQuery("SELECT active_run_id FROM scheduled_task LIMIT 0").close();
                    statement.executeQuery("SELECT run_state FROM batch_host_result LIMIT 0").close();
                }
                assertHistory(connection, "119", "SQL");
                assertHistory(connection, "120", "SQL");
                assertHistory(connection, "121", "SQL");
                assertHistory(connection, "122", "SQL");
                assertHistory(connection, "123", "SQL");
                assertHistory(connection, "124", "SQL");
                assertHistory(connection, "125", "SQL");
                assertHistory(connection, "126", "SQL");
                assertHistory(connection, "127", "SQL");
                assertHistory(connection, "128", "SQL");
                try (var statement = connection.createStatement()) {
                    for (String sql : Files.readString(Path.of("..", "sql", "126_k3s_network.sql")).split(";")) {
                        if (!sql.isBlank()) statement.execute(sql);
                    }
                    statement.executeQuery("SELECT network_version, network_mode, join_endpoint, tls_sans FROM k3s_install_job LIMIT 0").close();
                    statement.executeQuery("SELECT interface_name, external_address, external_source, network_state FROM k3s_install_node LIMIT 0").close();
                }
                assertThat(upgrade.migrate().migrationsExecuted).isZero();
            } finally {
                try (var statement = connection.createStatement()) {
                    statement.execute("SET FOREIGN_KEY_CHECKS=0");
                    try {
                        for (String table : tables(connection)) {
                            statement.execute("DROP TABLE `" + table.replace("`", "``") + "`");
                        }
                    } finally {
                        statement.execute("SET FOREIGN_KEY_CHECKS=1");
                    }
                }
            }
        }
    }

    private static void assertCoordinationTables(Connection connection) throws SQLException {
        assertThat(tables(connection)).contains("distributed_task_lease", "audit_chain_head");
        try (var statement = connection.createStatement();
             var row = statement.executeQuery("SELECT last_audit_id, last_hash FROM audit_chain_head WHERE scope_key = 'global'")) {
            assertThat(row.next()).isTrue();
            assertThat(row.getLong(1)).isZero();
            assertThat(row.getString(2)).isNull();
            assertThat(row.next()).isFalse();
        }
    }

    private static List<String> tables(Connection connection) throws SQLException {
        List<String> names = new ArrayList<>();
        try (var query = connection.prepareStatement(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()")) {
            try (var rows = query.executeQuery()) {
                while (rows.next()) {
                    names.add(rows.getString(1));
                }
            }
        }
        return names;
    }

    private static void assertHistory(Connection connection, String version, String type) throws SQLException {
        try (var query = connection.prepareStatement(
                "SELECT type, success FROM flyway_schema_history WHERE version = ?")) {
            query.setString(1, version);
            try (var rows = query.executeQuery()) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getString(1)).isEqualTo(type);
                assertThat(rows.getBoolean(2)).isTrue();
                assertThat(rows.next()).isFalse();
            }
        }
    }

    private static void assertSeeds(Connection connection) throws SQLException {
        for (String table : List.of("sys_config", "alert_rule")) {
            try (var statement = connection.createStatement();
                 var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getInt(1)).isPositive();
            }
        }
    }
}
