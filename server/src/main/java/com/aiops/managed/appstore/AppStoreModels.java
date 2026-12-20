package com.aiops.managed.appstore;

import java.util.List;

/**
 * 应用商店的数据模型。
 *
 * <p>所有对外的 record 都只带展示需要的字段，不暴露内部路径拼装逻辑。
 */
public final class AppStoreModels {

    private AppStoreModels() {}

    /**
     * 目录里的一个应用，附带它在这台主机上的安装状态。
     *
     * @param installed  是否已安装（应用目录存在且带平台标记）
     * @param running    是否正在运行（已安装时才有意义）
     * @param hostPort   已安装时实际使用的宿主机端口；未安装为 0
     * @param versions   可选镜像版本，第一条是默认
     */
    public record AppView(String key, String name, String summary, String category,
                          String categoryLabel, String containerPort, int defaultPort,
                          boolean installed, boolean running, int hostPort,
                          String note, java.util.List<VersionView> versions,
                          String installedTag, String installState, String runId, List<AppCatalog.EnvField> envFields) {
    }

    /**
     * 一个可选版本。
     *
     * @param tag   镜像标签
     * @param label 显示名
     * @param note  版本备注
     */
    public record VersionView(String tag, String label, String note) {
    }

    /**
     * 一台主机上的应用状态。
     *
     * @param dockerAvailable docker 是否可用；false 时 message 说明原因
     * @param apps            内置清单 + 各自的安装状态
     */
    public record State(boolean dockerAvailable, String message, List<AppView> apps) {
    }

    /**
     * 安装一个应用时前端提交的参数。
     *
     * @param hostPort 宿主机端口，1~65535
     * @param tag      镜像版本，必须是目录里登记过的
     * @param env      用户填的环境变量，max 32 条
     * @param advanced 高级设置；为空时全部取默认值
     */
    public record InstallForm(int hostPort, String tag, List<EnvValue> env, AdvancedForm advanced) {
    }

    /**
     * 「高级设置」区块里用户填的东西。
     *
     * <p>字段名与界面标签一一对应，全部可空 —— 老版本前端不带这一段时按默认值处理。
     */
    public record AdvancedForm(String containerName, Boolean allowPort, String restartPolicy,
                               Double cpuLimit, Double memoryLimit, String memoryUnit) {

        /** 转成内部值对象；null 安全。 */
        AppAdvanced toAdvanced() {
            return new AppAdvanced(
                containerName,
                Boolean.TRUE.equals(allowPort),
                restartPolicy == null || restartPolicy.isBlank() ? "unless-stopped" : restartPolicy,
                cpuLimit == null ? 0 : cpuLimit,
                memoryLimit == null ? 0 : memoryLimit,
                memoryUnit == null || memoryUnit.isBlank() ? "M" : memoryUnit);
        }
    }

    /** 一条环境变量。key 必须与目录里声明的对环境上。 */
    public record EnvValue(String key, String value) {
    }

    /**
     * 安装结果。
     *
     * @param appKey      装的是哪个应用
     * @param projectName compose 项目名（= appKey）
     * @param dir         应用目录，卸载时按这个删
     * @param command     不含凭据的变更摘要
     */
    public record Installed(String appKey, String projectName, String dir, String command, String runId) {
        public Installed(String appKey, String projectName, String dir, String command) {
            this(appKey, projectName, dir, command, null);
        }
    }

    /**
     * 部署过程的进度快照。
     *
     * @param log     目标机上 install.log 的尾部，镜像拉取与容器启动的输出都在里面
     * @param done    compose 命令是否已结束
     * @param success 已结束时是否成功（退出码为 0）
     * @param running 容器当前是否在运行
     */
    public record InstallProgress(List<String> log, boolean done, boolean success,
                                  boolean running, boolean unknown, String check) {
    }
}
