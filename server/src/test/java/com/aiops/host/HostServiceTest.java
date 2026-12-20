package com.aiops.host;

import com.aiops.common.BizException;
import com.aiops.security.SecurityService;
import com.aiops.repo.HostRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 主机归属权限测试。
 *
 * <p>规则：「谁添加的谁才能改/用」；管理员在主机列表里也只能看到、操作自己的。
 * 历史数据（created_by 为空）只有内部身份 system 可以操作。
 */
@ExtendWith(MockitoExtension.class)
class HostServiceTest {

    @Mock HostRepositories.HostRepo repo;
    @Mock SecurityService crypto;

    private HostService service;

    private static final Long HOST_ID = 1L;

    @BeforeEach
    void setUp() {
        service = new HostService(repo, crypto, new HostAddressGuard());
    }

    private Host hostWithOwner(String createdBy) {
        Host h = new Host();
        h.setId(HOST_ID);
        h.setName("web-1");
        h.setHost("10.0.0.1");
        h.setPort(22);
        h.setUsername("root");
        h.setPasswordEnc("enc");
        h.setCreatedBy(createdBy);
        return h;
    }

    private HostService.HostRequest req() {
        return new HostService.HostRequest("web-1", "10.0.0.1", 22, "root", "pw", null);
    }

    @Test
    void rememberChangedSshPasswordEncryptsAndFlushesCredential() {
        Host host = hostWithOwner("alice");
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(host));
        when(crypto.encrypt("new-password")).thenReturn("new-encrypted-password");
        service.rememberChangedPassword(HOST_ID, "root", "new-password", "alice");
        assertEquals("new-encrypted-password", host.getPasswordEnc());
        verify(repo).saveAndFlush(host);
    }

    @Test
    void changingAnotherSystemAccountDoesNotReplaceSshCredential() {
        Host host = hostWithOwner("alice");
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(host));
        service.rememberChangedPassword(HOST_ID, "www-data", "new-password", "alice");
        assertEquals("enc", host.getPasswordEnc());
        verify(repo, never()).saveAndFlush(any());
    }

    // ==================== create：记录创建人 ====================

    @Test
    void create_recordsOperatorAsOwner() {
        when(repo.findByHostAndPortAndUsername(any(), any(), any())).thenReturn(Optional.empty());
        when(repo.save(any(Host.class))).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(crypto.encrypt(any())).thenReturn("enc");

        service.create(req(), "alice");

        verify(repo).save(org.mockito.ArgumentMatchers.argThat(
            h -> "alice".equals(h.getCreatedBy())));
    }

    // ==================== update：归属校验 ====================

    @Test
    void update_byOwner_succeeds() {
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(hostWithOwner("alice")));
        when(repo.save(any(Host.class))).thenAnswer(inv -> inv.getArgument(0));

        service.update(HOST_ID, req(), "alice");
    }

    @Test
    void update_byOthers_isForbidden() {
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(hostWithOwner("alice")));

        BizException e = assertThrows(BizException.class,
            () -> service.update(HOST_ID, req(), "bob"));
        assertEquals(403, e.getCode());
        verify(repo, never()).save(any(Host.class));
    }

    @Test
    void update_byAdminOnOthersHost_isForbidden() {
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(hostWithOwner("alice")));

        BizException e = assertThrows(BizException.class,
            () -> service.update(HOST_ID, req(), "bob"));
        assertEquals(403, e.getCode());
        verify(repo, never()).save(any(Host.class));
    }

    @Test
    void update_legacyHostWithoutOwner_regularUserIsForbidden() {
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(hostWithOwner(null)));

        BizException e = assertThrows(BizException.class,
            () -> service.update(HOST_ID, req(), "alice"));
        assertEquals(403, e.getCode());
    }

    @Test
    void update_legacyHostWithoutOwner_adminIsForbidden() {
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(hostWithOwner(null)));

        BizException e = assertThrows(BizException.class,
            () -> service.update(HOST_ID, req(), "root"));
        assertEquals(403, e.getCode());
        verify(repo, never()).save(any(Host.class));
    }

    // ==================== delete：归属校验 ====================

    @Test
    void delete_byOwner_succeeds() {
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(hostWithOwner("alice")));

        service.delete(HOST_ID, "alice");
        verify(repo).delete(any(Host.class));
    }

    @Test
    void delete_byOthers_isForbidden() {
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(hostWithOwner("alice")));

        BizException e = assertThrows(BizException.class,
            () -> service.delete(HOST_ID, "bob"));
        assertEquals(403, e.getCode());
        verify(repo, never()).delete(any(Host.class));
    }

    @Test
    void delete_legacyHostWithoutOwner_regularUserIsForbidden() {
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(hostWithOwner(null)));

        BizException e = assertThrows(BizException.class,
            () -> service.delete(HOST_ID, "alice"));
        assertEquals(403, e.getCode());
        verify(repo, never()).delete(any(Host.class));
    }

    @Test
    void delete_legacyHostWithoutOwner_adminIsForbidden() {
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(hostWithOwner(null)));

        BizException e = assertThrows(BizException.class,
            () -> service.delete(HOST_ID, "root"));
        assertEquals(403, e.getCode());
        verify(repo, never()).delete(any(Host.class));
    }

    // ============ assertCanManage：exec 归属校验共用 ============

    @Test
    void assertCanManage_byOwner_passes() {
        Host h = hostWithOwner("alice");
        HostService.assertCanManage(h, "alice");
    }

    @Test
    void assertCanManage_byOthers_throws403() {
        Host h = hostWithOwner("alice");
        BizException e = assertThrows(BizException.class,
            () -> HostService.assertCanManage(h, "bob"));
        assertEquals(403, e.getCode());
    }

    @Test
    void assertCanManage_byAdminOnOthersHost_throws403() {
        Host h = hostWithOwner("alice");
        BizException e = assertThrows(BizException.class,
            () -> HostService.assertCanManage(h, "bob"));
        assertEquals(403, e.getCode());
    }

    @Test
    void assertCanManage_systemIdentityPasses() {
        assertDoesNotThrow(() -> HostService.assertCanManage(hostWithOwner("alice"), "system"));
        assertDoesNotThrow(() -> HostService.assertCanManage(hostWithOwner(null), "system"));
    }

    // ==================== Agent 通道：使用权限与可见范围 ====================

    private Host hostWithId(Long id, String owner) {
        Host h = hostWithOwner(owner);
        h.setId(id);
        return h;
    }

    @Test
    void assertCanUse_ownerPasses_otherUserRejected() {
        assertDoesNotThrow(() -> service.assertCanUse(hostWithOwner("alice"), "alice"));
        assertThrows(BizException.class,
            () -> service.assertCanUse(hostWithOwner("alice"), "bob"));
    }

    @Test
    void assertCanUse_byAdminOnOthersHost_isRejected() {
        BizException e = assertThrows(BizException.class,
            () -> service.assertCanUse(hostWithOwner("alice"), "root"));
        assertEquals(403, e.getCode());
    }

    @Test
    void assertCanUse_systemIdentityIsAllowedForPromptRendering() {
        assertDoesNotThrow(() -> service.assertCanUse(hostWithOwner("alice"), "system"));
    }

    @Test
    void listVisible_normalUserQueriesOnlyOwnHosts() {
        when(repo.findVisible("alice", false, false, java.util.Set.of()))
            .thenReturn(List.of(hostWithId(1L, "alice")));

        List<Host> visible = service.listVisible("alice");

        assertEquals(1, visible.size());
        assertEquals("alice", visible.get(0).getCreatedBy());
    }

    @Test
    void listVisible_adminQueriesOnlyOwnHosts() {
        when(repo.findVisible("root", false, false, java.util.Set.of()))
            .thenReturn(List.of(hostWithId(3L, "root")));

        List<Host> visible = service.listVisible("root");

        assertEquals(1, visible.size());
        assertEquals("root", visible.get(0).getCreatedBy());
    }

    @Test
    void listVisible_systemSeesAllHosts() {
        when(repo.findVisible("system", true, false, java.util.Set.of())).thenReturn(List.of(
            hostWithId(1L, "alice"), hostWithId(2L, "bob")));

        assertEquals(2, service.listVisible("system").size());
    }

    @Test
    void personalModeCanEditOwnLegacyTeamHostWithoutUsingTeamRoles() {
        var config = org.mockito.Mockito.mock(com.aiops.config.SystemConfigService.class);
        when(config.personalMode()).thenReturn(true);
        service.setSystemConfig(config);
        Host host = hostWithOwner("alice");
        host.setTeamId(12L);
        when(repo.findById(HOST_ID)).thenReturn(Optional.of(host));
        when(repo.save(any(Host.class))).thenAnswer(inv -> inv.getArgument(0));
        HostService.HostRequest request = req();
        request.setTeamId(12L);
        assertDoesNotThrow(() -> service.update(HOST_ID, request, "alice"));
    }

    @Test
    void personalModeCannotCreateNewTeamAssociationThroughApi() {
        var config = org.mockito.Mockito.mock(com.aiops.config.SystemConfigService.class);
        when(config.personalMode()).thenReturn(true);
        service.setSystemConfig(config);
        HostService.HostRequest request = req();
        request.setTeamId(12L);
        BizException error = assertThrows(BizException.class, () -> service.create(request, "alice"));
        assertTrue(error.getMessage().contains("个人版"));
        verify(repo, never()).save(any());
    }
}
