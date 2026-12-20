package com.aiops.collaboration;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.TaskRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class CollaborationAccessTest {
    @Test void privateHostCannotBeQueriedOrLockedWithoutAccess() {
        var locks = mock(CollaborationService.class);
        var hosts = mock(HostService.class);
        var controller = new CollaborationController(locks, mock(UserRepositories.UserRepo.class), hosts,
            mock(InspectRepositories.InspectionPolicyRepo.class), mock(TaskRepositories.ScheduledTaskRepo.class), mock(HostRepositories.HostGroupRepo.class));
        var user = new SysUser(); user.setId(2L); user.setUsername("bob"); user.setStatus(1);
        var request = new MockHttpServletRequest(); request.setAttribute(AuthInterceptor.ATTR_USER, user);
        var host = new Host(); host.setId(7L);
        when(hosts.require(7L)).thenReturn(host);
        doThrow(new BizException(403, "无权查看")).when(hosts).assertCanView(host, "bob");
        doThrow(new BizException(403, "无权操作")).when(hosts).assertCanUse(host, "bob");
        assertThrows(BizException.class, () -> controller.getLock(ResourceType.HOST, 7L, request));
        var body = new CollaborationController.TryLockRequest();
        body.setResourceType(ResourceType.HOST); body.setResourceId(7L); body.setAction("test");
        assertThrows(BizException.class, () -> controller.tryLock(body, request));
        verifyNoInteractions(locks);
    }
}
