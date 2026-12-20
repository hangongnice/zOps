package com.aiops.monitor;

import com.aiops.host.HostService;
import com.aiops.metric.HostMetric;
import com.aiops.repo.MetricRepositories.HostMetricRepo;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MonitorAggregationTest {
    private static final Instant END = Instant.parse("2026-01-01T00:00:00Z");

    @Test
    void equalWeightPerHostPreservesMissingValuesAndWindowBoundaries() {
        var factory = new LocalContainerEntityManagerFactoryBean();
        factory.setDataSource(new DriverManagerDataSource(
            "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", ""));
        factory.setManagedTypes(PersistenceManagedTypes.of(HostMetric.class.getName()));
        factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create-drop",
            "hibernate.jdbc.time_zone", "Asia/Shanghai"));
        factory.afterPropertiesSet();
        try {
            var emf = factory.getObject();
            var manager = new JpaTransactionManager(emf);
            var repo = new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(emf))
                .getRepository(HostMetricRepo.class);
            new TransactionTemplate(manager).executeWithoutResult(status -> repo.saveAll(List.of(
                sample(1L, 3600, 80.0, null), // 1 小时以前的边界不包含在内
                sample(1L, 3599, 0.0, 0.0),
                sample(1L, 60, 10.0, null),
                sample(1L, 59, 0.0, null),
                sample(1L, 10, 40.0, 20.0),
                sample(2L, 0, 100.0, 80.0),
                sample(2L, -1, 5.0, 5.0),
                sample(3L, 1, 5.0, 5.0))));
            var hosts = mock(HostService.class);
            when(hosts.listVisibleIds("reader")).thenReturn(List.of(2L, 1L));
            var service = new MonitorService(hosts, repo, null, null, null, Clock.fixed(END, ZoneOffset.UTC));
            service.setTransactionManager(manager);

            var trend = service.trend("reader", 1);
            assertEquals(60, trend.points().size());
            assertEquals(END, trend.end());
            assertEquals(0.0, trend.points().getFirst().cpu());
            assertEquals(0, trend.points().get(1).hosts());
            assertNull(trend.points().get(1).cpu());
            assertEquals(10.0, trend.points().get(58).cpu());
            var last = trend.points().getLast();
            assertEquals(2, last.hosts());
            assertEquals(60.0, last.cpu()); // ((0 + 40) / 2 + 100) / 2
            assertEquals(50.0, last.mem());
            assertNull(last.disk());
        } finally {
            factory.destroy();
        }
    }

    private static HostMetric sample(long host, long age, Double cpu, Double mem) {
        HostMetric metric = new HostMetric();
        metric.setHostId(host);
        metric.setCollectedAt(END.minusSeconds(age));
        metric.setCpuPct(cpu);
        metric.setMemPct(mem);
        return metric;
    }
}
