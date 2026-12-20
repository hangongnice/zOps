package com.aiops.agent;

import com.aiops.repo.SessionRepositories;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
class AttachmentMessageTest {

    @Autowired AgentSessionService sessions;
    @Autowired SessionRepositories.SessionRepo repo;

    @BeforeEach
    void clean() {
        repo.deleteAll();
    }

    @Test
    void attachment_refs_survive_transcript_and_manifest_is_injected() {
        AgentSession s = sessions.create("tester", null, "看下这个报告");
        AgentLoop.Msg msg = new AgentLoop.Msg("user", "看下这个报告");
        msg.attachments = List.of(new AgentLoop.AttachmentRef(
            12L, "季度报告.pdf", "application/pdf", 3_200_000L,
            "OK", 42, 52310));

        sessions.appendMessage(s.getId(), msg);
        List<AgentLoop.Msg> history = sessions.toMessages(s.getId(), null);

        AgentLoop.Msg user = history.stream()
            .filter(m -> "user".equals(m.role)).findFirst().orElseThrow();
        assertNotNull(user.attachments);
        assertEquals(12L, user.attachments.get(0).id);
        assertTrue(user.content.contains("附件清单"));
        assertTrue(user.content.contains("季度报告.pdf"));
        assertTrue(user.content.contains("附件 ID 12"));
    }

    @Test
    void unsupported_attachment_manifest_says_ai_cannot_read() {
        AgentSession s = sessions.create("tester", null, "看下压缩包");
        AgentLoop.Msg msg = new AgentLoop.Msg("user", "看下压缩包");
        msg.attachments = List.of(new AgentLoop.AttachmentRef(
            13L, "archive.zip", "application/zip", 1024L,
            "UNSUPPORTED", 0, 0));

        sessions.appendMessage(s.getId(), msg);
        List<AgentLoop.Msg> history = sessions.toMessages(s.getId(), null);

        AgentLoop.Msg user = history.stream()
            .filter(m -> "user".equals(m.role)).findFirst().orElseThrow();
        assertTrue(user.content.contains("AI 读不了内容"));
    }
}
