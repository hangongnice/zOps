package com.aiops.hostlog;

import java.util.ArrayList;
import java.util.Random;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;

class HostLogPropertiesTest {
    @Test
    void framesPreserveTextServiceAndSeverityAcrossLineBreaks() {
        var random = new Random(167);
        for (String separator : new String[]{"\r\n", "\n", "\r", "\u2028"}) {
            var expected = new ArrayList<HostLogParser.Line>();
            var input = new StringBuilder();
            for (int i = 0; i < 80; i++) {
                String prefix = "2026-11-13T18:09:42+0800";
                String service = "svc" + random.nextInt(12);
                String header = prefix + " machine " + service + "[" + i + "]: ";
                String body = "test-" + i + "\n    at error".repeat(random.nextInt(15));
                input.append((header + body).replace("\n", separator)).append(separator).append(separator);
                expected.add(new HostLogParser.Line(prefix,"info",service,body,header + body));
            }
            var actual = HostLogParser.parse(input.toString(), 2026);
            assertEquals(expected, actual);
            assertEquals(expected.stream().map(HostLogParser.Line::service).distinct().sorted().toList(),
                HostLogParser.services(actual));
        }
    }

    @Test void usesTheSameLimitsForDisplayAndReads() {
        assertEquals(50, HostLogService.normalizedLines(-1));
        assertEquals(200, HostLogService.normalizedLines(200));
        assertEquals(1000, HostLogService.normalizedLines(Integer.MAX_VALUE));
    }

}
