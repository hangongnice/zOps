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

    @Test
    void proxyAnswersRequireAnOptInAndAHostname() throws Exception {
        for (String literal : new String[]{"198.18.0.17", "198.19.255.1"}) {
            var address = java.net.InetAddress.getByName(literal);
            assertTrue(HostAddressGuard.isProxyFakeIp(address));
            assertFalse(HostAddressGuard.trustedProxyAnswer("example.com", address, false));
            assertTrue(HostAddressGuard.trustedProxyAnswer("example.com", address, true));
            assertFalse(HostAddressGuard.trustedProxyAnswer(literal, address, true));
            assertThrows(BizException.class, () -> guard.assertAllowed(literal));
        }
        assertFalse(HostAddressGuard.trustedProxyAnswer("example.com",
            java.net.InetAddress.getByName("169.254.169.254"), true));
    }

    @Test
    void modelProxyTrustRequiresAnExactHostAndValidatesEveryAddress() throws Exception {
        var hosts = HostAddressGuard.modelProxyHosts("API.OPENAI.COM, api.x.ai,*, 198.18.0.12, https://example.com");
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.of("api.openai.com", "api.x.ai"), hosts);
        var proxy = java.net.InetAddress.getByName("198.18.0.12");
        var addresses = new java.net.InetAddress[]{proxy};
        assertDoesNotThrow(() -> HostAddressGuard.validateLlmAddresses("Api.OpenAI.com", addresses, false, hosts));
        assertDoesNotThrow(() -> HostAddressGuard.validateLlmAddresses("api.x.ai", addresses, false, hosts));
        assertThrows(BizException.class, () -> HostAddressGuard.validateLlmAddresses(
            "api.openai.com", new java.net.InetAddress[]{proxy, java.net.InetAddress.getByName("169.254.169.254")}, false, hosts));
        for (String other : new String[]{"api.openai.com.other.invalid","other.api.openai.com","198.18.0.12"}) {
            assertThrows(BizException.class, () -> HostAddressGuard.validateLlmAddresses(other, addresses, false, hosts));
        }
        assertThrows(BizException.class, () -> HostAddressGuard.validateLlmAddresses(
            "api.openai.com", addresses, false, java.util.Set.of()));
        assertTrue(HostAddressGuard.isBlockedForConnection("api.openai.com", proxy));
    }

    @Test
    void modelProxyTrustRequiresStandardHttpsOrigin() {
        var hosts = HostAddressGuard.modelProxyHosts("api.openai.com");
        assertDoesNotThrow(() -> HostAddressGuard.checkProxyOrigin(java.net.URI.create("https://API.OPENAI.COM:443/v1"), hosts));
        for (String url : new String[]{"http://api.openai.com", "https://api.openai.com:8443", "https://test@api.openai.com"}) {
            assertThrows(BizException.class, () -> HostAddressGuard.checkProxyOrigin(java.net.URI.create(url), hosts));
        }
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
