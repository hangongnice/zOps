package com.aiops.user;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.repo.HostRepositories;
import com.aiops.repo.InspectRepositories;
import com.aiops.repo.SessionRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.host.Host;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 账号改名的连带迁移。
 *
 * <p>主机、资源对象、会话的归属都按用户名存储（created_by），改名时需一并迁移，
 * 否则原用户名下的资源对本人不可见、也无法使用。
 *
 * <p>**审计不迁移**：command_audit 是「只增不改不删」的追溯依据，改写历史 operator
 * 会破坏这条性质（见 {@link #rename_doesNotRewriteAuditHistory}）。
 */
@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock UserRepositories.UserRepo repo;
    @Mock AuditQueryService audit;
    @Mock HostRepositories.HostRepo hostRepo;
    @Mock HostRepositories.HostGroupRepo groupRepo;
    @Mock SessionRepositories.SessionRepo sessionRepo;
    @Mock InspectRepositories.InspectionPolicyRepo inspectionRepo;

    private UserService service;

    @BeforeEach
    void setUp() {
        service = new UserService(repo, audit, hostRepo, groupRepo, sessionRepo,
            null, null, inspectionRepo);
    }

    private static SysUser user(String name) {
        SysUser u = new SysUser();
        u.setId(1L);
        u.setUsername(name);
        u.setNickname(name);
        u.setRole(SysUser.ROLE_USER);
        u.setStatus(1);
        return u;
    }

    @Test
    void password_whitespaceOnly_isRejected() {
        BizException e = assertThrows(BizException.class,
            () -> UserService.validatePasswordStrength("        "));

        assertEquals(400, e.getCode());
    }

    @Test
    void updateOwnNickname_trimsAndSaves() {
        SysUser alice = user("alice");
        when(repo.findByUsername("alice")).thenReturn(Optional.of(alice));

        service.updateOwnNickname("alice", "  爱丽丝  ");

        assertEquals("爱丽丝", alice.getNickname());
        verify(repo).save(alice);
    }

    @Test
    void updateOwnNickname_blank_isRejected() {
        SysUser alice = user("alice");
        when(repo.findByUsername("alice")).thenReturn(Optional.of(alice));

        BizException e = assertThrows(BizException.class,
            () -> service.updateOwnNickname("alice", "   "));

        assertEquals(400, e.getCode());
    }

    @Test
    void resetPassword_forSelf_doesNotFlagForcedChange() {
        SysUser alice = user("alice");
        when(repo.findById(1L)).thenReturn(Optional.of(alice));

        service.resetPassword(1L, "newpass1", "alice");

        assertEquals(0, alice.getMustChangePassword(), "自己设的密码不该算待改密");
        assertEquals(1, alice.getPwdVersion(), "改密后旧 token 必须作废");
    }

    @Test
    void resetPassword_forOtherUser_doesNotFlagForcedChange() {
        SysUser alice = user("alice");
        when(repo.findById(1L)).thenReturn(Optional.of(alice));

        service.resetPassword(1L, "newpass1", "admin");

        assertEquals(0, alice.getMustChangePassword(), "重置后不再强制用户下次登录改密");
    }

    @Test
    void rename_migratesHostsGroupsAndSessions() {
        SysUser alice = user("alice");
        when(repo.lockById(1L)).thenReturn(Optional.of(alice));
        when(repo.findByUsername("alice2")).thenReturn(Optional.empty());

        Host h = new Host();
        h.setCreatedBy("alice");
        when(hostRepo.findByCreatedBy("alice")).thenReturn(List.of(h));

        UserService.UpdateResult result = service.update(
            1L, new UserService.UpdateUserRequest("alice2", null, null, null), "admin");

        assertEquals("alice2", alice.getUsername());
        assertEquals("alice2", h.getCreatedBy(), "原主机应跟着改名迁移给同一个账号");
        verify(hostRepo).saveAll(List.of(h));
        verify(groupRepo).renameOwner("alice", "alice2");
        verify(sessionRepo).renameOwner("alice", "alice2");
        verify(inspectionRepo).renameOwner("alice", "alice2");
        verify(repo).save(org.mockito.ArgumentMatchers.argThat(x ->
            "alice".equals(x.getUsername())
                && Integer.valueOf(SysUser.STATUS_RETIRED).equals(x.getStatus())));
        assertFalse(result.isSelfRenamed(), "管理员改别人名字不算自己改名");
    }

    @Test
    void deleteRetiresUsernameAndReleasesEmail() {
        SysUser alice = user("alice");
        alice.setEmail("alice@example.com");
        when(repo.lockById(1L)).thenReturn(Optional.of(alice));

        service.delete(1L, "admin");

        assertEquals(SysUser.STATUS_RETIRED, alice.getStatus());
        assertEquals(1, alice.getPwdVersion(), "删除必须永久吊销已签发的登录凭证");
        org.junit.jupiter.api.Assertions.assertNull(alice.getEmail());
        verify(repo).save(alice);
        org.mockito.Mockito.verify(repo, org.mockito.Mockito.never()).delete(alice);
        verify(inspectionRepo).disableByOwner("alice");
        assertThrows(BizException.class, () -> service.update(
            1L, new UserService.UpdateUserRequest("alice2", null, null, 1), "admin"));
    }

    @Test
    void retiredUsernameCannotBeCreatedAgain() {
        SysUser retired = user("alice");
        retired.setStatus(SysUser.STATUS_RETIRED);
        when(repo.findByUsername("alice")).thenReturn(Optional.of(retired));
        assertThrows(BizException.class, () -> service.create(
            new UserService.CreateUserRequest("alice", "new owner", "Password-2026", "USER"), "admin"));
    }

    /**
     * 改名**不改写**历史审计。
     *
     * <p>command_audit 是「只增不改不删」的追溯依据（见 docs/设计文档/ARCHITECTURE.md）。
     * 批量改写历史 operator 会让事后无法区分「改名前的操作」与「改名后的操作」，
     * 界面承诺给管理员的"审计不可篡改"也就落空了。
     *
     * <p>这条用两个事实固定：① 改名动作以**新增一条**审计记录的形式留下
     * （新记录里带着 old→new 的映射，事后能对上）；② UserService 的依赖里
     * 已经没有审计仓库 —— 想再批量改写历史，得先把它加回来。
     */
    @Test
    void rename_doesNotRewriteAuditHistory() {
        SysUser alice = user("alice");
        when(repo.lockById(1L)).thenReturn(Optional.of(alice));
        when(repo.findByUsername("alice2")).thenReturn(Optional.empty());
        when(hostRepo.findByCreatedBy("alice")).thenReturn(List.of());

        service.update(1L, new UserService.UpdateUserRequest("alice2", null, null, null), "admin");

        verify(audit).record(any(), eq("admin"), contains("alice→alice2"),
            anyString(), anyBoolean(), any(), any(), any(), any(), anyLong());
    }

    /**
     * 文件权限集清洗：只认已知项、去重、按固定顺序排。
     *
     * <p>拼错的权限名如果原样写进库，之后永远不生效又查不出原因，
     * 所以这里必须把未知值丢掉。
     */
    @Test
    void cleanFilePerms_keepsKnownInFixedOrderAndDropsUnknown() {
        org.junit.jupiter.api.Assertions.assertEquals(
            "list,download", UserService.cleanFilePerms("download, list"));
        org.junit.jupiter.api.Assertions.assertEquals(
            "list,upload,download,compress,extract",
            UserService.cleanFilePerms("extract,compress,download,upload,list"));
        org.junit.jupiter.api.Assertions.assertEquals(
            "list", UserService.cleanFilePerms("list,bogus,delete"));
        org.junit.jupiter.api.Assertions.assertEquals("", UserService.cleanFilePerms("bogus"));
        org.junit.jupiter.api.Assertions.assertEquals("", UserService.cleanFilePerms(null));
        org.junit.jupiter.api.Assertions.assertEquals("", UserService.cleanFilePerms("  "));
    }

    @Test
    void hasFilePerm_reflectsStoredSet() {
        SysUser u = new SysUser();
        org.junit.jupiter.api.Assertions.assertTrue(u.hasFilePerm("list"), "默认全开");

        u.setFilePerms("download");
        org.junit.jupiter.api.Assertions.assertTrue(u.hasFilePerm("download"));
        org.junit.jupiter.api.Assertions.assertFalse(u.hasFilePerm("upload"));
        org.junit.jupiter.api.Assertions.assertFalse(u.hasFilePerm("compress"));

        u.setFilePerms("");
        org.junit.jupiter.api.Assertions.assertFalse(u.hasFilePerm("list"), "空权限集等于什么都没有");
    }
}
