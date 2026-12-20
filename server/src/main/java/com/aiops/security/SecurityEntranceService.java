package com.aiops.security;

import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.user.IdentityPolicy;
import com.aiops.user.SysUser;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 面板安全入口（基于加密入口许可 Cookie 的登录前置保护）。
 *
 * <p>目标：只让知道入口路径的人看到登录页与认证接口。入口不是替代登录 ——
 * 访问入口只建立一个「入口许可」{@code HttpOnly} Cookie，之后仍然是正常的
 * Cookie/JWT 登录；没有许可时，登录页、注册、找回密码与认证接口一律 404。
 *
 * <p>核心安全设计：
 * <ul>
 *   <li>Cookie 里放的是 SecurityService 用 AES-GCM 加密的「入口签名」，不是 base64 明文路径；</li>
 *   <li>入口配置变更（改路径/关闭/重开）后旧 Cookie 自动失效；</li>
 *   <li>保留路径、编码穿越、带斜杠等一律视为非法；</li>
 *   <li>默认关闭，已有安装不会因为升级突然被挡住。</li>
 * </ul>
 *
 * <p>恢复方式（不提供任何匿名 HTTP 后门）：用启动参数覆盖配置，
 * 见 {@link #RESTORE_PROPERTY}。
 */
@Service
public class SecurityEntranceService {

    /** 启动参数 / 环境变量：重置入口（下次启动时写回库并记录审计）。 */
    public static final String RESTORE_PROPERTY = "aiops.security-entrance.reset";
    /** 入口 Cookie 名。 */
    public static final String COOKIE = "AIOPS_ENTRANCE";
    @org.springframework.beans.factory.annotation.Value("${AIOPS_TEAM_WORKSPACE:false}")
    private boolean teamWorkspace;

    private String entranceCookieName() {
        return teamWorkspace ? "AIOPS_TEAM_ENTRANCE" : COOKIE;
    }
    /** 配置键：当前入口路径（空 = 未启用）。只存路径本身，不含前导斜杠。 */
    public static final String KEY_ENTRANCE = "system.security_entrance";
    /**
     * 入口版本号：每次设置/修改都换一个随机值。
     *
     * <p>只绑定路径不够 —— 关掉再开同一路径、或改成别的再改回来时，旧 Cookie
     * 会重新变得有效。版本号让「每次设置」都是一次性的，旧许可永久失效。
     */
    public static final String KEY_VERSION = "system.security_entrance_version";
    /** 许可有效期（秒）：默认 7 天，过期需重新走一次入口。 */
    private static final long GRANT_TTL_SECONDS = 7L * 24 * 3600;

    /** 入口路径规则：2~32 位，字母开头，只允许字母数字和 - ，不能与前端路由重名。 */
    private static final Pattern VALID = Pattern.compile("^[A-Za-z][A-Za-z0-9-]{1,31}$");
    /** 保留路径：前端路由、静态资源、API 与常见文件名。 */
    private static final Set<String> RESERVED = Set.of(
        "api", "assets", "public", "login", "register", "reset-password", "error",
        "overview", "diagnose", "experts", "memory", "inspection", "inspection-policies",
        "schedules", "script-library", "hosts", "host-detail", "alerts", "databases",
        "containers", "vms", "apps", "websites", "monitor", "monitor-wall", "database-wall", "firewall", "disks", "processes",
        "ssh-management", "service-management", "file-share", "host-exec", "terminal", "toolbox", "audit",
        "settings", "model-settings", "users", "permissions", "punishments", "deploy-grants",
        "platform", "security", "analytics", "models", "welcome", "more", "notices",
        "notifications", "teams", "team-overview", "team-edition", "approvals", "groups", "clusters",
        "terminal-sessions", "favicon.ico", "index.html", "admin",
        "ping", "ready", "actuator", "ws", "robots.txt"
    );

    private final SystemConfigService config;
    private final SecurityService crypto;
    private final IdentityPolicy identity;
    @Autowired
    private com.aiops.repo.UserRepositories.UserRepo users;
    @Autowired
    private TokenRevocationService revocations;
    @Autowired(required = false)
    private com.aiops.audit.AuditQueryService audit;

    public SecurityEntranceService(SystemConfigService config, SecurityService crypto,
                                   @Autowired(required = false) IdentityPolicy identity) {
        this.config = config;
        this.crypto = crypto;
        this.identity = identity;
    }

    /** 当前入口（未启用返回空串）。 */
    public String currentEntrance() {
        String v = config.get(KEY_ENTRANCE);
        return v == null ? "" : v.trim();
    }

    public boolean enabled() {
        return !currentEntrance().isEmpty();
    }

    // ==================== 设置 ====================

    /**
     * 谁能改全局入口：个人版任一启用账号（本机面板设置）；团队版只由平台管理员。
     */
    public void requireCanManage(SysUser user) {
        if (user == null || !Integer.valueOf(1).equals(user.getStatus())) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        boolean allowed = identity != null
            ? identity.canManagePanelSettings(user)
            : SysUser.ROLE_ADMIN.equals(user.getRole());
        if (!allowed) {
            throw new BizException(403, "只有管理员可以修改面板入口");
        }
    }

    /**
     * 设置入口。空串表示关闭。
     *
     * @return 规范化后的入口（关闭时为空）
     */
    public String set(SysUser operator, String raw) {
        requireCanManage(operator);
        return writeConfiguration(raw);
    }

    /** 仅供本机启动参数恢复使用，不对 HTTP 暴露。 */
    public void restoreAtStartup(String raw) {
        String value = "off".equalsIgnoreCase(raw) || "false".equalsIgnoreCase(raw) ? "" : raw;
        writeConfiguration(value);
        if (audit != null) {
            audit.record(null, "system", "[安全入口] 通过本机启动参数恢复入口", "SYSTEM",
                true, null, null, null, null, 0);
        }
    }

    private String writeConfiguration(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty() || value.equals("/")) {
            java.util.Map<String, String> values = new java.util.LinkedHashMap<>();
            values.put(KEY_ENTRANCE, "");
            // 关闭时同样换版本：即便之后用同一路径重开，旧 Cookie 也不会复活
            values.put(KEY_VERSION, newVersion());
            config.setAll(values);
            return "";
        }
        String normalized = validate(value);
        // 路径与版本号一起写：版本号每次都是新的随机值，旧许可随即作废
        java.util.Map<String, String> values = new java.util.LinkedHashMap<>();
        values.put(KEY_ENTRANCE, normalized);
        values.put(KEY_VERSION, newVersion());
        config.setAll(values);
        return normalized;
    }

    public static String newVersion() {
        byte[] raw = new byte[16];
        new java.security.SecureRandom().nextBytes(raw);
        return java.util.HexFormat.of().formatHex(raw);
    }

    private String currentVersion() {
        String v = config.get(KEY_VERSION);
        return v == null ? "" : v.trim();
    }

    /** 校验并规范化入口路径：去掉前导斜杠，拒绝保留名与编码字符。 */
    public static String validate(String raw) {
        String v = raw.trim();
        if (v.startsWith("/")) {
            v = v.substring(1);
        }
        if (v.endsWith("/")) {
            v = v.substring(0, v.length() - 1);
        }
        if (v.isEmpty()) {
            throw new BizException(400, "入口路径不能为空；如需关闭请选择「清除入口」");
        }
        // 编码穿越与控制字符一律拒绝，不做「先解码再判断」
        if (v.contains("/") || v.contains("\\") || v.contains("%") || v.contains("..")
            || v.chars().anyMatch(Character::isWhitespace) || v.chars().anyMatch(c -> c < 0x21)) {
            throw new BizException(400, "入口路径只能是字母、数字和短横线，不能含斜杠或编码字符");
        }
        if (!VALID.matcher(v).matches()) {
            throw new BizException(400, "入口路径需 2~32 位，以字母开头，只允许字母、数字和短横线");
        }
        if (RESERVED.contains(v.toLowerCase(Locale.ROOT))) {
            throw new BizException(400, "这个路径已被系统页面占用，请换一个");
        }
        return v;
    }

    // ==================== 访问校验 ====================

    /**
     * 这个请求是否允许继续（只看「入口许可」）。
     *
     * <p>入口未启用时恒 true。已登录用户不因入口变更被踢下线：登录态由正常
     * JWT/Cookie 校验，入口只控制「能不能看到登录入口」。
     */
    public boolean permits(HttpServletRequest req) {
        String entrance = currentEntrance();
        if (entrance.isEmpty()) {
            return true;
        }
        // 访问正确入口路径：发放许可 Cookie，允许继续
        if (isEntrancePath(req.getRequestURI(), entrance)) {
            markGranted(req, entrance);
            return true;
        }
        // 带上有效许可：允许
        if (grantValid(req, entrance)) {
            return true;
        }
        return authenticated(req);
    }

    /** 入口不能用一个伪造 Authorization 头绕过；完整复核登录状态。 */
    private boolean authenticated(HttpServletRequest req) {
        if (users == null || revocations == null) return false;
        String header = req.getHeader("Authorization");
        String token = header != null && header.startsWith("Bearer ")
            ? header.substring(7) : AuthInterceptor.cookieToken(req, teamWorkspace);
        if (token == null || token.isBlank()) return false;
        SecurityService.VerifiedToken verified = crypto.verifyFull(token);
        if (verified == null || revocations.isRevoked(token)) return false;
        SysUser user = users.findByUsername(verified.username()).orElse(null);
        return user != null && Integer.valueOf(1).equals(user.getStatus())
            && (user.getPwdVersion() == null ? 0 : user.getPwdVersion()) == verified.pwdVersion();
    }

    /** 当前请求是否正好是入口路径。 */
    public static boolean isEntrancePath(String uri, String entrance) {
        if (uri == null || entrance == null || entrance.isEmpty()) {
            return false;
        }
        String p = uri;
        if (p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return ("/" + entrance).equals(p);
    }

    /** 写入入口许可 Cookie（HttpOnly + SameSite=Strict + 随 HTTPS 加 Secure）。 */
    public void markGranted(HttpServletRequest req, String entrance) {
        long expiresAt = System.currentTimeMillis() / 1000 + GRANT_TTL_SECONDS;
        String token = crypto.encrypt(grantPayload(entrance, expiresAt));
        Cookie cookie = new Cookie(entranceCookieName(), token);
        cookie.setHttpOnly(true);
        cookie.setPath(AuthInterceptor.cookiePath(teamWorkspace));
        cookie.setSecure(req.isSecure());
        cookie.setMaxAge((int) GRANT_TTL_SECONDS);
        // SameSite 不能通过 Cookie API 设置，用响应头补（与登录 Cookie 一致）
        req.setAttribute(ATTR_GRANT_COOKIE, cookie);
    }

    /** 由拦截器把待写 Cookie 落到响应头。 */
    public static final String ATTR_GRANT_COOKIE = "aiops.entranceGrantCookie";

    /** 页面入口和设置保存共用同一份 Cookie 属性。 */
    public static void flushGrant(HttpServletRequest req, HttpServletResponse res) {
        Object pending = req.getAttribute(ATTR_GRANT_COOKIE);
        if (!(pending instanceof Cookie cookie) || res.isCommitted()) return;
        res.addHeader("Set-Cookie", cookie.getName() + "=" + cookie.getValue()
            + "; Path=" + cookie.getPath() + "; Max-Age=" + cookie.getMaxAge() + "; HttpOnly; SameSite=Strict"
            + (cookie.getSecure() ? "; Secure" : ""));
        req.removeAttribute(ATTR_GRANT_COOKIE);
    }

    /**
     * 许可 Cookie 是否仍然有效。
     *
     * <p>内容里绑定了当前入口路径：入口被改掉、关闭后重开、或换了别的路径，
     * 旧 Cookie 都会解密失败或与当前入口不一致，从而失效。
     */
    public boolean grantValid(HttpServletRequest req, String entrance) {
        String raw = cookieValue(req, entranceCookieName());
        if (raw == null || raw.isEmpty()) {
            return false;
        }
        try {
            String plain = crypto.decrypt(raw);
            // 载荷格式：v1|<入口>|<版本号>|<过期时间戳>
            String[] parts = plain.split("\\|", -1);
            if (parts.length != 4 || !"v1".equals(parts[0])) {
                return false;
            }
            if (!entrance.equals(parts[1])) {
                return false;
            }
            String version = currentVersion();
            if (version.isEmpty() || !version.equals(parts[2])) {
                // 入口换过版本（改路径、关闭、重开）→ 旧许可永久失效
                return false;
            }
            long expiresAt = Long.parseLong(parts[3]);
            return System.currentTimeMillis() / 1000 < expiresAt;
        } catch (RuntimeException e) {
            // 密文坏了/密钥换了/被篡改：当作无效，而不是抛错
            return false;
        }
    }

    private String grantPayload(String entrance, long expiresAt) {
        return "v1|" + entrance + "|" + currentVersion() + "|" + expiresAt;
    }

    private static String cookieValue(HttpServletRequest req, String name) {
        Cookie[] cookies = req.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie c : cookies) {
            if (name.equals(c.getName())) {
                return c.getValue();
            }
        }
        return null;
    }

    /** 供测试与前端展示：完整入口地址（不含协议与主机）。 */
    public String entrancePath() {
        String e = currentEntrance();
        return e.isEmpty() ? "" : "/" + e;
    }

    /** 明文按 UTF-8 编码后再比较，避免不同 JDK 默认字符集差异。 */
    static boolean sameText(String a, String b) {
        return a != null && b != null
            && java.util.Arrays.equals(a.getBytes(StandardCharsets.UTF_8),
                                       b.getBytes(StandardCharsets.UTF_8));
    }
}
