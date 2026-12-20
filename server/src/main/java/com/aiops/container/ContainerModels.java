package com.aiops.container;

import java.util.List;

/**
 * 容器模块对外返回的结构。
 *
 * <p>这些记录只描述"某台被管主机上看到了什么"，不承载任何操作意图；
 * 启停一类的写操作将来必须走命令护栏与审批，不能借这里的接口绕过去。
 */
public final class ContainerModels {

    private ContainerModels() {}

    /** 单个容器。{@code state} 是 docker 的原始状态词（running / exited / paused ...）。 */
    public record ContainerItem(String id, String name, String image, String state,
                                String status, String ports) {
    }

    /** 单个镜像。{@code repository} 为 {@code <none>} 时表示悬空镜像。 */
    public record ImageItem(String id, String repository, String tag, String size,
                            String createdSince) {
    }

    /**
     * 一台主机的容器概览。
     *
     * @param available  目标机上能否用 docker（没装或守护进程没起时为 false）
     * @param message    不可用时的原因，可直接展示给用户
     */
    /** docker system df 的一行：类型、占用、可回收。 */
    public record DiskUse(String type, String size, String reclaimable) {
    }

    /** 一个 docker 网络。 */
    public record NetworkItem(String name, String driver, String subnet, String gateway) {
    }

    /** 一个 docker 存储卷。 */
    public record VolumeItem(String name, String driver, String mountpoint) {
    }

    /**
     * 一个 docker compose 项目。
     *
     * <p>来自 {@code docker compose ls --format json}：该命令只支持 {@code table}
     * 与 {@code json} 两种格式，**不支持 Go 模板**，写成 {@code {{.Name}}} 会直接报
     * {@code format value ... could not be parsed}，一个项目都出不来。
     *
     * @param configFiles 配置文件路径，多个用逗号分隔
     */
    public record ComposeItem(String name, String status, String configFiles) {
    }

    public record Overview(Long hostId, String hostName, boolean available, String message,
                           String dockerVersion, int total, int running, int stopped,
                           int networks, int volumes, int composeProjects,
                           List<DiskUse> disk, String registryMirrors,
                           List<ContainerItem> containers, List<ImageItem> images,
                           List<NetworkItem> networkList, List<VolumeItem> volumeList,
                           List<ComposeItem> composeList) {
    }

    /**
     * 创建容器的结果。
     *
     * @param containerId docker run 输出的新容器 ID（拿不到时为空串）
     * @param recorded    是否已写入 {@code container_record}；false 表示容器已创建但没留痕，
     *                    需要人工核对（平台不会因此回滚已启动的容器）
     */
    public record CreatedContainer(String containerId, String name, String image,
                                   String command, boolean recorded) {
    }

    /**
     * 镜像仓库配置。
     *
     * @param mirrors 镜像加速器地址
     * @param auths   已 docker login 过的仓库（只显示地址，不含凭据）
     */
    public record Registry(List<String> mirrors, List<String> auths, boolean available,
                           String message) {
    }

    /**
     * Docker 守护进程的运行配置（只读）。
     *
     * <p>这里返回当前运行信息。配置文件的版本校验、保存与应用由
     * {@link ContainerConfigService} 提供。
     *
     * @param daemonJson        /etc/docker/daemon.json 原文
     * @param daemonJsonReason  读不到时的原因（通常是权限不足），读到时为 null
     * @param iptables          取自 daemon.json 的 iptables 开关，未配置时为 null（用 docker 默认 true）
     * @param liveRestore       取自 daemon.json 的 live-restore 开关，未配置时为 null
     * @param socketPath        实际探测到的 docker socket 路径，探测不到为 null
     * @param socketExists      socket 文件是否存在且可访问
     */
    public record DaemonSetting(boolean available, String message,
                                String version, String storageDriver, String dataRoot,
                                String loggingDriver, String cgroupDriver, String ipv6,
                                String defaultRuntime, List<String> mirrors,
                                List<DiskUse> disk, String daemonJson, String daemonJsonReason,
                                Boolean iptables, Boolean liveRestore,
                                String socketPath, boolean socketExists) {
    }
}
