package com.aiops.managed;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 共享资源改删的归属边界。
 *
 * <p>评审发现：脚本库、Compose 模板、VM 模板原来只凭 id 就能改删，
 * 用户 A 能覆盖用户 B 的内容。那不只是「不方便」—— 这些内容会被计划任务
 * 和虚拟机引用，被换掉之后下游会在下一次执行时跑另一段东西。
 */
class OwnershipTest {

    @Test
    void ownerCanModifyOwnResource() {
        assertDoesNotThrow(() -> Ownership.assertCanModify("脚本", "alice", "alice", false));
    }

    @Test
    void adminCanModifyAnything() {
        assertDoesNotThrow(() -> Ownership.assertCanModify("脚本", "alice", "root", true));
        // 连没有创建者的历史数据也能管
        assertDoesNotThrow(() -> Ownership.assertCanModify("脚本", null, "root", true));
    }

    @Test
    void otherUsersCannotModify() {
        BizException e = assertThrows(BizException.class,
            () -> Ownership.assertCanModify("脚本", "alice", "bob", false));
        assertEquals(403, e.getCode());
        assertTrue(e.getMessage().contains("alice"), "报错要说出真正的创建者");
    }

    @Test
    void legacyRowsWithoutOwnerAreAdminOnly() {
        for (String owner : new String[]{null, "", "   "}) {
            BizException e = assertThrows(BizException.class,
                () -> Ownership.assertCanModify("模板", owner, "alice", false), "owner=" + owner);
            assertEquals(403, e.getCode());
            assertTrue(e.getMessage().contains("历史数据"), e.getMessage());
        }
    }

    @Test
    void messageNamesTheResource() {
        BizException e = assertThrows(BizException.class,
            () -> Ownership.assertCanModify("模板", "alice", "bob", false));
        assertTrue(e.getMessage().contains("模板"), e.getMessage());
    }
}
