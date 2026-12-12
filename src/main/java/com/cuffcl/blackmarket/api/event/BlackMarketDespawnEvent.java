package com.cuffcl.blackmarket.api.event;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * A Black Market has closed and everything it created was removed.
 */
public final class BlackMarketDespawnEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final String eventId;
    private final String reason;

    public BlackMarketDespawnEvent(String eventId, String reason) {
        this.eventId = eventId;
        this.reason = reason;
    }

    /** Unique id of the market. */
    public String getEventId() {
        return eventId;
    }

    /** EXPIRED, ADMIN, RESTART or SHUTDOWN. */
    public String getReason() {
        return reason;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
