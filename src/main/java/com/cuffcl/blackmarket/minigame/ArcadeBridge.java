package com.cuffcl.blackmarket.minigame;

import com.cuffcl.blackmarket.minigame.MinigameRewardService.Kind;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

/**
 * Connects to Arcade through its public event API ({@code com.cuffcl.arcade.api.event}):
 * <ul>
 *   <li>{@code ArcadeMatchEndEvent}: pays participation, victory and placement rewards for completed,
 *       real (non-test) matches, keyed by the match id;</li>
 *   <li>{@code ArcadeRewardActionEvent}: lets staff add Dirty Money as a Reward Studio custom action
 *       ({@code dirtymoney}, parameter {@code amount}).</li>
 * </ul>
 * The Arcade plugin is not modified and is not needed at compile time: its event classes are looked up
 * by name when it is installed, and nothing happens when it is not.
 */
public final class ArcadeBridge implements Listener {
    private static final String MATCH_END = "com.cuffcl.arcade.api.event.ArcadeMatchEndEvent";
    private static final String REWARD_ACTION = "com.cuffcl.arcade.api.event.ArcadeRewardActionEvent";

    private final Plugin plugin;
    private final MinigameRewardService rewards;
    private final Supplier<ConfigurationSection> config;
    private String status = "not installed";
    private boolean hooked;
    private long matches;

    public ArcadeBridge(Plugin plugin, MinigameRewardService rewards, Supplier<ConfigurationSection> config) {
        this.plugin = plugin;
        this.rewards = rewards;
        this.config = config;
    }

    public boolean hooked() {
        return hooked;
    }

    public String status() {
        return status;
    }

    public long matches() {
        return matches;
    }

    /** Registers the listeners when Arcade is present. */
    public boolean hook() {
        Plugin arcade = Bukkit.getPluginManager().getPlugin("Arcade");
        if (arcade == null || !arcade.isEnabled()) {
            status = "not installed";
            return false;
        }
        try {
            ClassLoader loader = arcade.getClass().getClassLoader();
            Class<? extends Event> matchEnd = Class.forName(MATCH_END, true, loader).asSubclass(Event.class);
            Class<? extends Event> action = Class.forName(REWARD_ACTION, true, loader).asSubclass(Event.class);
            Bukkit.getPluginManager().registerEvent(matchEnd, this, EventPriority.MONITOR, (l, event) -> {
                if (matchEnd.isInstance(event)) {
                    safely(() -> onMatchEnd(event));
                }
            }, plugin, true);
            Bukkit.getPluginManager().registerEvent(action, this, EventPriority.NORMAL, (l, event) -> {
                if (action.isInstance(event)) {
                    safely(() -> onRewardAction(event));
                }
            }, plugin, true);
            hooked = true;
            status = "hooked (Arcade " + arcade.getPluginMeta().getVersion() + ", event API)";
            return true;
        } catch (ReflectiveOperationException | LinkageError e) {
            status = "installed, but its event API was not found: " + e;
            plugin.getLogger().warning("Arcade is installed but its event API could not be used: " + e);
            return false;
        }
    }

    private interface Body {
        void run() throws Exception;
    }

    private void safely(Body body) {
        try {
            body.run();
        } catch (Exception | LinkageError e) {
            plugin.getLogger().log(Level.WARNING, "Arcade event could not be processed", e);
        }
    }

    private static Object call(Object target, String method) throws ReflectiveOperationException {
        Method m = target.getClass().getMethod(method);
        m.setAccessible(true);
        return m.invoke(target);
    }

    @SuppressWarnings("unchecked")
    private void onMatchEnd(Event event) throws ReflectiveOperationException {
        ConfigurationSection c = config.get();
        if (c == null || !c.getBoolean("arcade.enabled", true)) {
            return;
        }
        if (!"COMPLETED".equals(String.valueOf(call(event, "outcome")))) {
            return;
        }
        Object session = call(event, "session");
        if (Boolean.TRUE.equals(call(session, "isTestSession"))) {
            return;
        }
        String matchId = String.valueOf(call(session, "id"));
        String game = String.valueOf(call(session, "gameId"));
        Collection<UUID> participants = (Collection<UUID>) call(session, "participants");
        List<UUID> ranking = (List<UUID>) call(event, "ranking");
        long elapsed = ((Number) call(session, "elapsedSeconds")).longValue();
        if (participants.size() < c.getInt("arcade.min-players", 2) || elapsed < c.getInt("arcade.min-match-seconds", 20)) {
            // too small or too short to be a real match: no rewards, so it cannot be farmed
            return;
        }
        matches++;
        for (UUID player : participants) {
            rewards.reward(player, "arcade", matchId, game, Kind.PARTICIPATION, 0);
        }
        for (int i = 0; i < ranking.size(); i++) {
            UUID player = ranking.get(i);
            if (i == 0) {
                rewards.reward(player, "arcade", matchId, game, Kind.VICTORY, 1);
            } else if (rewards.amount(game, Kind.PLACEMENT, i + 1) > 0) {
                rewards.reward(player, "arcade", matchId, game, Kind.PLACEMENT, i + 1);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private void onRewardAction(Event event) throws ReflectiveOperationException {
        ConfigurationSection c = config.get();
        if (c == null || !c.getBoolean("arcade.enabled", true)) {
            return;
        }
        String action = String.valueOf(call(event, "action"));
        if (!action.equalsIgnoreCase(c.getString("arcade.reward-action-id", "dirtymoney"))) {
            return;
        }
        Map<String, String> params = (Map<String, String>) call(event, "params");
        long amount;
        try {
            amount = Long.parseLong(params.getOrDefault("amount", "0").trim());
        } catch (NumberFormatException e) {
            amount = 0;
        }
        if (amount <= 0 || amount > 1_000_000) {
            plugin.getLogger().warning("Reward Studio action '" + action + "' needs a parameter amount=1..1000000");
            return;
        }
        if (Boolean.TRUE.equals(call(event, "isTest"))) {
            // the Test button: acknowledge, pay nothing
            call(event, "handled");
            return;
        }
        UUID player = (UUID) call(event, "playerId");
        String matchId = String.valueOf(call(event, "matchId"));
        String game = String.valueOf(call(event, "gameId"));
        int place = ((Number) call(event, "placement")).intValue();
        // all parameters are part of the key: two different rewards of one match (give them a different
        // id= parameter when the amount is the same) are both paid, a repeated event is not
        String fingerprint = Integer.toHexString(new TreeMap<>(params).toString().hashCode());
        rewards.rewardOnce(player, "arcade-action:" + matchId + ":" + player + ":" + place + ":" + fingerprint, amount,
                game + " reward studio " + matchId);
        // the Arcade keeps its own exactly-once ledger; ours makes a repeated event harmless as well
        call(event, "handled");
    }
}
