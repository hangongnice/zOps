package com.aiops.user;

import com.aiops.config.PermissionMode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 账号的「执行模式天花板」默认值必须和数据库脚本一致。
 *
 * <p>真 bug：{@code sql/043_merge_approval_modes.sql} 把列默认值改成
 * {@code DEFAULT 'auto'}，但实体里的字段默认值还写着已废弃的
 * {@code bypassPermissions} —— Hibernate 插入的一直是实体的值，
 * 数据库默认值永远不生效。每个自助注册的新账号都被静默钉在 default 档
 * （普通写一律要人确认），与迁移脚本的语义正好相反。
 */
class SysUserPermissionModeDefaultTest {

    /** 迁移脚本里声明的列默认值。 */
    private static String ddlDefault() throws Exception {
        // 隔离构建目录（server-check）下相对路径会变，多找几个候选位置
        Path sql = null;
        for (Path candidate : new Path[]{
                Path.of("..", "sql", "043_merge_approval_modes.sql"),
                Path.of("sql", "043_merge_approval_modes.sql"),
                Path.of("..", "..", "sql", "043_merge_approval_modes.sql")}) {
            if (Files.exists(candidate)) {
                sql = candidate;
                break;
            }
        }
        assertTrue(sql != null, "找不到迁移脚本 sql/043_merge_approval_modes.sql");
        String text = Files.readString(sql, StandardCharsets.UTF_8);
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("DEFAULT\\s+'([a-zA-Z]+)'")
            .matcher(text);
        assertTrue(m.find(), "脚本里没有找到列默认值声明");
        return m.group(1);
    }

    @Test
    @DisplayName("实体默认值必须与数据库列默认值一致")
    void entityDefaultMatchesDdlDefault() throws Exception {
        SysUser u = new SysUser();
        assertEquals(ddlDefault(), u.getMaxPermissionMode(),
            "实体默认值与 sql/043 的列默认值不一致：新建账号会落进错误的档位");
    }

    @Test
    @DisplayName("新账号默认档位是 auto（不是已废弃的 bypassPermissions）")
    void newUserDefaultsToAuto() {
        SysUser u = new SysUser();
        assertEquals("auto", u.getMaxPermissionMode());
        assertEquals(PermissionMode.AUTO, PermissionMode.fromWire(u.getMaxPermissionMode()),
            "默认值应解析成 auto 档");
    }

    @Test
    @DisplayName("已废弃的 bypassPermissions 仍会被归一到 default（迁移前的存量数据）")
    void legacyValueStillNormalised() {
        assertEquals(PermissionMode.DEFAULT, PermissionMode.fromWire("bypassPermissions"));
    }
}
