package com.aiops.managed;

import com.aiops.deploy.DeployGrantService;
import com.aiops.host.HostService;
import com.aiops.repo.UserRepositories;
import org.springframework.test.util.ReflectionTestUtils;

/** Real authorization path, no transport. */
public final class ManagedWriteFixture {
    private ManagedWriteFixture() {}

    public static ManagedExecutor enabled(HostService hosts, UserRepositories.UserRepo users, DeployGrantService grants) {
        var permissions = new ManagedExecutor(hosts, null, null, null, users);
        ReflectionTestUtils.setField(permissions, "enabled", true);
        permissions.setDeployGrants(grants);
        return permissions;
    }
}
