package com.aiops.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 启动时的安全自检。
 *
 * <p>JWT 签名密钥与主机密码加密密钥都有写死的默认值。默认值一旦未被覆盖，
 * 任何人都能用它伪造管理员登录凭证。AuthInterceptor 验签后虽会查库校验账号状态
 * 与密码版本，但默认密钥仍意味着可以直接伪造合法签名，因此这项自检必须保留。
 *
 * <p>开发环境刻意只告警、不阻断：本机开发使用默认值属正常，启动即拒绝服务会阻断开发流程。
 * 但 <b>prod 环境例外</b>：那里默认密钥意味着任何人都能用公开值伪造管理员登录凭证，
 * 而服务一旦对外可用就已经晚了 —— 所以 prod 下直接拒绝启动。
 */
@Component
public class SecurityStartupCheck {

    private static final Logger log = LoggerFactory.getLogger(SecurityStartupCheck.class);

    /** 已知的不安全默认值 —— 与 application.yaml / 配置类里的默认值逐字对应。 */
    private static final String DEFAULT_JWT_SECRET = "dev-secret-do-not-use-in-prod-please-rotate";
    private static final String DEFAULT_CREDENTIAL_KEY =
        "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String LEGACY_JWT_DEFAULT = "change-me";
    private static final String LEGACY_CREDENTIAL_DEFAULT = "dev-credential-key-32-bytes-long!!";

    private final AppProperties.Jwt jwt;
    private final AppProperties.Credential credential;
    private final Environment env;
    private final com.aiops.repo.UserRepositories.UserRepo userRepo;

    public SecurityStartupCheck(AppProperties.Jwt jwt, AppProperties.Credential credential,
                                Environment env, com.aiops.repo.UserRepositories.UserRepo userRepo) {
        this.jwt = jwt;
        this.credential = credential;
        this.env = env;
        this.userRepo = userRepo;
    }

    /**
     * 执行检查。默认密钥 + 对外可见 = 拒绝启动，其余只告警。
     *
     * <p>判定的依据是「实际暴露面」，不是 profile 叫什么：默认 profile 曾经是 local，
     * 而安全自检只在 prod 下抛异常 —— 于是裸 {@code java -jar} 起的实例带着公开默认密钥
     * 对外服务，任何人都能签出管理员令牌。现在改成看绑定地址：非回环 = 对外可见。
     *
     * <p>这里的「JWT / 凭据密钥」两项检查在当前代码下走不到：{@code SecurityService}
     * 的构造器已经对默认值与弱密钥无条件抛异常，服务根本起不来。
     * 保留它们是为了在有人放松构造器校验时仍有一道兜底；真正生效的是构造器那一层。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void check() {
        List<String> problems = inspect();
        if (problems.isEmpty()) {
            return;
        }

        // 默认密钥是公开值：只要这个实例对外可见，就必须在对外之前拦住。
        // 本机开发（local profile + 只绑回环）仍然只告警。
        if (exposedToNetwork()) {
            throw new IllegalStateException(
                "安全自检未通过（对外可见的服务不允许默认/弱密钥，启动已中止）：\n  "
                    + String.join("\n  ", problems)
                    + "\n请用环境变量覆盖后重启（见 README 第四节「环境变量」）。"
                    + "\n只在本机使用时，请同时把服务绑定到 127.0.0.1。");
        }

        log.warn("┌──────────────────────────────────────────────────────────────┐");
        log.warn("│  ⚠ 安全自检：检测到 {} 项默认/弱配置（当前仅本机可见，仅告警）", problems.size());
        for (int i = 0; i < problems.size(); i++) {
            log.warn("│  {}. {}", i + 1, problems.get(i));
        }
        log.warn("│  仅本机开发可忽略；一旦对他人开放或部署到服务器，务必先处理。");
        log.warn("└──────────────────────────────────────────────────────────────┘");
    }

    /**
     * 当前实例是否对外可见。
     *
     * <p>两个条件同时满足才算「只在本机」：使用 local profile，
     * 且服务只绑在回环地址上。少任何一条都不能用默认密钥启动。
     * test profile 是跑测试的，永远算本机。
     */
    private boolean exposedToNetwork() {
        if (env.acceptsProfiles(org.springframework.core.env.Profiles.of("test"))) {
            return false;
        }
        boolean localProfile = env.acceptsProfiles(
            org.springframework.core.env.Profiles.of("local"));
        return !localProfile || !boundToLoopback();
    }

    /** 服务的绑定地址是否只在回环上（127.0.0.1 / localhost / ::1）。 */
    private boolean boundToLoopback() {
        String address = env.getProperty("server.address");
        if (address == null || address.isBlank()) {
            // 没显式配置时 Spring Boot 绑 0.0.0.0（所有网卡）—— 对外可见。
            return false;
        }
        String a = address.trim().toLowerCase(java.util.Locale.ROOT);
        return "127.0.0.1".equals(a) || "localhost".equals(a) || "::1".equals(a)
            || a.startsWith("127.");
    }

    /**
     * 纯粹做判定、返回问题清单。独立成方法便于测试直接调用判定逻辑本身，
     * 而不是比对一份复制的副本。
     */
    List<String> inspect() {
        List<String> problems = new ArrayList<>();

        if (isDefault(DEFAULT_JWT_SECRET, jwt.getSecret())
            || isDefault(LEGACY_JWT_DEFAULT, jwt.getSecret())) {
            problems.add("JWT 签名密钥仍是默认值 —— 任何人都能用它伪造管理员登录凭证。"
                + "请用环境变量 AIOPS_JWT_SECRET 覆盖。");
        } else if (jwt.getSecret() == null || jwt.getSecret().length() < 32) {
            problems.add("JWT 签名密钥长度不足 32 字符，强度偏弱，建议换一个更长的随机串。");
        }

        if (isDefault(DEFAULT_CREDENTIAL_KEY, credential.getKey())
            || isDefault(LEGACY_CREDENTIAL_DEFAULT, credential.getKey())) {
            problems.add("主机密码加密密钥仍是默认值 —— 库里所有 SSH 密码都可被解开。"
                + "请用环境变量 AIOPS_CREDENTIAL_KEY 覆盖"
                + "（改后旧密文需重新录入，这是预期行为）。");
        }

        // 保留名账号：system 在 HostService / HostGroupService 里是「平台内部调用」的
        // 特权身份，归属检查遇到它会直接放行。新建与改名入口已拦，但如果库里有
        // 在此之前建的账号、或将来有绕过校验的导入路径，那个账号就能读写所有人的
        // 主机与资源对象。这里只告警、不自动处理 —— 自动改名/停用会动生产数据。
        try {
            for (com.aiops.user.SysUser u : userRepo.findAll()) {
                if (com.aiops.user.UserService.isReservedUsername(u.getUsername())) {
                    problems.add("库里存在名为「" + u.getUsername() + "」的账号，而这是系统保留名 —— "
                        + "它会被当作平台内部身份，越过主机与资源对象的归属校验。"
                        + "请到「用户管理」里给它改名或停用。");
                }
            }
        } catch (RuntimeException e) {
            // 自检自身失败不能影响启动
            log.debug("保留名账号自检跳过：{}", e.getMessage());
        }

        return problems;
    }

    private static boolean isDefault(String known, String actual) {
        return known.equals(actual);
    }
}
