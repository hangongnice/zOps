package com.aiops.managed.website;

import com.aiops.host.Host;
import com.aiops.managed.ManagedExecutor;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringJUnitConfig(WebsiteTransactionBoundaryTest.Config.class)
class WebsiteTransactionBoundaryTest {
    private static final String PROBE = String.join("\n",
        "@@NGINX_BIN", "/usr/sbin/nginx", "@@NGINX_VER", "nginx/1.24", "@@NGINX_CTR", "",
        "@@NGINX_CTR_RUN", "", "@@NGINX_CTR_VER", "", "@@NGINX_CTR_MOUNTS", "",
        "@@NGINX_ACTIVE", "active", "@@CONF_DIR", "yes", "@@FILES", "@@WEBSITE_PROBE_COMPLETE", "");

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement
    static class Config {
        @Bean(destroyMethod = "close") HikariDataSource source() {
            HikariDataSource source = new HikariDataSource();
            source.setJdbcUrl("jdbc:h2:mem:website_boundary;DB_CLOSE_DELAY=-1");
            source.setMaximumPoolSize(2);
            source.setMinimumIdle(0);
            return source;
        }
        @Bean PlatformTransactionManager manager(HikariDataSource source) { return new DataSourceTransactionManager(source); }
        @Bean JdbcTemplate jdbc(HikariDataSource source) { return new JdbcTemplate(source); }
        @Bean ManagedExecutor executor() { return mock(ManagedExecutor.class); }
        @Bean WebsiteRepo websiteRepo() { return mock(WebsiteRepo.class); }
        @Bean WebsiteService service(ManagedExecutor executor, WebsiteRepo repo) { return new WebsiteService(executor, repo); }
    }

    @Autowired WebsiteService service;
    @Autowired ManagedExecutor exec;
    @Autowired WebsiteRepo repo;
    @Autowired HikariDataSource source;
    @Autowired JdbcTemplate jdbc;
    private final List<Boolean> transactions = new ArrayList<>();
    private final List<Integer> activeConnections = new ArrayList<>();

    @BeforeEach
    void setup() {
        reset(exec, repo);
        Host host = new Host(); host.setId(7L); host.setName("fixture");
        when(exec.require(anyLong(), anyString())).thenAnswer(call -> {
            jdbc.queryForObject("select 1", Integer.class);
            return host;
        });
        when(exec.read(any(), anyString(), anyString(), anyString(), anyString())).thenAnswer(call -> {
            capture(); return PROBE;
        });
        when(exec.write(anyLong(), anyString(), anyString(), anyString(), anyString(), anyInt())).thenAnswer(call -> {
            capture(); return "@@OK";
        });
        when(repo.findByHostIdAndName(7L, "shop")).thenReturn(Optional.empty());
    }

    private void capture() {
        transactions.add(TransactionSynchronizationManager.isActualTransactionActive());
        activeConnections.add(source.getHikariPoolMXBean().getActiveConnections());
    }

    @Test
    void remoteCallsDoNotHoldDatabaseTransactionOrConnection() {
        service.create(7L, "alice", new WebsiteModels.Form("shop", "shop.example.com", "static", "/var/www/shop", "", 80));
        assertTrue(transactions.size() >= 3);
        assertTrue(activeConnections.stream().allMatch(n -> n == 0), "远程调用期间连接应已归还连接池：" + activeConnections);
        assertTrue(transactions.stream().noneMatch(Boolean::booleanValue), "远程调用期间不能持有数据库事务");
    }
}
