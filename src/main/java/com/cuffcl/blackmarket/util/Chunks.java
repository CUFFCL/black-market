package com.cuffcl.blackmarket.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

/**
 * Loading a chunk without blocking: Paper's asynchronous chunk load. Tests replace it with a direct load,
 * the same way {@link Teleports} is replaced.
 */
public final class Chunks {
    public interface Loader {
        CompletableFuture<Chunk> load(World world, int x, int z);
    }

    private static final Loader PAPER = (w, x, z) -> w.getChunkAtAsync(x, z, false);
    private static volatile Loader loader = PAPER;

    private Chunks() {
    }

    /** The key {@link #hold} and {@link #release} use: chunk x in the high 32 bits, chunk z in the low. */
    public static long key(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) ^ (chunkZ & 0xffffffffL);
    }

    /** The key of the chunk that holds this block. */
    public static long keyOfBlock(int blockX, int blockZ) {
        return key(blockX >> 4, blockZ >> 4);
    }

    /** The key of the chunk that holds this position. */
    public static long keyOfBlock(double x, double z) {
        return keyOfBlock((int) Math.floor(x), (int) Math.floor(z));
    }

    public static CompletableFuture<Chunk> load(World world, int x, int z) {
        return loader.load(world, x, z);
    }

    /**
     * Loads these chunks (keys: x in the high 32 bits, z in the low) and keeps them loaded with a plugin
     * ticket until {@link #release} is called, so a check that runs later on the main thread still finds them
     * in a world nobody is in. Call on the main thread. Completes when all are loaded (or could not be).
     */
    public static CompletableFuture<Void> hold(Plugin plugin, World world, Collection<Long> keys) {
        List<CompletableFuture<?>> loads = new ArrayList<>();
        for (long key : keys) {
            int x = (int) (key >> 32);
            int z = (int) key;
            try {
                world.addPluginChunkTicket(x, z, plugin);
            } catch (RuntimeException | AbstractMethodError e) {
                // a server without tickets: the load below still works while the check runs soon after
            }
            if (!world.isChunkLoaded(x, z)) {
                loads.add(load(world, x, z).exceptionally(t -> null));
            }
        }
        return CompletableFuture.allOf(loads.toArray(new CompletableFuture[0]));
    }

    /** Removes the tickets of {@link #hold}. */
    public static void release(Plugin plugin, World world, Collection<Long> keys) {
        for (long key : keys) {
            try {
                world.removePluginChunkTicket((int) (key >> 32), (int) key, plugin);
            } catch (RuntimeException | AbstractMethodError e) {
                // nothing was held
            }
        }
    }

    /** For tests only. */
    public static void use(Loader replacement) {
        loader = replacement == null ? PAPER : replacement;
    }
}
