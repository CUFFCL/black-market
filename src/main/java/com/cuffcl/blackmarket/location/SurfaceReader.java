package com.cuffcl.blackmarket.location;

import com.cuffcl.blackmarket.location.RawTerrain.Heightmap;
import com.cuffcl.blackmarket.location.TerrainValidator.BlockView;
import java.util.HashMap;
import java.util.Map;
import org.bukkit.Material;

/**
 * Finds the real surface of a column.
 *
 * <p>The stored heightmap is used when the blocks agree with it: the block it points at must be ground
 * and the block above it must not be. When they disagree (a heightmap that is zero, stale or missing,
 * as in maps written by external tools), the column is scanned from the top instead. The scan is
 * bounded: at most {@code scanBudget} columns per candidate, each at most the world's height.
 *
 * <p>A column without any ground reports a surface below the world's minimum Y. Callers treat that as
 * "no terrain here", never as a height.
 */
public final class SurfaceReader implements BlockView {
    private final RawTerrain raw;
    private final int scanBudget;
    private final Map<Long, Integer> surface = new HashMap<>();
    private final Map<Long, Integer> top = new HashMap<>();
    private int scans;
    private int corrected;
    private boolean exhausted;

    public SurfaceReader(RawTerrain raw, int scanBudget) {
        this.raw = raw;
        this.scanBudget = Math.max(1, scanBudget);
    }

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
    }

    /** Columns whose stored heightmap did not match the blocks. */
    public int corrected() {
        return corrected;
    }

    /** Columns that had to be scanned. */
    public int scans() {
        return scans;
    }

    /** True when more columns needed a scan than the budget allows; the candidate must then be refused. */
    public boolean exhausted() {
        return exhausted;
    }

    @Override
    public int minY() {
        return raw.minY();
    }

    @Override
    public int maxY() {
        return raw.maxY();
    }

    @Override
    public Material type(int x, int y, int z) {
        if (y < raw.minY() || y >= raw.maxY()) {
            return Material.AIR;
        }
        return raw.type(x, y, z);
    }

    @Override
    public String biome(int x, int y, int z) {
        return raw.biome(x, y, z);
    }

    /** Ground for the purpose of "where is the surface": blocks movement or holds a fluid, and is not foliage. */
    public static boolean isGround(Material m) {
        if (m == null || m.isAir()) {
            return false;
        }
        if (m.name().endsWith("_LEAVES")) {
            return false;
        }
        return m.isSolid() || m == Material.WATER || m == Material.LAVA || m == Material.BUBBLE_COLUMN;
    }

    @Override
    public int surfaceY(int x, int z) {
        Integer cached = surface.get(key(x, z));
        if (cached != null) {
            return cached;
        }
        int stored = raw.heightmap(Heightmap.MOTION_BLOCKING_NO_LEAVES, x, z);
        int result;
        if (agrees(x, stored, z)) {
            result = stored;
        } else {
            result = scanSurface(x, z, stored);
            // an empty column whose heightmap says "empty" is consistent, not a wrong heightmap
            if (result != (stored < raw.minY() ? raw.minY() - 1 : stored)) {
                corrected++;
            }
        }
        surface.put(key(x, z), result);
        return result;
    }

    /** The heightmap is believed when it points at ground with no ground directly above it. */
    private boolean agrees(int x, int y, int z) {
        return y >= raw.minY() && y < raw.maxY() && isGround(raw.type(x, y, z)) && !isGround(type(x, y + 1, z));
    }

    private int scanSurface(int x, int z, int fallback) {
        if (scans >= scanBudget) {
            exhausted = true;
            return fallback < raw.minY() ? raw.minY() - 1 : fallback;
        }
        scans++;
        // one pass from the top finds both the highest block of any kind and the highest ground
        int highest = raw.minY() - 1;
        int ground = raw.minY() - 1;
        for (int y = raw.maxY() - 1; y >= raw.minY(); y--) {
            Material m = raw.type(x, y, z);
            if (highest < raw.minY() && !m.isAir()) {
                highest = y;
            }
            if (isGround(m)) {
                ground = y;
                break;
            }
        }
        top.put(key(x, z), highest);
        return ground;
    }

    /** Y of the highest ground block at or below {@code from}, or minY - 1 when the column has none. */
    private int scanDown(int x, int z, int from) {
        for (int y = Math.min(from, raw.maxY() - 1); y >= raw.minY(); y--) {
            if (isGround(raw.type(x, y, z))) {
                return y;
            }
        }
        return raw.minY() - 1;
    }

    /**
     * The surface found by reading every block of the column from the top, ignoring heightmaps. Used to
     * confirm a place that passed all other checks, and by the staff diagnostics. Does not use the budget.
     */
    public int scannedSurfaceY(int x, int z) {
        return scanDown(x, z, raw.maxY() - 1);
    }

    @Override
    public int topY(int x, int z) {
        Integer cached = top.get(key(x, z));
        if (cached != null) {
            return cached;
        }
        int stored = raw.heightmap(Heightmap.WORLD_SURFACE, x, z);
        int ground = surfaceY(x, z);
        int result;
        boolean valid = stored >= raw.minY() && stored < raw.maxY() && stored >= ground && !raw.type(x, stored, z).isAir()
                && type(x, stored + 1, z).isAir();
        if (valid) {
            result = stored;
        } else if (scans < scanBudget) {
            scans++;
            result = raw.minY() - 1;
            for (int y = raw.maxY() - 1; y >= raw.minY(); y--) {
                if (!raw.type(x, y, z).isAir()) {
                    result = y;
                    break;
                }
            }
        } else {
            exhausted = true;
            result = Math.max(stored, ground);
        }
        top.put(key(x, z), result);
        return result;
    }
}
