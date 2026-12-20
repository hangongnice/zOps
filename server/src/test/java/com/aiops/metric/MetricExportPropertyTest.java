package com.aiops.metric;

import com.aiops.host.Host;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.zip.ZipInputStream;
import static org.junit.jupiter.api.Assertions.*;

class MetricExportPropertyTest {
    private static void add(MessageDigest digest, String text) {
        digest.update(text.getBytes(StandardCharsets.UTF_8));
        digest.update((byte) 0);
    }

    @Test void decimalOutputAgreesWithTheOriginalFormatter() {
        var random = new Random(20261215);
        assertEquals("", MetricHistoryService.num(null));
        for (double value : new double[]{-0.0, 0, 0.125, -0.005, 1e-6, 1e7, Double.MAX_VALUE, Double.NaN, Double.POSITIVE_INFINITY})
            assertEquals(String.format(Locale.ROOT, "%.2f", value), MetricHistoryService.num(value));
        for (int i = 0; i < 5000; i++) {
            double value = i % 2 == 0 ? random.nextInt(1_000_000) / 100.0 : Double.longBitsToDouble(random.nextLong());
            assertEquals(String.format(Locale.ROOT, "%.2f", value), MetricHistoryService.num(value));
        }
    }

    @Test void everyNonEmptyMetricCombinationPreservesExportedValues() throws Exception {
        var service = new MetricHistoryService(null, null);
        var host = new Host();
        host.setId(7L);
        host.setName("主机,\"A\"\nB");
        Instant start = Instant.parse("2026-12-15T02:00:00Z");
        var q = service.normalize(start, start.plusSeconds(180), 100, null, null);
        var rows = new ArrayList<HostMetric>();
        for (int i = 0; i < 17; i++) {
            var m = new HostMetric();
            m.setCollectedAt(start.plusSeconds((i == 5 ? 4 : i) * 10L));
            m.setCpuPct(i == 7 ? null : i * 0.125);
            m.setMemPct(31.5);
            m.setLoad1(i / 3.0);
            m.setNetJson(MetricSnapshots.netJson(Map.of("eth0", new long[]{i == 10 ? 1 : 33L * i, 7L * i})));
            m.setDiskJson(MetricSnapshots.diskJson(Map.of("sda", new long[]{5L*i, 6L*i, i, i/3})));
            rows.add(m);
        }
        var fields = List.of("cpu","mem","load","network","disk");
        for (var format : MetricHistoryService.Format.values()) {
            var digest = MessageDigest.getInstance("SHA-256");
            for (int mask = 1; mask < 1 << fields.size(); mask++) {
                var metrics = new ArrayList<String>();
                for (int bit = 0; bit < fields.size(); bit++) if ((mask & (1 << bit)) != 0) metrics.add(fields.get(bit));
                var opts = service.normalizeMetrics(metrics, null, null);
                var out = new ByteArrayOutputStream();
                service.write(rows, host, q, opts, format, out);
                byte[] bytes = out.toByteArray();
                var in = new ByteArrayInputStream(bytes);
                if (format == MetricHistoryService.Format.XLSX) {
                    try (var workbook = new XSSFWorkbook(in)) {
                        for (var sheet : workbook) {
                            add(digest, sheet.getSheetName());
                            assertEquals(rows.size() + 1, sheet.getPhysicalNumberOfRows());
                            for (var row : sheet) for (var cell : row) {
                                add(digest, cell.getAddress() + "/" + cell.getCellType() + "/" + cell);
                            }
                        }
                    }
                } else if (format == MetricHistoryService.Format.CSV && bytes[0] == 'P') {
                    try (var zip = new ZipInputStream(in)) {
                        for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                            add(digest, entry.getName());
                            digest.update(zip.readAllBytes());
                        }
                    }
                } else digest.update(bytes);
            }
            // 合并两条导出路径前生成。忽略压缩时间戳，保留文件名、工作表、单元格类型与内容。
            String expected = switch (format) {
                case CSV -> "3a450ed799251f8d557808c6937c7ab4dc76c352208c076d2db0e2885996a018";
                case JSON -> "af766c2726f15c229a726d75f376d1ed1b016dd790436829afe0714aa4d2b8e1";
                case XLSX -> "f5a0547dd9c3e952cdd870e0b8dbc25fa9fdba711331d177a659b83d419505fd";
            };
            assertEquals(expected, HexFormat.of().formatHex(digest.digest()), format.name());
        }
    }
}
