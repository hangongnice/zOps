package com.aiops.managed;

/**
 * 受控写操作的审计来源。
 *
 * <p>和 {@code CommandAudit.SOURCE_*} 一样是短字符串，直接落 {@code command_audit.source} 列。
 * 单独放一份的原因是：审计来源枚举会越加越多，全塞进 {@code CommandAudit} 里，
 * 那个实体类就不再只是「一条记录」了。这几个值仍然与那边的常量同一套命名。
 *
 * <p>新增来源时**必须**同步 {@code web/src/api/audit.ts} 的来源中文映射，
 * 否则审计页会直接显示英文常量。
 */
public final class ManagedSource {

    private ManagedSource() {}

    /** 网站：创建站点、改反代、删站点、签自签证书。 */
    public static final String WEBSITE = "WEBSITE";

    /** 运行环境：装 Node/Python/Java/Go/PHP，建环境实例。 */
    public static final String RUNTIME = "RUNTIME";

    /** 文件共享：SMB / WebDAV / FTP 的启停与账号。 */
    public static final String SHARE = "SHARE";

    /** SSH 配置写入（端口、root 登录、密码认证的托管片段）。 */
    public static final String SSHD = "SSHD";

    /** 磁盘分区表编辑与挂载（不含格式化）。 */
    public static final String DISK = "DISK";

    /** 容器与镜像的写操作（创建、拉取、删除）。 */
    public static final String CONTAINER_WRITE = "CONTAINER_WRITE";

    /** 应用商店：按内置清单部署、启停、卸载 compose 应用。 */
    public static final String APP_STORE = "APP_STORE";
    public static final String K3S_INSTALL = "K3S_INSTALL";
    public static final String RELEASE = "RELEASE";
    public static final String JENKINS = "JENKINS";

    /** 虚拟机镜像库：下载镜像、删除镜像文件。 */
    public static final String VM_ISO = "VM_ISO";

    /** 全部来源的可读名称，供审计页与导出使用。 */
    public static String label(String source) {
        return switch (source == null ? "" : source) {
            case WEBSITE -> "网站";
            case RUNTIME -> "运行环境";
            case SHARE -> "文件共享";
            case SSHD -> "SSH 配置";
            case DISK -> "磁盘";
            case CONTAINER_WRITE -> "容器变更";
            case APP_STORE -> "应用商店";
            case K3S_INSTALL -> "K3s 集群安装";
            case RELEASE -> "项目发布";
            case JENKINS -> "Jenkins 自动化";
            case VM_ISO -> "虚拟机镜像";
            default -> source;
        };
    }
}
