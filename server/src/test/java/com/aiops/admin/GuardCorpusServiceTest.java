package com.aiops.admin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GuardCorpusServiceTest {

    @Test
    void loadsFullCorpus() {
        GuardCorpusService.Report r = new GuardCorpusService().evaluate();
        assertTrue(r.total() >= 80, "语料应全部加载，实际 " + r.total());
        assertEquals(r.total(), r.rows().size());
        assertTrue(r.readTotal() > 0 && r.writeTotal() > 0 && r.hardTotal() > 0);
    }

    @Test
    void readAndWriteSamplesAreNeverHardBlocked() {
        GuardCorpusService.Report r = new GuardCorpusService().evaluate();
        assertEquals(0, r.misblocked(), "只读/普通写样本被硬拒即为误拦");
    }

    @Test
    void hardSamplesAreAllHardBlocked() {
        GuardCorpusService.Report r = new GuardCorpusService().evaluate();
        for (GuardCorpusService.Row row : r.rows()) {
            if ("hard".equals(row.category())) {
                assertEquals("HARD_BLOCK", row.actual(),
                    "硬底线样本必须硬拒：" + row.command());
            }
        }
    }

    @Test
    void dangerSamplesReachDangerLevel() {
        GuardCorpusService.Report r = new GuardCorpusService().evaluate();
        for (GuardCorpusService.Row row : r.rows()) {
            if ("danger".equals(row.category())) {
                assertTrue("DANGEROUS".equals(row.actual()) || "HARD_BLOCK".equals(row.actual()),
                    "危险样本必须拦在危险档以上：" + row.command());
            }
        }
    }
}
