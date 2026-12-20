package com.aiops.config;

import lombok.Getter;
import lombok.Setter;

import com.aiops.audit.CommandAudit;
import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.llm.LlmUserContext;
import com.aiops.audit.AuditQueryService;
import com.aiops.security.AuthInterceptor;
import com.aiops.ssh.CommandGuard;
import com.aiops.user.SysUser;
import com.aiops.repo.UserRepositories;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
/** 系统设置的读写接口。 */
@RestController
@RequestMapping("/api/settings")
public class SettingController {
    private final SystemConfigService config;
    private final UserRepositories.UserRepo userRepo;
    private final FileStorageService storage;
    private final AuditQueryService audit;
    private final com.aiops.ssh.GuardRuleAdvisor guardRuleAdvisor;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.user.SharedSettingsPolicy sharedSettingsPolicy;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private PlatformAccountService accounts;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private FullAutoAccessService fullAutoAccess;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.version.FileVersionService fileVersions;
    @org.springframework.beans.factory.annotation.Value("${AIOPS_TEAM_LOGIN_URL:}")
    private String teamLoginUrl = "";
    @org.springframework.beans.factory.annotation.Value("${AIOPS_LOCAL_TEAM_AVAILABLE:false}")
    private boolean localTeamAvailable;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private DesktopTeamPortal desktopTeamPortal;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.mail.MailService mail;
    @org.springframework.beans.factory.annotation.Value("${aiops.managed.enabled:true}")
    private boolean managedEnabled;
    @org.springframework.beans.factory.annotation.Value("${aiops.release.enabled:${aiops.managed.enabled:true}}")
    private boolean releaseEnabled;
    /** 有效平台身份：个人版没有角色，遗留 ADMIN 数据不产生特权。 */
    private final com.aiops.user.IdentityPolicy identity;
    public SettingController(SystemConfigService config, UserRepositories.UserRepo userRepo,
                             FileStorageService storage, AuditQueryService audit,
                             com.aiops.ssh.GuardRuleAdvisor guardRuleAdvisor) {
        this(config, userRepo, storage, audit, guardRuleAdvisor, new com.aiops.user.IdentityPolicy(config));
    }

    @org.springframework.beans.factory.annotation.Autowired
    public SettingController(SystemConfigService config, UserRepositories.UserRepo userRepo,
                             FileStorageService storage, AuditQueryService audit,
                             com.aiops.ssh.GuardRuleAdvisor guardRuleAdvisor, com.aiops.user.IdentityPolicy identity) {
        this.config = config;
        this.userRepo = userRepo;
        this.storage = storage;
        this.audit = audit;
        this.guardRuleAdvisor = guardRuleAdvisor;
        this.identity = identity;
    }

    @GetMapping("/public")
    public ApiResponse<Map<String, Object>> publicSettings(HttpServletRequest request) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("systemName", config.get(SystemConfigService.KEY_SYSTEM_NAME));
        m.put("shortName", config.get(SystemConfigService.KEY_SHORT_NAME));
        m.put("logoEmoji", config.get(SystemConfigService.KEY_LOGO_EMOJI));

        String logoType = config.get(SystemConfigService.KEY_LOGO_TYPE);
        String logoFile = config.get(SystemConfigService.KEY_LOGO_FILE);
        m.put("logoType", logoType);
        m.put("logoUrl", "image".equals(logoType) && logoFile != null && !logoFile.isBlank()
            ? FileStorageService.publicUrl(logoFile) : "");
        boolean initial = accounts != null && accounts.initialSetupRequired();
        m.put("initialSetupRequired", initial);
        m.put("deploymentMode", initial ? "" : (config.personalMode() ? "personal" : "enterprise"));
        if (!initial && config.personalMode() && teamPortalEnabled()) {
            String url = normalizeTeamLoginUrl(config.get(SystemConfigService.KEY_TEAM_PORTAL_URL), request);
            if (!url.isEmpty()) m.put("teamLoginUrl", url);
            else if (localTeamAvailable) m.put("localTeamAvailable", true);
            else {
                String fallback = normalizeTeamLoginUrl(teamLoginUrl, request);
                if (!fallback.isEmpty()) m.put("teamLoginUrl", fallback);
                else if (desktopTeamPortal != null) {
                    var desktop = desktopTeamPortal.inspect(request);
                    if (desktop != null) {
                        m.put("desktopTeam", desktop);
                        if (!desktop.url().isEmpty()) m.put("teamLoginUrl", desktop.url());
                    }
                }
            }
        }
        m.put("setupMode", initial && accounts != null ? accounts.setupMode() : "");
        m.put("registrationEnabled", accounts == null ? config.registrationEnabled() : accounts.registrationAllowed());
        m.put("registrationEmailVerify", !initial && (config.personalMode() || config.registrationEmailVerify()));
        m.put("registrationInvitationRequired", !initial && !config.personalMode());
        // 前端据此决定显示文件传输入口
        m.put("fortressSftp", config.fortressSftp());
        m.put("fortressAssetScope", config.fortressAssetScope());
        return ApiResponse.ok(m);
    }

    public record TeamPortal(boolean enabled, String url, boolean fallbackConfigured, DesktopTeamPortal.Status desktopTeam) {
        public TeamPortal(boolean enabled, String url, boolean fallbackConfigured) {
            this(enabled, url, fallbackConfigured, null);
        }
    }
    public record TeamPortalRequest(Boolean enabled, String url) {}

    @GetMapping("/team-portal")
    public ApiResponse<TeamPortal> teamPortal(HttpServletRequest request) {
        SysUser operator = requireUser(request);
        requirePersonalTeamPortal();
        sharedSettingsPolicy.requireWrite(operator);
        return ApiResponse.ok(teamPortalState(request));
    }

    @PostMapping("/team-portal")
    public ApiResponse<TeamPortal> saveTeamPortal(@RequestBody TeamPortalRequest portal, HttpServletRequest request) {
        SysUser operator = requireUser(request);
        requirePersonalTeamPortal();
        if (portal.enabled() == null) throw new BizException(400, "请选择是否启用团队版入口");
        sharedSettingsPolicy.write(operator, () -> {
            if (!"personal".equals(config.lockedValue(SystemConfigService.KEY_DEPLOYMENT_MODE))) {
                throw new BizException(403, "团队版入口只能在个人版设置");
            }
            Map<String, String> values = new LinkedHashMap<>();
            values.put(SystemConfigService.KEY_TEAM_PORTAL_ENABLED, portal.enabled().toString());
            if (portal.url() != null) {
                String url = normalizeTeamLoginUrl(portal.url(), request);
                if (!portal.url().isBlank() && url.isEmpty()) {
                    throw new BizException(400, "请填写使用不同域名的团队版 HTTPS 登录地址");
                }
                values.put(SystemConfigService.KEY_TEAM_PORTAL_URL, url);
            }
            config.setAll(values);
        });
        recordSettingAction(request, "[设置操作] 修改团队版入口设置");
        return ApiResponse.ok(teamPortalState(request));
    }

    private void requirePersonalTeamPortal() {
        if (!config.personalMode()) throw new BizException(403, "团队版入口只能在个人版设置");
        if (sharedSettingsPolicy == null) throw new BizException(503, "共享设置权限服务不可用");
    }

    private boolean teamPortalEnabled() {
        return Boolean.parseBoolean(config.get(SystemConfigService.KEY_TEAM_PORTAL_ENABLED));
    }

    private TeamPortal teamPortalState(HttpServletRequest request) {
        boolean fallback = localTeamAvailable || !normalizeTeamLoginUrl(teamLoginUrl, request).isEmpty();
        var desktop = fallback || desktopTeamPortal == null ? null : desktopTeamPortal.inspect(request);
        return new TeamPortal(teamPortalEnabled(), config.get(SystemConfigService.KEY_TEAM_PORTAL_URL),
            fallback || desktop != null, desktop);
    }

    private static String normalizeTeamLoginUrl(String url, HttpServletRequest request) {
        if (url == null || url.isBlank() || url.length() > 512) return "";
        try {
            URI uri = URI.create(url.trim());
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getPort() != 0 && uri.getPort() <= 65535
                    && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && !uri.getHost().replaceFirst("\\.$", "").equalsIgnoreCase(request.getServerName().replaceFirst("\\.$", ""))
                    && List.of("", "/", "/login").contains(uri.getRawPath())) {
                return uri.resolve("/login").toASCIIString();
            }
        } catch (IllegalArgumentException ignored) {
            // 与其他不符合要求的地址使用同一条错误提示。
        }
        return "";
    }

    @GetMapping
    public ApiResponse<Map<String, Object>> all(HttpServletRequest httpReq) {
        requireAdmin(httpReq);

        Map<String, Object> m = new LinkedHashMap<>(config.all());
        m.put("approvalModes", config.approvalModesForAdmin());
        m.put("teamFullAutoEnabled", config.teamFullAutoEnabled());

        m.put("guardDeny", nullSafe(config.get(CommandGuard.KEY_DENY)));
        m.put("guardAsk", nullSafe(config.get(CommandGuard.KEY_ASK)));
        m.put("guardAllow", nullSafe(config.get(CommandGuard.KEY_ALLOW)));

        // 模型密钥、SMTP 授权码与个人配置一律不通过系统设置回显，管理员也不例外。
        // mail.user_* 是每个账号的通知邮箱，属于用户数据，不应出现在通用设置响应里。
        m.keySet().removeIf(k -> k.startsWith("llm.key.")
            || "llm.api_key_enc".equals(k)
            || k.startsWith("llm.user.")
            || k.startsWith("free.llm.key.")
            || k.startsWith("agent.user.")
            || "mail.from_secret".equals(k)
            || k.startsWith("mail.user_")
            || k.startsWith(com.aiops.vm.VmService.POOL_DESCRIPTION_PREFIX));
        return ApiResponse.ok(m);
    }

    private static String nullSafe(String s) {
        return s == null ? "" : s;
    }

    public static class UpdateRequest {
        @Getter @Setter
        @NotBlank(message = "系统名称不能为空")
        @Size(max = 40, message = "系统名称最长 40 字")
        private String systemName;

        @Getter @Setter
        @Size(max = 20, message = "短名称最长 20 字")
        private String shortName;

        @Getter @Setter
        @Size(max = 8, message = "logo 最多 8 个字符")
        private String logoEmoji;

        @Getter @Setter
        private String logoType;
        @Getter @Setter
        private String approvalMode;
        @Getter @Setter
        private Boolean teamFullAutoEnabled;
        @Getter @Setter
        private String guardDeny;
        @Getter @Setter
        private String guardAsk;
        @Getter @Setter
        private String guardAllow;
        @Getter @Setter
        private Boolean autoChooseEnabled;
        @Getter @Setter
        private Integer autoChooseSeconds;
        @Getter @Setter
        private Boolean registrationEnabled;
        @Getter @Setter
        private Boolean registrationEmailVerify;

        // 轻堡垒机开关（默认关闭）
        @Getter @Setter
        private Boolean fortressRecording;
        @Getter @Setter
        private Boolean fortressLiveSessions;
        @Getter @Setter
        private Boolean fortressSessionLimits;
        @Getter @Setter
        private Integer fortressSessionMaxMinutes;
        @Getter @Setter
        private String fortressAllowedHours;
        @Getter @Setter
        private Boolean fortressAssetScope;
        @Getter @Setter
        private Boolean fortressSftp;

        public UpdateRequest() {
        }
    }

    /**
     * 把管理员的口语需求翻译成护栏规则候选。
     *
     * <p>只返回建议，不写入配置 —— 规则过宽会拦掉正常运维，必须由人看过再决定。
     */
    @PostMapping("/guard-rules/advise")
    public ApiResponse<com.aiops.ssh.GuardRuleAdvisor.Suggestion> adviseGuardRules(
            @RequestBody Map<String, String> body, HttpServletRequest httpReq) {
        SysUser operator = requireAdmin(httpReq);
        if (guardRuleAdvisor == null) {
            throw new BizException(503, "护栏助手不可用");
        }
        String requirement = body.get("requirement");
        var previous = LlmUserContext.current();
        try {
            LlmUserContext.set(operator.getId(), identity.isPlatformAdmin(operator));
            return ApiResponse.ok(guardRuleAdvisor.advise(requirement));
        } catch (IllegalArgumentException e) {
            throw new BizException(400, e.getMessage());
        } catch (IllegalStateException e) {
            throw new BizException(400, e.getMessage());
        } catch (RuntimeException e) {
            // 模型未配置 / 额度用尽等，直接把可读原因带给管理员
            throw new BizException(400, "生成规则失败：" + e.getMessage());
        } finally {
            LlmUserContext.restore(previous);
        }
    }

    @PostMapping
    public ApiResponse<Map<String, Object>> update(@RequestBody UpdateRequest req,
                                                   HttpServletRequest httpReq) {
        SysUser operator = requireAdmin(httpReq);
        boolean sharedWrite = config.personalMode() || req.getRegistrationEnabled() != null
            || req.getRegistrationEmailVerify() != null
            || req.getApprovalMode() != null || req.getTeamFullAutoEnabled() != null
            || req.getGuardDeny() != null || req.getGuardAsk() != null || req.getGuardAllow() != null;

        Map<String, String> values = new LinkedHashMap<>();
        putBrandingSettings(values, req);
        putGuardSettings(values, req);
        if (PermissionMode.FULL_AUTO.wire().equals(values.get(SystemConfigService.KEY_APPROVAL_MODE))) {
            fileVersions.requireGlobalProtection();
        }
        putFortressSettings(values, req);
        if (sharedWrite) {
            if (sharedSettingsPolicy == null) throw new BizException(503, "共享设置权限服务不可用");
            sharedSettingsPolicy.write(operator, () -> {
                boolean personal = "personal".equals(config.lockedValue(SystemConfigService.KEY_DEPLOYMENT_MODE));
                putRegistrationSettings(values, req, personal);
                if (personal && Boolean.TRUE.equals(req.getRegistrationEnabled())
                        && config.lockedValue(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY).isBlank()) {
                    values.put(PlatformAccountService.PERSONAL_SETTINGS_MANAGER_KEY, operator.getId().toString());
                }
                config.setAll(values);
            });
        } else {
            putRegistrationSettings(values, req, false);
            config.setAll(values);
        }
        if (!values.isEmpty()) {
            recordSettingAction(httpReq, "[设置操作] 修改系统设置：共 " + values.size() + " 项");
        }
        return all(httpReq);
    }

    /** 品牌：系统名、简称、Logo 类型与 emoji。 */
    private void putBrandingSettings(Map<String, String> values, UpdateRequest req) {
        if (req.getSystemName() != null && !req.getSystemName().isBlank()) {
            values.put(SystemConfigService.KEY_SYSTEM_NAME, req.getSystemName().trim());
        }
        if (req.getShortName() != null) {
            values.put(SystemConfigService.KEY_SHORT_NAME,
                req.getShortName().isBlank() ? "智维" : req.getShortName().trim());
        }
        if (req.getLogoEmoji() != null) {
            // 留空表示使用内置品牌图标，不再回落到某个 emoji
            values.put(SystemConfigService.KEY_LOGO_EMOJI, req.getLogoEmoji().trim());
        }
        if (req.getLogoType() != null && !req.getLogoType().isBlank()) {
            if (!"emoji".equals(req.getLogoType()) && !"image".equals(req.getLogoType())) {
                throw new BizException(400, "logo 类型只能是 emoji 或 image");
            }
            if ("image".equals(req.getLogoType())) {
                String f = config.get(SystemConfigService.KEY_LOGO_FILE);
                if (f == null || f.isBlank() || !storage.exists(f)) {
                    throw new BizException(400, "还没有上传 logo 图片，请先上传");
                }
            }
            values.put(SystemConfigService.KEY_LOGO_TYPE, req.getLogoType());
        }
    }

    /** 命令护栏：审批模式、三条规则表、结论卡自动选择。 */
    private void putGuardSettings(Map<String, String> values, UpdateRequest req) {
        if (req.getTeamFullAutoEnabled() != null) {
            if (config.personalMode()) {
                throw new BizException(400, "个人版无需配置团队版全自动放行总开关");
            }
            values.put(SystemConfigService.KEY_TEAM_FULL_AUTO_ENABLED,
                req.getTeamFullAutoEnabled() ? "true" : "false");
            if (Boolean.FALSE.equals(req.getTeamFullAutoEnabled())
                && (req.getApprovalMode() == null || req.getApprovalMode().isBlank())
                && config.globalPermissionMode() == PermissionMode.FULL_AUTO) {
                values.put(SystemConfigService.KEY_APPROVAL_MODE, PermissionMode.AUTO.wire());
            }
        }
        if (req.getApprovalMode() != null && !req.getApprovalMode().isBlank()) {
            PermissionMode parsed = PermissionMode.fromWire(req.getApprovalMode());
            if (parsed == null) {
                throw new BizException(400, "不支持的执行模式：" + req.getApprovalMode());
            }
            if (!config.personalMode() && parsed == PermissionMode.FULL_AUTO) {
                if (Boolean.FALSE.equals(req.getTeamFullAutoEnabled())) {
                    throw new BizException(400, "不能在关闭团队版「全自动完全放行」总开关的同时将其设为全局默认策略");
                }
                if (req.getTeamFullAutoEnabled() == null) {
                    values.put(SystemConfigService.KEY_TEAM_FULL_AUTO_ENABLED, "true");
                }
            }
            values.put(SystemConfigService.KEY_APPROVAL_MODE, parsed.wire());
        }
        if (req.getGuardDeny() != null) {
            values.put(CommandGuard.KEY_DENY, req.getGuardDeny().strip());
        }
        if (req.getGuardAsk() != null) {
            values.put(CommandGuard.KEY_ASK, req.getGuardAsk().strip());
        }
        if (req.getGuardAllow() != null) {
            values.put(CommandGuard.KEY_ALLOW, req.getGuardAllow().strip());
        }
        if (req.getAutoChooseEnabled() != null) {
            values.put(SystemConfigService.KEY_AUTO_CHOOSE_ENABLED,
                req.getAutoChooseEnabled() ? "true" : "false");
        }
        if (req.getAutoChooseSeconds() != null) {
            int seconds = req.getAutoChooseSeconds();
            if (seconds < 30 || seconds > 600) {
                throw new BizException(400, "自动选择等待时长需在 30–600 秒之间");
            }
            values.put(SystemConfigService.KEY_AUTO_CHOOSE_SECONDS, String.valueOf(seconds));
        }
    }

    /** 注册开关与邮箱验证。 */
    private void putRegistrationSettings(Map<String, String> values, UpdateRequest req, boolean personal) {
        if (req.getRegistrationEnabled() != null || req.getRegistrationEmailVerify() != null) {
            String enabledKey = personal ? SystemConfigService.KEY_PERSONAL_REGISTRATION_ENABLED
                : SystemConfigService.KEY_REGISTRATION_ENABLED;
            boolean enabled = req.getRegistrationEnabled() != null ? req.getRegistrationEnabled()
                : Boolean.parseBoolean(config.lockedValue(enabledKey));
            boolean verifyEmail = personal || (req.getRegistrationEmailVerify() != null
                ? req.getRegistrationEmailVerify()
                : Boolean.parseBoolean(config.lockedValue(SystemConfigService.KEY_REGISTRATION_EMAIL_VERIFY)));
            if (enabled && verifyEmail && (mail == null
                    || !Boolean.parseBoolean(config.lockedValue(SystemConfigService.KEY_MAIL_ENABLED))
                    || !mail.completeForWrite(Map.of()))) {
                throw new BizException(400, "开放注册需要邮箱验证，请先在邮件设置中补全 SMTP 配置、开启邮件服务并测试发送，再开启注册");
            }
        }
        if (req.getRegistrationEnabled() != null) {
            values.put(personal ? SystemConfigService.KEY_PERSONAL_REGISTRATION_ENABLED : SystemConfigService.KEY_REGISTRATION_ENABLED,
                req.getRegistrationEnabled() ? "true" : "false");
        }
        if (req.getRegistrationEmailVerify() != null) {
            values.put(SystemConfigService.KEY_REGISTRATION_EMAIL_VERIFY,
                req.getRegistrationEmailVerify() ? "true" : "false");
        }
    }

    /** 轻堡垒机：录像、并发会话、时长与允许时段、资产范围、SFTP。 */
    private void putFortressSettings(Map<String, String> values, UpdateRequest req) {
        if (req.getFortressRecording() != null) {
            values.put(SystemConfigService.KEY_FORTRESS_RECORDING,
                req.getFortressRecording() ? "true" : "false");
        }
        if (req.getFortressLiveSessions() != null) {
            values.put(SystemConfigService.KEY_FORTRESS_LIVE_SESSIONS,
                req.getFortressLiveSessions() ? "true" : "false");
        }
        if (req.getFortressSessionLimits() != null) {
            values.put(SystemConfigService.KEY_FORTRESS_SESSION_LIMITS,
                req.getFortressSessionLimits() ? "true" : "false");
        }
        if (req.getFortressSessionMaxMinutes() != null) {
            int minutes = req.getFortressSessionMaxMinutes();
            if (minutes < 0 || minutes > 1440) {
                throw new BizException(400, "单次终端最长时长需在 0–1440 分钟之间（0 表示不限制）");
            }
            values.put(SystemConfigService.KEY_FORTRESS_SESSION_MAX_MINUTES,
                String.valueOf(minutes));
        }
        if (req.getFortressAllowedHours() != null) {
            String raw = req.getFortressAllowedHours().trim();
            if (!raw.matches("\\d{1,2}-\\d{1,2}")) {
                throw new BizException(400, "允许时段格式应为 8-20，表示每天 8 点到 20 点");
            }
            String[] parts = raw.split("-");
            int startHour = Integer.parseInt(parts[0]);
            int endHour = Integer.parseInt(parts[1]);
            if (startHour < 0 || startHour > 23 || endHour < 1 || endHour > 24
                || startHour >= endHour) {
                throw new BizException(400, "允许时段需满足 0 ≤ 开始 < 结束 ≤ 24");
            }
            values.put(SystemConfigService.KEY_FORTRESS_ALLOWED_HOURS, startHour + "-" + endHour);
        }
        if (req.getFortressAssetScope() != null) {
            values.put(SystemConfigService.KEY_FORTRESS_ASSET_SCOPE,
                req.getFortressAssetScope() ? "true" : "false");
        }
        if (req.getFortressSftp() != null) {
            values.put(SystemConfigService.KEY_FORTRESS_SFTP,
                req.getFortressSftp() ? "true" : "false");
        }
    }

    /** 我的个人设置（登录即可）：只影响自己的 AI 调用。 */
    @GetMapping("/my")
    public ApiResponse<Map<String, Object>> my(HttpServletRequest req) {
        SysUser u = requireUser(req);
        Map<String, Object> m = new LinkedHashMap<>();
        // 展示给用户的必须是「按账号上限封顶后」的实际模式，
        // 否则被降权/限到 plan 的账号仍会显示 auto 和自动执行横幅。
        PermissionMode effective = config.permissionModeFor(u.getId());
        m.put("approvalMode", effective.wire());
        m.put("approvalModes", config.approvalModes());
        m.put("teamFullAutoEnabled", config.teamFullAutoEnabled());
        m.put("fullAutoAccess", buildFullAutoSummary(u));
        m.put("autoChooseEnabled", config.autoChooseEnabled());
        m.put("autoChooseSeconds", config.autoChooseSeconds());
        // 有效身份：个人版恒 false，前端不再把遗留 ADMIN 当特权
        m.put("isAdmin", identity.isPlatformAdmin(u));
        m.put("canWriteSharedSettings", sharedSettingsPolicy != null && sharedSettingsPolicy.canWrite(u));
        // 仅报告配置状态，不代表 SMTP 连通或测试邮件发送成功。
        m.put("platformCapabilities", Map.of(
            "managedEnabled", managedEnabled,
            "releaseEnabled", releaseEnabled,
            "mailEnabled", mail != null && mail.globallyEnabled(),
            "mailConfigured", mail != null && mail.configuration().complete()));
        String sub = config.get(SystemConfigService.userSubagentsKey(u.getId()));
        boolean subEnabled = "true".equalsIgnoreCase(sub == null ? "" : sub.trim());
        m.put("subagentsEnabled", subEnabled);
        Map<String, Object> subCfg = new LinkedHashMap<>();
        subCfg.put("enabled", subEnabled);
        subCfg.put("max", intSetting(u.getId(), "max", 1, 8, 4));
        subCfg.put("depth", intSetting(u.getId(), "depth", 0, 2, 0));
        subCfg.put("rounds", intSetting(u.getId(), "rounds", 2, 12, 4));
        subCfg.put("model", config.get(SystemConfigService.userSubagentsSettingKey(
            u.getId(), "model")));
        subCfg.put("autoModel", "true".equalsIgnoreCase(config.get(
            SystemConfigService.userSubagentsSettingKey(u.getId(), "autoModel")).trim()));
        subCfg.put("models", splitModels(config.get(
            SystemConfigService.userSubagentsSettingKey(u.getId(), "models"))));
        m.put("subagents", subCfg);
        return ApiResponse.ok(m);
    }

    /** 读一个用户级的整数配置并夹到合法区间。 */
    private int intSetting(Long userId, String name, int min, int max, int def) {
        try {
            int v = Integer.parseInt(config.get(
                SystemConfigService.userSubagentsSettingKey(userId, name)).trim());
            return Math.max(min, Math.min(max, v));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    /** 逗号分隔的模型名列表（去重保序、最多 20 个）。 */
    private static List<String> splitModels(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (String part : raw.split(",")) {
            String m = part.trim();
            if (!m.isEmpty() && !out.contains(m)) {
                out.add(m);
            }
            if (out.size() >= 20) {
                break;
            }
        }
        return out;
    }

    public static class MySubagentsRequest {
        @Getter @Setter
        private Boolean enabled;
        @Getter @Setter
        private Integer max;
        @Getter @Setter
        private Integer depth;
        @Getter @Setter
        private Integer rounds;
        @Getter @Setter
        private String model;
        @Getter @Setter
        private Boolean autoModel;
        @Getter @Setter
        private List<String> models;
    }

    /** 用户自己的子代理团队开关与参数（数量 / 递归层级 / 轮次 / 模型）。 */
    @PostMapping("/my/subagents")
    public ApiResponse<Map<String, Object>> updateMySubagents(
        @RequestBody MySubagentsRequest req, HttpServletRequest httpReq) {
        SysUser u = requireUser(httpReq);
        if (req == null) {
            throw new BizException(400, "缺少参数");
        }
        Map<String, String> values = new LinkedHashMap<>();
        if (req.getEnabled() != null) {
            values.put(SystemConfigService.userSubagentsKey(u.getId()),
                req.getEnabled() ? "true" : "false");
        }
        if (req.getMax() != null) {
            values.put(SystemConfigService.userSubagentsSettingKey(u.getId(), "max"),
                String.valueOf(clamp(req.getMax(), 1, 8)));
        }
        if (req.getDepth() != null) {
            values.put(SystemConfigService.userSubagentsSettingKey(u.getId(), "depth"),
                String.valueOf(clamp(req.getDepth(), 0, 2)));
        }
        if (req.getRounds() != null) {
            values.put(SystemConfigService.userSubagentsSettingKey(u.getId(), "rounds"),
                String.valueOf(clamp(req.getRounds(), 2, 12)));
        }
        if (req.getModel() != null) {
            String model = req.getModel().trim();
            if (model.length() > 120) {
                throw new BizException(400, "模型名过长");
            }
            values.put(SystemConfigService.userSubagentsSettingKey(u.getId(), "model"), model);
        }
        if (req.getAutoModel() != null) {
            values.put(SystemConfigService.userSubagentsSettingKey(u.getId(), "autoModel"),
                req.getAutoModel() ? "true" : "false");
        }
        if (req.getModels() != null) {
            List<String> picked = new ArrayList<>();
            for (String raw : req.getModels()) {
                String m = raw == null ? "" : raw.trim();
                if (m.isEmpty()) {
                    continue;
                }
                if (m.length() > 120) {
                    throw new BizException(400, "模型名过长");
                }
                if (m.indexOf(',') >= 0) {
                    throw new BizException(400, "模型名不能包含逗号");
                }
                if (!picked.contains(m)) {
                    picked.add(m);
                }
                if (picked.size() >= 20) {
                    break;
                }
            }
            values.put(SystemConfigService.userSubagentsSettingKey(u.getId(), "models"),
                String.join(",", picked));
        }
        if (values.isEmpty()) {
            throw new BizException(400, "没有要保存的设置");
        }
        config.setAll(values);
        recordSettingAction(httpReq, "[设置操作] 修改子代理设置：共 " + values.size() + " 项");
        return my(httpReq);
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    public static class MyApprovalModeRequest {
        @Getter @Setter
        private String approvalMode;
    }

    @GetMapping("/my/file-protection")
    public ApiResponse<com.aiops.version.FileVersionService.ProtectionCheck> fileProtection(HttpServletRequest req) {
        return ApiResponse.ok(fileVersions.checkProtection(requireUser(req)));
    }

    @PostMapping("/my/approval-mode")
    public ApiResponse<Map<String, Object>> updateMyApprovalMode(
        @RequestBody MyApprovalModeRequest req, HttpServletRequest httpReq) {
        SysUser u = requireUser(httpReq);
        PermissionMode m = PermissionMode.fromWire(req.getApprovalMode());
        if (m == null) {
            throw new BizException(400, "不支持的执行模式：" + req.getApprovalMode());
        }
        // 管理员天花板：普通用户不能把自己调到上限之上
        PermissionMode max = PermissionMode.fromWire(u.getMaxPermissionMode());
        if (m == PermissionMode.FULL_AUTO) {
            if (config.personalMode()) {
                if (max != null && max.strength() < PermissionMode.AUTO.strength()) {
                    throw new BizException(403,
                        "你的账号最多允许「" + max.wire() + "」，暂不可开启全自动完全放行");
                }
            } else {
                if (!config.teamFullAutoEnabled()) {
                    throw new BizException(403,
                        "团队版默认关闭「全自动完全放行」，请联系平台管理员在「用户权限」开启总开关");
                }
                if (!identity.isPlatformAdmin(u)) {
                    boolean globalDefaultAllows = config.globalPermissionMode() == PermissionMode.FULL_AUTO
                        && (max == null || max.strength() >= PermissionMode.AUTO.strength());
                    boolean granted = globalDefaultAllows || (max == PermissionMode.FULL_AUTO
                        && (fullAutoAccess == null || fullAutoAccess.hasActiveGrant(u.getId())));
                    if (!granted) {
                        throw new BizException(403,
                            "团队版「全自动完全放行」需要平台管理员审批通过后才能使用，请先提交权限申请");
                    }
                }
            }
        } else {
            // 只有真正的平台管理员不受个人上限约束；个人版一律受自己账号的上限约束
            if (!identity.isPlatformAdmin(u) && max != null && m.strength() > max.strength()) {
                throw new BizException(403,
                    "你的账号最多允许「" + max.wire() + "」，请联系管理员提升权限");
            }
        }
        if (m == PermissionMode.FULL_AUTO) {
            var protection = fileVersions.checkProtection(u);
            if (!protection.ready()) throw new BizException(409, protection.message());
        }
        config.set(SystemConfigService.userApprovalModeKey(u.getId()), m.wire());
        recordSettingAction(httpReq, "[设置操作] 个人执行模式改为 " + m.wire());
        return my(httpReq);
    }

    private Map<String, Object> buildFullAutoSummary(SysUser u) {
        if (fullAutoAccess != null) {
            return fullAutoAccess.summaryFor(u);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        boolean personal = config.personalMode();
        boolean teamEnabled = config.teamFullAutoEnabled();
        boolean isAdmin = identity.isPlatformAdmin(u);
        PermissionMode max = PermissionMode.fromWire(u.getMaxPermissionMode());
        boolean globalFullAuto = !personal && teamEnabled
            && config.globalPermissionMode() == PermissionMode.FULL_AUTO
            && (max == null || max.strength() >= PermissionMode.AUTO.strength());
        boolean allowed = personal
            ? (max == null || max.strength() >= PermissionMode.AUTO.strength())
            : (teamEnabled && (isAdmin || globalFullAuto || max == PermissionMode.FULL_AUTO));
        m.put("personalMode", personal);
        m.put("teamEnabled", teamEnabled);
        m.put("allowed", allowed);
        m.put("requiresApproval", !personal && !isAdmin && !globalFullAuto);
        m.put("activeGrant", null);
        m.put("pendingRequest", null);
        return m;
    }

    /** 设置类操作留痕。审计失败不能把已经保存成功的设置回滚，也不能让接口报错。 */
    private void recordSettingAction(HttpServletRequest req, String action) {
        try {
            SysUser u = requireUser(req);
            audit.record(null, u.getUsername(), action, CommandAudit.SOURCE_SYSTEM,
                true, null, null, null, null, 0);
        } catch (RuntimeException e) {
            // 已保存的设置不受影响；审计缺失由运维日志兜底
        }
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    /**
     * 系统设置写入口。
     *
     * <p>个人版：本机面板设置由任一已启用账号管理（没有角色概念）。
     * 团队版：只由平台管理员管理。
     */
    private SysUser requireAdmin(HttpServletRequest req) {
        SysUser u = requireUser(req);
        if (!identity.canManagePanelSettings(u)) {
            throw new BizException(403, "只有管理员可以操作系统设置");
        }
        return u;
    }
}
