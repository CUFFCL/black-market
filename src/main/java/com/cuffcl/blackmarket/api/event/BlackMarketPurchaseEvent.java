package com.cuffcl.blackmarket.api.event;

import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;

/**
 * A purchase was paid and recorded. Informational: it cannot be cancelled any more.
 */
public final class BlackMarketPurchaseEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();
    private final Player player;
    private final String eventId;
    private final String purchaseId;
    private final int itemId;
    private final ItemStack item;
    private final long price;

    public BlackMarketPurchaseEvent(Player player, String eventId, String purchaseId, int itemId, ItemStack item, long price) {
        this.player = player;
        this.eventId = eventId;
        this.purchaseId = purchaseId;
        this.itemId = itemId;
        this.item = item;
        this.price = price;
    }

    /** The buyer. */
    public Player getPlayer() {
        return player;
    }

    /** Unique id of the market. */
    public String getEventId() {
        return eventId;
    }

    /** Unique id of the purchase. */
    public String getPurchaseId() {
        return purchaseId;
    }

    /** Catalogue id of the item. */
    public int getItemId() {
        return itemId;
    }

    /** A copy of the item that was bought. */
    public ItemStack getItem() {
        return item;
    }

    /** Dirty Money paid. */
    public long getPrice() {
        return price;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
