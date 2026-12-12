package com.cuffcl.blackmarket.quest;

import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Quest progress SQL. Progress never goes down and a reward can be claimed exactly once. */
public final class QuestStore {
    private QuestStore() {
    }

    public record Row(String questId, String period, int progress, boolean completed, boolean claimed) {
    }

    public enum ClaimStatus { OK, NOT_COMPLETED, ALREADY_CLAIMED, CAPPED, MAX_BALANCE }

    public record Claim(ClaimStatus status, EconomyStore.Result money) {
    }

    public static List<Row> load(Connection c, UUID uuid, String dayKey, String weekKey) throws SQLException {
        List<Row> rows = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT quest_id, period, progress, completed_at, claimed_at FROM quest_progress"
                + " WHERE uuid = ? AND period IN (?, ?)")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, dayKey);
            ps.setString(3, weekKey);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rs.getLong(4);
                    boolean completed = !rs.wasNull();
                    rs.getLong(5);
                    boolean claimed = !rs.wasNull();
                    rows.add(new Row(rs.getString(1), rs.getString(2), rs.getInt(3), completed, claimed));
                }
            }
        }
        return rows;
    }

    /** Saves progress. An earlier, higher value or an earlier completion is never overwritten. */
    public static void save(Connection c, UUID uuid, String questId, String period, int progress, boolean completed, long now)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO quest_progress (uuid, quest_id, period, progress, completed_at, updated_at)"
                + " VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT(uuid, quest_id, period) DO UPDATE SET"
                + " progress = MAX(quest_progress.progress, excluded.progress),"
                + " completed_at = COALESCE(quest_progress.completed_at, excluded.completed_at), updated_at = excluded.updated_at")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, questId);
            ps.setString(3, period);
            ps.setInt(4, progress);
            if (completed) {
                ps.setLong(5, now);
            } else {
                ps.setNull(5, Types.INTEGER);
            }
            ps.setLong(6, now);
            ps.executeUpdate();
        }
    }

    /**
     * Pays the reward of a completed quest and marks it claimed, in one transaction. A second call for
     * the same quest and period always returns ALREADY_CLAIMED.
     *
     * @param totalCap daily earning limit to respect, or 0 when quest rewards are exempt
     */
    public static Claim claim(Connection c, UUID uuid, String questId, String period, long reward, long now, long maxBalance,
                              String day, long totalCap) throws SQLException {
        boolean completed;
        boolean claimed;
        try (PreparedStatement ps = c.prepareStatement("SELECT completed_at, claimed_at FROM quest_progress"
                + " WHERE uuid = ? AND quest_id = ? AND period = ?")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, questId);
            ps.setString(3, period);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new Claim(ClaimStatus.NOT_COMPLETED, null);
                }
                rs.getLong(1);
                completed = !rs.wasNull();
                rs.getLong(2);
                claimed = !rs.wasNull();
            }
        }
        if (claimed) {
            return new Claim(ClaimStatus.ALREADY_CLAIMED, null);
        }
        if (!completed) {
            return new Claim(ClaimStatus.NOT_COMPLETED, null);
        }
        EconomyStore.Result money = null;
        if (reward > 0) {
            money = totalCap > 0
                    ? EconomyStore.earn(c, uuid, reward, TxType.QUEST, "quest", questId + " " + period, now, maxBalance, day, totalCap, 0)
                    : EconomyStore.deposit(c, uuid, reward, TxType.QUEST, "quest", questId + " " + period, null, now, maxBalance);
            if (money.status() == EconomyStore.Status.CAPPED) {
                return new Claim(ClaimStatus.CAPPED, money);
            }
            if (!money.ok()) {
                return new Claim(ClaimStatus.MAX_BALANCE, money);
            }
        }
        try (PreparedStatement ps = c.prepareStatement("UPDATE quest_progress SET claimed_at = ? WHERE uuid = ? AND quest_id = ?"
                + " AND period = ? AND claimed_at IS NULL")) {
            ps.setLong(1, now);
            ps.setString(2, uuid.toString());
            ps.setString(3, questId);
            ps.setString(4, period);
            if (ps.executeUpdate() != 1) {
                throw new SQLException("quest claim raced inside one transaction");
            }
        }
        return new Claim(ClaimStatus.OK, money);
    }

    /** Removes progress of periods that ended long ago. */
    public static int prune(Connection c, long before) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM quest_progress WHERE updated_at < ?")) {
            ps.setLong(1, before);
            return ps.executeUpdate();
        }
    }
}
