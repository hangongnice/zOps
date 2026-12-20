package com.aiops.config;

import com.aiops.common.BizException;
import com.aiops.ops.RemoteFileAccess;
import com.aiops.repo.NoticeRepositories.SysConfigRepo;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest
@ActiveProfiles("test")
class SystemConfigServiceTest {
    @Autowired SysConfigRepo repo;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;

    @Test
    void warmCacheOnlyPublishesCommittedConfiguration() {
        var settings = new SystemConfigService(repo);
        var tx = new org.springframework.transaction.support.TransactionTemplate(transactions);
        String key = "test.cache." + java.util.UUID.randomUUID();
        try {
            String committed = settings.get(key);
            for (int step = 0; step < 32; step++) {
                String value = "v" + step;
                boolean rollback = (step % 3) == 1;
                tx.executeWithoutResult(status -> {
                    settings.set(key, value);
                    if (rollback) status.setRollbackOnly();
                });
                if (!rollback) committed = value;
                assertEquals(committed, settings.get(key));
            }
        } finally {
            repo.deleteById(key);
        }
    }

    @Test
    void disablingFileManagementInSharedDatabaseImmediatelyDeniesNextCheckOnOtherNode() {
        var a = new SystemConfigService(repo);
        var b = new SystemConfigService(repo);
        a.setMultiInstance(true);
        b.setMultiInstance(true);
        String mode = SystemConfigService.KEY_DEPLOYMENT_MODE;
        String sftp = SystemConfigService.KEY_FORTRESS_SFTP;
        var oldMode = repo.findById(mode);
        var oldSftp = repo.findById(sftp);
        var access = new RemoteFileAccess(null, null, b);
        var user = new SysUser();
        user.setFileAccess(true);
        try {
            a.set(mode, "personal");
            a.set(sftp, "false");
            access.requireEnabled(user);
            a.set(mode, "enterprise");
            assertEquals("enterprise", b.deploymentMode());
            a.set(sftp, "true");
            access.requireEnabled(user);
            a.set(sftp, "false");
            assertEquals(403, assertThrows(BizException.class, () -> access.requireEnabled(user)).getCode());
        } finally {
            if (oldMode.isPresent()) repo.save(oldMode.get()); else repo.deleteById(mode);
            if (oldSftp.isPresent()) repo.save(oldSftp.get()); else repo.deleteById(sftp);
        }
    }
}
