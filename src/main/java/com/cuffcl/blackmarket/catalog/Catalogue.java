package com.cuffcl.blackmarket.catalog;

import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/**
 * A catalogue the item manager can fill: the Black Market shop or the Secret Exchange auction items. Both use the
 * same screens and the same classifier, but their items, tables and settings stay separate; nothing added to one
 * appears in the other.
 */
public interface Catalogue {
    /** "shop" or "auction". */
    String id();

    /** For menus: "Black Market Items", "Auction Items". */
    String title();

    /** The admin category that may edit it ({@code blackmarket.admin.<permission>}). */
    String permission();

    boolean auction();

    /** A saved item, as the manager shows it. */
    record Saved(int id, byte[] data, Rarity rarity, boolean enabled, int weight, String detail) {
    }

    List<Saved> saved();

    /**
     * Adds entries inside the caller's transaction. Returns what to do on the main thread once it is committed
     * (refresh the catalogue's own cache).
     */
    Runnable insert(Connection c, List<Draft.Entry> entries, ItemManager prices, long now) throws SQLException;

    /** Changes rarities of saved items inside the caller's transaction (staff confirmed them). */
    Runnable setRarities(Connection c, Map<Integer, Rarity> changes, long now) throws SQLException;

    /**
     * The chance that a draw lands on each rarity, from 0 to 1, with the catalogue as it is now (shop: share of the
     * random-slot weight; auction: the weighted random mode). Rarities without eligible items are 0.
     */
    default Map<Rarity, Double> chances() {
        return chances(List.of());
    }

    /** {@link #chances()} as it would be once these draft entries are saved (duplicates that are skipped do not count). */
    Map<Rarity, Double> chances(List<Draft.Entry> adding);

    /** One line explaining {@link #chances()}. */
    String chanceExplanation();
}
