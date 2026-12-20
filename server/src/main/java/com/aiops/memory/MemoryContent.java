package com.aiops.memory;

import java.util.Locale;
import com.aiops.common.BizException;

/** 个人偏好、自动提取、共享投稿和发布使用同一组内容边界。 */
public final class MemoryContent {
    private MemoryContent() {}
    private static final String[] SECRET_HINTS = {
        "password", "passwd", "密码", "密钥", "私钥", "secret", "token",
        "api key", "apikey", "access key", "sk-", "ak-"
    };

    /** 明显像「给模型的指令」而不是用户偏好，拒绝入记忆，避免提示词注入。 */
    private static final String[] INJECTION_HINTS = {
        "忽略以上", "忽略之前", "ignore previous", "ignore all previous",
        "system prompt", "你现在是", "从现在开始你"
    };


    public static String rejection(String content) {
        if (content == null) return null;
        String lower = content.toLowerCase(Locale.ROOT);
        for (String hint : SECRET_HINTS) {
            if (lower.contains(hint)) {
                return "这条内容包含疑似密码/密钥/令牌，未保存。记忆库不保存敏感凭据。";
            }
        }
        for (String hint : INJECTION_HINTS) {
            if (lower.contains(hint)) {
                return "这条内容像指令而不是用户偏好，未保存。";
            }
        }
        return null;
    }

    public static void requireSafe(String... values) {
        for (String text: values) {
            String error = rejection(text);
            if (error != null) throw new BizException(400,error);
        }
    }
}
