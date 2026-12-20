package com.aiops.script;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.NoticeRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SharedSettingsPolicy;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:builtin_scripts;MODE=MySQL;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class BuiltinScriptLifecycleTest {
    @Autowired ScriptLibraryController controller;
    @Autowired ScriptLibraryService service;
    @Autowired ScriptLibraryRepo scripts;
    @Autowired SystemConfigService config;
    @Autowired NoticeRepositories.SysConfigRepo settings;
    @Autowired UserRepositories.UserRepo users;

    @Test
    void managersCanDeleteAndRestoreBuiltinsAcrossInitialization() {
        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "personal");
        var manager = user("script_manager", SysUser.ROLE_USER);
        var ordinary = user("script_reader", SysUser.ROLE_USER);
        var admin = user("script_admin", SysUser.ROLE_ADMIN);
        config.set(SharedSettingsPolicy.PERSONAL_MANAGER_ID_KEY, manager.getId().toString());

        var builtIn = scripts.findByNameScopeAndName("builtin", "磁盘使用情况").orElseThrow();
        assertEquals(403, assertThrows(BizException.class, () -> controller.delete(builtIn.getId(), request(ordinary))).getCode());
        assertEquals(403, assertThrows(BizException.class, () -> controller.restoreBuiltins(request(admin))).getCode());
        controller.delete(builtIn.getId(), request(manager));
        assertTrue(scripts.findByNameScopeAndName("builtin", builtIn.getName()).isEmpty());
        assertEquals("true", settings.findById("scripts.builtins_initialized").orElseThrow().getValue());
        assertEquals(0, service.initializeBuiltins());
        assertTrue(scripts.findByNameScopeAndName("builtin", builtIn.getName()).isEmpty());

        config.set(SystemConfigService.KEY_DEPLOYMENT_MODE, "enterprise");
        assertEquals(403, assertThrows(BizException.class, () -> controller.restoreBuiltins(request(manager))).getCode());
        assertEquals(1, controller.restoreBuiltins(request(admin)).getData());
        assertTrue(scripts.findByNameScopeAndName("builtin", builtIn.getName()).orElseThrow().isSystem());
        assertEquals(0, controller.restoreBuiltins(request(admin)).getData());

        var restored = scripts.findByNameScopeAndName("builtin", builtIn.getName()).orElseThrow();
        controller.delete(restored.getId(), request(admin));
        var custom = service.create(restored.getName(), null, "uptime", null, manager.getUsername(), null);
        assertEquals(1, controller.restoreBuiltins(request(admin)).getData());
        assertEquals(custom.getId(), scripts.findByNameScopeAndName("u:" + manager.getId(), builtIn.getName()).orElseThrow().getId());
    }

    private SysUser user(String name, String role) {
        var user = new SysUser();
        user.setUsername(name);
        user.setRole(role);
        user.setPassword("unused-in-this-test");
        return users.saveAndFlush(user);
    }

    private static MockHttpServletRequest request(SysUser user) {
        var request = new MockHttpServletRequest();
        request.setAttribute(AuthInterceptor.ATTR_USER, user);
        return request;
    }
}
