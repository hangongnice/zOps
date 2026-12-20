package com.aiops.script;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SharedSettingsPolicy;
import com.aiops.user.SysUser;
import org.springframework.mock.web.MockHttpServletRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 脚本库的共享规则：内置脚本只读、所有权、克隆命名、导入不覆盖。 */
@ExtendWith(MockitoExtension.class)
class ScriptLibraryServiceTest {

    @Mock ScriptLibraryRepo repo;
    @Mock SystemConfigService config;

    @Mock com.aiops.common.LibraryAccess access;
    private ScriptLibraryService service;
    private final com.aiops.common.LibraryAccess.Viewer alice = new com.aiops.common.LibraryAccess.Viewer(1L, java.util.Map.of());

    @BeforeEach
    void setUp() {
        service = new ScriptLibraryService(repo, config, access);
        lenient().when(access.viewer(any())).thenReturn(alice);
        lenient().when(access.forWrite(any(), any(), any())).thenReturn(alice);
        lenient().when(repo.save(any(ScriptLibrary.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private static ScriptLibrary script(Long id, String name, String owner, boolean system) {
        ScriptLibrary s = new ScriptLibrary();
        s.setName(name);
        s.setScript("df -h");
        s.setCreatedBy(owner);
        s.setOwnerId("alice".equals(owner) ? 1L : 2L);
        s.setIsSystem(system ? 1 : 0);
        // id 是实体私有字段，测试里通过反射设置
        try {
            var f = ScriptLibrary.class.getDeclaredField("id");
            f.setAccessible(true);
            f.set(s, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
        return s;
    }

    @Test
    @DisplayName("内置脚本禁止编辑和从普通删除流程删除")
    void systemScriptIsReadOnly() {
        when(repo.lockById(1L)).thenReturn(Optional.of(script(1L, "磁盘使用情况", "系统", true)));

        BizException edit = assertThrows(BizException.class,
            () -> service.update(1L, "磁盘使用情况", "", "df -h", null, "alice", null, false));
        assertEquals(403, edit.getCode());
        assertTrue(edit.getMessage().contains("内置脚本"));

        BizException del = assertThrows(BizException.class,
            () -> service.delete(1L, "alice"));
        assertTrue(del.getMessage().contains("内置脚本"));
        verify(repo, never()).deleteById(anyLong());
    }

    @Test
    void builtinDeleteAndRestoreRequireSharedManagementPermission() {
        var user = new SysUser();
        var request = new MockHttpServletRequest();
        request.setAttribute(AuthInterceptor.ATTR_USER, user);
        var sharedPolicy = mock(SharedSettingsPolicy.class);
        doThrow(new BizException(403, "当前账号不能管理共享脚本"))
            .when(sharedPolicy).write(org.mockito.ArgumentMatchers.eq(user), any(Runnable.class));
        var controller = new ScriptLibraryController(service, mock(UserRepositories.UserRepo.class), sharedPolicy, access);
        when(repo.findById(1L)).thenReturn(Optional.of(script(1L, "磁盘使用情况", "系统", true)));

        assertEquals(403, assertThrows(BizException.class, () -> controller.delete(1L, request)).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> controller.restoreBuiltins(request)).getCode());
        verify(repo, never()).deleteById(anyLong());
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("别人的脚本只有管理员能改")
    void nonOwnerCannotEdit() {
        when(repo.lockById(2L)).thenReturn(Optional.of(script(2L, "自定义", "bob", false)));
        BizException e = assertThrows(BizException.class,
            () -> service.update(2L, "自定义", "", "uptime", null, "alice", null, false));
        assertEquals(404, e.getCode());
    }

    @Test
    @DisplayName("克隆遇到重名时依次加序号")
    void clonePicksNextFreeName() {
        when(repo.lockById(3L)).thenReturn(Optional.of(script(3L, "巡检", "alice", false)));
        when(repo.findByNameScopeAndName("u:1", "巡检 副本")).thenReturn(Optional.of(
            script(9L, "巡检 副本", "bob", false)));
        when(repo.findByNameScopeAndName("u:1", "巡检 副本 2")).thenReturn(Optional.empty());

        ScriptLibrary copy = service.clone(3L, "alice");
        assertEquals("巡检 副本 2", copy.getName());
        assertEquals("df -h", copy.getScript());
        assertEquals("alice", copy.getCreatedBy());
        assertEquals(0, copy.getIsSystem());
    }

    @Test
    @DisplayName("导入同名跳过，不覆盖已有脚本")
    void importSkipsExistingNames() {
        when(repo.findByNameScopeAndName("u:1", "磁盘使用情况")).thenReturn(Optional.of(
            script(1L, "磁盘使用情况", "系统", true)));
        when(repo.findByNameScopeAndName("u:1", "新脚本")).thenReturn(Optional.empty());

        ScriptLibrary incomingExisting = new ScriptLibrary();
        incomingExisting.setName("磁盘使用情况");
        incomingExisting.setScript("df -h");
        ScriptLibrary incomingNew = new ScriptLibrary();
        incomingNew.setName("新脚本");
        incomingNew.setScript("uptime");

        var result = service.importAll(List.of(incomingExisting, incomingNew), "alice");
        assertEquals(1, result.imported());
        assertEquals(List.of("磁盘使用情况"), result.skipped());
    }
}
