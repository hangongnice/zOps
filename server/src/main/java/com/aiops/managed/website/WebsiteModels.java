package com.aiops.managed.website;

import java.util.List;

/** 网站模块对外的数据形状。 */
public final class WebsiteModels {

    private WebsiteModels() {}

    /**
     * 一个站点在目标机上的实际状态。
     *
     * @param enabled 配置文件是不是启用状态（{@code .conf} 而不是 {@code .conf.disabled}）
     * @param managed 平台数据库里有这条记录（说明是平台建的，平台才有权改）
     */
    public record Site(String name, List<String> domains, String type, String rootPath,
                       String upstream, int port, boolean ssl, boolean enabled, boolean managed) {
    }

    public record State(Long hostId, String hostName, boolean nginxInstalled, boolean nginxRunning,
                        String nginxVersion, String nginxContainer, boolean configDirPresent,
                        List<Site> sites, String note) {
    }

    public record Detail(Site site, String config, List<String> accessLog, List<String> errorLog) {
    }

    public record Logs(List<String> access, List<String> error) {
    }

    /** 建站/改站表单。域名用逗号分隔，服务端逐个校验。 */
    public record Form(String name, String domains, String type, String rootPath,
                       String upstream, Integer port) {
    }
}
