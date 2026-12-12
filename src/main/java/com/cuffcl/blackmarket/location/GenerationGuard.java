package com.cuffcl.blackmarket.location;

import java.util.HashMap;
import java.util.Map;

/**
 * Stops the search from generating chunks in a world whose generator produces nothing.
 *
 * <p>A pre-built map (an Earth map, for example) usually sits in a world whose generator is empty, so
 * that nothing grows around the map. Asking such a world for new chunks only creates empty chunks and
 * stray region files. After a few freshly generated candidates in a row turn out to be empty, new
 * chunks are no longer requested in that world for a while; existing terrain is used instead.
 */
public final class GenerationGuard {
    public static final int EMPTY_LIMIT = 3;
    public static final long BLOCK_MILLIS = 30 * 60_000L;

    private static final class State {
        int emptyInARow;
        long blockedUntil;
        long terrainSeen;
        long emptySeen;
    }

    private final Map<String, State> worlds = new HashMap<>();

    private State state(String world) {
        return worlds.computeIfAbsent(world, k -> new State());
    }

    public boolean blocked(String world, long now) {
        return state(world).blockedUntil > now;
    }

    /** A freshly generated candidate had real terrain. */
    public void terrain(String world) {
        State s = state(world);
        s.emptyInARow = 0;
        s.terrainSeen++;
    }

    /** A freshly generated candidate was empty. Returns true when this call switched generation off. */
    public boolean empty(String world, long now) {
        State s = state(world);
        s.emptySeen++;
        s.emptyInARow++;
        if (s.emptyInARow >= EMPTY_LIMIT && s.blockedUntil <= now) {
            s.blockedUntil = now + BLOCK_MILLIS;
            return true;
        }
        return false;
    }

    public String describe(String world, long now) {
        State s = state(world);
        if (s.blockedUntil > now) {
            return "new chunks are NOT requested for another " + (s.blockedUntil - now) / 60_000 + " min: the last " + s.emptyInARow
                    + " newly generated places were empty (this world's generator creates no terrain)";
        }
        return "newly generated places so far: " + s.terrainSeen + " with terrain, " + s.emptySeen + " empty";
    }

    public void reset() {
        worlds.clear();
    }
}
