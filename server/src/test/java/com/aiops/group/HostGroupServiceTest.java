package com.aiops.group;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.HostRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HostGroupServiceTest {

    @Mock HostRepositories.HostGroupRepo repo;
    @Mock HostService hosts;

    private HostGroupService service;

    @BeforeEach
    void setUp() {
        service = new HostGroupService(repo, hosts);
    }

    private static Host host(long id, String name) {
        Host h = new Host();
        h.setId(id);
        h.setName(name);
        h.setHost("10.0.0." + id);
        h.setPort(22);
        h.setUsername("root");
        h.setPasswordEnc("encrypted");
        h.setCreatedBy("alice");
        return h;
    }

    private static HostGroupService.Request req(String name, List<Long> hostIds) {
        HostGroupService.Request r = new HostGroupService.Request();
        r.setName(name);
        r.setHostIds(hostIds);
        return r;
    }

    @Test
    void create_rejectsEmptyHostList() {
        BizException e = assertThrows(BizException.class,
            () -> service.create(req("官网系统", List.of()), "alice"));
        assertEquals(400, e.getCode());
        assertEquals("对象里至少要有一台主机", e.getMessage());
    }

    @Test
    void create_checksEveryHostBelongsToOperator() {
        when(hosts.require(1L)).thenReturn(host(1L, "web-01"));
        doThrow(new BizException(403, "只有添加这台主机的人可以使用它"))
            .when(hosts).assertCanUse(any(), eq("alice"));

        BizException e = assertThrows(BizException.class,
            () -> service.create(req("官网系统", List.of(1L, 2L)), "alice"));

        assertEquals(403, e.getCode());
    }

    @Test
    void create_rejectsDuplicateNameForSameOwner() {
        HostGroup existing = new HostGroup();
        existing.setId(9L);
        existing.setName("官网系统");
        existing.setCreatedBy("alice");
        when(repo.findByCreatedByAndName("alice", "官网系统"))
            .thenReturn(Optional.of(existing));

        BizException e = assertThrows(BizException.class,
            () -> service.create(req("官网系统", List.of(1L)), "alice"));

        assertEquals(400, e.getCode());
    }

    @Test
    void update_rejectsObjectCreatedBySomeoneElse() {
        HostGroup other = new HostGroup();
        other.setId(9L);
        other.setCreatedBy("bob");
        when(repo.findById(9L)).thenReturn(Optional.of(other));

        BizException e = assertThrows(BizException.class,
            () -> service.update(9L, req("官网系统", List.of(1L)), "alice"));

        assertEquals(403, e.getCode());
    }

    @Test
    void groupListingAndExecutionScopeExcludeRevokedHost() {
        HostGroup g = new HostGroup();
        g.setId(9L);
        g.setCreatedBy("alice");
        g.setHostIds(new java.util.LinkedHashSet<>(List.of(3L, 5L)));
        when(repo.findById(9L)).thenReturn(Optional.of(g));
        when(repo.findByCreatedByOrderByIdDesc("alice")).thenReturn(List.of(g));
        when(hosts.listVisibleSubset("alice", Set.of(3L, 5L))).thenReturn(List.of(host(3L, "visible")));

        Set<Long> ids = service.hostIdsOf(9L, "alice");

        assertEquals(Set.of(3L), ids);
        assertEquals(List.of(3L), service.list("alice").getFirst().get("hostIds"));
    }

    @Test
    void create_acceptsClusterTypeAndRejectsUnknownType() {
        HostGroupService.Request r = req("生产集群", List.of(1L));
        r.setType("CLUSTER");
        when(hosts.require(1L)).thenReturn(host(1L, "node-1"));
        when(repo.findByCreatedByAndName("alice", "生产集群")).thenReturn(Optional.empty());
        when(repo.save(any(HostGroup.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> view = service.create(r, "alice");

        assertEquals("CLUSTER", view.get("type"));

        r.setType("BAD");
        BizException e = assertThrows(BizException.class, () -> service.create(r, "alice"));
        assertEquals(400, e.getCode());
    }

    @Test
    void create_defaultsMissingTypeToGroup() {
        HostGroupService.Request r = req("官网系统", List.of(1L));
        when(hosts.require(1L)).thenReturn(host(1L, "web-01"));
        when(repo.findByCreatedByAndName("alice", "官网系统")).thenReturn(Optional.empty());
        when(repo.save(any(HostGroup.class))).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> view = service.create(r, "alice");

        assertEquals("GROUP", view.get("type"));
    }
}
