package com.aiops.metric;

import com.aiops.audit.AuditQueryService;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.repo.MetricRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 历史查询：时间窗边界、首点 null、先速率后抽稀、设备筛选、行数上限。
 *
 * <p>这些断言直接对应「图上不能出现假峰值/假平地」：速率一律在原始相邻样本上算，
 * 抽稀只发生在速率算完之后。
 */
class MetricHistoryServiceTest {

    private static final Instant T0 = Instant.parse("2026-11-16T00:00:00Z");

    private final MetricRepositories.HostMetricRepo repo =
        mock(MetricRepositories.HostMetricRepo.class);
    private final AuditQueryService audit = mock(AuditQueryService.class);
    private final MetricHistoryService service = new MetricHistoryService(repo, audit);

    private Host host;

    @BeforeEach
    void setUp() {
        host = new Host();
        host.setId(7L);
        host.setName("web-01");
        host.setHost("10.0.0.7");
        host.setPort(22);
        host.setCreatedBy("alice");
    }

    private void mockSeries(List<HostMetric> rows) {
        for (int i = 0; i < rows.size(); i++) org.springframework.test.util.ReflectionTestUtils.setField(rows.get(i), "id", (long) i + 1);
        when(repo.windowMaxId(eq(7L), any(), any())).thenReturn(rows.isEmpty() ? null : (long) rows.size());
        when(repo.windowCount(eq(7L), any(), any(), anyLong())).thenReturn((long) rows.size());
        when(repo.windowPage(eq(7L), any(), any(), anyLong(), any(), anyLong(), anyInt())).thenAnswer(inv -> {
            long maxId = inv.getArgument(3); Instant cursor = inv.getArgument(4); long id = inv.getArgument(5); int limit = inv.getArgument(6);
            return rows.stream().filter(row -> row.getId() <= maxId).filter(row -> row.getCollectedAt().isAfter(cursor)
                || (row.getCollectedAt().equals(cursor) && row.getId() > id)).limit(limit).toList();
        });
    }

    @Test
    void pagedExportsMatchLegacyAcrossBatchBoundaryAndExcludeLaterInsert() throws Exception {
        List<HostMetric> rows = new ArrayList<>();
        for (int i = 0; i < 1005; i++) {
            Instant t = T0.plusSeconds((i == 1000 ? 999 : i) * 10L);
            HostMetric m = metric(t, i * 1000L, i * 2000L);
            m.setNetJson(MetricSnapshots.netJson(Map.of("eth0", new long[]{i == 1001 ? 1 : i * 1000L, i * 2000L})));
            rows.add(m);
        }
        mockSeries(rows);
        var q = service.normalize(T0, T0.plusSeconds(11000), 2000, null, null);
        var opts = service.normalizeMetrics(List.of("cpu", "disk", "network"), null, null);
        var snapshot = service.prepareExport(host, q);
        var legacyPoints = service.points(rows, q);
        assertNull(legacyPoints.get(1000).rxRate(), "相同时间戳速率应为空");
        assertNull(legacyPoints.get(1001).rxRate(), "设备计数回退应为空");
        assertEquals(legacyPoints, service.series(host, q).points());
        for (var format : MetricHistoryService.Format.values()) {
            var legacy = new ByteArrayOutputStream();
            var paged = new ByteArrayOutputStream();
            service.write(rows, host, q, opts, format, legacy);
            service.writePaged(host, q, opts, format, snapshot, paged);
            if (format == MetricHistoryService.Format.JSON) {
                var mapper = new tools.jackson.databind.ObjectMapper();
                assertEquals(mapper.readTree(legacy.toString(java.nio.charset.StandardCharsets.UTF_8)),
                    mapper.readTree(paged.toString(java.nio.charset.StandardCharsets.UTF_8)));
            } else if (format == MetricHistoryService.Format.CSV) {
                try (var a = new ZipInputStream(new ByteArrayInputStream(legacy.toByteArray()));
                     var b = new ZipInputStream(new ByteArrayInputStream(paged.toByteArray()))) {
                    for (int i = 0; i < 3; i++) {
                        assertEquals(a.getNextEntry().getName(), b.getNextEntry().getName());
                        assertEquals(new String(a.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8),
                            new String(b.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                    }
                    assertNull(a.getNextEntry()); assertNull(b.getNextEntry());
                }
            } else {
                try (var a = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new ByteArrayInputStream(legacy.toByteArray()));
                     var b = new org.apache.poi.xssf.usermodel.XSSFWorkbook(new ByteArrayInputStream(paged.toByteArray()))) {
                    assertEquals(a.getNumberOfSheets(), b.getNumberOfSheets());
                    for (int i = 0; i < a.getNumberOfSheets(); i++) {
                        assertEquals(a.getSheetName(i), b.getSheetName(i));
                        assertEquals(a.getSheetAt(i).getLastRowNum(), b.getSheetAt(i).getLastRowNum());
                        for (int row : new int[]{0, 1, 1000, 1001, 1005})
                            assertEquals(a.getSheetAt(i).getRow(row).getCell(0).toString(), b.getSheetAt(i).getRow(row).getCell(0).toString());
                    }
                }
            }
        }
        HostMetric late = metric(T0.plusSeconds(20), 999, 999);
        org.springframework.test.util.ReflectionTestUtils.setField(late, "id", 1006L);
        rows.add(3, late);
        var out = new ByteArrayOutputStream();
        service.writePaged(host, q, opts, MetricHistoryService.Format.JSON, snapshot, out);
        var json = new tools.jackson.databind.ObjectMapper().readTree(out.toString(java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(1005, json.path("points").size(), "分页期间新增的行不能进入已固定的快照");
    }

    @Test
    void pagedExportRejectsEmptyAndOversizeBeforeOutput() {
        when(repo.windowMaxId(eq(7L), any(), any())).thenReturn(null, 100001L);
        when(repo.windowCount(eq(7L), any(), any(), anyLong())).thenReturn(100001L);
        var q = service.normalize(T0, T0.plusSeconds(60), null, null, null);
        assertEquals(400, assertThrows(BizException.class, () -> service.prepareExport(host, q)).getCode());
        assertEquals(400, assertThrows(BizException.class, () -> service.prepareExport(host, q)).getCode());
    }

    @Test
    void pagedExportPropagatesInterruptedOutput() {
        mockSeries(List.of(metric(T0, 0, 0), metric(T0.plusSeconds(10), 1000, 2000)));
        var q = service.normalize(T0, T0.plusSeconds(60), null, null, null);
        var snapshot = service.prepareExport(host, q);
        var out = new java.io.OutputStream() { public void write(int b) throws java.io.IOException { throw new java.io.IOException("closed"); } };
        assertThrows(java.io.IOException.class, () -> service.writePaged(host, q,
            service.normalizeMetrics(List.of("network"), null, null), MetricHistoryService.Format.JSON, snapshot, out));
    }

    @Test
    @DisplayName("时间范围最多 7 天，起点必须早于终点")
    void normalize_limitsWindow() {
        Instant end = T0.plus(Duration.ofDays(8));
        BizException tooLong = assertThrows(BizException.class,
            () -> service.normalize(T0, end, 100, null, null));
        assertEquals(400, tooLong.getCode());
        assertTrue(tooLong.getMessage().contains("7"));

        assertThrows(BizException.class,
            () -> service.normalize(T0, T0, 100, null, null), "同一起点终点不能查");

        MetricHistoryService.Query ok = service.normalize(T0, T0.plus(Duration.ofDays(7)), 100,
            null, null);
        assertEquals(MetricHistoryService.ALL, ok.disk());
        assertEquals(100, ok.maxPoints());
    }

    @Test
    @DisplayName("首点没有基线，速率是 null；相邻样本速率在原始行上算")
    void points_firstPointHasNullRate() {
        List<HostMetric> rows = List.of(
            metric(T0, 1000, 2000), metric(T0.plusSeconds(10), 2000, 4000));

        List<MetricHistoryService.Point> pts = service.points(rows,
            service.normalize(T0, T0.plusSeconds(60), 100, null, null));

        assertNull(pts.get(0).rxRate());
        assertNull(pts.get(0).txRate());
        assertEquals(100.0, pts.get(1).rxRate());
        assertEquals(200.0, pts.get(1).txRate());
    }

    @Test
    @DisplayName("先算速率再抽稀：抽稀不会把间隔平均成假峰值")
    void series_ratesBeforeDownsample() {
        List<HostMetric> rows = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            // 每 10 秒稳定增长 1000 字节 → 真实速率恒为 100 B/s
            rows.add(metric(T0.plusSeconds(10L * i), 1000L * i, 1000L * i));
        }
        mockSeries(rows);

        MetricHistoryService.Series s = service.series(host,
            service.normalize(T0, T0.plusSeconds(1000), 10, null, null));

        assertEquals(10, s.points().size());
        for (MetricHistoryService.Point p : s.points()) {
            if (p.rxRate() != null) {
                assertEquals(100.0, p.rxRate(), "抽稀点仍保留原始相邻速率");
            }
        }
        assertEquals(100.0, s.points().get(s.points().size() - 1).rxRate());
    }

    @Test
    @DisplayName("导出超 10 万行报具体错误，不静默截断")
    void exportRows_overLimitFails() {
        List<HostMetric> tooMany = new ArrayList<>();
        for (int i = 0; i < MetricHistoryService.MAX_EXPORT_ROWS + 1; i++) {
            tooMany.add(metric(T0, 1, 1));
        }
        when(repo.window(eq(7L), any(), any(), anyInt())).thenReturn(tooMany);

        BizException e = assertThrows(BizException.class, () -> service.exportRows(host,
            service.normalize(T0, T0.plusSeconds(60), null, null, null)));
        assertTrue(e.getMessage().contains("100000"));
    }

    @Test
    @DisplayName("按设备筛选：新增别的设备不影响该设备曲线")
    void series_deviceFilterSurvivesUnrelatedDeviceChanges() {
        HostMetric a = metric(T0, 0, 0);
        a.setNetJson(MetricSnapshots.netJson(Map.of("eth0", new long[]{1000, 1000})));
        HostMetric b = metric(T0.plusSeconds(10), 0, 0);
        b.setNetJson(MetricSnapshots.netJson(Map.of("eth0", new long[]{2000, 2000},
            "eth1", new long[]{1, 1})));
        mockSeries(List.of(a, b));

        MetricHistoryService.Series s = service.series(host,
            service.normalize(T0, T0.plusSeconds(60), 100, null, "eth0"));

        assertEquals(100.0, s.points().get(1).rxRate(), "新增 eth1 不该断掉 eth0 的曲线");
        assertEquals(List.of("eth0", "eth1"), s.networks());
    }

    @Test
    @DisplayName("按设备筛选：同一设备正常出速率，只取这一块网卡")
    void series_deviceFilterUsesSelectedDevice() {
        HostMetric a = metric(T0, 0, 0);
        a.setNetJson(MetricSnapshots.netJson(Map.of("eth0", new long[]{1000, 1000},
            "eth1", new long[]{5000, 5000})));
        HostMetric b = metric(T0.plusSeconds(10), 0, 0);
        b.setNetJson(MetricSnapshots.netJson(Map.of("eth0", new long[]{2000, 3000},
            "eth1", new long[]{9000, 9000})));
        mockSeries(List.of(a, b));

        MetricHistoryService.Series s = service.series(host,
            service.normalize(T0, T0.plusSeconds(60), 100, null, "eth1"));

        assertEquals(400.0, s.points().get(1).rxRate(), "只算 eth1，不能被 eth0 混进来");
        assertEquals(400.0, s.points().get(1).txRate());
    }

    @Test
    @DisplayName("旧记录没有设备 JSON：设备筛选返回 null，不伪造 0")
    void series_legacyRowsWithoutDeviceJsonAreNull() {
        mockSeries(List.of(
            metric(T0, 1000, 1000), metric(T0.plusSeconds(10), 2000, 2000)));

        MetricHistoryService.Series s = service.series(host,
            service.normalize(T0, T0.plusSeconds(60), 100, null, "eth0"));

        assertNull(s.points().get(1).rxRate());
        assertEquals(List.of(), s.networks());
        // 合计（all）仍能算出旧记录的网络速率
        MetricHistoryService.Series all = service.series(host,
            service.normalize(T0, T0.plusSeconds(60), 100, null, null));
        assertEquals(100.0, all.points().get(1).rxRate());
    }

    @Test
    @DisplayName("导出指标至少选一项，未知指标拒绝")
    void normalizeMetrics_validatesSelection() {
        assertThrows(BizException.class, () -> service.normalizeMetrics(List.of(), null, null));
        assertThrows(BizException.class,
            () -> service.normalizeMetrics(List.of("gpu"), null, null));

        MetricHistoryService.ExportOptions opts = service.normalizeMetrics(
            List.of("CPU", "cpu", "disk"), null, null);
        assertEquals(List.of("cpu", "disk"), opts.metrics());
    }

    @Test
    @DisplayName("CSV：公式注入前缀被转义，逗号与引号走标准引用")
    void csvCell_escapesFormulaAndQuotes() {
        // 公式前缀加单引号；含引号或逗号时按 RFC 4180 整体加引号、内部引号翻倍
        assertEquals("\"'=HYPERLINK(\"\"x\"\")\"", csv("=HYPERLINK(\"x\")"));
        assertEquals("'=1+1", csv("=1+1"));
        assertEquals("'-2", csv("-2"));
        assertEquals("\"a,b\"", csv("a,b"));
        assertEquals("\"say \"\"hi\"\"\"", csv("say \"hi\""));
        assertEquals("eth0", csv("eth0"));
    }

    @Test
    @DisplayName("CSV 转义后仍能被标准解析器还原成原来的字段")
    void csvCell_roundTripsThroughParser() {
        String[] raw = {"=HYPERLINK(\"x\")", "a,b", "say \"hi\"", "eth0", "普通文本"};
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < raw.length; i++) {
            if (i > 0) {
                line.append(',');
            }
            line.append(csv(raw[i]));
        }

        List<String> parsed = parseCsvLine(line.toString());

        assertEquals(raw.length, parsed.size(), "转义后字段数必须不变");
        assertEquals("'=HYPERLINK(\"x\")", parsed.get(0));
        assertEquals("a,b", parsed.get(1));
        assertEquals("say \"hi\"", parsed.get(2));
        assertEquals("eth0", parsed.get(3));
    }

    /** 极简 RFC 4180 解析器：只用于验证导出内容能被标准方式读回。 */
    private static List<String> parseCsvLine(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cur.append(c);
                }
            } else if (c == '"') {
                quoted = true;
            } else if (c == ',') {
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        out.add(cur.toString());
        return out;
    }

    @Test
    @DisplayName("单指标导出 CSV，多指标打成 ZIP")
    void write_csvSingleAndZip() throws Exception {
        List<HostMetric> rows = List.of(metric(T0, 0, 0), metric(T0.plusSeconds(10), 1000, 1000));
        MetricHistoryService.Query q = service.normalize(T0, T0.plusSeconds(60), null, null, null);

        ByteArrayOutputStream single = new ByteArrayOutputStream();
        service.write(rows, host, q,
            service.normalizeMetrics(List.of("network"), null, null),
            MetricHistoryService.Format.CSV, single);
        String csv = single.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFF时间,下行 B/s,上行 B/s"));
        assertTrue(csv.contains("100.00"));

        ByteArrayOutputStream zipBytes = new ByteArrayOutputStream();
        service.write(rows, host, q,
            service.normalizeMetrics(List.of("cpu", "network"), null, null),
            MetricHistoryService.Format.CSV, zipBytes);
        List<String> names = new ArrayList<>();
        try (ZipInputStream zip = new ZipInputStream(
            new ByteArrayInputStream(zipBytes.toByteArray()))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                names.add(e.getName());
            }
        }
        assertEquals(List.of("usage.csv", "network.csv"), names);
    }

    @Test
    @DisplayName("JSON 导出是结构化对象，null 保持 null")
    void write_json() throws Exception {
        List<HostMetric> rows = List.of(metric(T0, 0, 0), metric(T0.plusSeconds(10), 1000, 2000));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.write(rows, host, service.normalize(T0, T0.plusSeconds(60), null, null, null),
            service.normalizeMetrics(List.of("cpu", "network"), null, null),
            MetricHistoryService.Format.JSON, out);
        String json = out.toString(java.nio.charset.StandardCharsets.UTF_8);

        assertTrue(json.startsWith("{\"hostId\":7"));
        assertTrue(json.contains("\"points\":["));
        assertTrue(json.contains("\"rxRate\":null"), "首点速率必须是 null");
        assertTrue(json.contains("\"rxRate\":100.0"));
    }

    @Test
    @DisplayName("XLSX 导出能被 POI 读回，且首点是空单元格")
    void write_xlsx() throws Exception {
        List<HostMetric> rows = List.of(metric(T0, 0, 0), metric(T0.plusSeconds(10), 1000, 2000));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        service.write(rows, host, service.normalize(T0, T0.plusSeconds(60), null, null, null),
            service.normalizeMetrics(List.of("cpu", "mem", "load", "disk", "network"), null, null),
            MetricHistoryService.Format.XLSX, out);
        assertTrue(out.size() > 0);

        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(
            new ByteArrayInputStream(out.toByteArray()))) {
            assertEquals(3, wb.getNumberOfSheets());
            assertEquals("监控", wb.getSheetAt(0).getSheetName());
            assertNotNull(wb.getSheetAt(0).getRow(0));
            assertEquals("时间", wb.getSheetAt(0).getRow(0).getCell(0).getStringCellValue());
        }
    }

    @Test
    @DisplayName("文件名只用 hostId 与固定文字，不拼主机名")
    void fileName_isHostIdOnly() {
        assertEquals("host-7-metrics.csv",
            MetricHistoryService.fileName(7L, MetricHistoryService.Format.CSV));
        assertEquals("host-7-metrics.xlsx",
            MetricHistoryService.fileName(7L, MetricHistoryService.Format.XLSX));
        assertEquals("host-7-metrics.json",
            MetricHistoryService.fileName(7L, MetricHistoryService.Format.JSON));
    }

    @Test
    @DisplayName("清空只删目标主机的历史，并写审计")
    void clear_onlyTargetHost() {
        when(repo.deleteByHostId(7L)).thenReturn(42);

        Host host = new Host(); host.setId(7L);
        assertEquals(42, service.clear(host, "alice"));

        verify(repo).deleteByHostId(7L);
        verify(repo, org.mockito.Mockito.never()).deleteOlderThan(any());
        verify(audit).recordForHost(eq(host), eq("alice"), eq("[监控设置] 清空主机指标历史"),
            eq(com.aiops.audit.CommandAudit.SOURCE_SYSTEM), eq(true), any(), any(), any(),
            any(), anyLong());
    }

    @Test
    @DisplayName("不认识的导出行格式报错，不默认成 CSV")
    void parseFormat_rejectsUnknown() {
        assertEquals(MetricHistoryService.Format.CSV, MetricHistoryService.parseFormat(null));
        assertEquals(MetricHistoryService.Format.XLSX, MetricHistoryService.parseFormat("excel"));
        assertThrows(BizException.class, () -> MetricHistoryService.parseFormat("pdf"));
    }

    @Test
    @DisplayName("0 行导出直接报错，不给一个只有表头的空文件")
    void exportRows_zeroRowsIsAnError() {
        when(repo.window(eq(7L), any(), any(), anyInt())).thenReturn(List.of());

        BizException e = assertThrows(BizException.class, () -> service.exportRows(host,
            service.normalize(T0, T0.plusSeconds(60), null, null, null)));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("没有监控数据"));
    }

    @Test
    @DisplayName("导出的文件头与内容一致：ZIP 是 PK、CSV 带 BOM、JSON 可解析、xlsx 能被 POI 打开")
    void write_outputFormatIsValid() throws Exception {
        List<HostMetric> rows = List.of(metric(T0, 0, 0), metric(T0.plusSeconds(10), 1000, 2000));
        MetricHistoryService.Query q = service.normalize(T0, T0.plusSeconds(60), null, null, null);

        ByteArrayOutputStream zipOut = new ByteArrayOutputStream();
        service.write(rows, host, q,
            service.normalizeMetrics(List.of("cpu", "network"), null, null),
            MetricHistoryService.Format.CSV, zipOut);
        byte[] zipBytes = zipOut.toByteArray();
        assertEquals('P', (char) zipBytes[0]);
        assertEquals('K', (char) zipBytes[1]);

        ByteArrayOutputStream csvOut = new ByteArrayOutputStream();
        service.write(rows, host, q,
            service.normalizeMetrics(List.of("cpu"), null, null),
            MetricHistoryService.Format.CSV, csvOut);
        String csv = csvOut.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFF"), "CSV 要带 BOM，Excel 打开中文表头才不乱码");
        assertTrue(csv.contains("CPU %"));
        assertTrue(csv.endsWith("\r\n"), "每行都要有行结束符");

        ByteArrayOutputStream jsonOut = new ByteArrayOutputStream();
        service.write(rows, host, q,
            service.normalizeMetrics(List.of("cpu"), null, null),
            MetricHistoryService.Format.JSON, jsonOut);
        String json = jsonOut.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(json.trim().startsWith("{") && json.trim().endsWith("}"));

        ByteArrayOutputStream xlsxOut = new ByteArrayOutputStream();
        service.write(rows, host, q,
            service.normalizeMetrics(List.of("cpu"), null, null),
            MetricHistoryService.Format.XLSX, xlsxOut);
        byte[] xlsx = xlsxOut.toByteArray();
        assertEquals('P', (char) xlsx[0]);
        assertEquals('K', (char) xlsx[1]);
        try (var wb = new org.apache.poi.xssf.usermodel.XSSFWorkbook(
            new ByteArrayInputStream(xlsx))) {
            assertEquals(1, wb.getNumberOfSheets());
        }
    }

    private static String csv(String raw) {
        return MetricHistoryService.csvCell(raw);
    }

    private static HostMetric metric(Instant at, long rx, long tx) {
        HostMetric m = new HostMetric();
        m.setHostId(7L);
        m.setCollectedAt(at);
        m.setCpuPct(10.0);
        m.setMemPct(20.0);
        m.setDiskPct(30.0);
        m.setLoad1(0.5);
        m.setNetRxBytes(rx);
        m.setNetTxBytes(tx);
        return m;
    }
}
