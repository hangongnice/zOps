package qa.initialsetup;

import com.aiops.auth.RegistrationInvitationService;
import com.aiops.config.ExecutionActivity;
import com.aiops.config.PlatformAccountService;
import com.aiops.config.SysConfig;
import com.aiops.config.SystemConfigService;
import com.aiops.common.BizException;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

@SpringBootTest(classes = PlatformAccountInitialTransactionTest.App.class,
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.config.location=optional:file:./no-such-initial-transaction-test-config/",
        "spring.datasource.url=jdbc:h2:mem:initial_transaction_isolated;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.sql.init.mode=never"
    })
class PlatformAccountInitialTransactionTest {
    interface TestUsers extends UserRepositories.UserRepo {}
    interface TestSettings extends NoticeRepositories.SysConfigRepo {}

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackageClasses = {SysUser.class, SysConfig.class})
    @EnableJpaRepositories(basePackageClasses = PlatformAccountInitialTransactionTest.class,
        considerNestedRepositories = true,
        includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
            classes = {TestUsers.class, TestSettings.class}))
    static class App {
        @Bean AtomicBoolean failAfterCompletionMarker() { return new AtomicBoolean(); }

        @Bean SystemConfigService systemConfigService(TestSettings settings, TestUsers users,
                                                       AtomicBoolean failAfterCompletionMarker) {
            return new SystemConfigService(settings, users) {
                @Override public void set(String key, String value) {
                    super.set(key, value);
                    if (PlatformAccountService.INITIAL_SETUP_COMPLETED.equals(key)
                        && failAfterCompletionMarker.get()) {
                        throw new IllegalStateException("synthetic transaction failure");
                    }
                }
            };
        }

        @Bean ExecutionActivity executionActivity() { return new ExecutionActivity(); }
        @Bean RegistrationInvitationService invitations() { return mock(RegistrationInvitationService.class); }
        @Bean PlatformAccountService accounts(TestUsers users, TestSettings settings,
                                              SystemConfigService config, PlatformTransactionManager tx,
                                              ExecutionActivity activity, ApplicationEventPublisher events) {
            return new PlatformAccountService(users, settings, config, tx, activity, events);
        }
    }

    @Autowired PlatformAccountService accounts;
    @Autowired TestUsers users;
    @Autowired TestSettings settings;
    @Autowired AtomicBoolean failAfterCompletionMarker;
    @Autowired PlatformTransactionManager transactionManager;

    private static String syntheticProof() { return "x".repeat(32); }

    @BeforeEach void reset() {
        failAfterCompletionMarker.set(false);
        ReflectionTestUtils.setField(accounts, "initialSetupToken", syntheticProof());
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            users.deleteAll();
            settings.deleteAll();
            SysConfig slot = new SysConfig();
            slot.setKey(PlatformAccountService.OWNER_KEY);
            slot.setValue("");
            slot.setUpdatedAt(java.time.Instant.now());
            settings.saveAndFlush(slot);
        });
    }

    private static SysUser newUser(String name) {
        SysUser user = new SysUser();
        user.setUsername(name);
        user.setPassword("synthetic-hash");
        return user;
    }

    @Test void initialProofRequiresValidDeploymentConfiguration() {
        ReflectionTestUtils.setField(accounts, "initialSetupToken", "x".repeat(31));
        assertEquals(503, assertThrows(BizException.class,
            () -> accounts.verifyInitialToken(syntheticProof())).getCode());

        ReflectionTestUtils.setField(accounts, "initialSetupToken", syntheticProof());
        assertDoesNotThrow(() -> accounts.verifyInitialToken(syntheticProof()));
        assertEquals(403, assertThrows(BizException.class,
            () -> accounts.verifyInitialToken(null)).getCode());
        assertEquals(403, assertThrows(BizException.class,
            () -> accounts.verifyInitialToken("y".repeat(32))).getCode());
    }

    @Test void personalInitializationCommitsAccountAndManagerTogether() {
        SysUser saved = accounts.createInitialAccount(newUser("personal_test"), "personal", syntheticProof());
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertEquals(SysUser.ROLE_USER, users.findById(saved.getId()).orElseThrow().getRole());
            assertEquals(Long.toString(saved.getId()), settings.findById(
                PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY).orElseThrow().getValue());
            assertEquals("true", settings.findById(PlatformAccountService.INITIAL_SETUP_COMPLETED)
                .orElseThrow().getValue());
            assertEquals("personal", settings.findById(SystemConfigService.KEY_DEPLOYMENT_MODE)
                .orElseThrow().getValue());
        });
    }

    @Test void teamInitializationCommitsAdminWithoutPersonalManager() {
        SysUser saved = accounts.createInitialAccount(newUser("team_test"), "enterprise", syntheticProof());
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertEquals(SysUser.ROLE_ADMIN, users.findById(saved.getId()).orElseThrow().getRole());
            assertTrue(settings.findById(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY).isEmpty());
            assertEquals("true", settings.findById(PlatformAccountService.INITIAL_SETUP_COMPLETED)
                .orElseThrow().getValue());
            assertEquals("enterprise", settings.findById(SystemConfigService.KEY_DEPLOYMENT_MODE)
                .orElseThrow().getValue());
        });
    }

    @Test void failureAfterWritesRollsBackAccountCompletionAndManager() {
        failAfterCompletionMarker.set(true);
        assertThrows(IllegalStateException.class,
            () -> accounts.createInitialAccount(newUser("rollback_test"), "personal", syntheticProof()));
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            assertEquals(0, users.count());
            assertTrue(settings.findById(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY).isEmpty());
            assertTrue(settings.findById(PlatformAccountService.INITIAL_SETUP_COMPLETED).isEmpty());
            assertTrue(settings.findById(SystemConfigService.KEY_DEPLOYMENT_MODE).isEmpty());
        });
    }
}
