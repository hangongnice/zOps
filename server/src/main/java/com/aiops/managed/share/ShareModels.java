package com.aiops.managed.share;

import java.util.List;

/** 文件共享接口的返回结构。全部是「展示用」视图，不含任何凭据。 */
public final class ShareModels {

    private ShareModels() {}

    /**
     * 一种共享类型的探测结果。
     *
     * @param installed  目标机上有没有对应的软件（smbd / rclone / vsftpd）
     * @param running    服务是否在跑
     * @param enabled    是否开机自启
     * @param entryCount 共享项数量（SMB 的 share、WebDAV 的实例、FTP 的名单条目）
     * @param note       给人看的一句说明，无法使用时必须写清原因
     */
    public record KindState(String kind, String label, boolean installed, boolean running,
                            boolean enabled, int entryCount, String serviceName,
                            String note, String installHint) {
    }

    public record Status(Long hostId, String hostName, List<KindState> kinds, String packageManager) {
    }

    /**
     * 一个共享项。
     *
     * @param managed 平台建的吗。false 表示目标机自带，只展示、不可删
     * @param state   仅 WebDAV 用：单元的 active/inactive；其余类型为空
     */
    public record Entry(String name, String path, Boolean readonly, String account,
                        boolean managed, String state, String note) {
    }

    /**
     * 某一类的列表。
     *
     * @param mode 这类共享的运作方式（FTP 的名单模式、WebDAV 的监听范围），给页面顶部提示用
     */
    public record Entries(String kind, String label, boolean installed, boolean running,
                          String mode, String note, List<Entry> items) {
    }

    /**
     * 新建请求。
     *
     * <p>FTP 只用 {@code name}（账号名），其余字段忽略；WebDAV 用 {@code port}。
     * 校验全部在服务端做，请求里的任何字段都不直接进命令。
     */
    public record Form(String name, String path, Boolean readonly, String account, Integer port) {
    }
}
