package com.aiops.auth;

import lombok.Getter;
import lombok.Setter;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.security.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 登录、注册接口和「当前登录的是谁」接口。 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService authService;
    private final CaptchaService captchaService;
    private final com.aiops.security.TokenRevocationService revocations;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.ops.terminal.TerminalWebSocketHandler terminals;
    @org.springframework.beans.factory.annotation.Value("${AIOPS_TEAM_WORKSPACE:false}")
    private boolean teamWorkspace;

    public AuthController(AuthService authService, CaptchaService captchaService,
                          com.aiops.security.TokenRevocationService revocations) {
        this.authService = authService;
        this.captchaService = captchaService;
        this.revocations = revocations;
    }

    /** 个人版恒为 admin=false：遗留 ADMIN 数据不能变成界面上的特权身份。 */
    public record WebAuthResult(String username, String nickname, boolean admin) {}

    /** 注册页的算式验证码：返回一道四则运算题。按来源限流，防脚本刷。 */
    @GetMapping("/captcha")
    public ApiResponse<CaptchaService.ChallengeView> captcha(HttpServletRequest httpReq) {
        String ip = authService.clientIp(httpReq.getRemoteAddr(), httpReq.getHeader("X-Forwarded-For"));
        return ApiResponse.ok(captchaService.issue(ip));
    }

    public static class CaptchaVerifyRequest {
        @Getter @Setter
        private String id;
        @Getter @Setter
        private String answer;
    }

    /**
     * 提交答案。答对返回一次性 token，发邮箱验证码时必须带上。
     *
     * <p>返回 400 而不是让前端自己判断：答案对不对只有服务端知道。
     */
    @PostMapping("/captcha/verify")
    public ApiResponse<CaptchaService.Pass> verifyCaptcha(@RequestBody CaptchaVerifyRequest req) {
        if (req.getAnswer() == null || req.getAnswer().isBlank()) {
            throw new BizException(400, "请填写验证码答案");
        }
        CaptchaService.Pass pass = captchaService.verify(req.getId(), req.getAnswer());
        if (pass == null) {
            throw new BizException(400, "答案不正确，请刷新后重试");
        }
        return ApiResponse.ok(pass);
    }

    @PostMapping("/login")
    public ApiResponse<WebAuthResult> login(
        @Valid @RequestBody AuthService.LoginRequest req,
        HttpServletRequest httpReq,
        jakarta.servlet.http.HttpServletResponse res) {
        // 带上来源地址：账号维度与 IP 维度两把锁，后者挡「一个弱口令轮流试很多账号」
        String ip = authService.clientIp(httpReq.getRemoteAddr(),
            httpReq.getHeader("X-Forwarded-For"));
        AuthService.LoginResult result = authService.login(req, ip, userAgent(httpReq));
        res.setHeader("Cache-Control", "no-store");
        setTokenCookie(httpReq, res, result.getToken());
        return ApiResponse.ok(new WebAuthResult(result.getUsername(), result.getNickname(), result.isAdmin()));
    }

    /** Explicit bearer-token login for non-browser API clients. */
    @PostMapping("/token")
    public ApiResponse<AuthService.LoginResult> token(@Valid @RequestBody AuthService.LoginRequest req,
            HttpServletRequest httpReq, jakarta.servlet.http.HttpServletResponse res) {
        String ip = authService.clientIp(httpReq.getRemoteAddr(), httpReq.getHeader("X-Forwarded-For"));
        res.setHeader("Cache-Control", "no-store");
        return ApiResponse.ok(authService.login(req, ip, userAgent(httpReq)));
    }

    @PostMapping("/register")
    public ApiResponse<WebAuthResult> register(
        @Valid @RequestBody AuthService.RegisterRequest req,
        HttpServletRequest httpReq,
        jakarta.servlet.http.HttpServletResponse res) {
        String ip = authService.clientIp(httpReq.getRemoteAddr(),
            httpReq.getHeader("X-Forwarded-For"));
        AuthService.RegisterResult result = authService.register(req, ip);
        res.setHeader("Cache-Control", "no-store");
        setTokenCookie(httpReq, res, result.getToken());
        return ApiResponse.ok(new WebAuthResult(result.getUsername(), result.getNickname(), result.isAdmin()));
    }

    /**
     * 把令牌写进 HttpOnly Cookie。
     *
     * <p>前端不再把它放进 localStorage —— 页面上的脚本即使执行了也读不到令牌。
     * Secure 按实际协议决定：本地 http 开发也要能登进去。
     */
    private void setTokenCookie(HttpServletRequest req, jakarta.servlet.http.HttpServletResponse res,
                                String token) {
        if (token == null || token.isBlank()) {
            return;
        }
        org.springframework.http.ResponseCookie cookie = org.springframework.http.ResponseCookie
            .from(AuthInterceptor.tokenCookieName(teamWorkspace), token)
            .httpOnly(true)
            .secure(isHttps(req))
            .sameSite("Lax")
            .path(AuthInterceptor.cookiePath(teamWorkspace))
            .maxAge(java.time.Duration.ofSeconds(authService.tokenTtlSeconds()))
            .build();
        res.addHeader(org.springframework.http.HttpHeaders.SET_COOKIE, cookie.toString());
    }

    /** 登出：清掉 Cookie。放在公开路径里，令牌已过期时也能正常退出。 */
    @PostMapping("/logout")
    public ApiResponse<Void> logout(HttpServletRequest req,
                                    jakarta.servlet.http.HttpServletResponse res) {
        String header = req.getHeader("Authorization");
        String bearerSession = null;
        if (header != null && header.startsWith("Bearer ")) {
            bearerSession = revocations.revoke(header.substring(7));
            closeTerminals(bearerSession);
        }
        String cookieToken = AuthInterceptor.cookieToken(req, teamWorkspace);
        if (cookieToken != null) {
            String cookieSession = revocations.revoke(cookieToken);
            if (!java.util.Objects.equals(bearerSession, cookieSession)) closeTerminals(cookieSession);
        }
        org.springframework.http.ResponseCookie cookie = org.springframework.http.ResponseCookie
            .from(AuthInterceptor.tokenCookieName(teamWorkspace), "")
            .httpOnly(true)
            .secure(isHttps(req))
            .sameSite("Lax")
            .path(AuthInterceptor.cookiePath(teamWorkspace))
            .maxAge(0)
            .build();
        res.addHeader(org.springframework.http.HttpHeaders.SET_COOKIE, cookie.toString());
        return ApiResponse.ok(null);
    }

    private void closeTerminals(String fingerprint) {
        if (fingerprint != null && terminals != null) terminals.closeForSession(fingerprint);
    }

    private static boolean isHttps(HttpServletRequest req) {
        // 只采信容器解析后的结果。application.yaml 已启用 forward-headers-strategy=native，
        // 反向代理传来的 X-Forwarded-Proto 会由 Tomcat 在可信代理链上处理；
        // 直接读原始头会让对外直连的客户端伪造协议，影响 Secure Cookie 与 HSTS 判定。
        return req.isSecure();
    }

    public static class EmailCodeRequest {
        @Getter @Setter
        private String inviteCode;
        @Getter @Setter
        private String email;
        @Getter @Setter
        private String captchaToken;
    }

    /** 注册页发送邮箱验证码：先消费验证码凭证，通过才发信。 */
    @PostMapping("/email-code")
    public ApiResponse<java.util.Map<String, Object>> emailCode(
        @RequestBody EmailCodeRequest req) {
        if (!captchaService.consumePass(req.getCaptchaToken())) {
            throw new BizException(400, "请先完成验证码校验");
        }
        authService.sendRegisterEmailCode(req.getEmail(), req.getInviteCode());
        return ApiResponse.ok(java.util.Map.of("sent", true));
    }

    public static class ResetCodeRequest {
        @Getter @Setter
        private String account;
    }

    public static class ResetPasswordRequest {
        @Getter @Setter
        private String account;
        @Getter @Setter
        private String code;
        @Getter @Setter
        private String newPassword;
    }

    /** 找回密码：发送重置验证码。 */
    @PostMapping("/reset-code")
    public ApiResponse<java.util.Map<String, Object>> resetCode(
        @RequestBody ResetCodeRequest req,
        HttpServletRequest httpReq) {
        // 与登录同一口径识别来源：找回密码发信按 IP 限流，防邮件轰炸
        String ip = authService.clientIp(httpReq.getRemoteAddr(),
            httpReq.getHeader("X-Forwarded-For"));
        authService.sendResetCode(req.getAccount(), ip);
        return ApiResponse.ok(java.util.Map.of("sent", true));
    }

    /** 找回密码：用验证码重置。 */
    @PostMapping("/reset-password")
    public ApiResponse<java.util.Map<String, Object>> resetPassword(
        @RequestBody ResetPasswordRequest req, HttpServletRequest httpReq) {
        String ip = authService.clientIp(httpReq.getRemoteAddr(),
            httpReq.getHeader("X-Forwarded-For"));
        authService.resetPassword(req.getAccount(), req.getCode(), req.getNewPassword(), ip);
        return ApiResponse.ok(java.util.Map.of("ok", true));
    }

    @GetMapping("/me")
    public ApiResponse<AuthService.MeResult> me(HttpServletRequest req) {
        String username = (String) req.getAttribute(AuthInterceptor.ATTR_USERNAME);
        // 昵称取库里的真实值：以前这里硬编码成账号名，
        // 而 /api/users/me 返回的是真昵称 —— 同一个用户在两个接口有两个昵称，
        // 页面头部显示 "admin" 而不是 "系统管理员"。
        String nickname = username;
        try {
            nickname = authService.nicknameOf(username);
        } catch (RuntimeException e) {
            // 查不到就退回账号名，不因为一个昵称让整个 /me 失败
        }
        return ApiResponse.ok(new AuthService.MeResult(username, nickname));
    }

    /**
     * 取 User-Agent 原文。
     *
     * <p>截到 400 字符：UA 本身可以任意长（有的客户端会塞整段 JSON 进来），
     * 而 {@code LoginLog} 的列宽是 255，写入时再截一次——这里先挡一道，
     * 免得把几百 KB 的请求头一路带进日志服务。
     */
    private static String userAgent(HttpServletRequest req) {
        String ua = req.getHeader("User-Agent");
        if (ua == null) {
            return null;
        }
        String t = ua.trim();
        return t.length() > 400 ? t.substring(0, 400) : t;
    }
}
