package com.aiops.user;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SysUserOwnerTest {
    @Test
    void 历史所有者角色不再产生管理员权限() {
        SysUser owner = new SysUser();
        owner.setId(42L);
        owner.setRole("OWNER");
        owner.setUsername("first_user");
        assertFalse(owner.isAdmin());
        owner.setUsername("renamed_user");
        assertFalse(owner.isAdmin());
        assertEquals(42L, owner.getId());
    }

    @Test
    void 账号管理请求不能直接指定所有者角色() {
        assertFalse(SysUser.isLegalRole("OWNER"));
    }
}
