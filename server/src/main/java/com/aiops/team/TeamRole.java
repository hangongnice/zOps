package com.aiops.team;

/**
 * 团队角色枚举（企业版）。
 *
 * <p>三级权限：
 * <ul>
 *   <li>ADMIN - 管理员：全部权限（管理成员、删除团队、修改所有资源）</li>
 *   <li>OPERATOR - 运维：查看 + 操作（诊断、巡检、部署），不能管理成员</li>
 *   <li>READONLY - 只读：只能查看，不能操作</li>
 * </ul>
 */
public enum TeamRole {
    /** 管理员：全部权限 */
    ADMIN,

    /** 运维：查看 + 操作 */
    OPERATOR,

    /** 只读：只能查看 */
    READONLY;

    /**
     * 判断角色是否有管理权限（可以邀请/移除成员、修改团队设置）。
     */
    public boolean canManageTeam() {
        return this == ADMIN;
    }

    /**
     * 判断角色是否有操作权限（可以执行命令、修改配置）。
     */
    public boolean canOperate() {
        return this == ADMIN || this == OPERATOR;
    }

    /**
     * 判断角色是否有查看权限（可以查看主机、审计记录）。
     */
    public boolean canView() {
        return true; // 所有角色都可以查看
    }
}
