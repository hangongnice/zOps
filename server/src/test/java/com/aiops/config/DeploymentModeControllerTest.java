package com.aiops.config;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;

/** 运行模式：只有最高权限账号能定，值只认 personal / enterprise。 */
@ExtendWith(MockitoExtension.class)
class DeploymentModeControllerTest {

    @Mock SystemConfigService config;
    @Mock UserRepositories.UserRepo userRepo;
    @Mock PlatformAccountService accounts;

    private DeploymentModeController controller;

    @BeforeEach
    void setUp() {
        controller = new DeploymentModeController(config, userRepo, accounts);
        // 有效身份由策略服务给出：这里按「团队版的平台管理员」来断言
        lenient().when(accounts.effectiveAdmin(org.mockito.ArgumentMatchers.any()))
            .thenReturn(true);
        lenient().when(accounts.changeMode(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString()))
            .thenAnswer(call -> {
                SysUser operator = call.getArgument(0);
                // 团队版只有平台管理员能切；个人版没有角色，任何正常账号都能切
                boolean personal = "personal".equals(config.deploymentMode());
                if (!personal && !SysUser.ROLE_ADMIN.equals(operator.getRole())) {
                    throw new BizException(403, "只有平台管理员可以切换运行模式");
                }
                return call.getArgument(1);
            });
    }

    private MockHttpServletRequest reqAs(String username) {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USERNAME, username);
        return req;
    }

    private SysUser user(String name, boolean admin) {
        SysUser u = new SysUser();
        u.setUsername(name);
        u.setRole(admin ? SysUser.ROLE_ADMIN : SysUser.ROLE_USER);
        u.setStatus(1);
        lenient().when(userRepo.findByUsername(name)).thenReturn(Optional.of(u));
        return u;
    }

    @Test
    void emptyMeansNotChosenYet() {
        user("admin", true);
        when(config.deploymentMode()).thenReturn("");

        var resp = controller.get(reqAs("admin"));

        assertEquals("", resp.getData().get("mode"));
        // 有效身份由账号与模式共同决定：还没选模式时不是「个人版」，
        // 也就没有个人版的豁免；这里由策略服务给出真实结论。
        assertEquals(true, resp.getData().get("admin"));
    }

    @Test
    void adminCanChoosePersonal() {
        user("admin", true);

        var resp = controller.save(new DeploymentModeController.ModeRequest("personal"), reqAs("admin"));

        assertEquals("personal", resp.getData().get("mode"));
        verify(accounts).changeMode(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("personal"));
    }

    @Test
    void modeValueIsNormalizedAndValidated() {
        user("admin", true);

        controller.save(new DeploymentModeController.ModeRequest(" PERSONAL "), reqAs("admin"));
        verify(accounts).changeMode(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("personal"));

        BizException e = assertThrows(BizException.class,
            () -> controller.save(new DeploymentModeController.ModeRequest("team"), reqAs("admin")));
        assertEquals(400, e.getCode());
    }

    @Test
    void normalUserCannotSwitchMode() {
        user("alice", false);

        BizException e = assertThrows(BizException.class,
            () -> controller.save(new DeploymentModeController.ModeRequest("personal"), reqAs("alice")));

        assertEquals(403, e.getCode());
    }
}
