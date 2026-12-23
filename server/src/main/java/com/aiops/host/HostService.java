package com.aiops.host;

import lombok.Getter;
import lombok.Setter;

import com.aiops.common.BizException;
import com.aiops.repo.UserRepositories;
import com.aiops.security.SecurityService;
import com.aiops.repo.HostRepositories;
import com.aiops.team.TeamRole;
import com.aiops.team.TeamService;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
/** 主机的业务逻辑：密码加解密、重复校验、转成前端要的视图对象。 */
@Service
public class HostService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    @org.springframework.context.annotation.Lazy
    private com.aiops.audit.AuditQueryService businessAudit;

    private static final Logger log = LoggerFactory.getLogger(HostService.class);
    private final HostRepositories.HostRepo repo;
    private final SecurityService crypto;
    private final HostAddressGuard addressGuard;
    private final TeamService teamService;
    private final UserRepositories.UserRepo userRepo;
    @Autowired
    private org.springframework.context.ApplicationEventPublisher events;

    public record ProbeResult(Host host, boolean online) {}
    public record ProbeReset(Long hostId) {}
    /**
     * 个人版：没有团队共享概念，资产只按账号归属隔离。
     *
     * <p>可选注入：单测里不装配时按团队版处理（原有行为）。
     */
    private com.aiops.config.SystemConfigService systemConfig;

    @Autowired(required = false)
    public void setSystemConfig(com.aiops.config.SystemConfigService systemConfig) {
        this.systemConfig = systemConfig;
    }

    /** 个人版不做团队资产共享：旧 ADMIN 与普通 USER 走同一条归属边界。 */
    @org.springframework.beans.factory.annotation.Value("${aiops.managed.enabled:true}")
    private boolean managedEnabled = true;

    @Autowired
    private com.aiops.team.work.WorkLedger work;

    private void checkMove(Host host) {
        if (host.getTeamId() == null || work == null) return;
        teamService.lockActiveTeam(host.getTeamId());
        work.beforeMove(host.getTeamId(),host.getId());
    }

    private boolean personalMode() {
        return systemConfig != null && systemConfig.personalMode();
    }

    /** 单元测试与单机模式用的构造器：不启用团队共享主机。 */
    public HostService(HostRepositories.HostRepo repo, SecurityService crypto,
                       HostAddressGuard addressGuard) {
        this(repo, crypto, addressGuard, null, null);
    }

    @Autowired
    public HostService(HostRepositories.HostRepo repo, SecurityService crypto,
                       HostAddressGuard addressGuard, TeamService teamService,
                       UserRepositories.UserRepo userRepo) {
        this.repo = repo;
        this.crypto = crypto;
        this.addressGuard = addressGuard;
        this.teamService = teamService;
        this.userRepo = userRepo;
    }

    public static class HostRequest {
        @Getter @Setter
        @NotBlank(message = "名称不能为空")
        @Size(max = 64, message = "名称最长 64 字符")
        private String name;

        @Getter @Setter
        @NotBlank(message = "IP 或域名不能为空")
        @Size(max = 128, message = "地址最长 128 字符")
        private String host;

        @Getter @Setter
        private Integer port;

        @Getter @Setter
        @NotBlank(message = "用户名不能为空")
        @Size(max = 64, message = "用户名最长 64 字符")
        private String username;

        @Getter @Setter
        @Size(max = 256)
        @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
        private String password;
        
        @Getter
        private String authType;
        public void setAuthType(String value) { authType = value; }
        @Getter
        @Size(max = 32768)
        @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
        private String privateKey;
        public void setPrivateKey(String value) { privateKey = value; }
        @Getter
        @Size(max = 4096)
        @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.WRITE_ONLY)
        private String passphrase;
        public void setPassphrase(String value) { passphrase = value; }
        
        @Getter
        private boolean clearPassphrase;
        public void setClearPassphrase(boolean value) { clearPassphrase = value; }


        @Getter @Setter
        private String hostKeyFp;

        @Getter @Setter
        @Size(max = 255, message = "备注最长 255 字符")
        private String note;

        // ---- 资产属性（056）----
        @Getter @Setter
        @Size(max = 32, message = "环境最长 32 字符")
        private String env;
        @Getter @Setter
        @Size(max = 64, message = "机房最长 64 字符")
        private String room;
        @Getter @Setter
        @Size(max = 255, message = "标签最长 255 字符")
        private String tags;
        @Getter @Setter
        @Size(max = 64, message = "负责人最长 64 字符")
        private String owner;
        @Getter @Setter
        private Integer specCpu;
        @Getter @Setter
        private Integer specMemMb;
        @Getter @Setter
        private Integer specDiskGb;
        @Getter @Setter
        private java.time.LocalDate expireAt;
        /** 企业版：所属团队；NULL = 个人主机。 */
        @Getter @Setter
        private Long teamId;

        public HostRequest() {
        }

        public HostRequest(String name, String host, Integer port,
                           String username, String password, String note) {
            this.name = name;
            this.host = host;
            this.port = port;
            this.username = username;
            this.password = password;
            this.note = note;
        }
    }

    /** 只读视图；字段顺序就是 JSON 字段顺序，改名会改变接口合同。 */
    public record HostView(Long id, String name, String host, Integer port, String username,
                           String osDesc, String hostKeyType, String hostKeyFp,
                           String note, String createdBy, String createdAt, String updatedAt,
                           // 056 追加：资产属性与可达性
                           String env, String room, String tags, String owner,
                           Integer specCpu, Integer specMemMb, Integer specDiskGb,
                           java.time.LocalDate expireAt, String status,
                           String lastCheckAt, String lastCheckError,
                           // 企业版追加：所属团队（NULL = 个人主机）
                           Long teamId,
                           // 当前调用方是否具备主机管理权（修改属性/凭据/SSH/改密/真交互终端）；无上下文视图为 null
                           Boolean canManage, String authType, boolean hasPrivateKey, boolean hasPassphrase, String sshVerifiedAt,
                           Boolean canWriteManaged) {
    }

    private static HostView toView(Host h) {
        return toView(h, null, null);
    }

    private static HostView toView(Host h, Boolean canManage, Boolean canWriteManaged) {
        return new HostListRow(h.getId(), h.getName(), h.getHost(), h.getPort(), h.getUsername(),
            h.getOsDesc(), h.getHostKeyType(), h.getHostKeyFp(), h.getNote(), h.getCreatedBy(),
            h.getCreatedAt(), h.getUpdatedAt(),
            h.getEnv(), h.getRoom(), h.getTags(), h.getOwner(),
            h.getSpecCpu(), h.getSpecMemMb(), h.getSpecDiskGb(), h.getExpireAt(),
            h.getStatus(), h.getLastCheckAt(), h.getLastCheckError(), h.getTeamId(),
            h.getAuthType(), h.getPrivateKeyEnc() != null, h.getPassphraseEnc() != null,
            h.getSshVerifiedAt(), h.getSshVerifiedConfig(), h.getPasswordEnc(), h.getPrivateKeyEnc(),
            h.getPassphraseEnc()).toView(canManage, canWriteManaged);
    }

    @Transactional(readOnly = true)
    public List<HostView> list() {
        List<Host> all = repo.findAllByOrderByIdDesc();
        List<HostView> out = new ArrayList<>();
        for (int i = 0; i < all.size(); i++) {
            out.add(toView(all.get(i)));
        }
        return out;
    }

    @Transactional(readOnly = true)
    public List<Host> listEntities() {
        return repo.findAllByOrderByIdDesc();
    }

    @Transactional(readOnly = true)
    public HostView get(Long id) {
        return toView(require(id));
    }

    @Transactional(readOnly = true)
    public HostView getForViewer(Long id, String operator) {
        Host h = require(id);
        assertCanView(h, operator);
        return viewFor(h, operator);
    }

    private HostView viewFor(Host h, String operator) {
        boolean manager = canManageHost(h, operator);
        boolean member = !manager && h.getTeamId() != null && !personalMode()
                && teamRole(h, operator) == TeamRole.OPERATOR;
        return toView(h, manager, managedEnabled && (manager || member));
    }

    /** 通知等历史记录场景允许主机已删除；不抛异常，避免把通知事务标记为回滚。 */
    @Transactional(readOnly = true)
    public java.util.Optional<Host> find(Long id) {
        return repo.findById(id);
    }

    @Transactional(readOnly = true)
    public Host require(Long id) {
        Host h = repo.findById(id).orElse(null);
        if (h == null) {
            throw new BizException(404, "主机不存在：" + id);
        }
        return h;
    }

    /**
     * 密码模式解密主机密码；密钥模式返回兼容门面用的空参数，材料只在会话工厂解密。
     *
     * <p><b>返回 null 表示解不开</b>：加密密钥（{@code AIOPS_CREDENTIAL_KEY}）换了，
     * 或这条记录的数据被改动过。
     *
     * <p>为什么不让它抛出去：凭据解不开只说明「这台机器现在连不上」，
     * 而一个 500「服务端出错了，请稍后重试或查看服务端日志」对使用者没有任何信息量 ——
     * 比「网络不通」难解释十倍。调用方应把它当成「连接失败 + 原因」处理，
     * 提示里写清楚该怎么修。
     */
    @Transactional(readOnly = true)
    public String decryptPassword(Host h) {
        // 兼容现有 SSH 门面参数：密钥模式仅由工厂解密材料，不发送这个空密码。
        if (Host.AUTH_PRIVATE_KEY.equals(h.getAuthType())) return "";
        try {
            return crypto.decrypt(h.getPasswordEnc());
        } catch (RuntimeException e) {
            log.warn("主机 ID {} 的凭据无法解密", h.getId());
            return null;
        }
    }

    /** 凭据解不开时给使用者的提示文案（各处复用，避免各写各的）。 */
    public static final String CREDENTIAL_BROKEN_HINT =
        "无法解密这台主机保存的认证凭据：加密密钥可能已更换，或这条记录的数据被改动过。"
            + "请「编辑」这台主机，重新填写密码或私钥及口令后重试。";

    @Transactional
    public HostView create(HostRequest req, String operator) {
        addressGuard.assertAllowed(req.getHost());
        int port = normalizePort(req.getPort());
        if (repo.findByHostAndPortAndUsername(req.getHost(), port, req.getUsername()).isPresent()) {
            throw new BizException(400, "这台主机已经登记过了：IP、端口、用户名都相同");
        }

        Host h = new Host();
        h.setName(req.getName());
        h.setHost(req.getHost());
        h.setPort(port);
        h.setUsername(req.getUsername());
        applyCredentials(h, req, true);
        h.setHostKeyFp(normalizeFingerprint(req.getHostKeyFp()));
        h.setNote(req.getNote());
        applyAssetFields(h, req);
        assertCanAttachTeam(req.getTeamId(), operator);
        h.setTeamId(req.getTeamId());
        h.setCreatedBy(operator);
        return viewFor(repo.save(h), operator);
    }

    /**
     * 主机的修改/删除统一遵循「谁添加的谁才能改」：管理员也不例外。
     * 历史数据（created_by 为空）任何人都不能再操作。
     * 缺少该限制时，任何登录用户都能修改他人主机凭据（把 SSH 指向受控地址）
     * 或删除他人主机。
     */
    @Transactional
    public HostView update(Long id, HostRequest req, String operator) {
        Host h = repo.lockById(id).orElseThrow(() -> new BizException(404, "主机不存在：" + id));
        assertCanManageHost(h, operator);
        addressGuard.assertAllowed(req.getHost());
        int port = normalizePort(req.getPort());

        String previousConfig = connectionConfig(h);
        boolean endpointChanged = !h.getHost().equals(req.getHost()) || !h.getPort().equals(port);
        boolean identityChanged = endpointChanged || !h.getUsername().equals(req.getUsername());
        if (identityChanged) {
            repo.findByHostAndPortAndUsername(req.getHost(), port, req.getUsername())
                .filter(other -> !other.getId().equals(id))
                .ifPresent(other -> {
                    throw new BizException(400, "这台主机已经登记过了：IP、端口、用户名都相同");
                });
        }

        h.setName(req.getName());
        h.setHost(req.getHost());
        h.setPort(port);
        h.setUsername(req.getUsername());
        h.setNote(req.getNote());
        applyAssetFields(h, req);
        if (!java.util.Objects.equals(h.getTeamId(), req.getTeamId())) {
            checkMove(h);
            assertCanAttachTeam(req.getTeamId(), operator);
        }
        h.setTeamId(req.getTeamId());

        applyCredentials(h, req, false);
        if (businessAudit != null && java.util.stream.Stream.of(req.getPassword(),req.getPrivateKey(),req.getPassphrase())
                .anyMatch(value -> value != null && !value.isBlank()))
            businessAudit.business(id, h.getTeamId(), operator, "更新主机凭据 #" + id);
        boolean hadFingerprint = h.hasFingerprint();
        if (endpointChanged) {
            h.setHostKeyType(null);
            h.setHostKeyFp(null);
        } else if (req.getHostKeyFp() != null) {
            String confirmed = normalizeFingerprint(req.getHostKeyFp());
            if (!java.util.Objects.equals(confirmed, h.getHostKeyFp())) {
                h.setHostKeyType(null);
            }
            h.setHostKeyFp(confirmed);
        }
        if (!h.hasFingerprint()) {
            h.setStatus(Host.STATUS_UNKNOWN);
            h.setLastCheckAt(null);
            h.setLastCheckError(null);
            h.recordProbeFailures(0);
            if (hadFingerprint || endpointChanged) events.publishEvent(new ProbeReset(id));
        }
        if (!previousConfig.equals(connectionConfig(h))) invalidateVerification(h);
        return viewFor(repo.save(h), operator);
    }

    /** 目标机改密成功后同步平台凭据，避免下一次 SSH 仍使用旧密码。 */
    @Transactional
    public void rememberChangedPassword(Long id, String username, String password, String operator) {
        Host h = require(id);
        assertCanManageHost(h, operator);
        if (Host.AUTH_PASSWORD.equals(h.getAuthType()) && h.getUsername().equals(username)) {
            h.setPasswordEnc(crypto.encrypt(password));
            invalidateVerification(h);
            repo.saveAndFlush(h);
        }
    }

    @Transactional
    public void delete(Long id, String operator) {
        Host h = require(id);
        assertCanManageHost(h, operator);
        checkMove(h);
        repo.delete(h);
    }

    // exec 手动执行命令也要经过同一道归属校验，因此对外开放。
    // 管理员也不例外：日常页面也只能操作自己添加的主机。
    public static void assertCanManage(Host h, String operator) {
        if ("system".equals(operator)) {
            return;
        }
        if (h.getCreatedBy() == null) {
            throw new BizException(403, "这台主机是历史数据，只有创建人可以修改或删除");
        }
        if (!h.getCreatedBy().equals(operator)) {
            throw new BizException(403, "只有添加这台主机的人可以修改、删除或使用它");
        }
    }

    /**
     * 改/删主机的完整权限。
     *
     * <p>团队资产（teamId 非空）只由该团队<b>当前</b>角色决定：ADMIN 可管理，
     * OPERATOR 能使用但不能改属性和凭据，READONLY 只能看。
     * 即使是创建人，被降级/移出团队后也不能再管理 —— 否则撤权对他无效。
     * 个人资产（无团队）只认创建人。
     */
    public void assertCanManageHost(Host h, String operator) {
        if ("system".equals(operator)) {
            return;
        }
        if (h.getTeamId() != null && !personalMode()) {
            if (teamRole(h, operator) != TeamRole.ADMIN) {
                throw new BizException(403, "只有该团队的管理员可以修改或删除这台共享主机");
            }
            return;
        }
        assertCanManage(h, operator);
    }

    /** 无异常版本：判断当前操作人是否具备该主机的管理权（含团队共享主机 ADMIN 判定）。 */
    public boolean canManageHost(Host h, String operator) {
        if (h == null) {
            return false;
        }
        try {
            assertCanManageHost(h, operator);
            return true;
        } catch (BizException e) {
            return false;
        }
    }

    /**
     * 使用主机（执行命令、读取信息）的权限。
     *
     * <p>团队资产看当前角色（ADMIN / OPERATOR 可用，READONLY 只能看）；
     * 个人资产只认创建人，个人版没有角色特权。
     */
    public void assertCanUse(Host h, String operator) {
        if ("system".equals(operator)) {
            return;
        }
        if (h.getTeamId() != null && !personalMode()) {
            TeamRole role = teamRole(h, operator);
            if (role == TeamRole.ADMIN || role == TeamRole.OPERATOR) {
                return;
            }
            throw new BizException(403, "你在该团队里只有查看权限，不能在这台主机上执行操作");
        }
        assertCanManage(h, operator);
    }

    /** 查看主机详情：团队成员（含 READONLY）都可以看。 */
    public void assertCanView(Host h, String operator) {
        if ("system".equals(operator)) {
            return;
        }
        // 团队资产只按当前成员资格查看，历史创建人字段不保留撤权后的访问能力。
        if (h.getTeamId() != null && !personalMode()) {
            if (teamRole(h, operator) != null) {
                return;
            }
            throw new BizException(403, "只有该团队成员可以查看这台主机");
        }
        if (operator != null && operator.equals(h.getCreatedBy())) {
            return;
        }
        if (teamRole(h, operator) != null) {
            return;
        }
        throw new BizException(403, "只有添加这台主机的人或团队成员可以查看");
    }

    /** 当前用户在该主机所属团队中的角色；不是团队主机或不是成员时返回 null。 */
    private TeamRole teamRole(Host h, String operator) {
        if (teamService == null || userRepo == null || h.getTeamId() == null
                || operator == null || operator.isBlank()) {
            return null;
        }
        // 个人版忽略团队关系：遗留的 teamId 不能变成跨账号访问的通道
        if (personalMode()) {
            return null;
        }
        return userRepo.findByUsername(operator)
                .flatMap(u -> teamService.getUserRoleInTeam(h.getTeamId(), u.getId()))
                .orElse(null);
    }

    /** 仅供本次只读列表查询，操作和写入仍由各自入口核验当前权限。 */
    private record Visibility(boolean internal, boolean personal, Map<Long, TeamRole> roles) {
        boolean canManage(String operator, String createdBy, Long teamId) {
            if (internal) return true;
            if (personal || teamId == null) return operator.equals(createdBy);
            return roles.get(teamId) == TeamRole.ADMIN;
        }
    }

    private Visibility visibility(String operator) {
        if ("system".equals(operator)) return new Visibility(true, false, Map.of());
        boolean personal = personalMode();
        Map<Long, TeamRole> roles = personal || teamService == null || userRepo == null
            ? Map.of() : teamService.activeRolesOf(operator);
        return new Visibility(false, personal, roles);
    }

    /** 把主机挂到团队下：必须是该团队成员，且不能是只读成员。 */
    private void assertCanAttachTeam(Long teamId, String operator) {
        if (teamId == null) {
            return;
        }
        if (!"system".equals(operator) && personalMode()) {
            throw new BizException(403, "个人版不能把主机加入团队，请先切换到团队版");
        }
        if (teamService == null) throw new BizException(403, "团队功能不可用，不能共享主机");
        teamService.lockActiveTeam(teamId);
        if ("system".equals(operator)) {
            return;
        }
        if (teamService == null || userRepo == null) {
            throw new BizException(403, "团队功能不可用，不能共享主机");
        }
        TeamRole role = userRepo.findByUsername(operator)
                .flatMap(u -> teamService.getUserRoleInTeam(teamId, u.getId()))
                .orElse(null);
        if (role == null) {
            throw new BizException(403, "只能把主机加入自己所属的团队");
        }
        if (role == TeamRole.READONLY) {
            throw new BizException(403, "只读成员不能共享主机");
        }
    }

    /** 当前用户可见主机的视图列表（HTTP 接口用）。 */
    @Transactional(readOnly = true)
    public List<HostView> listVisibleViews(String operator) {
        if (operator == null || operator.isBlank()) return List.of();
        Visibility scope = visibility(operator);
        return repo.findVisibleRows(operator, scope.internal(), scope.personal(), scope.roles().keySet()).stream()
             .map(h -> {
                    boolean manager = scope.canManage(operator, h.createdBy(), h.teamId());
                    boolean member = !scope.personal() && h.teamId() != null && scope.roles().get(h.teamId()) == TeamRole.OPERATOR;
                    return h.toView(manager, managedEnabled && (manager || member));
                })
            .toList();
    }

    /** 需要主机实体的内部调用方。归属和团队权限在同一条主机查询中过滤，无须合并去重。 */
    @Transactional(readOnly = true)
    public List<Host> listVisible(String operator) {
        if (operator == null || operator.isBlank()) return List.of();
        Visibility scope = visibility(operator);
        return repo.findVisible(operator, scope.internal(), scope.personal(), scope.roles().keySet());
    }

    /** 仅获取分组引用且当前账号可见的主机，具体操作仍单独鉴权。 */
    @Transactional(readOnly = true)
    public List<Host> listVisibleSubset(String operator, java.util.Set<Long> ids) {
        if (operator == null || operator.isBlank() || ids.isEmpty()) return List.of();
        Visibility scope = visibility(operator);
        return repo.findVisibleSubset(operator, scope.internal(), scope.personal(), scope.roles().keySet(), ids);
    }

    /** 调用方已限定业务范围，展示名称时无须读取凭据及连接配置。 */
    @Transactional(readOnly = true)
    public Map<Long, String> namesByIds(List<Long> ids) {
        var names = new java.util.HashMap<Long, String>();
        if (!ids.isEmpty()) repo.findNamesByIdIn(ids).forEach(h -> names.put(h.getId(), h.getName()));
        return names;
    }

    @Transactional(readOnly = true)
    public List<HostSummaryRow> listVisibleSummaries(String operator) {
        if (operator == null || operator.isBlank()) return List.of();
        Visibility scope = visibility(operator);
        return repo.findVisibleSummaries(operator, scope.internal(), scope.personal(), scope.roles().keySet());
    }

    /** 批量占用查询只取本次请求的可见编号，不逐批重读整个主机目录。 */
    @Transactional(readOnly = true)
    public List<Long> listVisibleIdsIn(String operator, List<Long> requested) {
        if (operator == null || operator.isBlank() || requested.isEmpty()) return List.of();
        Visibility scope = visibility(operator);
        return repo.findVisibleIdsIn(operator, scope.internal(), scope.personal(), scope.roles().keySet(), requested);
    }

    @Transactional(readOnly = true)
    public List<Long> listVisibleIds(String operator) {
        if (operator == null || operator.isBlank()) return List.of();
        Visibility scope = visibility(operator);
        return repo.findVisibleIds(operator, scope.internal(), scope.personal(), scope.roles().keySet());
    }

    /**
     * 按 id 批量取主机，一次查询取回。
     *
     * <p>给列表页用：逐台 {@link #require} 会让「N 个资源对象 × 每个若干台主机」变成
     * N×主机 次查询，且主机被删时还要靠抛异常来判定。不存在的 id 不在结果里，
     * 调用方按缺失处理即可。
     */
    @Transactional(readOnly = true)
    public List<Host> listByIds(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return repo.findAllById(ids);
    }

    @Transactional
    public void confirmFingerprint(Long id, String operator, String address, Integer port, String type, String fingerprint) {
        Host current = repo.lockById(id).orElseThrow(() -> new BizException(404, "主机不存在"));
        assertCanManageHost(current, operator);
        if (!current.getHost().equals(address) || !current.getPort().equals(port)) {
            throw new BizException(409, "主机地址或端口已变更，请刷新后重新核对指纹");
        }
        recordConnectInfo(id, type, normalizeFingerprint(fingerprint), null);
    }

    @Transactional
    public void recordConnectInfo(Long id, String hostKeyType, String hostKeyFp, String osDesc) {
        Host h = require(id);
        if (hostKeyType != null) {
            h.setHostKeyType(hostKeyType);
        }
        if (hostKeyFp != null) {
            if (!java.util.Objects.equals(hostKeyFp, h.getHostKeyFp())) invalidateVerification(h);
            h.setHostKeyFp(hostKeyFp);
        }
        if (osDesc != null) {
            h.setOsDesc(osDesc);
        }
        repo.save(h);
    }

    /** 只接受真实 SSH 认证结果；指纹与 TCP 探测不得调用。 */
    @Transactional
    public void recordSshVerification(Host tested, boolean connected) {
        Host current = repo.lockById(tested.getId()).orElse(null);
        if (current == null || !connectionConfig(current).equals(connectionConfig(tested))) return;
        current.setSshVerifiedAt(connected ? java.time.Instant.now() : null);
        current.setSshVerifiedConfig(connected ? connectionConfig(current) : null);
        repo.save(current);
    }

    private static void invalidateVerification(Host host) {
        host.setSshVerifiedAt(null);
        host.setSshVerifiedConfig(null);
    }

    private static String connectionConfig(Host h) {
        return connectionConfig(h.getHost(), h.getPort(), h.getUsername(), h.getAuthType(), h.getPasswordEnc(),
            h.getPrivateKeyEnc(), h.getPassphraseEnc(), h.getHostKeyFp());
    }

    static String connectionConfig(String host, Integer port, String username, String authType,
                                   String passwordEnc, String keyEnc, String phraseEnc, String hostKeyFp) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            for (Object field : java.util.Arrays.asList(host, port, username, authType,
                    passwordEnc, keyEnc, phraseEnc, hostKeyFp)) {
                byte[] value = field == null ? null : field.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                digest.update(java.nio.ByteBuffer.allocate(4).putInt(value == null ? -1 : value.length).array());
                if (value != null) digest.update(value);
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法校验 SSH 配置版本", e);
        }
    }

    private void applyCredentials(Host h, HostRequest req, boolean creating) {
        String type = req.getAuthType() == null ? h.getAuthType() : req.getAuthType();
        if (!Host.AUTH_PASSWORD.equals(type) && !Host.AUTH_PRIVATE_KEY.equals(type))
            throw new BizException(400, "认证方式必须是 PASSWORD 或 PRIVATE_KEY");
        boolean switching = !type.equals(h.getAuthType());
        if (Host.AUTH_PASSWORD.equals(type)) {
            if ((creating || switching) && (req.getPassword() == null || req.getPassword().isBlank()))
                throw new BizException(400, "密码认证必须填写密码");
            if (req.getPassword() != null && !req.getPassword().isBlank())
                h.setPasswordEnc(crypto.encrypt(req.getPassword()));
            h.setPrivateKeyEnc(null);
            h.setPassphraseEnc(null);
        } else {
            if ((creating || switching) && (req.getPrivateKey() == null || req.getPrivateKey().isBlank()))
                throw new BizException(400, "私钥认证必须填写私钥");
            if (req.isClearPassphrase() && req.getPassphrase() != null && !req.getPassphrase().isEmpty())
                throw new BizException(400, "清除口令与填写口令不能同时使用");
            String key = req.getPrivateKey() != null && !req.getPrivateKey().isBlank()
                ? req.getPrivateKey() : crypto.decrypt(h.getPrivateKeyEnc());
            String phrase = req.isClearPassphrase() ? null
                : req.getPassphrase() != null && !req.getPassphrase().isEmpty() ? req.getPassphrase()
                : switching || h.getPassphraseEnc() == null ? null : crypto.decrypt(h.getPassphraseEnc());
            validatePrivateKey(key, phrase);
            if (req.getPrivateKey() != null && !req.getPrivateKey().isBlank())
                h.setPrivateKeyEnc(crypto.encrypt(key));
            if (req.isClearPassphrase() || switching) h.setPassphraseEnc(null);
            if (req.getPassphrase() != null && !req.getPassphrase().isEmpty())
                h.setPassphraseEnc(crypto.encrypt(phrase));
            h.setPasswordEnc(""); // 保留旧 NOT NULL 合同，同时清除旧密码。
        }
        h.setAuthType(type);
    }

    private static void validatePrivateKey(String key, String passphrase) {
        if (key == null || key.length() > 32768 || passphrase != null && passphrase.length() > 4096)
            throw new BizException(400, "私钥或口令长度不合法");
        com.jcraft.jsch.KeyPair pair = null;
        try {
            pair = com.jcraft.jsch.KeyPair.load(new com.jcraft.jsch.JSch(),
                key.getBytes(java.nio.charset.StandardCharsets.UTF_8), null);
            if (pair == null) throw new BizException(400, "无法解析 SSH 私钥，请检查格式与口令");
            if (pair.isEncrypted() && (passphrase == null || !pair.decrypt(passphrase)))
                throw new BizException(400, "私钥口令缺失或不正确");
        } catch (com.jcraft.jsch.JSchException e) {
            throw new BizException(400, "无法解析 SSH 私钥，请检查格式与口令");
        } finally { if (pair != null) pair.dispose(); }
    }

    /** 回写一次可达性探测结果（HostProbeService 调用）。 */
    @Transactional
    public void recordProbe(Long id, boolean online, String error) {
        Host h = repo.lockById(id).orElse(null);
        if (h == null || !h.hasFingerprint()) {
            return;
        }
        h.setStatus(online ? Host.STATUS_ONLINE : Host.STATUS_OFFLINE);
        h.setLastCheckAt(java.time.Instant.now());
        h.setLastCheckError(online ? null : truncate(error, 255));
        events.publishEvent(new ProbeResult(h, online));
        repo.save(h);
    }

    /** 资产属性的写入与清洗：空白一律存 null，规格必须是非负整数。 */
    private static void applyAssetFields(Host h, HostRequest req) {
        h.setEnv(trimToNull(req.getEnv()));
        h.setRoom(trimToNull(req.getRoom()));
        h.setTags(trimToNull(req.getTags()));
        h.setOwner(trimToNull(req.getOwner()));
        h.setSpecCpu(normalizeSpec(req.getSpecCpu(), "CPU 核数"));
        h.setSpecMemMb(normalizeSpec(req.getSpecMemMb(), "内存"));
        h.setSpecDiskGb(normalizeSpec(req.getSpecDiskGb(), "磁盘"));
        h.setExpireAt(req.getExpireAt());
    }

    private static Integer normalizeSpec(Integer value, String label) {
        if (value == null) {
            return null;
        }
        if (value < 0) {
            throw new BizException(400, label + "不能是负数");
        }
        return value;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String v = value.trim();
        return v.isEmpty() ? null : v;
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static int normalizePort(Integer port) {
        int p = port == null ? 22 : port;
        if (p < 1 || p > 65535) {
            throw new BizException(400, "端口必须在 1~65535 之间，当前：" + p);
        }
        return p;
    }

    private static String normalizeFingerprint(String fingerprint) {
        if (fingerprint == null || fingerprint.isBlank()) return null;
        String value = fingerprint.trim();
        if (!value.matches("SHA256:[A-Za-z0-9+/]{43}")) {
            throw new BizException(400, "SSH 主机指纹格式应为 SHA256: 后接 43 位 Base64 字符");
        }
        return value;
    }
}
