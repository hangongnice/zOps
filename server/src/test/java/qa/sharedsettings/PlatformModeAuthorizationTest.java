package qa.sharedsettings;

import com.aiops.auth.RegistrationInvitationService;
import com.aiops.common.BizException;
import com.aiops.config.*;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.user.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.transaction.TransactionDefinition;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

@SpringBootTest(classes=PlatformModeAuthorizationTest.App.class, webEnvironment=SpringBootTest.WebEnvironment.NONE,
 properties={"spring.config.location=optional:file:./no-such-mode-test-config/", "spring.datasource.url=jdbc:h2:mem:mode_auth_test;MODE=MySQL;DB_CLOSE_DELAY=-1", "spring.datasource.driver-class-name=org.h2.Driver", "spring.jpa.hibernate.ddl-auto=create-drop", "spring.sql.init.mode=never"})
class PlatformModeAuthorizationTest {
 interface TestUsers extends UserRepositories.UserRepo {}
 interface TestSettings extends NoticeRepositories.SysConfigRepo {}
 @Configuration(proxyBeanMethods=false) @EnableAutoConfiguration
 @EntityScan(basePackageClasses={SysUser.class, SysConfig.class})
 @EnableJpaRepositories(basePackageClasses=PlatformModeAuthorizationTest.class, considerNestedRepositories=true,
  includeFilters=@ComponentScan.Filter(type=FilterType.ASSIGNABLE_TYPE, classes={TestUsers.class, TestSettings.class}))
 static class App {
  @Bean SystemConfigService config(TestSettings s, TestUsers u) { return new SystemConfigService(s,u); }
  @Bean IdentityPolicy identity(SystemConfigService c) { return new IdentityPolicy(c); }
  @Bean SharedSettingsPolicy policy(TestUsers u, TestSettings s) { return new SharedSettingsPolicy(u,s, ""); }
  @Bean ExecutionActivity activity() { return new ExecutionActivity(); }
  @Bean RegistrationInvitationService invitations() { return mock(RegistrationInvitationService.class); }
  @Bean PlatformAccountService accounts(TestUsers u, TestSettings s, SystemConfigService c, PlatformTransactionManager t, ExecutionActivity a, ApplicationEventPublisher e) { return new PlatformAccountService(u,s,c,t,a,e); }
 }
 @Autowired PlatformAccountService accounts;
 @Autowired TestUsers users;
 @Autowired TestSettings settings;
 @Autowired SystemConfigService config;
 @Autowired PlatformTransactionManager manager;
 @BeforeEach void reset() {
  ReflectionTestUtils.setField(accounts,"initialSetupToken","x".repeat(32));
  new TransactionTemplate(manager).executeWithoutResult(s -> {
   users.deleteAll(); settings.deleteAll();
   SysConfig slot=new SysConfig(); slot.setKey(PlatformAccountService.OWNER_KEY); slot.setValue(""); slot.setUpdatedAt(Instant.now()); settings.saveAndFlush(slot);
  });
  config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "");
 }
 SysUser user(String name, String role) { SysUser u=new SysUser(); u.setUsername(name); u.setPassword("synthetic"); u.setStatus(1); u.setRole(role); return users.saveAndFlush(u); }
 SysUser first() { SysUser u=new SysUser(); u.setUsername("first"); u.setPassword("synthetic"); u.setStatus(1); return accounts.createInitialAccount(u,"personal","x".repeat(32)); }
 @Test void personalNonManagerCannotSwitchEvenIfOldAdminExists() {
  SysUser first=first(); SysUser historical=user("historical",SysUser.ROLE_ADMIN); SysUser plain=user("plain",SysUser.ROLE_USER);
  assertEquals(403, assertThrows(BizException.class, () -> accounts.changeMode(plain,"enterprise")).getCode());
  assertEquals(403, assertThrows(BizException.class, () -> accounts.changeMode(historical,"enterprise")).getCode());
  assertEquals("personal",config.deploymentMode());
  assertEquals(409, assertThrows(BizException.class, () -> accounts.changeMode(first,"enterprise")).getCode());
  assertEquals(SysUser.ROLE_USER,users.findById(first.getId()).orElseThrow().getRole());
  assertEquals(SysUser.ROLE_ADMIN,users.findById(historical.getId()).orElseThrow().getRole());
 }
 @Test void boundPersonalEditionCannotPromoteItsManager() {
  SysUser first=first();
  assertEquals(409, assertThrows(BizException.class, () -> accounts.changeMode(first,"enterprise")).getCode());
  assertEquals(SysUser.ROLE_USER, users.findById(first.getId()).orElseThrow().getRole());
 }
 @Test void unsetLegacySingleUserCanChooseButMultiUserFailsClosed() {
  SysUser only=user("only",SysUser.ROLE_USER);
  assertEquals("enterprise",accounts.changeMode(only,"enterprise"));
  assertEquals(SysUser.ROLE_ADMIN,users.findById(only.getId()).orElseThrow().getRole());
  config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, ""); user("other",SysUser.ROLE_USER);
  assertEquals(403,assertThrows(BizException.class, () -> accounts.changeMode(only,"personal")).getCode());
 }
 @Test void sameModeStillChecksPermission() {
  SysUser first=first(); SysUser other=user("other",SysUser.ROLE_USER);
  assertEquals(403,assertThrows(BizException.class, () -> accounts.changeMode(other,"personal")).getCode());
  first.setStatus(0); users.saveAndFlush(first);
  assertThrows(BizException.class, () -> accounts.changeMode(first,"personal"));
 }
 @Test void staleModeCacheCannotSkipLockedAuthorization() {
  SysUser first=first(); assertEquals("personal",config.deploymentMode());
  new TransactionTemplate(manager).executeWithoutResult(s -> {
   SysConfig mode=settings.findById(SystemConfigService.KEY_DEPLOYMENT_MODE).orElseThrow();
   mode.setValue("enterprise"); settings.saveAndFlush(mode);
  });
  assertEquals("personal",config.deploymentMode());
  assertEquals(403,assertThrows(BizException.class, () -> accounts.changeMode(first,"personal")).getCode());
  assertEquals("enterprise",settings.findById(SystemConfigService.KEY_DEPLOYMENT_MODE).orElseThrow().getValue());
 }
 @Test void renamedManagerKeepsAuthorizationById() {
  SysUser first=first(); first.setUsername("renamed"); users.saveAndFlush(first);
  assertEquals("personal",accounts.changeMode(first,"personal"));
  assertEquals(SysUser.ROLE_USER,users.findById(first.getId()).orElseThrow().getRole());
 }
 @Test void invalidStoredModeFailsClosed() {
  SysUser first=first(); config.set(SystemConfigService.KEY_DEPLOYMENT_MODE,"invalid");
  assertThrows(BizException.class, () -> accounts.changeMode(first,"enterprise"));
  assertEquals("invalid",settings.findById(SystemConfigService.KEY_DEPLOYMENT_MODE).orElseThrow().getValue());
 }
 @Test void deletedOrDisabledManagerCannotBeReplacedByOtherAccount() {
  SysUser first=first(); SysUser other=user("other",SysUser.ROLE_USER); first.setStatus(0); users.saveAndFlush(first);
  assertThrows(BizException.class, () -> accounts.changeMode(first,"enterprise"));
  assertEquals(403, assertThrows(BizException.class, () -> accounts.changeMode(other,"enterprise")).getCode());
  users.deleteById(first.getId());
  assertEquals(403, assertThrows(BizException.class, () -> accounts.changeMode(other,"enterprise")).getCode());
 }
 @Test void accountDisabledAfterTransactionSnapshotCannotSwitch() {
  SysUser first=first(); TransactionTemplate outer=new TransactionTemplate(manager);
  outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
  RuntimeException rejected=assertThrows(RuntimeException.class, () -> outer.executeWithoutResult(s -> {
   SysUser stale=users.findById(first.getId()).orElseThrow();
   CompletableFuture.runAsync(() -> {
    SysUser disabled=users.findById(first.getId()).orElseThrow(); disabled.setStatus(0); users.saveAndFlush(disabled);
   }).orTimeout(10, TimeUnit.SECONDS).join();
   accounts.changeMode(stale,"enterprise");
  }));
  assertTrue(rejected instanceof BizException || rejected instanceof org.springframework.dao.CannotAcquireLockException);
  assertEquals("personal",settings.findById(SystemConfigService.KEY_DEPLOYMENT_MODE).orElseThrow().getValue());
 }
 @Test void legacyBindingDoesNotPromoteWhenAdminAlreadyExists() {
  SysUser first=user("first",SysUser.ROLE_USER);
  config.set(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY, first.getId().toString());
  TransactionTemplate outer=new TransactionTemplate(manager);
  outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
  outer.executeWithoutResult(s -> {
   users.findAll();
   CompletableFuture.runAsync(() -> user("late_admin",SysUser.ROLE_ADMIN))
       .orTimeout(10,TimeUnit.SECONDS).join();
   accounts.changeMode(first,"enterprise");
  });
  assertEquals(SysUser.ROLE_USER,users.findById(first.getId()).orElseThrow().getRole());
  assertEquals(SysUser.ROLE_ADMIN,users.findByUsername("late_admin").orElseThrow().getRole());
 }
 @Test void teamModeRequiresEnabledPlatformAdmin() {
  SysUser first=new SysUser(); first.setUsername("first"); first.setPassword("synthetic"); first.setStatus(1);
  first=accounts.createInitialAccount(first,"enterprise","x".repeat(32));
  SysUser other=user("other",SysUser.ROLE_USER);
  assertEquals(403,assertThrows(BizException.class, () -> accounts.changeMode(other,"personal")).getCode());
  SysUser admin=first;
  assertEquals(409,assertThrows(BizException.class, () -> accounts.changeMode(admin,"personal")).getCode());
  first.setStatus(0); users.saveAndFlush(first); assertThrows(BizException.class, () -> accounts.changeMode(admin,"personal"));
 }
}
