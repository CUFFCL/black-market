package com.cuffcl.blackmarket.location;

import java.util.EnumSet;
import java.util.Set;
import org.bukkit.Material;

/**
 * Decides whether the merchant and the market decorations fit at a position. The whole footprint is
 * checked, not only the centre block. Works on a {@link BlockView}, so it is unit tested without a
 * server.
 */
public final class TerrainValidator {
    private TerrainValidator() {
    }

    /** Read access to the terrain. */
    public interface BlockView {
        int minY();

        int maxY();

        /** Y of the highest block that blocks movement or holds a fluid, ignoring leaves. */
        int surfaceY(int x, int z);

        /** Y of the highest block that is not air. */
        int topY(int x, int z);

        Material type(int x, int y, int z);

        String biome(int x, int y, int z);
    }

    public enum Reject {
        OUT_OF_BOUNDS, EXCLUDED, NEAR_SPAWN, NEAR_PLAYER,
        /** The chunk is not stored on disk and may not be generated. */
        NOT_GENERATED,
        /** The chunk is stored on disk but is not a finished chunk, and may not be finished by generation. */
        UNFINISHED_CHUNK,
        /** A chunk of the candidate was not in memory when it was examined; nothing is concluded from it. */
        CHUNK_NOT_LOADED,
        CLAIMED, PROTECTED_REGION,
        /** There is no ground at all in the column: an empty (void) chunk. Never a matter of Y limits. */
        EMPTY_CHUNK,
        /** Only region files that an earlier look found empty or unfinished were left to try. */
        KNOWN_EMPTY,
        /** The ground is below {@code location.min-y}. */
        TOO_LOW,
        /** The ground is above {@code location.max-y}, or too close to the top of the world. */
        TOO_HIGH,
        /** The stored heightmaps contradict the blocks and the real surface could not be established. */
        HEIGHTMAP_INVALID,
        BIOME,
        /** A safe place whose spawn weight is 0 (a biome, area or recent-market rule set to never). */
        WEIGHT_ZERO,
        /** A safe place with a weight below 1 that lost its draw (kept as a fallback). */
        WEIGHED_OUT,
        UNEVEN, LIQUID, HAZARD, UNSAFE_GROUND, OBSTRUCTED, COVERED, CLIFF, WORLD_MISSING, ERROR
    }

    /** {@code reject} is null when the place is good; {@code y} is then the block the merchant stands in. */
    public record Result(Reject reject, int y) {
        public boolean ok() {
            return reject == null;
        }
    }

    private static final Set<Material> HAZARDS = EnumSet.of(Material.LAVA, Material.FIRE, Material.SOUL_FIRE, Material.MAGMA_BLOCK,
            Material.CACTUS, Material.CAMPFIRE, Material.SOUL_CAMPFIRE, Material.SWEET_BERRY_BUSH, Material.WITHER_ROSE,
            Material.POWDER_SNOW, Material.POINTED_DRIPSTONE, Material.COBWEB, Material.TNT);

    private static final Set<Material> LIQUIDS = EnumSet.of(Material.WATER, Material.LAVA, Material.BUBBLE_COLUMN, Material.KELP,
            Material.KELP_PLANT, Material.SEAGRASS, Material.TALL_SEAGRASS);

    public static Result check(BlockView view, int x, int z, LocationSettings s) {
        int ground = view.surfaceY(x, z);
        if (ground < view.minY()) {
            // no block in this column: nothing to stand on, whatever the Y limits are
            return new Result(Reject.EMPTY_CHUNK, ground);
        }
        if (ground < s.minY()) {
            return new Result(Reject.TOO_LOW, ground);
        }
        if (ground > s.maxY() || ground + 1 + s.headroom() >= view.maxY()) {
            return new Result(Reject.TOO_HIGH, ground);
        }
        if (s.biomeDenied(view.biome(x, ground, z))) {
            return new Result(Reject.BIOME, ground);
        }
        int r = s.footprintRadius();
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                int px = x + dx;
                int pz = z + dz;
                int g = view.surfaceY(px, pz);
                if (g < view.minY()) {
                    // a hole down to the void inside the market area
                    return new Result(Reject.EMPTY_CHUNK, ground);
                }
                if (Math.abs(g - ground) > s.maxHeightDifference()) {
                    return new Result(Reject.UNEVEN, ground);
                }
                Material floor = view.type(px, g, pz);
                if (LIQUIDS.contains(floor)) {
                    return new Result(Reject.LIQUID, ground);
                }
                if (HAZARDS.contains(floor)) {
                    return new Result(Reject.HAZARD, ground);
                }
                if (!floor.isSolid() || isLeaves(floor) || isUnstable(floor)) {
                    return new Result(Reject.UNSAFE_GROUND, ground);
                }
                for (int h = 1; h <= s.headroom(); h++) {
                    Material m = view.type(px, g + h, pz);
                    if (LIQUIDS.contains(m)) {
                        return new Result(Reject.LIQUID, ground);
                    }
                    if (HAZARDS.contains(m)) {
                        return new Result(Reject.HAZARD, ground);
                    }
                    if (m.isSolid() || isLeaves(m)) {
                        return new Result(Reject.OBSTRUCTED, ground);
                    }
                }
                // open sky: nothing above except low plants or snow. This rules out caves, overhangs and tree canopies.
                if (s.requireSky() && view.topY(px, pz) > g + 2) {
                    return new Result(Reject.COVERED, ground);
                }
            }
        }
        // ring just outside the footprint: no lava next to the market and no deep drop to fall into
        int ring = r + 2;
        for (int[] d : new int[][] {{ring, 0}, {-ring, 0}, {0, ring}, {0, -ring}, {ring, ring}, {ring, -ring}, {-ring, ring}, {-ring, -ring}}) {
            int px = x + d[0];
            int pz = z + d[1];
            int g = view.surfaceY(px, pz);
            if (view.type(px, g, pz) == Material.LAVA) {
                return new Result(Reject.HAZARD, ground);
            }
            if (ground - g > s.maxDrop()) {
                return new Result(Reject.CLIFF, ground);
            }
        }
        return new Result(null, ground + 1);
    }

    private static boolean isLeaves(Material m) {
        return m.name().endsWith("_LEAVES");
    }

    /** Ground that is solid but no place to stand a market on. */
    private static boolean isUnstable(Material m) {
        return m == Material.SCAFFOLDING || m == Material.BAMBOO || m == Material.FARMLAND || m.name().endsWith("_TRAPDOOR")
                || m.name().endsWith("ICE");
    }
}
