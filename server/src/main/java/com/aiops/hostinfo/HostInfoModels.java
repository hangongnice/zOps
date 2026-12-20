package com.aiops.hostinfo;

import java.util.List;

/** 主机维度的只读信息：进程列表与磁盘占用。 */
public final class HostInfoModels {

    private HostInfoModels() {}

    public record CpuInfo(String model, Integer physicalCores, int logicalCores,
                          Double frequencyMHz, List<Double> usage, double load1, double load5, double load15) {}
    public record MemoryInfo(long total, long used, long free, long available, long shared,
                             long cached, long swapTotal, long swapUsed) {}
    public record DiskInfo(String device, String mount, String type, long total, long used,
                           long free, long available, long inodesTotal, long inodesUsed, long inodesFree) {}
    public record StatusDetails(CpuInfo cpu, MemoryInfo memory, DiskInfo disk) {}

    /** 一个进程。{@code elapsedSeconds} 是已运行秒数，前端自行换算。 */
    public record ProcessItem(int pid, int ppid, String user, double cpuPct, double memPct,
                              long rssKb, String state, long elapsedSeconds, String command,
                              String bootId, String startTicks) {
        public ProcessItem(int pid, int ppid, String user, double cpuPct, double memPct,
                           long rssKb, String state, long elapsedSeconds, String command) {
            this(pid, ppid, user, cpuPct, memPct, rssKb, state, elapsedSeconds, command, null, null);
        }
    }

    public record ProcessList(Long hostId, String hostName, String loadAverage,
                              long uptimeSeconds, int total, List<ProcessItem> items) {
    }

    /**
     * 一个挂载分区。{@code usePercent} 已去掉百分号，保留数值便于排序。
     * {@code fsType} 是文件系统类型（ext4 / xfs / btrfs…），
     * 老系统上 df 不支持 -T 时为空串，界面显示「—」。
     */
    public record DiskItem(String filesystem, String fsType, String size, String used, String avail,
                           Integer usePercent, String mountedOn) {
    }

    /** 块设备。旧版 lsblk 无法提供布局或挂载信息时，对应列表为 null。 */
    public record DeviceItem(String name, String size, String type, String model, String fsType,
                             List<String> mountPoints, List<DeviceItem> children) {
    }

    public record DiskList(Long hostId, String hostName, List<DiskItem> partitions,
                           List<DeviceItem> devices, List<String> warnings) {
    }

    /** 一条配置键值。sshd -T 的输出本身就是 key value 两列。 */
    public record KeyValue(String key, String value) {
    }

    /**
     * 防火墙现状。{@code engine} 取 ufw / iptables / nft / none，
     * {@code text} 是原样规则文本，页面直接展示，不在服务端做语义解析。
     */
    public record FirewallInfo(Long hostId, String hostName, String engine, boolean available,
                               String text) {
    }

    /** SSH 服务现状：是否运行、开机自启、关键配置项与可登录账号。 */
    public record SshInfo(Long hostId, String hostName, String active, String enabled,
                          List<KeyValue> config, List<String> loginUsers) {
    }
}
