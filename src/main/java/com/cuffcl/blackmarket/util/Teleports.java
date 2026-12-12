package com.cuffcl.blackmarket.util;

import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * Moving players: Paper's asynchronous teleport (chunks load off the main thread). Tests replace it
 * with a synchronous teleport, because the mock server does not implement the asynchronous one.
 */
public final class Teleports {
    private static final BiFunction<Player, Location, CompletableFuture<Boolean>> PAPER = Player::teleportAsync;
    private static volatile BiFunction<Player, Location, CompletableFuture<Boolean>> mover = PAPER;

    private Teleports() {
    }

    public static CompletableFuture<Boolean> to(Player player, Location target) {
        return mover.apply(player, target);
    }

    /** For tests only. */
    public static void use(BiFunction<Player, Location, CompletableFuture<Boolean>> replacement) {
        mover = replacement == null ? PAPER : replacement;
    }
}
