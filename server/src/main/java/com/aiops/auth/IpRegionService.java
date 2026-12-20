package com.aiops.auth;

import org.lionsoul.ip2region.xdb.Searcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.util.concurrent.locks.ReentrantLock;

/**
 * IP 归属地查询，数据来自随包发布的离线 xdb 库。
 *
 * <p>加载失败只降级不报错：归属地是锦上添花，不能因为它让登录不可用。
 * Searcher 内部带文件游标/缓冲，不是线程安全的，查询统一加锁。
 */ 
@Service
public class IpRegionService {

    private static final Logger log = LoggerFactory.getLogger(IpRegionService.class);
    private static final String CLASSPATH_DB = "ip2region/ip2region_v4.xdb";
    private static final int MAX_LEN = 64;

    private final Searcher searcher;
    private final ReentrantLock lock = new ReentrantLock();

    public IpRegionService(@Value("${aiops.ip2region.path:}") String dbPath) {
        this.searcher = load(dbPath);
    }

    /** 查不到、库未加载、输入非法都返回 null。 */
    public String lookup(String ip) {
        try {
            String addr = resolve(ip);
            return addr != null && addr.length() > MAX_LEN ? addr.substring(0, MAX_LEN) : addr;
        } catch (Exception e) {
            return null;
        }
    }

    private String resolve(String ip) throws Exception {
        String s = ip == null ? "" : ip.trim();
        if (s.isEmpty()) {
            return null;
        }
        if (s.indexOf(':') >= 0) {
            // 只认本机回环，其余 IPv6 不查
            return "::1".equals(s) || "0:0:0:0:0:0:0:1".equals(s) ? "本机" : null;
        }
        long v = parseIPv4(s);
        if (v < 0) {
            return null;
        }
        long a = (v >>> 24) & 0xFF;
        long b = (v >>> 16) & 0xFF;
        if (a == 127) {
            return "本机";
        }
        if (a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168)
            || (a == 100 && b >= 64 && b <= 127) || (a == 169 && b == 254)) {
            return "内网";
        }
        if (searcher == null) {
            return null;
        }
        String raw;
        lock.lock();
        try {
            raw = searcher.search(s);
        } finally {
            lock.unlock();
        }
        return readable(raw);
    }

    /** 中国|0|广东省|深圳市|电信 → 广东省 深圳市 电信，纯占位（0）的段丢掉。 */
    static String readable(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String[] parts = raw.split("\\|");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.isEmpty() || "0".equals(p) || (i == 0 && "中国".equals(p))) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(p);
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static Searcher load(String dbPath) {
        try {
            byte[] cBuff = dbPath != null && !dbPath.isBlank()
                ? Searcher.loadContentFromFile(dbPath.trim())
                : readClasspath();
            if (cBuff == null) {
                log.info("未找到 IP 归属地库，归属地留空");
                return null;
            }
            return Searcher.newWithBuffer(cBuff);
        } catch (Exception e) {
            log.warn("加载 IP 归属地库失败：{}，归属地留空", e.getMessage());
            return null;
        }
    }

    private static byte[] readClasspath() throws Exception {
        ClassPathResource res = new ClassPathResource(CLASSPATH_DB);
        if (!res.exists()) {
            return null;
        }
        try (InputStream in = res.getInputStream()) {
            return in.readAllBytes();
        }
    }

    /** 手工解析，避免 InetAddress 触发 DNS；格式不合法返回 -1。 */
    private static long parseIPv4(String s) {
        String[] parts = s.split("\\.", -1);
        if (parts.length != 4) {
            return -1;
        }
        long v = 0;
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) {
                return -1;
            }
            int n = 0;
            for (int i = 0; i < p.length(); i++) {
                char c = p.charAt(i);
                if (c < '0' || c > '9') {
                    return -1;
                }
                n = n * 10 + (c - '0');
            }
            if (n > 255) {
                return -1;
            }
            v = (v << 8) | n;
        }
        return v;
    }
}
