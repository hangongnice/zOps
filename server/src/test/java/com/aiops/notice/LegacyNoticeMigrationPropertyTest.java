package com.aiops.notice;

import com.aiops.common.HtmlEscape;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class LegacyNoticeMigrationPropertyTest {
    @Test void migration096EscapesExactlyOnceAndPreservesTeamAndFormattedText() throws Exception {
        String script = Files.readString(Path.of("../sql/096_mail_outbox_source.sql"));
        String[] updates = script.substring(script.indexOf("UPDATE notification SET content=")).strip().split("(?m);[ \\t]*$");
        assertEquals(2, updates.length);
        Set<String> escaped = Set.of("security", "ALERT_PERSONAL", "ALERT_GOVERNANCE", "INVITE");
        try (var conn = DriverManager.getConnection("jdbc:h2:mem:legacy096;MODE=MySQL");
             var sql = conn.createStatement()) {
            sql.execute("CREATE TABLE notification(id int primary key, team_id bigint, type varchar(40), content varchar(2000), content_format varchar(16))");
            var expected = new java.util.ArrayList<List<String>>();
            try (var insert = conn.prepareStatement("INSERT INTO notification VALUES (?, ?, ?, ?, ?)")) {
                for (String type : List.of("security", "ALERT_PERSONAL", "ALERT_GOVERNANCE", "INVITE", "TEAM", "ANNOUNCEMENT"))
                    for (boolean team : List.of(false, true))
                        for (String format : new String[]{null, "LEGACY", "ESCAPED"})
                            for (String text : List.of("", "你好", "&<>'\"", "&amp;", "x < y && z > 1")) {
                                insert.setInt(1, expected.size());
                                insert.setObject(2, team ? 7L : null);
                                insert.setString(3, type);
                                insert.setString(4, text);
                                insert.setString(5, format);
                                insert.addBatch();
                                boolean change = format == null && !team && escaped.contains(type);
                                expected.add(List.of(change ? HtmlEscape.text(text) : text,
                                    change ? "ESCAPED" : format == null ? "LEGACY" : format));
                            }
                insert.executeBatch();
            }
            for (int pass = 0; pass < 3; pass++) {
                for (var update : updates) {
                    int count = sql.executeUpdate(update);
                    if (pass > 0) assertEquals(0, count);
                }
                try (var rows = sql.executeQuery("SELECT content, content_format FROM notification ORDER BY id")) {
                    for (var row : expected) {
                        assertTrue(rows.next());
                        assertEquals(row, List.of(rows.getString(1), rows.getString(2)));
                    }
                    assertFalse(rows.next());
                }
            }
        }
    }
}
