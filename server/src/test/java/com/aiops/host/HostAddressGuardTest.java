package com.aiops.host;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 主机地址校验：平台会用自己的出口 IP 去连目标，必须挡住回环、链路本地、
 * 云元数据与组播地址，否则它就是一个现成的内网扫描器 / 元数据探针。
 *
 * <p>RFC1918 私网**必须放行**：这个产品的正常用途就是管理内网服务器。
 */
class HostAddressGuardTest {

    private final HostAddressGuard guard = new HostAddressGuard();

    @Test
    void rejectsLoopbackAndMetadata() {
        assertThrows(BizException.class, () -> guard.assertAllowed("127.0.0.1"));
        assertThrows(BizException.class, () -> guard.assertAllowed("localhost"));
        assertThrows(BizException.class, () -> guard.assertAllowed("169.254.169.254"));
        assertThrows(BizException.class, () -> guard.assertAllowed("0.0.0.0"));
    }

    @Test
    void rejectsMulticastAndReserved() {
        assertThrows(BizException.class, () -> guard.assertAllowed("224.0.0.1"));
        assertThrows(BizException.class, () -> guard.assertAllowed("255.255.255.255"));
    }

    @Test
    void allowsPrivateNetworks() {
        assertDoesNotThrow(() -> guard.assertAllowed("10.0.0.5"));
        assertDoesNotThrow(() -> guard.assertAllowed("172.16.3.4"));
        assertDoesNotThrow(() -> guard.assertAllowed("192.168.1.10"));
    }

    /**
     * 本机开着 Clash / Surge 的 TUN 或 DNS 接管时，域名会解析到 198.18.0.0/15 的
     * fake-ip 段。这一段既不是私网也不是云元数据，放行只会连到用户自己配置的主机；
     * 不放行的话，探测、指标采集与远程执行在开了代理的机器上会全部失败。
     */
    @Test
    void allowsProxyFakeIpRange() throws Exception {
        assertTrue(HostAddressGuard.isProxyFakeIp(java.net.InetAddress.getByName("198.18.0.17")));
        assertTrue(HostAddressGuard.isProxyFakeIp(java.net.InetAddress.getByName("198.19.255.1")));
        assertFalse(HostAddressGuard.isProxyFakeIp(java.net.InetAddress.getByName("198.51.100.7")));
        assertDoesNotThrow(() -> guard.assertAllowed("198.18.0.17"));
    }

    @Test
    void stillRejectsMetadataWhenProxying() {
        assertThrows(BizException.class, () -> guard.assertAllowed("169.254.169.254"));
        assertThrows(BizException.class, () -> guard.assertAllowed("203.0.113.9"));
    }

    @Test
    void rejectsBlank() {
        assertThrows(BizException.class, () -> guard.assertAllowed(""));
        assertThrows(BizException.class, () -> guard.assertAllowed(null));
    }
}
