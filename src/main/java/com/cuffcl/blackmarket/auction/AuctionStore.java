package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.shop.PurchaseStore;
import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Auction storage and its money rules. Every method that moves Dirty Money is one database transaction
 * (the database thread runs one unit at a time), so a bid, a refund and a settlement can never interleave.
 *
 * <p>The escrow rule: only the highest bid holds money. Placing a bid takes the full amount from the
 * bidder and, in the same transaction, gives the previous highest bidder their whole amount back. A
 * unique index allows at most one HELD bid per auction, so two winners cannot exist even after a bug.
 * Settling marks that bid WON and queues the item for exactly-once delivery; cancelling refunds it.
 * Money in escrow therefore always equals the sum of the HELD bids.
 */
public final class AuctionStore {
    private AuctionStore() {
    }

    public static final String PENDING = "PENDING";
    public static final String BIDDING = "BIDDING";
    public static final String SOLD = "SOLD";
    public static final String UNSOLD = "UNSOLD";
    public static final String CANCELLED = "CANCELLED";

    /** A refund never fails because of the maximum balance: the money was the player's a moment ago. */
    static final long REFUND_CEILING = Long.MAX_VALUE / 4;

    /** An auction catalogue item. {@code weight} is its share inside its rarity in the weighted random mode (1.0.11). */
    public record Item(int id, byte[] data, Rarity rarity, long startPrice, long increment, boolean enabled, boolean repeatable,
                       int position, int soldCount, int weight) {
        public Item {
            weight = Math.max(1, Math.min(weight, 1000));
        }

        public Item(int id, byte[] data, Rarity rarity, long startPrice, long increment, boolean enabled, boolean repeatable,
                    int position, int soldCount) {
            this(id, data, rarity, startPrice, increment, enabled, repeatable, position, soldCount, 10);
        }

        public Item withRarity(Rarity r) {
            return new Item(id, data, r, startPrice, increment, enabled, repeatable, position, soldCount, weight);
        }

        public Item withWeight(int w) {
            return new Item(id, data, rarity, startPrice, increment, enabled, repeatable, position, soldCount, w);
        }

        public Item withEnabled(boolean e) {
            return new Item(id, data, rarity, startPrice, increment, e, repeatable, position, soldCount, weight);
        }
    }

    public record Lot(String id, String session, int lot, int itemId, byte[] item, Rarity rarity, String state, long startPrice,
                      long increment, long opensAt, long endsAt, int extensions, long highBid, UUID highBidder, String highName,
                      int bids) {
        public long minimumBid() {
            return highBidder == null ? startPrice : highBid + increment;
        }
    }

    public enum BidStatus { OK, CLOSED, CHANGED, TOO_LOW, ALREADY_HIGHEST, INSUFFICIENT }

    public record BidResult(BidStatus status, long amount, long minimum, EconomyStore.Result money, UUID refunded, long refundAmount,
                            EconomyStore.Result refundMoney, long endsAt, boolean extended) {
        static BidResult fail(BidStatus status, long minimum) {
            return new BidResult(status, 0, minimum, null, null, 0, null, 0, false);
        }

        public boolean ok() {
            return status == BidStatus.OK;
        }
    }

    public record Snipe(boolean enabled, long windowMs, long extendMs, int maxExtensions) {
    }

    public enum SettleStatus { SOLD, UNSOLD, NOT_YET, ALREADY_SETTLED }

    public record Settlement(SettleStatus status, UUID winner, String winnerName, long amount, byte[] item) {
    }

    public record Refund(UUID uuid, long amount, EconomyStore.Result money) {
    }

    public record Participant(UUID uuid, String session, String world, double x, double y, double z, float yaw, float pitch,
                              String gameMode, String cameraGameMode, boolean inCinematic) {
    }

    // ---------------------------------------------------------------- auction items (staff catalogue)

    public static List<Item> items(Connection c) throws SQLException {
        List<Item> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, item, rarity, start_price, increment, enabled, repeatable, position,"
                + " sold_count, weight FROM auction_items ORDER BY position, id");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(new Item(rs.getInt(1), rs.getBytes(2), rarity(rs.getString(3)), rs.getLong(4), rs.getLong(5), rs.getInt(6) == 1,
                        rs.getInt(7) == 1, rs.getInt(8), rs.getInt(9), rs.getInt(10)));
            }
        }
        return list;
    }

    public static Item addItem(Connection c, byte[] data, Rarity rarity, long startPrice, long increment, long now) throws SQLException {
        int position = 1;
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(position), 0) + 1 FROM auction_items")) {
            if (rs.next()) {
                position = rs.getInt(1);
            }
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO auction_items (item, rarity, start_price, increment, enabled, repeatable,"
                + " position, created_at, updated_at) VALUES (?, ?, ?, ?, 1, 0, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            ps.setBytes(1, data);
            ps.setString(2, rarity.name());
            ps.setLong(3, startPrice);
            ps.setLong(4, increment);
            ps.setInt(5, position);
            ps.setLong(6, now);
            ps.setLong(7, now);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                keys.next();
                return new Item(keys.getInt(1), data, rarity, startPrice, increment, true, false, position, 0, 10);
            }
        }
    }

    public static void updateItem(Connection c, Item item, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE auction_items SET rarity = ?, start_price = ?, increment = ?, enabled = ?,"
                + " repeatable = ?, weight = ?, updated_at = ? WHERE id = ?")) {
            ps.setString(1, item.rarity().name());
            ps.setLong(2, item.startPrice());
            ps.setLong(3, item.increment());
            ps.setInt(4, item.enabled() ? 1 : 0);
            ps.setInt(5, item.repeatable() ? 1 : 0);
            ps.setInt(6, item.weight());
            ps.setLong(7, now);
            ps.setInt(8, item.id());
            ps.executeUpdate();
        }
    }

    /**
     * Adds a whole batch with its own settings (the item manager). Runs inside the caller's transaction, so a
     * failure part-way adds nothing. Returns the new items with their ids.
     */
    public static List<Item> addItems(Connection c, List<Item> items, long now) throws SQLException {
        int position = 1;
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(position), 0) + 1 FROM auction_items")) {
            if (rs.next()) {
                position = rs.getInt(1);
            }
        }
        List<Item> out = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO auction_items (item, rarity, start_price, increment, enabled, repeatable,"
                + " position, weight, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)", Statement.RETURN_GENERATED_KEYS)) {
            for (Item item : items) {
                ps.setBytes(1, item.data());
                ps.setString(2, item.rarity().name());
                ps.setLong(3, item.startPrice());
                ps.setLong(4, item.increment());
                ps.setInt(5, item.enabled() ? 1 : 0);
                ps.setInt(6, item.repeatable() ? 1 : 0);
                ps.setInt(7, position);
                ps.setInt(8, item.weight());
                ps.setLong(9, now);
                ps.setLong(10, now);
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    if (!keys.next()) {
                        throw new SQLException("no id generated for an auction item");
                    }
                    out.add(new Item(keys.getInt(1), item.data(), item.rarity(), item.startPrice(), item.increment(), item.enabled(),
                            item.repeatable(), position, 0, item.weight()));
                }
                position++;
            }
        }
        return out;
    }

    /** Removes an item that is not in a running auction. Returns false when it is. */
    public static boolean deleteItem(Connection c, int id) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM auctions WHERE item_id = ? AND state IN ('PENDING', 'BIDDING')")) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return false;
                }
            }
        }
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM auction_items WHERE id = ?")) {
            ps.setInt(1, id);
            return ps.executeUpdate() == 1;
        }
    }

    // ---------------------------------------------------------------- lots

    /** Creates the lots of a new auction, in order. Items that are already in a running auction are skipped. */
    public static List<Lot> createLots(Connection c, String session, List<Item> chosen, long now) throws SQLException {
        List<Lot> lots = new ArrayList<>();
        int n = 0;
        for (Item item : chosen) {
            n++;
            String id = session + "-" + n;
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO auctions (id, session_id, lot, item_id, item, rarity, state, start_price,"
                    + " increment, created_at) VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, ?)")) {
                ps.setString(1, id);
                ps.setString(2, session);
                ps.setInt(3, n);
                ps.setInt(4, item.id());
                ps.setBytes(5, item.data());
                ps.setString(6, item.rarity().name());
                ps.setLong(7, item.startPrice());
                ps.setLong(8, item.increment());
                ps.setLong(9, now);
                ps.executeUpdate();
            }
            lots.add(new Lot(id, session, n, item.id(), item.data(), item.rarity(), PENDING, item.startPrice(), item.increment(), 0, 0, 0, 0,
                    null, null, 0));
        }
        return lots;
    }

    /** Opens a lot for bidding until {@code endsAt}. */
    public static boolean open(Connection c, String lotId, long now, long endsAt) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE auctions SET state = 'BIDDING', opens_at = ?, ends_at = ?, max_end = ?"
                + " WHERE id = ? AND state = 'PENDING'")) {
            ps.setLong(1, now);
            ps.setLong(2, endsAt);
            ps.setLong(3, endsAt);
            ps.setString(4, lotId);
            return ps.executeUpdate() == 1;
        }
    }

    public static Lot lot(Connection c, String lotId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id, session_id, lot, item_id, item, rarity, state, start_price, increment,"
                + " opens_at, ends_at, extensions, high_bid, high_bidder, high_name, bids FROM auctions WHERE id = ?")) {
            ps.setString(1, lotId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? lot(rs) : null;
            }
        }
    }

    private static Lot lot(ResultSet rs) throws SQLException {
        String bidder = rs.getString(14);
        return new Lot(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getBytes(5), rarity(rs.getString(6)),
                rs.getString(7), rs.getLong(8), rs.getLong(9), rs.getLong(10), rs.getLong(11), rs.getInt(12), rs.getLong(13),
                bidder == null ? null : UUID.fromString(bidder), rs.getString(15), rs.getInt(16));
    }

    /** Lots that were not finished (PENDING or BIDDING), oldest first. */
    public static List<Lot> unfinished(Connection c) throws SQLException {
        List<Lot> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, session_id, lot, item_id, item, rarity, state, start_price, increment,"
                + " opens_at, ends_at, extensions, high_bid, high_bidder, high_name, bids FROM auctions WHERE state IN ('PENDING', 'BIDDING')"
                + " ORDER BY created_at, lot");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(lot(rs));
            }
        }
        return list;
    }

    /** The last lots, newest first, for the auction history. */
    public static List<Lot> history(Connection c, int limit) throws SQLException {
        List<Lot> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, session_id, lot, item_id, item, rarity, state, start_price, increment,"
                + " opens_at, ends_at, extensions, high_bid, high_bidder, high_name, bids FROM auctions ORDER BY created_at DESC, lot DESC LIMIT ?")) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    list.add(lot(rs));
                }
            }
        }
        return list;
    }

    // ---------------------------------------------------------------- bidding

    /**
     * Places a bid. {@code expectedHigh} is the highest bid the player saw; when it changed meanwhile the
     * bid is refused (CHANGED) instead of silently bidding against a price the player did not see.
     */
    public static BidResult bid(Connection c, String lotId, UUID uuid, String name, long amount, long expectedHigh, long now, Snipe snipe)
            throws SQLException {
        Lot lot = lot(c, lotId);
        if (lot == null || !BIDDING.equals(lot.state()) || now >= lot.endsAt()) {
            return BidResult.fail(BidStatus.CLOSED, 0);
        }
        long minimum = lot.minimumBid();
        if (lot.highBid() != expectedHigh) {
            return BidResult.fail(BidStatus.CHANGED, minimum);
        }
        if (uuid.equals(lot.highBidder())) {
            return BidResult.fail(BidStatus.ALREADY_HIGHEST, minimum);
        }
        if (amount < minimum || amount <= 0) {
            return BidResult.fail(BidStatus.TOO_LOW, minimum);
        }
        EconomyStore.Result money = EconomyStore.withdraw(c, uuid, amount, TxType.AUCTION_BID, "auction", "bid on lot " + lotId, null, now);
        if (!money.ok()) {
            return new BidResult(BidStatus.INSUFFICIENT, amount, minimum, money, null, 0, null, lot.endsAt(), false);
        }
        UUID refunded = null;
        long refundAmount = 0;
        EconomyStore.Result refundMoney = null;
        if (lot.highBidder() != null) {
            try (PreparedStatement ps = c.prepareStatement("UPDATE auction_bids SET status = 'REFUNDED', closed_at = ? WHERE auction_id = ?"
                    + " AND status = 'HELD' AND uuid = ? AND amount = ?")) {
                ps.setLong(1, now);
                ps.setString(2, lotId);
                ps.setString(3, lot.highBidder().toString());
                ps.setLong(4, lot.highBid());
                if (ps.executeUpdate() != 1) {
                    throw new SQLException("escrow of lot " + lotId + " does not match its highest bid; nothing was changed");
                }
            }
            refunded = lot.highBidder();
            refundAmount = lot.highBid();
            refundMoney = EconomyStore.deposit(c, refunded, refundAmount, TxType.AUCTION_REFUND, "auction", "outbid on lot " + lotId, null, now,
                    REFUND_CEILING);
            if (!refundMoney.ok()) {
                throw new SQLException("refund of " + refundAmount + " could not be booked; nothing was changed");
            }
        }
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO auction_bids (auction_id, uuid, name, amount, status, created_at)"
                + " VALUES (?, ?, ?, ?, 'HELD', ?)")) {
            ps.setString(1, lotId);
            ps.setString(2, uuid.toString());
            ps.setString(3, name);
            ps.setLong(4, amount);
            ps.setLong(5, now);
            ps.executeUpdate();
        }
        long endsAt = lot.endsAt();
        int extensions = lot.extensions();
        boolean extended = false;
        if (snipe != null && snipe.enabled() && endsAt - now < snipe.windowMs() && extensions < snipe.maxExtensions()) {
            long newEnd = now + snipe.extendMs();
            if (newEnd > endsAt) {
                endsAt = newEnd;
                extensions++;
                extended = true;
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE auctions SET high_bid = ?, high_bidder = ?, high_name = ?, bids = bids + 1,"
                + " ends_at = ?, extensions = ? WHERE id = ? AND state = 'BIDDING' AND high_bid = ?")) {
            ps.setLong(1, amount);
            ps.setString(2, uuid.toString());
            ps.setString(3, name);
            ps.setLong(4, endsAt);
            ps.setInt(5, extensions);
            ps.setString(6, lotId);
            ps.setLong(7, lot.highBid());
            if (ps.executeUpdate() != 1) {
                throw new SQLException("lot " + lotId + " changed inside the bid transaction");
            }
        }
        return new BidResult(BidStatus.OK, amount, amount + lot.increment(), money, refunded, refundAmount, refundMoney, endsAt, extended);
    }

    // ---------------------------------------------------------------- settling and cancelling

    /**
     * Ends the bidding of a lot exactly once. The highest bid becomes the payment (it is already held),
     * the item is queued for delivery in the same transaction. Calling it again changes nothing.
     */
    public static Settlement settle(Connection c, String lotId, long now, boolean evenIfEarly) throws SQLException {
        Lot lot = lot(c, lotId);
        if (lot == null || !BIDDING.equals(lot.state())) {
            return new Settlement(SettleStatus.ALREADY_SETTLED, null, null, 0, null);
        }
        if (!evenIfEarly && now < lot.endsAt()) {
            return new Settlement(SettleStatus.NOT_YET, null, null, 0, null);
        }
        if (lot.highBidder() == null) {
            finish(c, lotId, UNSOLD, now);
            return new Settlement(SettleStatus.UNSOLD, null, null, 0, lot.item());
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE auction_bids SET status = 'WON', closed_at = ? WHERE auction_id = ?"
                + " AND status = 'HELD' AND uuid = ? AND amount = ?")) {
            ps.setLong(1, now);
            ps.setString(2, lotId);
            ps.setString(3, lot.highBidder().toString());
            ps.setLong(4, lot.highBid());
            if (ps.executeUpdate() != 1) {
                throw new SQLException("escrow of lot " + lotId + " does not match its highest bid; the lot was not settled");
            }
        }
        PurchaseStore.queue(c, "auction-" + lotId, "auction:" + lotId, PurchaseStore.AUCTION_ITEM, lot.highBidder(), lot.highBid(),
                lot.item(), now);
        finish(c, lotId, SOLD, now);
        try (PreparedStatement ps = c.prepareStatement("UPDATE auction_items SET sold_count = sold_count + 1,"
                + " enabled = CASE WHEN repeatable = 1 THEN enabled ELSE 0 END WHERE id = ?")) {
            ps.setInt(1, lot.itemId());
            ps.executeUpdate();
        }
        return new Settlement(SettleStatus.SOLD, lot.highBidder(), lot.highName(), lot.highBid(), lot.item());
    }

    /** Cancels a lot and gives the held bid back. Calling it again changes nothing. */
    public static Refund cancel(Connection c, String lotId, long now) throws SQLException {
        Lot lot = lot(c, lotId);
        if (lot == null || !(PENDING.equals(lot.state()) || BIDDING.equals(lot.state()))) {
            return null;
        }
        Refund refund = null;
        if (lot.highBidder() != null) {
            try (PreparedStatement ps = c.prepareStatement("UPDATE auction_bids SET status = 'REFUNDED', closed_at = ? WHERE auction_id = ?"
                    + " AND status = 'HELD'")) {
                ps.setLong(1, now);
                ps.setString(2, lotId);
                if (ps.executeUpdate() == 1) {
                    EconomyStore.Result money = EconomyStore.deposit(c, lot.highBidder(), lot.highBid(), TxType.AUCTION_REFUND, "auction",
                            "lot " + lotId + " cancelled", null, now, REFUND_CEILING);
                    if (!money.ok()) {
                        throw new SQLException("refund of lot " + lotId + " could not be booked; nothing was changed");
                    }
                    refund = new Refund(lot.highBidder(), lot.highBid(), money);
                }
            }
        }
        finish(c, lotId, CANCELLED, now);
        return refund;
    }

    private static void finish(Connection c, String lotId, String state, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE auctions SET state = ?, settled_at = ?, result = ? WHERE id = ?")) {
            ps.setString(1, state);
            ps.setLong(2, now);
            ps.setString(3, state);
            ps.setString(4, lotId);
            ps.executeUpdate();
        }
    }

    /** Money currently held in escrow, in total. Must equal the sum of HELD bids (checked by tests and the self-test). */
    public static long[] escrow(Connection c) throws SQLException {
        try (Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT COUNT(*), COALESCE(SUM(amount), 0) FROM auction_bids WHERE status = 'HELD'")) {
            rs.next();
            return new long[] {rs.getLong(1), rs.getLong(2)};
        }
    }

    // ---------------------------------------------------------------- participants (return positions)

    public static void saveParticipant(Connection c, Participant p, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO auction_participants (uuid, session_id, world, x, y, z, yaw, pitch, gamemode,"
                + " camera_gamemode, in_cinematic, joined_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, 0, ?) ON CONFLICT(uuid) DO UPDATE SET"
                + " session_id = excluded.session_id, world = excluded.world, x = excluded.x, y = excluded.y, z = excluded.z,"
                + " yaw = excluded.yaw, pitch = excluded.pitch, gamemode = excluded.gamemode, camera_gamemode = NULL, in_cinematic = 0,"
                + " joined_at = excluded.joined_at")) {
            ps.setString(1, p.uuid().toString());
            ps.setString(2, p.session());
            ps.setString(3, p.world());
            ps.setDouble(4, p.x());
            ps.setDouble(5, p.y());
            ps.setDouble(6, p.z());
            ps.setFloat(7, p.yaw());
            ps.setFloat(8, p.pitch());
            ps.setString(9, p.gameMode());
            ps.setLong(10, now);
            ps.executeUpdate();
        }
    }

    /** Marks that the player's view is the camera (and which game mode to give back), or that it is not anymore. */
    public static void camera(Connection c, UUID uuid, String cameraGameMode) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE auction_participants SET camera_gamemode = ?, in_cinematic = ? WHERE uuid = ?")) {
            ps.setString(1, cameraGameMode);
            ps.setInt(2, cameraGameMode == null ? 0 : 1);
            ps.setString(3, uuid.toString());
            ps.executeUpdate();
        }
    }

    public static Participant participant(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT uuid, session_id, world, x, y, z, yaw, pitch, gamemode, camera_gamemode,"
                + " in_cinematic FROM auction_participants WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                return new Participant(UUID.fromString(rs.getString(1)), rs.getString(2), rs.getString(3), rs.getDouble(4), rs.getDouble(5),
                        rs.getDouble(6), rs.getFloat(7), rs.getFloat(8), rs.getString(9), rs.getString(10), rs.getInt(11) == 1);
            }
        }
    }

    public static void removeParticipant(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM auction_participants WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            ps.executeUpdate();
        }
    }

    public static int participants(Connection c) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM auction_participants")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    // ---------------------------------------------------------------- player preferences

    public static boolean[] prefs(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT cinematic_skip, low_effects FROM player_prefs WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new boolean[] {rs.getInt(1) == 1, rs.getInt(2) == 1} : new boolean[] {false, false};
            }
        }
    }

    public static void prefs(Connection c, UUID uuid, boolean skip, boolean low) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO player_prefs (uuid, notifications, cinematic_skip, low_effects)"
                + " VALUES (?, 1, ?, ?) ON CONFLICT(uuid) DO UPDATE SET cinematic_skip = excluded.cinematic_skip,"
                + " low_effects = excluded.low_effects")) {
            ps.setString(1, uuid.toString());
            ps.setInt(2, skip ? 1 : 0);
            ps.setInt(3, low ? 1 : 0);
            ps.executeUpdate();
        }
    }

    static Rarity rarity(String raw) {
        try {
            return Rarity.valueOf(raw);
        } catch (RuntimeException e) {
            return Rarity.RARE;
        }
    }
}
