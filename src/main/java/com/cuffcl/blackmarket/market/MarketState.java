package com.cuffcl.blackmarket.market;

import java.util.EnumSet;
import java.util.Set;

/**
 * Lifecycle of the Black Market. There is at most one market at any time.
 *
 * <pre>
 * RECOVERY ──► INACTIVE ◄──► SCHEDULING ──► SPAWNING ──► ACTIVE ──► CLOSING ──► CLEANUP ──► INACTIVE
 *    │                            ▲             │
 *    └──────────► ACTIVE          └─────────────┘ (no safe place found: postponed)
 * </pre>
 */
public enum MarketState {
    /** No market and no timer (automatic events off, or between cleanup and the next schedule). */
    INACTIVE,
    /** Waiting for the next spawn time. */
    SCHEDULING,
    /** Looking for a safe place and creating the market. */
    SPAWNING,
    /** The merchant is in the world and the shop is open. */
    ACTIVE,
    /** The shop is closed and the merchant is leaving. */
    CLOSING,
    /** Removing the merchant, the map zone and temporary data. */
    CLEANUP,
    /** Startup: restoring or closing an event that was running when the server stopped. */
    RECOVERY;

    public Set<MarketState> next() {
        return switch (this) {
            case INACTIVE -> EnumSet.of(SCHEDULING, SPAWNING);
            case SCHEDULING -> EnumSet.of(SPAWNING, INACTIVE);
            case SPAWNING -> EnumSet.of(ACTIVE, SCHEDULING, INACTIVE);
            case ACTIVE -> EnumSet.of(CLOSING);
            case CLOSING -> EnumSet.of(CLEANUP);
            case CLEANUP -> EnumSet.of(INACTIVE);
            case RECOVERY -> EnumSet.of(ACTIVE, INACTIVE, CLEANUP);
        };
    }

    public boolean canMoveTo(MarketState target) {
        return next().contains(target);
    }

    /** True while a market exists in some form (so no second one may start). */
    public boolean busy() {
        return this == SPAWNING || this == ACTIVE || this == CLOSING || this == CLEANUP || this == RECOVERY;
    }
}
