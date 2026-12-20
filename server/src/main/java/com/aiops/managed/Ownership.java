package com.aiops.managed;

import com.aiops.common.BizException;

/**
 * 「共享资源只能由本人或管理员改」的统一判断。
 *
 * <p>脚本库、Compose 模板、VM 模板这三样都是<b>团队共享、个人维护</b>的资源：
 * 所有人都能读、能引用，但改和删限本人或管理员。这句话在不同模块里各写一遍
 * 就会漂移（一处比大小写、一处不比），所以收在这里。
 *
 * <p>为什么读不限制、写要限制：共享内容被别人随手覆盖，会让正在引用它的
 * 计划任务或虚拟机在下次执行时拿到另一段内容 —— 而修改者自己可能根本不知道
 * 有人在用。
 */
public final class Ownership {

    private Ownership() {}

    /**
     * @param resource   资源的中文名（用于报错，如「脚本」「模板」）
     * @param createdBy  资源登记时记下的创建者用户名
     * @param operator   当前操作者
     * @param admin      当前操作者是否管理员
     */
    public static void assertCanModify(String resource, String createdBy,
                                       String operator, boolean admin) {
        if (admin) {
            return;
        }
        if (createdBy == null || createdBy.isBlank()) {
            throw new BizException(403,
                "这个" + resource + "没有登记创建者（历史数据），只有管理员能修改");
        }
        if (!createdBy.equals(operator)) {
            throw new BizException(403,
                "只能修改自己创建的" + resource + "（当前这条的创建者是 " + createdBy + "）");
        }
    }
}
