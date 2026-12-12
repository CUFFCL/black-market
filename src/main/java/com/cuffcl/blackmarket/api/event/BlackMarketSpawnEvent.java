package com.cuffcl.blackmarket.api.event;

import org.bukkit.Location;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * A Black Market is about to open. Cancel it to stop this market (it is tried again later).
 * The location is the merchant's real, secret position: never show it to players.
 */
public final class BlackMarketSpawnEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final String eventId;
    private final Location location;
    private final long endsAt;
    private final double searchRadius;
    private boolean cancelled;

    public BlackMarketSpawnEvent(String eventId, Location location, long endsAt, double searchRadius) {
        this.eventId = eventId;
        this.location = location;
        this.endsAt = endsAt;
        this.searchRadius = searchRadius;
    }

    /** Unique id of this market. */
    public String getEventId() {
        return eventId;
    }

    /** The merchant's real position. Secret. */
    public Location getLocation() {
        return location;
    }

    /** When the market closes (epoch milliseconds). */
    public long getEndsAt() {
        return endsAt;
    }

    /** Radius of the first public search zone. */
    public double getSearchRadius() {
        return searchRadius;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
