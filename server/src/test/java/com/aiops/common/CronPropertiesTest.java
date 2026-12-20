package com.aiops.common;

import org.junit.jupiter.api.Test;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import static org.junit.jupiter.api.Assertions.*;

class CronPropertiesTest {
    @Test
    void everyDailyMinuteNormalizesAndIsDueOnceAtItsBoundary() {
        var midnight = ZonedDateTime.of(2026, 1, 31, 0, 0, 0, 0, ZoneId.of("Asia/Shanghai"));
        for (int m = 0; m < 24 * 60; m++) {
            var slot = midnight.plusMinutes(m);
            var unix = "  " + slot.getMinute() + "\t" + slot.getHour() + " *  * * ";
            var spring = "0 " + slot.getMinute() + " " + slot.getHour() + " * * *";
            assertEquals(spring, CronSupport.normalize(unix));
            assertEquals(spring, CronSupport.normalize(spring));
            assertEquals(slot.toInstant(), CronSupport.nextOccurrence(unix, slot.minusSeconds(1)));
            assertEquals(slot.plusDays(1).toInstant(), CronSupport.nextOccurrence(spring, slot));
            assertTrue(CronSupport.due(unix, null, slot));
            assertFalse(CronSupport.due(spring, slot.toInstant(), slot));
            assertFalse(CronSupport.due(unix, null, slot.toInstant().plusSeconds(1), slot.plusMinutes(1)));
        }
    }
}
