package com.cuffcl.blackmarket.location;

import com.cuffcl.blackmarket.location.FakeWorld.Terrain;
import com.cuffcl.blackmarket.location.LocationSearch.Result;
import com.cuffcl.blackmarket.location.SpawnWeights.RecentSpot;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Where markets end up on an Earth-like map, measured over large fixed-seed samples (deterministic: the
 * same numbers on every run).
 *
 * <p>The map imitates an equirectangular Earth: 256 by 128 chunks; arctic land at the top, temperate
 * continents with lakes in the middle (a third land, much of it rejected for water), and Antarctica as
 * a flat, treeless, waterless snowfield across the full width of the bottom rows. That last property is
 * what a real equirectangular Earth map has: the projection stretches Antarctica over the whole map
 * width, so per block it is far larger than on the globe, and it passes every safety check.
 */
class SpawnDistributionTest {
    static final int WIDTH = 256;
    static final int HEIGHT = 128;
    static final int ANTARCTIC_FROM = 104;
    static final int TEMPERATE_FROM = 16;

    /** @param antarcticBiome the biome Antarctica has on the map; Earth maps do not always say "snowy" */
    static FakeWorld earth(String antarcticBiome) {
        FakeWorld world = new FakeWorld();
        Terrain ocean = Terrain.of(62, Material.WATER, "minecraft:ocean");
        Terrain arctic = Terrain.of(66, Material.SNOW_BLOCK, "minecraft:snowy_plains");
        Terrain land = Terrain.of(70, Material.GRASS_BLOCK, "minecraft:plains");
        Terrain lake = Terrain.of(70, Material.WATER, "minecraft:plains");
        Terrain antarctica = Terrain.of(80, Material.SNOW_BLOCK, antarcticBiome);
        for (int cx = 0; cx < WIDTH; cx++) {
            for (int cz = 0; cz < HEIGHT; cz++) {
                Terrain t;
                if (cz >= ANTARCTIC_FROM) {
                    t = antarctica;
                } else if (cz < TEMPERATE_FROM) {
                    t = cx % 5 < 2 ? arctic : ocean;
                } else if (((cx / 32) + (cz / 16)) % 3 == 0) {
                    t = ((cx / 4) + (cz / 4)) % 2 == 0 ? lake : land;
                } else {
                    t = ocean;
                }
                world.store(cx, cz, cx, cz, t);
            }
        }
        return world;
    }

    static LocationSettings settings(Object... kv) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("worlds", List.of("earth"));
        yaml.set("min-distance-from-spawn", 0);
        yaml.set("denied-biomes", List.of("*ocean"));
        yaml.set("max-attempts", 120);
        for (int i = 0; i < kv.length; i += 2) {
            yaml.set((String) kv[i], kv[i + 1]);
        }
        LocationSettings s = LocationSettings.from(yaml);
        assertTrue(s.problems().isEmpty(), s.problems().toString());
        return s;
    }

    /** How 1.0.1 chose: the first safe place, every weight 1. */
    static LocationSettings firstSafePlace() {
        return settings("spawn-weights.snowy-biomes", 1.0, "spawn-weights.frozen-biomes", 1.0, "spawn-weights.ice-covered-ground", 1.0,
                "selection.pool-weight", 1.0, "selection.max-candidates", 1);
    }

    static boolean antarctic(Result r) {
        return (r.place().z() >> 4) >= ANTARCTIC_FROM;
    }

    static boolean snowy(Result r) {
        int cz = r.place().z() >> 4;
        return cz >= ANTARCTIC_FROM || cz < TEMPERATE_FROM;
    }

    record Stats(int searches, int found, int antarctic, int snowy, int attempts, int maxPool) {
        double antarcticShare() {
            return (double) antarctic / found;
        }

        double snowyShare() {
            return (double) snowy / found;
        }
    }

    static Stats run(FakeWorld world, LocationSettings s, int searches, long seed) {
        Random random = new Random(seed);
        int found = 0;
        int antarctic = 0;
        int snowy = 0;
        int attempts = 0;
        int maxPool = 0;
        for (int i = 0; i < searches; i++) {
            Result r = new LocationSearch(List.of(world), s, random, new GenerationGuard(), Runnable::run, () -> 1_000_000L).start().join();
            attempts += r.attempts();
            maxPool = Math.max(maxPool, r.pool().size() - r.rejects().getOrDefault(TerrainValidator.Reject.WEIGHED_OUT, 0));
            if (r.success()) {
                found++;
                antarctic += antarctic(r) ? 1 : 0;
                snowy += snowy(r) ? 1 : 0;
            }
        }
        Stats stats = new Stats(searches, found, antarctic, snowy, attempts, maxPool);
        System.out.println("[distribution] " + stats + " antarctic share " + String.format("%.3f", stats.antarcticShare()) + ", snowy share "
                + String.format("%.3f", stats.snowyShare()) + ", attempts per search " + String.format("%.1f", (double) attempts / searches));
        return stats;
    }

    @Test
    void theOldFirstSafePlaceRuleFavoursAntarctica() {
        // the cause, measured: every block of the map is equally likely to be tried, and Antarctica is both
        // the largest land area of this projection and the one that always passes the safety checks
        Stats old = run(earth("minecraft:snowy_plains"), firstSafePlace(), 800, 1);
        assertEquals(800, old.found());
        assertTrue(old.antarcticShare() > 0.55, "measured " + old.antarcticShare());
        assertTrue(old.snowyShare() > 0.65, "measured " + old.snowyShare());
    }

    /**
     * What exact weighting predicts: each safe block keeps its share times its weight. {@code base} is the
     * mix of safe places when every weight is 1 (the old rule).
     */
    static double ideal(Stats base, double snowWeight) {
        double snowy = base.snowyShare() * snowWeight;
        return base.antarcticShare() * snowWeight / (snowy + (1 - base.snowyShare()));
    }

    @Test
    void defaultWeightsMakeSnowyPlacesRareButPossible() {
        Stats base = run(earth("minecraft:snowy_plains"), firstSafePlace(), 800, 1);
        Stats now = run(earth("minecraft:snowy_plains"), settings(), 800, 1);
        assertEquals(800, now.found(), "every search still finds a place");
        // the weights act on the choice itself: the result is what exact weighting predicts
        double expected = ideal(base, 0.10);
        System.out.println("[distribution] exact weighting predicts an antarctic share of " + String.format("%.3f", expected));
        assertEquals(expected, now.antarcticShare(), 0.04);
        assertTrue(now.antarcticShare() < base.antarcticShare() / 2.5, "measured " + now.antarcticShare());
        assertTrue(now.snowyShare() < base.snowyShare() / 2.5, "measured " + now.snowyShare());
        assertTrue(now.antarctic() > 0, "a weight above 0 keeps a chance");
        assertTrue(now.maxPool() <= 8, "never more than max-candidates places take part per search");
        assertTrue(now.attempts() / (double) now.searches() < 20, "bounded work per search: " + now.attempts() / (double) now.searches());
    }

    @Test
    void anAntarcticaWithAnOrdinaryBiomeIsRecognisedByItsSnow() {
        // custom Earth maps may call Antarctica "plains": the snow on the ground still counts
        Stats base = run(earth("minecraft:plains"), firstSafePlace(), 800, 2);
        Stats plainNamed = run(earth("minecraft:plains"), settings(), 800, 2);
        assertEquals(ideal(base, 0.10), plainNamed.antarcticShare(), 0.04);
        // without the ground rule the biome name alone would not catch it
        Stats nameOnly = run(earth("minecraft:plains"), settings("spawn-weights.ice-covered-ground", 1.0), 800, 2);
        assertTrue(nameOnly.antarcticShare() > 0.45, "measured " + nameOnly.antarcticShare());
    }

    @Test
    void aWeightedAreaHandlesAnAntarcticaTheBlocksCannotIdentify() {
        // the fallback for maps where neither biome nor blocks tell: staff mark the confirmed coordinates
        FakeWorld world = earth("minecraft:plains");
        world.terrain.replaceAll((k, t) -> t.top() == Material.SNOW_BLOCK && k.intValue() >= ANTARCTIC_FROM
                ? Terrain.of(80, Material.STONE, "minecraft:plains") : t);
        Map<String, Object> area = Map.of("name", "antarctica", "world", "earth", "min-x", 0, "max-x", WIDTH * 16 - 1,
                "min-z", ANTARCTIC_FROM * 16, "max-z", HEIGHT * 16 - 1, "weight", 0.05);
        Stats before = run(world, settings(), 600, 3);
        assertTrue(before.antarcticShare() > 0.45, "bare rock with a plain biome looks like normal land: " + before.antarcticShare());
        Stats weighted = run(world, settings("weighted-areas", List.of(area)), 600, 3);
        double expected = before.antarcticShare() * 0.05 / (before.antarcticShare() * 0.05 + 1 - before.antarcticShare());
        assertEquals(expected, weighted.antarcticShare(), 0.03);
        assertTrue(weighted.antarctic() > 0);
        Map<String, Object> never = new HashMap<>(area);
        never.put("weight", 0);
        Stats excluded = run(world, settings("weighted-areas", List.of(never)), 400, 4);
        assertEquals(0, excluded.antarctic(), "0 = never");
        assertEquals(400, excluded.found(), "and the rest of the map is still used");
    }

    @Test
    void weightZeroForSnowNeverChoosesSnow() {
        Stats none = run(earth("minecraft:snowy_plains"), settings("spawn-weights.snowy-biomes", 0, "spawn-weights.ice-covered-ground", 0),
                400, 5);
        assertEquals(0, none.snowy());
        assertEquals(400, none.found());
    }

    @Test
    void recentMarketsPushNewOnesElsewhere() {
        FakeWorld world = earth("minecraft:snowy_plains");
        LocationSettings s = settings("recent-locations.remember", 6, "recent-locations.min-distance", 600, "recent-locations.weight", 0);
        Random random = new Random(6);
        List<RecentSpot> recent = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            Result r = new LocationSearch(List.of(world), s, random, new GenerationGuard(), Runnable::run, () -> 1_000_000L, recent, true)
                    .start().join();
            assertTrue(r.success(), "market " + i + ": " + r.rejects());
            for (int j = 0; j < Math.min(6, recent.size()); j++) {
                RecentSpot spot = recent.get(j);
                assertTrue(Math.hypot(spot.x() - r.place().x(), spot.z() - r.place().z()) >= 600,
                        "market " + i + " is within 600 blocks of the market " + (j + 1) + " before it");
            }
            recent.add(0, new RecentSpot("earth", r.place().x(), r.place().z(), i));
        }
    }

    @Test
    void theDefaultRecentRuleStillAllowsAReturnWhenNothingElseIsLeft() {
        // a tiny map: one 5x5 chunk island; the default (weight 0.05) keeps it usable
        FakeWorld world = new FakeWorld();
        world.store(0, 0, 4, 4, Terrain.flat(70));
        LocationSettings s = settings("recent-locations.min-distance", 5000);
        List<RecentSpot> recent = List.of(new RecentSpot("earth", 40, 40, 0));
        Result r = new LocationSearch(List.of(world), s, new Random(7), new GenerationGuard(), Runnable::run, () -> 1_000_000L, recent, true)
                .start().join();
        assertTrue(r.success(), r.rejects().toString());
        assertEquals(0.05, r.place().weight().value(), 1e-12);
        // with weight 0 it becomes a hard rule, and the island is refused as a whole
        LocationSettings hard = settings("recent-locations.min-distance", 5000, "recent-locations.weight", 0);
        Result refused = new LocationSearch(List.of(world), hard, new Random(7), new GenerationGuard(), Runnable::run, () -> 1_000_000L, recent,
                true).start().join();
        assertFalse(refused.success());
        assertTrue(refused.rejects().getOrDefault(TerrainValidator.Reject.WEIGHT_ZERO, 0) > 0, refused.rejects().toString());
    }

    @Test
    void aSmallSnowOnlyMapFallsBackInsteadOfFailingForever() {
        FakeWorld world = new FakeWorld();
        world.store(0, 0, 7, 7, Terrain.of(70, Material.SNOW_BLOCK, "minecraft:snowy_plains"));
        Result accept = new LocationSearch(List.of(world), settings(), new Random(8), new GenerationGuard(), Runnable::run, () -> 1_000_000L)
                .start().join();
        assertTrue(accept.success(), "fallback ACCEPT: chosen among the low-weight places");
        assertEquals(0.10, accept.place().weight().value(), 1e-12);
        assertTrue(accept.pool().size() > 1, "several places were weighed, not just the first");
        assertTrue(accept.pool().size() <= settings().maxAttempts());
        LocationSettings postpone = settings("selection.fallback", "POSTPONE");
        Result first = new LocationSearch(List.of(world), postpone, new Random(8), new GenerationGuard(), Runnable::run, () -> 1_000_000L,
                List.of(), false).start().join();
        assertFalse(first.success());
        assertTrue(first.lowWeightPostponed());
        assertTrue(first.notes().stream().anyMatch(n -> n.contains("postponed")), first.notes().toString());
        Result later = new LocationSearch(List.of(world), postpone, new Random(8), new GenerationGuard(), Runnable::run, () -> 1_000_000L,
                List.of(), true).start().join();
        assertTrue(later.success(), "after max-postpones the market opens anyway");
    }

    @Test
    void weightsNeverBypassLandsOrWorldGuard() {
        FakeWorld world = earth("minecraft:snowy_plains");
        // the whole temperate band is claimed, and a staff area tries to make it attractive
        world.protectedRectangles.add(new int[] {-100, WIDTH * 16 + 100, TEMPERATE_FROM * 16 - 30, ANTARCTIC_FROM * 16 + 20, 0});
        Map<String, Object> lure = Map.of("name", "lure", "world", "earth", "min-x", 0, "max-x", WIDTH * 16, "min-z", TEMPERATE_FROM * 16,
                "max-z", ANTARCTIC_FROM * 16, "weight", 100);
        Stats stats = run(world, settings("weighted-areas", List.of(lure)), 200, 9);
        assertEquals(200, stats.found());
        assertEquals(200, stats.snowy(), "only unclaimed places can be chosen, whatever their weight");
    }

    @Test
    void placesAreSpreadOverTheWholeMapNotTheFirstRegions() {
        // on land of equal weight every region gets its share, wherever it lies in the region list
        FakeWorld world = new FakeWorld();
        world.store(0, 0, 255, 127, Terrain.flat(70));
        Random random = new Random(10);
        int[] perRegion = new int[8 * 4];
        for (int i = 0; i < 1600; i++) {
            Result r = new LocationSearch(List.of(world), settings(), random, new GenerationGuard(), Runnable::run, () -> 1_000_000L).start().join();
            perRegion[(r.place().z() >> 9) * 8 + (r.place().x() >> 9)]++;
        }
        for (int count : perRegion) {
            assertTrue(count > 25 && count < 80, "1600 places over 32 regions should be about 50 each: " + Arrays.toString(perRegion));
        }
    }
}
