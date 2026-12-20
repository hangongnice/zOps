package com.aiops.metric;

import com.aiops.host.Host;
import com.aiops.repo.MetricRepositories;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import java.io.ByteArrayOutputStream;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** Explicit opt-in; the URL is fixed to the separately verified temporary MySQL instance. */
@EnabledIfSystemProperty(named = "opsmind.metrics.mysql", matches = "true")
@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:mysql://127.0.0.1:13317/aiops?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC",
    "spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
    "spring.datasource.username=root", "spring.datasource.password=",
    "spring.jpa.hibernate.ddl-auto=none", "spring.sql.init.mode=never"})
@ActiveProfiles("test")
class MetricHistoryIsolatedMysqlTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired MetricRepositories.HostMetricRepo repo;
    @Autowired MetricHistoryService service;
    private static final long HOST_ID = 1999999917L;

    @Test @Transactional void stableCursorAndBatchedDeleteOnRealMysql() throws Exception {
        assertEquals(13317, jdbc.queryForObject("select @@port", Integer.class));
        String dataDir = jdbc.queryForObject("select @@datadir", String.class).replace('\\', '/');
        assertTrue(dataDir.contains("opsmind-isolated-mysql-20261117/data"), dataDir);
        assertEquals(0, jdbc.queryForObject("select count(*) from host_metric where host_id=?", Integer.class, HOST_ID));
        Instant start = Instant.parse("2026-01-01T00:00:00Z");
        var args = new java.util.ArrayList<Object[]>();
        for (int i = 0; i < 1005; i++) {
            Instant t = start.plusSeconds((i == 1000 ? 999 : i) * 10L);
            args.add(new Object[]{HOST_ID, Timestamp.from(t), (long)i * 1000, (long)i * 2000});
        }
        jdbc.batchUpdate("insert into host_metric(host_id,collected_at,net_rx_bytes,net_tx_bytes) values (?,?,?,?)", args);
        Host host = new Host(); host.setId(HOST_ID); host.setName("synthetic");
        var query = service.normalize(start, start.plusSeconds(11000), 2000, null, null);
        var snapshot = service.prepareExport(host, query);
        assertEquals(1005, snapshot.count());
        var series = service.series(host, query);
        assertEquals(1005, series.points().size());
        assertNull(series.points().get(1000).rxRate());
        assertEquals(50.0, series.points().get(1001).rxRate());
        jdbc.update("insert into host_metric(host_id,collected_at,net_rx_bytes,net_tx_bytes) values (?,?,?,?)",
            HOST_ID, Timestamp.from(start.plusSeconds(50)), 1, 2);
        var out = new ByteArrayOutputStream();
        service.writePaged(host, query, service.normalizeMetrics(List.of("network"), null, null),
            MetricHistoryService.Format.JSON, snapshot, out);
        var json = new tools.jackson.databind.ObjectMapper().readTree(out.toString(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(1005, json.path("points").size());
        assertEquals(1000, repo.deleteByHostIdOlderThanBatch(HOST_ID, start.plusSeconds(11000)));
        assertEquals(6, jdbc.queryForObject("select count(*) from host_metric where host_id=?", Integer.class, HOST_ID));
    }
}
