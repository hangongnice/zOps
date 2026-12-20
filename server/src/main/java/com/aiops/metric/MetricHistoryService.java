package com.aiops.metric;

import com.aiops.audit.AuditQueryService;
import com.aiops.audit.CommandAudit;
import com.aiops.common.BizException;
import com.aiops.host.Host;
import com.aiops.repo.MetricRepositories;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 监控历史查询与导出。
 *
 * <p>两件事共用一套「窗口 → 原始行 → 相邻速率」的计算：曲线和导出必须给出同一组数字，
 * 否则用户会拿导出的表格去质疑图上的点。
 *
 * <p>边界：
 *   - 时间窗最多 {@link #MAX_WINDOW_DAYS} 天；
 *   - 导出原始行最多 {@link #MAX_EXPORT_ROWS} 行，超限报具体错误，不静默截断；
 *   - 速率只在原始相邻样本上算，然后才抽稀，抽稀点之间不做区间平均。
 *
 * <p>速率返回 null 的几种情况：首点没有前一条、计数回退（重启/溢出）、间隔为 0、
 * 设备集合变化、所选设备在某一侧不存在。返回 null 而不是 0，前端会断线，
 * 不会画出一条假的平地。
 */
@Service
public class MetricHistoryService {
    private static final Logger log = LoggerFactory.getLogger(MetricHistoryService.class);

    public static final int MAX_WINDOW_DAYS = 7;
    public static final int MAX_EXPORT_ROWS = 100_000;
    public static final int MAX_POINTS = 2000;
    public static final String ALL = MetricSettingsService.ALL;

    private static final DateTimeFormatter CELL_TIME =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));

    private final MetricRepositories.HostMetricRepo repo;
    private final AuditQueryService audit;
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;
    private static final int PAGE_SIZE = 1000;

    public MetricHistoryService(MetricRepositories.HostMetricRepo repo, AuditQueryService audit) {
        this.repo = repo;
        this.audit = audit;
    }

    /** 一次历史查询的参数快照；导出与曲线都用它，切换页面不会改动已发出的请求。 */
    public record Query(Instant start, Instant end, int maxPoints, String disk, String network) {
    }

    public record Point(String t, Double cpu, Double mem, Double diskPct,
                        Double load1, Double load5, Double load15,
                        Double rxRate, Double txRate,
                        Double diskReadRate, Double diskWriteRate,
                        Double diskReadIops, Double diskWriteIops) {
    }

    public record Series(Long hostId, String hostName, String start, String end,
                         int maxPoints, String disk, String network,
                         List<String> networks, List<String> disks,
                         List<Point> points) {
    }

    /** 校验并补全时间窗：缺省回看 6 小时；上限 7 天；起点必须早于终点。 */
    public Query normalize(Instant start, Instant end, Integer maxPoints,
                           String disk, String network) {
        Instant to = end == null ? Instant.now() : end;
        Instant from = start == null ? to.minus(Duration.ofHours(6)) : start;
        if (!from.isBefore(to)) {
            throw new BizException(400, "开始时间必须早于结束时间");
        }
        if (Duration.between(from, to).compareTo(Duration.ofDays(MAX_WINDOW_DAYS)) > 0) {
            throw new BizException(400, "时间范围最多 " + MAX_WINDOW_DAYS + " 天");
        }
        int points = maxPoints == null ? 720 : Math.max(2, Math.min(maxPoints, MAX_POINTS));
        return new Query(from, to, points, deviceOrAll(disk), deviceOrAll(network));
    }

    private static String deviceOrAll(String v) {
        return v == null || v.isBlank() ? ALL : v.trim();
    }

    private record Parsed(HostMetric row, Map<String, long[]> net, Map<String, long[]> disk) { }
    private static Parsed parseSample(HostMetric row) {
        return new Parsed(row, MetricSnapshots.parseNet(row.getNetJson()), MetricSnapshots.parseDisk(row.getDiskJson()));
    }
    private static Point point(Parsed prev, Parsed current, Query q) {
        HostMetric m = current.row();
        Double[] r = rates(prev, current, q);
        return new Point(m.getCollectedAt().toString(), m.getCpuPct(), m.getMemPct(), m.getDiskPct(),
            m.getLoad1(), m.getLoad5(), m.getLoad15(), r[0], r[1], r[2], r[3], r[4], r[5]);
    }

    public record Snapshot(Long maxId, int count) { }

    private Snapshot snapshot(Host host, Query q, boolean requireRows) {
        Long maxId = repo.windowMaxId(host.getId(), q.start(), q.end());
        long count = maxId == null ? 0 : repo.windowCount(host.getId(), q.start(), q.end(), maxId);
        if (count > MAX_EXPORT_ROWS) throw new BizException(400, "时间范围内的采样超过 " + MAX_EXPORT_ROWS + " 行，请缩短时间范围");
        if (requireRows && count == 0) throw new BizException(400, "所选时间范围内没有监控数据，请调整时间范围后再导出");
        return new Snapshot(maxId, (int) count);
    }

    public Snapshot prepareExport(Host host, Query q) { return snapshot(host, q, true); }

    @FunctionalInterface
    private interface SampleConsumer { void accept(Parsed current, Parsed previous, int index) throws IOException; }

    private void forEachSample(Host host, Query q, Snapshot snapshot, boolean net, boolean disk,
                               SampleConsumer consumer) throws IOException {
        if (snapshot.count() == 0) return;
        Instant cursor = q.start();
        long cursorId = 0;
        int count = 0;
        Parsed previous = null;
        while (count < snapshot.count()) {
            List<HostMetric> page = repo.windowPage(host.getId(), q.start(), q.end(), snapshot.maxId(), cursor, cursorId, PAGE_SIZE);
            if (page.isEmpty()) break;
            for (HostMetric row : page) {
                if (count >= snapshot.count()) throw new BizException(409, "监控历史在读取时发生变化，请重新查询");
                if (entityManager != null && entityManager.contains(row)) entityManager.detach(row);
                Parsed current = new Parsed(row,
                    net ? MetricSnapshots.parseNet(row.getNetJson()) : Map.of(),
                    disk ? MetricSnapshots.parseDisk(row.getDiskJson()) : Map.of());
                consumer.accept(current, previous, count++);
                previous = current;
                cursor = row.getCollectedAt();
                cursorId = row.getId();
            }
        }
        if (count != snapshot.count()) throw new BizException(409, "监控历史在读取时发生变化，请重新查询");
    }

    /** 曲线按固定窗口分批读取，保留与旧版一致的等间距点。 */
    public Series series(Host host, Query q) {
        Snapshot snapshot = snapshot(host, q, false);
        List<Point> selected = new ArrayList<>();
        var nets = new java.util.LinkedHashSet<String>();
        var disks = new java.util.LinkedHashSet<String>();
        int wanted = Math.min(snapshot.count(), q.maxPoints());
        try {
            forEachSample(host, q, snapshot, true, true, (current, previous, index) -> {
                nets.addAll(current.net().keySet());
                disks.addAll(current.disk().keySet());
                if (selected.size() < wanted) {
                    int expected = wanted <= 1 ? 0 : (int) Math.round(selected.size() * (snapshot.count() - 1.0) / (wanted - 1));
                    if (index == expected) selected.add(point(previous, current, q));
                }
            });
        } catch (IOException impossible) { throw new IllegalStateException(impossible); }
        return new Series(host.getId(), host.getName(), q.start().toString(), q.end().toString(),
            q.maxPoints(), q.disk(), q.network(), List.copyOf(nets), List.copyOf(disks), selected);
    }

    /** 原始行 → 带速率的点；只解析每个采样一次。 */
    public List<Point> points(List<HostMetric> rows, Query q) {
        List<Point> out = new ArrayList<>(rows.size());
        Parsed prev = null;
        for (HostMetric m : rows) {
            Parsed current = parseSample(m);
            out.add(point(prev, current, q));
            prev = current;
        }
        return out;
    }

    /** {rxRate, txRate, diskReadRate, diskWriteRate, diskReadIops, diskWriteIops} */
    private static Double[] rates(Parsed prevSample, Parsed curSample, Query q) {
        Double[] out = new Double[]{null, null, null, null, null, null};
        if (prevSample == null) return out;
        HostMetric prev = prevSample.row();
        HostMetric cur = curSample.row();
        if (prev.getCollectedAt() == null || cur.getCollectedAt() == null) {
            return out;
        }
        double secs = Duration.between(prev.getCollectedAt(), cur.getCollectedAt()).toMillis() / 1000.0;
        if (secs <= 0) {
            return out;
        }
        Map<String, long[]> netPrev = prevSample.net();
        Map<String, long[]> netCur = curSample.net();
        Map<String, long[]> diskPrev = prevSample.disk();
        Map<String, long[]> diskCur = curSample.disk();

        /*
         * 合计不能直接拿两个累计总数作差：新插入一块网卡时，它的历史累计字节
         * 会被算成这一轮的流量，某块设备重置也会被别的设备增长掩盖掉。
         * 合计必须逐设备对差，任一台设备出现新增 / 消失 / 回退，整组合计就是 null。
         *
         * 只有两侧都没有设备快照（迁移前的老记录）时才退回旧口径：累计总数作差。
         */
        if (ALL.equals(q.network())) {
            out[0] = aggregateRate(netPrev, netCur, 0, secs,
                prev.getNetRxBytes(), cur.getNetRxBytes());
            out[1] = aggregateRate(netPrev, netCur, 1, secs,
                prev.getNetTxBytes(), cur.getNetTxBytes());
        } else {
            // 选单设备只要求这块设备两边都在、计数没回退；新增别的网卡不该断掉它的曲线
            out[0] = MetricDeviceParsers.rate(netPrev, netCur, q.network(), 0, secs);
            out[1] = MetricDeviceParsers.rate(netPrev, netCur, q.network(), 1, secs);
        }

        if (ALL.equals(q.disk())) {
            out[2] = aggregateRate(diskPrev, diskCur, 0, secs,
                prev.getDiskReadBytes(), cur.getDiskReadBytes());
            out[3] = aggregateRate(diskPrev, diskCur, 1, secs,
                prev.getDiskWriteBytes(), cur.getDiskWriteBytes());
            out[4] = aggregateRate(diskPrev, diskCur, 2, secs,
                prev.getDiskReads(), cur.getDiskReads());
            out[5] = aggregateRate(diskPrev, diskCur, 3, secs,
                prev.getDiskWrites(), cur.getDiskWrites());
        } else {
            out[2] = MetricDeviceParsers.rate(diskPrev, diskCur, q.disk(), 0, secs);
            out[3] = MetricDeviceParsers.rate(diskPrev, diskCur, q.disk(), 1, secs);
            out[4] = MetricDeviceParsers.rate(diskPrev, diskCur, q.disk(), 2, secs);
            out[5] = MetricDeviceParsers.rate(diskPrev, diskCur, q.disk(), 3, secs);
        }
        return out;
    }

    /**
     * 一组设备的合计速率：逐个设备算差，任一设备缺失 / 新增 / 回退则整体 null。
     * 两侧都没有快照时退回累计总数差（迁移前的老记录只存了合计）。
     */
    private static Double aggregateRate(Map<String, long[]> prev, Map<String, long[]> cur,
                                        int index, double seconds,
                                        Long legacyPrev, Long legacyCur) {
        if (prev.isEmpty() && cur.isEmpty()) {
            return rate(legacyPrev, legacyCur, seconds);
        }
        if (!MetricSnapshots.sameDevices(prev, cur)) {
            return null;
        }
        double delta = 0;
        for (Map.Entry<String, long[]> e : prev.entrySet()) {
            long[] a = e.getValue();
            long[] b = cur.get(e.getKey());
            if (a == null || b == null || a.length <= index || b.length <= index) {
                return null;
            }
            long d = b[index] - a[index];
            if (d < 0) {
                return null;
            }
            delta += d;
        }
        return MetricDeviceParsers.roundRate(delta / seconds);
    }

    private static Double rate(Long prev, Long cur, double seconds) {
        if (prev == null || cur == null || seconds <= 0 || cur < prev) {
            return null;
        }
        return MetricDeviceParsers.roundRate((cur - prev) / seconds);
    }

    /** 与旧接口一致的等间距抽稀：保留首点与最新点。 */
    static List<Point> downsample(List<Point> rows, int maxPoints) {
        if (rows.size() <= maxPoints) {
            return rows;
        }
        List<Point> out = new ArrayList<>(maxPoints);
        for (int i = 0; i < maxPoints; i++) {
            int index = (int) Math.round(i * (rows.size() - 1.0) / (maxPoints - 1));
            out.add(rows.get(Math.min(rows.size() - 1, index)));
        }
        return out;
    }

    /** 清空某台主机的指标历史（只删这一台；不碰告警、审计等其他数据）。 */
    public int clear(Host host, String operator) {
        int removed = repo.deleteByHostId(host.getId());
        auditOperation(host, operator, "清空主机指标历史", true, "删除 " + removed + " 条", 0);
        return removed;
    }

    /** 设置修改与清空的统一最小审计：主机 / 操作者 / 固定动作 / 结果。 */
    public void auditOperation(Host host, String operator, String action,
                               boolean ok, String detail, long durationMs) {
        try {
            audit.recordForHost(host, operator, "[监控设置] " + action, CommandAudit.SOURCE_SYSTEM,
                ok, detail, null, null, null, durationMs);
        } catch (RuntimeException e) {
            log.warn("监控操作审计写入失败：{}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 导出
    // ------------------------------------------------------------------

    /** 导出选项：指标种类与设备筛选都取发送时的快照。 */
    public record ExportOptions(List<String> metrics, String disk, String network) {
    }

    public enum Format { CSV, JSON, XLSX }

    static boolean multipleTables(ExportOptions opts) {
        return headers(opts).size() > 1;
    }

    private static final Map<String, String> METRIC_LABELS = new LinkedHashMap<>(Map.of(
        "cpu", "CPU", "mem", "内存", "load", "平均负载", "disk", "磁盘 I/O", "network", "网络"));

    /** 至少选一项；未知项直接拒绝（前端传错不能被当成「全导出」）。 */
    public ExportOptions normalizeMetrics(List<String> metrics, String disk, String network) {
        List<String> picked = new ArrayList<>();
        for (String m : metrics == null ? List.<String>of() : metrics) {
            String key = m == null ? "" : m.trim().toLowerCase(java.util.Locale.ROOT);
            if (!METRIC_LABELS.containsKey(key)) {
                throw new BizException(400, "不支持的导出指标：" + m);
            }
            if (!picked.contains(key)) {
                picked.add(key);
            }
        }
        if (picked.isEmpty()) {
            throw new BizException(400, "至少选择一个导出指标");
        }
        return new ExportOptions(picked, deviceOrAll(disk), deviceOrAll(network));
    }

    /** 校验命名参数 → Format；不认识的值报错而不是默认成 CSV。 */
    public static Format parseFormat(String raw) {
        String v = raw == null ? "" : raw.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (v) {
            case "", "csv" -> Format.CSV;
            case "json" -> Format.JSON;
            case "xlsx", "excel" -> Format.XLSX;
            default -> throw new BizException(400, "不支持的导出格式：" + raw);
        };
    }

    /** 导出文件名只用 hostId 与固定文字，主机名不进文件名（防路径与响应头注入）。 */
    public static String fileName(Long hostId, Format f) {
        String ext = f == Format.XLSX ? "xlsx" : f == Format.JSON ? "json" : "csv";
        return "host-" + hostId + "-metrics." + ext;
    }

    public static String contentType(Format f) {
        return switch (f) {
            case XLSX -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case JSON -> "application/json";
            case CSV -> "text/csv";
        };
    }

    /**
     * 取导出数据；超过 10 万行直接报错，绝不静默截断。
     *
     * <p>时间窗内一行都没有时同样报错：这时导出的文件只有表头，
     * 用户会以为导出坏了。明确告诉他「这个时间范围没有数据」比给一个空文件有用。
     */
    public List<HostMetric> exportRows(Host host, Query q) {
        List<HostMetric> rows = repo.window(host.getId(), q.start(), q.end(), MAX_EXPORT_ROWS + 1);
        if (rows.size() > MAX_EXPORT_ROWS) {
            throw new BizException(400, "时间范围内的采样超过 " + MAX_EXPORT_ROWS
                + " 行，请缩短时间范围后再导出");
        }
        if (rows.isEmpty()) {
            throw new BizException(400, "所选时间范围内没有监控数据，请调整时间范围后再导出");
        }
        return rows;
    }

    /**
     * 写导出内容。
     *
     * <p>单张 CSV 直接写出；多项指标（会拆成多张表）用 ZIP 打包；
     * JSON 是一个结构化对象；XLSX 用 SXSSF 流式写，只建三个复用样式。
     */
    public void write(List<HostMetric> rows, Host host, Query q, ExportOptions opts,
                      Format format, OutputStream out) throws IOException {
        List<Point> points = points(rows, q);
        writePoints(host, q, opts, format, out, (group, sink) -> {
            var samples = rows.iterator();
            for (int i = 0; i < points.size(); i++) sink.write(points.get(i), samples.next().getCollectedAt(), i);
        });
    }

    /** 预检后分批写出，跨批次保留前一条原始采样。 */
    public void writePaged(Host host, Query q, ExportOptions opts, Format format,
                           Snapshot snapshot, OutputStream out) throws IOException {
        writePoints(host, q, opts, format, out, (group, sink) -> {
            boolean net = group == null ? opts.metrics().contains("network") : group.equals("network");
            boolean disk = group == null ? opts.metrics().contains("disk") : group.equals("disk");
            forEachSample(host, q, snapshot, net, disk,
                (current, prev, index) -> sink.write(point(prev, current, q), current.row().getCollectedAt(), index));
        });
    }

    @FunctionalInterface
    private interface PointSink { void write(Point point, Instant collectedAt, int index) throws IOException; }

    /** CSV 每个 ZIP 条目重读一次，只解析该表的设备快照。其他格式一次写出全部指标。 */
    @FunctionalInterface
    private interface PointSource { void read(String group, PointSink sink) throws IOException; }

    private void writePoints(Host host, Query q, ExportOptions opts, Format format,
                             OutputStream out, PointSource source) throws IOException {
        switch (format) {
            case JSON -> writeJson(host, q, opts, source, out);
            case CSV -> writeCsv(opts, source, out);
            case XLSX -> writeXlsx(opts, source, out);
        }
    }

    private static Map<String, String[]> headers(ExportOptions opts) {
        Map<String, String[]> headers = new LinkedHashMap<>();
        if (opts.metrics().contains("cpu") || opts.metrics().contains("mem") || opts.metrics().contains("load")) {
            List<String> h = new ArrayList<>(List.of("时间"));
            if (opts.metrics().contains("cpu")) h.add("CPU %");
            if (opts.metrics().contains("mem")) h.add("内存 %");
            if (opts.metrics().contains("load")) h.addAll(List.of("负载 1 分钟", "负载 5 分钟", "负载 15 分钟"));
            headers.put("usage", h.toArray(String[]::new));
        }
        if (opts.metrics().contains("disk")) headers.put("disk", new String[]{"时间", "读 B/s", "写 B/s", "读 IOPS", "写 IOPS"});
        if (opts.metrics().contains("network")) headers.put("network", new String[]{"时间", "下行 B/s", "上行 B/s"});
        return headers;
    }

    private static String[] tableRow(String group, Point p, ExportOptions opts, String time) {
        if ("disk".equals(group)) return new String[]{time, num(p.diskReadRate()), num(p.diskWriteRate()), num(p.diskReadIops()), num(p.diskWriteIops())};
        if ("network".equals(group)) return new String[]{time, num(p.rxRate()), num(p.txRate())};
        List<String> row = new ArrayList<>(List.of(time));
        if (opts.metrics().contains("cpu")) row.add(num(p.cpu()));
        if (opts.metrics().contains("mem")) row.add(num(p.mem()));
        if (opts.metrics().contains("load")) row.addAll(List.of(num(p.load1()), num(p.load5()), num(p.load15())));
        return row.toArray(String[]::new);
    }

    private void writeCsv(ExportOptions opts, PointSource source, OutputStream out) throws IOException {
        var groups = headers(opts);
        ZipOutputStream zip = groups.size() > 1 ? new ZipOutputStream(out, StandardCharsets.UTF_8) : null;
        for (var entry : groups.entrySet()) {
            if (zip != null) zip.putNextEntry(new ZipEntry(tableTitle(entry.getKey()) + ".csv"));
            Writer writer = new OutputStreamWriter(zip == null ? out : zip, StandardCharsets.UTF_8);
            writer.write('\uFEFF');
            writeCsvRow(entry.getValue(), writer);
            source.read(entry.getKey(), (p, at, index) ->
                writeCsvRow(tableRow(entry.getKey(), p, opts, CELL_TIME.format(at)), writer));
            writer.flush();
            if (zip != null) zip.closeEntry();
        }
        if (zip != null) zip.finish();
    }

    private void writeJson(Host host, Query q, ExportOptions opts, PointSource source, OutputStream out) throws IOException {
        Writer writer = new OutputStreamWriter(out, StandardCharsets.UTF_8);
        writer.write("{\"hostId\":" + host.getId() + ",\"hostName\":\"" + jsonEscape(host.getName())
            + "\",\"start\":\"" + q.start() + "\",\"end\":\"" + q.end()
            + "\",\"disk\":\"" + jsonEscape(q.disk()) + "\",\"network\":\"" + jsonEscape(q.network()) + "\",\"metrics\":[");
        for (int i = 0; i < opts.metrics().size(); i++) {
            if (i > 0) writer.write(',');
            writer.write("\"" + jsonEscape(opts.metrics().get(i)) + "\"");
        }
        writer.write("],\"points\":[");
        source.read(null, (p, at, index) -> {
            if (index > 0) writer.write(',');
            StringBuilder sb = new StringBuilder(256).append("{\"t\":\"").append(p.t()).append('"');
            if (opts.metrics().contains("cpu")) sb.append(",\"cpu\":").append(jsonNum(p.cpu()));
            if (opts.metrics().contains("mem")) sb.append(",\"mem\":").append(jsonNum(p.mem()));
            if (opts.metrics().contains("load")) sb.append(",\"load1\":").append(jsonNum(p.load1())).append(",\"load5\":").append(jsonNum(p.load5())).append(",\"load15\":").append(jsonNum(p.load15()));
            if (opts.metrics().contains("disk")) sb.append(",\"diskReadRate\":").append(jsonNum(p.diskReadRate())).append(",\"diskWriteRate\":").append(jsonNum(p.diskWriteRate())).append(",\"diskReadIops\":").append(jsonNum(p.diskReadIops())).append(",\"diskWriteIops\":").append(jsonNum(p.diskWriteIops()));
            if (opts.metrics().contains("network")) sb.append(",\"rxRate\":").append(jsonNum(p.rxRate())).append(",\"txRate\":").append(jsonNum(p.txRate()));
            writer.write(sb.append('}').toString());
        });
        writer.write("]}");
        writer.flush();
    }

    private void writeXlsx(ExportOptions opts, PointSource source, OutputStream out) throws IOException {
        try (SXSSFWorkbook wb = new SXSSFWorkbook(200)) {
            wb.setCompressTempFiles(true);
            var headStyle = wb.createCellStyle(); var headFont = wb.createFont(); headFont.setBold(true); headStyle.setFont(headFont);
            var numStyle = wb.createCellStyle(); numStyle.setDataFormat(wb.createDataFormat().getFormat("0.00"));
            var sheets = new LinkedHashMap<String, org.apache.poi.xssf.streaming.SXSSFSheet>();
            for (var entry : headers(opts).entrySet()) {
                var sheet = wb.createSheet(sheets.isEmpty() ? "监控" : tableTitle(entry.getKey()));
                sheets.put(entry.getKey(), sheet);
                var row = sheet.createRow(0);
                for (int i = 0; i < entry.getValue().length; i++) { var cell = row.createCell(i); cell.setCellValue(entry.getValue()[i]); cell.setCellStyle(headStyle); }
                sheet.setColumnWidth(0, 22 * 256);
                for (int i = 1; i < 6; i++) sheet.setColumnWidth(i, 16 * 256);
            }
            source.read(null, (p, at, index) -> {
                String time = CELL_TIME.format(at);
                for (var entry : sheets.entrySet()) {
                    String[] values = tableRow(entry.getKey(), p, opts, time);
                    var row = entry.getValue().createRow(index + 1);
                    for (int col = 0; col < values.length; col++) {
                        var cell = row.createCell(col);
                        if (col > 0 && isNumber(values[col])) { cell.setCellValue(Double.parseDouble(values[col])); cell.setCellStyle(numStyle); }
                        else cell.setCellValue(values[col] == null ? "" : values[col]);
                    }
                }
            });
            wb.write(out);
        }
    }

    private static String tableTitle(String key) {
        return switch (key) {
            case "usage" -> "usage";
            case "disk" -> "disk-io";
            default -> "network";
        };
    }

    private static void writeCsvRow(String[] row, Writer w) throws IOException {
        for (int i = 0; i < row.length; i++) {
            if (i > 0) w.write(',');
            w.write(csvCell(row[i]));
        }
        w.write("\r\n");
    }

    /**
     * CSV 单元格转义。
     *
     * <p>公式注入：设备名、主机名都来自目标机，`=HYPERLINK(...)` 这类开头会被
     * Excel 当公式执行；一律加单引号前缀，让 Excel 按文本处理。
     */
    static String csvCell(String raw) {
        String v = raw == null ? "" : raw;
        if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0) {
            v = "'" + v;
        }
        if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
            v = "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }


    private static String jsonNum(Double v) {
        return v == null ? "null" : String.valueOf(v);
    }

    /** 只转义 JSON 必需的字符，避免设备名/主机名里的引号破坏结构。 */
    static String jsonEscape(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }

    private static boolean isNumber(String v) {
        if (v == null || v.isEmpty()) {
            return false;
        }
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if ((c < '0' || c > '9') && c != '.' && c != '-' && c != '+') {
                return false;
            }
        }
        return true;
    }

    /** 大部分采样已按两位小数取整，避免为每个单元格重新建立 Formatter。 */
    static String num(Double value) {
        if (value == null) return "";
        String text = value.toString();
        int dot = text.indexOf('.');
        if (dot >= 0 && text.indexOf('E') < 0) {
            int digits = text.length() - dot - 1;
            if (digits == 1) return text + "0";
            if (digits == 2) return text;
        }
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }

    /** 供控制器记录导出审计时使用的最小描述。 */
    public void auditExport(Host host, String operator, Query q, ExportOptions opts,
                            Format f, int rows, long elapsedMs) {
        String detail = f + " · " + String.join("/", opts.metrics()) + " · "
            + q.start() + " ~ " + q.end() + " · " + rows + " 行";
        auditOperation(host, operator, "导出监控数据", true, detail, elapsedMs);
    }
}
