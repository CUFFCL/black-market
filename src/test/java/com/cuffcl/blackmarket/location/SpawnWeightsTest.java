package com.cuffcl.blackmarket.location;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.location.SpawnWeights.Fallback;
import com.cuffcl.blackmarket.location.SpawnWeights.RecentSpot;
import com.cuffcl.blackmarket.location.SpawnWeights.Weight;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** Biome patterns, the weight rules and their configuration. */
class SpawnWeightsTest {

    private static SpawnWeights weights(Object... kv) {
        YamlConfiguration yaml = new YamlConfiguration();
        for (int i = 0; i < kv.length; i += 2) {
            yaml.set((String) kv[i], kv[i + 1]);
        }
        List<String> problems = new ArrayList<>();
        SpawnWeights w = SpawnWeights.from(yaml, problems);
        assertTrue(problems.isEmpty(), problems.toString());
        return w;
    }

    private static Weight weigh(SpawnWeights w, String biome) {
        return w.evaluate("world", 0, 0, biome, 0, List.of());
    }

    // ---------------------------------------------------------------- biome patterns

    @Test
    void biomePatternsMatchVanillaAndCustomKeys() {
        BiomePattern snow = BiomePattern.of("*snow*");
        assertTrue(snow.matches("minecraft:snowy_plains"));
        assertTrue(snow.matches("minecraft:snowy_taiga"));
        assertTrue(snow.matches("terralith:snowy_maple_forest"), "a name pattern matches in every namespace");
        assertTrue(snow.matches("snowy_beach"), "a key without namespace is read as minecraft:");
        assertTrue(snow.matches("MINECRAFT:SNOWY_PLAINS"), "case does not matter");
        assertFalse(snow.matches("minecraft:plains"));
        assertFalse(snow.matches("snowmod:plains"), "without ':' only the name after the namespace counts");

        BiomePattern exact = BiomePattern.of("minecraft:ice_spikes");
        assertTrue(exact.matches("minecraft:ice_spikes"));
        assertTrue(exact.matches("ice_spikes"));
        assertFalse(exact.matches("terralith:ice_spikes"), "with a namespace the namespace must match");

        BiomePattern pack = BiomePattern.of("terralith:*");
        assertTrue(pack.matches("terralith:glacial_chasm"));
        assertFalse(pack.matches("minecraft:glacial_chasm"));

        BiomePattern anywhere = BiomePattern.of("*:*glacier*");
        assertTrue(anywhere.matches("earthmap:antarctic_glacier_shelf"));
        assertTrue(BiomePattern.of("*").matches("anything:at_all"));
        assertTrue(BiomePattern.of("earth/antarctica").matches("myearth:earth/antarctica"), "paths with folders work");
        assertTrue(BiomePattern.of("ice_spikes").matches("minecraft:ice_spikes"));
        assertFalse(BiomePattern.of("ice").matches("minecraft:ice_spikes"), "without * the whole name must match");
    }

    @Test
    void invalidPatternsAreRefused() {
        for (String bad : new String[] {null, "", "  ", "snow y", "a:b:c", "x".repeat(97), "snöw", "(snow)", "snow+"}) {
            assertNull(BiomePattern.of(bad), "'" + bad + "'");
        }
        assertEquals("*snow*", BiomePattern.of("  *SNOW*  ").text());
        assertFalse(BiomePattern.of("*snow*").matches(null));
        assertFalse(BiomePattern.of("*snow*").matches(""));
    }

    // ---------------------------------------------------------------- climate rules

    @Test
    void defaultsLowerSnowyFrozenAndIceAndKeepEverythingElseNormal() {
        SpawnWeights w = SpawnWeights.defaults();
        assertEquals(1.0, weigh(w, "minecraft:plains").value());
        assertEquals(1.0, weigh(w, "minecraft:desert").value());
        assertEquals(1.0, weigh(w, "terralith:volcanic_peaks").value(), "an unknown custom biome is normal");
        assertEquals(0.10, weigh(w, "minecraft:snowy_plains").value());
        assertEquals(0.10, weigh(w, "minecraft:snowy_taiga").value());
        assertEquals(0.10, weigh(w, "minecraft:grove").value());
        assertEquals(0.10, weigh(w, "minecraft:jagged_peaks").value());
        assertEquals(0.10, weigh(w, "minecraft:frozen_peaks").value());
        assertEquals(0.10, weigh(w, "minecraft:ice_spikes").value());
        assertEquals(0.10, weigh(w, "earth:antarctic_ice_sheet").value());
        assertEquals(0.10, weigh(w, "earth:tundra").value());
        assertTrue(weigh(w, "minecraft:snowy_plains").climateRule().startsWith("snowy biome"), weigh(w, "minecraft:snowy_plains").climateRule());
        assertTrue(weigh(w, "minecraft:frozen_peaks").climateRule().startsWith("frozen biome"));
        assertEquals("other biomes", weigh(w, "minecraft:plains").climateRule());
    }

    @Test
    void snowOrIceOnTheGroundCountsEvenUnderAnOrdinaryBiome() {
        // imported Earth maps often give Antarctica plain biomes; the blocks still tell
        SpawnWeights w = SpawnWeights.defaults();
        Weight snowyGround = w.evaluate("world", 0, 0, "minecraft:plains", 0.8, List.of());
        assertEquals(0.10, snowyGround.value());
        assertTrue(snowyGround.climateRule().startsWith("snow- or ice-covered ground"), snowyGround.climateRule());
        assertEquals(1.0, w.evaluate("world", 0, 0, "minecraft:plains", 0.4, List.of()).value(), "below the share it does not count");
        assertEquals(0.10, w.evaluate("world", 0, 0, "minecraft:plains", 0.5, List.of()).value(), "the share itself counts");
        // not counted twice: a snowy biome with snowy ground is still 0.10, not 0.01
        assertEquals(0.10, w.evaluate("world", 0, 0, "minecraft:snowy_plains", 1.0, List.of()).value());
        // the lowest matching category wins
        SpawnWeights mixed = weights("spawn-weights.snowy-biomes", 0.3, "spawn-weights.ice-covered-ground", 0.02);
        Weight lowest = mixed.evaluate("world", 0, 0, "minecraft:snowy_plains", 1.0, List.of());
        assertEquals(0.02, lowest.value());
        assertTrue(lowest.climateRule().startsWith("snow- or ice-covered"));
    }

    @Test
    void groundShareIsMeasuredOverTheMarketArea() {
        FakeWorld world = new FakeWorld();
        world.store(0, 0, 3, 3, FakeWorld.Terrain.flat(70));
        world.terrain.put(FakeWorld.key(1, 1), FakeWorld.Terrain.of(70, Material.SNOW_BLOCK, "minecraft:plains"));
        for (int cx = 0; cx <= 3; cx++) {
            for (int cz = 0; cz <= 3; cz++) {
                world.load(cx, cz, false);
            }
        }
        SurfaceReader reader = new SurfaceReader(world, 512);
        assertEquals(1.0, SpawnWeights.snowShare(reader, 24, 24, 3), "entirely inside the snowy chunk 16..31");
        assertEquals(0.0, SpawnWeights.snowShare(reader, 8, 8, 3));
        double edge = SpawnWeights.snowShare(reader, 16, 24, 3);
        assertEquals(28 / 49.0, edge, 1e-9, "columns x 16..19 of 13..19 are snowy");
        world.terrain.put(FakeWorld.key(0, 0), FakeWorld.Terrain.of(70, Material.PACKED_ICE, "minecraft:plains"));
        assertEquals(1.0, SpawnWeights.snowShare(new SurfaceReader(world, 512), 8, 8, 3), "ice counts as well");
    }

    @Test
    void staffBiomeRulesComeFirstAndCanForbidABiome() {
        SpawnWeights w = weights("spawn-weights.biomes", Map.of("minecraft:ice_spikes", 0.0, "earth:*antarctic*", 0.02, "*snowy_beach*", 1.0));
        assertEquals(0.0, weigh(w, "minecraft:ice_spikes").value(), "0 = never");
        assertEquals(0.02, weigh(w, "earth:antarctic_coast").value());
        assertEquals(1.0, weigh(w, "minecraft:snowy_beach").value(), "a rule can also lift a category");
        assertEquals(0.10, weigh(w, "minecraft:snowy_plains").value(), "other snowy biomes keep the category weight");
        assertTrue(weigh(w, "earth:antarctic_coast").climateRule().contains("earth:*antarctic*"));
        // a staff rule decides even when the ground is snowy
        assertEquals(1.0, w.evaluate("world", 0, 0, "minecraft:snowy_beach", 1.0, List.of()).value());
    }

    @Test
    void categoryWeightsAndPatternsCanBeChanged() {
        SpawnWeights w = weights("spawn-weights.snowy-biomes", 0.0, "spawn-weights.frozen-biomes", 0.5, "spawn-weights.other-biomes", 2.0,
                "spawn-weights.snowy-patterns", List.of("*snow*", "*winter*"), "spawn-weights.frozen-patterns", List.of("earth:*polar*"));
        assertEquals(0.0, weigh(w, "minecraft:snowy_plains").value());
        assertEquals(0.0, weigh(w, "mymap:winter_forest").value());
        assertEquals(0.5, weigh(w, "earth:polar_desert").value());
        assertEquals(2.0, weigh(w, "minecraft:frozen_peaks").value(), "frozen patterns were replaced, so frozen_peaks is now 'other'");
        assertEquals(2.0, weigh(w, "minecraft:plains").value());
    }

    // ---------------------------------------------------------------- areas and recent markets

    @Test
    void weightedAreasMultiplyAndZeroForbids() {
        SpawnWeights w = weights("weighted-areas", List.of(
                Map.of("name", "antarctica", "world", "world", "min-x", -20000, "max-x", 20000, "min-z", 8000, "max-z", 10000, "weight", 0.05),
                Map.of("name", "coast", "world", "world", "min-x", -20000, "max-x", 20000, "min-z", 7800, "max-z", 8200, "weight", 0.5),
                Map.of("name", "spawn", "world", "world", "min-x", -100, "max-x", 100, "min-z", -100, "max-z", 100, "weight", 0)));
        assertEquals(0.05, w.evaluate("world", 0, 9000, "minecraft:plains", 0, List.of()).value(), 1e-12);
        assertEquals(0.025, w.evaluate("world", 0, 8100, "minecraft:plains", 0, List.of()).value(), 1e-12, "overlapping areas multiply");
        assertEquals(0.0025, w.evaluate("world", 0, 8100, "minecraft:snowy_plains", 0, List.of()).value(), 1e-12, "and multiply the climate");
        assertEquals(0.0, w.evaluate("world", 50, 50, "minecraft:plains", 0, List.of()).value());
        assertEquals(1.0, w.evaluate("world_nether", 0, 9000, "minecraft:plains", 0, List.of()).value(), "areas belong to one world");
        assertEquals(1.0, w.evaluate("world", 0, 7000, "minecraft:plains", 0, List.of()).value());
        assertTrue(w.evaluate("world", 0, 8100, "minecraft:plains", 0, List.of()).areaRule().contains("antarctica x0.05"));
    }

    @Test
    void recentMarketsLowerNearbyPlaces() {
        SpawnWeights w = weights("recent-locations.remember", 3, "recent-locations.min-distance", 1000, "recent-locations.weight", 0.05);
        List<RecentSpot> recent = List.of(new RecentSpot("world", 0, 0, 3), new RecentSpot("world", 5000, 5000, 2),
                new RecentSpot("world", 9000, 0, 1), new RecentSpot("world", -9000, 0, 0));
        assertEquals(0.05, w.evaluate("world", 600, 700, "minecraft:plains", 0, recent).value(), 1e-12);
        assertEquals(1.0, w.evaluate("world", 800, 700, "minecraft:plains", 0, recent).value(), "just outside the distance");
        assertEquals(0.05, w.evaluate("world", 9000, 500, "minecraft:plains", 0, recent).value(), 1e-12, "the third newest still counts");
        assertEquals(1.0, w.evaluate("world", -9000, 0, "minecraft:plains", 0, recent).value(), "the fourth is no longer remembered");
        assertEquals(1.0, w.evaluate("other", 0, 0, "minecraft:plains", 0, recent).value(), "another world is far away");
        SpawnWeights never = weights("recent-locations.weight", 0);
        assertEquals(0.0, never.evaluate("world", 10, 10, "minecraft:plains", 0, recent).value(), "0 makes it a hard rule");
        SpawnWeights off = weights("recent-locations.min-distance", 0);
        assertEquals(1.0, off.evaluate("world", 0, 0, "minecraft:plains", 0, recent).value());
    }

    @Test
    void theWeightExplainsItself() {
        SpawnWeights w = weights("weighted-areas", List.of(Map.of("name", "antarctica", "world", "world", "min-x", -1, "max-x", 1, "min-z", -1,
                "max-z", 1, "weight", 0.05)));
        String text = w.evaluate("world", 0, 0, "minecraft:snowy_plains", 0, List.of(new RecentSpot("world", 5, 5, 0))).describe();
        assertTrue(text.startsWith("0.00025 = climate 0.1 (snowy biome"), text);
        assertEquals("0.123457", SpawnWeights.fmt(0.1234567));
        assertEquals("2", SpawnWeights.fmt(2.0));
        assertEquals("0.05", SpawnWeights.fmt(0.05));
        assertTrue(text.contains("area 0.05 (antarctica x0.05)"), text);
        assertTrue(text.contains("recent 0.05 (within 1000 blocks of a recent market at 5, 5)"), text);
    }

    // ---------------------------------------------------------------- configuration

    @Test
    void bundledConfigurationHoldsTheRequestedDefaults() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(
                SpawnWeightsTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        LocationSettings s = LocationSettings.from(yaml.getConfigurationSection("location"));
        assertTrue(s.problems().isEmpty(), s.problems().toString());
        SpawnWeights w = s.weights();
        assertEquals(0.10, w.snowy());
        assertEquals(0.10, w.frozen());
        assertEquals(0.10, w.iceCovered());
        assertEquals(1.0, w.other());
        assertTrue(w.overrides().isEmpty());
        assertTrue(w.areas().isEmpty(), "no Antarctica coordinates are guessed");
        assertEquals(Fallback.ACCEPT, w.fallback(), "the market never fails endlessly by default");
        assertEquals(2.0, w.poolWeight());
        assertEquals(8, w.maxCandidates());
        assertEquals(8, w.recentCount());
        assertEquals(1000, w.recentDistance());
        assertEquals("", yaml.getString("timezone"));
        assertEquals(SpawnWeights.defaults(), w, "the file and the built-in defaults agree");
    }

    @Test
    void aConfigFileOfAnOlderVersionUsesTheBundledDefaults() {
        // found on the Paper server: a config.yml from 1.0.1 has no spawn-weights; the bundled file is the
        // defaults behind it (as ConfigFile sets it up) and must be used without any problem being reported
        YamlConfiguration bundled = YamlConfiguration.loadConfiguration(new InputStreamReader(
                SpawnWeightsTest.class.getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
        YamlConfiguration old = new YamlConfiguration();
        old.set("location.worlds", List.of("world"));
        old.set("location.max-attempts", 60);
        old.setDefaults(bundled);
        LocationSettings s = LocationSettings.from(old.getConfigurationSection("location"));
        assertTrue(s.problems().isEmpty(), s.problems().toString());
        assertEquals(SpawnWeights.defaults(), s.weights());
    }

    @Test
    void invalidWeightsAreReportedAndReplaced() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("spawn-weights.snowy-biomes", -1);
        yaml.set("spawn-weights.frozen-biomes", "lots");
        yaml.set("spawn-weights.other-biomes", 1000);
        yaml.set("spawn-weights.ice-covered-share", 0);
        yaml.set("spawn-weights.snowy-patterns", List.of("*snow*", "bad pattern"));
        yaml.set("spawn-weights.biomes.minecraft:ice_spikes", -3);
        yaml.set("weighted-areas", List.of(Map.of("name", "reversed", "world", "world", "min-x", 10, "max-x", 0, "min-z", 0, "max-z", 10,
                "weight", 0.5), Map.of("name", "no-world", "min-x", 0, "max-x", 1, "min-z", 0, "max-z", 1, "weight", 0.5)));
        yaml.set("selection.fallback", "SOMETIMES");
        yaml.set("selection.pool-weight", -2);
        yaml.set("recent-locations.weight", 101);
        List<String> problems = new ArrayList<>();
        SpawnWeights w = SpawnWeights.from(yaml, problems);
        assertEquals(0.10, w.snowy());
        assertEquals(0.10, w.frozen());
        assertEquals(1.0, w.other());
        assertEquals(0.5, w.iceCoveredShare());
        assertEquals(1, w.snowyPatterns().size());
        assertTrue(w.overrides().isEmpty());
        assertTrue(w.areas().isEmpty());
        assertEquals(Fallback.ACCEPT, w.fallback());
        assertEquals(2.0, w.poolWeight());
        assertEquals(0.05, w.recentWeight());
        assertEquals(11, problems.size(), problems.toString());
    }

    // ---------------------------------------------------------------- the draw itself

    @Test
    void theDrawFollowsTheWeightsExactly() {
        // a large fixed-seed sample: deterministic, so the result is the same on every run
        double[] weights = {1.0, 0.1, 2.9, 0.0001};
        int[] counts = new int[weights.length];
        Random random = new Random(20261118L);
        int n = 400_000;
        for (int i = 0; i < n; i++) {
            counts[LocationSearch.pick(weights, random)]++;
        }
        double total = 1.0 + 0.1 + 2.9 + 0.0001;
        for (int i = 0; i < weights.length; i++) {
            double expected = weights[i] / total;
            assertEquals(expected, counts[i] / (double) n, 0.003, "index " + i);
        }
        assertEquals(0, LocationSearch.pick(new double[] {5}, random));
    }
}
