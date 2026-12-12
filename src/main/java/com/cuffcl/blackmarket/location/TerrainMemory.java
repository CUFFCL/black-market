package com.cuffcl.blackmarket.location;

import com.cuffcl.blackmarket.location.RegionIndex.Region;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * What earlier candidates taught about a world.
 *
 * <p>A region file's table only says that a chunk is stored, not whether it is a finished chunk with
 * terrain: around every generated chunk the server also stores a ring of unfinished ones, and a world
 * whose generator creates nothing stores finished chunks that are empty. So the search remembers
 * <ul>
 *   <li>region files that held real ground, and region files that repeatedly held nothing usable
 *       (skipped for a few hours);</li>
 *   <li>single chunks that were finished, and single chunks that were not;</li>
 *   <li>how often random picks have been wasted lately.</li>
 * </ul>
 * The last number decides how much the search leans on what it knows: on a healthy, pre-built map
 * random picks succeed, the number stays near zero and places stay evenly spread over the whole map;
 * only where random picks keep failing does the search return to the neighbourhood of known terrain.
 * Everything is bounded and kept in memory only.
 */
public final class TerrainMemory {
    public static final long POOR_MILLIS = 3 * 60 * 60_000L;
    public static final int STRIKES = 3;
    private static final int MAX_GOOD = 4096;
    private static final int MAX_POOR = 16_384;
    private static final int MAX_FINISHED = 4096;
    private static final int MAX_UNFINISHED = 32_768;

    private final List<Region> goodList = new ArrayList<>();
    private final Set<Region> good = new HashSet<>();
    private final Map<Region, Integer> strikes = new HashMap<>();
    private final Map<Region, Long> poor = new LinkedHashMap<>(256, 0.75f, false) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<Region, Long> eldest) {
            return size() > MAX_POOR;
        }
    };
    private final List<Long> finishedList = new ArrayList<>();
    private final Set<Long> finished = new HashSet<>();
    private final LinkedHashSet<Long> unfinished = new LinkedHashSet<>();
    private double waste;

    public static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    public static int chunkX(long key) {
        return (int) (key >> 32);
    }

    public static int chunkZ(long key) {
        return (int) key;
    }

    // ---------------------------------------------------------------- regions

    /** Real ground was found in this region. */
    public void good(Region region) {
        poor.remove(region);
        strikes.remove(region);
        if (good.add(region)) {
            goodList.add(region);
            if (goodList.size() > MAX_GOOD) {
                good.remove(goodList.remove(0));
            }
        }
    }

    /** A candidate from this region was empty or unfinished. After a few in a row the region is skipped. */
    public void strike(Region region, long now) {
        if (good.contains(region)) {
            return;
        }
        int count = strikes.merge(region, 1, Integer::sum);
        if (count >= STRIKES) {
            strikes.remove(region);
            poor.put(region, now + POOR_MILLIS);
        }
        if (strikes.size() > MAX_POOR) {
            strikes.clear();
        }
    }

    /** The region stores nothing inside the search area. A region already known as good stays good. */
    public void poor(Region region, long now) {
        if (!good.contains(region)) {
            poor.put(region, now + POOR_MILLIS);
        }
    }

    public boolean isPoor(Region region, long now) {
        Long until = poor.get(region);
        if (until == null) {
            return false;
        }
        if (until <= now) {
            poor.remove(region);
            return false;
        }
        return true;
    }

    public boolean isGood(Region region) {
        return good.contains(region);
    }

    public Region randomGood(Random random) {
        return goodList.isEmpty() ? null : goodList.get(random.nextInt(goodList.size()));
    }

    public int goodCount() {
        return goodList.size();
    }

    public int poorCount() {
        return poor.size();
    }

    // ---------------------------------------------------------------- chunks

    /** The chunk loaded as a finished chunk. */
    public void finished(int cx, int cz) {
        long key = chunkKey(cx, cz);
        unfinished.remove(key);
        if (finished.add(key)) {
            finishedList.add(key);
            if (finishedList.size() > MAX_FINISHED) {
                finished.remove(finishedList.remove(0));
            }
        }
    }

    /** The chunk is stored but could not be loaded as a finished chunk. */
    public void unfinished(int cx, int cz) {
        long key = chunkKey(cx, cz);
        if (finished.contains(key)) {
            return;
        }
        unfinished.add(key);
        if (unfinished.size() > MAX_UNFINISHED) {
            var it = unfinished.iterator();
            it.next();
            it.remove();
        }
    }

    public boolean isUnfinished(int cx, int cz) {
        return unfinished.contains(chunkKey(cx, cz));
    }

    /** A chunk known to be finished, as a {@link #chunkKey}; null when none is known. */
    public Long randomFinished(Random random) {
        return finishedList.isEmpty() ? null : finishedList.get(random.nextInt(finishedList.size()));
    }

    public int finishedCount() {
        return finishedList.size();
    }

    public int unfinishedCount() {
        return unfinished.size();
    }

    // ---------------------------------------------------------------- how well random picks are doing

    /** A pick found real ground. */
    public void hit() {
        waste *= 0.9;
    }

    /** A pick was wasted on an empty, unfinished or known-empty place. */
    public void miss() {
        waste = waste * 0.9 + 0.1;
    }

    /** Between 0 (random picks succeed) and 1 (random picks keep failing). */
    public double waste() {
        return waste;
    }

    public void clear() {
        goodList.clear();
        good.clear();
        strikes.clear();
        poor.clear();
        finishedList.clear();
        finished.clear();
        unfinished.clear();
        waste = 0;
    }
}
