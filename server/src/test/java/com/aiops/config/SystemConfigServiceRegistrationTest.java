package com.aiops.config;

import com.aiops.repo.NoticeRepositories;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 自助注册开关的真实解析逻辑。
 *
 * <p>SettingControllerTest 把 registrationEnabled() mock 掉了，
 * 这里直接走 SystemConfigService + 仓储，覆盖键缺失、false、
 * 带大小写与空白的 true 三种情况。
 */
class SystemConfigServiceRegistrationTest {

    private static SysConfig config(String key, String value) {
        SysConfig c = new SysConfig();
        c.setKey(key);
        c.setValue(value);
        return c;
    }

    private static SystemConfigService service(List<SysConfig> rows) {
        NoticeRepositories.SysConfigRepo repo = mock(NoticeRepositories.SysConfigRepo.class);
        when(repo.findAll()).thenReturn(rows);
        return new SystemConfigService(repo);
    }

    @Test
    void missingKey_defaultsToDisabled() {
        assertFalse(service(List.of()).registrationEnabled(),
            "键缺失时应回退到默认值 false（默认关闭自助注册）");
    }

    @Test
    void explicitFalse_disablesRegistration() {
        assertFalse(service(List.of(
            config(SystemConfigService.KEY_REGISTRATION_ENABLED, "false")
        )).registrationEnabled(), "注册开关为 false 时应拒绝注册");
    }

    @Test
    void trueWithCaseAndWhitespace_stillEnables() {
        assertTrue(service(List.of(
            config(SystemConfigService.KEY_REGISTRATION_ENABLED, " TRUE ")
        )).registrationEnabled(), "大小写与首尾空白不应影响 true 的解析");
    }
}
