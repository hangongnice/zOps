package com.aiops.auth;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * 登录日志写入与查询。
 *
 * <p>写入用独立事务：登录失败时外层会抛出异常，若共用事务，日志会跟着一起回滚，
 * 而「失败记录」恰恰是审计最需要的那部分。
 *
 * <p>查询支持按状态、关键字、时间过滤与真分页 —— 以前是「取最近 200 条再在内存里过滤」，
 * 记录一多就看不全，也没法翻到更早的记录。
 */
@Service
public class LoginLogService {

    private static final Logger log = LoggerFactory.getLogger(LoginLogService.class);
    private static final int MAX_USERNAME = 64;
    private static final int MAX_IP = 64;
    private static final int MAX_ADDRESS = 64;
    private static final int MAX_REASON = 64;
    private static final int MAX_UA = 255;
    private static final int MAX_UA_NAME = 64;

    private final LoginLogRepo repo;
    private final IpRegionService ipRegion;

    public LoginLogService(LoginLogRepo repo, IpRegionService ipRegion) {
        this.repo = repo;
        this.ipRegion = ipRegion;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String username, String ip, boolean success, String reason) {
        record(username, ip, null, success, reason);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String username, String ip, String userAgent, boolean success, String reason) {
        try {
            LoginLog item = new LoginLog();
            item.setUsername(cut(username, MAX_USERNAME, "unknown"));
            item.setIp(cut(ip, MAX_IP, null));
            item.setAddress(cut(addressOf(ip), MAX_ADDRESS, null));
            item.setUserAgent(cut(userAgent, MAX_UA, null));
            item.setUaName(cut(describeAgent(userAgent), MAX_UA_NAME, null));
            item.setSuccess(success ? 1 : 0);
            item.setReason(cut(reason, MAX_REASON, null));
            item.setCreatedAt(Instant.now());
            repo.save(item);
        } catch (RuntimeException e) {
            // 记不上日志不能影响登录本身
            log.warn("写登录日志失败：{}", e.getMessage());
        }
    }

    /** 旧接口：最近 200 条。保留给既有调用方，新的分页查询走 {@link #search}。 */
    public List<LoginLog> recent() {
        return repo.findTop200ByOrderByCreatedAtDesc();
    }

    /**
     * 分页查询。
     *
     * @param username 约束到某个账号（普通用户只看自己），null 表示不限
     * @param status   all / success / failed
     * @param keyword  在 IP 与 UA 里做包含匹配
     */
    public Page<LoginLog> search(String username, String status, String keyword,
                                 Instant from, Instant to, int page, int size) {
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 200);
        String st = normalizeStatus(status);
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim();
        return repo.search(username, st, kw, from, to,
            PageRequest.of(safePage, safeSize, Sort.by(Sort.Direction.DESC, "createdAt")));
    }

    private static String normalizeStatus(String status) {
        if (status == null || status.isBlank() || "all".equalsIgnoreCase(status)) {
            return null;
        }
        return "success".equalsIgnoreCase(status) ? "success"
            : "failed".equalsIgnoreCase(status) ? "failed" : null;
    }

    /**
     * 把 UA 串压成一句人话。
     *
     * <p>不引第三方库：这里只需要回答「是浏览器还是脚本、大概什么系统」，
     * 一个百来行的正则够用，省一个依赖也省一份升级负担。
     */
    static String describeAgent(String ua) {
        if (ua == null || ua.isBlank()) {
            return "";
        }
        String s = ua.toLowerCase(Locale.ROOT);

        // 先认爬虫与命令行客户端：这两类出现时多半不是「人在用界面」
        if (s.contains("curl")) return "curl";
        if (s.contains("wget")) return "wget";
        if (s.contains("python-requests")) return "Python 脚本";
        if (s.contains("python-urllib")) return "Python 脚本";
        if (s.contains("go-http-client")) return "Go 客户端";
        if (s.contains("postmanruntime")) return "Postman";
        if (s.contains("httpclient")) return "Java 客户端";
        if (s.contains("okhttp")) return "OkHttp 客户端";
        if (s.contains("bot") || s.contains("spider") || s.contains("crawler")) return "爬虫";

        String browser = browserName(s);
        String os = osName(s);
        if (browser.isEmpty() && os.isEmpty()) {
            return "未知客户端";
        }
        if (browser.isEmpty()) {
            return os;
        }
        return os.isEmpty() ? browser : browser + " · " + os;
    }

    private static String browserName(String s) {
        // 顺序要紧：Edge / OPR / Chrome 的 UA 里都带 Safari 与 Chrome 字样
        if (s.contains("edg/")) return "Edge";
        if (s.contains("opr/") || s.contains("opera")) return "Opera";
        if (s.contains("firefox/")) return "Firefox";
        if (s.contains("chrome/")) return "Chrome";
        if (s.contains("safari/")) return "Safari";
        if (s.contains("micromessenger")) return "微信";
        if (s.contains("dingtalk")) return "钉钉";
        return "";
    }

    private static String osName(String s) {
        if (s.contains("windows nt 10") || s.contains("windows nt 11")) return "Windows";
        if (s.contains("windows")) return "Windows";
        if (s.contains("android")) return "Android";
        if (s.contains("iphone") || s.contains("ipad") || s.contains("ios")) return "iOS";
        if (s.contains("mac os x") || s.contains("macintosh")) return "macOS";
        if (s.contains("harmony")) return "鸿蒙";
        if (s.contains("linux")) return "Linux";
        return "";
    }

    /** 归属地只做展示，任何异常都吞掉返回 null。 */
    private String addressOf(String ip) {
        try {
            return ipRegion.lookup(ip);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String cut(String s, int max, String fallback) {
        if (s == null || s.isBlank()) {
            return fallback;
        }
        String t = s.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }
}
