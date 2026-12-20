package com.aiops.toolbox;

import java.util.List;

/**
 * 工具箱「设备」页的数据：主机基础配置。
 *
 * <p>全部从目标主机读，平台不缓存——这些值随时可能被别的运维人员改掉。
 */
public final class DeviceModels {

    private DeviceModels() {}

    /**
     * 一台主机的基础配置。
     *
     * @param dns        /etc/resolv.conf 里的 nameserver
     * @param hostsFile  /etc/hosts 原文
     * @param swapBytes  Swap 总量（字节）
     */
    public record DeviceInfo(List<String> dns, String hostsFile, String hostname,
                             long swapBytes, String ntp, String timeZone, String localTime) {
    }

    public record SwapItem(String path, String type, long sizeBytes, long usedBytes, boolean managed) {}
    public record SwapInfo(long totalBytes, long usedBytes, long freeBytes, long availableBytes,
                           String managedPath, int managedSizeMb, List<SwapItem> items) {}
}
