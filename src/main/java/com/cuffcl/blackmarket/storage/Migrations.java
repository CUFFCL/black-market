package com.cuffcl.blackmarket.storage;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/** Versioned schema. Add a new entry at the end; never edit an existing one. */
final class Migrations {
    private Migrations() {
    }

    private static final String[][] VERSIONS = {
            // 1: initial schema
            new String[] {
                "CREATE TABLE balances (uuid TEXT PRIMARY KEY, name TEXT, balance INTEGER NOT NULL DEFAULT 0 CHECK (balance >= 0),"
                        + " earned_total INTEGER NOT NULL DEFAULT 0, spent_total INTEGER NOT NULL DEFAULT 0, updated_at INTEGER NOT NULL)",
                "CREATE TABLE transactions (id INTEGER PRIMARY KEY AUTOINCREMENT, uuid TEXT NOT NULL, delta INTEGER NOT NULL,"
                        + " balance_after INTEGER NOT NULL, type TEXT NOT NULL, source TEXT, detail TEXT, actor TEXT, created_at INTEGER NOT NULL)",
                "CREATE INDEX idx_transactions_uuid ON transactions (uuid, id)",
                "CREATE INDEX idx_transactions_time ON transactions (created_at)",
                "CREATE TABLE earnings (uuid TEXT NOT NULL, day TEXT NOT NULL, source TEXT NOT NULL, amount INTEGER NOT NULL,"
                        + " PRIMARY KEY (uuid, day, source))",
                "CREATE TABLE shop_items (id INTEGER PRIMARY KEY AUTOINCREMENT, item BLOB NOT NULL, price INTEGER NOT NULL,"
                        + " stock INTEGER NOT NULL, player_limit INTEGER NOT NULL, rarity TEXT NOT NULL, category TEXT NOT NULL,"
                        + " enabled INTEGER NOT NULL, featured INTEGER NOT NULL, weight INTEGER NOT NULL, rotations TEXT NOT NULL,"
                        + " position INTEGER NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)",
                "CREATE TABLE market_event (id TEXT PRIMARY KEY, state TEXT NOT NULL, world TEXT NOT NULL, x INTEGER NOT NULL,"
                        + " y INTEGER NOT NULL, z INTEGER NOT NULL, started_at INTEGER NOT NULL, ends_at INTEGER NOT NULL,"
                        + " phase INTEGER NOT NULL, zones TEXT NOT NULL, rotation TEXT NOT NULL, rotation_name TEXT NOT NULL,"
                        + " clues TEXT NOT NULL, discovered_by TEXT, ended_at INTEGER, end_reason TEXT)",
                "CREATE INDEX idx_market_event_state ON market_event (state)",
                "CREATE TABLE event_stock (event_id TEXT NOT NULL, item_id INTEGER NOT NULL, remaining INTEGER NOT NULL,"
                        + " sold INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (event_id, item_id))",
                "CREATE TABLE player_purchases (event_id TEXT NOT NULL, item_id INTEGER NOT NULL, uuid TEXT NOT NULL,"
                        + " count INTEGER NOT NULL, PRIMARY KEY (event_id, item_id, uuid))",
                "CREATE TABLE purchases (id TEXT PRIMARY KEY, event_id TEXT NOT NULL, item_id INTEGER NOT NULL, uuid TEXT NOT NULL,"
                        + " price INTEGER NOT NULL, item BLOB NOT NULL, status TEXT NOT NULL, created_at INTEGER NOT NULL, delivered_at INTEGER)",
                "CREATE INDEX idx_purchases_pending ON purchases (uuid, status)",
                "CREATE TABLE quest_progress (uuid TEXT NOT NULL, quest_id TEXT NOT NULL, period TEXT NOT NULL,"
                        + " progress INTEGER NOT NULL, completed_at INTEGER, claimed_at INTEGER, updated_at INTEGER NOT NULL,"
                        + " PRIMARY KEY (uuid, quest_id, period))",
                "CREATE TABLE reward_ledger (reward_key TEXT PRIMARY KEY, uuid TEXT NOT NULL, source TEXT NOT NULL,"
                        + " amount INTEGER NOT NULL, created_at INTEGER NOT NULL)",
                "CREATE INDEX idx_reward_ledger_uuid ON reward_ledger (uuid, source, created_at)",
                "CREATE TABLE player_prefs (uuid TEXT PRIMARY KEY, notifications INTEGER NOT NULL DEFAULT 1)",
                "CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT NOT NULL)"
            },
            // 2 (1.0.2): where each market was, for the history and for spreading markets over the map
            new String[] {
                "ALTER TABLE market_event ADD COLUMN biome TEXT",
                "ALTER TABLE market_event ADD COLUMN spawn_weight TEXT",
                "CREATE INDEX idx_market_event_started ON market_event (started_at)"
            },
            // 3 (1.0.3): market tiers, first finder rewards, auctions with escrow, cinematic preferences
            new String[] {
                "ALTER TABLE market_event ADD COLUMN tier TEXT",
                "ALTER TABLE market_event ADD COLUMN staff_placed INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE player_prefs ADD COLUMN cinematic_skip INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE player_prefs ADD COLUMN low_effects INTEGER NOT NULL DEFAULT 0",
                // one row per market: the primary key makes a second first-finder reward impossible
                "CREATE TABLE finder_claims (event_id TEXT PRIMARY KEY, uuid TEXT NOT NULL, tier TEXT NOT NULL, money INTEGER NOT NULL,"
                        + " items INTEGER NOT NULL, commands INTEGER NOT NULL, created_at INTEGER NOT NULL)",
                "CREATE INDEX idx_finder_claims_uuid ON finder_claims (uuid, created_at)",
                "CREATE TABLE reward_items (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, tier TEXT NOT NULL, item BLOB NOT NULL,"
                        + " position INTEGER NOT NULL, created_at INTEGER NOT NULL)",
                "CREATE TABLE auction_items (id INTEGER PRIMARY KEY AUTOINCREMENT, item BLOB NOT NULL, rarity TEXT NOT NULL,"
                        + " start_price INTEGER NOT NULL, increment INTEGER NOT NULL, enabled INTEGER NOT NULL, repeatable INTEGER NOT NULL,"
                        + " position INTEGER NOT NULL, sold_count INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)",
                "CREATE TABLE auctions (id TEXT PRIMARY KEY, session_id TEXT NOT NULL, lot INTEGER NOT NULL, item_id INTEGER NOT NULL,"
                        + " item BLOB NOT NULL, rarity TEXT NOT NULL, state TEXT NOT NULL, start_price INTEGER NOT NULL, increment INTEGER NOT NULL,"
                        + " opens_at INTEGER, ends_at INTEGER, max_end INTEGER, extensions INTEGER NOT NULL DEFAULT 0,"
                        + " high_bid INTEGER NOT NULL DEFAULT 0, high_bidder TEXT, high_name TEXT, bids INTEGER NOT NULL DEFAULT 0,"
                        + " created_at INTEGER NOT NULL, settled_at INTEGER, result TEXT)",
                "CREATE INDEX idx_auctions_state ON auctions (state)",
                "CREATE TABLE auction_bids (id INTEGER PRIMARY KEY AUTOINCREMENT, auction_id TEXT NOT NULL, uuid TEXT NOT NULL, name TEXT,"
                        + " amount INTEGER NOT NULL CHECK (amount > 0), status TEXT NOT NULL, created_at INTEGER NOT NULL, closed_at INTEGER)",
                "CREATE INDEX idx_auction_bids ON auction_bids (auction_id, status)",
                "CREATE INDEX idx_auction_bids_uuid ON auction_bids (uuid, status)",
                // at most one bid per auction holds money in escrow: two winners cannot exist, even after a bug
                "CREATE UNIQUE INDEX idx_auction_escrow ON auction_bids (auction_id) WHERE status = 'HELD'",
                "CREATE TABLE auction_participants (uuid TEXT PRIMARY KEY, session_id TEXT NOT NULL, world TEXT NOT NULL, x REAL NOT NULL,"
                        + " y REAL NOT NULL, z REAL NOT NULL, yaw REAL NOT NULL, pitch REAL NOT NULL, gamemode TEXT NOT NULL,"
                        + " camera_gamemode TEXT, in_cinematic INTEGER NOT NULL DEFAULT 0, joined_at INTEGER NOT NULL)"
            },
            // 4 (1.0.8): player-to-player Dirty Money transfers. One row per attempt; the id is shared by both
            // history entries (transactions.ref). notified_at is set once the recipient has been told.
            new String[] {
                "ALTER TABLE transactions ADD COLUMN ref TEXT",
                "CREATE INDEX idx_transactions_ref ON transactions (ref)",
                "CREATE TABLE money_transfers (id TEXT PRIMARY KEY, sender TEXT NOT NULL, recipient TEXT NOT NULL,"
                        + " sender_name TEXT, recipient_name TEXT, amount INTEGER NOT NULL CHECK (amount > 0), status TEXT NOT NULL,"
                        + " day TEXT NOT NULL, created_at INTEGER NOT NULL, notified_at INTEGER, CHECK (sender <> recipient))",
                "CREATE INDEX idx_transfers_sender_day ON money_transfers (sender, day, status)",
                "CREATE INDEX idx_transfers_pending ON money_transfers (recipient, notified_at)"
            },
            // 1.0.11: the item manager. Drafts are kept apart from the catalogues until staff confirm them (a closed
            // menu or a restart loses nothing and nothing in a draft is ever on sale); rarities staff chose are
            // remembered per exact item; auction items get a selection weight for the weighted random mode.
            {
                "ALTER TABLE auction_items ADD COLUMN weight INTEGER NOT NULL DEFAULT 10",
                "CREATE TABLE item_drafts (owner TEXT NOT NULL, catalogue TEXT NOT NULL, entry INTEGER NOT NULL, item BLOB NOT NULL,"
                        + " ref_id INTEGER NOT NULL DEFAULT 0, suggested TEXT, rarity TEXT, manual INTEGER NOT NULL DEFAULT 0, reason TEXT,"
                        + " review INTEGER NOT NULL DEFAULT 0, price INTEGER NOT NULL DEFAULT -1, increment INTEGER NOT NULL DEFAULT -1,"
                        + " stock INTEGER NOT NULL DEFAULT 1, player_limit INTEGER NOT NULL DEFAULT -1, enabled INTEGER NOT NULL DEFAULT 1,"
                        + " repeatable INTEGER NOT NULL DEFAULT 0, weight INTEGER NOT NULL DEFAULT 10, keep_duplicate INTEGER NOT NULL DEFAULT 0,"
                        + " created_at INTEGER NOT NULL, PRIMARY KEY (owner, catalogue, entry))",
                "CREATE TABLE item_draft_state (owner TEXT NOT NULL, catalogue TEXT NOT NULL, mode TEXT NOT NULL, step TEXT NOT NULL,"
                        + " updated_at INTEGER NOT NULL, PRIMARY KEY (owner, catalogue))",
                "CREATE TABLE rarity_memory (fingerprint TEXT PRIMARY KEY, rarity TEXT NOT NULL, material TEXT, updated_at INTEGER NOT NULL)"
            }};

    static int latest() {
        return VERSIONS.length;
    }

    static void migrate(Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS schema_version (version INTEGER NOT NULL, applied_at INTEGER NOT NULL)");
        }
        c.commit();
        int current = 0;
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT MAX(version) FROM schema_version")) {
            if (rs.next()) {
                current = rs.getInt(1);
            }
        }
        if (current > VERSIONS.length) {
            throw new SQLException("Database schema " + current + " is newer than this plugin supports (" + VERSIONS.length
                    + "). Use a newer plugin version; the database was not changed.");
        }
        for (int v = current; v < VERSIONS.length; v++) {
            try (Statement st = c.createStatement()) {
                for (String sql : VERSIONS[v]) {
                    st.execute(sql);
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO schema_version (version, applied_at) VALUES (?, ?)")) {
                    ps.setInt(1, v + 1);
                    ps.setLong(2, System.currentTimeMillis());
                    ps.executeUpdate();
                }
                c.commit();
            } catch (SQLException e) {
                c.rollback();
                throw new SQLException("Schema migration " + (v + 1) + " failed: " + e.getMessage(), e);
            }
        }
    }
}
