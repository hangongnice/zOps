package com.aiops.user;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.mail.MailSender;
import com.aiops.repo.UserRepositories;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:legacy_snapshot_race;MODE=MySQL;DB_CLOSE_DELAY=-1", "AIOPS_PERSONAL_SETTINGS_MANAGER="})
@ActiveProfiles("test")
class SharedSettingsLegacySnapshotRaceTest {
    @Autowired UserRepositories.UserRepo users;
    @Autowired SystemConfigService config;
    @Autowired SharedSettingsPolicy policy;
    @Autowired PlatformTransactionManager txManager;
    @MockitoBean MailSender mailSender;

    private SysUser account(String name) {
        var user = new SysUser(); user.setUsername(name); user.setPassword("synthetic"); user.setRole(SysUser.ROLE_USER);
        return users.saveAndFlush(user);
    }

    @Test void oldSnapshotMustNotAuthorizeLegacySingleAccountAfterSecondAccountCommits() {
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        SysUser first = account("snapshot_first");
        TransactionTemplate outer = new TransactionTemplate(txManager);
        outer.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        TransactionTemplate second = new TransactionTemplate(txManager);
        second.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        var wrote = new AtomicBoolean();
        outer.executeWithoutResult(status -> {
            assertEquals(1, users.countByStatusNot(SysUser.STATUS_RETIRED));
            second.executeWithoutResult(inner -> account("snapshot_second"));
            BizException denied = assertThrows(BizException.class, () -> policy.write(first, () -> wrote.set(true)));
            assertEquals(403, denied.getCode());
        });
        assertFalse(wrote.get());
    }
}
