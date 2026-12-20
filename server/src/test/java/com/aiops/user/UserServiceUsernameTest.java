package com.aiops.user;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 保留账号名的拦截。
 *
 * <p>「system」在 HostService / HostGroupService 里是表示「平台内部调用」的特权身份，
 * 归属检查遇到它会直接放行。若它同时可以被注册成普通账号，注册者就能越过归属校验，
 * 看到并操作其他用户的全部主机与资源对象 —— 这里锁住这个前提。
 */
class UserServiceUsernameTest {

    @Test
    void system_isRejected() {
        BizException e = assertThrows(BizException.class,
            () -> UserService.validateUsername("system"));
        assertTrue(e.getMessage().contains("保留名"), "应提示是系统保留名，实际：" + e.getMessage());
    }

    @Test
    void reservedNames_areRejected_caseInsensitively() {
        for (String name : new String[]{"system", "SYSTEM", "System", "root", "anonymous"}) {
            assertThrows(BizException.class,
                () -> UserService.validateUsername(name),
                "保留名应被拒绝：" + name);
        }
    }

    @Test
    void adminIsNotReserved_butRegistrationStillCollidesWithTheBuiltinAccount() {
        // 「admin」不在保留名单里：它在代码中不是特权身份（只有 system 是），
        // 而系统自带的管理员账号就叫这个名字 —— 把它当保留名会让启动自检误报。
        // 想注册成 admin 也过不去，那是被「账号名已被占用」挡下的，不是靠保留名。
        assertDoesNotThrow(() -> UserService.validateUsername("admin"));
    }

    @Test
    void normalNames_stillAccepted() {
        for (String name : new String[]{"hangong", "alice", "user_01", "systemadmin", "sys"}) {
            assertDoesNotThrow(() -> UserService.validateUsername(name),
                "普通账号名不应被误拦：" + name);
        }
    }

    @Test
    void malformedNames_stillRejected() {
        for (String name : new String[]{"ab", "a".repeat(33), "has space", "has-dash", "has.dot", null}) {
            assertThrows(BizException.class,
                () -> UserService.validateUsername(name),
                "非法格式应被拒绝：" + name);
        }
    }
}
