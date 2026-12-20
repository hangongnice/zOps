package com.aiops.agent;

import com.aiops.common.BizException;
import com.aiops.config.AppProperties;
import com.aiops.host.HostService;
import com.aiops.llm.LlmConfigService;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.AuditRepositories;
import com.aiops.audit.CommandAudit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 仅显式开启、且连接隔离 13317 实例时运行；只创建和删除本测试的合成会话。 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@EnabledIfSystemProperty(named = "opsmind.mysql.isolated", matches = "true")
@TestPropertySource(properties = {
    "spring.datasource.url=jdbc:mysql://127.0.0.1:13317/aiops?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai",
    "spring.datasource.username=root", "spring.datasource.password=",
    "spring.datasource.driver-class-name=com.mysql.cj.jdbc.Driver",
    "spring.jpa.hibernate.ddl-auto=none", "spring.sql.init.mode=never"
})
@Import({AgentSessionService.class, AgentSessionIsolatedMysqlTest.Config.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AgentSessionIsolatedMysqlTest {
    @TestConfiguration static class Config {
        @Bean ObjectMapper mapper() { return JsonMapper.builder().build(); }
        @Bean AppProperties appProperties() { return new AppProperties(); }
    }
    @MockitoBean HostService hosts;
    @MockitoBean LlmConfigService llm;
    @Autowired AgentSessionService sessions;
    @Autowired SessionRepositories.SessionRepo repo;
    @Autowired SessionRepositories.MessageRepo messages;
    @Autowired JdbcTemplate jdbc;
    @Autowired AuditRepositories.AuditRepo audit;
    Long sessionId;

    @BeforeEach void checkIsolatedDatabase() {
        assertEquals(13317, jdbc.queryForObject("select @@port", Integer.class));
        String actual = jdbc.queryForObject("select @@datadir", String.class);
        Path expected = Path.of(System.getenv("TEMP"), "opsmind-isolated-mysql-20261117", "data").toAbsolutePath().normalize();
        assertEquals(expected.toString().toLowerCase(), Path.of(actual).toAbsolutePath().normalize().toString().toLowerCase());
        assertEquals("aiops", jdbc.queryForObject("select database()", String.class));
    }
    @AfterEach void cleanOwnSession() { if (sessionId != null) sessions.delete(sessionId); }

    @Test void concurrentLegacyMigrationAndRetryUseRealMysqlTransactions() throws Exception {
        AgentSession s = sessions.create("isolated-test", null, "虚构测试"); sessionId = s.getId();
        s.setMessageFormat(0); s.setTranscript("[{\"role\":\"user\",\"content\":\"旧记录\"}]"); repo.saveAndFlush(s);
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var a = executor.submit(() -> { start.await(); sessions.appendMessage(sessionId, new AgentLoop.Msg("user", "甲")); return null; });
            var b = executor.submit(() -> { start.await(); sessions.appendMessage(sessionId, new AgentLoop.Msg("user", "乙")); return null; });
            start.countDown(); a.get(20, TimeUnit.SECONDS); b.get(20, TimeUnit.SECONDS);
        } finally { executor.shutdownNow(); }
        assertEquals(List.of(0L, 1L, 2L), messages.findBySessionIdOrderBySeqAsc(sessionId).stream().map(AgentMessage::getSeq).toList());
        assertEquals(3, repo.findById(sessionId).orElseThrow().getNextMessageSeq());
        assertEquals(3, sessions.viewMessages(sessionId).size());
    }

    @Test void corruptLegacyRollsBackPartialRowsOnMysql() {
        AgentSession s = sessions.create("isolated-test", null, "虚构测试"); sessionId = s.getId();
        String legacy = "[{\"role\":\"user\",\"content\":\"保留\"},123]";
        s.setMessageFormat(0); s.setTranscript(legacy); repo.saveAndFlush(s);
        assertThrows(BizException.class, () -> sessions.appendMessage(sessionId, new AgentLoop.Msg("user", "新消息")));
        assertTrue(messages.findBySessionIdOrderBySeqAsc(sessionId).isEmpty());
        assertEquals(legacy, repo.findById(sessionId).orElseThrow().getTranscript());
        assertEquals(0, repo.findById(sessionId).orElseThrow().getMessageFormat());
    }

    @Test void fileVersionAuditLookupUsesExactVersionIdOnMysql() {
        String id = java.util.UUID.randomUUID().toString();
        String command = "[文件版本] 创建文件版本 " + id;
        assertFalse(audit.existsBySourceAndCommand("FILE_VERSION", command));
        CommandAudit row = new CommandAudit();
        row.setOperator("isolated-test"); row.setSource("FILE_VERSION"); row.setCommand(command);
        row = audit.saveAndFlush(row);
        try {
            assertTrue(audit.existsBySourceAndCommand("FILE_VERSION", command));
            assertFalse(audit.existsBySourceAndCommand("FILE_VERSION", command + "x"));
        } finally { audit.deleteById(row.getId()); }
    }
}
