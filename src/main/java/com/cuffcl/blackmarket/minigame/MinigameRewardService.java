package com.cuffcl.blackmarket.minigame;

import com.cuffcl.blackmarket.economy.DirtyMoneyService;
import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.storage.Database;
import com.cuffcl.blackmarket.util.TimeSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Dirty Money for minigames.
 *
 * <p>Every reward names the match it belongs to. The key (source, match id, player, kind) is written
 * to a ledger in the same transaction as the payment, so one match can pay a player once per kind and
 * never again, no matter how often it is reported or whether the server restarts in between. Rewards
 * count towards a daily minigame limit and the global daily limit.
 */
public final class MinigameRewardService {

    public enum Kind { PARTICIPATION, VICTORY, PLACEMENT }

    public enum Status { REWARDED, DUPLICATE, DISABLED, INVALID, CAPPED, COOLDOWN, NO_REWARD, ERROR }

    public record Outcome(Status status, long amount, long balance) {
        static Outcome of(Status status) {
            return new Outcome(status, 0, 0);
        }
    }

    /** Called on the main thread after a reward was paid. */
    public interface Listener {
        void rewarded(UUID player, String game, Kind kind, int placement, long amount);
    }

    private static final Pattern EVENT_ID = Pattern.compile("[A-Za-z0-9_.:-]{1,64}");
    private static final Pattern GAME_ID = Pattern.compile("[A-Za-z0-9_-]{1,32}");

    private final Logger log;
    private final Database database;
    private final Executor main;
    private final TimeSource time;
    private final DirtyMoneyService money;
    private ConfigurationSection config;
    private Listener listener = (p, g, k, pl, a) -> { };
    private long rewarded;
    private long duplicates;

    public MinigameRewardService(Logger log, Database database, Executor main, TimeSource time, DirtyMoneyService money) {
        this.log = log;
        this.database = database;
        this.main = main;
        this.time = time;
        this.money = money;
    }

    /** {@code config} is the {@code minigames} section of rewards.yml. */
    public void configure(ConfigurationSection config) {
        this.config = config;
    }

    public void listener(Listener listener) {
        this.listener = listener;
    }

    public boolean enabled() {
        return config != null && config.getBoolean("enabled", true);
    }

    public long rewardedCount() {
        return rewarded;
    }

    public long duplicateCount() {
        return duplicates;
    }

    /** Configured amount for this game and result; a game-specific value wins over the default. */
    public long amount(String game, Kind kind, int placement) {
        if (config == null) {
            return 0;
        }
        String key = switch (kind) {
            case PARTICIPATION -> "participation";
            case VICTORY -> "victory";
            case PLACEMENT -> "placements." + placement;
        };
        String gamePath = "games." + game.toLowerCase(Locale.ROOT) + "." + key;
        if (config.contains(gamePath)) {
            return Math.max(0, config.getLong(gamePath));
        }
        return Math.max(0, config.getLong("default." + key, 0));
    }

    /**
     * Pays the reward for one result of one match.
     *
     * @param source  who reports it, for example {@code arcade} or {@code skript}; part of the ledger key
     * @param eventId unique id of the match
     */
    public CompletableFuture<Outcome> reward(UUID player, String source, String eventId, String game, Kind kind, int placement) {
        if (!enabled()) {
            return CompletableFuture.completedFuture(Outcome.of(Status.DISABLED));
        }
        if (player == null || source == null || eventId == null || game == null || !EVENT_ID.matcher(eventId).matches()
                || !GAME_ID.matcher(game).matches() || !GAME_ID.matcher(source).matches()
                || (kind == Kind.PLACEMENT && (placement < 2 || placement > 100))) {
            return CompletableFuture.completedFuture(Outcome.of(Status.INVALID));
        }
        long amount = amount(game, kind, placement);
        if (amount <= 0) {
            return CompletableFuture.completedFuture(Outcome.of(Status.NO_REWARD));
        }
        long now = time.now();
        long max = money.maxBalance();
        long totalCap = money.dailyCap();
        long sourceCap = Math.max(0, config.getLong("daily-cap", 200));
        long cooldown = Math.max(0, config.getLong("cooldown-seconds", 0)) * 1000L;
        String day = time.dayKey();
        String key = "mg:" + source + ":" + eventId + ":" + player + ":" + kind;
        String ledgerSource = "minigame:" + kind;
        String detail = game + " " + kind.name().toLowerCase(Locale.ROOT) + (kind == Kind.PLACEMENT ? " #" + placement : "") + " " + eventId;
        CompletableFuture<Outcome> out = new CompletableFuture<>();
        database.submit(c -> {
            if (exists(c, key)) {
                return new Object[] {Status.DUPLICATE, null};
            }
            if (cooldown > 0 && now - lastReward(c, player, ledgerSource) < cooldown) {
                return new Object[] {Status.COOLDOWN, null};
            }
            EconomyStore.Result result = EconomyStore.earn(c, player, amount, TxType.MINIGAME, "minigame", detail, now, max, day,
                    totalCap, sourceCap);
            // the match is closed for this player and kind even when a limit left nothing to pay
            record(c, key, player, ledgerSource, result.ok() ? result.applied() : 0, now);
            return new Object[] {result.ok() ? Status.REWARDED : Status.CAPPED, result};
        }).whenComplete((value, error) -> main.execute(() -> {
            if (error != null) {
                log.log(Level.SEVERE, "Minigame reward failed for " + player + " / " + eventId + "; nothing was paid", error);
                out.complete(Outcome.of(Status.ERROR));
                return;
            }
            Status status = (Status) value[0];
            EconomyStore.Result result = (EconomyStore.Result) value[1];
            if (status == Status.DUPLICATE) {
                duplicates++;
            }
            if (status == Status.REWARDED) {
                rewarded++;
                money.applied(player, result, TxType.MINIGAME, "minigame");
                try {
                    listener.rewarded(player, game, kind, placement, result.applied());
                } catch (RuntimeException e) {
                    log.log(Level.WARNING, "Minigame reward listener failed", e);
                }
                out.complete(new Outcome(status, result.applied(), result.balance()));
            } else {
                if (status == Status.CAPPED) {
                    // a real, first-time result that a daily limit left unpaid still counts for quests
                    try {
                        listener.rewarded(player, game, kind, placement, 0);
                    } catch (RuntimeException e) {
                        log.log(Level.WARNING, "Minigame reward listener failed", e);
                    }
                }
                out.complete(Outcome.of(status));
            }
        }));
        return out;
    }

    /**
     * Pays a fixed amount once for a key chosen by the caller (used for Reward Studio actions and the
     * API). The same key never pays twice.
     */
    public CompletableFuture<Outcome> rewardOnce(UUID player, String key, long amount, String detail) {
        if (player == null || key == null || key.length() > 160 || amount <= 0 || amount > 1_000_000) {
            return CompletableFuture.completedFuture(Outcome.of(Status.INVALID));
        }
        long now = time.now();
        long max = money.maxBalance();
        long totalCap = money.dailyCap();
        long sourceCap = config == null ? 0 : Math.max(0, config.getLong("daily-cap", 200));
        String day = time.dayKey();
        CompletableFuture<Outcome> out = new CompletableFuture<>();
        database.submit(c -> {
            if (exists(c, key)) {
                return new Object[] {Status.DUPLICATE, null};
            }
            EconomyStore.Result result = EconomyStore.earn(c, player, amount, TxType.MINIGAME, "minigame", detail, now, max, day,
                    totalCap, sourceCap);
            record(c, key, player, "minigame:ACTION", result.ok() ? result.applied() : 0, now);
            return new Object[] {result.ok() ? Status.REWARDED : Status.CAPPED, result};
        }).whenComplete((value, error) -> main.execute(() -> {
            if (error != null) {
                log.log(Level.SEVERE, "Reward failed for " + player + " / " + key, error);
                out.complete(Outcome.of(Status.ERROR));
                return;
            }
            Status status = (Status) value[0];
            EconomyStore.Result result = (EconomyStore.Result) value[1];
            if (status == Status.REWARDED) {
                rewarded++;
                money.applied(player, result, TxType.MINIGAME, "minigame");
                out.complete(new Outcome(status, result.applied(), result.balance()));
            } else {
                if (status == Status.DUPLICATE) {
                    duplicates++;
                }
                out.complete(Outcome.of(status));
            }
        }));
        return out;
    }

    private static boolean exists(Connection c, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM reward_ledger WHERE reward_key = ?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static long lastReward(Connection c, UUID player, String source) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COALESCE(MAX(created_at), 0) FROM reward_ledger"
                + " WHERE uuid = ? AND source = ? AND amount > 0")) {
            ps.setString(1, player.toString());
            ps.setString(2, source);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        }
    }

    private static void record(Connection c, String key, UUID player, String source, long amount, long now) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO reward_ledger (reward_key, uuid, source, amount, created_at)"
                + " VALUES (?, ?, ?, ?, ?)")) {
            ps.setString(1, key);
            ps.setString(2, player.toString());
            ps.setString(3, source);
            ps.setLong(4, amount);
            ps.setLong(5, now);
            ps.executeUpdate();
        }
    }
}
