package com.cuffcl.blackmarket.location;

import com.cuffcl.blackmarket.location.LocationSettings.Area;
import com.cuffcl.blackmarket.location.LocationSettings.Exclusion;
import com.cuffcl.blackmarket.location.TerrainValidator.BlockView;
import com.cuffcl.blackmarket.location.TerrainValidator.Reject;
import com.cuffcl.blackmarket.location.TerrainValidator.Result;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocationTest {

    /** Flat grass at y=64 unless told otherwise. */
    static final class FakeWorld implements BlockView {
        final Map<Long, Integer> heights = new HashMap<>();
        final Map<String, Material> blocks = new HashMap<>();
        String biome = "minecraft:plains";

        static long key(int x, int z) {
            return ((long) x << 32) ^ (z & 0xFFFFFFFFL);
        }

        void height(int x, int z, int y) {
            heights.put(key(x, z), y);
        }

        void block(int x, int y, int z, Material m) {
            blocks.put(x + "," + y + "," + z, m);
        }

        @Override
        public int minY() {
            return -64;
        }

        @Override
        public int maxY() {
            return 320;
        }

        @Override
        public int surfaceY(int x, int z) {
            return heights.getOrDefault(key(x, z), 64);
        }

        @Override
        public int topY(int x, int z) {
            int top = surfaceY(x, z);
            for (int y = top + 1; y < top + 40; y++) {
                if (blocks.containsKey(x + "," + y + "," + z)) {
                    top = y;
                }
            }
            return top;
        }

        @Override
        public Material type(int x, int y, int z) {
            Material set = blocks.get(x + "," + y + "," + z);
            if (set != null) {
                return set;
            }
            return y <= surfaceY(x, z) ? (y == surfaceY(x, z) ? Material.GRASS_BLOCK : Material.STONE) : Material.AIR;
        }

        @Override
        public String biome(int x, int y, int z) {
            return biome;
        }
    }

    private LocationSettings settings;
    private FakeWorld world;

    static LocationSettings defaults() {
        return LocationSettings.from(YamlConfiguration.loadConfiguration(new InputStreamReader(
                LocationTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8)).getConfigurationSection("location"));
    }

    @BeforeEach
    void setUp() {
        settings = defaults();
        world = new FakeWorld();
    }

    private Reject check() {
        return TerrainValidator.check(world, 100, 100, settings).reject();
    }

    @Test
    void flatOpenGroundIsAccepted() {
        Result result = TerrainValidator.check(world, 100, 100, settings);
        assertTrue(result.ok());
        assertEquals(65, result.y(), "the merchant stands on top of the ground block");
    }

    @Test
    void lowPlantsDoNotBlockAMarket() {
        world.block(101, 65, 100, Material.SHORT_GRASS);
        world.block(99, 65, 101, Material.DANDELION);
        assertNull(check());
    }

    @Test
    void waterAndLavaAreRejectedAnywhereInTheFootprint() {
        world.block(103, 64, 97, Material.WATER);
        assertEquals(Reject.LIQUID, check(), "a corner of the footprint is water");
        world.blocks.clear();
        world.block(100, 64, 100, Material.LAVA);
        assertEquals(Reject.LIQUID, check());
        world.blocks.clear();
        world.block(102, 65, 100, Material.WATER);
        assertEquals(Reject.LIQUID, check(), "water standing on the ground");
    }

    @Test
    void hazardousBlocksAreRejected() {
        for (Material hazard : new Material[] {Material.MAGMA_BLOCK, Material.CACTUS, Material.CAMPFIRE, Material.POWDER_SNOW}) {
            world.blocks.clear();
            world.block(98, 64, 102, hazard);
            assertEquals(Reject.HAZARD, check(), hazard + " as ground");
        }
        world.blocks.clear();
        world.block(101, 65, 101, Material.FIRE);
        assertEquals(Reject.HAZARD, check());
        world.blocks.clear();
        world.block(101, 66, 101, Material.SWEET_BERRY_BUSH);
        assertEquals(Reject.HAZARD, check());
    }

    @Test
    void lavaNextToTheMarketIsRejected() {
        world.block(105, 64, 100, Material.LAVA);
        assertEquals(Reject.HAZARD, check(), "lava two blocks outside the footprint");
    }

    @Test
    void notEnoughHeadroomIsRejected() {
        world.block(100, 67, 100, Material.STONE);
        assertEquals(Reject.OBSTRUCTED, check());
    }

    @Test
    void cavesOverhangsAndTreeCoverAreRejected() {
        // a roof far above the headroom: enclosed space
        world.block(101, 80, 101, Material.STONE);
        assertEquals(Reject.COVERED, check());
        world.blocks.clear();
        // tree canopy: leaves do not count as ground but they cover the place
        world.block(99, 70, 99, Material.OAK_LEAVES);
        assertEquals(Reject.COVERED, check());
        world.blocks.clear();
        // with the sky rule switched off a high roof is fine, low leaves are still an obstacle
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(
                LocationTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        yaml.set("location.require-sky", false);
        settings = LocationSettings.from(yaml.getConfigurationSection("location"));
        world.block(101, 80, 101, Material.STONE);
        assertNull(check());
        world.block(100, 66, 100, Material.OAK_LEAVES);
        assertEquals(Reject.OBSTRUCTED, check());
    }

    @Test
    void treeTrunksMakeTheGroundUneven() {
        world.height(102, 102, 69);
        world.block(102, 69, 102, Material.OAK_LOG);
        assertEquals(Reject.UNEVEN, check());
    }

    @Test
    void steepAndUnevenTerrainIsRejected() {
        world.height(100, 103, 61);
        assertEquals(Reject.UNEVEN, check(), "three blocks lower inside the footprint");
        world.heights.clear();
        world.height(100, 103, 62);
        assertNull(check(), "two blocks difference is allowed by default");
    }

    @Test
    void aDropNextToTheMarketIsRejected() {
        world.height(105, 100, 40);
        assertEquals(Reject.CLIFF, check());
        world.heights.clear();
        world.height(105, 100, 61);
        assertNull(check(), "a three block step outside is fine");
    }

    @Test
    void unsafeGroundIsRejected() {
        world.block(100, 64, 100, Material.OAK_LEAVES);
        assertEquals(Reject.UNSAFE_GROUND, check());
        world.blocks.clear();
        world.block(101, 64, 100, Material.ICE);
        assertEquals(Reject.UNSAFE_GROUND, check());
    }

    @Test
    void heightLimitsAndBiomesAreRespected() {
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                world.height(100 + dx, 100 + dz, 30);
            }
        }
        assertEquals(Reject.TOO_LOW, check(), "below min-y");
        world.heights.clear();
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                world.height(100 + dx, 100 + dz, 250);
            }
        }
        assertEquals(Reject.TOO_HIGH, check(), "above max-y");
        world.heights.clear();
        world.biome = "minecraft:deep_cold_ocean";
        assertEquals(Reject.BIOME, check());
        world.biome = "minecraft:river";
        assertEquals(Reject.BIOME, check());
        world.biome = "minecraft:snowy_beach";
        assertEquals(Reject.BIOME, check());
        world.biome = "terralith:forested_highlands";
        assertNull(check(), "custom biomes are allowed unless listed");
    }

    @Test
    void theWholeFootprintIsChecked() {
        // one bad block in the far corner of the 7x7 area
        int r = settings.footprintRadius();
        world.block(100 + r, 64, 100 - r, Material.MAGMA_BLOCK);
        assertEquals(Reject.HAZARD, check());
        world.blocks.clear();
        world.block(100 + r + 1, 64, 100 - r - 1, Material.MAGMA_BLOCK);
        assertNull(check(), "outside the footprint");
    }

    @Test
    void exclusionZonesCoverTheFootprintNotJustTheCentre() {
        Exclusion spawn = new Exclusion("spawn", "world", 0, 0, 500);
        assertTrue(spawn.blocks("world", -3, -3, 3, 3));
        assertTrue(spawn.blocks("WORLD", 497, -3, 503, 3), "the edge of the footprint touches the zone");
        assertFalse(spawn.blocks("world", 501, -3, 507, 3));
        assertFalse(spawn.blocks("world_nether", -3, -3, 3, 3));
    }

    @Test
    void areasIntersectAndShrink() {
        Area config = new Area(-10_000, 10_000, -5_000, 5_000);
        Area border = new Area(-6_000, 6_000, -6_000, 6_000).shrink(64);
        Area both = config.intersect(border);
        assertEquals(new Area(-5_936, 5_936, -5_000, 5_000), both);
        assertTrue(both.contains(0, 0));
        assertFalse(both.contains(5_937, 0));
        assertFalse(new Area(0, 100, 0, 100).intersect(new Area(200, 300, 0, 100)).valid(), "no overlap leaves nothing");
    }

    @Test
    void settingsAreClampedAndBrokenEntriesSkipped() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("max-attempts", 999_999);
        yaml.set("footprint-radius", 0);
        yaml.set("exclusions", List.of(Map.of("name", "ok", "world", "world", "x", 1, "z", 2, "radius", 30),
                Map.of("name", "broken")));
        LocationSettings s = LocationSettings.from(yaml);
        assertEquals(500, s.maxAttempts(), "attempts are bounded so a search can never run away");
        assertEquals(1, s.footprintRadius());
        assertEquals(1, s.exclusions().size());
        assertEquals(List.of("world"), s.worlds());
        assertFalse(s.generateChunks(), "chunk generation is off unless switched on");
    }
}
