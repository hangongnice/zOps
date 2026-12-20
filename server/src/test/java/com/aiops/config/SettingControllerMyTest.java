package com.aiops.config;

import com.aiops.common.BizException;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * /api/settings/my：普通用户自己的审核模式。
 *
 * <p>个人设置只影响自己的 AI 调用；管理员的个人键与全局
 * {@code agent.approval_mode} 相互独立，管理员的个人修改不得覆盖全局。
 */
class SettingControllerMyTest {

    private final Map<String, SysConfig> rows = new LinkedHashMap<>();
    private final UserRepositories.UserRepo userRepo = mock(UserRepositories.UserRepo.class);

    private void put(String key, String value) {
        SysConfig c = new SysConfig();
        c.setKey(key);
        c.setValue(value);
        rows.put(key, c);
    }

    private SystemConfigService config() {
        NoticeRepositories.SysConfigRepo repo = mock(NoticeRepositories.SysConfigRepo.class);
        when(repo.findAll()).thenAnswer(inv -> List.copyOf(rows.values()));
        when(repo.findById(any())).thenAnswer(inv -> Optional.ofNullable(rows.get(inv.getArgument(0))));
        when(repo.save(any(SysConfig.class))).thenAnswer(inv -> {
            SysConfig c = inv.getArgument(0);
            rows.put(c.getKey(), c);
            return c;
        });
        return new SystemConfigService(repo);
    }

    private SettingController controller() {
        return new SettingController(config(), userRepo, mock(FileStorageService.class),
            mock(com.aiops.audit.AuditQueryService.class), null);
    }

    private static SysUser user(Long id, String name, boolean admin) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername(name);
        u.setRole(admin ? SysUser.ROLE_ADMIN : SysUser.ROLE_USER);
        u.setStatus(1);
        return u;
    }

    private static HttpServletRequest request(String username) {
        HttpServletRequest req = mock(HttpServletRequest.class);
        when(req.getAttribute(AuthInterceptor.ATTR_USERNAME)).thenReturn(username);
        return req;
    }

    @Test
    void nonAdmin_getMy_returnsModeOptionsAndFlags() {
        put(SystemConfigService.KEY_APPROVAL_MODE, "auto");
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(user(7L, "alice", false)));

        Map<String, Object> data = controller().my(request("alice")).getData();

        assertEquals("auto", data.get("approvalMode"),
            "没配个人模式时应展示全局模式");
        assertFalse((Boolean) data.get("isAdmin"));
        assertTrue(((List<?>) data.get("approvalModes")).size() > 0,
            "应返回可选的模式列表");
    }

    @Test
    void nonAdmin_updateMy_persistsAndShowsUpOnNextGet() {
        put(SystemConfigService.KEY_APPROVAL_MODE, "auto");
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(user(7L, "alice", false)));
        SettingController c = controller();

        SettingController.MyApprovalModeRequest req = new SettingController.MyApprovalModeRequest();
        req.setApprovalMode("plan");
        c.updateMyApprovalMode(req, request("alice"));

        Map<String, Object> data = c.my(request("alice")).getData();
        assertEquals("plan", data.get("approvalMode"),
            "保存后再次读取，应返回用户自己的模式");
        assertEquals("plan", rows.get(SystemConfigService.userApprovalModeKey(7L)).getValue(),
            "个人模式应写入 agent.user.<id>.approval_mode");
        assertEquals("auto", rows.get(SystemConfigService.KEY_APPROVAL_MODE).getValue(),
            "普通用户不得改动全局模式");
    }

    @Test
    void nonAdmin_updateMy_rejectsIllegalMode() {
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(user(7L, "alice", false)));

        SettingController.MyApprovalModeRequest req = new SettingController.MyApprovalModeRequest();
        req.setApprovalMode("whatever");

        BizException e = assertThrows(BizException.class,
            () -> controller().updateMyApprovalMode(req, request("alice")));
        assertEquals(400, e.getCode());
    }

    @Test
    void admin_updateMy_doesNotOverwriteGlobalMode() {
        put(SystemConfigService.KEY_APPROVAL_MODE, "default");
        when(userRepo.findByUsername("root")).thenReturn(Optional.of(user(1L, "root", true)));
        SettingController c = controller();

        SettingController.MyApprovalModeRequest req = new SettingController.MyApprovalModeRequest();
        req.setApprovalMode("auto");
        Map<String, Object> data = c.updateMyApprovalMode(req, request("root")).getData();

        assertTrue((Boolean) data.get("isAdmin"));
        assertEquals("default", rows.get(SystemConfigService.KEY_APPROVAL_MODE).getValue(),
            "管理员的个人修改不得覆盖全局 agent.approval_mode");
        assertEquals("auto",
            rows.get(SystemConfigService.userApprovalModeKey(1L)).getValue(),
            "应写到管理员自己的个人键");
        when(userRepo.findByUsername("other")).thenReturn(Optional.of(user(2L, "other", false)));
        assertEquals("default", c.my(request("other")).getData().get("approvalMode"));
        assertFalse(rows.containsKey(SystemConfigService.userApprovalModeKey(2L)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void updateMySubagents_persistsAutoModelAndAllowList() {
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(user(7L, "alice", false)));
        SettingController c = controller();

        SettingController.MySubagentsRequest req = new SettingController.MySubagentsRequest();
        req.setEnabled(true);
        req.setAutoModel(true);
        req.setModels(List.of("a-model", " b-model ", "a-model"));
        c.updateMySubagents(req, request("alice"));

        Map<String, Object> sub = (Map<String, Object>) c.my(request("alice")).getData().get("subagents");
        assertEquals(Boolean.TRUE, sub.get("autoModel"), "自动选模型开关应读得回来");
        assertEquals(List.of("a-model", "b-model"), sub.get("models"),
            "授权列表应去掉空格与重复项");
        assertEquals("true", rows.get(
            SystemConfigService.userSubagentsSettingKey(7L, "autoModel")).getValue());
        assertEquals("a-model,b-model", rows.get(
            SystemConfigService.userSubagentsSettingKey(7L, "models")).getValue(),
            "落库用逗号拼，顺序保持");
    }

    @Test
    void updateMySubagents_rejectsCommaInModelName() {
        when(userRepo.findByUsername("alice")).thenReturn(Optional.of(user(7L, "alice", false)));
        SettingController.MySubagentsRequest req = new SettingController.MySubagentsRequest();
        req.setModels(List.of("a,b"));

        BizException e = assertThrows(BizException.class,
            () -> controller().updateMySubagents(req, request("alice")));
        assertEquals(400, e.getCode(), "逗号会破坏逗号分隔的存储格式，必须拒绝");
    }
}
