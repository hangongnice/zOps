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
        assertThrows(BizException.class, () -> HostAddressGuard.validateLlmAddresses("example.com",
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
        assertThrows(BizException.class, () -> HostAddressGuard.assertLlmUrlAllowed("https://nonexistent.invalid/v1", false));
    }

    @Test
    void proxyAddressesCannotBeEnteredAsModelEndpoints() {
        for (String address : new String[]{"198.18.0.5", "198.19.255.254"}) {
            assertThrows(BizException.class, () -> HostAddressGuard.assertLlmUrlAllowedLenient("https://" + address + "/v1", false));
            assertThrows(BizException.class, () -> HostAddressGuard.assertLlmUrlAllowed("https://" + address + "/v1", false));
            assertThrows(BizException.class, () -> HostAddressGuard.assertLlmUrlAllowed("http://" + address + "/v1", true));
        }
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
