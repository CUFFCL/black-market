package com.cuffcl.blackmarket.market;

import com.cuffcl.blackmarket.zone.ZonePlan;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Market event SQL. Stored states: ACTIVE, CLOSING, ENDED. */
public final class EventStore {
    public static final String ACTIVE = "ACTIVE";
    public static final String CLOSING = "CLOSING";
    public static final String ENDED = "ENDED";

    private EventStore() {
    }

    public record Stored(MarketEvent event, String state) {
    }

    public static void insert(Connection c, MarketEvent e) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO market_event (id, state, world, x, y, z, started_at, ends_at,"
                + " phase, zones, rotation, rotation_name, clues, tier, staff_placed) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
            ps.setString(1, e.id());
            ps.setString(2, ACTIVE);
            ps.setString(3, e.world());
            ps.setInt(4, e.x());
            ps.setInt(5, e.y());
            ps.setInt(6, e.z());
            ps.setLong(7, e.startedAt());
            ps.setLong(8, e.endsAt());
            ps.setInt(9, e.phase());
            ps.setString(10, e.plan().serialize());
            ps.setString(11, ids(e.rotation()));
            ps.setString(12, e.rotationName());
            ps.setString(13, String.join("\n", e.clues()));
            ps.setString(14, e.tier());
            ps.setInt(15, e.staffPlaced() ? 1 : 0);
            ps.executeUpdate();
        }
    }

    /** Where a market was, for the history and the recent-market rule. */
    public record History(String id, String world, int x, int y, int z, long startedAt, Long endedAt, String endReason, String biome,
                          String weight, List<String> clues, String tier) {
        /** The biome: stored since 1.0.2; for older markets from the BIOME clue if there was one. */
        public String biomeOrClue() {
            if (biome != null) {
                return biome;
            }
            for (String clue : clues) {
                if (clue.startsWith("BIOME=")) {
                    return clue.substring(6) + " (from the hint)";
                }
            }
            return null;
        }
    }

    /** Stores the biome and weight of the chosen place (1.0.2 and later). */
    public static void annotate(Connection c, String id, String biome, String weight) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE market_event SET biome = ?, spawn_weight = ? WHERE id = ?")) {
            ps.setString(1, biome);
            ps.setString(2, weight);
            ps.setString(3, id);
            ps.executeUpdate();
        }
    }

    /** The last markets, newest first, whatever their state. */
    public static List<History> history(Connection c, int limit) throws SQLException {
        List<History> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, world, x, y, z, started_at, ended_at, end_reason, biome, spawn_weight, clues, tier"
                + " FROM market_event ORDER BY started_at DESC LIMIT ?")) {
            ps.setInt(1, limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long ended = rs.getLong(7);
                    Long endedAt = rs.wasNull() ? null : ended;
                    String clueText = rs.getString(11);
                    List<String> clues = clueText == null || clueText.isEmpty() ? List.of() : List.of(clueText.split("\n"));
                    list.add(new History(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4), rs.getInt(5), rs.getLong(6), endedAt,
                            rs.getString(8), rs.getString(9), rs.getString(10), clues, rs.getString(12) == null ? "normal" : rs.getString(12)));
                }
            }
        }
        return list;
    }

    public static void phase(Connection c, String id, int phase) throws SQLException {
        update(c, "UPDATE market_event SET phase = ? WHERE id = ?", phase, id);
    }

    public static void state(Connection c, String id, String state) throws SQLException {
        update(c, "UPDATE market_event SET state = ? WHERE id = ?", state, id);
    }

    public static void rotation(Connection c, String id, List<Integer> rotation) throws SQLException {
        update(c, "UPDATE market_event SET rotation = ? WHERE id = ?", ids(rotation), id);
    }

    public static void discovered(Connection c, String id, UUID player) throws SQLException {
        update(c, "UPDATE market_event SET discovered_by = ? WHERE id = ? AND discovered_by IS NULL", player.toString(), id);
    }

    public static void end(Connection c, String id, String reason, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE market_event SET state = ?, ended_at = ?, end_reason = ?"
                + " WHERE id = ? AND state <> ?")) {
            ps.setString(1, ENDED);
            ps.setLong(2, now);
            ps.setString(3, reason);
            ps.setString(4, id);
            ps.setString(5, ENDED);
            ps.executeUpdate();
        }
    }

    /** Events that were not finished, newest first. Normally zero or one. */
    public static List<Stored> open(Connection c) throws SQLException {
        List<Stored> list = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT id, state, world, x, y, z, started_at, ends_at, phase, zones,"
                + " rotation, rotation_name, clues, discovered_by, tier, staff_placed FROM market_event WHERE state <> ?"
                + " ORDER BY started_at DESC")) {
            ps.setString(1, ENDED);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    List<Integer> rotation = new ArrayList<>();
                    for (String part : rs.getString(11).split(",")) {
                        if (!part.isBlank()) {
                            rotation.add(Integer.parseInt(part.trim()));
                        }
                    }
                    String clueText = rs.getString(13);
                    List<String> clues = clueText == null || clueText.isEmpty() ? List.of() : List.of(clueText.split("\n"));
                    String discovered = rs.getString(14);
                    MarketEvent event = new MarketEvent(rs.getString(1), rs.getString(3), rs.getInt(4), rs.getInt(5), rs.getInt(6),
                            rs.getLong(7), rs.getLong(8), ZonePlan.parse(rs.getString(10)), rs.getInt(9), rotation, rs.getString(12),
                            clues, discovered == null ? null : UUID.fromString(discovered));
                    event.tier(rs.getString(15)).staffPlaced(rs.getInt(16) == 1);
                    list.add(new Stored(event, rs.getString(2)));
                }
            }
        }
        return list;
    }

    /** Number of finished events, and how many of them were found by a player. */
    public static int[] totals(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*), COUNT(discovered_by) FROM market_event WHERE state = ?")) {
            ps.setString(1, ENDED);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new int[] {rs.getInt(1), rs.getInt(2)} : new int[] {0, 0};
            }
        }
    }

    public static String kv(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT value FROM kv WHERE key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    public static void kv(Connection c, String key, String value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO kv (key, value) VALUES (?, ?)"
                + " ON CONFLICT(key) DO UPDATE SET value = excluded.value")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    private static String ids(List<Integer> ids) {
        StringBuilder sb = new StringBuilder();
        for (Integer id : ids) {
            if (sb.length() > 0) {
                sb.append(',');
            }
            sb.append(id);
        }
        return sb.toString();
    }

    private static void update(Connection c, String sql, Object a, Object b) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, a);
            ps.setObject(2, b);
            ps.executeUpdate();
        }
    }
}
