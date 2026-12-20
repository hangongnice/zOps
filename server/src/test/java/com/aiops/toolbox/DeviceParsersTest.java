package com.aiops.toolbox;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 主机配置解析与输入校验，全部喂字符串，不连主机。
 */
class DeviceParsersTest {
    @Test
    void acceptsCompleteIpv4AndIpv6Literals() {
        for (String value : List.of("192.0.2.53", "2001:db8::53", "::1", "2001:db8:0:1:2:3:4:53")) {
            assertTrue(DeviceParsers.isIpLiteral(value), value);
        }
    }

    @Test
    void rejectsIncompleteAddressesAndNonAddressSyntax() {
        for (String value : List.of("2001:db8:53", "2001:db8:53:", "2001:::53", "fe80::1%eth0",
                "[2001:db8::53]", "resolver.example", "192.0.2.053", "192.0.2.256")) {
            assertFalse(DeviceParsers.isIpLiteral(value), value);
        }
    }


    private static final String RAW = String.join("\n",
        "@@DNS",
        "223.5.5.5",
        "8.8.8.8",
        "@@HOSTS",
        "127.0.0.1 localhost",
        "192.168.1.25 debian",
        "@@HOSTNAME",
        "debian",
        "@@SWAP",
        "2147483648",
        "@@NTP",
        "ntp.aliyun.com",
        "@@TZ",
        "Asia/Shanghai",
        "@@TIME",
        "2026-11-11 00:30:00",
        "@@END",
        "");

    @Test
    void device_readsAllSections() {
        DeviceModels.DeviceInfo d = DeviceParsers.device(RAW);
        assertEquals(List.of("223.5.5.5", "8.8.8.8"), d.dns());
        assertTrue(d.hostsFile().contains("192.168.1.25 debian"));
        assertEquals("debian", d.hostname());
        assertEquals(2147483648L, d.swapBytes());
        assertEquals("ntp.aliyun.com", d.ntp());
        assertEquals("Asia/Shanghai", d.timeZone());
        assertEquals("2026-11-11 00:30:00", d.localTime());
    }

    @Test
    void device_toleratesMissingSections() {
        DeviceModels.DeviceInfo d = DeviceParsers.device("@@DNS\n@@HOSTS\n@@HOSTNAME\n");
        assertTrue(d.dns().isEmpty());
        assertEquals("", d.hostname());
        assertEquals(0, d.swapBytes());
    }

    @Test
    void hostname_rejectsShellMetacharacters() {
        assertTrue(DeviceParsers.isValidHostname("web-01"));
        assertTrue(DeviceParsers.isValidHostname("debian.local"));
        assertFalse(DeviceParsers.isValidHostname("a b"));
        assertFalse(DeviceParsers.isValidHostname("a;rm -rf /"));
        assertFalse(DeviceParsers.isValidHostname("$(id)"));
        assertFalse(DeviceParsers.isValidHostname("-x"));
        assertFalse(DeviceParsers.isValidHostname("../etc"));
    }

    @Test
    void timeZone_onlyAllowsSafeNames() {
        assertTrue(DeviceParsers.isValidTimeZone("Asia/Shanghai"));
        assertTrue(DeviceParsers.isValidTimeZone("UTC"));
        assertTrue(DeviceParsers.isValidTimeZone("Etc/GMT+8"));
        assertFalse(DeviceParsers.isValidTimeZone("/etc/passwd"));
        assertFalse(DeviceParsers.isValidTimeZone("../../etc/passwd"));
        assertFalse(DeviceParsers.isValidTimeZone("Asia/Shanghai; rm -rf /"));
        assertFalse(DeviceParsers.isValidTimeZone(""));
    }
}
