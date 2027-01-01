package com.aiops.attachment;

import com.aiops.common.BizException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AttachmentProgressTest {
    @TempDir Path root;
    private final AttachmentRepo repo = mock(AttachmentRepo.class);

    private AgentAttachment attachment(long id) {
        var a = new AgentAttachment();
        a.setId(id);
        a.setOwnerId(1L);
        a.setFileName("sample.txt");
        when(repo.findById(id)).thenReturn(Optional.of(a));
        return a;
    }

    @Test
    void pagesRoundTripIndividuallyAndAdvanceByUtf16Offsets() throws Exception {
        var service = new AttachmentService(repo, new DocumentParser(), root.toString());
        var a = attachment(1);
        Path file = root.resolve("extracted.txt");
        a.setExtractedPath(file.toString());
        a.setParseStatus(AgentAttachment.PARSE_OK);
        for (String text : List.of("甲😀乙", "😀😀", "甲😀", "😀", "x".repeat(11999) + "😀尾")) {
            Files.writeString(file, text);
            a.setCharCount(text.length());
            for (int limit : text.length() > 100 ? new int[]{12001} : new int[]{2, 1, 3}) {
                StringBuilder joined = new StringBuilder();
                while (joined.length() < text.length()) {
                    var page = service.read(1, 1, joined.length(), limit);
                    assertEquals(joined.length(), page.start());
                    assertTrue(page.end() > page.start());
                    int allowed = limit == 1 ? Character.charCount(text.codePointAt(page.start())) : Math.min(12000, limit);
                    assertTrue(page.text().length() <= allowed);
                    joined.append(new String(page.text().getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
                    assertEquals(joined.length(), page.end());
                    assertEquals(page.end() < text.length(), page.hasMore());
                }
                assertEquals(text, joined.toString());
            }
        }
    }

    @Test
    void offsetInsidePairIncludesWholeCharacterAndReportsActualStart() throws Exception {
        var service = new AttachmentService(repo, new DocumentParser(), root.toString());
        var a = attachment(1);
        a.setExtractedPath(Files.writeString(root.resolve("extracted.txt"), "甲😀乙").toString());
        a.setCharCount(4);
        a.setParseStatus(AgentAttachment.PARSE_OK);
        assertEquals(new AttachmentService.ReadResult("sample.txt", "😀", 1, 3, 4, true, 0),
            service.read(1, 1, 2, 1));
        assertEquals(403, assertThrows(BizException.class, () -> service.read(2, 1, 2, 1)).getCode());
        Files.write(Path.of(a.getExtractedPath()), new byte[]{(byte) 0xf0, (byte) 0x9f});
        assertEquals(500, assertThrows(BizException.class, () -> service.read(1, 1, 0, 1)).getCode());
    }

    @Test
    void snippetTrimsSplitPairsAtBothContextEdges() throws Exception {
        var service = new AttachmentService(repo, new DocumentParser(), root.toString());
        var a = attachment(1);
        String context = "a".repeat(119) + "中" + "b".repeat(119);
        String text = "😀" + context + "😀";
        a.setExtractedPath(Files.writeString(root.resolve("extracted.txt"), text).toString());
        a.setCharCount(text.length());
        a.setParseStatus(AgentAttachment.PARSE_OK);
        assertEquals(List.of(new AttachmentService.Hit(121, context)), service.search(1, 1, "中", 1));
    }

    @Test
    void readAdvancesOrFailsWhenExtractedTextIsTruncated() throws Exception {
        var service = new AttachmentService(repo, new DocumentParser(), root.toString());
        var a = attachment(1);
        String text = "甲😀乙尾";
        Path file = Files.writeString(root.resolve("extracted.txt"), text);
        a.setExtractedPath(file.toString());
        a.setCharCount(text.length());
        a.setParseStatus(AgentAttachment.PARSE_OK);

        assertEquals("乙尾", service.read(1, 1, 3, 10).text());
        assertFalse(service.read(1, 1, Integer.MAX_VALUE, 10).hasMore());
        Files.writeString(file, "甲");
        for (int offset : List.of(1, 3, 0)) {
            assertEquals(500, assertThrows(BizException.class, () -> service.read(1, 1, offset, 10)).getCode());
        }
        Files.delete(file);
        assertEquals(500, assertThrows(BizException.class, () -> service.read(1, 1, text.length(), 1)).getCode());
    }

    @Test
    void searchKeepsNonOverlappingOffsetsAndContextAtLimit() throws Exception {
        var service = new AttachmentService(repo, new DocumentParser(), root.toString());
        var a = attachment(1);
        String text = "x".repeat(8191) + "aaaaa\n尾";
        a.setExtractedPath(Files.writeString(root.resolve("extracted.txt"), text).toString());
        a.setCharCount(text.length());
        a.setParseStatus(AgentAttachment.PARSE_OK);
        var hits = service.search(1, 1, "aa", 10);
        assertEquals(List.of(8191, 8193), hits.stream().map(AttachmentService.Hit::position).toList());
        assertEquals("x".repeat(120) + "aaaaa 尾", hits.getFirst().snippet());
        assertEquals(hits.subList(0, 1), service.search(1, 1, "aa", 1));
        assertEquals(403, assertThrows(BizException.class, () -> service.search(2, 1, "aa", 1)).getCode());
    }

    @Test
    void shutdownLeavesInFlightAndFollowingTasksQueued() throws Exception {
        var parser = new DocumentParser() {
            @Override protected void onWorkerStarted(Process worker) { shutdown(); }
        };
        var service = new AttachmentService(repo, parser, root.toString());
        var queue = List.of(attachment(1), attachment(2));
        for (var a : queue) {
            Path dir = Files.createDirectories(root.resolve("attachments/" + a.getId() + "/original"));
            a.setStoredPath(Files.writeString(dir.resolve(a.getFileName()), "sample").toString());
            a.setParseStatus(AgentAttachment.PARSE_PARSING);
        }
        when(repo.findTop10ByParseStatusOrderByCreatedAtAscIdAsc(AgentAttachment.PARSE_PARSING)).thenReturn(queue);

        service.processPending();
        assertFalse(parser.hasActiveWorker());
        for (var a : queue) assertEquals(AgentAttachment.PARSE_PARSING, a.getParseStatus());
        verify(repo, never()).save(any());
        verify(repo, never()).findById(2L);
    }
}
