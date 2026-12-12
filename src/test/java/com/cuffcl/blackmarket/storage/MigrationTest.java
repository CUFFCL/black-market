package com.cuffcl.blackmarket.storage;

import com.cuffcl.blackmarket.TestDb;
import com.cuffcl.blackmarket.auction.AuctionStore;
import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.market.EventStore;
import com.cuffcl.blackmarket.shop.ShopStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Upgrading a database of 1.0.0 / 1.0.1 (schema 1) keeps every balance, item and market. */
class MigrationTest {

    @Test
    void aSchemaOneDatabaseIsUpgradedWithoutLosingAnything() {
        try (TestDb test = new TestDb()) {
            UUID player = UUID.randomUUID();
            test.db.sync(c -> EconomyStore.deposit(c, player, 1234, TxType.ADMIN_GIVE, "admin", null, "t", 1, 1_000_000));
            var item = test.insert(TestDb.item(99, 3, 1));
            test.openEvent("old-market", item);
            // make it look exactly like a 1.0.1 database: no columns of schema 2, version 1
            test.db.sync(c -> {
                try (Statement st = c.createStatement()) {
                    // schema 5 (1.0.11)
                    for (String table : List.of("item_drafts", "item_draft_state", "rarity_memory")) {
                        st.execute("DROP TABLE " + table);
                    }
                    st.execute("ALTER TABLE auction_items DROP COLUMN weight");
                    // schema 4 (1.0.8)
                    st.execute("DROP TABLE money_transfers");
                    st.execute("DROP INDEX idx_transactions_ref");
                    st.execute("ALTER TABLE transactions DROP COLUMN ref");
                    // schema 3 (1.0.3)
                    for (String table : List.of("finder_claims", "reward_items", "auction_items", "auctions", "auction_bids",
                            "auction_participants")) {
                        st.execute("DROP TABLE " + table);
                    }
                    st.execute("ALTER TABLE market_event DROP COLUMN tier");
                    st.execute("ALTER TABLE market_event DROP COLUMN staff_placed");
                    st.execute("ALTER TABLE player_prefs DROP COLUMN cinematic_skip");
                    st.execute("ALTER TABLE player_prefs DROP COLUMN low_effects");
                    // schema 2 (1.0.2)
                    st.execute("DROP INDEX idx_market_event_started");
                    st.execute("ALTER TABLE market_event DROP COLUMN biome");
                    st.execute("ALTER TABLE market_event DROP COLUMN spawn_weight");
                    st.execute("DELETE FROM schema_version WHERE version > 1");
                }
                return null;
            });
            test.reopen();
            int version = test.db.sync(c -> {
                try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT MAX(version) FROM schema_version")) {
                    rs.next();
                    return rs.getInt(1);
                }
            });
            assertEquals(Migrations.latest(), version);
            assertEquals(5, version);
            assertEquals(1234L, (long) test.db.<Long>sync(c -> EconomyStore.balance(c, player)));
            assertEquals(99L, test.db.sync(ShopStore::all).get(0).price());
            List<EventStore.History> history = test.db.sync(c -> EventStore.history(c, 10));
            assertEquals(1, history.size());
            assertEquals("old-market", history.get(0).id());
            assertNull(history.get(0).biome(), "an old market has no stored biome");
            assertEquals("plains (from the hint)", history.get(0).biomeOrClue(), "but its biome hint tells");
            test.db.sync(c -> {
                EventStore.annotate(c, "old-market", "minecraft:snowy_plains", "0.1 = ...");
                return null;
            });
            assertEquals("minecraft:snowy_plains", test.db.sync(c -> EventStore.history(c, 10)).get(0).biome());
            int columns = test.db.sync(c -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM pragma_table_info('market_event') WHERE name IN ('biome', 'spawn_weight')");
                     ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getInt(1);
                }
            });
            assertEquals(2, columns);
            assertEquals("normal", history.get(0).tier(), "an old market is a normal market");
        }
    }

    /**
     * A real database written by 1.0.2 on the test server (schema 2: four players, shop items, 23 markets,
     * transactions, quest progress and purchases) is upgraded to schema 3 without losing or changing a row.
     */
    @Test
    void aRealDatabaseOf102IsUpgradedWithEverythingIntact() throws Exception {
        Path dir = Files.createTempDirectory("bm-102");
        Path copy = dir.resolve("blackmarket.db");
        try (var in = MigrationTest.class.getResourceAsStream("/fixtures/blackmarket-1.0.2.db")) {
            Files.copy(in, copy);
        }
        long[] before;
        try (Connection raw = DriverManager.getConnection("jdbc:sqlite:" + copy)) {
            before = counts(raw);
            assertEquals(2, (int) before[0], "the fixture is a schema 2 (1.0.2) database");
        }
        Database db = Database.open(copy);
        try {
            long[] after = db.sync(MigrationTest::counts);
            assertEquals(5, (int) after[0]);
            for (int i = 1; i < before.length; i++) {
                assertEquals(before[i], after[i], "table " + i + " is unchanged by the upgrade");
            }
            List<EventStore.History> history = db.sync(c -> EventStore.history(c, 100));
            assertEquals(before[3], history.size());
            assertTrue(history.stream().allMatch(h -> "normal".equals(h.tier())), "old markets are normal markets");
            // the new tables work on the upgraded file
            long[] escrow = db.sync(AuctionStore::escrow);
            assertEquals(0L, escrow[1]);
        } finally {
            db.close();
        }
    }

    /** version, balances, sum of balances, markets, shop items, transactions, quest rows, purchases. */
    private static long[] counts(Connection c) throws SQLException {
        String[] queries = {"SELECT MAX(version) FROM schema_version", "SELECT COUNT(*) FROM balances", "SELECT COALESCE(SUM(balance), 0) FROM balances",
            "SELECT COUNT(*) FROM market_event", "SELECT COUNT(*) FROM shop_items", "SELECT COUNT(*) FROM transactions",
            "SELECT COUNT(*) FROM quest_progress", "SELECT COUNT(*) FROM purchases", "SELECT COALESCE(SUM(LENGTH(item)), 0) FROM shop_items"};
        long[] out = new long[queries.length];
        for (int i = 0; i < queries.length; i++) {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(queries[i])) {
                rs.next();
                out[i] = rs.getLong(1);
            }
        }
        // the market count is index 3
        return out;
    }
}
