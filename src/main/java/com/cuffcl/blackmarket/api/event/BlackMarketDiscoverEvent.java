package com.cuffcl.blackmarket.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * A player reached the merchant for the first time in this market.
 */
public final class BlackMarketDiscoverEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final String eventId;
    private final Player player;
    private final boolean first;

    public BlackMarketDiscoverEvent(String eventId, Player player, boolean first) {
        this.eventId = eventId;
        this.player = player;
        this.first = first;
    }

    /** Unique id of the market. */
    public String getEventId() {
        return eventId;
    }

    /** The player who found the merchant. */
    public Player getPlayer() {
        return player;
    }

    /** True for the first player to find this market. */
    public boolean isFirst() {
        return first;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
