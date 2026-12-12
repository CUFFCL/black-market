package com.cuffcl.blackmarket.economy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Dirty Money SQL. Every method runs inside the caller's transaction on the database thread, so a
 * check followed by a change is atomic. Amounts are whole units; a balance can never go below zero or
 * above the configured maximum.
 */
public final class EconomyStore {
    private EconomyStore() {
    }

    public enum Status { OK, INSUFFICIENT, CAPPED, INVALID, MAX_BALANCE }

    /** How a player-to-player transfer ended. Everything except COMPLETED changed no balance. */
    public enum TransferStatus { COMPLETED, SELF, INVALID, DUPLICATE, INSUFFICIENT, RECIPIENT_FULL, DAILY_LIMIT }

    /** The outcome of {@link #transfer}: balances after (equal to before unless COMPLETED). */
    public record Transfer(String id, TransferStatus status, long amount, long senderBefore, long senderAfter, long recipientBefore,
                           long recipientAfter, long sentToday) {
        public boolean ok() {
            return status == TransferStatus.COMPLETED;
        }
    }

    /** A completed transfer the recipient has not been told about. */
    public record Notice(String id, UUID sender, String senderName, long amount, long createdAt) {
    }

    /** {@code applied} is what really changed; it can be less than requested when a daily limit applies. */
    public record Result(Status status, long applied, long balance, long previous) {
        public boolean ok() {
            return status == Status.OK;
        }
    }

    public record Entry(long id, long delta, long balanceAfter, String type, String source, String detail, String actor,
                        long createdAt) {
    }

    public record Top(UUID uuid, String name, long balance) {
    }

    /** Creates the balance row if needed and remembers the latest player name. */
    public static void touch(Connection c, UUID id, String name, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO balances (uuid, name, balance, updated_at) VALUES (?, ?, 0, ?)"
                + " ON CONFLICT(uuid) DO UPDATE SET name = COALESCE(excluded.name, balances.name)")) {
            ps.setString(1, id.toString());
            ps.setString(2, name);
            ps.setLong(3, now);
            ps.executeUpdate();
        }
    }

    public static long balance(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT balance FROM balances WHERE uuid = ?")) {
            ps.setString(1, id.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    /** Looks a player up by their last known name (case-insensitive). */
    public static UUID findByName(Connection c, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT uuid FROM balances WHERE name = ? COLLATE NOCASE LIMIT 1")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? UUID.fromString(rs.getString(1)) : null;
            }
        }
    }

    /** Adds money. Rejected as a whole when it would pass the maximum balance. */
    public static Result deposit(Connection c, UUID id, long amount, TxType type, String source, String detail, String actor,
                                 long now, long maxBalance) throws SQLException {
        long before = balance(c, id);
        if (amount <= 0) {
            return new Result(Status.INVALID, 0, before, before);
        }
        if (amount > maxBalance - before) {
            return new Result(Status.MAX_BALANCE, 0, before, before);
        }
        return apply(c, id, before, amount, type, source, detail, actor, now);
    }

    /**
     * Adds earned money (quests, minigames), limited by the daily limits. {@code totalCap} limits all
     * earnings of the day together, {@code sourceCap} only this source; 0 means no limit. When only part
     * fits, that part is paid.
     */
    public static Result earn(Connection c, UUID id, long amount, TxType type, String source, String detail, long now,
                              long maxBalance, String day, long totalCap, long sourceCap) throws SQLException {
        long before = balance(c, id);
        if (amount <= 0) {
            return new Result(Status.INVALID, 0, before, before);
        }
        long grant = amount;
        if (totalCap > 0) {
            grant = Math.min(grant, totalCap - earnedOn(c, id, day, null));
        }
        if (sourceCap > 0) {
            grant = Math.min(grant, sourceCap - earnedOn(c, id, day, source));
        }
        if (grant <= 0) {
            return new Result(Status.CAPPED, 0, before, before);
        }
        grant = Math.min(grant, maxBalance - before);
        if (grant <= 0) {
            return new Result(Status.MAX_BALANCE, 0, before, before);
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO earnings (uuid, day, source, amount) VALUES (?, ?, ?, ?)"
                + " ON CONFLICT(uuid, day, source) DO UPDATE SET amount = amount + excluded.amount")) {
            ps.setString(1, id.toString());
            ps.setString(2, day);
            ps.setString(3, source);
            ps.setLong(4, grant);
            ps.executeUpdate();
        }
        return apply(c, id, before, grant, type, source, detail, null, now);
    }

    /** Removes money, or fails without changing anything when the balance is too low. */
    public static Result withdraw(Connection c, UUID id, long amount, TxType type, String source, String detail, String actor,
                                  long now) throws SQLException {
        long before = balance(c, id);
        if (amount <= 0) {
            return new Result(Status.INVALID, 0, before, before);
        }
        if (before < amount) {
            return new Result(Status.INSUFFICIENT, 0, before, before);
        }
        return apply(c, id, before, -amount, type, source, detail, actor, now);
    }

    public static Result set(Connection c, UUID id, long amount, String actor, long now, long maxBalance) throws SQLException {
        long before = balance(c, id);
        if (amount < 0 || amount > maxBalance) {
            return new Result(Status.INVALID, 0, before, before);
        }
        if (amount == before) {
            return new Result(Status.OK, 0, before, before);
        }
        return apply(c, id, before, amount - before, TxType.ADMIN_SET, "admin", null, actor, now);
    }

    private static Result apply(Connection c, UUID id, long before, long delta, TxType type, String source, String detail,
                                String actor, long now) throws SQLException {
        return apply(c, id, before, delta, type, source, detail, actor, now, null);
    }

    private static Result apply(Connection c, UUID id, long before, long delta, TxType type, String source, String detail,
                                String actor, long now, String ref) throws SQLException {
        long after = Math.addExact(before, delta);
        if (after < 0) {
            throw new SQLException("balance would become negative");
        }
        // money moved between players is neither newly earned nor spent
        boolean earnedCounts = delta > 0 && type != TxType.ADMIN_SET && type != TxType.AUCTION_REFUND && type != TxType.PLAYER_TRANSFER_IN;
        // a refunded bid was never spent: it is taken off the spent total again
        long spent = delta < 0 && (type == TxType.PURCHASE || type == TxType.AUCTION_BID) ? -delta
                : delta > 0 && type == TxType.AUCTION_REFUND ? -delta : 0;
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO balances (uuid, balance, earned_total, spent_total, updated_at)"
                + " VALUES (?, ?, ?, ?, ?) ON CONFLICT(uuid) DO UPDATE SET balance = excluded.balance,"
                + " earned_total = balances.earned_total + excluded.earned_total,"
                + " spent_total = balances.spent_total + excluded.spent_total, updated_at = excluded.updated_at")) {
            ps.setString(1, id.toString());
            ps.setLong(2, after);
            ps.setLong(3, earnedCounts ? delta : 0);
            ps.setLong(4, spent);
            ps.setLong(5, now);
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO transactions (uuid, delta, balance_after, type, source, detail,"
                + " actor, created_at, ref) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, id.toString());
            ps.setLong(2, delta);
            ps.setLong(3, after);
            ps.setString(4, type.name());
            ps.setString(5, source);
            ps.setString(6, detail);
            ps.setString(7, actor);
            ps.setLong(8, now);
            ps.setString(9, ref);
            ps.executeUpdate();
        }
        return new Result(Status.OK, Math.abs(delta), after, before);
    }

    /** Earned on that day from one source, or from all sources when {@code source} is null. */
    public static long earnedOn(Connection c, UUID id, String day, String source) throws SQLException {
        String sql = "SELECT COALESCE(SUM(amount), 0) FROM earnings WHERE uuid = ? AND day = ?" + (source == null ? "" : " AND source = ?");
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, id.toString());
            ps.setString(2, day);
            if (source != null) {
                ps.setString(3, source);
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    public static List<Entry> history(Connection c, UUID id, int limit) throws SQLException {
        List<Entry> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, delta, balance_after, type, source, detail, actor, created_at"
                + " FROM transactions WHERE uuid = ? ORDER BY id DESC LIMIT ?")) {
            ps.setString(1, id.toString());
            ps.setInt(2, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Entry(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getString(4), rs.getString(5),
                            rs.getString(6), rs.getString(7), rs.getLong(8)));
                }
            }
        }
        return list;
    }

    /** Money created and removed since {@code since}, per transaction type: type -> {in, out}. */
    public static Map<String, long[]> flow(Connection c, long since) throws SQLException {
        Map<String, long[]> map = new LinkedHashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT type, SUM(CASE WHEN delta > 0 THEN delta ELSE 0 END),"
                + " SUM(CASE WHEN delta < 0 THEN -delta ELSE 0 END) FROM transactions WHERE created_at >= ? GROUP BY type ORDER BY type")) {
            ps.setLong(1, since);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    map.put(rs.getString(1), new long[] {rs.getLong(2), rs.getLong(3)});
                }
            }
        }
        return map;
    }

    public static long supply(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(SUM(balance), 0) FROM balances");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    public static List<Top> top(Connection c, int limit) throws SQLException {
        List<Top> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT uuid, name, balance FROM balances WHERE balance > 0"
                + " ORDER BY balance DESC LIMIT ?")) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Top(UUID.fromString(rs.getString(1)), rs.getString(2), rs.getLong(3)));
                }
            }
        }
        return list;
    }

    /** The last known name of a player, or null. */
    public static String name(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM balances WHERE uuid = ?")) {
            ps.setString(1, id.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    /** Whether the plugin has ever seen this player (they have a balance row). */
    public static boolean known(Connection c, UUID id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM balances WHERE uuid = ?")) {
            ps.setString(1, id.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    /** Dirty Money a player sent to other players on a day (completed transfers only). */
    public static long sentOn(Connection c, UUID sender, String day) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(SUM(amount), 0) FROM money_transfers"
                + " WHERE sender = ? AND day = ? AND status = 'COMPLETED'")) {
            ps.setString(1, sender.toString());
            ps.setString(2, day);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    /**
     * Moves Dirty Money from one player to another. Must run inside ONE database transaction (it always
     * does: {@code Database.submit}). In order: the transfer id must be new, the sender must not be the
     * recipient, the daily limit, the sender's balance and the recipient's maximum balance are checked;
     * then the sender is debited, the recipient credited, both history entries are written with the shared
     * id, and the transfer row is completed. A rejected attempt is recorded with its reason and changes no
     * balance. Any error throws, and the caller's transaction rolls back everything, the transfer row
     * included. The sum of both balances is checked before returning.
     */
    public static Transfer transfer(Connection c, String transferId, UUID sender, String senderName, UUID recipient, String recipientName,
                                    long amount, long now, String day, long maxBalance, long dailyLimit) throws SQLException {
        long sBefore = balance(c, sender);
        long rBefore = balance(c, recipient);
        if (exists(c, transferId)) {
            return new Transfer(transferId, TransferStatus.DUPLICATE, amount, sBefore, sBefore, rBefore, rBefore, sentOn(c, sender, day));
        }
        if (sender.equals(recipient)) {
            return new Transfer(transferId, TransferStatus.SELF, amount, sBefore, sBefore, rBefore, rBefore, 0);
        }
        if (amount <= 0) {
            return new Transfer(transferId, TransferStatus.INVALID, amount, sBefore, sBefore, rBefore, rBefore, 0);
        }
        long sent = sentOn(c, sender, day);
        TransferStatus status;
        if (dailyLimit > 0 && amount > dailyLimit - sent) {
            status = TransferStatus.DAILY_LIMIT;
        } else if (sBefore < amount) {
            status = TransferStatus.INSUFFICIENT;
        } else if (amount > maxBalance - rBefore) {
            status = TransferStatus.RECIPIENT_FULL;
        } else {
            status = TransferStatus.COMPLETED;
        }
        touch(c, recipient, recipientName, now);
        insertTransfer(c, transferId, sender, senderName, recipient, recipientName, amount, status, day, now);
        if (status != TransferStatus.COMPLETED) {
            return new Transfer(transferId, status, amount, sBefore, sBefore, rBefore, rBefore, sent);
        }
        String shortId = transferId.length() > 8 ? transferId.substring(0, 8) : transferId;
        Result out = apply(c, sender, sBefore, -amount, TxType.PLAYER_TRANSFER_OUT, "transfer",
                "to " + (recipientName == null ? recipient.toString().substring(0, 8) : recipientName) + " #" + shortId, null, now, transferId);
        long rNow = balance(c, recipient);
        Result in = apply(c, recipient, rNow, amount, TxType.PLAYER_TRANSFER_IN, "transfer",
                "from " + (senderName == null ? sender.toString().substring(0, 8) : senderName) + " #" + shortId, null, now, transferId);
        if (Math.addExact(out.balance(), in.balance()) != Math.addExact(sBefore, rBefore)) {
            throw new SQLException("transfer " + transferId + " would change the total Dirty Money of both players");
        }
        return new Transfer(transferId, TransferStatus.COMPLETED, amount, sBefore, out.balance(), rBefore, in.balance(), sent + amount);
    }

    private static boolean exists(Connection c, String transferId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM money_transfers WHERE id = ?")) {
            ps.setString(1, transferId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void insertTransfer(Connection c, String id, UUID sender, String senderName, UUID recipient, String recipientName,
                                       long amount, TransferStatus status, String day, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO money_transfers (id, sender, recipient, sender_name, recipient_name,"
                + " amount, status, day, created_at, notified_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, id);
            ps.setString(2, sender.toString());
            ps.setString(3, recipient.toString());
            ps.setString(4, senderName);
            ps.setString(5, recipientName);
            ps.setLong(6, amount);
            ps.setString(7, status.name());
            ps.setString(8, day);
            ps.setLong(9, now);
            // only a completed transfer is ever announced to the recipient
            if (status == TransferStatus.COMPLETED) {
                ps.setNull(10, Types.INTEGER);
            } else {
                ps.setLong(10, now);
            }
            ps.executeUpdate();
        }
    }

    /** Marks one transfer as announced. True only for the single call that marked it (exactly-once notices). */
    public static boolean markNotified(Connection c, String transferId, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE money_transfers SET notified_at = ? WHERE id = ? AND notified_at IS NULL"
                + " AND status = 'COMPLETED'")) {
            ps.setLong(1, now);
            ps.setString(2, transferId);
            return ps.executeUpdate() == 1;
        }
    }

    /** Every completed transfer to {@code recipient} not announced yet, marked as announced in the same transaction. */
    public static List<Notice> claimNotices(Connection c, UUID recipient, long now) throws SQLException {
        List<Notice> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, sender, sender_name, amount, created_at FROM money_transfers"
                + " WHERE recipient = ? AND notified_at IS NULL AND status = 'COMPLETED' ORDER BY created_at")) {
            ps.setString(1, recipient.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(new Notice(rs.getString(1), UUID.fromString(rs.getString(2)), rs.getString(3), rs.getLong(4), rs.getLong(5)));
                }
            }
        }
        for (Notice n : list) {
            markNotified(c, n.id(), now);
        }
        return list;
    }

    /** Deletes history older than {@code before}; balances are never touched. */
    public static int pruneHistory(Connection c, long before) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM transactions WHERE created_at < ?")) {
            ps.setLong(1, before);
            return ps.executeUpdate();
        }
    }
}
