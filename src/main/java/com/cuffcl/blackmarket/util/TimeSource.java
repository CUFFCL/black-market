package com.cuffcl.blackmarket.util;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;

/** Wall clock, replaceable in tests. Also defines the daily and weekly period keys. */
public class TimeSource {
    private volatile ZoneId zone = ZoneId.systemDefault();

    public long now() {
        return System.currentTimeMillis();
    }

    public ZoneId zone() {
        return zone;
    }

    public void zone(ZoneId zone) {
        this.zone = zone == null ? ZoneId.systemDefault() : zone;
    }

    public LocalDate today() {
        return Instant.ofEpochMilli(now()).atZone(zone).toLocalDate();
    }

    /** For example {@code D2026-11-13}. */
    public String dayKey() {
        return "D" + today();
    }

    /** ISO week, for example {@code W2026-46}. Weeks start on Monday. */
    public String weekKey() {
        LocalDate d = today();
        return String.format("W%d-%02d", d.get(IsoFields.WEEK_BASED_YEAR), d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }

    public long millisUntilNextDay() {
        return today().plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - now();
    }

    public long millisUntilNextWeek() {
        return today().with(TemporalAdjusters.next(DayOfWeek.MONDAY)).atStartOfDay(zone).toInstant().toEpochMilli() - now();
    }

    /** A clock that only moves when told to. */
    public static final class Manual extends TimeSource {
        private volatile long now;

        public Manual(long start) {
            this.now = start;
        }

        @Override
        public long now() {
            return now;
        }

        public void set(long millis) {
            this.now = millis;
        }

        public void advance(long millis) {
            this.now += millis;
        }
    }
}
