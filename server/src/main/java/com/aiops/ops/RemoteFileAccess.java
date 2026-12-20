package com.aiops.ops;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.deploy.DeployGrantService;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.user.SysUser;
import org.springframework.stereotype.Service;

/**
 * 远端文件操作的共同准入校验：能力开关、账号开关、主机归属、部署授权。
 *
 * <p>旧的单文件接口和分片上传接口共用这里；路径规则不在这里，由调用方按
 * 具体操作选择 {@link RemotePathPolicy}，各操作的拒绝名单不强行统一。
 */
@Service
public class RemoteFileAccess {

    private final HostService hostService;
    private final DeployGrantService deployGrants;
    private final SystemConfigService configService;

    public RemoteFileAccess(HostService hostService, DeployGrantService deployGrants,
                            SystemConfigService configService) {
        this.hostService = hostService;
        this.deployGrants = deployGrants;
        this.configService = configService;
    }

    /** 开关 + 账号文件权限 + 归属 + 部署授权，四道一起过。 */
    public Host requireUsableHost(SysUser user, Long hostId) {
        requireEnabled(user);
        return requireHostAccess(user, hostId);
    }

    /** 能力开关与账号文件总开关。 */
    public void requireEnabled(SysUser user) {
        if (!configService.fortressSftp()) {
            throw new BizException(403, "文件管理未开启，请先在管理员后台开启轻堡垒机能力");
        }
        // 账号级开关：管理员可以在「权限配置」里单独关掉某个账号的文件能力。
        // 放在后端而不是只藏前端按钮 —— 直接调接口也必须被拒。
        if (!Boolean.TRUE.equals(user.getFileAccess())) {
            throw new BizException(403, "你的账号未开通「文件管理」权限，请联系管理员");
        }
    }

    /** 主机归属与部署授权。 */
    public Host requireHostAccess(SysUser user, Long hostId) {
        if (hostId == null) {
            throw new BizException(400, "请选择主机");
        }
        Host host = hostService.require(hostId);
        hostService.assertCanUse(host, user.getUsername());
        if (!deployGrants.canMakeChanges(user, host.getId())) {
            throw new BizException(403,
                "文件传输属于变更操作，当前账号对这台主机只有查看权限");
        }
        return host;
    }

    /** 校验该账号是否有某一项文件权限（list / upload / download / compress / extract）。 */
    public void requireFilePerm(SysUser user, String perm, String label) {
        if (!user.hasFilePerm(perm)) {
            throw new BizException(403,
                "你的账号没有「" + label + "」权限，请联系管理员在权限配置里开通");
        }
    }
}
