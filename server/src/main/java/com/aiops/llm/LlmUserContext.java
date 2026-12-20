package com.aiops.llm;

/**
 * 当前线程正在为哪个用户解析模型配置；为空表示使用全局配置。
 *
 * <p>额外记住该用户是否管理员：免费模型只对普通用户开放，
 * 管理员必须使用自己的配置。
 */
public final class LlmUserContext {
    public record Identity(Long userId, boolean admin) {
    }

    private static final ThreadLocal<Identity> CURRENT = new ThreadLocal<>();

    private LlmUserContext() {
    }

    public static void set(Long userId) {
        set(userId, false);
    }

    public static void set(Long userId, boolean admin) {
        CURRENT.set(new Identity(userId, admin));
    }

    public static Long get() {
        Identity i = CURRENT.get();
        return i == null ? null : i.userId();
    }

    public static boolean isAdmin() {
        Identity i = CURRENT.get();
        return i != null && i.admin();
    }

    public static Identity current() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }

    /** 恢复调用前的上下文：之前没有用户上下文就清空，而不是留下本次的用户。 */
    public static void restore(Long previous) {
        if (previous == null) {
            clear();
        } else {
            set(previous);
        }
    }

    public static void restore(Identity previous) {
        if (previous == null) {
            clear();
        } else {
            CURRENT.set(previous);
        }
    }
}
