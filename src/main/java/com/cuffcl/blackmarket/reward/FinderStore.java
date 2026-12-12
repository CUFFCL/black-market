package com.cuffcl.blackmarket.reward;

import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.shop.PurchaseStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The first-finder transaction and the reward items.
 *
 * <p>{@link #claim} decides who was first, checks the limits, pays the money and queues the items in ONE
 * database transaction. The claim row's primary key is the market id, so a market can never pay twice:
 * not after a restart, not when two discoveries arrive at once, not after a bug elsewhere.
 */
public final class FinderStore {
    private FinderStore() {
    }

    public enum Status { PAID, NOT_FIRST, ALREADY_CLAIMED, DAILY_LIMIT, COOLDOWN }

    public record Reward(long money, List<byte[]> items, int commands) {
    }

    public record Claim(Status status, long money, int items, EconomyStore.Result moneyResult) {
        public boolean paid() {
            return status == Status.PAID;
        }
    }

    public record Item(int id, String tier, byte[] data, int position) {
    }

    /**
     * @param dayStart    start of the current day in the server's time zone (epoch millis), for the daily limit
     * @param cooldownMs  minimum time since this player's previous first-finder reward
     */
    public static Claim claim(Connection c, String eventId, UUID uuid, String tier, Reward reward, int dailyLimit, long dayStart,
                              long cooldownMs, long now, long maxBalance) throws SQLException {
        // 1. first? The market row decides, atomically: only one player can ever set discovered_by.
        try (PreparedStatement ps = c.prepareStatement("UPDATE market_event SET discovered_by = ? WHERE id = ? AND discovered_by IS NULL")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, eventId);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT discovered_by FROM market_event WHERE id = ?")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !uuid.toString().equals(rs.getString(1))) {
                    return new Claim(Status.NOT_FIRST, 0, 0, null);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM finder_claims WHERE event_id = ?")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new Claim(Status.ALREADY_CLAIMED, 0, 0, null);
                }
            }
        }
        // 2. limits: counted over rewards that really paid something
        Status limited = null;
        if (dailyLimit > 0) {
            try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM finder_claims WHERE uuid = ? AND created_at >= ?"
                    + " AND (money > 0 OR items > 0 OR commands > 0)")) {
                ps.setString(1, uuid.toString());
                ps.setLong(2, dayStart);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next() && rs.getInt(1) >= dailyLimit) {
                        limited = Status.DAILY_LIMIT;
                    }
                }
            }
        }
        if (limited == null && cooldownMs > 0) {
            try (PreparedStatement ps = c.prepareStatement("SELECT MAX(created_at) FROM finder_claims WHERE uuid = ?"
                    + " AND (money > 0 OR items > 0 OR commands > 0)")) {
                ps.setString(1, uuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        long last = rs.getLong(1);
                        if (!rs.wasNull() && now - last < cooldownMs) {
                            limited = Status.COOLDOWN;
                        }
                    }
                }
            }
        }
        if (limited != null) {
            // the market is still "claimed": nobody else becomes first finder after this player
            insert(c, eventId, uuid, tier, 0, 0, 0, now);
            return new Claim(limited, 0, 0, null);
        }
        // 3. pay and queue, in this same transaction
        EconomyStore.Result money = null;
        long paid = 0;
        if (reward.money() > 0) {
            money = EconomyStore.deposit(c, uuid, reward.money(), TxType.FIRST_FINDER, "first-finder", "market " + eventId, null, now,
                    maxBalance);
            paid = money.ok() ? money.applied() : 0;
        }
        int queued = 0;
        for (int i = 0; i < reward.items().size(); i++) {
            if (PurchaseStore.queue(c, "finder-" + eventId + "-" + i, eventId, PurchaseStore.FIRST_FINDER_ITEM, uuid, 0,
                    reward.items().get(i), now)) {
                queued++;
            }
        }
        insert(c, eventId, uuid, tier, paid, queued, reward.commands(), now);
        return new Claim(Status.PAID, paid, queued, money);
    }

    private static void insert(Connection c, String eventId, UUID uuid, String tier, long money, int items, int commands, long now)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO finder_claims (event_id, uuid, tier, money, items, commands, created_at)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, eventId);
            ps.setString(2, uuid.toString());
            ps.setString(3, tier);
            ps.setLong(4, money);
            ps.setInt(5, items);
            ps.setInt(6, commands);
            ps.setLong(7, now);
            ps.executeUpdate();
        }
    }

    /** Who got the reward of a market, or null. */
    public static UUID claimedBy(Connection c, String eventId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT uuid FROM finder_claims WHERE event_id = ?")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? UUID.fromString(rs.getString(1)) : null;
            }
        }
    }

    public static int claims(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM finder_claims WHERE money > 0 OR items > 0 OR commands > 0");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    // ---------------------------------------------------------------- reward items

    public static List<Item> items(Connection c, String kind) throws SQLException {
        List<Item> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, tier, item, position FROM reward_items WHERE kind = ? ORDER BY position, id")) {
            ps.setString(1, kind);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Item(rs.getInt(1), rs.getString(2), rs.getBytes(3), rs.getInt(4)));
                }
            }
        }
        return list;
    }

    public static Item addItem(Connection c, String kind, String tier, byte[] data, long now) throws SQLException {
        int position = 1;
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(position), 0) + 1 FROM reward_items WHERE kind = ?")) {
            ps.setString(1, kind);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    position = rs.getInt(1);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO reward_items (kind, tier, item, position, created_at) VALUES (?, ?, ?, ?, ?)",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, kind);
            ps.setString(2, tier);
            ps.setBytes(3, data);
            ps.setInt(4, position);
            ps.setLong(5, now);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return new Item(keys.getInt(1), tier, data, position);
            }
        }
    }

    public static boolean removeItem(Connection c, int id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM reward_items WHERE id = ?")) {
            ps.setInt(1, id);
            return ps.executeUpdate() == 1;
        }
    }
}
