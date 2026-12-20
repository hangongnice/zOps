package com.aiops.vm;

import java.util.List;

/**
 * 虚拟机模块对外返回的结构。
 *
 * <p>平台通过 SSH 调用目标主机上的 {@code virsh}，因此这里描述的是
 * 「某台主机上的 libvirt 看到了什么」，而不是本机的虚拟化能力。
 */
public final class VmModels {

    private VmModels() {}

    /**
     * 目标主机的虚拟化环境。
     *
     * @param available 能否用 virsh（没装 libvirt 或守护进程没起时为 false）
     * @param message   不可用时的原因，可直接展示给用户
     */
    public record Environment(boolean available, String message, String version, String service) {
    }

    /**
     * 一台虚拟机。
     *
     * @param state libvirt 的原始状态词（running / shut off / paused / crashed ...）
     */
    public record VmItem(String name, String state, int vcpus, long memoryKb,
                         boolean autostart, String uuid, String osType) {
    }

    /** 一块磁盘：{@code target} 是盘符（vda/sda），{@code source} 是宿主机上的镜像路径。 */
    public record VmDisk(String target, String device, String type, String source) {
    }

    /** 一块网卡。 */
    public record VmNic(String iface, String type, String source, String model, String mac) {
    }

    /** 概览：环境 + 该主机上的全部虚拟机。 */
    public record Overview(Long hostId, String hostName, Environment env, List<VmItem> items,
                           Integer hostCpuCount, Long hostAvailableMemoryKb) {
    }

    /** 单台详情：基本信息 + 磁盘 + 网卡。 */
    public record VmDetail(VmItem item, List<VmDisk> disks, List<VmNic> nics,
                           String arch, String machine, int memoryUsedKb) {
    }

    /** 一个 libvirt 虚拟网络。 */
    public record VmNetwork(String name, String state, boolean autostart, boolean persistent,
                            String type, String cidr, String gateway, String dhcpStart, String dhcpEnd,
                            String device, String description, Integer attachedVms, Integer usedIps) {
        public VmNetwork(String name, String state, boolean autostart, boolean persistent) {
            this(name, state, autostart, persistent, "", "", "", "", "", "", "", null, null);
        }
    }

    /** 一个存储池。 */
    public record VmStorage(String name, String state, boolean autostart, String type, String path,
                            String description) {
        public VmStorage(String name, String state, boolean autostart, String type, String path) {
            this(name, state, autostart, type, path, "");
        }
    }

    /** 存储池里的一个卷（ISO 列表就是筛出 .iso 结尾的卷）。 */
    public record VmVolume(String pool, String name, String type, String path) {
    }

    /** 资源页：网络 + 存储池 + 卷。一次取回，减少 SSH 往返。 */
    public record VmResources(List<VmNetwork> networks, List<VmStorage> storages,
                              List<VmVolume> volumes) {
    }

    /**
     * 一个快照。
     *
     * @param created 创建时间（原样保留 virsh 的格式）
     * @param state   快照对应的虚拟机状态
     */
    public record VmSnapshot(String name, String created, String state, String parent) {
    }
}
