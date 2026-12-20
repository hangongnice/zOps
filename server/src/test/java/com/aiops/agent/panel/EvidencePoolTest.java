package com.aiops.agent.panel;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EvidencePoolTest {

    @Test
    void legacyEvidenceIsRedactedBeforeExpertPrompt() {
        EvidencePool pool = new EvidencePool();
        pool.add("cat config", "password=example-secret\nstatus=ok", 1L);
        assertFalse(pool.renderAll(6000).contains("example-secret"));
        assertTrue(pool.renderAll(6000).contains("status=ok"));
    }

    @Test
    void addAndDeduplicate() {
        EvidencePool pool = new EvidencePool();
        pool.add("df -h", "/dev/sda1 90%");
        pool.add("df -h", "/dev/sda1 50%");
        assertEquals(1, pool.size(), "同一主机同一命令保留最新观测");
        assertTrue(pool.renderAll(6000).contains("50%"));
        assertFalse(pool.renderAll(6000).contains("90%"));
    }

    @Test
    void tagsByCommand() {
        assertEquals(Set.of("network"), EvidencePool.tagsOf("ss -tlnp"));
        assertEquals(Set.of("system"), EvidencePool.tagsOf("df -h"));
        assertEquals(Set.of("database"), EvidencePool.tagsOf("tail -n 100 /var/log/mysql/error.log"));
        assertEquals(Set.of("app"), EvidencePool.tagsOf("systemctl status nginx"));
        assertTrue(EvidencePool.tagsOf("who").contains("security"));
    }

    @Test
    void unknownCommandGetsAllTag() {
        assertEquals(Set.of("all"), EvidencePool.tagsOf("echo hello"));
    }

    @Test
    void renderByTagOnlyIncludesMatching() {
        EvidencePool pool = new EvidencePool();
        pool.add("df -h", "DISK-90");
        pool.add("ss -tlnp", "PORT-3306");

        String net = pool.render("network");
        assertTrue(net.contains("ss -tlnp"));
        assertTrue(net.contains("PORT-3306"));
        assertFalse(net.contains("DISK-90"));
    }

    @Test
    void renderFallsBackToAllWhenTagEmpty() {
        EvidencePool pool = new EvidencePool();
        pool.add("df -h", "DISK-90");
        String text = pool.render("database");
        assertTrue(text.contains("df -h"), "没有对应证据时退化为全部证据");
    }

    @Test
    void renderTruncates() {
        EvidencePool pool = new EvidencePool();
        pool.add("df -h", "x".repeat(500));
        String text = pool.render("system", 100);
        assertTrue(text.length() < 300);
        assertTrue(text.contains("已截断"));
    }

    @Test
    void sameCommandOnDifferentHostsStaysSeparate() {
        EvidencePool pool = new EvidencePool();
        pool.add("df -h", "DISK-90", 1L);
        pool.add("df -h", "DISK-50", 2L);

        assertEquals(2, pool.size(), "两台机器跑同一条命令是两次独立观测，不能合并");
        assertEquals(2, pool.byTag("system").size());
    }

    @Test
    void renderMarksWhichHostProducedIt() {
        EvidencePool pool = new EvidencePool();
        pool.add("df -h", "DISK-90", 2L);

        assertTrue(pool.render("system").contains("[host 2]"),
            "投喂给模型时要能看出证据来自哪台机器");
    }

    @Test
    void renderMergesSharedAllEvidence() {
        EvidencePool pool = new EvidencePool();
        pool.add("df -h", "DISK-90");
        pool.add("echo hello", "SHARED-NOTE");

        String text = pool.render("system");

        assertTrue(text.contains("df -h"));
        assertTrue(text.contains("SHARED-NOTE"), "未命中方向标签的通用证据也要带上");
    }

    @Test
    void newestEvidenceSurvivesTightBudget() {
        EvidencePool pool = new EvidencePool();
        pool.add("du -sh /var/log", "X".repeat(5000), 1L);
        pool.add("df -h", "NEWEST-DISK", 1L);

        String text = pool.render("system", 300);

        assertTrue(text.contains("NEWEST-DISK"), "最新证据不能被旧的长日志挤掉");
    }

    @Test
    void blankCommandIgnored() {
        EvidencePool pool = new EvidencePool();
        pool.add("  ", "x");
        assertEquals(0, pool.size());
    }
}
