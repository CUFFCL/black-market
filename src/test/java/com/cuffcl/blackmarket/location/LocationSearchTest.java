package com.cuffcl.blackmarket.location;

import com.cuffcl.blackmarket.location.FakeWorld.Heightmaps;
import com.cuffcl.blackmarket.location.FakeWorld.Stored;
import com.cuffcl.blackmarket.location.FakeWorld.Terrain;
import com.cuffcl.blackmarket.location.LocationSearch.Result;
import com.cuffcl.blackmarket.location.LocationSettings.Area;
import com.cuffcl.blackmarket.location.RegionIndex.Region;
import com.cuffcl.blackmarket.location.TerrainValidator.Reject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for the Earth-map report: a pre-built map inside a huge world whose generator
 * creates nothing produced {@code NOT_GENERATED=60} and then {@code HEIGHT=60}. The world below is an
 * in-memory stand-in for such a server; the same cases were also run on a real Paper server.
 */
class LocationSearchTest {

    private static LocationSettings settings(Object... kv) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("worlds", List.of("earth"));
        yaml.set("min-distance-from-spawn", 0);
        yaml.set("denied-biomes", List.of());
        for (int i = 0; i < kv.length; i += 2) {
            yaml.set((String) kv[i], kv[i + 1]);
        }
        return LocationSettings.from(yaml);
    }

    private static Result search(FakeWorld world, LocationSettings s, long seed, GenerationGuard guard) {
        return new LocationSearch(List.of(world), s, new Random(seed), guard, Runnable::run, () -> 1_000_000L).start().join();
    }

    private static Result search(FakeWorld world, LocationSettings s, long seed) {
        return search(world, s, seed, new GenerationGuard());
    }

    /** A map of 4 by 2 region files of flat ground at y=70 somewhere far from the origin. */
    private static FakeWorld earthMap() {
        FakeWorld world = new FakeWorld();
        world.store(3200, 1600, 3200 + 127, 1600 + 63, Terrain.flat(70));
        return world;
    }

    private static boolean onMap(Result r) {
        return r.place().x() >= 3200 * 16 && r.place().x() < (3200 + 128) * 16 && r.place().z() >= 1600 * 16 && r.place().z() < (1600 + 64) * 16;
    }

    // ---------------------------------------------------------------- the reported bug

    @Test
    void anEmptyChunkIsNeverReportedAsAHeightProblem() {
        // every chunk exists and is empty, as in a void world
        FakeWorld world = new FakeWorld();
        world.store(0, 0, 63, 63, Terrain.EMPTY);
        for (int[] limits : new int[][] {{50, 200}, {0, 319}, {-64, 319}, {-2000, 4000}}) {
            Result result = search(world, settings("min-y", limits[0], "max-y", limits[1]), 5);
            assertFalse(result.success(), "nothing may be accepted in a world without ground");
            int empty = result.rejects().getOrDefault(Reject.EMPTY_CHUNK, 0);
            assertTrue(empty >= 1, "limits " + limits[0] + ".." + limits[1] + ": " + result.rejects());
            // once a region file is known to hold nothing, it is not loaded again and again
            assertEquals(60, empty + result.rejects().getOrDefault(Reject.KNOWN_EMPTY, 0), result.rejects().toString());
            assertNull(result.rejects().get(Reject.TOO_LOW), "an empty column is not 'too low'");
            assertNull(result.rejects().get(Reject.TOO_HIGH));
            world.memory.clear();
        }
    }

    @Test
    void emptyChunkSamplesSayExactlyWhatWasFound() {
        FakeWorld world = new FakeWorld();
        world.store(0, 0, 511, 511, Terrain.EMPTY);
        Result result = search(world, settings("min-y", 0, "max-y", 319), 5);
        assertTrue(result.rejects().get(Reject.EMPTY_CHUNK) > LocationSearch.MAX_SAMPLES, result.rejects().toString());
        assertEquals(LocationSearch.MAX_SAMPLES, result.samples().size(), "a bounded number of examples, however many places failed");
        TerrainSample sample = result.samples().get(0);
        assertTrue(sample.empty());
        assertFalse(sample.heightmapWrong(), "the heightmap is right: it says the column is empty");
        assertEquals("earth", sample.world());
        assertEquals(Material.AIR, sample.atSurface());
        assertTrue(sample.existedBefore());
        assertFalse(sample.generatedNow());
        String text = sample.describe();
        for (String part : List.of("earth x=", "EMPTY_CHUNK", "scanned=none", "no-leaves=none", "allowed Y 0..319", "world Y -64..319",
                "surface=AIR", "existed on disk")) {
            assertTrue(text.contains(part), "missing '" + part + "' in: " + text);
        }
    }

    @Test
    void aMapInsideAHugeEmptyWorldIsFoundWithoutGeneratingAnything() {
        // production: default world border (58 million blocks wide), no bounds, the map is a tiny part of it
        for (long seed = 0; seed < 40; seed++) {
            FakeWorld world = earthMap();
            Result result = search(world, settings(), seed);
            assertTrue(result.success(), "seed " + seed + ": " + result.rejects());
            assertTrue(onMap(result), "seed " + seed);
            assertEquals(71, result.place().y(), "standing on the ground at y=70");
            assertEquals(0, world.generations, "generate-chunks is off: nothing is generated");
            assertTrue(result.attempts() <= 4, "a filled map gives its two places to choose from in a few tries: " + result.attempts());
            assertEquals(2, result.pool().size(), "two ordinary places to choose from");
            assertTrue(world.inMemory.isEmpty(), "no chunk stays loaded after the search");
        }
    }

    @Test
    void strayRegionsLeftByEarlierGenerationDoNotHideTheMap() {
        // 400 strays (what version 1.0.0 left behind with generate-chunks on) against 8 real region files
        int found = 0;
        int totalAttempts = 0;
        for (long seed = 0; seed < 30; seed++) {
            FakeWorld world = earthMap();
            Random scatter = new Random(seed);
            for (int i = 0; i < 400; i++) {
                world.stray(scatter.nextInt(3_000_000) - 1_500_000, scatter.nextInt(3_000_000) - 1_500_000);
            }
            Result first = search(world, settings(), seed);
            if (first.success()) {
                found++;
                assertTrue(onMap(first));
                totalAttempts += first.attempts();
                // what the first search learned makes the next ones immediate
                Result second = search(world, settings(), seed + 1000);
                assertTrue(second.success() && onMap(second));
                assertTrue(second.attempts() <= 6, "second search took " + second.attempts() + " attempts");
            }
            assertEquals(0, world.generations);
            assertTrue(world.inMemory.isEmpty());
        }
        assertEquals(30, found, "the map must be found in every run");
        assertTrue(totalAttempts / 30.0 < 25, "average attempts " + totalAttempts / 30.0);
    }

    @Test
    void enablingGenerationInAVoidWorldStopsByItselfAndStillFindsTheMap() {
        // the reported second step: generate-chunks: true in a world whose generator creates nothing
        FakeWorld world = earthMap();
        GenerationGuard guard = new GenerationGuard();
        LocationSettings s = settings("generate-chunks", true);
        int generatedTotal = 0;
        for (long seed = 0; seed < 20; seed++) {
            Result result = search(world, s, seed, guard);
            assertTrue(result.success(), "seed " + seed + ": " + result.rejects());
            assertTrue(onMap(result), "a market never opens in an empty generated chunk");
            assertTrue(result.newChunks() <= s.maxNewChunks());
            generatedTotal = world.generations;
        }
        assertTrue(guard.blocked("earth", 1_000_000L), "generation is switched off for this world after a few empty results");
        assertTrue(generatedTotal <= 3 * 4 + 16, "20 searches generated " + generatedTotal + " chunks; version 1.0.0 created up to 240 per search");
        // without limits new chunks are only requested next to existing terrain, never scattered over the world
        for (long k : world.generated) {
            int cx = (int) (k >> 32);
            int cz = (int) k;
            assertTrue(cx >= 3200 - 34 && cx <= 3200 + 127 + 34 && cz >= 1600 - 34 && cz <= 1600 + 63 + 34,
                    "a chunk was generated far from the map: " + cx + "," + cz);
        }
    }

    @Test
    void theGuardExplainsItselfAndRecoversLater() {
        FakeWorld world = new FakeWorld();
        world.areaDefined = true;
        world.area = new Area(0, 4000, 0, 4000);
        GenerationGuard guard = new GenerationGuard();
        Result result = search(world, settings("generate-chunks", true), 3, guard);
        assertFalse(result.success());
        assertTrue(result.notes().stream().anyMatch(n -> n.contains("generator creates no terrain")), result.notes().toString());
        assertTrue(result.newChunks() <= 12, "three empty candidates are enough to stop: " + result.newChunks());
        assertTrue(result.samples().get(0).generatedNow(), "the example says the chunk was generated by the search");
        assertTrue(result.samples().get(0).describe().contains("GENERATED BY THIS SEARCH"));
        assertTrue(guard.blocked("earth", 1_000_000L));
        assertFalse(guard.blocked("earth", 1_000_000L + GenerationGuard.BLOCK_MILLIS + 1), "tried again after half an hour");
        assertFalse(guard.blocked("another_world", 1_000_000L));
    }

    // ---------------------------------------------------------------- chunks: stored, unloaded, new, unfinished

    @Test
    void storedButUnloadedChunksAreUsed() {
        FakeWorld world = earthMap();
        assertTrue(world.inMemory.isEmpty(), "nothing is loaded before the search");
        Result result = search(world, settings(), 9);
        assertTrue(result.success());
        assertTrue(world.loads >= 1 && world.loads <= 4, "only the few chunks of the candidate were loaded: " + world.loads);
        assertEquals(0, world.generations);
    }

    @Test
    void aGeneratorThatCreatesRealTerrainMayExtendTheMapInsideTheDefinedArea() {
        // a custom Earth generator: every new chunk has ground. Staff defined the area, nothing is stored yet.
        FakeWorld world = new FakeWorld();
        world.generator = (cx, cz) -> Terrain.flat(64 + Math.floorMod(cx + cz, 3));
        world.areaDefined = true;
        world.area = new Area(-20_000, 20_000, -10_000, 10_000);
        LocationSettings s = settings("generate-chunks", true, "max-height-difference", 3);
        GenerationGuard guard = new GenerationGuard();
        Result result = search(world, s, 4, guard);
        assertTrue(result.success(), result.rejects().toString());
        assertTrue(world.area.contains(result.place().x(), result.place().z()));
        assertTrue(result.newChunks() >= 1 && result.newChunks() <= s.maxNewChunks());
        assertFalse(guard.blocked("earth", 1_000_000L), "real terrain was generated: generation stays allowed");
        assertTrue(world.inMemory.isEmpty());
    }

    @Test
    void generationIsLimitedPerSearch() {
        // a generator whose terrain is never acceptable (water level below the limits) must not run away
        FakeWorld world = new FakeWorld();
        world.generator = (cx, cz) -> Terrain.flat(10);
        world.areaDefined = true;
        world.area = new Area(0, 100_000, 0, 100_000);
        LocationSettings s = settings("generate-chunks", true, "max-new-chunks-per-search", 8, "max-attempts", 200);
        Result result = search(world, s, 2);
        assertFalse(result.success());
        assertTrue(world.generations <= 8, "generated " + world.generations + " chunks with a limit of 8");
        assertTrue(result.rejects().getOrDefault(Reject.TOO_LOW, 0) >= 1);
        assertTrue(result.rejects().getOrDefault(Reject.NOT_GENERATED, 0) > 100, "after the limit, new chunks are simply refused");
    }

    @Test
    void withoutGenerationMissingChunksAreRefusedAndNeverCreated() {
        FakeWorld world = new FakeWorld();
        world.areaDefined = true;
        world.area = new Area(0, 4000, 0, 4000);
        Result result = search(world, settings(), 6);
        assertFalse(result.success());
        assertEquals(60, result.rejects().get(Reject.NOT_GENERATED));
        assertEquals(0, world.loads, "nothing is even loaded when the world stores no terrain");
        assertEquals(0, world.generations);
        assertTrue(result.notes().stream().anyMatch(n -> n.contains("stores no terrain inside the search area")), result.notes().toString());
    }

    @Test
    void unfinishedChunksAreToldApartFromMissingAndEmptyOnes() {
        FakeWorld world = new FakeWorld();
        for (int cx = 0; cx < 32; cx++) {
            for (int cz = 0; cz < 32; cz++) {
                world.stored.put(FakeWorld.key(cx, cz), Stored.UNFINISHED);
            }
        }
        Result off = search(world, settings("max-attempts", 10), 1);
        assertFalse(off.success());
        assertTrue(off.rejects().getOrDefault(Reject.UNFINISHED_CHUNK, 0) >= 1, off.rejects().toString());
        assertNull(off.rejects().get(Reject.EMPTY_CHUNK));
        assertEquals(0, world.generations);
        assertTrue(world.memory.unfinishedCount() >= 1, "the chunks are remembered as unfinished");
        assertTrue(off.rejects().getOrDefault(Reject.UNFINISHED_CHUNK, 0) <= 10);
        // with generation allowed and a generator that creates terrain, they are finished and used
        world.memory.clear();
        world.generator = (cx, cz) -> Terrain.flat(80);
        Result on = search(world, settings("generate-chunks", true), 1);
        assertTrue(on.success(), on.rejects().toString());
        assertEquals(81, on.place().y());
    }

    @Test
    void aChunkThatIsNotInMemoryIsNeverMistakenForEmptyTerrain() {
        FakeWorld world = earthMap();
        world.loadsLie = true;
        Result result = search(world, settings("max-attempts", 10), 3);
        assertFalse(result.success());
        assertEquals(10, result.rejects().get(Reject.CHUNK_NOT_LOADED), result.rejects().toString());
        assertNull(result.rejects().get(Reject.EMPTY_CHUNK));
        assertEquals(0, world.memory.poorCount(), "nothing is learned from a chunk that could not be read");
    }

    @Test
    void theSearchWorksWithoutReadableRegionFiles() {
        // other storage formats: fall back to asking the server chunk by chunk, inside a defined area
        FakeWorld world = new FakeWorld();
        world.indexAvailable = false;
        world.store(0, 0, 40, 40, Terrain.flat(66));
        world.areaDefined = true;
        world.area = new Area(100, 500, 100, 500);
        Result result = search(world, settings(), 8);
        assertTrue(result.success());
        assertEquals(67, result.place().y());
        assertEquals(0, world.headerReads);
    }

    @Test
    void aNormalWorldFullOfUnfinishedChunkRingsStillGivesAPlace() {
        // found on the test server: around every generated area a normal world stores a wide ring of unfinished
        // chunks, so most stored chunks cannot be used without generation
        int found = 0;
        int attempts = 0;
        for (long seed = 0; seed < 30; seed++) {
            FakeWorld world = new FakeWorld();
            world.areaDefined = true;
            world.area = new Area(-400, 400, -400, 400);
            for (int cx = -25; cx <= 24; cx++) {
                for (int cz = -25; cz <= 24; cz++) {
                    world.stored.put(FakeWorld.key(cx, cz), Stored.UNFINISHED);
                    world.terrain.put(FakeWorld.key(cx, cz), Terrain.EMPTY);
                }
            }
            // three small finished areas: about a tenth of what is stored
            world.store(-6, -6, 5, 5, Terrain.flat(68));
            world.store(12, -20, 17, -15, Terrain.flat(72));
            world.store(-22, 10, -17, 15, Terrain.flat(64));
            Result first = search(world, settings("max-attempts", 120), seed);
            if (first.success()) {
                found++;
                attempts += first.attempts();
            }
            assertEquals(0, world.generations, "generate-chunks is off");
            // the next searches use what was learned
            Result second = search(world, settings("max-attempts", 120), seed + 500);
            assertTrue(second.success(), "seed " + seed + ": " + second.rejects());
            assertTrue(second.attempts() <= 40, "second search took " + second.attempts());
        }
        assertEquals(30, found);
        assertTrue(attempts / 30.0 < 45, "average attempts of a first search: " + attempts / 30.0);
    }

    @Test
    void onAHealthyMapPlacesAreSpreadOverTheWholeMap() {
        // what is learned must not make markets cluster around earlier ones
        FakeWorld world = earthMap();
        int[] perRegion = new int[8];
        for (long seed = 0; seed < 800; seed++) {
            Result result = search(world, settings(), seed);
            assertTrue(result.success());
            int rx = (result.place().x() - 3200 * 16) / 512;
            int rz = (result.place().z() - 1600 * 16) / 512;
            perRegion[rz * 4 + rx]++;
        }
        for (int count : perRegion) {
            assertTrue(count > 60 && count < 140, "800 places over 8 region files should be about 100 each: " + Arrays.toString(perRegion));
        }
        assertTrue(world.memory.waste() < 0.01, "nothing was wasted, so the search never leaned on known places");
    }

    // ---------------------------------------------------------------- heightmaps that lie

    @Test
    void wrongStoredHeightmapsDoNotHideOrMoveTheGround() {
        for (Heightmaps mode : new Heightmaps[] {Heightmaps.ALL_ZERO, Heightmaps.STALE_LOW, Heightmaps.STALE_HIGH}) {
            FakeWorld world = earthMap();
            world.heightmaps = mode;
            Result result = search(world, settings(), 11);
            assertTrue(result.success(), mode + ": " + result.rejects());
            assertEquals(71, result.place().y(), mode + ": the real surface is at y=70 whatever the heightmap says");
            assertTrue(result.heightmapCorrections() > 0, mode + ": the mismatch is counted for the diagnostics");
        }
    }

    @Test
    void allZeroHeightmapsOverRealTerrainAreNotCalledEmpty() {
        // exactly what a map written by an external tool can look like: blocks are there, heightmaps say "nothing"
        FakeWorld world = earthMap();
        world.heightmaps = Heightmaps.ALL_ZERO;
        world.load(3200, 1600, false);
        SurfaceReader reader = new SurfaceReader(world, 64);
        int x = 3200 * 16 + 5;
        int z = 1600 * 16 + 5;
        assertEquals(-65, world.heightmap(RawTerrain.Heightmap.MOTION_BLOCKING_NO_LEAVES, x, z), "the stored heightmap says: empty");
        assertEquals(70, reader.surfaceY(x, z));
        assertEquals(70, reader.topY(x, z));
        assertEquals(1, reader.corrected());
        TerrainSample sample = TerrainSample.take("earth", world, new SurfaceReader(world, 8), x, z, null, settings(), true, false);
        assertTrue(sample.heightmapWrong());
        assertTrue(sample.describe().contains("STORED HEIGHTMAP DOES NOT MATCH THE BLOCKS"), sample.describe());
    }

    @Test
    void columnScansAreBounded() {
        FakeWorld world = earthMap();
        world.heightmaps = Heightmaps.ALL_ZERO;
        world.load(3200, 1600, false);
        SurfaceReader reader = new SurfaceReader(world, 3);
        for (int i = 0; i < 10; i++) {
            reader.surfaceY(3200 * 16 + i, 1600 * 16);
        }
        assertEquals(3, reader.scans());
        assertTrue(reader.exhausted(), "more scans were needed than allowed: the candidate is refused, not guessed");
    }

    @Test
    void aCorrectHeightmapCostsNoScan() {
        FakeWorld world = earthMap();
        world.load(3200, 1600, false);
        SurfaceReader reader = new SurfaceReader(world, 64);
        for (int i = 0; i < 16; i++) {
            assertEquals(70, reader.surfaceY(3200 * 16 + i, 1600 * 16 + i));
        }
        assertEquals(0, reader.scans());
        assertEquals(0, reader.corrected());
    }

    // ---------------------------------------------------------------- limits and protection still apply

    @Test
    void groundBelowOrAboveTheConfiguredLimitsIsRefusedWithTheRightReason() {
        FakeWorld low = new FakeWorld();
        low.store(0, 0, 63, 63, Terrain.flat(30));
        Result tooLow = search(low, settings("min-y", 50, "max-y", 200), 1);
        assertEquals(60, tooLow.rejects().get(Reject.TOO_LOW));
        assertEquals(30, tooLow.samples().get(0).scannedSurface(), "the example shows the real ground height");
        assertTrue(tooLow.samples().get(0).describe().contains("allowed Y 50..200"));
        assertTrue(search(low, settings("min-y", 0, "max-y", 319), 1).success(), "here the limits really are the cause, and changing them helps");

        FakeWorld high = new FakeWorld();
        high.store(0, 0, 63, 63, Terrain.flat(250));
        assertEquals(60, search(high, settings("min-y", 50, "max-y", 200), 1).rejects().get(Reject.TOO_HIGH));
        FakeWorld ceiling = new FakeWorld();
        ceiling.store(0, 0, 63, 63, Terrain.flat(317));
        assertEquals(60, search(ceiling, settings("min-y", 0, "max-y", 319), 1).rejects().get(Reject.TOO_HIGH), "no headroom below the build limit");
    }

    @Test
    void landsAndWorldGuardAreCheckedBeforeAnyChunkIsLoaded() {
        FakeWorld world = earthMap();
        int x1 = 3200 * 16;
        int z1 = 1600 * 16;
        // everything claimed
        world.protectedRectangles.add(new int[] {x1 - 100, x1 + 128 * 16 + 100, z1 - 100, z1 + 64 * 16 + 100, 0});
        Result claimed = search(world, settings(), 2);
        assertFalse(claimed.success());
        assertEquals(60, claimed.rejects().get(Reject.CLAIMED));
        assertEquals(0, world.loads, "a claimed place costs no chunk load");
        // the western half is a WorldGuard region: every market is outside it and its buffer
        world.protectedRectangles.clear();
        world.protectedRectangles.add(new int[] {x1 - 100, x1 + 64 * 16, z1 - 100, z1 + 64 * 16 + 100, 1});
        for (long seed = 0; seed < 25; seed++) {
            Result result = search(world, settings(), seed);
            assertTrue(result.success(), result.rejects().toString());
            assertTrue(result.place().x() > x1 + 64 * 16 + 19, "inside the protected half or its buffer: x=" + result.place().x());
        }
    }

    @Test
    void theSearchAreaIsRespected() {
        FakeWorld world = earthMap();
        int x1 = 3200 * 16;
        int z1 = 1600 * 16;
        world.areaDefined = true;
        world.area = new Area(x1 + 300, x1 + 700, z1 + 200, z1 + 500);
        for (long seed = 0; seed < 25; seed++) {
            Result result = search(world, settings(), seed);
            assertTrue(result.success());
            assertTrue(world.area.contains(result.place().x(), result.place().z()));
        }
        // an area that misses the map completely: a clear note instead of sixty silent failures
        world.area = new Area(0, 4000, 0, 4000);
        world.memory.clear();
        world.loads = 0;
        Result miss = search(world, settings(), 1);
        assertFalse(miss.success());
        assertTrue(miss.notes().stream().anyMatch(n -> n.contains("stores no terrain inside the search area")));
        assertEquals(0, world.loads);
    }

    @Test
    void theWholeMarketAreaMustHaveGround() {
        // ground everywhere except a hole down to the void next to the centre
        FakeWorld world = new FakeWorld();
        world.store(0, 0, 3, 3, Terrain.flat(70));
        world.terrain.put(FakeWorld.key(1, 1), Terrain.EMPTY);
        world.areaDefined = true;
        world.area = new Area(13, 34, 13, 34);
        Result result = search(world, settings("max-attempts", 40), 3);
        assertFalse(result.success(), "every candidate here touches the empty chunk");
        assertTrue(result.rejects().get(Reject.EMPTY_CHUNK) >= 1, result.rejects().toString());
        assertEquals(40, result.rejects().get(Reject.EMPTY_CHUNK) + result.rejects().getOrDefault(Reject.KNOWN_EMPTY, 0));
    }

    // ---------------------------------------------------------------- configuration

    @Test
    void invalidLocationSettingsAreReportedAndReplacedBySafeValues() {
        LocationSettings reversed = settings("min-y", 300, "max-y", 100);
        assertEquals(50, reversed.minY());
        assertEquals(200, reversed.maxY());
        assertTrue(reversed.problems().stream().anyMatch(p -> p.contains("min-y")), reversed.problems().toString());

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("worlds", List.of());
        yaml.set("bounds.earth.min-x", 500);
        yaml.set("bounds.earth.max-x", -500);
        yaml.set("bounds.earth.min-z", 0);
        yaml.set("bounds.earth.max-z", 100);
        yaml.set("exclusions", List.of(Map.of("name", "broken")));
        yaml.set("max-new-chunks-per-search", 100_000);
        LocationSettings broken = LocationSettings.from(yaml);
        assertEquals(List.of("world"), broken.worlds());
        assertTrue(broken.bounds().isEmpty(), "a reversed rectangle is not used");
        assertEquals(256, broken.maxNewChunks(), "generation per search is capped");
        assertEquals(3, broken.problems().size(), broken.problems().toString());
        assertFalse(broken.generateChunks(), "generation is off unless switched on");
        assertTrue(settings().problems().isEmpty());
    }

    @Test
    void noLoadedWorldIsReportedAsSuch() {
        Result result = new LocationSearch(List.of(), settings(), new Random(1), new GenerationGuard(), Runnable::run, () -> 0L).start().join();
        assertFalse(result.success());
        assertEquals(1, result.rejects().get(Reject.WORLD_MISSING));
    }

    // ---------------------------------------------------------------- region files

    @Test
    void regionFileNamesAndTablesAreRead() throws Exception {
        assertEquals(new Region(-3, 12), RegionIndex.parse("r.-3.12.mca"));
        assertEquals(new Region(0, 0), RegionIndex.parse("r.0.0.mca"));
        for (String bad : List.of("r.1.2.mcc", "r.1.mca", "region.1.2.mca", "r.a.b.mca", "r.1.2.mca.tmp", "r.99999999.1.mca")) {
            assertNull(RegionIndex.parse(bad), bad);
        }
        assertEquals(new Area(-1536, -1025, 6144, 6655), new Region(-3, 12).blocks());
        assertEquals(new Region(-1, 0), Region.ofBlock(-1, 511));
        assertEquals(new Region(40, 40), Region.ofChunk(1310, 1299));

        Path dir = Files.createTempDirectory("bm-regions");
        byte[] table = new byte[8192];
        // chunk (5, 2) of the region: entry 2 * 32 + 5, a sector offset and a sector count
        table[(2 * 32 + 5) * 4 + 2] = 2;
        table[(2 * 32 + 5) * 4 + 3] = 1;
        table[1023 * 4 + 3] = 1;
        byte[] withChunks = new byte[8192 + 4096];
        System.arraycopy(table, 0, withChunks, 0, 8192);
        Files.write(dir.resolve("r.7.-2.mca"), withChunks);
        Files.write(dir.resolve("r.8.-2.mca"), new byte[8192]);
        Files.write(dir.resolve("r.9.-2.mca"), new byte[0]);
        Files.write(dir.resolve("notes.txt"), new byte[20_000]);
        RegionIndex index = RegionIndex.scan(dir, 42);
        assertEquals(1, index.size(), "a region file without chunk data and other files are ignored");
        assertTrue(index.has(new Region(7, -2)));
        assertEquals(new Area(3584, 4095, -1024, -513), index.bounds());
        assertEquals(1, index.within(new Area(4000, 5000, -600, 0)).size());
        assertTrue(index.within(new Area(0, 3000, 0, 100)).isEmpty());
        BitSet stored = RegionIndex.readHeader(index.file(new Region(7, -2)));
        assertEquals(2, stored.cardinality());
        assertTrue(stored.get(RegionIndex.bit(7 * 32 + 5, -2 * 32 + 2)));
        assertTrue(stored.get(1023));
        assertTrue(RegionIndex.readHeader(dir.resolve("r.9.-2.mca")).isEmpty(), "a truncated file stores nothing");
        assertNull(RegionIndex.of(List.of(), dir, 0).bounds());
    }

    @Test
    void whatWasLearnedAboutRegionsIsBoundedAndExpires() {
        TerrainMemory memory = new TerrainMemory();
        Region a = new Region(1, 1);
        memory.strike(a, 1000);
        memory.strike(a, 1000);
        assertFalse(memory.isPoor(a, 2000), "one or two bad picks do not write a region off");
        memory.strike(a, 1000);
        assertTrue(memory.isPoor(a, 2000));
        assertFalse(memory.isPoor(a, 1000 + TerrainMemory.POOR_MILLIS), "tried again after a few hours");
        memory.good(a);
        for (int i = 0; i < 10; i++) {
            memory.strike(a, 5000);
        }
        memory.poor(a, 5000);
        assertFalse(memory.isPoor(a, 5001), "a region where real ground was found stays usable");
        assertTrue(memory.isGood(a));
        for (int i = 0; i < 10_000; i++) {
            memory.good(new Region(i, 0));
            memory.poor(new Region(i, 5), 0);
        }
        assertEquals(4096, memory.goodCount());
        assertNotNull(memory.randomGood(new Random(1)));
        assertNull(new TerrainMemory().randomGood(new Random(1)));
        // single chunks
        memory.unfinished(7, -3);
        assertTrue(memory.isUnfinished(7, -3));
        memory.finished(7, -3);
        assertFalse(memory.isUnfinished(7, -3), "a chunk that loaded as finished is finished");
        long key = TerrainMemory.chunkKey(-120_000, 99_999);
        assertEquals(-120_000, TerrainMemory.chunkX(key));
        assertEquals(99_999, TerrainMemory.chunkZ(key));
        for (int i = 0; i < 50_000; i++) {
            memory.finished(i, 1);
            memory.unfinished(i, 2);
        }
        assertEquals(4096, memory.finishedCount());
        assertEquals(32_768, memory.unfinishedCount());
        // how much the search leans on what it knows
        TerrainMemory fresh = new TerrainMemory();
        assertEquals(0.0, fresh.waste());
        for (int i = 0; i < 30; i++) {
            fresh.miss();
        }
        assertTrue(fresh.waste() > 0.9);
        for (int i = 0; i < 30; i++) {
            fresh.hit();
        }
        assertTrue(fresh.waste() < 0.05, "on a healthy map the search goes back to picking anywhere");
    }
}
