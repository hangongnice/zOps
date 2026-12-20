package com.aiops.common;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CronSupportTest {

    @Test
    void nextOccurrenceUsesSchedulerZoneAndContinuesAfterBoundary() {
        assertEquals(at(9, 0).plusDays(1).toInstant(), CronSupport.nextOccurrence("0 9 * * *", at(9, 0)));
        assertEquals(at(9, 0).plusSeconds(15).toInstant(), CronSupport.nextOccurrence("15 * * * * *", at(9, 0)));
        org.junit.jupiter.api.Assertions.assertNull(CronSupport.nextOccurrence("旧的无效表达式", at(9, 0)));
    }

    private static ZonedDateTime at(int hour, int minute) {
        return ZonedDateTime.of(2026, 10, 22, hour, minute, 0, 0, ZoneId.of("Asia/Shanghai"));
    }

    @Test
    void normalize_padsFiveFields() {
        assertEquals("0 0 9 * * *", CronSupport.normalize("0 9 * * *"));
        assertEquals("0 0 9 * * *", CronSupport.normalize("  0   9  * * * "));
    }

    @Test
    void normalize_keepsSixFields() {
        assertEquals("0 0 9 * * *", CronSupport.normalize("0 0 9 * * *"));
    }

    @Test
    void due_isTrueAtMatchingMinute() {
        assertTrue(CronSupport.due("0 9 * * *", null, at(9, 0)));
    }

    @Test
    void due_isFalseOneMinuteLater() {
        assertFalse(CronSupport.due("0 9 * * *", null, at(9, 1)));
    }

    @Test
    void due_isFalseWhenAlreadyRunThisMinute() {
        Instant ranAt = at(9, 0).toInstant();
        assertFalse(CronSupport.due("0 9 * * *", ranAt, at(9, 0)));
    }

    @Test
    void due_isFalseForBrokenCron() {
        assertFalse(CronSupport.due("not a cron", null, at(9, 0)));
    }

    @Test
    void due_catchesMissedDailyOccurrenceOnce() {
        Instant yesterday = at(9, 0).minusDays(1).toInstant();
        assertTrue(CronSupport.due("0 9 * * *", yesterday,
            yesterday.minusSeconds(3600), at(9, 1)));
        assertFalse(CronSupport.due("0 9 * * *", at(9, 1).toInstant(),
            yesterday.minusSeconds(3600), at(9, 2)));
    }

    @Test
    void due_doesNotRunBeforePolicyWasCreated() {
        assertFalse(CronSupport.due("0 9 * * *", null,
            at(9, 0).plusSeconds(30).toInstant(), at(9, 1)));
    }

    @Test
    void due_catchesMissedHourlyOccurrence() {
        assertTrue(CronSupport.due("0 0 * * * *", at(8, 0).toInstant(),
            at(7, 0).toInstant(), at(9, 1)));
    }
}
