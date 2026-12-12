package com.cuffcl.blackmarket.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.market.WhenReport.Condition;
import com.cuffcl.blackmarket.market.WhenReport.Kind;
import com.cuffcl.blackmarket.market.WhenReport.Report;
import com.cuffcl.blackmarket.market.WhenReport.Scheduler;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The times shown by /blackmarket when. */
class WhenReportTest {
    private static final ZoneId PARIS = ZoneId.of("Europe/Paris");

    private static long at(int y, int mo, int d, int h, int mi) {
        return ZonedDateTime.of(y, mo, d, h, mi, 0, 0, PARIS).toInstant().toEpochMilli();
    }

    private static Scheduler scheduled(long next) {
        return new Scheduler(MarketState.SCHEDULING, next, 0, false, false, false, true, 1, 5, 1.0);
    }

    @Test
    void countdownsAcrossMidnightNeedNoDate() {
        long now = at(2026, 11, 18, 19, 15);
        assertEquals("2h 15m", WhenReport.remaining(at(2026, 11, 18, 21, 30), now));
        assertEquals("4h 55m", WhenReport.remaining(at(2026, 11, 19, 0, 10), now));
        assertEquals("4h 55m", WhenReport.countdown(at(2026, 11, 19, 0, 10), now));
    }

    @Test
    void theZoneSettingOnlyServesTheInternalCalendar() {
        // the zone decides when days and weeks reset; it is never shown
        assertEquals(ZoneId.systemDefault(), WhenReport.zone(""), "an empty setting means the server's zone");
        assertEquals(ZoneId.systemDefault(), WhenReport.zone("Not/AZone"));
        assertEquals(ZoneId.of("Europe/London"), WhenReport.zone(" Europe/London "));
    }

    @Test
    void summerTimeEndingIsHandled() {
        // 25 October 2026: at 03:00 summer time the clocks go back to 02:00
        long now = ZonedDateTime.of(2026, 10, 25, 1, 30, 0, 0, PARIS).toInstant().toEpochMilli();
        long next = ZonedDateTime.of(2026, 10, 25, 3, 30, 0, 0, PARIS).toInstant().toEpochMilli();
        assertEquals("3h", WhenReport.remaining(next, now), "the wall clock moves 2 hours, but 3 real hours pass");
        assertEquals("3h 0m", WhenReport.countdown(next, now));
    }

    @Test
    void summerTimeStartingIsHandled() {
        // 29 March 2026: at 02:00 the clocks jump to 03:00
        long now = ZonedDateTime.of(2026, 3, 29, 1, 0, 0, 0, PARIS).toInstant().toEpochMilli();
        long next = ZonedDateTime.of(2026, 3, 29, 4, 0, 0, 0, PARIS).toInstant().toEpochMilli();
        assertEquals("2h", WhenReport.remaining(next, now), "the wall clock moves 3 hours, but 2 real hours pass");
    }

    @Test
    void durationsAreReadable() {
        assertEquals("1d 2h", WhenReport.remaining(26 * 3_600_000L + 5 * 60_000L, 0));
        assertEquals("2d", WhenReport.remaining(48 * 3_600_000L, 0));
        assertEquals("5h", WhenReport.remaining(5 * 3_600_000L, 0));
        assertEquals("12m", WhenReport.remaining(12 * 60_000L + 30_000L, 0));
        assertEquals("3m 20s", WhenReport.remaining(200_000L, 0));
        assertEquals("45s", WhenReport.remaining(45_000L, 0));
        assertEquals("1s", WhenReport.remaining(1, 0), "rounded up, never 0 while it is still in the future");
        assertEquals("0s", WhenReport.remaining(0, 10_000L));
    }

    @Test
    void aScheduledMarketShowsItsTimeAndWhatMayStillStopIt() {
        long now = at(2026, 11, 18, 19, 15);
        long next = at(2026, 11, 18, 21, 30);
        Report plain = WhenReport.of(scheduled(next), now);
        assertEquals(Kind.SCHEDULED, plain.kind());
        assertEquals(next, plain.at());
        assertTrue(plain.conditions().isEmpty(), "one player needed and online, chance 1: nothing in the way");
        Report players = WhenReport.of(new Scheduler(MarketState.SCHEDULING, next, 0, false, false, false, true, 5, 2, 1.0), now);
        assertEquals(List.of(Condition.PLAYERS), players.conditions());
        Report chance = WhenReport.of(new Scheduler(MarketState.SCHEDULING, next, 0, false, false, false, true, 1, 3, 0.5), now);
        assertEquals(List.of(Condition.CHANCE), chance.conditions());
        Report staff = WhenReport.of(new Scheduler(MarketState.SCHEDULING, next, 0, true, false, false, true, 1, 3, 0.5), now);
        assertTrue(staff.byStaff());
        assertTrue(staff.conditions().isEmpty(), "a market set by staff skips the chance");
        Report retry = WhenReport.of(new Scheduler(MarketState.SCHEDULING, next, 0, false, false, true, true, 1, 3, 1.0), now);
        assertTrue(retry.retry());
    }

    @Test
    void otherStatesSayWhatIsGoingOn() {
        long now = at(2026, 11, 18, 19, 15);
        long closes = at(2026, 11, 18, 19, 40);
        Report open = WhenReport.of(new Scheduler(MarketState.ACTIVE, 0, closes, false, false, false, true, 1, 3, 1.0), now);
        assertEquals(Kind.OPEN, open.kind());
        assertEquals(closes, open.at(), "an open market shows its closing time");
        assertEquals("25m", WhenReport.remaining(open.at(), now));
        assertEquals(Kind.CLOSING, WhenReport.of(new Scheduler(MarketState.CLOSING, 0, closes, false, false, false, true, 1, 3, 1.0), now).kind());
        assertEquals(Kind.CLOSING, WhenReport.of(new Scheduler(MarketState.CLEANUP, 0, 0, false, false, false, true, 1, 3, 1.0), now).kind());
        assertEquals(Kind.PREPARING, WhenReport.of(new Scheduler(MarketState.SPAWNING, 0, 0, false, false, false, true, 1, 3, 1.0), now).kind());
        assertEquals(Kind.AUTO_OFF, WhenReport.of(new Scheduler(MarketState.INACTIVE, 0, 0, false, false, false, false, 1, 3, 1.0), now).kind());
        assertEquals(Kind.NOT_SCHEDULED, WhenReport.of(new Scheduler(MarketState.INACTIVE, 0, 0, false, false, false, true, 1, 3, 1.0), now).kind());
        Report waiting = WhenReport.of(new Scheduler(MarketState.SCHEDULING, now + 30_000, 0, false, true, false, true, 4, 1, 1.0), now);
        assertEquals(Kind.WAITING_FOR_PLAYERS, waiting.kind());
        Report enoughNow = WhenReport.of(new Scheduler(MarketState.SCHEDULING, now + 30_000, 0, false, true, false, true, 4, 4, 1.0), now);
        assertEquals(Kind.SCHEDULED, enoughNow.kind(), "as soon as enough players are online the time is shown again");
        assertFalse(enoughNow.conditions().isEmpty());
    }
}
