package com.aiops.common;

import com.aiops.audit.AuditQueryService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TextPropertiesTest {
    @Test
    void escapeComposesAndPreservesLiteralEntityText() {
        var chars = new String[]{"<", ">", "&", "'", "\"", "文", "🎈", "&lt;", "\n", ""};
        for (var a : chars) for (var b : chars) for (var c : chars) {
            var encoded = HtmlEscape.text(a + b + c);
            assertEquals(HtmlEscape.text(a) + HtmlEscape.text(b) + HtmlEscape.text(c), encoded);
            assertFalse(encoded.matches("(?s).*['\"<>].*"));
            assertEquals(a + b + c, encoded.replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&"));
        }
    }

    @Test
    void maskingIsStableAcrossRepeatedDisplayAndKeepsOrdinaryLines() {
        for (var key : new String[]{"password", "DB_PASSWORD", "token", "api_key"})
            for (var sep : new String[]{"=", " = ", ": ", ":"})
                for (int n = 1; n <= 64; n++) {
                    String value = "sample" + "x".repeat(n);
                    var masked = AuditQueryService.sanitize(key + sep + value + "\nconnection ok");
                    assertFalse(masked.contains(value), key + sep);
                    assertTrue(masked.endsWith("connection ok"));
                    assertEquals(masked, AuditQueryService.sanitize(masked));
                }
    }
}
