package com.aiops.auth;

import com.aiops.common.BizException;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.UUID;

/**
 * 算式验证码：页面上显示「17 + 5 = ?」，答对才拿到一次性 token。
 *
 * <p>流程：
 * <ol>
 *   <li>GET /api/auth/captcha 返回题目 id 与算式</li>
 *   <li>用户填答案，POST /api/auth/captcha/verify 校验；答对返回一次性 token</li>
 *   <li>发送邮箱验证码时必须带上这个 token</li>
 * </ol>
 *
 */
@Service
public class CaptchaService {

    private static final Duration TTL = Duration.ofMinutes(2);
    private static final int MAX_ATTEMPTS = 3;
    private static final int MAX_ENTRIES = 5000;
    static final int MAX_ISSUE_PER_MINUTE = 60;
    private static final long ISSUE_WINDOW_MS = 60_000L;

    private final SecureRandom random = new SecureRandom();
    private AuthStateStore store = new AuthStateStore.Memory();

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAuthStateStore(AuthStateStore store) {
        this.store = store;
    }

    /** 前端需要的全部信息。 */
    public record ChallengeView(String id, String image) {
    }

    /** 校验通过后拿到的凭证。 */
    public record Pass(String token, int ttlSeconds) {
    }

    public ChallengeView issue() {
        return issue(null);
    }

    /**
     * 发一道题。clientKey 是请求来源（IP），用于限流；为 null 时不限流
     * （内部调用与测试用）。
     */
    public ChallengeView issue(String clientKey) {
        if (!allowIssue(clientKey)) {
            throw new BizException(429, "验证码请求过于频繁，请稍后再试");
        }
        int a = 10 + random.nextInt(40);
        int b = 1 + random.nextInt(9);
        boolean plus = random.nextBoolean();
        // 只出正数结果：减法时保证 a > b。
        int left = plus ? a : Math.max(a, b + 1);
        int right = plus ? b : Math.min(b, left - 1);
        int answer = plus ? left + right : left - right;
        String question = left + (plus ? " + " : " - ") + right + " = ?";

        String id = UUID.randomUUID().toString().replace("-", "");
        long now = System.currentTimeMillis();
        if (!store.createChallenge(id, answer + ":" + (now + TTL.toMillis()) + ":0",
                MAX_ENTRIES, TTL.toMillis(), now)) {
            throw new BizException(429, "验证码服务繁忙，请稍后重试");
        }
        return new ChallengeView(id, renderImage(question));
    }

    /** 只返回像素图，题目和答案均不以可直接读取的文本下发。 */
    private String renderImage(String question) {
        var image = new java.awt.image.BufferedImage(240, 64, java.awt.image.BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
            g.setColor(new java.awt.Color(242, 246, 252));
            g.fillRect(0, 0, 240, 64);
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            for (int i = 0; i < 12; i++) {
                g.setColor(new java.awt.Color(140 + random.nextInt(90), 140 + random.nextInt(90), 140 + random.nextInt(90)));
                g.drawLine(random.nextInt(240), random.nextInt(64), random.nextInt(240), random.nextInt(64));
            }
            g.setFont(new java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.BOLD, 25));
            for (int i = 0; i < question.length(); i++) {
                var transform = g.getTransform();
                int x = 12 + i * 19;
                g.rotate((random.nextDouble() - .5) * .3, x, 38);
                g.setColor(new java.awt.Color(25 + random.nextInt(65), 35 + random.nextInt(65), 55 + random.nextInt(65)));
                g.drawString(String.valueOf(question.charAt(i)), x, 39 + random.nextInt(7));
                g.setTransform(transform);
            }
            var bytes = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(image, "png", bytes);
            return "data:image/png;base64," + java.util.Base64.getEncoder().encodeToString(bytes.toByteArray());
        } catch (java.io.IOException e) {
            throw new IllegalStateException("图形验证码生成失败", e);
        } finally {
            g.dispose();
        }
    }

    /** 每个来源每分钟的发题次数上限。 */
    private boolean allowIssue(String clientKey) {
        if (clientKey == null || clientKey.isBlank()) {
            return true;
        }
        long now = System.currentTimeMillis();
        long window = now / ISSUE_WINDOW_MS;
        String key = "captcha:issue:" + window + ":" + clientKey;
        long ttl = (window + 1) * ISSUE_WINDOW_MS - now;
        for (;;) {
            String current = store.get(key, now);
            int count = current == null ? 0 : Integer.parseInt(current);
            if (count >= MAX_ISSUE_PER_MINUTE) return false;
            if (store.replace(key, current, Integer.toString(count + 1), ttl, now)) return true;
        }
    }

    /** 提交答案：答对返回一次性 token，否则 null。 */
    public Pass verify(String id, String answer) {
        if (id == null || id.isBlank() || answer == null || answer.isBlank()) {
            return null;
        }
        Integer value = parseInt(answer);
        if (value == null) {
            return null;
        }
        String key = AuthStateStore.CHALLENGE_PREFIX + id;
        for (;;) {
            long now = System.currentTimeMillis();
            String current = store.get(key, now);
            if (current == null) return null;
            String[] state = current.split(":");
            long remaining = Long.parseLong(state[1]) - now;
            int attempts = Integer.parseInt(state[2]);
            if (remaining <= 0 || attempts >= MAX_ATTEMPTS) return null;
            boolean correct = Integer.parseInt(state[0]) == value;
            String next = correct || attempts + 1 == MAX_ATTEMPTS
                ? null : state[0] + ":" + state[1] + ":" + (attempts + 1);
            if (store.replace(key, current, next, remaining, now)) {
                if (!correct) return null;
                return issuePass(now);
            }
        }
    }

    private Pass issuePass(long now) {
        for (;;) {
            String token = UUID.randomUUID().toString().replace("-", "");
            if (store.replace("captcha:pass:" + token, null, "valid", TTL.toMillis(), now)) {
                return new Pass(token, (int) TTL.toSeconds());
            }
        }
    }

    /** 发邮箱验证码前消费 token：一次性，用过即废。 */
    public boolean consumePass(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        return store.replace("captcha:pass:" + token, "valid", null, 0, System.currentTimeMillis());
    }

    private static Integer parseInt(String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
