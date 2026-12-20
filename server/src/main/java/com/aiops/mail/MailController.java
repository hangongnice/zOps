package com.aiops.mail;

import lombok.Getter;
import lombok.Setter;

import com.aiops.common.ApiResponse;
import com.aiops.common.BizException;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.security.SecurityService;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** 邮件通知：面板管理者配置 SMTP，用户配置收件地址。 */
@RestController
@RequestMapping("/api/mail")
public class MailController {
    /**
     * 有效平台身份：个人版没有管理员，遗留 ADMIN/OWNER 数据不产生特权。
     *
     * <p>可选注入：单测直接 new 出来时不装配，按「团队版真实角色」处理。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.aiops.user.IdentityPolicy identity;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.user.SharedSettingsPolicy sharedSettingsPolicy;

    private boolean canManageMail(com.aiops.user.SysUser u) {
        return identity != null
            ? identity.canManagePanelSettings(u)
            : (u != null && Integer.valueOf(1).equals(u.getStatus())
                && com.aiops.user.SysUser.ROLE_ADMIN.equals(u.getRole()));
    }


    private static final Pattern EMAIL =
        Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    private final SystemConfigService config;
    private final MailService mail;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.aiops.security.DistributedRateLimiter testLimiter = new com.aiops.security.InMemoryRateLimiter(128,4096,0);

    private void testMail(SysUser user, String address) {
        if (address == null || address.length() > 254 || !address.matches("^[^@,;\\s]+@[^@,;\\s]+[.][^@,;\\s]+$"))
            throw new BizException(400, "请填写单个有效邮箱");
        if (!testLimiter.tryAcquire("mail:test:" + user.getId(),System.currentTimeMillis(),
                new com.aiops.security.DistributedRateLimiter.Window(60000, 3)))
            throw new BizException(429, "测试发送过于频繁，请稍后再试");
        mail.sendTest(address);
    }
    private final SecurityService security;
    private final UserRepositories.UserRepo userRepo;

    public MailController(SystemConfigService config, MailService mail,
                          SecurityService security, UserRepositories.UserRepo userRepo) {
        this.config = config;
        this.mail = mail;
        this.security = security;
        this.userRepo = userRepo;
    }

    public static class AdminConfigRequest {
        @Getter @Setter
        private Boolean enabled;
        @Getter @Setter
        private String smtpHost;
        @Getter @Setter
        private String smtpPort;
        @Getter @Setter
        private String smtpSsl;
        @Getter @Setter
        private String fromAddress;
        @Getter @Setter
        private String secret;
        @Getter @Setter
        private String defaultRecipient;
        @Getter
        private String codeSubject;
        @Getter
        private String codeBody;

        public void setCodeSubject(String value) { codeSubject = value; }
        public void setCodeBody(String value) { codeBody = value; }
    }

    public static class MyConfigRequest {
        @Getter @Setter
        private Boolean enabled;
        @Getter @Setter
        private String address;
        @Getter
        private java.util.List<String> events;

        public void setEvents(java.util.List<String> value) { events = value; }
    }

    public static class TestRequest {
        @Getter @Setter
        private String to;
    }

    @GetMapping("/config")
    public ApiResponse<Map<String, Object>> adminConfig(HttpServletRequest req) {
        requireMailManager(req);
        MailConfiguration c = mail.configuration();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", mail.globallyEnabled());
        m.put("smtpHost", c.host());
        m.put("smtpPort", c.port());
        m.put("smtpSsl", c.ssl());
        m.put("fromAddress", c.fromAddress());
        // 授权码永不回传明文，只告诉界面「已经设置过」
        m.put("secretSet", !c.secret().isBlank());
        m.put("defaultRecipient", c.defaultRecipient());
        if (!config.personalMode()) {
            m.put("codeSubject", config.get(SystemConfigService.KEY_MAIL_CODE_SUBJECT));
            m.put("codeBody", config.get(SystemConfigService.KEY_MAIL_CODE_BODY));
        }
        return ApiResponse.ok(m);
    }

    @PostMapping("/config")
    public ApiResponse<Map<String, Object>> saveAdminConfig(
        @RequestBody AdminConfigRequest req, HttpServletRequest httpReq) {
        requireMailManager(httpReq);
        requireSharedWrite(httpReq);

        Map<String, String> values = new LinkedHashMap<>();
        boolean hasCodeTemplate = req.getCodeSubject() != null || req.getCodeBody() != null;
        if (hasCodeTemplate) {
            if (req.getCodeSubject() != null) {
                String subject = req.getCodeSubject().trim();
                if (subject.isEmpty() || subject.length() > 200 || subject.contains("\r") || subject.contains("\n")) {
                    throw new BizException(400, "邮件主题需为 1–200 个字符且不能换行");
                }
                values.put(SystemConfigService.KEY_MAIL_CODE_SUBJECT, subject);
            }
            if (req.getCodeBody() != null) {
                String body = req.getCodeBody().trim();
                if (!body.contains("{code}") || body.length() > 10000) {
                    throw new BizException(400, "邮件正文必须包含 {code}，且不超过 10000 个字符");
                }
                values.put(SystemConfigService.KEY_MAIL_CODE_BODY, body);
            }
        }
        if (req.getEnabled() != null) {
            values.put(SystemConfigService.KEY_MAIL_ENABLED,
                req.getEnabled() ? "true" : "false");
        }
        if (req.getSmtpHost() != null) {
            String host = req.getSmtpHost().trim();
            if (!host.isEmpty() && (!host.matches("[a-zA-Z0-9.-]{1,253}") || host.contains("..")))
                throw new BizException(400, "SMTP 主机应为有效域名或地址");
            if (host.matches("[0-9.]+")) {
                try {
                    if (com.aiops.host.HostAddressGuard.isBlocked(java.net.InetAddress.getByName(host)))
                        throw new BizException(400, "该 SMTP 地址不可用");
                } catch (java.net.UnknownHostException ex) { throw new BizException(400, "SMTP 地址格式不正确"); }
            }
            values.put(SystemConfigService.KEY_MAIL_SMTP_HOST, host);
        }
        if (req.getSmtpPort() != null) {
            String p = req.getSmtpPort().trim();
            try {
                int port = Integer.parseInt(p);
                if (port < 1 || port > 65535) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException e) {
                throw new BizException(400, "SMTP 端口不正确：" + p);
            }
            values.put(SystemConfigService.KEY_MAIL_SMTP_PORT, p);
        }
        if (req.getSmtpSsl() != null) {
            String s = req.getSmtpSsl().trim().toUpperCase();
            if (!"SSL".equals(s) && !"STARTTLS".equals(s) && !"NONE".equals(s)) {
                throw new BizException(400, "加密方式只能是 SSL、STARTTLS 或 NONE");
            }
            values.put(SystemConfigService.KEY_MAIL_SMTP_SSL, s);
        }
        if (req.getFromAddress() != null) {
            String from = req.getFromAddress().trim();
            if (!from.isBlank() && !EMAIL.matcher(from).matches()) {
                throw new BizException(400, "发件邮箱格式不正确");
            }
            values.put(SystemConfigService.KEY_MAIL_FROM_ADDRESS, from);
        }
        if (req.getSecret() != null && !req.getSecret().isBlank()) {
            values.put(SystemConfigService.KEY_MAIL_FROM_SECRET,
                security.encrypt(req.getSecret().trim()));
        }
        if (req.getDefaultRecipient() != null) {
            String d = req.getDefaultRecipient().trim();
            if (!d.isBlank() && !EMAIL.matcher(d).matches()) {
                throw new BizException(400, "默认收件人格式不正确");
            }
            values.put(SystemConfigService.KEY_MAIL_DEFAULT_RECIPIENT, d);
        }

        boolean[] incomplete = {false};
        sharedSettingsPolicy.write(requireUser(httpReq), () -> {
            if (hasCodeTemplate && "personal".equalsIgnoreCase(
                    config.lockedValue(SystemConfigService.KEY_DEPLOYMENT_MODE).trim())) {
                throw new BizException(403, "验证码邮件模板仅团队版可设置");
            }
            if (Boolean.TRUE.equals(req.getEnabled()) && !mail.completeForWrite(values)) {
                values.put(SystemConfigService.KEY_MAIL_ENABLED, "false");
                incomplete[0] = true;
            }
            config.setAll(values);
        });

        if (incomplete[0]) {
            throw new BizException(400,
                "SMTP 配置不完整（服务器、发件邮箱、授权码必填），已保持关闭");
        }
        return adminConfig(httpReq);
    }

    @PostMapping("/test")
    public ApiResponse<Map<String, Object>> testAdmin(@RequestBody TestRequest req,
                                                      HttpServletRequest httpReq) {
        requireMailManager(httpReq);
        requireSharedWrite(httpReq);
        testMail(requireUser(httpReq), req.getTo());
        return ApiResponse.ok(Map.of("ok", true));
    }

    @GetMapping("/my")
    public ApiResponse<Map<String, Object>> my(HttpServletRequest req) {
        SysUser u = requireUser(req);
        Map<String, Object> m = new LinkedHashMap<>();
        String enabledRaw = config.get(SystemConfigService.userMailEnabledKey(u.getId())).trim();
        // 没配过就默认开启：巡检是用户自己建的，异常结果该主动送达
        m.put("enabled", enabledRaw.isEmpty() || "true".equalsIgnoreCase(enabledRaw));
        m.put("address", config.get(SystemConfigService.userMailAddressKey(u.getId())).trim());
        // 注册时填的邮箱：通知邮箱没单独填时就用它，界面上也拿它当默认值提示
        m.put("defaultAddress", u.getEmail() == null ? "" : u.getEmail().trim());
        m.put("globalEnabled", mail.ready());
        m.put("events", mail.enabledEvents(u.getId()));
        return ApiResponse.ok(m);
    }

    @PostMapping("/my")
    public ApiResponse<Map<String, Object>> saveMy(@RequestBody MyConfigRequest req,
                                                   HttpServletRequest httpReq) {
        SysUser u = requireUser(httpReq);
        Map<String, String> values = new LinkedHashMap<>();
        if (req.getEnabled() != null) {
            values.put(SystemConfigService.userMailEnabledKey(u.getId()),
                req.getEnabled() ? "true" : "false");
        }
        if (req.getAddress() != null) {
            String addr = req.getAddress().trim();
            if (!addr.isBlank() && !EMAIL.matcher(addr).matches()) {
                throw new BizException(400, "邮箱格式不正确");
            }
            values.put(SystemConfigService.userMailAddressKey(u.getId()), addr);
        }
        if (req.getEvents() != null) {
            if (req.getEvents().stream().anyMatch(event -> event == null || !MailService.EVENTS.contains(event))) {
                throw new BizException(400, "邮件提醒场景只能选择主机告警、巡检或安全告警");
            }
            for (String event : MailService.EVENTS) {
                values.put(SystemConfigService.userMailEventKey(u.getId(), event),
                    String.valueOf(req.getEvents().contains(event)));
            }
        }
        config.setAll(values);
        return my(httpReq);
    }

    @PostMapping("/my/test")
    public ApiResponse<Map<String, Object>> testMy(@RequestBody(required = false) TestRequest req,
                                                   HttpServletRequest httpReq) {
        SysUser u = requireUser(httpReq);
        String addr = req == null || req.getTo() == null || req.getTo().isBlank()
            ? config.get(SystemConfigService.userMailAddressKey(u.getId())).trim()
            : req.getTo().trim();
        // 没单独填通知邮箱时，测试发送同样用注册邮箱，保证和真实告警走同一个地址
        if (addr.isBlank() && u.getEmail() != null) {
            addr = u.getEmail().trim();
        }
        testMail(u, addr);
        return ApiResponse.ok(Map.of("ok", true));
    }

    private SysUser requireUser(HttpServletRequest req) {
        SysUser u = AuthInterceptor.currentUser(req, userRepo);
        if (u == null) {
            throw new BizException(401, "登录状态已失效，请重新登录");
        }
        return u;
    }

    private void requireSharedWrite(HttpServletRequest req) {
        if (sharedSettingsPolicy == null) throw new BizException(503, "共享设置权限服务不可用");
        sharedSettingsPolicy.requireWrite(requireUser(req));
    }

    private void requireMailManager(HttpServletRequest req) {
        SysUser u = requireUser(req);
        if (!canManageMail(u)) {
            throw new BizException(403, "团队版只有平台管理员可以配置邮件服务器");
        }
    }
}
