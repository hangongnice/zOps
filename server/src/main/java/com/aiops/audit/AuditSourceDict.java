package com.aiops.audit;

import com.aiops.managed.ManagedSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 审计来源字典。
 *
 * <p>审计页的「资源」筛选下拉与表格那一列都读这里，不再由前端维护一份硬编码映射。
 * 以前 {@code AuditView.vue} 里手写了 16 条中文名，后端新增一个来源（比如
 * 文件共享、应用商店）前端不改就会显示英文常量 —— 这类漂移不会有任何报错，
 * 只是界面上忽然冒出一串大写英文。
 *
 * <p>顺序即下拉里的展示顺序：先按「谁发起的」分（AI / 人工 / 定时 / 巡检 / 系统），
 * 再按「动了什么」分（容器、数据库、网站…）。
 */
public final class AuditSourceDict {

    private AuditSourceDict() {
    }

    /** 一个来源的展示信息。 */
    public record Item(String value, String label, String group) {
    }

    public static List<Map<String, Object>> all() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Item i : items()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("value", i.value());
            m.put("label", i.label());
            m.put("group", i.group());
            out.add(m);
        }
        return out;
    }

    static List<Item> items() {
        return List.of(
            new Item(CommandAudit.SOURCE_AGENT, "AI 自主", "发起方"),
            new Item(CommandAudit.SOURCE_MANUAL, "人工输入", "发起方"),
            new Item(CommandAudit.SOURCE_SCHEDULE, "定时任务", "发起方"),
            new Item(CommandAudit.SOURCE_SCRIPT, "脚本库", "发起方"),
            new Item(CommandAudit.SOURCE_INSPECT, "AI 巡检", "发起方"),
            new Item(CommandAudit.SOURCE_GATEWAY, "消息网关", "发起方"),
            new Item(CommandAudit.SOURCE_SYSTEM, "系统操作", "发起方"),
            new Item(CommandAudit.SOURCE_CONTAINER, "容器", "资源"),
            new Item("K8S", "K8s 集群管理", "资源"),
            new Item(ManagedSource.K3S_INSTALL, "K3s 集群安装", "资源"),
            new Item(ManagedSource.CONTAINER_WRITE, "容器变更", "资源"),
            new Item(CommandAudit.SOURCE_DATABASE, "数据库", "资源"),
            new Item(CommandAudit.SOURCE_HOSTINFO, "主机信息", "资源"),
            new Item(CommandAudit.SOURCE_VM, "虚拟机", "资源"),
            new Item(CommandAudit.SOURCE_TOOLBOX, "工具箱", "资源"),
            new Item(ManagedSource.WEBSITE, "网站", "资源"),
            new Item(ManagedSource.RUNTIME, "运行环境", "资源"),
            new Item(ManagedSource.SHARE, "文件共享", "资源"),
            new Item(ManagedSource.SSHD, "SSH 配置", "资源"),
            new Item(ManagedSource.DISK, "磁盘", "资源"),
            new Item(ManagedSource.APP_STORE, "应用商店", "资源"),
            new Item(ManagedSource.RELEASE, "项目发布", "资源"),
            new Item(ManagedSource.JENKINS, "Jenkins 自动化", "资源"),
            new Item(ManagedSource.VM_ISO, "虚拟机镜像", "资源"));
    }

    /** 来源 → 中文名；查不到就原样返回（宁可显示英文，也不显示空白）。 */
    public static String label(String source) {
        for (Item i : items()) {
            if (i.value().equals(source)) {
                return i.label();
            }
        }
        return source == null ? "" : source;
    }
}
