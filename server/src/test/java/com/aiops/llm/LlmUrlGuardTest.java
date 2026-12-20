package com.aiops.llm;

import com.aiops.common.BizException;
import com.aiops.host.HostAddressGuard;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * 模型接口地址的 SSRF 防线。
 *
 * <p>生产环境必须 https；回环、链路本地（含 169.254.169.254 云元数据）、
 * 组播与保留地址一律拒绝。开发环境允许 http + 回环，方便本地 Ollama。
 */
class LlmUrlGuardTest {

    @Test
    void productionRequiresHttps() {
        assertThrows(BizException.class,
            () -> HostAddressGuard.assertLlmUrlAllowed("http://10.0.0.5/v1", false));
        assertDoesNotThrow(() -> HostAddressGuard.assertLlmUrlAllowed("https://10.0.0.5/v1", false));
    }

    @Test
    void developmentMayUseLocalHttp() {
        assertDoesNotThrow(() -> HostAddressGuard.assertLlmUrlAllowed("http://127.0.0.1:11434/v1", true));
    }

    @Test
    void metadataAndLinkLocalAreAlwaysRejected() {
        assertThrows(BizException.class,
            () -> HostAddressGuard.assertLlmUrlAllowed("http://169.254.169.254/latest", true));
        assertThrows(BizException.class,
            () -> HostAddressGuard.assertLlmUrlAllowed("https://169.254.169.254/latest", false));
    }

    @Test
    void mixedDnsAnswersAreRejectedAsAWhole() throws Exception {
        java.net.InetAddress allowed = java.net.InetAddress.getByAddress(new byte[] {8, 8, 8, 8});
        java.net.InetAddress metadata = java.net.InetAddress.getByAddress(
            new byte[] {(byte) 169, (byte) 254, (byte) 169, (byte) 254});
        assertThrows(BizException.class, () -> HostAddressGuard.validateLlmAddresses(
            new java.net.InetAddress[] {allowed, metadata}, false));
    }

    @Test
    void productionRejectsLoopback() {
        assertThrows(BizException.class,
            () -> HostAddressGuard.assertLlmUrlAllowed("https://127.0.0.1/v1", false));
    }

    @Test
    void malformedOrUnresolvableIsRejected() {
        assertThrows(BizException.class, () -> HostAddressGuard.assertLlmUrlAllowed("not a url", true));
        // 有些网络环境（Clash / Surge 的 fake-ip）会把任何域名都解析到 198.18.0.0/15，
        // 此时「这个域名解析不出来」的前提在本机不成立，护栏按设计放行 fake-ip 段。
        // 这种机器上这条断言必然红，判成跳过而不是失败 —— CI（无劫持）照常断言。
        org.junit.jupiter.api.Assumptions.assumeFalse(dnsHijacksUnknownDomain(),
            "当前网络的 DNS 会把未定义域名解析到 fake-ip 段，跳过「不可解析」断言");
        assertThrows(BizException.class,
            () -> HostAddressGuard.assertLlmUrlAllowed("https://nonexistent.invalid/v1", false));
    }

    /** 当前机器的 DNS 是否会把未定义域名也解析出来（fake-ip 劫持的迹象）。 */
    private static boolean dnsHijacksUnknownDomain() {
        try {
            java.net.InetAddress.getByName("nonexistent.invalid");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Clash / Surge 一类代理软件的 fake-ip 段（198.18.0.0/15）。
     * 开启 TUN 或 DNS 接管后，任何域名都会被解析到这里，由代理在本机还原；
     * 它不是私网、不是链路本地、也不是云元数据地址，放行不会扩大 SSRF 面。
     */
    @Test
    void proxyFakeIpRangeIsAllowed() {
        assertDoesNotThrow(() -> HostAddressGuard.assertLlmUrlAllowed("https://198.18.0.5/v1", false));
        assertDoesNotThrow(() -> HostAddressGuard.assertLlmUrlAllowed("https://198.19.255.254/v1", false));
        // 开发环境允许 http 时同样可用
        assertDoesNotThrow(() -> HostAddressGuard.assertLlmUrlAllowed("http://198.18.0.5/v1", true));
    }

    @Test
    void fakeIpRangeDoesNotBypassHttpsRequirement() {
        assertThrows(BizException.class,
            () -> HostAddressGuard.assertLlmUrlAllowed("http://198.18.0.5/v1", false));
    }

    @Test
    void rejectionMessageShowsResolvedAddress() {
        BizException e = assertThrows(BizException.class,
            () -> HostAddressGuard.assertLlmUrlAllowed("https://192.0.2.10/v1", false));
        org.junit.jupiter.api.Assertions.assertTrue(e.getMessage().contains("192.0.2.10"),
            "报错里应当带上实际解析到的地址，否则排查时无从判断是谁拦的");
    }
}
