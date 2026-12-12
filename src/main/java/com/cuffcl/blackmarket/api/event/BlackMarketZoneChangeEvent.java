package com.cuffcl.blackmarket.api.event;

import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * The public search zone changed. Centre and radius are what the live map shows; they are not the
 * merchant's position.
 */
public final class BlackMarketZoneChangeEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final String eventId;
    private final int phase;
    private final String world;
    private final double centerX;
    private final double centerZ;
    private final double radius;

    public BlackMarketZoneChangeEvent(String eventId, int phase, String world, double centerX, double centerZ, double radius) {
        this.eventId = eventId;
        this.phase = phase;
        this.world = world;
        this.centerX = centerX;
        this.centerZ = centerZ;
        this.radius = radius;
    }

    /** Unique id of the market. */
    public String getEventId() {
        return eventId;
    }

    /** Zone index, starting at 0. */
    public int getPhase() {
        return phase;
    }

    /** World name. */
    public String getWorld() {
        return world;
    }

    /** X of the public circle centre. */
    public double getCenterX() {
        return centerX;
    }

    /** Z of the public circle centre. */
    public double getCenterZ() {
        return centerZ;
    }

    /** Radius of the public circle in blocks. */
    public double getRadius() {
        return radius;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
