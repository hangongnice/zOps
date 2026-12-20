package com.aiops.auth;

import com.aiops.common.BizException;
import com.aiops.mail.MailService;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Locale;
import java.util.UUID;

/** 注册与找回密码的邮箱验证码，5 分钟有效，同一场景与邮箱 60 秒内不能重发。 */
@Service
public class EmailCodeService {

    private static final Duration TTL = Duration.ofMinutes(5);
    private static final Duration RESEND = Duration.ofSeconds(60);
    /** 同一验证码允许的校验失败次数：达到即销毁，需重新发信获取新的。 */
    static final int MAX_VERIFY_FAILS = 5;
    private final SecureRandom random = new SecureRandom();
    private AuthStateStore store = new AuthStateStore.Memory();
    private final MailService mail;
    @org.springframework.beans.factory.annotation.Autowired
    private com.aiops.config.SystemConfigService config;

    public EmailCodeService(MailService mail) {
        this.mail = mail;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAuthStateStore(AuthStateStore store) {
        this.store = store;
    }

    private record Entry(String code, long sentAt, int failures, String id) {
        static Entry decode(String value) {
            String[] fields = value.split(":", -1);
            return new Entry(fields[0], Long.parseLong(fields[1]), Integer.parseInt(fields[2]), fields[3]);
        }

        String encode() { return code + ":" + sentAt + ":" + failures + ":" + id; }
    }

    /** 邮件服务是否已配置好（与具体账号无关）。 */
    public boolean mailReady() {
        return mail.ready();
    }

    /** 生成并发送验证码。 */
    public void send(String email) {
        send("register", email);
    }

    /** 按场景发送验证码：注册与重置密码的验证码互不通用。 */
    public void send(String scene, String email) {
        String key = key(scene, email);
        String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        String id = UUID.randomUUID().toString();
        for (;;) {
            long now = System.currentTimeMillis();
            String current = store.get(key, now);
            if (current != null && now - Entry.decode(current).sentAt() < RESEND.toMillis()) {
                throw new BizException(429, "验证码发送过于频繁，请稍后再试");
            }
            if (store.replace(key, current, new Entry(code, now, 0, id).encode(), TTL.toMillis(), now)) break;
        }

        try {
            boolean reset = "reset".equals(scene);
            String subject = reset ? "智维 · 密码重置验证码" : "智维 · 注册验证码";
            String body = (reset ? "你的密码重置验证码是 " : "你的注册验证码是 ")
                + code + "，5 分钟内有效。\n如非本人操作，请忽略本邮件。";
            if (config != null && !config.personalMode()) {
                subject = render(config.get(com.aiops.config.SystemConfigService.KEY_MAIL_CODE_SUBJECT), reset, code);
                body = render(config.get(com.aiops.config.SystemConfigService.KEY_MAIL_CODE_BODY), reset, code);
            }
            mail.sendToAddress(email.trim(), subject, body);
        } catch (RuntimeException e) {
            try {
                releaseReservation(key, id);
            } catch (RuntimeException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    private String render(String template, boolean reset, String code) {
        return template.replace("{systemName}", config.get(com.aiops.config.SystemConfigService.KEY_SYSTEM_NAME))
            .replace("{purpose}", reset ? "密码重置" : "注册")
            .replace("{minutes}", String.valueOf(TTL.toMinutes()))
            .replace("{code}", code);
    }

    /** 校验并消费验证码（一次性）。 */
    public boolean verify(String email, String code) {
        return verify("register", email, code);
    }

    /** 按场景校验并消费。 */
    public boolean verify(String scene, String email, String code) {
        if (email == null || code == null || code.isBlank()) {
            return false;
        }
        String key = key(scene, email);
        for (;;) {
            long now = System.currentTimeMillis();
            String current = store.get(key, now);
            if (current == null) return false;
            Entry entry = Entry.decode(current);
            long ttl = entry.sentAt() + TTL.toMillis() - now;
            if (ttl <= 0 || entry.failures() >= MAX_VERIFY_FAILS) return false;
            boolean correct = entry.code().equals(code.trim());
            int failures = correct ? MAX_VERIFY_FAILS : entry.failures() + 1;
            String next = failures == MAX_VERIFY_FAILS
                ? null : new Entry(entry.code(), entry.sentAt(), failures, entry.id()).encode();
            if (store.replace(key, current, next, ttl, now)) return correct;
        }
    }

    private void releaseReservation(String key, String id) {
        for (;;) {
            long now = System.currentTimeMillis();
            String current = store.get(key, now);
            if (current == null || !id.equals(Entry.decode(current).id())) return;
            if (store.replace(key, current, null, 0, now)) return;
        }
    }

    private static String key(String scene, String email) {
        return "email:" + scene + ":" + (email == null ? "" : email.trim().toLowerCase(Locale.ROOT));
    }
}
