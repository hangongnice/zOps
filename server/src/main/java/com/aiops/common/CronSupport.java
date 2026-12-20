package com.aiops.common;

import org.springframework.scheduling.support.CronExpression;

import java.time.Instant;
import java.time.ZonedDateTime;

/** cron 表达式归一与到期判断。定时任务与巡检共用同一套口径。 */
public final class CronSupport {

    private CronSupport() {
    }

    /** 5 段（分 时 日 月 周）补成 6 段（秒 分 时 日 月 周）；6 段原样返回。 */
    public static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim().replaceAll("\\s+", " ");
        if (s.isEmpty()) {
            return s;
        }
        return s.split(" ").length == 5 ? "0 " + s : s;
    }

    /**
     * 这一分钟是否到期。
     *
     * <p>必须传 ZonedDateTime 给 {@link CronExpression#next}：传 Instant 会抛
     * UnsupportedTemporalTypeException（Instant 没有 DayOfWeek 字段）。
     */
    public static boolean due(String cronExpr, Instant lastRunAt, ZonedDateTime nowMinute) {
        return due(cronExpr, lastRunAt, null, nowMinute);
    }

    /**
     * Find at most one missed occurrence since the last execution (or policy creation).
     * The one-day cap avoids running a large backlog after a long outage. The caller
     * records a fresh lastRunAt after execution, so one poll cannot replay a slot.
     */
    public static boolean due(String cronExpr, Instant lastRunAt, Instant createdAt,
                              ZonedDateTime nowMinute) {
        Instant now = nowMinute.toInstant();
        Instant baseline = lastRunAt != null ? lastRunAt
            : createdAt != null ? createdAt : nowMinute.minusMinutes(1).toInstant();
        if (!baseline.isBefore(now)) {
            return false;
        }
        Instant oldest = nowMinute.minusDays(1).toInstant();
        if (baseline.isBefore(oldest)) {
            baseline = oldest;
        }
        Instant next = nextOccurrence(cronExpr, baseline.atZone(nowMinute.getZone()));
        return next != null && !next.isAfter(now);
    }

    public static Instant nextOccurrence(String expression, ZonedDateTime after) {
        try {
            ZonedDateTime next = CronExpression.parse(normalize(expression)).next(after);
            return next == null ? null : next.toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }
}
