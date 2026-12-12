package com.cuffcl.blackmarket.api.event;

import java.util.UUID;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;

/**
 * A Dirty Money balance changed. Fired on the main thread after the change was saved.
 */
public final class DirtyMoneyBalanceChangeEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final UUID playerId;
    private final long before;
    private final long after;
    private final String type;
    private final String source;

    public DirtyMoneyBalanceChangeEvent(UUID playerId, long before, long after, String type, String source) {
        this.playerId = playerId;
        this.before = before;
        this.after = after;
        this.type = type;
        this.source = source;
    }

    /** The player whose balance changed. */
    public UUID getPlayerId() {
        return playerId;
    }

    /** Balance before. */
    public long getBefore() {
        return before;
    }

    /** Balance after. */
    public long getAfter() {
        return after;
    }

    /** ADMIN_GIVE, ADMIN_REMOVE, ADMIN_SET, PURCHASE, QUEST, MINIGAME, EXCHANGE or API. */
    public String getType() {
        return type;
    }

    /** Short source label, for example shop, quest, minigame. */
    public String getSource() {
        return source;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
