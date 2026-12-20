package com.aiops.auth;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IpRegionServiceTest {

    private final IpRegionService svc = new IpRegionService("");

    @Test
    void lookup_publicIpReturnsReadableAddress() {
        String a = svc.lookup("114.114.114.114");
        assertNotNull(a, "公网 IP 应能查到归属地");
        assertFalse(a.contains("|"), "应为可读串：" + a);
        assertTrue(a.length() <= 64, "长度应截断到 64：" + a);

        assertNotNull(svc.lookup("8.8.8.8"), "境外公网 IP 也应返回结果");
    }

    @Test
    void lookup_privateRangesReturnNeiwang() {
        for (String ip : List.of("10.0.0.1", "10.255.255.255", "172.16.0.1", "172.31.255.254",
            "192.168.1.1", "192.168.255.255", "100.64.0.1", "100.127.255.255", "169.254.10.20")) {
            assertEquals("内网", svc.lookup(ip), ip);
        }
        // 172.32 已出 172.16/12，不能误判
        assertFalse("内网".equals(svc.lookup("172.32.0.1")), "172.32.0.1 不属于内网段");
    }

    @Test
    void lookup_loopbackReturnsBenji() {
        assertEquals("本机", svc.lookup("127.0.0.1"));
        assertEquals("本机", svc.lookup("::1"));
        assertEquals("本机", svc.lookup("0:0:0:0:0:0:0:1"));
    }

    @Test
    void lookup_invalidInputReturnsNull() {
        assertNull(svc.lookup(null));
        assertNull(svc.lookup(""));
        assertNull(svc.lookup("   "));
        assertNull(svc.lookup("abc"));
        assertNull(svc.lookup("1.2.3"));
        assertNull(svc.lookup("1.2.3.4.5"));
        assertNull(svc.lookup("256.1.1.1"));
        assertNull(svc.lookup("-1.0.0.1"));
        assertNull(svc.lookup("2001:db8::1"));
    }

    @Test
    void readable_stripsPlaceholdersAndCountry() {
        assertEquals("广东省 深圳市 电信", IpRegionService.readable("中国|0|广东省|深圳市|电信"));
        assertEquals("美国 加利福尼亚州", IpRegionService.readable("美国|0|加利福尼亚州|0|0"));
        assertNull(IpRegionService.readable("0|0|0|0|0"));
        assertNull(IpRegionService.readable(null));
    }

    @Test
    void missingDbDegradesToNullWithoutThrowing() {
        IpRegionService broken = new IpRegionService("C:/no/such/ip2region.xdb");
        assertNull(broken.lookup("114.114.114.114"), "库不可用时公网查不到，但不能抛异常");
        assertEquals("内网", broken.lookup("10.1.1.1"), "不依赖库的判断仍应生效");
        assertEquals("本机", broken.lookup("127.0.0.1"));
    }

    @Test
    void concurrentLookupsAreSafe() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Callable<String>> jobs = new ArrayList<>();
            for (int i = 0; i < 64; i++) {
                jobs.add(() -> svc.lookup("114.114.114.114"));
            }
            for (Future<String> f : pool.invokeAll(jobs)) {
                assertNotNull(f.get(), "并发查询不应失败");
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
