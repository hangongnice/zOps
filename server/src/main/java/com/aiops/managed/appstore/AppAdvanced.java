package com.aiops.managed.appstore;

import java.util.List;

/**
 * 应用安装时的「高级设置」。
 *
 * <p>仅保留运维场景最常用的核心容器配置项：
 * 容器名、是否对外暴露端口、重启策略、CPU 与内存上限。
 *
 * <p>每一项都做上限校验，原因很实际：这些值会直接写进 compose 并被 docker 解析，
 * 一个 {@code cpus: 999999} 不会报错，只会让容器的资源限制形同虚设。
 */
public record AppAdvanced(
    String containerName,
    boolean allowPort,
    String restartPolicy,
    double cpuLimit,
    double memoryLimit,
    String memoryUnit
) {

    /** 容器名：docker 允许 [a-zA-Z0-9][a-zA-Z0-9_.-]*，这里收紧到更安全的子集。 */
    static final java.util.regex.Pattern NAME =
        java.util.regex.Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9_-]{0,62}$");

    /** Docker 认的四种重启策略；空值落到 unless-stopped。 */
    static final List<String> POLICIES = List.of("no", "always", "on-failure", "unless-stopped");

    /** CPU 上限按核心数算，超过 64 核没有任何实际意义。 */
    static final double MAX_CPU = 64;

    /** 内存上限 256 GB；再大也不该由这个表单来配。 */
    static final double MAX_MEMORY_MB = 262144;

    /** 全部取默认值：不设 CPU/内存上限、不对外暴露端口、unless-stopped。 */
    public static AppAdvanced defaults() {
        return new AppAdvanced(null, false, "unless-stopped", 0, 0, "M");
    }

    /** 容器名是否合法；为空表示用平台生成的 {@code aiops-<key>}。 */
    boolean hasValidName() {
        return containerName == null || containerName.isBlank() || NAME.matcher(containerName).matches();
    }

    /** 实际要用的容器名。 */
    String resolvedName(String appKey) {
        return containerName == null || containerName.isBlank()
            ? "aiops-" + appKey
            : containerName.trim();
    }

    /** 归一化内存单位：只认 M 与 G，其余一律按 M。 */
    String resolvedUnit() {
        return "G".equalsIgnoreCase(memoryUnit) ? "G" : "M";
    }

    /** compose 里的 memory 写法，如 {@code 512M}；不限制时返回 null。 */
    String memorySpec() {
        if (memoryLimit <= 0) {
            return null;
        }
        double mb = "G".equals(resolvedUnit()) ? memoryLimit * 1024 : memoryLimit;
        // 用整兆表示，避免 0.5G 写成 512.0M 这种半截小数
        long whole = Math.round(mb);
        return whole <= 0 ? null : whole + "M";
    }

    /** compose 里的 cpus 写法；不限制时返回 null。 */
    String cpusSpec() {
        if (cpuLimit <= 0) {
            return null;
        }
        // 去掉多余的尾随零：2.0 → 2，1.50 → 1.5
        String s = String.valueOf(cpuLimit);
        if (s.endsWith(".0")) {
            s = s.substring(0, s.length() - 2);
        }
        return s;
    }
}
