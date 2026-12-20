package com.aiops.user;

import com.aiops.common.BizException;
import com.aiops.config.PlatformAccountService;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:shared_mode_race_20261118;MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000", "AIOPS_PERSONAL_SETTINGS_MANAGER="})
@org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class SharedSettingsModeRaceTest {
    @Autowired PlatformAccountService accounts;
    @MockitoSpyBean SharedSettingsPolicy policy;
    @Autowired org.springframework.test.web.servlet.MockMvc mvc;
    @Autowired com.aiops.security.SecurityService security;
    @MockitoSpyBean SystemConfigService config;
    @Autowired UserRepositories.UserRepo users;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @jakarta.persistence.PersistenceContext jakarta.persistence.EntityManager entityManager;
    @Autowired NoticeRepositories.SysConfigRepo settings;
    private SysUser manager;

    @BeforeEach void prepare() {
        reset(config, policy);
        users.deleteAll();
        config.set(PlatformAccountService.OWNER_KEY, "");
        accounts.migrateLegacyOwner();
        manager = user("race_manager", SysUser.ROLE_USER);
        user("race_existing_admin", SysUser.ROLE_ADMIN);
        config.set(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY, manager.getId().toString());
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        assertTrue(config.personalMode()); // Hold the old process-cache value before the race.
    }
    private SysUser user(String name, String role) {
        SysUser u = new SysUser(); u.setUsername(name); u.setNickname(name);
        u.setPassword("synthetic"); u.setRole(role); u.setStatus(1);
        return users.saveAndFlush(u);
    }
    private static void await(CountDownLatch l) {
        try { if (!l.await(8, TimeUnit.SECONDS)) throw new AssertionError("barrier timed out"); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new AssertionError(e); }
    }
    private static boolean serializationFailure(Throwable error) {
        for (Throwable cause = error; cause != null; cause = cause.getCause()) {
            if (cause instanceof java.sql.SQLException sql && "40001".equals(sql.getSQLState())) return true;
        }
        return false;
    }
    private static ExecutorService executor(String threadName) {
        return Executors.newSingleThreadExecutor(r -> new Thread(r, threadName));
    }

    private void commitFixtureMode() {
        new org.springframework.transaction.support.TransactionTemplate(transactions).executeWithoutResult(tx -> {
            settings.lockOwnerSlot().orElseThrow();
            config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        });
    }

    @Test void controllerWritesWaitForSwitchThenRemainUnchanged() throws Exception {
        String[][] cases = {
            {"/api/terminal/ai", "{\"enabled\":true,\"prefix\":\"#ai\",\"riskCommands\":[\"fictional-rule\"]}", "terminal.ai.risk_commands"},
            {"/api/terminal/blocked-commands", "{\"items\":[\"fictional-block\"]}", "terminal.blocked_commands"},
            {"/api/settings", "{\"guardDeny\":\"fictional-deny\"}", com.aiops.ssh.CommandGuard.KEY_DENY}
        };
        for (int i = 0; i < cases.length; i++) {
            if (i != 0) prepare();
            String[] c = cases[i];
            config.set(c[2], "baseline-fictional");
            String auth = "Bearer " + security.issue(manager.getUsername());
            CountDownLatch switchLocked = new CountDownLatch(1), releaseSwitch = new CountDownLatch(1), writeEntered = new CountDownLatch(1);
            doAnswer(inv -> { if (Thread.currentThread().getName().equals("switch-thread")) { switchLocked.countDown(); await(releaseSwitch); } return inv.callRealMethod(); }).when(config).set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
            doAnswer(inv -> { if (Thread.currentThread().getName().equals("writer-thread")) writeEntered.countDown(); return inv.callRealMethod(); }).when(policy).write(any(), any());
            ExecutorService switcher = executor("switch-thread"), writer = executor("writer-thread");
            Future<?> switching = switcher.submit(this::commitFixtureMode);
            Future<org.springframework.test.web.servlet.MvcResult> writing = null;
            boolean completedBeforeSwitch;
            try {
                assertTrue(switchLocked.await(8, TimeUnit.SECONDS), c[0]);
                writing = writer.submit(() -> mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(c[0])
                    .header("Authorization", auth).contentType("application/json").content(c[1])).andReturn());
                boolean entered = writeEntered.await(3, TimeUnit.SECONDS);
                if (!entered && writing.isDone()) {
                    var early = writing.get();
                    fail("request ended before policy.write: " + c[0] + " status=" + early.getResponse().getStatus() + " body=" + early.getResponse().getContentAsString());
                }
                assertTrue(entered, "request did not reach policy.write: " + c[0]);
                try { writing.get(800, TimeUnit.MILLISECONDS); completedBeforeSwitch = true; }
                catch (TimeoutException expected) { completedBeforeSwitch = false; }
            } finally { releaseSwitch.countDown(); }
            try {
                switching.get(8, TimeUnit.SECONDS);
                try {
                    var response = writing.get(8, TimeUnit.SECONDS);
                    assertTrue(response.getResponse().getStatus() == 403 || (response.getResponse().getStatus() >= 500 && serializationFailure(response.getResolvedException())), c[0] + " status=" + response.getResponse().getStatus());
                } catch (ExecutionException e) {
                    assertTrue(serializationFailure(e), c[0] + " " + e);
                }
                assertFalse(completedBeforeSwitch, "write completed while switch held lock: " + c[0]);
                assertEquals("baseline-fictional", settings.findById(c[2]).orElseThrow().getValue(), c[0]);
                var retry = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(c[0])
                    .header("Authorization", auth).contentType("application/json").content(c[1])).andReturn();
                assertEquals(403, retry.getResponse().getStatus(), "retry " + c[0]);
                assertEquals("baseline-fictional", settings.findById(c[2]).orElseThrow().getValue(), c[0]);
            } finally { writer.shutdownNow(); switcher.shutdownNow(); }
        }
    }
    @Test void otherProcessCacheCannotAuthorizeAfterSwitch() {
        SystemConfigService otherConfig = new SystemConfigService(settings, users);
        SharedSettingsPolicy otherPolicy = new SharedSettingsPolicy(new IdentityPolicy(otherConfig), users, settings, "");
        assertTrue(otherConfig.personalMode());
        commitFixtureMode();
        assertTrue(otherConfig.personalMode(), "independent process cache remains stale in this fixture");
        AtomicBoolean ran = new AtomicBoolean();
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        BizException denied = assertThrows(BizException.class,
            () -> tx.executeWithoutResult(status -> otherPolicy.write(manager, () -> ran.set(true))));
        assertEquals(403, denied.getCode());
        assertFalse(ran.get());
    }
    @Test void switchWaitsForAlreadyAuthorizedSharedWrite() throws Exception {
        CountDownLatch actionEntered = new CountDownLatch(1), releaseWrite = new CountDownLatch(1), switchLocked = new CountDownLatch(1);
        doAnswer(inv -> { if (Thread.currentThread().getName().equals("switch-thread")) switchLocked.countDown(); return inv.callRealMethod(); }).when(config).set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        ExecutorService writer = executor("writer-thread"), switcher = executor("switch-thread");
        Future<?> writing = writer.submit(() -> policy.write(manager, () -> { actionEntered.countDown(); await(releaseWrite); }));
        Future<?> switching = null;
        boolean acquiredBeforeWriteFinished;
        try {
            assertTrue(actionEntered.await(8, TimeUnit.SECONDS));
            switching = switcher.submit(this::commitFixtureMode);
            acquiredBeforeWriteFinished = switchLocked.await(800, TimeUnit.MILLISECONDS);
        } finally { releaseWrite.countDown(); }
        try {
            writing.get(8, TimeUnit.SECONDS); switching.get(8, TimeUnit.SECONDS);
            assertFalse(acquiredBeforeWriteFinished, "switch acquired the shared lock before the authorized write committed");
            assertEquals("enterprise", config.deploymentMode());
        } finally { writer.shutdownNow(); switcher.shutdownNow(); }
    }

    @Test void sharedWriteWaitsForSwitchAndRechecksCommittedModeDespiteOldCache() throws Exception {
        CountDownLatch switchLocked = new CountDownLatch(1), releaseSwitch = new CountDownLatch(1), actionEntered = new CountDownLatch(1);
        doAnswer(inv -> { if (Thread.currentThread().getName().equals("switch-thread")) { switchLocked.countDown(); await(releaseSwitch); } return inv.callRealMethod(); }).when(config).set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        ExecutorService switcher = executor("switch-thread"), writer = executor("writer-thread");
        Future<?> switching = switcher.submit(this::commitFixtureMode);
        Future<?> writing = null;
        boolean actionRanBeforeSwitchCommitted;
        AtomicBoolean denied = new AtomicBoolean(false), rolledBack = new AtomicBoolean(false);
        try {
            assertTrue(switchLocked.await(8, TimeUnit.SECONDS));
            writing = writer.submit(() -> {
                try { policy.write(manager, actionEntered::countDown); }
                catch (BizException e) { if (e.getCode() == 403) denied.set(true); else throw e; }
                catch (RuntimeException e) { if (serializationFailure(e)) rolledBack.set(true); else throw e; }
            });
            actionRanBeforeSwitchCommitted = actionEntered.await(800, TimeUnit.MILLISECONDS);
        } finally { releaseSwitch.countDown(); }
        try {
            switching.get(8, TimeUnit.SECONDS); writing.get(8, TimeUnit.SECONDS);
            assertFalse(actionRanBeforeSwitchCommitted, "shared write ran while changeMode held the switch lock");
            assertEquals(1, actionEntered.getCount(), "former personal manager must not write after becoming a team non-admin");
            assertTrue(denied.get() || rolledBack.get(), "former personal manager must be denied or safely rolled back");
            if (rolledBack.get()) {
                BizException retry = assertThrows(BizException.class, () -> policy.write(manager, actionEntered::countDown));
                assertEquals(403, retry.getCode());
                assertEquals(1, actionEntered.getCount(), "retry must not execute the action");
            }
        } finally { writer.shutdownNow(); switcher.shutdownNow(); }
    }
}
