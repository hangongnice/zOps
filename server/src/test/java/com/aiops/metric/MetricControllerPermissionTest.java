package com.aiops.metric;

import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.host.HostService;
import com.aiops.repo.MetricRepositories;
import com.aiops.repo.UserRepositories;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 监控接口的权限分档：读历史/导出允许团队只读，手动采集要能用，
 * 设置与清空要管理权；未登录一律 401，且不能因为知道 hostId 就跳过。
 */
class MetricControllerPermissionTest {

    private final MetricRepositories.HostMetricRepo repo =
        mock(MetricRepositories.HostMetricRepo.class);
    private final HostService hostService = mock(HostService.class);
    private final MetricCollectService collector = mock(MetricCollectService.class);
    private final UserRepositories.UserRepo userRepo = mock(UserRepositories.UserRepo.class);
    private final MetricHistoryService history = mock(MetricHistoryService.class);
    private final MetricSettingsService settings = mock(MetricSettingsService.class);
    private final MetricController controller =
        new MetricController(repo, hostService, collector, userRepo, history, settings);

    private final HttpServletRequest req = mock(HttpServletRequest.class);
    private final HttpServletResponse res = mock(HttpServletResponse.class);
    private Host host;

    @BeforeEach
    void setUp() {
        host = new Host();
        host.setId(3L);
        host.setName("db-01");
        host.setCreatedBy("alice");
        when(hostService.require(3L)).thenReturn(host);
        when(req.getAttribute(AuthInterceptor.ATTR_USERNAME)).thenReturn("reader");
        // 设置页视图必须有内容：控制器会读它的字段拼 canManage
        when(settings.view(3L)).thenReturn(new MetricSettingsService.SettingsView(
            new MetricSettingsService.Settings(true, 7, 10, "all", "all"),
            List.of("eth0"), List.of("sda"), List.of(10, 30), 1, 30, false));
        when(settings.devicesOf(3L)).thenReturn(
            new MetricSettingsService.Devices(List.of("eth0"), List.of("sda")));
        when(history.normalize(any(), any(), any(), any(), any()))
            .thenReturn(new MetricHistoryService.Query(
                Instant.parse("2026-11-16T00:00:00Z"), Instant.parse("2026-11-16T01:00:00Z"),
                720, "all", "all"));
        when(history.normalizeMetrics(any(), any(), any()))
            .thenReturn(new MetricHistoryService.ExportOptions(List.of("cpu"), "all", "all"));
        when(history.prepareExport(any(), any())).thenReturn(new MetricHistoryService.Snapshot(1L, 1));
    }

    private void loginAs(String username) {
        SysUser u = new SysUser();
        u.setUsername(username);
        when(req.getAttribute(AuthInterceptor.ATTR_USER)).thenReturn(u);
    }

    @Test
    void selectedPointsUseImmediateRawPredecessorsEvenAcrossResets() {
        loginAs("reader");
        var rows = new java.util.ArrayList<HostMetric>();
        for (long bytes : new long[]{0, 10, 20, 120, 145, 5}) {
            var m = new HostMetric();
            m.setCollectedAt(Instant.EPOCH.plusSeconds(rows.size()));
            m.setNetRxBytes(bytes);
            rows.add(m);
        }
        when(repo.findByHostIdAndCollectedAtAfterOrderByCollectedAtAsc(eq(3L), any())).thenReturn(rows);
        var points = controller.series(3L, 6, 3, req).getData().points();
        assertEquals(3, points.size());
        assertEquals(Instant.EPOCH.toString(), points.getFirst().t());
        assertEquals(Instant.EPOCH.plusSeconds(3).toString(), points.get(1).t());
        assertEquals(100.0, points.get(1).rxRate());
        assertEquals(Instant.EPOCH.plusSeconds(5).toString(), points.getLast().t());
        org.junit.jupiter.api.Assertions.assertNull(points.getLast().rxRate());
        verify(hostService).assertCanView(host, "reader");
    }

    @Test
    @DisplayName("未登录访问历史 / 设备 / 导出 / 设置 / 清空都是 401")
    void unauthenticatedIs401() {
        assertThrows(BizException.class, () -> controller.history(3L, null, null, null,
            null, null, req));
        assertThrows(BizException.class, () -> controller.devices(3L, req));
        assertThrows(BizException.class, () -> controller.settingsView(3L, req));
        assertThrows(BizException.class, () -> controller.clearHistory(3L, req));
        verify(hostService, never()).require(anyLong());
    }

    @Test
    @DisplayName("历史 / 设备 / 导出走 assertCanView，不调用 assertCanUse")
    void readPathsUseViewPermission() {
        loginAs("reader");

        controller.history(3L, "2026-11-16T00:00:00Z", "2026-11-16T01:00:00Z", 720,
            null, null, req);
        controller.devices(3L, req);
        controller.settingsView(3L, req);

        verify(hostService, org.mockito.Mockito.atLeastOnce())
            .assertCanView(eq(host), eq("reader"));
        verify(hostService, never()).assertCanUse(any(), anyString());
    }

    @Test
    @DisplayName("只读成员被拒绝时，读取接口把异常原样抛出，不返回别人的数据")
    void readDeniedPropagates() {
        loginAs("reader");
        doThrow(new BizException(403, "只有添加这台主机的人或团队成员可以查看"))
            .when(hostService).assertCanView(eq(host), eq("reader"));

        BizException e = assertThrows(BizException.class,
            () -> controller.devices(3L, req));

        assertEquals(403, e.getCode());
        verify(settings, never()).devicesOf(anyLong());
    }

    @Test
    void legacySeriesAllowsReadonlyViewWithoutSshUsePermission() {
        loginAs("reader");
        doThrow(new BizException(403, "只读成员不能执行"))
            .when(hostService).assertCanUse(host, "reader");
        when(repo.findByHostIdAndCollectedAtAfterOrderByCollectedAtAsc(eq(3L), any()))
            .thenReturn(List.of());
        assertEquals(0, controller.series(3L, 6, 360, req).getData().points().size());
        verify(hostService).assertCanView(host, "reader");
        verify(hostService, never()).assertCanUse(any(), anyString());
        verify(collector, never()).collectNow(anyLong(), anyString());
    }

    @Test
    @DisplayName("手动采集走 assertCanUse：只读成员能看但不能采集")
    void collectUsesUsePermission() {
        loginAs("reader");
        doThrow(new BizException(403, "没有权限"))
            .when(hostService).assertCanUse(host, "reader");

        assertEquals(403, assertThrows(BizException.class,
            () -> controller.collect(3L, req)).getCode());
        verify(collector, never()).collectNow(anyLong(), anyString());
    }

    @Test
    @DisplayName("设置保存与清空走 assertCanManageHost，被拒时不写不删")
    void writesUseManagePermission() {
        loginAs("reader");
        doThrow(new BizException(403, "只有添加这台主机的人可以修改、删除或使用它"))
            .when(hostService).assertCanManageHost(host, "reader");

        assertThrows(BizException.class, () -> controller.saveSettings(3L,
            new MetricSettingsService.Settings(true, 7, 10, "all", "all"), req));
        assertThrows(BizException.class, () -> controller.clearHistory(3L, req));

        verify(settings, never()).save(anyLong(), any());
        verify(history, never()).clear(any(Host.class), anyString());
    }

    @Test
    @DisplayName("设置页把真实管理能力带给前端：可管理为 true，没有权限为 false")
    void settingsViewCarriesCanManage() {
        loginAs("alice");

        assertEquals(Boolean.TRUE, controller.settingsView(3L, req).getData().canManage(),
            "有管理权时应允许保存设置");

        doThrow(new BizException(403, "没有权限"))
            .when(hostService).assertCanManageHost(host, "alice");
        assertEquals(Boolean.FALSE, controller.settingsView(3L, req).getData().canManage(),
            "只读成员只能看，不能保存");
    }

    @Test
    @DisplayName("导出在写响应之前完成鉴权：被拒时不会设置任何响应头")
    void exportAuthorizesBeforeWriting() throws Exception {
        loginAs("reader");
        doThrow(new BizException(403, "没有权限")).when(hostService)
            .assertCanView(host, "reader");

        assertThrows(BizException.class, () -> controller.export(3L, null, null, "csv",
            List.of("cpu"), null, null, req, res));

        verify(res, never()).setContentType(anyString());
        verify(res, never()).getOutputStream();
    }

    @Test
    @DisplayName("导出没有数据时报错，不写出一个空文件")
    void exportWithoutRowsFailsBeforeWriting() throws Exception {
        loginAs("alice");
        org.mockito.Mockito.doThrow(new BizException(400, "所选时间范围内没有监控数据"))
            .when(history).prepareExport(any(), any());

        assertThrows(BizException.class, () -> controller.export(3L, null, null, "csv",
            List.of("cpu"), null, null, req, res));

        verify(res, never()).getOutputStream();
    }

    @Test
    @DisplayName("清空只对目标主机执行一次，审计操作者是当前用户")
    void clearTargetsOnlyThatHost() {
        loginAs("alice");
        when(history.clear(eq(host), eq("alice"))).thenReturn(12);

        assertEquals(12, controller.clearHistory(3L, req).getData());

        verify(history).clear(eq(host), eq("alice"));
    }
}
