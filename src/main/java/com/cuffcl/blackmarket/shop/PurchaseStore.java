package com.cuffcl.blackmarket.shop;

import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.market.EventStore;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The purchase transaction.
 *
 * <p>{@link #commit} checks everything and then charges the player, takes the unit from stock, counts
 * it against the player's limit and records the purchase as PENDING, all in one database transaction.
 * It either does all of that or nothing. The item is handed over afterwards and the purchase is then
 * marked DELIVERED; a purchase that is still PENDING (server stopped, inventory full) is delivered the
 * next time the player is online. A purchase id can only ever be committed once.
 */
public final class PurchaseStore {
    private PurchaseStore() {
    }

    public enum Status { OK, DUPLICATE, CHANGED, CLOSED, SOLD_OUT, LIMIT, INSUFFICIENT }

    public record Outcome(Status status, EconomyStore.Result money, int remaining, int bought) {
        public boolean ok() {
            return status == Status.OK;
        }

        static Outcome fail(Status status) {
            return new Outcome(status, null, 0, 0);
        }
    }

    public record Pending(String id, String eventId, int itemId, UUID uuid, long price, byte[] item, long createdAt) {
    }

    public static Outcome commit(Connection c, String purchaseId, String eventId, int itemId, UUID uuid, long expectedPrice,
                                 long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM purchases WHERE id = ?")) {
            ps.setString(1, purchaseId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return Outcome.fail(Status.DUPLICATE);
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT state FROM market_event WHERE id = ?")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !EventStore.ACTIVE.equals(rs.getString(1))) {
                    return Outcome.fail(Status.CLOSED);
                }
            }
        }
        byte[] item;
        long price;
        int limit;
        try (PreparedStatement ps = c.prepareStatement("SELECT item, price, player_limit, enabled FROM shop_items WHERE id = ?")) {
            ps.setInt(1, itemId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || rs.getInt(4) == 0) {
                    return Outcome.fail(Status.CHANGED);
                }
                item = rs.getBytes(1);
                price = rs.getLong(2);
                limit = rs.getInt(3);
            }
        }
        if (price != expectedPrice) {
            // staff changed the price while the player was looking at the old one
            return Outcome.fail(Status.CHANGED);
        }
        int remaining;
        try (PreparedStatement ps = c.prepareStatement("SELECT remaining FROM event_stock WHERE event_id = ? AND item_id = ?")) {
            ps.setString(1, eventId);
            ps.setInt(2, itemId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Outcome.fail(Status.CLOSED);
                }
                remaining = rs.getInt(1);
            }
        }
        if (remaining == 0) {
            return Outcome.fail(Status.SOLD_OUT);
        }
        int bought = 0;
        try (PreparedStatement ps = c.prepareStatement("SELECT count FROM player_purchases WHERE event_id = ? AND item_id = ? AND uuid = ?")) {
            ps.setString(1, eventId);
            ps.setInt(2, itemId);
            ps.setString(3, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    bought = rs.getInt(1);
                }
            }
        }
        if (limit > 0 && bought >= limit) {
            return Outcome.fail(Status.LIMIT);
        }
        EconomyStore.Result money;
        if (price > 0) {
            money = EconomyStore.withdraw(c, uuid, price, TxType.PURCHASE, "shop", "item " + itemId + " event " + eventId, null, now);
            if (!money.ok()) {
                return new Outcome(Status.INSUFFICIENT, money, remaining, bought);
            }
        } else {
            long balance = EconomyStore.balance(c, uuid);
            money = new EconomyStore.Result(EconomyStore.Status.OK, 0, balance, balance);
        }
        // everything checked: from here on only writes
        if (remaining > 0) {
            try (PreparedStatement ps = c.prepareStatement("UPDATE event_stock SET remaining = remaining - 1, sold = sold + 1"
                    + " WHERE event_id = ? AND item_id = ? AND remaining > 0")) {
                ps.setString(1, eventId);
                ps.setInt(2, itemId);
                if (ps.executeUpdate() != 1) {
                    throw new SQLException("stock changed inside the purchase transaction");
                }
            }
            remaining--;
        } else {
            try (PreparedStatement ps = c.prepareStatement("UPDATE event_stock SET sold = sold + 1 WHERE event_id = ? AND item_id = ?")) {
                ps.setString(1, eventId);
                ps.setInt(2, itemId);
                ps.executeUpdate();
            }
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO player_purchases (event_id, item_id, uuid, count) VALUES (?, ?, ?, 1)"
                + " ON CONFLICT(event_id, item_id, uuid) DO UPDATE SET count = count + 1")) {
            ps.setString(1, eventId);
            ps.setInt(2, itemId);
            ps.setString(3, uuid.toString());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO purchases (id, event_id, item_id, uuid, price, item, status, created_at)"
                + " VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)")) {
            ps.setString(1, purchaseId);
            ps.setString(2, eventId);
            ps.setInt(3, itemId);
            ps.setString(4, uuid.toString());
            ps.setLong(5, price);
            ps.setBytes(6, item);
            ps.setLong(7, now);
            ps.executeUpdate();
        }
        return new Outcome(Status.OK, money, remaining, bought + 1);
    }

    /** Kinds of non-shop deliveries that use the same exactly-once delivery as purchases. */
    public static final int FIRST_FINDER_ITEM = -1;
    public static final int AUCTION_ITEM = -2;

    /**
     * Queues an item for exactly-once delivery (a reward or an auction win). Must run inside the
     * transaction that decided the player gets it. Returns false when that id was already queued.
     */
    public static boolean queue(Connection c, String id, String reference, int kind, UUID uuid, long price, byte[] item, long now)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT OR IGNORE INTO purchases (id, event_id, item_id, uuid, price, item, status,"
                + " created_at) VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)")) {
            ps.setString(1, id);
            ps.setString(2, reference);
            ps.setInt(3, kind);
            ps.setString(4, uuid.toString());
            ps.setLong(5, price);
            ps.setBytes(6, item);
            ps.setLong(7, now);
            return ps.executeUpdate() == 1;
        }
    }

    /** Marks a purchase as handed over. Returns false when it already was. */
    public static boolean delivered(Connection c, String purchaseId, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE purchases SET status = 'DELIVERED', delivered_at = ?"
                + " WHERE id = ? AND status = 'PENDING'")) {
            ps.setLong(1, now);
            ps.setString(2, purchaseId);
            return ps.executeUpdate() == 1;
        }
    }

    public static List<Pending> pending(Connection c, UUID uuid) throws SQLException {
        List<Pending> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, event_id, item_id, price, item, created_at FROM purchases"
                + " WHERE uuid = ? AND status = 'PENDING' ORDER BY created_at")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Pending(rs.getString(1), rs.getString(2), rs.getInt(3), uuid, rs.getLong(4), rs.getBytes(5),
                            rs.getLong(6)));
                }
            }
        }
        return list;
    }

    public static int pendingCount(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM purchases WHERE status = 'PENDING'");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** Sold units and revenue of one event. */
    public static long[] sales(Connection c, String eventId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*), COALESCE(SUM(price), 0) FROM purchases WHERE event_id = ? AND item_id >= 0")) {
            ps.setString(1, eventId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new long[] {rs.getLong(1), rs.getLong(2)} : new long[] {0, 0};
            }
        }
    }
}
