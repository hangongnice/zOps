package com.aiops.host;

import com.aiops.common.BizException;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;

/**
 * 主机地址校验：平台会用自己的出口 IP 去连目标，必须挡住回环、链路本地、
 * 云元数据、组播与保留地址，否则它就是一个现成的内网扫描器 / 元数据探针。
 *
 * <p>RFC1918 私网**放行**：管理内网服务器正是这个产品的用途。
 * 域名解析失败时放行（离线环境常见），连接前会再校验一次。
 */
@Component
public class HostAddressGuard {

    static {
        // JDK 会长期缓存成功的 DNS 解析结果，
        //   连续两次 getByName(host) 拿到的是同一个缓存对象 —— 所谓"二次解析比对"
        //   等于自己跟自己比，DNS 重绑定防线是空操作。
        //   这里关掉正/负缓存，让每次校验都真的去问 DNS；代价只是每次多一次毫秒级解析。
        java.security.Security.setProperty("networkaddress.cache.ttl", "0");
        java.security.Security.setProperty("networkaddress.cache.negative.ttl", "0");
    }


    public void assertAllowed(String host) {
        if (host == null || host.isBlank()) {
            throw new BizException(400, "主机地址不能为空");
        }

        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(host.trim());
        } catch (UnknownHostException e) {
            // 解析不了就无法判断；连接时会再次解析并校验
            return;
        }

        for (InetAddress address : addresses) {
            // 代理 fake-ip 段放行：本机开着 Clash TUN 时，域名会被解析到 198.18.0.0/15，
            // 拦掉的话用户连一台正常公网主机都添加不了。
            if (isBlocked(address) && !isProxyFakeIp(address)) {
                throw new BizException(400,
                    "不允许连接这个地址：" + address.getHostAddress()
                        + "（回环、链路本地、组播、云元数据与保留地址会被拒绝）");
            }
        }
    }

    /**
     * 模型接口地址的 SSRF 防线：生产环境必须 https；回环、链路本地（含云元数据）、
     * 组播与保留地址一律拒绝。开发环境允许 http + 回环，方便本地 Ollama。
     */
    public static void assertLlmUrlAllowed(String baseUrl, boolean allowInsecure) {
        assertLlmUrlAllowed(baseUrl, allowInsecure, true);
    }

    /**
     * 保存配置时使用：危险地址（回环、链路本地、元数据等）照旧拒绝；
     * 域名暂时解析不了则放行，避免离线/DNS 抖动时连配置都存不进去。
     * 真正调用前还会走严格版本 {@link #assertLlmUrlAllowed(String, boolean)}。
     */
    public static void assertLlmUrlAllowedLenient(String baseUrl, boolean allowInsecure) {
        assertLlmUrlAllowed(baseUrl, allowInsecure, false);
    }

    private static void assertLlmUrlAllowed(String baseUrl, boolean allowInsecure,
                                            boolean strictDns) {
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new BizException(400, "模型接口地址不能为空");
        }

        URI uri;
        try {
            uri = URI.create(baseUrl.trim());
        } catch (IllegalArgumentException e) {
            throw new BizException(400, "模型接口地址格式不正确");
        }

        String scheme = uri.getScheme();
        boolean https = "https".equalsIgnoreCase(scheme);
        boolean http = "http".equalsIgnoreCase(scheme);
        if (!https && !(allowInsecure && http)) {
            throw new BizException(400,
                "模型接口必须使用 https（开发环境可在配置里放开 http）");
        }
        if (uri.getHost() == null) {
            throw new BizException(400, "模型接口地址缺少主机名");
        }

        InetAddress[] addresses;
        try {
            addresses = InetAddress.getAllByName(uri.getHost());
        } catch (UnknownHostException e) {
            if (!strictDns) {
                return;
            }
            throw new BizException(400, "模型接口主机名无法解析：" + uri.getHost());
        }

        validateLlmAddresses(addresses, allowInsecure);
    }

    /** Validate every address; the HTTP connection manager uses these same resolved addresses. */
    public static InetAddress[] validateLlmAddresses(InetAddress[] addresses, boolean allowInsecure) {
        if (addresses == null || addresses.length == 0) {
            throw new BizException(400, "模型接口主机名无法解析");
        }
        for (InetAddress address : addresses) {
            if (!isProxyFakeIp(address)
                && (address.isLinkLocalAddress() || address.isMulticastAddress()
                    || (isBlocked(address) && !address.isLoopbackAddress()))) {
                throw new BizException(400,
                    "模型接口不能指向链路本地、组播或保留地址（含云元数据地址）："
                        + address.getHostAddress());
            }
            if (!allowInsecure && address.isLoopbackAddress()) {
                throw new BizException(400, "生产环境的模型接口不能指向回环地址");
            }
        }
        return addresses;
    }

    /**
     * 198.18.0.0/15：Clash / Surge 等代理软件的 fake-ip 段。
     *
     * <p>开启 TUN 或 DNS 接管后，所有域名都会被解析到这段虚拟地址，由代理在本机还原成真实目标。
     * 它既不是私网也不是云元数据地址，放行不会扩大 SSRF 面：代理没开时连接只会失败，
     * 不会命中任何内网或元数据目标。模型接口与被管主机连接都放行——本机开着 Clash TUN
     * 时，主机名同样会被解析成这一段，若拦掉，探测、采集与远程执行会全部失败。
     */
    public static boolean isProxyFakeIp(InetAddress address) {
        byte[] b = address.getAddress();
        return b.length == 4 && (b[0] & 0xFF) == 198
            && ((b[1] & 0xFF) == 18 || (b[1] & 0xFF) == 19);
    }

    public static boolean isBlocked(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress()
            || address.isLinkLocalAddress() || address.isMulticastAddress()) {
            return true;
        }

        byte[] b = address.getAddress();
        if (b.length == 4) {
            int a0 = b[0] & 0xFF;
            int a1 = b[1] & 0xFF;
            int a2 = b[2] & 0xFF;

            if (a0 == 0) {
                return true;                                  // 0.0.0.0/8
            }
            if (a0 >= 240) {
                return true;                                  // 240.0.0.0/4，含广播
            }
            if (a0 == 100 && a1 >= 64 && a1 <= 127) {
                return true;                                  // 100.64.0.0/10 CGNAT
            }
            if (a0 == 192 && a1 == 0 && a2 == 2) {
                return true;                                  // 192.0.2.0/24 文档地址
            }
            if (a0 == 198 && (a1 == 18 || a1 == 19)) {
                return true;                                  // 198.18.0.0/15 基准测试
            }
            if (a0 == 198 && a1 == 51 && a2 == 100) {
                return true;                                  // 198.51.100.0/24
            }
            if (a0 == 203 && a1 == 0 && a2 == 113) {
                return true;                                  // 203.0.113.0/24
            }
            return false;
        }

        if (b.length == 16) {
            int hi = ((b[0] & 255) << 8) | (b[1] & 255);
            if ((hi & 0xfe00) == 0xfc00 || hi == 0x2002
                    || (hi == 0x2001 && b[2] == 0 && b[3] == 0)
                    || (hi == 0x0064 && (b[2] & 255) == 0xff && (b[3] & 255) == 0x9b)) return true;
            // 2001:db8::/32 文档地址
            return (b[0] & 0xFF) == 0x20 && (b[1] & 0xFF) == 0x01
                && (b[2] & 0xFF) == 0x0d && (b[3] & 0xFF) == 0xb8;
        }
        return false;
    }
}
