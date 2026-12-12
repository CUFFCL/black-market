package com.cuffcl.blackmarket.market;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * What {@code /blackmarket when} says. Everything comes from the market scheduler itself (its planned
 * time, or the closing time of the open market), so it is right after a staff change, a restart or a
 * configuration change. Pure logic: the clock, time zone and scheduler state are passed in.
 */
public final class WhenReport {
    private WhenReport() {
    }

    public enum Kind {
        /** A market is open: {@code at} is when it closes. */
        OPEN,
        /** The open market is closing right now. */
        CLOSING,
        /** A place is being searched or the market is being created. */
        PREPARING,
        /** {@code at} is the planned start. */
        SCHEDULED,
        /** The planned time has passed and the market waits for enough players. */
        WAITING_FOR_PLAYERS,
        /** Nothing planned because automatic markets are off. */
        AUTO_OFF,
        /** Nothing planned at this instant (for example while the next time is being chosen). */
        NOT_SCHEDULED
    }

    /** Conditions that may still stop a planned market. */
    public enum Condition { PLAYERS, CHANCE }

    public record Report(Kind kind, long at, boolean byStaff, boolean retry, List<Condition> conditions) {
    }

    /** What the scheduler knows, at one instant. */
    public record Scheduler(MarketState state, long nextSpawnAt, long closesAt, boolean byStaff, boolean waitingForPlayers,
                            boolean retry, boolean autoEvents, int minPlayers, int online, double chance) {
    }

    public static Report of(Scheduler s, long now) {
        switch (s.state()) {
            case ACTIVE:
                return new Report(Kind.OPEN, s.closesAt(), false, false, List.of());
            case CLOSING:
            case CLEANUP:
                return new Report(Kind.CLOSING, 0, false, false, List.of());
            case SPAWNING:
            case RECOVERY:
                return new Report(Kind.PREPARING, 0, false, false, List.of());
            case SCHEDULING:
                if (s.nextSpawnAt() <= 0) {
                    break;
                }
                if (s.waitingForPlayers() && s.online() < s.minPlayers()) {
                    return new Report(Kind.WAITING_FOR_PLAYERS, s.nextSpawnAt(), s.byStaff(), false, List.of(Condition.PLAYERS));
                }
                List<Condition> conditions = new ArrayList<>();
                if (s.minPlayers() > 1 || s.online() < s.minPlayers()) {
                    conditions.add(Condition.PLAYERS);
                }
                // a market planned by staff skips the chance roll
                if (!s.byStaff() && s.chance() < 1.0) {
                    conditions.add(Condition.CHANCE);
                }
                return new Report(Kind.SCHEDULED, s.nextSpawnAt(), s.byStaff(), s.retry(), List.copyOf(conditions));
            default:
                break;
        }
        return new Report(s.autoEvents() ? Kind.NOT_SCHEDULED : Kind.AUTO_OFF, 0, false, false, List.of());
    }

    /** Real time left, from instants, so a clock change in between does not shift it: "2h 15m", "1d 3h", "45s". */
    public static String remaining(long at, long now) {
        long seconds = Math.max(0, (at - now + 999) / 1000);
        long days = seconds / 86_400;
        long hours = (seconds % 86_400) / 3600;
        long minutes = (seconds % 3600) / 60;
        if (days > 0) {
            return hours == 0 ? days + "d" : days + "d " + hours + "h";
        }
        if (hours > 0) {
            return minutes == 0 ? hours + "h" : hours + "h " + minutes + "m";
        }
        if (minutes > 0) {
            long s = seconds % 60;
            return s == 0 || minutes >= 10 ? minutes + "m" : minutes + "m " + s + "s";
        }
        return seconds + "s";
    }

    /**
     * The public countdown: "3h 29m", "12m 45s", "45s", "1d 4h". Never a clock time or a date, so it is
     * right for every player wherever they live. Computed from instants: a clock change does not shift it.
     */
    public static String countdown(long at, long now) {
        long seconds = Math.max(0, (at - now + 999) / 1000);
        long days = seconds / 86_400;
        long hours = (seconds % 86_400) / 3600;
        long minutes = (seconds % 3600) / 60;
        long secs = seconds % 60;
        if (days > 0) {
            return hours == 0 ? days + "d" : days + "d " + hours + "h";
        }
        if (hours > 0) {
            return hours + "h " + minutes + "m";
        }
        if (minutes > 0) {
            return minutes + "m " + secs + "s";
        }
        return secs + "s";
    }

    /** The zone name staff configured; the server's own time zone when it is empty or unknown. */
    public static ZoneId zone(String configured) {
        if (configured == null || configured.isBlank()) {
            return ZoneId.systemDefault();
        }
        try {
            return ZoneId.of(configured.trim());
        } catch (RuntimeException e) {
            return ZoneId.systemDefault();
        }
    }
}
