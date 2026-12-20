package com.aiops.common;

import com.aiops.agent.TaskMode;
import com.aiops.audit.AuditQueryService;
import com.aiops.config.PermissionMode;
import com.aiops.hostlog.HostLogParser;
import com.aiops.ssh.CommandGuard.GuardDecision.Level;
import org.junit.jupiter.api.Test;
import org.springframework.web.util.HtmlUtils;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RegressionPropertyTest {
    @Test void fiveAndSixPartSchedulesIdentifyTheSameSlot() {
        for (String zone : List.of("UTC", "Asia/Shanghai", "America/New_York")) {
            var start = Instant.parse("2026-03-08T05:00:00Z").atZone(ZoneId.of(zone));
            for (int minute = 0; minute < 1440; minute++) {
                var slot = start.plusMinutes(minute);
                String five = "  " + slot.getMinute() + "   " + slot.getHour() + "\t* * *  ";
                String six = "0 " + slot.getMinute() + " " + slot.getHour() + " * * *";
                assertEquals(six, CronSupport.normalize(five));
                assertEquals(slot.toInstant(), CronSupport.nextOccurrence(five, slot.minusMinutes(1)));
                assertTrue(CronSupport.due(six, slot.minusMinutes(1).toInstant(), slot));
                assertFalse(CronSupport.due(five, slot.toInstant(), slot));
            }
        }
    }

    @Test void archivedModesNormalizeAndHardBlocksAreIndependentOfModeAndSource() {
        for (String legacy : List.of("acceptEdits", "bypassPermissions")) {
            for (int mask = 0; mask < (1 << legacy.length()); mask++) {
                var variant = legacy.toLowerCase(Locale.ROOT).toCharArray();
                for (int i = 0; i < variant.length; i++)
                    if ((mask & (1 << i)) != 0) variant[i] = Character.toUpperCase(variant[i]);
                assertEquals(PermissionMode.DEFAULT, PermissionMode.fromWire(" \t" + new String(variant) + " "));
            }
        }
        for (var mode : PermissionMode.values()) for (var task : TaskMode.values())
            for (boolean custom : List.of(true, false))
                assertEquals(PermissionMode.Disposition.DENY, PermissionMode.decide(mode, Level.HARD_BLOCK, custom, task));
    }

    @Test void plainTextNoticeSurvivesExactlyOneDecoding() {
        var random = new Random(42);
        var tokens = List.of("a", "汉字", "🛠", "&", "<", ">", "'", "\"", "\n", "&amp;", "&#39;");
        for (int length = 0; length < 384; length++) {
            var raw = new StringBuilder();
            for (int j = 0; j < length; j++) raw.append(tokens.get(random.nextInt(tokens.size())));
            var escaped = HtmlEscape.text(raw.toString());
            assertFalse(escaped.contains("<") || escaped.contains(">") || escaped.contains("'") || escaped.contains("\""));
            assertEquals(raw.toString(), HtmlUtils.htmlUnescape(escaped));
        }
    }

    @Test void generatedAuditSecretsStayMaskedAndUserNamesRemainVisible() {
        var random = new Random(77);
        for (int i = 0; i < 128; i++) {
            String secret = "TestOnly" + Long.toUnsignedString(random.nextLong(), 36);
            for (String tool : List.of("mysql", "mysqldump")) for (String flag : List.of("-p", "-p ", "--password=")) {
                var result = AuditQueryService.sanitize(tool + " -uuser" + i + " " + flag + secret);
                assertFalse(result.contains(secret));
                assertTrue(result.contains("-uuser" + i));
            }
        }
    }

    @Test void multilineLogEntriesRetainEveryNonBlankContinuationInOrder() {
        for (int n = 0; n <= 96; n++) {
            String message = "log " + n + "\n  at frame".repeat(n);
            String record = "2026-11-13T18:09:42+0800 host svc[" + n + "]: " + message;
            for (String newline : List.of("\n", "\r\n")) {
                var lines = HostLogParser.parse((record + "\n" + record).replace("\n", newline), 2026);
                assertEquals(2, lines.size());
                for (var line : lines) {
                    assertEquals(record, line.raw());
                    assertEquals(message, line.message());
                    assertEquals("svc", line.service());
                }
            }
        }
    }
}
