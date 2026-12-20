package com.aiops.script;

import java.util.List;

/**
 * 内置脚本：平台带的一批常用只读检查命令。
 *
 * <p>全部只读：脚本执行走与定时任务相同的护栏，写命令（清理、安装、改配置）
 * 一律会被拒绝。这里列出来的每条命令都有单测证明能被护栏放行，
 * 避免出现「内置脚本自己都跑不了」。
 */
public final class BuiltinScripts {

    /** 内置脚本统一放在这个分组。 */
    public static final String GROUP = "系统";

    private BuiltinScripts() {}

    /** @param name 名称（也是补齐内置脚本时的唯一键） */
    public record Entry(String name, String description, String command) {
    }

    public static final List<Entry> ENTRIES = List.of(
        new Entry("磁盘使用情况", "各挂载点的容量与剩余空间", "df -h"),
        new Entry("内存占用", "物理内存与交换分区使用量", "free -h"),
        new Entry("系统负载", "当前负载与运行时长", "uptime"),
        new Entry("CPU 占用前 10 进程", "按 CPU 排序的进程列表",
            "ps -eo pid,comm,%cpu,%mem --sort=-%cpu | head -n 11"),
        new Entry("内存占用前 10 进程", "按内存排序的进程列表",
            "ps -eo pid,comm,%cpu,%mem --sort=-%mem | head -n 11"),
        new Entry("监听端口", "本机正在监听的 TCP 端口", "ss -lntp"),
        new Entry("系统信息", "内核、发行版与主机名", "uname -a"),
        new Entry("最近登录", "最近的登录记录", "last -n 10")
    );
}
