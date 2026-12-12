package com.cuffcl.blackmarket.shop;

import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Shop catalogue and per-event stock SQL. */
public final class ShopStore {
    private ShopStore() {
    }

    public static List<ShopItem> all(Connection c) throws SQLException {
        List<ShopItem> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, item, price, stock, player_limit, rarity, category, enabled,"
                + " featured, weight, rotations, position FROM shop_items ORDER BY position, id"); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Rarity rarity;
                try {
                    rarity = Rarity.valueOf(rs.getString(6));
                } catch (IllegalArgumentException e) {
                    rarity = Rarity.COMMON;
                }
                Set<String> rotations = new HashSet<>();
                for (String r : rs.getString(11).split(",")) {
                    if (!r.isBlank()) {
                        rotations.add(r.trim());
                    }
                }
                list.add(new ShopItem(rs.getInt(1), rs.getBytes(2), rs.getLong(3), rs.getInt(4), rs.getInt(5), rarity, rs.getString(7),
                        rs.getInt(8) != 0, rs.getInt(9) != 0, rs.getInt(10), rotations, rs.getInt(12)));
            }
        }
        return list;
    }

    /** Inserts the item and returns it with its new id. */
    public static ShopItem insert(Connection c, ShopItem item, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO shop_items (item, price, stock, player_limit, rarity, category,"
                + " enabled, featured, weight, rotations, position, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            bind(ps, item);
            ps.setLong(12, now);
            ps.setLong(13, now);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (!keys.next()) {
                    throw new SQLException("no id generated for shop item");
                }
                return item.withId(keys.getInt(1));
            }
        }
    }

    public static void update(Connection c, ShopItem item, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE shop_items SET item = ?, price = ?, stock = ?, player_limit = ?,"
                + " rarity = ?, category = ?, enabled = ?, featured = ?, weight = ?, rotations = ?, position = ?, updated_at = ?"
                + " WHERE id = ?")) {
            bind(ps, item);
            ps.setLong(12, now);
            ps.setInt(13, item.id());
            if (ps.executeUpdate() != 1) {
                throw new SQLException("shop item " + item.id() + " does not exist");
            }
        }
    }

    public static void delete(Connection c, int id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM shop_items WHERE id = ?")) {
            ps.setInt(1, id);
            ps.executeUpdate();
        }
    }

    private static void bind(PreparedStatement ps, ShopItem item) throws SQLException {
        ps.setBytes(1, item.data());
        ps.setLong(2, item.price());
        ps.setInt(3, item.stock());
        ps.setInt(4, item.playerLimit());
        ps.setString(5, item.rarity().name());
        ps.setString(6, item.category());
        ps.setInt(7, item.enabled() ? 1 : 0);
        ps.setInt(8, item.featured() ? 1 : 0);
        ps.setInt(9, item.weight());
        ps.setString(10, String.join(",", item.rotations()));
        ps.setInt(11, item.position());
    }

    /** Creates the stock rows of an event. Rows that already exist are left alone, so this is safe to repeat. */
    public static void initStock(Connection c, String eventId, List<ShopItem> items) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT OR IGNORE INTO event_stock (event_id, item_id, remaining, sold)"
                + " VALUES (?, ?, ?, 0)")) {
            for (ShopItem item : items) {
                ps.setString(1, eventId);
                ps.setInt(2, item.id());
                ps.setInt(3, item.stock());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** item id -> remaining units (-1 = unlimited). */
    public static Map<Integer, Integer> stock(Connection c, String eventId) throws SQLException {
        Map<Integer, Integer> map = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT item_id, remaining FROM event_stock WHERE event_id = ?")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.put(rs.getInt(1), rs.getInt(2));
                }
            }
        }
        return map;
    }

    /** player -> item id -> units bought in this event. */
    public static Map<UUID, Map<Integer, Integer>> bought(Connection c, String eventId) throws SQLException {
        Map<UUID, Map<Integer, Integer>> map = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT uuid, item_id, count FROM player_purchases WHERE event_id = ?")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.computeIfAbsent(UUID.fromString(rs.getString(1)), k -> new HashMap<>()).put(rs.getInt(2), rs.getInt(3));
                }
            }
        }
        return map;
    }
}
