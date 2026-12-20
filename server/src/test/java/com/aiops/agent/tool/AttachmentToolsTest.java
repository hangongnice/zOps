package com.aiops.agent.tool;

import com.aiops.agent.tool.AgentTool.ToolContext;
import com.aiops.attachment.AgentAttachment;
import com.aiops.attachment.AttachmentRepo;
import com.aiops.attachment.AttachmentService;
import com.aiops.repo.UserRepositories;
import com.aiops.upload.UploadSession;
import com.aiops.user.SysUser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "aiops.storage.upload-dir=target/test-attachment-tools")
class AttachmentToolsTest {

    @Autowired AttachmentTools tools;
    @Autowired AttachmentService service;
    @Autowired AttachmentRepo repo;
    @Autowired UserRepositories.UserRepo users;

    private SysUser alice;
    private SysUser bob;
    private AgentAttachment attachment;
    private ToolContext ctx;

    @BeforeEach
    void setUp() throws Exception {
        repo.deleteAll();
        deleteTree(Paths.get("target/test-attachment-tools"));
        users.findByUsername("alice-tools").ifPresent(users::delete);
        users.findByUsername("bob-tools").ifPresent(users::delete);

        alice = user("alice-tools");
        bob = user("bob-tools");
        alice = users.save(alice);
        bob = users.save(bob);

        Path merged = Files.createTempFile("att", ".txt");
        Files.writeString(merged, "磁盘已满，需要清理\n第二行内容\n第三行内容", StandardCharsets.UTF_8);
        attachment = service.completeAttachment(alice.getId(), merged,
            session("log.txt", Files.size(merged)));
        service.processPending();
        attachment = service.owned(alice.getId(), attachment.getId());
        attachment.setSessionId(99L);
        attachment = repo.save(attachment);

        ctx = new ToolContext(alice.getUsername(), null).withSessionId(99L);
    }

    @AfterEach
    void tidy() throws Exception {
        repo.deleteAll();
        users.findByUsername("alice-tools").ifPresent(users::delete);
        users.findByUsername("bob-tools").ifPresent(users::delete);
        deleteTree(Paths.get("target/test-attachment-tools"));
    }

    @Test
    void read_returns_slice_with_position() {
        String out = tools.read().execute(
            Map.of("attachmentId", attachment.getId(), "offset", 0, "limit", 6), ctx);

        assertTrue(out.contains("位置 0-6"));
        assertTrue(out.contains("磁盘已满"));
        assertTrue(out.contains("还有"));
    }

    @Test
    void search_returns_snippet() {
        String out = tools.search().execute(
            Map.of("attachmentId", attachment.getId(), "keyword", "清理"), ctx);

        assertTrue(out.contains("命中 1 处"));
        assertTrue(out.contains("磁盘已满"));
    }

    @Test
    void other_owner_cannot_read() {
        ToolContext other = new ToolContext(bob.getUsername(), null).withSessionId(99L);

        String out = tools.read().execute(Map.of("attachmentId", attachment.getId()), other);

        assertTrue(out.contains("不属于当前账号"));
    }

    @Test
    void parameters_are_property_maps_not_full_schema() {
        // AgentLoop 会把 parameters() 的每一项直接挂到 properties 下；
        // 返回整段 JSON Schema 会被拼成 properties.type="object"，模型侧 400。
        for (AgentTool t : java.util.List.of(tools.list(), tools.read(), tools.search())) {
            for (Map.Entry<String, Object> e : t.parameters().entrySet()) {
                assertTrue(e.getValue() instanceof Map,
                    t.name() + " 的参数 " + e.getKey() + " 必须是一段参数定义");
                assertTrue(!"type".equals(e.getKey()) && !"properties".equals(e.getKey())
                        && !"required".equals(e.getKey()),
                    t.name() + " 的 parameters() 只能返回参数表，不能再包一层 JSON Schema");
            }
        }
    }

    private static SysUser user(String name) {
        SysUser u = new SysUser();
        u.setUsername(name);
        u.setPassword("x");
        u.setNickname(name);
        u.setStatus(1);
        u.setRole(SysUser.ROLE_USER);
        return u;
    }

    private static UploadSession session(String name, long size) {
        UploadSession s = new UploadSession();
        s.setFileName(name);
        s.setFileSize(size);
        return s;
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
