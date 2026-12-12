package com.cuffcl.blackmarket.api;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Public API for other plugins. Get it with
 * {@code Bukkit.getServicesManager().load(BlackMarketApi.class)}.
 *
 * <p>Call it from the server thread. Futures complete on the server thread. Events are in
 * {@code com.cuffcl.blackmarket.api.event}. Skripts can use the same functions through the console
 * commands {@code bmreward}, {@code bmquest}, {@code bmannounce} and {@code dirtymoney admin}, and
 * through the PlaceholderAPI placeholders.
 */
public interface BlackMarketApi {

    /** True while the merchant is in the world and the shop is open. */
    boolean isMarketActive();

    /** INACTIVE, SCHEDULING, SPAWNING, ACTIVE, CLOSING, CLEANUP or RECOVERY. */
    String state();

    /** Seconds until the running market closes, or 0. */
    long secondsRemaining();

    /** Seconds until the next automatic market, or -1 when none is scheduled. */
    long secondsUntilNextSpawn();

    /** Radius of the public search zone in blocks, or 0 when no market is active. */
    double searchRadius();

    /** Balance of an online player from memory (0 while it is still loading). */
    long cachedBalance(UUID player);

    /** Balance from the database; works for offline players. */
    CompletableFuture<Long> balance(UUID player);

    /** Adds Dirty Money. Does not count towards daily limits. Completes with false when it was refused. */
    CompletableFuture<Boolean> give(UUID player, long amount, String reason);

    /** Removes Dirty Money. Completes with false when the balance is too low. */
    CompletableFuture<Boolean> take(UUID player, long amount, String reason);

    /**
     * Rewards a minigame result once. The same (source, matchId, player, kind) never pays twice.
     *
     * @param source    short name of the reporting system, letters, digits, _ or -
     * @param matchId   unique id of the match
     * @param kind      PARTICIPATION, VICTORY or PLACEMENT
     * @param placement final place for PLACEMENT (2 or higher), otherwise ignored
     * @return REWARDED, DUPLICATE, DISABLED, INVALID, CAPPED, COOLDOWN, NO_REWARD or ERROR
     */
    CompletableFuture<String> rewardMinigame(UUID player, String source, String matchId, String game, String kind, int placement);

    /** Adds progress to a quest of type CUSTOM for an online player. False when the quest is not active. */
    boolean questProgress(UUID player, String questId, int amount);

    /**
     * Sends a line through the Black Market announcement queue (spacing, duplicate suppression, player
     * mute). Optional: nothing forces other plugins to use it.
     *
     * @param key         identifies the line for duplicate suppression
     * @param miniMessage the text in MiniMessage format
     * @param priority    LOW, NORMAL, HIGH or CRITICAL
     */
    boolean announce(String key, String miniMessage, String priority);
}
