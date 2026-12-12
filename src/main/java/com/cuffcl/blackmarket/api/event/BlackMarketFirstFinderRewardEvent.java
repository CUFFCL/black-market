package com.cuffcl.blackmarket.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * The first finder of a market is about to receive the first-finder reward. Fired on the main thread
 * right after {@link BlackMarketDiscoverEvent} with {@code isFirst() == true}, before anything is paid.
 * Cancelling it pays nothing; the player still counts as first finder and nobody else gets the reward.
 */
public final class BlackMarketFirstFinderRewardEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();
    private final String eventId;
    private final Player player;
    private final String tier;
    private long money;
    private boolean cancelled;

    public BlackMarketFirstFinderRewardEvent(String eventId, Player player, String tier, long money) {
        this.eventId = eventId;
        this.player = player;
        this.tier = tier;
        this.money = money;
    }

    public String getEventId() {
        return eventId;
    }

    public Player getPlayer() {
        return player;
    }

    /** The market tier, for example "normal" or "mythic". */
    public String getTier() {
        return tier;
    }

    /** Dirty Money that will be paid. */
    public long getMoney() {
        return money;
    }

    public void setMoney(long money) {
        this.money = Math.max(0, money);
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
