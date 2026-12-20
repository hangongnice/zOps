package com.aiops.agent;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DutyDiagnosisServiceTest {

    @Test
    void buildPrompt_containsFocusAndReadOnlyRule() {
        String p = DutyDiagnosisService.buildPrompt("nginx 和 mysql 是否正常，磁盘够不够");
        assertTrue(p.contains("nginx 和 mysql 是否正常，磁盘够不够"));
        assertTrue(p.contains("只读"));
        assertTrue(p.contains("不要编造"));
    }

    @Test
    void isAbnormal_onlyHighAndMedium() {
        assertTrue(DutyDiagnosisService.isAbnormal("high"));
        assertTrue(DutyDiagnosisService.isAbnormal("medium"));
        assertFalse(DutyDiagnosisService.isAbnormal("low"));
        assertFalse(DutyDiagnosisService.isAbnormal("none"));
        assertFalse(DutyDiagnosisService.isAbnormal(null));
    }

    @Test
    void summarize_truncatesTo1000() {
        String longText = "x".repeat(1500);
        assertEquals(1000, DutyDiagnosisService.summarize(longText).length());
    }
}
