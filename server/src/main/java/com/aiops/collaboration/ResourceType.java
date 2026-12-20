package com.aiops.collaboration;

/**
 * 资源类型枚举（企业版协作）。
 *
 * <p>定义哪些资源需要锁定标记。
 */
public enum ResourceType {
    /** 主机 */
    HOST,

    /** 巡检策略 */
    INSPECTION,

    /** 定时任务 */
    SCHEDULE,

    /** 资源对象（业务对象/集群） */
    GROUP
}
