package com.cuffcl.blackmarket.catalog;

import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** SQL of the item manager: drafts and remembered rarities (schema 5). Every method runs in the caller's transaction. */
public final class DraftStore {
    private DraftStore() {
    }

    /** Writes a draft as it is now (all of it, replacing what was stored). */
    public static void save(Connection c, Draft d, long now) throws SQLException {
        delete(c, d.owner(), d.catalogue());
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO item_draft_state (owner, catalogue, mode, step, updated_at) VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, d.owner().toString());
            ps.setString(2, d.catalogue());
            ps.setString(3, d.mode().name());
            ps.setString(4, d.step().name());
            ps.setLong(5, now);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO item_drafts (owner, catalogue, entry, item, ref_id, suggested, rarity, manual,"
                + " reason, review, price, increment, stock, player_limit, enabled, repeatable, weight, keep_duplicate, created_at)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            for (Draft.Entry e : d.entries()) {
                ps.setString(1, d.owner().toString());
                ps.setString(2, d.catalogue());
                ps.setInt(3, e.entry);
                ps.setBytes(4, e.data);
                ps.setInt(5, e.refId);
                ps.setString(6, e.suggested == null ? null : e.suggested.name());
                ps.setString(7, e.rarity == null ? null : e.rarity.name());
                ps.setInt(8, e.manual ? 1 : 0);
                ps.setString(9, e.reason);
                ps.setInt(10, e.review ? 1 : 0);
                ps.setLong(11, e.price);
                ps.setLong(12, e.increment);
                ps.setInt(13, e.stock);
                ps.setInt(14, e.playerLimit);
                ps.setInt(15, e.enabled ? 1 : 0);
                ps.setInt(16, e.repeatable ? 1 : 0);
                ps.setInt(17, e.weight);
                ps.setInt(18, e.keepDuplicate ? 1 : 0);
                ps.setLong(19, now);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    public static void delete(Connection c, UUID owner, String catalogue) throws SQLException {
        for (String table : new String[] {"item_drafts", "item_draft_state"}) {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + table + " WHERE owner = ? AND catalogue = ?")) {
                ps.setString(1, owner.toString());
                ps.setString(2, catalogue);
                ps.executeUpdate();
            }
        }
    }

    /** Every stored draft (restart: drafts are resumed where staff left them). */
    public static List<Draft> all(Connection c) throws SQLException {
        Map<String, Draft> drafts = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT owner, catalogue, mode, step FROM item_draft_state");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Draft.Mode mode;
                try {
                    mode = Draft.Mode.valueOf(rs.getString(3));
                } catch (IllegalArgumentException e) {
                    mode = Draft.Mode.ADD;
                }
                Draft d = new Draft(UUID.fromString(rs.getString(1)), rs.getString(2), mode);
                try {
                    d.step(Draft.Step.valueOf(rs.getString(4)));
                } catch (IllegalArgumentException e) {
                    d.step(Draft.Step.ADD);
                }
                drafts.put(rs.getString(1) + "|" + rs.getString(2), d);
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT owner, catalogue, entry, item, ref_id, suggested, rarity, manual, reason, review,"
                + " price, increment, stock, player_limit, enabled, repeatable, weight, keep_duplicate FROM item_drafts ORDER BY entry");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Draft d = drafts.get(rs.getString(1) + "|" + rs.getString(2));
                if (d == null) {
                    continue;
                }
                Draft.Entry e = new Draft.Entry(rs.getInt(3), rs.getBytes(4), rs.getInt(5));
                e.suggested = rarity(rs.getString(6));
                e.rarity = rarity(rs.getString(7));
                e.manual = rs.getInt(8) == 1;
                e.reason = rs.getString(9) == null ? "" : rs.getString(9);
                e.review = rs.getInt(10) == 1;
                e.price = rs.getLong(11);
                e.increment = rs.getLong(12);
                e.stock = rs.getInt(13);
                e.playerLimit = rs.getInt(14);
                e.enabled = rs.getInt(15) == 1;
                e.repeatable = rs.getInt(16) == 1;
                e.weight = rs.getInt(17);
                e.keepDuplicate = rs.getInt(18) == 1;
                d.restore(e);
            }
        }
        return new ArrayList<>(drafts.values());
    }

    private static Rarity rarity(String raw) {
        return raw == null ? null : Rarity.parse(raw, null);
    }

    // ---------------------------------------------------------------- remembered rarities

    public static Map<String, Rarity> memory(Connection c) throws SQLException {
        Map<String, Rarity> map = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT fingerprint, rarity FROM rarity_memory"); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Rarity r = rarity(rs.getString(2));
                if (r != null) {
                    map.put(rs.getString(1), r);
                }
            }
        }
        return map;
    }

    public static void remember(Connection c, String fingerprint, Rarity rarity, String material, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO rarity_memory (fingerprint, rarity, material, updated_at) VALUES (?, ?, ?, ?)"
                + " ON CONFLICT(fingerprint) DO UPDATE SET rarity = excluded.rarity, material = excluded.material, updated_at = excluded.updated_at")) {
            ps.setString(1, fingerprint);
            ps.setString(2, rarity.name());
            ps.setString(3, material);
            ps.setLong(4, now);
            ps.executeUpdate();
        }
    }

    public static int forget(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM rarity_memory")) {
            return ps.executeUpdate();
        }
    }
}
