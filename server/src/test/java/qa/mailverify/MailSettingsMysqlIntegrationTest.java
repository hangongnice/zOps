package qa.mailverify;

import com.aiops.common.BizException;
import com.aiops.config.PlatformAccountService;
import com.aiops.config.SysConfig;
import com.aiops.config.SystemConfigService;
import com.aiops.mail.MailController;
import com.aiops.mail.MailOutboxRepo;
import com.aiops.mail.MailSender;
import com.aiops.mail.MailService;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.security.SecurityService;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SharedSettingsPolicy;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@EnabledIfSystemProperty(named = "opsmind.mail.mysql.isolated", matches = "true")
@SpringBootTest(classes = MailSettingsMysqlIntegrationTest.App.class,
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {"spring.sql.init.mode=never", "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.config.location=optional:file:./no-external-config/", "AIOPS_PERSONAL_SETTINGS_MANAGER="})
class MailSettingsMysqlIntegrationTest {
    interface Users extends UserRepositories.UserRepo { }
    interface Settings extends NoticeRepositories.SysConfigRepo { }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = {SysUser.class, SysConfig.class})
    @EnableJpaRepositories(basePackageClasses = MailSettingsMysqlIntegrationTest.class,
        considerNestedRepositories = true,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = {Users.class, Settings.class}))
    static class App {
        @Bean SystemConfigService config(Settings settings, Users users) { return new SystemConfigService(settings, users); }
        @Bean IdentityPolicy identity(SystemConfigService config) { return new IdentityPolicy(config); }
        @Bean SharedSettingsPolicy policy(Users users, Settings settings) {
            return new SharedSettingsPolicy(users, settings, "");
        }
        @Bean SecurityService security() {
            SecurityService security = mock(SecurityService.class);
            when(security.encrypt(anyString())).thenAnswer(call -> "test-cipher:" + call.getArgument(0));
            when(security.decrypt(anyString())).thenAnswer(call -> {
                String value = call.getArgument(0);
                if (!value.startsWith("test-cipher:")) throw new IllegalStateException("invalid test cipher");
                return value.substring("test-cipher:".length());
            });
            return security;
        }
        @Bean MailSender sender() { return mock(MailSender.class); }
        @Bean MailOutboxRepo outbox() { return mock(MailOutboxRepo.class); }
        @Bean MailService mail(SystemConfigService config, SecurityService security, MailSender sender, Users users) {
            return new MailService(config, security, sender, users);
        }
        @Bean MailController controller(SystemConfigService config, MailService mail, SecurityService security, Users users) {
            return new MailController(config, mail, security, users);
        }
    }

    @DynamicPropertySource
    static void isolatedDatabase(DynamicPropertyRegistry properties) throws Exception {
        int port = Integer.parseInt(requiredEnv("OPSMIND_MAIL_TEST_PORT"));
        long pid = Long.parseLong(requiredEnv("OPSMIND_MAIL_TEST_PID"));
        Path temp = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
        Path datadir = Path.of(requiredEnv("OPSMIND_MAIL_TEST_DATA")).toRealPath();
        if (port == 3306 || port < 1024 || !datadir.getParent().getParent().equals(temp)
                || !datadir.getParent().getFileName().toString().startsWith("opsmind-mail-check-")) {
            throw new IllegalStateException("拒绝非隔离数据库目录或端口");
        }
        ProcessHandle process = ProcessHandle.of(pid).filter(ProcessHandle::isAlive).orElseThrow();
        String executable = process.info().command().orElse("").replace('\\', '/').toLowerCase();
        if (!executable.endsWith("/mysqld.exe")) throw new IllegalStateException("数据库进程身份不符");
        Path python = Path.of(requiredEnv("OPSMIND_MAIL_TEST_PYTHON")).toRealPath();
        Path probe = Path.of(requiredEnv("OPSMIND_MAIL_TEST_IDENTITY_PROBE")).toRealPath();
        if (!probe.getFileName().toString().equals("isolated_mysql_identity.py")) {
            throw new IllegalStateException("隔离身份检查程序不符");
        }
        Process check = new ProcessBuilder(python.toString(), "-I", "-B", probe.toString(),
            Integer.toString(port), Long.toString(pid), datadir.toString()).redirectErrorStream(true).start();
        if (!check.waitFor(20, TimeUnit.SECONDS)) {
            check.destroyForcibly();
            throw new IllegalStateException("隔离身份检查超时");
        }
        if (check.exitValue() != 0) throw new IllegalStateException("数据库监听或进程身份不属于隔离实例");
        String password = requiredEnv("OPSMIND_MAIL_TEST_PASSWORD");
        String url = "jdbc:mysql://127.0.0.1:" + port + "/opsmind_mail_test?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC";
        try (var connection = DriverManager.getConnection(url, "ops_test", password);
             var statement = connection.createStatement();
             var result = statement.executeQuery("select @@port, @@datadir, database()")) {
            if (!result.next() || result.getInt(1) != port || !Files.isSameFile(Path.of(result.getString(2)), datadir)
                    || !"opsmind_mail_test".equals(result.getString(3))) {
                throw new IllegalStateException("数据库实际身份不符");
            }
        }
        properties.add("spring.datasource.url", () -> url);
        properties.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
        properties.add("spring.datasource.username", () -> "ops_test");
        properties.add("spring.datasource.password", () -> password);
    }

    private static String requiredEnv(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalStateException("隔离测试环境缺少 " + key);
        return value;
    }

    @Autowired Users users;
    @Autowired Settings settings;
    @Autowired MailController controller;
    @MockitoSpyBean SystemConfigService config;
    private SysUser manager;

    @BeforeEach void prepare() {
        users.deleteAll();
        settings.deleteAll();
        var slot = new SysConfig(); slot.setKey(PlatformAccountService.OWNER_KEY); slot.setValue("");
        slot.setUpdatedAt(Instant.now()); settings.saveAndFlush(slot);
        manager = new SysUser(); manager.setUsername("mail-manager"); manager.setPassword("synthetic");
        manager = users.saveAndFlush(manager);
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        config.set(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY, manager.getId().toString());
    }

    private MockHttpServletRequest request() {
        var req = new MockHttpServletRequest(); req.setAttribute(AuthInterceptor.ATTR_USER, manager); return req;
    }

    @Test void incompleteAndCompleteWritesSerializeWithoutOverwritingTheNewerOne() throws Exception {
        CountDownLatch firstLocked = new CountDownLatch(1), releaseFirst = new CountDownLatch(1);
        doAnswer(call -> {
            if (Thread.currentThread().getName().equals("first-mysql-mail")) {
                firstLocked.countDown();
                assertTrue(releaseFirst.await(15, TimeUnit.SECONDS));
            }
            return call.callRealMethod();
        }).when(config).setAll(anyMap());
        var firstBody = new MailController.AdminConfigRequest(); firstBody.setEnabled(true);
        var secondBody = new MailController.AdminConfigRequest(); secondBody.setEnabled(true);
        secondBody.setSmtpHost("smtp.example.test"); secondBody.setFromAddress("ops@example.test");
        secondBody.setSecret("synthetic");
        try (var firstPool = Executors.newSingleThreadExecutor(r -> new Thread(r, "first-mysql-mail"));
             var secondPool = Executors.newSingleThreadExecutor(r -> new Thread(r, "second-mysql-mail"))) {
            var first = firstPool.submit(() -> {
                try { controller.saveAdminConfig(firstBody, request()); return 200; }
                catch (BizException e) { return e.getCode(); }
            });
            assertTrue(firstLocked.await(10, TimeUnit.SECONDS));
            var second = secondPool.submit(() -> {
                try { controller.saveAdminConfig(secondBody, request()); return 200; }
                catch (BizException e) { return e.getCode(); }
            });
            try {
                assertThrows(TimeoutException.class, () -> second.get(800, TimeUnit.MILLISECONDS),
                    "后一个写入应等待前一个共享事务释放锁");
            } finally { releaseFirst.countDown(); }
            assertEquals(400, first.get(10, TimeUnit.SECONDS));
            assertEquals(200, second.get(10, TimeUnit.SECONDS));
            assertEquals("true", settings.findById(SystemConfigService.KEY_MAIL_ENABLED).orElseThrow().getValue());
            assertEquals("smtp.example.test", settings.findById(SystemConfigService.KEY_MAIL_SMTP_HOST).orElseThrow().getValue());
        } finally { releaseFirst.countDown(); }
    }
}
