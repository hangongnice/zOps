package com.aiops.collaboration;

import com.aiops.common.BizException;
import com.aiops.repo.ResourceOwner;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.TaskRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import java.time.Instant;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CollaborationBatchAccessTest {
    @Test void hostBatchFiltersEachResourceBeforeQueryingLocks() {
        var locks=mock(CollaborationService.class); var hosts=mock(HostService.class);
        var controller=new CollaborationController(locks,mock(UserRepositories.UserRepo.class),hosts,
            mock(InspectRepositories.InspectionPolicyRepo.class),mock(TaskRepositories.ScheduledTaskRepo.class),
            mock(HostRepositories.HostGroupRepo.class));
        var user=new SysUser(); user.setId(7L); user.setUsername("alice");
        var req=new MockHttpServletRequest(); req.setAttribute(AuthInterceptor.ATTR_USER,user);
        when(hosts.listVisibleIdsIn("alice", List.of(1L,2L,3L))).thenReturn(List.of(3L, 1L));
        var lock=new ResourceLock(); lock.setResourceType(ResourceType.HOST);lock.setResourceId(1L);
        lock.setUserId(9L); lock.setUsername("bob"); lock.setExpiresAt(Instant.now().plusSeconds(60));
        when(locks.getActiveLocks(ResourceType.HOST,List.of(1L,3L))).thenReturn(List.of(lock));
        var result=controller.getLocksBatch(ResourceType.HOST,List.of(1L,2L,3L,2L),req).getData();
        assertEquals(1,result.size()); assertEquals(1L,result.getFirst().resourceId());
        verify(locks).getActiveLocks(ResourceType.HOST,List.of(1L,3L));
        verify(hosts).listVisibleIdsIn("alice", List.of(1L,2L,3L));
        verify(hosts, never()).listVisibleIds(anyString());
        assertThrows(BizException.class,()->controller.getLocksBatch(ResourceType.HOST,List.of(0L),req));
    }
    @Test void policiesAreFilteredByCurrentOwnership() {
        var locks=mock(CollaborationService.class);var policies=mock(InspectRepositories.InspectionPolicyRepo.class);
        var controller=new CollaborationController(locks,mock(UserRepositories.UserRepo.class),mock(HostService.class),
            policies,mock(TaskRepositories.ScheduledTaskRepo.class),mock(HostRepositories.HostGroupRepo.class));
        var user=new SysUser();user.setId(7L);user.setUsername("alice");
        var req=new MockHttpServletRequest();req.setAttribute(AuthInterceptor.ATTR_USER,user);
        when(policies.findOwnersByIdIn(List.of(1L,2L))).thenReturn(List.of(
            new ResourceOwner(1L, "alice"), new ResourceOwner(2L, "other")));
        when(locks.getActiveLocks(ResourceType.INSPECTION,List.of(1L))).thenReturn(List.of());
        assertTrue(controller.getLocksBatch(ResourceType.INSPECTION,List.of(1L,2L),req).getData().isEmpty());
        verify(locks).getActiveLocks(ResourceType.INSPECTION,List.of(1L));
    }

    @Test void oneLookupPerTypeAndFirstSeenOrderSurviveMissingAndRepeatedIds() {
        for (boolean admin : List.of(true, false)) {
            var policies = mock(InspectRepositories.InspectionPolicyRepo.class);
            var schedules = mock(TaskRepositories.ScheduledTaskRepo.class);
            var groups = mock(HostRepositories.HostGroupRepo.class);
            var locks = mock(CollaborationService.class);
            var controller = new CollaborationController(locks, mock(UserRepositories.UserRepo.class),
                mock(HostService.class), policies, schedules, groups);
            var user = new SysUser(); user.setUsername("alice"); user.setRole(admin ? "ADMIN" : "USER");
            var req = new MockHttpServletRequest(); req.setAttribute(AuthInterceptor.ATTR_USER, user);
            var ids = List.of(4L, 3L, 2L, 1L);
            var rows = List.of(new ResourceOwner(1L, "alice"), new ResourceOwner(2L, "bob"), new ResourceOwner(4L, "alice"));
            when(policies.findOwnersByIdIn(ids)).thenReturn(rows);
            when(schedules.findOwnersByIdIn(ids)).thenReturn(rows);
            when(groups.findOwnersByIdIn(ids)).thenReturn(rows);
            for (var type : List.of(ResourceType.INSPECTION, ResourceType.SCHEDULE, ResourceType.GROUP)) {
                controller.getLocksBatch(type, List.of(4L, 3L, 2L, 1L, 4L), req);
                verify(locks).getActiveLocks(type, admin && type != ResourceType.GROUP
                    ? List.of(4L, 2L, 1L) : List.of(4L, 1L));
            }
            verify(policies).findOwnersByIdIn(ids);
            verify(schedules).findOwnersByIdIn(ids);
            verify(groups).findOwnersByIdIn(ids);
            verifyNoMoreInteractions(policies, schedules, groups);
        }
    }
}
