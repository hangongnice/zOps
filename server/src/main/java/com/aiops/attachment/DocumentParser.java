package com.aiops.attachment;

import jakarta.annotation.PreDestroy;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.hslf.usermodel.HSLFSlideShow;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.hwpf.HWPFDocument;
import org.apache.poi.hwpf.extractor.WordExtractor;
import org.apache.poi.sl.usermodel.SlideShow;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarFile;

/**
 * 把常见文档抽成纯文本。
 *
 * <p>不可信文档不在应用进程里解析：每次解析启动一个独立的、有堆/元空间/时间预算的
 * worker 子进程。超时或取消时父进程强制终止 worker，并立即释放唯一解析槽位，
 * 下一次解析不会被卡死的旧任务永久挡住。
 *
 * <p>worker 不启动 Spring，也不继承数据库、模型、SSH 等应用密钥环境变量。
 * 纯文本读取用有界流式读取，不会把整个文件读进内存。
 */
@Component
public class DocumentParser {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(DocumentParser.class);
    /** 解析文本上限：再大 AI 也读不完，且会撑大应用内存。 */
    static final int MAX_TEXT_CHARS = 20_000_000;
    private static final int TEXT_PAGE_CHARS = 4000;
    /** 单次解析的硬时间预算；包内测试入口可降低，生产固定 45 秒。 */
    static final long PARSE_TIMEOUT_SECONDS = 45;
    /** worker 结果文件上限，防止异常文档把父进程内存撑爆。 */
    private static final long MAX_RESULT_BYTES = 160L * 1024 * 1024;
    private static final String WORKER_MAIN = DocumentParserWorker.class.getName();
    private static final String BOOT_LAUNCHER = "org.springframework.boot.loader.launch.PropertiesLauncher";
    /** worker 允许继承的环境变量：只保留运行 JVM 所需的最小集合。 */
    private static final Set<String> ALLOWED_ENV = Set.of(
        "PATH", "SYSTEMROOT", "WINDIR", "TEMP", "TMP", "LANG", "LC_ALL", "TZ",
        "HOME", "USERPROFILE", "HOMEDRIVE", "HOMEPATH");

    // 有界准入：同时最多运行一个 worker。
    private final Semaphore slots = new Semaphore(1);
    private final AtomicReference<Process> activeWorker = new AtomicReference<>();
    private final AtomicBoolean stopping = new AtomicBoolean();
    /** 仅包内测试使用：让 worker 主动慢下来，验证硬超时与槽位恢复。 */
    private volatile long workerDelayMsForTest;

    public ParsedDocument parse(Path file, String name) {
        return parse(file, name, PARSE_TIMEOUT_SECONDS);
    }

    /** 包内测试入口：允许降低时间预算，验证超时后 worker 被终止且槽位释放。 */
    ParsedDocument parse(Path file, String name, long timeoutSeconds) {
        if (!slots.tryAcquire()) {
            throw new com.aiops.common.BizException(429, "文档解析繁忙，请稍后重试");
        }
        try {
            return parseIsolated(file, name, Math.max(1, timeoutSeconds));
        } finally {
            // 无论成功、失败、超时还是取消，槽位都在这里释放。
            slots.release();
        }
    }

    private ParsedDocument parseIsolated(Path file, String name, long timeoutSeconds) {
        if (stopping.get()) {
            return ParsedDocument.failed();
        }
        Path result = null;
        Process worker = null;
        try {
            result = Files.createTempFile("opsmind-parse-", ".json");
            ProcessBuilder builder = new ProcessBuilder(workerCommand(file, name, result));
            // 子进程不继承真实机密环境；只保留 JVM 运行需要的最小变量。
            builder.environment().keySet().removeIf(key -> !ALLOWED_ENV.contains(key.toUpperCase(Locale.ROOT)));
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            worker = builder.start();
            activeWorker.set(worker);
            onWorkerStarted(worker);
            // 注册 worker 之后再检查一次停止/中断：shutdown 可能恰好发生在
            // 第一次 stopping 检查之后、activeWorker.set 之前，此时 shutdown()
            // 读到的是空引用，必须在这里把刚启动的 worker 终止掉。
            if (stopping.get() || Thread.currentThread().isInterrupted()) {
                log.info("文档解析器正在停止，终止刚注册的 worker");
                worker.destroyForcibly();
                try {
                    worker.waitFor(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return ParsedDocument.failed();
            }
            if (!worker.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                log.warn("文档解析子进程超时（{}s），已强制终止", timeoutSeconds);
                worker.destroyForcibly();
                worker.waitFor(5, TimeUnit.SECONDS);
                return ParsedDocument.failed();
            }
            if (worker.exitValue() != 0) {
                log.warn("文档解析子进程失败，退出码 {}", worker.exitValue());
                return ParsedDocument.failed();
            }
            if (!Files.isRegularFile(result) || Files.size(result) > MAX_RESULT_BYTES) {
                log.warn("文档解析结果文件缺失或超过上限");
                return ParsedDocument.failed();
            }
            return new ObjectMapper().readValue(result.toFile(), ParsedDocument.class);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return ParsedDocument.failed();
        } catch (Exception e) {
            log.warn("无法完成隔离文档解析：{}", e.getClass().getSimpleName());
            return ParsedDocument.failed();
        } finally {
            if (worker != null) {
                if (worker.isAlive()) {
                    worker.destroyForcibly();
                    try {
                        worker.waitFor(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                activeWorker.compareAndSet(worker, null);
            }
            if (result != null) {
                try {
                    Files.deleteIfExists(result);
                } catch (IOException ignored) {
                    // 临时结果文件清理失败不影响主流程。
                }
            }
        }
    }

    /**
     * 构造 worker 启动命令。开发 classpath 与可运行 Boot JAR 两种形态都支持：
     * 单文件 Boot JAR 走 PropertiesLauncher，其余直接用 -cp。
     */
    List<String> workerCommand(Path file, String name, Path result) throws IOException {
        String javaBin = Path.of(System.getProperty("java.home"), "bin",
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")
                ? "java.exe" : "java").toString();
        String classpath = System.getProperty("java.class.path");
        String main = WORKER_MAIN;
        List<String> command = new ArrayList<>();
        command.add(javaBin);
        command.add("-Xmx256m");
        command.add("-XX:MaxMetaspaceSize=128m");
        command.add("-Dfile.encoding=UTF-8");
        command.add("-Dstdout.encoding=UTF-8");
        command.add("-Dstderr.encoding=UTF-8");
        // 仅供包内测试：让 worker 在解析前睡眠，验证父进程硬超时与后续恢复。
        if (workerDelayMsForTest > 0) {
            command.add("-Dopsmind.parse.test.delayMs=" + workerDelayMsForTest);
        }
        if (classpath != null && !classpath.contains(File.pathSeparator)
            && Files.isRegularFile(Path.of(classpath))) {
            try (JarFile jar = new JarFile(classpath)) {
                if (jar.getEntry("BOOT-INF/classes/") != null) {
                    command.add("-Dloader.main=" + WORKER_MAIN);
                    main = BOOT_LAUNCHER;
                }
            }
        }
        command.add("-cp");
        command.add(classpath == null ? "" : classpath);
        command.add(main);
        command.add(file.toAbsolutePath().toString());
        command.add(name == null ? "" : name);
        command.add(result.toAbsolutePath().toString());
        return command;
    }

    /** 包内测试接缝：worker 注册后立刻回调，用于复现 shutdown 与注册的竞态。 */
    protected void onWorkerStarted(Process worker) {
    }

    /** 仅包内测试：让 worker 延迟指定毫秒后再解析。 */
    void setWorkerDelayMsForTest(long delayMs) {
        this.workerDelayMsForTest = Math.max(0, delayMs);
    }

    /** 仅包内测试：确认没有遗留的 worker 进程。 */
    boolean hasActiveWorker() {
        Process worker = activeWorker.get();
        return worker != null && worker.isAlive();
    }

    @PreDestroy
    void shutdown() {
        stopping.set(true);
        Process worker = activeWorker.getAndSet(null);
        if (worker != null && worker.isAlive()) {
            worker.destroyForcibly();
        }
    }

    ParsedDocument parseAdmitted(Path file, String name) {
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        try {
            byte[] head = head(file, 8);
            if (lower.endsWith(".pdf")) {
                return isPdf(head) ? pdf(file) : ParsedDocument.failed();
            }
            if (lower.endsWith(".docx")) {
                return isZip(head) ? docx(file) : ParsedDocument.failed();
            }
            if (lower.endsWith(".doc")) {
                return isOle(head) ? doc(file) : ParsedDocument.failed();
            }
            if (lower.endsWith(".xlsx")) {
                return isZip(head) ? xlsx(file) : ParsedDocument.failed();
            }
            if (lower.endsWith(".xls")) {
                return isOle(head) ? xls(file) : ParsedDocument.failed();
            }
            if (lower.endsWith(".pptx")) {
                return isZip(head) ? pptx(file) : ParsedDocument.failed();
            }
            if (lower.endsWith(".ppt")) {
                return isOle(head) ? ppt(file) : ParsedDocument.failed();
            }
            if (isTextExt(lower)) {
                return text(file);
            }
            return ParsedDocument.unsupported();
        } catch (Exception e) {
            return ParsedDocument.failed();
        }
    }

    /** 与前端 accept 保持一致；不在名单里的按“仅保存”处理。 */
    static boolean isTextExt(String lower) {
        return lower.endsWith(".txt") || lower.endsWith(".log") || lower.endsWith(".conf")
            || lower.endsWith(".cfg") || lower.endsWith(".ini") || lower.endsWith(".yaml")
            || lower.endsWith(".yml") || lower.endsWith(".json") || lower.endsWith(".xml")
            || lower.endsWith(".md") || lower.endsWith(".csv") || lower.endsWith(".env")
            || lower.endsWith(".sh") || lower.endsWith(".py") || lower.endsWith(".js")
            || lower.endsWith(".ts") || lower.endsWith(".java") || lower.endsWith(".sql")
            || lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".rtf");
    }

    /**
     * 文本流式读取：先按严格 UTF-8 解码，失败再回退 GBK；
     * 读到 MAX_TEXT_CHARS 即停，不把整个文件读进内存。发现 NUL 视为二进制。
     */
    private ParsedDocument text(Path file) throws IOException {
        String value;
        try {
            value = readBounded(file, StandardCharsets.UTF_8, true);
        } catch (CharacterCodingException e) {
            value = readBounded(file, Charset.forName("GBK"), false);
        }
        if (value == null) {
            return ParsedDocument.unsupported();
        }
        if (value.isBlank()) {
            return ParsedDocument.ok("", List.of());
        }
        return wrapFixed(value);
    }

    /** 返回 null 表示二进制（含 NUL）；严格模式下编码错误抛出 CharacterCodingException。 */
    private static String readBounded(Path file, Charset charset, boolean strict) throws IOException {
        CharsetDecoder decoder = charset.newDecoder();
        if (strict) {
            decoder.onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        } else {
            decoder.onMalformedInput(CodingErrorAction.REPLACE)
                .onUnmappableCharacter(CodingErrorAction.REPLACE);
        }
        try (InputStream in = Files.newInputStream(file);
             Reader reader = new BufferedReader(new InputStreamReader(in, decoder))) {
            StringBuilder sb = new StringBuilder();
            char[] buffer = new char[8192];
            int n;
            while (sb.length() < MAX_TEXT_CHARS && (n = reader.read(buffer)) != -1) {
                int room = Math.min(n, MAX_TEXT_CHARS - sb.length());
                for (int i = 0; i < room; i++) {
                    if (buffer[i] == '\0') {
                        return null;
                    }
                }
                sb.append(buffer, 0, room);
                if (room < n) {
                    break;
                }
            }
            return sb.toString();
        }
    }

    private ParsedDocument pdf(Path file) throws IOException {
        try (PDDocument doc = Loader.loadPDF(file.toFile())) {
            PDFTextStripper stripper = new PDFTextStripper();
            StringBuilder all = new StringBuilder();
            List<ParsedDocument.Page> pages = new ArrayList<>();
            int count = doc.getNumberOfPages();
            for (int i = 1; i <= count; i++) {
                stripper.setStartPage(i);
                stripper.setEndPage(i);
                String page = stripper.getText(doc);
                int start = all.length();
                all.append(page);
                if (all.length() > MAX_TEXT_CHARS) {
                    all.setLength(MAX_TEXT_CHARS);
                    pages.add(new ParsedDocument.Page(i - 1, start, all.length()));
                    break;
                }
                pages.add(new ParsedDocument.Page(i - 1, start, all.length()));
            }
            return ParsedDocument.ok(all.toString(), pages);
        }
    }

    private ParsedDocument docx(Path file) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(Files.newInputStream(file))) {
            StringBuilder sb = new StringBuilder();
            appendDocx(doc.getBodyElements(), sb, 0);
            return wrapFixed(sb.toString());
        }
    }

    private void appendDocx(List<org.apache.poi.xwpf.usermodel.IBodyElement> elements, StringBuilder text, int depth) {
        if (depth > 32) throw new IllegalArgumentException("嵌套表格过深");
        for (var element : elements) {
            if (text.length() >= MAX_TEXT_CHARS) return;
            if (element instanceof XWPFParagraph p) text.append(p.getText()).append('\n');
            else if (element instanceof org.apache.poi.xwpf.usermodel.XWPFTable table) {
                for (var row : table.getRows()) {
                    for (var cell : row.getTableCells()) {
                        appendDocx(cell.getBodyElements(), text, depth + 1);
                        if (text.length() >= MAX_TEXT_CHARS) return;
                        text.append('\t');
                    }
                    text.append('\n');
                }
            }
        }
    }

    private ParsedDocument doc(Path file) throws IOException {
        try (HWPFDocument doc = new HWPFDocument(Files.newInputStream(file));
             WordExtractor ex = new WordExtractor(doc)) {
            return wrapFixed(ex.getText());
        }
    }

    private ParsedDocument xlsx(Path file) throws IOException {
        try (Workbook wb = new XSSFWorkbook(Files.newInputStream(file))) {
            return workbook(wb);
        }
    }

    private ParsedDocument xls(Path file) throws IOException {
        try (Workbook wb = new HSSFWorkbook(Files.newInputStream(file))) {
            return workbook(wb);
        }
    }

    private ParsedDocument pptx(Path file) throws IOException {
        try (SlideShow<?, ?> show = new XMLSlideShow(Files.newInputStream(file))) {
            return slides(show);
        }
    }

    private ParsedDocument ppt(Path file) throws IOException {
        try (SlideShow<?, ?> show = new HSLFSlideShow(Files.newInputStream(file))) {
            return slides(show);
        }
    }

    private ParsedDocument workbook(Workbook wb) {
        StringBuilder all = new StringBuilder();
        List<ParsedDocument.Page> pages = new ArrayList<>();
        for (int s = 0; s < wb.getNumberOfSheets(); s++) {
            int start = all.length();
            all.append("## ").append(wb.getSheetName(s)).append('\n');
            for (Row row : wb.getSheetAt(s)) {
                boolean first = true;
                for (Cell cell : row) {
                    if (!first) {
                        all.append('\t');
                    }
                    all.append(cellText(cell));
                    first = false;
                }
                all.append('\n');
                if (all.length() > MAX_TEXT_CHARS) {
                    break;
                }
            }
            pages.add(new ParsedDocument.Page(s, start, Math.min(all.length(), MAX_TEXT_CHARS)));
            if (all.length() > MAX_TEXT_CHARS) {
                all.setLength(MAX_TEXT_CHARS);
                break;
            }
        }
        return ParsedDocument.ok(all.toString(), pages);
    }

    private ParsedDocument slides(SlideShow<?, ?> show) {
        StringBuilder all = new StringBuilder();
        List<ParsedDocument.Page> pages = new ArrayList<>();
        var slideList = show.getSlides();
        for (int i = 0; i < slideList.size(); i++) {
            int start = all.length();
            all.append("## 第 ").append(i + 1).append(" 页\n");
            for (var shape : slideList.get(i).getShapes()) {
                if (shape instanceof org.apache.poi.sl.usermodel.TextShape ts && ts.getText() != null) {
                    all.append(ts.getText()).append('\n');
                }
            }
            pages.add(new ParsedDocument.Page(i, start, Math.min(all.length(), MAX_TEXT_CHARS)));
            if (all.length() > MAX_TEXT_CHARS) {
                all.setLength(MAX_TEXT_CHARS);
                break;
            }
        }
        return ParsedDocument.ok(all.toString(), pages);
    }

    private static String cellText(Cell cell) {
        try {
            return switch (cell.getCellType()) {
                case STRING -> cell.getStringCellValue();
                case NUMERIC -> String.valueOf(cell.getNumericCellValue());
                case BOOLEAN -> String.valueOf(cell.getBooleanCellValue());
                case FORMULA -> cell.getCellFormula();
                default -> "";
            };
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static ParsedDocument wrapFixed(String text) {
        String value = truncate(text == null ? "" : text);
        return ParsedDocument.ok(value, splitFixed(value));
    }

    private static List<ParsedDocument.Page> splitFixed(String text) {
        List<ParsedDocument.Page> pages = new ArrayList<>();
        if (text.isEmpty()) {
            return pages;
        }
        int index = 0;
        for (int start = 0; start < text.length(); start += TEXT_PAGE_CHARS) {
            int end = Math.min(text.length(), start + TEXT_PAGE_CHARS);
            pages.add(new ParsedDocument.Page(index++, start, end));
        }
        return pages;
    }

    private static String truncate(String text) {
        return text.length() > MAX_TEXT_CHARS ? text.substring(0, MAX_TEXT_CHARS) : text;
    }

    /** 保留给既有调用方的整段解码工具；新代码用 {@link #readBounded} 流式读取。 */
    static String decode(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, Charset.forName("GBK"));
        }
    }

    private static byte[] head(Path file, int n) throws IOException {
        try (var in = Files.newInputStream(file)) {
            return in.readNBytes(n);
        }
    }

    private static boolean isPdf(byte[] h) {
        return h.length >= 4 && h[0] == '%' && h[1] == 'P' && h[2] == 'D' && h[3] == 'F';
    }

    private static boolean isZip(byte[] h) {
        return h.length >= 2 && h[0] == 'P' && h[1] == 'K';
    }

    private static boolean isOle(byte[] h) {
        return h.length >= 4 && (h[0] & 0xFF) == 0xD0 && (h[1] & 0xFF) == 0xCF
            && (h[2] & 0xFF) == 0x11 && (h[3] & 0xFF) == 0xE0;
    }
}
