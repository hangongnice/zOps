package com.aiops.attachment;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DocumentParserTest {

    private final DocumentParser parser = new DocumentParser();

    @TempDir
    Path dir;

    @Test
    void parses_txt_as_pages() throws Exception {
        Path f = dir.resolve("sample.txt");
        Files.writeString(f, "hello world", StandardCharsets.UTF_8);

        ParsedDocument d = parser.parse(f, "sample.txt");

        assertEquals(AgentAttachment.PARSE_OK, d.status());
        assertTrue(d.text().contains("hello"));
        assertEquals(1, d.pages().size());
    }

    @Test
    void parses_docx_paragraphs() throws Exception {
        Path f = dir.resolve("sample.docx");
        try (XWPFDocument doc = new XWPFDocument()) {
            doc.createParagraph().createRun().setText("季度报告正文");
            doc.createTable(1, 1).getRow(0).getCell(0).setText("表格关键数据");
            try (var out = Files.newOutputStream(f)) {
                doc.write(out);
            }
        }

        ParsedDocument d = parser.parse(f, "sample.docx");

        assertEquals(AgentAttachment.PARSE_OK, d.status());
        assertTrue(d.text().contains("季度报告正文"));
        assertTrue(d.text().contains("表格关键数据"));
    }

    @Test
    void parses_pdf_pages() throws Exception {
        Path f = dir.resolve("sample.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage();
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(50, 700);
                cs.showText("Hello PDF");
                cs.endText();
            }
            doc.save(f.toFile());
        }

        ParsedDocument d = parser.parse(f, "sample.pdf");

        assertEquals(AgentAttachment.PARSE_OK, d.status());
        assertTrue(d.text().contains("Hello PDF"));
        assertEquals(1, d.pages().size());
    }

    @Test
    void rejects_binary_disguised_as_txt() throws Exception {
        Path f = dir.resolve("binary.txt");
        Files.write(f, new byte[]{'a', 0, 'b'});

        ParsedDocument d = parser.parse(f, "binary.txt");

        assertEquals(AgentAttachment.PARSE_UNSUPPORTED, d.status());
    }

    @Test
    void unknown_extension_is_unsupported_but_keeps_file() throws Exception {
        Path f = dir.resolve("archive.zip");
        Files.write(f, new byte[]{'P', 'K', 3, 4});

        ParsedDocument d = parser.parse(f, "archive.zip");

        assertEquals(AgentAttachment.PARSE_UNSUPPORTED, d.status());
    }

    @Test
    void extension_mismatch_returns_failed() throws Exception {
        Path f = dir.resolve("fake.pdf");
        Files.writeString(f, "not a pdf");

        ParsedDocument d = parser.parse(f, "fake.pdf");

        assertEquals(AgentAttachment.PARSE_FAILED, d.status());
    }

    @Test
    void timeoutKillsWorkerAndNextParseRecovers() throws Exception {
        Path f = dir.resolve("slow.txt");
        Files.writeString(f, "hello timeout", StandardCharsets.UTF_8);

        // 让 worker 睡 30 秒，父进程 1 秒硬超时必须终止它并释放唯一槽位。
        parser.setWorkerDelayMsForTest(30_000);
        try {
            ParsedDocument timedOut = parser.parse(f, "slow.txt", 1);
            assertEquals(AgentAttachment.PARSE_FAILED, timedOut.status());
            assertFalse(parser.hasActiveWorker(), "超时后不应残留 worker 进程");
        } finally {
            parser.setWorkerDelayMsForTest(0);
        }

        // 槽位已释放：同一个 parser 下一次解析必须能成功，而不是 429。
        ParsedDocument recovered = parser.parse(f, "slow.txt");
        assertEquals(AgentAttachment.PARSE_OK, recovered.status());
        assertTrue(recovered.text().contains("hello timeout"));
    }

    @Test
    void shutdownDuringWorkerRegistrationLeavesNoWorker() throws Exception {
        Path f = dir.resolve("race.txt");
        Files.writeString(f, "race", StandardCharsets.UTF_8);

        DocumentParser racing = new DocumentParser() {
            @Override
            protected void onWorkerStarted(Process worker) {
                // 精确模拟 shutdown 落在「首次 stopping 检查之后、worker 注册完成」之间。
                shutdown();
            }
        };

        ParsedDocument d = racing.parse(f, "race.txt");

        assertEquals(AgentAttachment.PARSE_FAILED, d.status());
        assertFalse(racing.hasActiveWorker(), "停止后不得留下新启动的 worker");
    }

    @Test
    void shutdownBeforeParseStartsNoWorker() throws Exception {
        Path f = dir.resolve("stopped.txt");
        Files.writeString(f, "stopped", StandardCharsets.UTF_8);
        DocumentParser stopped = new DocumentParser();

        stopped.shutdown();
        ParsedDocument d = stopped.parse(f, "stopped.txt");

        assertEquals(AgentAttachment.PARSE_FAILED, d.status());
        assertFalse(stopped.hasActiveWorker());
    }
}
