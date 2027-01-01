package com.aiops.metric;

import com.aiops.common.BizException;
import com.aiops.config.SysConfig;
import com.aiops.config.SystemConfigService;
import com.aiops.repo.MetricRepositories;
import com.aiops.repo.NoticeRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 按主机的采集设置：默认值、校验、隔离、坏配置降级。
 *
 * <p>设置整体存成一条 JSON，读写的键必须按 hostId 分开，
 * 一台主机的修改不能影响另一台。
 */
class MetricSettingsServiceTest {

    private final SystemConfigService config = mock(SystemConfigService.class);
    private final MetricRepositories.HostMetricRepo metricRepo =
        mock(MetricRepositories.HostMetricRepo.class);
    private final NoticeRepositories.SysConfigRepo configRepo =
        mock(NoticeRepositories.SysConfigRepo.class);
    private final Map<String, String> store = new java.util.HashMap<>();

    private MetricSettingsService service;

    @BeforeEach
    void setUp() {
        doAnswer(inv -> store.get(inv.<String>getArgument(0)))
            .when(config).get(anyString());
        doAnswer(inv -> {
            store.put(inv.getArgument(0), inv.getArgument(1));
            return null;
        }).when(config).set(anyString(), anyString());
        service = new MetricSettingsService(config, metricRepo, configRepo, 10_000);
    }

    @Test
    void cleanupDistinguishesMissingSettingsFromInvalidRetention() {
        when(config.all()).thenReturn(store);
        assertEquals(7, service.retentionForCleanup(List.of(1L)).get(1L));
        for (String raw : List.of(" ", "{", "[]", "null", "{}", "{\"retentionDays\":null}",
                "{\"retentionDays\":0}", "{\"retentionDays\":1.5}", "{\"retentionDays\":4294967297}",
                "{\"retentionDays\":\"bad\"}", "{\"retentionDays\":31}")) {
            store.put(service.keyOf(1L), raw);
            assertEquals(30, service.retentionForCleanup(List.of(1L)).get(1L), raw);
        }
        for (int days : List.of(1, 7, 30)) {
            store.put(service.keyOf(1L), "{\"enabled\":false,\"retentionDays\":" + days + "}");
            assertEquals(days, service.retentionForCleanup(List.of(1L)).get(1L));
        }
    }

    @Test
    void repeatedSettingsStayLocalToOneSnapshot() {
        when(config.all()).thenReturn(store);
        store.put(service.keyOf(1L), "{\"enabled\":false}");
        store.put(service.keyOf(2L), "{\"enabled\":false}");
        var first = service.getAll(List.of(1L, 2L));
        store.put(service.keyOf(1L), "{\"enabled\":true}");
        var second = service.getAll(List.of(1L, 2L));
        assertFalse(first.get(1L).enabled());
        assertTrue(second.get(1L).enabled());
        assertFalse(second.get(2L).enabled());
    }

    @Test
    void bulkSettingsUseOneSnapshotAndOnlyRequestedHosts() {
        when(config.all()).thenReturn(Map.of(
            service.keyOf(1L), "{\"enabled\":false,\"intervalSeconds\":60}",
            service.keyOf(2L), "{",
            service.keyOf(4L), "{\"enabled\":false}"));
        var result = service.getAll(List.of(1L, 2L, 3L));
        assertEquals(3, result.size());
        assertFalse(result.get(1L).enabled());
        assertEquals(60, result.get(1L).intervalSeconds());
        assertEquals(service.defaults(), result.get(2L));
        assertEquals(service.defaults(), result.get(3L));
        assertFalse(result.containsKey(4L));
        verify(config).all();
        verify(config, never()).get(anyString());
    }

    @Test
    @DisplayName("没设置过时：开启、保留 7 天、间隔取环境配置、设备为所有")
    void defaults() {
        MetricSettingsService.Settings s = service.get(1L);

        assertTrue(s.enabled());
        assertEquals(7, s.retentionDays());
        assertEquals(10, s.intervalSeconds());
        assertEquals(MetricSettingsService.ALL, s.network());
        assertEquals(MetricSettingsService.ALL, s.disk());
    }

    @Test
    @DisplayName("保存后按主机隔离读取，且只写一条 sys_config")
    void save_isolatedPerHost() {
        // 主机 1 采到过 eth0 / sda
        HostMetric m1 = new HostMetric();
        m1.setNetJson("{\"eth0\":{\"rx\":1,\"tx\":2}}");
        m1.setDiskJson("{\"sda\":{\"rb\":1,\"wb\":2}}");
        when(metricRepo.findFirstByHostIdOrderByCollectedAtDesc(1L)).thenReturn(Optional.of(m1));
        when(metricRepo.findFirstByHostIdOrderByCollectedAtDesc(2L)).thenReturn(Optional.empty());

        service.save(1L, new MetricSettingsService.Settings(false, 3, 60, "eth0", "sda"));

        MetricSettingsService.Settings one = service.get(1L);
        assertFalse(one.enabled());
        assertEquals(3, one.retentionDays());
        assertEquals(60, one.intervalSeconds());
        assertEquals("eth0", one.network());
        assertEquals("sda", one.disk());

        // 主机 2 没被写过，仍是默认值
        assertEquals(7, service.get(2L).retentionDays());
        assertTrue(service.get(2L).enabled());
        assertTrue(store.containsKey("ops.metric_host.1"));
        assertFalse(store.containsKey("ops.metric_host.2"), "写一台不能顺带写另一台");
    }

    @Test
    @DisplayName("保留天数越界 / 间隔不在档位 / 未知设备一律拒绝")
    void save_validatesAllFields() {
        when(metricRepo.findFirstByHostIdOrderByCollectedAtDesc(1L))
            .thenReturn(Optional.of(metricWith("eth0", "sda")));

        assertThrows(BizException.class, () -> service.save(1L,
            new MetricSettingsService.Settings(true, 0, 10, null, null)));
        assertThrows(BizException.class, () -> service.save(1L,
            new MetricSettingsService.Settings(true, 31, 10, null, null)));
        assertThrows(BizException.class, () -> service.save(1L,
            new MetricSettingsService.Settings(true, 7, 15, null, null)));
        assertThrows(BizException.class, () -> service.save(1L,
            new MetricSettingsService.Settings(true, 7, 10, "eth9", null)));
        assertThrows(BizException.class, () -> service.save(1L,
            new MetricSettingsService.Settings(true, 7, 10, null, "sdz")));

        verify(config, never()).set(eq("ops.metric_host.1"), anyString());
    }

    @Test
    @DisplayName("空设备名按「所有」保存，已有设备名原样保留")
    void save_normalizesAll() {
        when(metricRepo.findFirstByHostIdOrderByCollectedAtDesc(1L))
            .thenReturn(Optional.of(metricWith("eth0", "sda")));

        MetricSettingsService.Settings saved = service.save(1L,
            new MetricSettingsService.Settings(true, 7, 30, " ", "sda"));

        assertEquals(MetricSettingsService.ALL, saved.network());
        assertEquals("sda", saved.disk());
    }

    @Test
    @DisplayName("坏 JSON 退回默认值，不让一条配置把采集停掉")
    void get_corruptConfigFallsBack() {
        store.put("ops.metric_host.1", "{not json");

        MetricSettingsService.Settings s = service.get(1L);

        assertTrue(s.enabled());
        assertEquals(7, s.retentionDays());
    }

    @Test
    @DisplayName("设置页视图带设备清单与可选档位，不连 SSH")
    void view_includesDevices() {
        store.put("ops.metric_host.1", "{\"enabled\":true,\"retentionDays\":2,"
            + "\"intervalSeconds\":300,\"network\":\"all\",\"disk\":\"all\"}");
        when(metricRepo.findFirstByHostIdOrderByCollectedAtDesc(1L))
            .thenReturn(Optional.of(metricWith("eth0", "sda")));

        MetricSettingsService.SettingsView v = service.view(1L);

        assertEquals(2, v.settings().retentionDays());
        assertEquals(List.of("eth0"), v.networks());
        assertEquals(List.of("sda"), v.disks());
        assertEquals(List.of(10, 30, 60, 300, 600), v.intervals());
    }

    @Test
    @DisplayName("已删除主机的设置键被清理，现存主机的保留")
    void pruneOrphans_removesOnlyMissingHosts() {
        SysConfig a = config("ops.metric_host.1", "{}");
        SysConfig b = config("ops.metric_host.2", "{}");
        SysConfig other = config("system.name", "x");
        when(configRepo.findByKeyStartingWith(MetricSettingsService.KEY_PREFIX)).thenReturn(List.of(a, b, other));

        // 1 号主机还在，2 号已经没了
        service.pruneOrphans(() -> java.util.Set.of(1L));

        verify(configRepo).deleteById("ops.metric_host.2");
        verify(configRepo, never()).deleteById("ops.metric_host.1");
        verify(configRepo, never()).deleteById("system.name");
    }

    @Test
    @DisplayName("清理孤儿键时先让配置缓存失效，否则删了还在缓存里")
    void pruneOrphans_invalidatesConfigCache() {
        when(configRepo.findByKeyStartingWith(MetricSettingsService.KEY_PREFIX)).thenReturn(List.of(config("ops.metric_host.9", "{\"enabled\":true}")));

        service.pruneOrphans(java.util.Set::of);

        // 先写空值（这一步会让 SystemConfigService 的缓存失效），再删掉那一行
        verify(config).set("ops.metric_host.9", "");
        verify(configRepo).deleteById("ops.metric_host.9");
    }

    @Test
    @DisplayName("键名后缀不是主机 ID 的坏键会被清掉")
    void pruneOrphans_removesMalformedKey() {
        when(configRepo.findByKeyStartingWith(MetricSettingsService.KEY_PREFIX)).thenReturn(List.of(config("ops.metric_host.abc", "{}")));

        service.pruneOrphans(java.util.Set::of);

        verify(configRepo).deleteById("ops.metric_host.abc");
    }

    @Test
    @DisplayName("环境里的采集间隔向下取到固定档位")
    void snapInterval() {
        assertEquals(10, MetricSettingsService.snapInterval(1));
        assertEquals(30, MetricSettingsService.snapInterval(30));
        assertEquals(30, MetricSettingsService.snapInterval(59));
        assertEquals(600, MetricSettingsService.snapInterval(800));
    }

    private static SysConfig config(String key, String value) {
        SysConfig c = new SysConfig();
        c.setKey(key);
        c.setValue(value);
        return c;
    }

    private static HostMetric metricWith(String nic, String disk) {
        HostMetric m = new HostMetric();
        m.setNetJson("{\"" + nic + "\":{\"rx\":1,\"tx\":2}}");
        m.setDiskJson("{\"" + disk + "\":{\"rb\":1,\"wb\":2}}");
        return m;
    }
}
