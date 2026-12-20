package com.aiops.upload;

import com.aiops.attachment.AgentAttachment;
import com.aiops.attachment.AttachmentRepo;
import com.aiops.common.ApiResponse;
import com.aiops.security.AuthInterceptor;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "aiops.storage.upload-dir=target/test-uploads-api")
class UploadControllerTest {

    @Autowired UploadController controller;
    @Autowired UploadService uploads;
    @Autowired UploadSessionRepo sessions;
    @Autowired AttachmentRepo attachments;
    @Autowired UploadProperties props;

    private SysUser user;

    @BeforeEach
    void clean() throws Exception {
        sessions.deleteAll();
        attachments.deleteAll();
        deleteTree(Paths.get("target/test-uploads-api"));
        props.setChunkSize(5);

        user = new SysUser();
        user.setId(1L);
        user.setUsername("alice");
    }

    @AfterEach
    void tidy() throws Exception {
        props.setChunkSize(8L * 1024 * 1024);
        deleteTree(Paths.get("target/test-uploads-api"));
    }

    @Test
    void init_chunk_complete_returns_attachment() throws Exception {
        MockHttpServletRequest req = request();
        ApiResponse<Map<String, Object>> init = controller.init(
            new UploadController.InitRequest(UploadSession.PURPOSE_ATTACHMENT,
                "log.txt", 10, null, null), req);
        String uploadId = (String) init.getData().get("uploadId");
        assertNotNull(uploadId);

        controller.chunk(uploadId, 0, chunk("01234"));
        controller.chunk(uploadId, 1, chunk("56789"));

        ApiResponse<Map<String, Object>> done = controller.complete(uploadId, request());
        Object id = done.getData().get("attachmentId");
        assertNotNull(id);

        AgentAttachment a = attachments.findById(((Number) id).longValue()).orElseThrow();
        assertEquals(AgentAttachment.PARSE_PARSING, a.getParseStatus());
        assertEquals("0123456789", Files.readString(Paths.get(a.getStoredPath())));
        assertEquals(UploadSession.STATUS_DONE, sessions.findById(uploadId).orElseThrow().getStatus());
        assertEquals(done.getData(), controller.complete(uploadId, request()).getData());
        assertEquals(1, attachments.count());
        UploadSession saved = sessions.findById(uploadId).orElseThrow();
        saved.setResultJson(null);
        sessions.save(saved);
        assertEquals(id, controller.complete(uploadId, request()).getData().get("attachmentId"));
        assertEquals(1, attachments.count());
    }

    @Test
    void status_reports_received_chunks() throws Exception {
        ApiResponse<Map<String, Object>> init = controller.init(
            new UploadController.InitRequest(UploadSession.PURPOSE_ATTACHMENT,
                "log.txt", 10, null, null), request());
        String uploadId = (String) init.getData().get("uploadId");
        controller.chunk(uploadId, 0, chunk("01234"));

        ApiResponse<Map<String, Object>> status = controller.status(uploadId, request());

        assertEquals(java.util.List.of(0), status.getData().get("received"));
    }

    private MockHttpServletRequest request() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setAttribute(AuthInterceptor.ATTR_USER, user);
        return req;
    }

    private MockHttpServletRequest chunk(String content) {
        MockHttpServletRequest req = request();
        req.setContent(content.getBytes(StandardCharsets.UTF_8));
        return req;
    }

    private static void deleteTree(Path root) throws Exception {
        if (!Files.exists(root)) {
            return;
        }
        try (var walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                    // 测试清理失败不影响断言
                }
            });
        }
    }
}
