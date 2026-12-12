package com.cuffcl.blackmarket.location;

import com.cuffcl.blackmarket.location.LocationSettings.Area;
import com.cuffcl.blackmarket.location.LocationSettings.Exclusion;
import com.cuffcl.blackmarket.location.RegionIndex.Region;
import com.cuffcl.blackmarket.location.TerrainValidator.Reject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Finds a safe, unclaimed place for the market on the server. The decisions are made by
 * {@link LocationSearch}; this class connects it to the real worlds:
 *
 * <ul>
 *   <li>which terrain exists is read from the world's region files, off the server thread, and cached
 *       for ten minutes, so no chunk is loaded just to find out whether it exists;</li>
 *   <li>chunks are loaded asynchronously and only generated when {@code generate-chunks} allows it;</li>
 *   <li>block and heightmap reads never load a chunk;</li>
 *   <li>no chunk is kept loaded.</li>
 * </ul>
 */
public final class LocationFinder {
    private static final long INDEX_MILLIS = 10 * 60_000L;
    private static final long DETAIL_LOG_MILLIS = 30 * 60_000L;
    private static final BitSet NOTHING = new BitSet(0);

    /** The chosen place. {@code biome} and {@code weight} are null for a place staff chose by hand. */
    public record Found(World world, int x, int y, int z, String biome, SpawnWeights.Weight weight) {
        public Location location() {
            return new Location(world, x + 0.5, y, z + 0.5);
        }
    }

    /** A safe place the search found and weighed. */
    public record Candidate(String world, int x, int y, int z, String biome, SpawnWeights.Weight weight) {
    }

    public record SearchResult(Found found, int attempts, Map<Reject, Integer> rejects, long millis, List<TerrainSample> samples,
                               int newChunks, int heightmapCorrections, List<String> notes, List<Candidate> pool,
                               boolean lowWeightPostponed) {
        public boolean success() {
            return found != null;
        }

        public String summary() {
            return (success() ? "found " + found.world().getName() + " " + found.x() + "," + found.y() + "," + found.z()
                    + (found.weight() == null ? "" : " (weight " + SpawnWeights.fmt(found.weight().value()) + ", chosen from " + pool.size()
                    + " safe place" + (pool.size() == 1 ? "" : "s") + ")")
                    : lowWeightPostponed ? "postponed: only low-weight places" : "no safe place") + " after " + attempts + " attempts in "
                    + millis + " ms; rejected: " + rejects + (newChunks > 0 ? "; new chunks generated: " + newChunks : "");
        }
    }

    private final Plugin plugin;
    private final Supplier<LocationSettings> settings;
    private final Supplier<List<ProtectionCheck>> protections;
    private final Random random;
    private final GenerationGuard guard = new GenerationGuard();
    private final Map<String, WorldTerrain> terrains = new HashMap<>();
    private volatile SearchResult last;
    private long lastDetailLog;
    /** The last market places, newest first. Loaded from the database at startup. */
    private final List<SpawnWeights.RecentSpot> recent = new ArrayList<>();

    public LocationFinder(Plugin plugin, Supplier<LocationSettings> settings, Supplier<List<ProtectionCheck>> protections,
                          Random random) {
        this.plugin = plugin;
        this.settings = settings;
        this.protections = protections;
        this.random = random;
    }

    public SearchResult last() {
        return last;
    }

    /** Replaces the list of recent market places (newest first). */
    public void recent(List<SpawnWeights.RecentSpot> spots) {
        recent.clear();
        recent.addAll(spots);
    }

    /** Remembers a new market place. */
    public void recordSpawn(String world, int x, int z, long at) {
        recent.add(0, new SpawnWeights.RecentSpot(world, x, z, at));
        while (recent.size() > 100) {
            recent.remove(recent.size() - 1);
        }
    }

    public List<SpawnWeights.RecentSpot> recent() {
        return List.copyOf(recent);
    }

    /** The weight a place would get right now, for staff. */
    public SpawnWeights.Weight weigh(String world, int x, int z, String biome, double snowShare) {
        return settings.get().weights().evaluate(world, x, z, biome, snowShare, recent);
    }

    // ---------------------------------------------------------------- search

    /** Starts a search. The future completes on the server thread. */
    public CompletableFuture<SearchResult> find() {
        return find(true);
    }

    /**
     * Starts a search.
     *
     * @param acceptLowWeight false lets {@code selection.fallback: POSTPONE} postpone when only low-weight places are found
     */
    public CompletableFuture<SearchResult> find(boolean acceptLowWeight) {
        LocationSettings s = settings.get();
        List<SpawnWeights.RecentSpot> recentNow = List.copyOf(recent);
        List<WorldTerrain> worlds = new ArrayList<>();
        for (String name : s.worlds()) {
            World world = Bukkit.getWorld(name);
            if (world != null) {
                worlds.add(terrain(world, s));
            }
        }
        CompletableFuture<SearchResult> out = new CompletableFuture<>();
        List<CompletableFuture<Void>> ready = new ArrayList<>();
        for (WorldTerrain terrain : worlds) {
            ready.add(terrain.refreshIndex());
        }
        CompletableFuture.allOf(ready.toArray(CompletableFuture[]::new)).whenComplete((v, error) -> onMain(() -> {
            List<SearchWorld> list = new ArrayList<>(worlds);
            new LocationSearch(list, s, random, guard, task -> {
                if (plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(plugin, task);
                }
            }, System::currentTimeMillis, recentNow, acceptLowWeight).start().whenComplete((result, failure) -> onMain(() -> {
                SearchResult converted;
                if (failure != null || result == null) {
                    plugin.getLogger().log(Level.WARNING, "Location search failed", failure);
                    converted = new SearchResult(null, 0, Map.of(Reject.ERROR, 1), 0, List.of(), 0, 0, List.of(String.valueOf(failure)),
                            List.of(), false);
                } else {
                    LocationSearch.Place p = result.place();
                    Found found = p == null ? null : new Found(((WorldTerrain) p.world()).world, p.x(), p.y(), p.z(), p.biome(), p.weight());
                    List<Candidate> pool = new ArrayList<>();
                    for (LocationSearch.Place c : result.pool()) {
                        pool.add(new Candidate(c.world().name(), c.x(), c.y(), c.z(), c.biome(), c.weight()));
                    }
                    converted = new SearchResult(found, result.attempts(), result.rejects(), result.millis(), result.samples(),
                            result.newChunks(), result.heightmapCorrections(), result.notes(), List.copyOf(pool), result.lowWeightPostponed());
                }
                last = converted;
                out.complete(converted);
            }));
        }));
        return out;
    }

    /**
     * What staff need to understand a failed search: why, with a few measured examples. Never more than
     * about a dozen lines.
     */
    public List<String> explain(SearchResult result) {
        List<String> lines = new ArrayList<>();
        LocationSettings s = settings.get();
        lines.addAll(result.notes());
        int total = Math.max(1, result.attempts());
        int empty = result.rejects().getOrDefault(Reject.EMPTY_CHUNK, 0) + result.rejects().getOrDefault(Reject.KNOWN_EMPTY, 0);
        int missing = result.rejects().getOrDefault(Reject.NOT_GENERATED, 0);
        int unfinished = result.rejects().getOrDefault(Reject.UNFINISHED_CHUNK, 0);
        int low = result.rejects().getOrDefault(Reject.TOO_LOW, 0);
        int high = result.rejects().getOrDefault(Reject.TOO_HIGH, 0);
        if (result.rejects().containsKey(Reject.WORLD_MISSING)) {
            lines.add("None of the worlds in location.worlds " + s.worlds() + " is loaded. Loaded worlds: " + worldNames() + ".");
        }
        if (empty * 2 > total) {
            lines.add(empty + " of " + result.attempts() + " places had no ground at all (empty chunks). This is not a height limit:"
                    + " there is no terrain there. Either the search reaches beyond the map, or " + s.worlds()
                    + " is not the map world (loaded worlds: " + worldNames() + ").");
        }
        if (missing * 2 > total) {
            lines.add(missing + " of " + result.attempts() + " places are not stored on disk and were not generated"
                    + (s.generateChunks() ? " (generation is limited or switched off for this world, see below)." : " (generate-chunks is off)."));
        }
        if (unfinished > 0) {
            lines.add(unfinished + " places are stored on disk but are not finished chunks. That is normal at the edge of a map and"
                    + " for leftovers of chunk generation; such regions are remembered and skipped."
                    + (unfinished * 2 > total ? " If your whole map shows up like this, tell the plugin author: the map may have"
                    + " been imported in a form the server has not finished yet." : ""));
        }
        if ((low + high) * 2 > total) {
            lines.add((low + high) + " places have ground outside location.min-y/max-y (" + s.minY() + ".." + s.maxY() + "): " + low
                    + " below, " + high + " above. The examples below show the real ground heights.");
        }
        if (result.heightmapCorrections() > 0) {
            lines.add("Stored heightmaps were wrong for " + result.heightmapCorrections() + " columns; the real surface was read from"
                    + " the blocks instead.");
        }
        for (String name : s.worlds()) {
            World world = Bukkit.getWorld(name);
            if (world != null) {
                lines.add(terrain(world, s).overview());
            }
        }
        for (TerrainSample sample : result.samples()) {
            lines.add("example: " + sample.describe());
        }
        int zero = result.rejects().getOrDefault(Reject.WEIGHT_ZERO, 0);
        if (zero > 0) {
            lines.add(zero + " safe places had spawn weight 0 (a biome rule, weighted area or recent-market weight set to 0).");
        }
        for (Candidate c : result.pool()) {
            boolean chosen = result.found() != null && c.x() == result.found().x() && c.z() == result.found().z();
            lines.add((chosen ? "CHOSEN " : "safe place ") + c.world() + " " + c.x() + "," + c.y() + "," + c.z() + " biome " + c.biome()
                    + " weight " + c.weight().describe());
        }
        return lines;
    }

    /**
     * A spawn preview: runs {@code runs} searches one after another and reports where markets would go, by
     * spawn rule and by north-south band, next to where the safe places were found. Opens no market.
     */
    public CompletableFuture<List<String>> sample(int runs) {
        CompletableFuture<List<String>> out = new CompletableFuture<>();
        List<SearchResult> results = new ArrayList<>();
        sampleNext(runs, results, out);
        return out;
    }

    private void sampleNext(int runs, List<SearchResult> results, CompletableFuture<List<String>> out) {
        if (results.size() >= runs || !plugin.isEnabled()) {
            out.complete(summarize(results));
            return;
        }
        find(true).whenComplete((r, e) -> onMain(() -> {
            if (r != null) {
                results.add(r);
            }
            sampleNext(runs, results, out);
        }));
    }

    /** "snowy biome ('*snow*')" -> "snowy biome". */
    static String category(SpawnWeights.Weight w) {
        String rule = w.climateRule();
        int cut = rule.indexOf(" (");
        return cut > 0 ? rule.substring(0, cut) : rule;
    }

    private List<String> summarize(List<SearchResult> results) {
        List<String> lines = new ArrayList<>();
        Map<String, Integer> chosen = new TreeMap<>();
        Map<String, Integer> found = new TreeMap<>();
        Map<String, Integer> areas = new TreeMap<>();
        List<Found> places = new ArrayList<>();
        int failed = 0;
        int attempts = 0;
        long millis = 0;
        for (SearchResult r : results) {
            attempts += r.attempts();
            millis += r.millis();
            for (Candidate c : r.pool()) {
                found.merge(category(c.weight()), 1, Integer::sum);
            }
            if (r.found() == null || r.found().weight() == null) {
                failed++;
                continue;
            }
            places.add(r.found());
            chosen.merge(category(r.found().weight()), 1, Integer::sum);
            areas.merge(r.found().weight().areaRule(), 1, Integer::sum);
        }
        lines.add(results.size() + " searches: " + places.size() + " found a place, " + failed + " did not; " + attempts + " places examined in "
                + millis + " ms");
        lines.add("Safe places found, by climate rule: " + found);
        lines.add("Places chosen, by climate rule: " + chosen);
        lines.add("Places chosen, by weighted area: " + areas);
        if (!places.isEmpty()) {
            // the bands span the configured search area, or else the z range of all safe places found
            // (the land of the map; stray region files far away would stretch a band of the whole world)
            World world = places.get(0).world();
            LocationSettings s = settings.get();
            Area map = s.bounds().get(world.getName());
            if (map == null) {
                int minZ = Integer.MAX_VALUE;
                int maxZ = Integer.MIN_VALUE;
                for (SearchResult r : results) {
                    for (Candidate c : r.pool()) {
                        if (c.world().equals(world.getName())) {
                            minZ = Math.min(minZ, c.z());
                            maxZ = Math.max(maxZ, c.z());
                        }
                    }
                }
                map = minZ <= maxZ ? new Area(0, 0, minZ, maxZ) : null;
            }
            if (map != null) {
                int bands = 6;
                int[] count = new int[bands];
                for (Found f : places) {
                    int band = (int) Math.floor((double) (f.z() - map.minZ()) * bands / (map.maxZ() - map.minZ() + 1));
                    count[Math.max(0, Math.min(bands - 1, band))]++;
                }
                StringBuilder sb = new StringBuilder("Chosen places from north (low z) to south (high z), in " + bands + " equal bands of z "
                        + map.minZ() + ".." + map.maxZ() + ":");
                for (int i = 0; i < bands; i++) {
                    sb.append(' ').append(count[i]);
                }
                lines.add(sb.toString());
            }
            for (Found f : places) {
                lines.add(f.world().getName() + " " + f.x() + "," + f.y() + "," + f.z() + " biome " + f.biome() + " weight "
                        + f.weight().describe());
            }
        }
        return lines;
    }

    /** True at most once every 30 minutes: the detailed explanation of a failed search goes to the console then. */
    public boolean detailLogDue() {
        long now = System.currentTimeMillis();
        if (now - lastDetailLog < DETAIL_LOG_MILLIS) {
            return false;
        }
        lastDetailLog = now;
        return true;
    }

    // ---------------------------------------------------------------- single positions

    /** Checks one exact position now (its chunks must be loaded). Used by staff tools. */
    public Reject validate(World world, int x, int z) {
        LocationSettings s = settings.get();
        WorldTerrain terrain = terrain(world, s);
        Reject pre = terrain.precheck(x, z);
        if (pre != null) {
            return pre;
        }
        int side = s.footprintRadius() * 2 + 1;
        return TerrainValidator.check(new SurfaceReader(terrain.terrain(), side * side * 2 + 48), x, z, s).reject();
    }

    /**
     * A full report about one position: the world, its generator, what is stored on disk, the heightmaps,
     * the blocks, and the verdict. Loads the chunk if it exists; never generates one.
     */
    public CompletableFuture<List<String>> inspect(World world, int x, int z) {
        LocationSettings s = settings.get();
        WorldTerrain terrain = terrain(world, s);
        CompletableFuture<List<String>> out = new CompletableFuture<>();
        terrain.refreshIndex().whenComplete((v, e) -> onMain(() -> {
            Region region = Region.ofBlock(x, z);
            terrain.header(region).whenComplete((bits, e2) -> onMain(() -> {
                boolean stored = bits != null && bits.get(RegionIndex.bit(x >> 4, z >> 4));
                boolean wasLoaded = world.isChunkLoaded(x >> 4, z >> 4);
                // every chunk the market area touches, loaded without generating anything
                int reach = s.footprintRadius() + 2;
                List<int[]> chunks = new ArrayList<>();
                List<CompletableFuture<Boolean>> loads = new ArrayList<>();
                for (int cx = (x - reach) >> 4; cx <= (x + reach) >> 4; cx++) {
                    for (int cz = (z - reach) >> 4; cz <= (z + reach) >> 4; cz++) {
                        chunks.add(new int[] {cx, cz});
                        loads.add(terrain.load(cx, cz, false));
                    }
                }
                CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).whenComplete((v2, e3) -> onMain(() -> {
                    try {
                        int unavailable = 0;
                        boolean centre = false;
                        for (int i = 0; i < loads.size(); i++) {
                            boolean ok = Boolean.TRUE.equals(loads.get(i).getNow(false));
                            if (!ok) {
                                unavailable++;
                            } else if (chunks.get(i)[0] == x >> 4 && chunks.get(i)[1] == z >> 4) {
                                centre = true;
                            }
                        }
                        List<String> lines = report(terrain, s, x, z, region, bits, stored, wasLoaded, centre);
                        if (unavailable > 0 && centre) {
                            lines.add(lines.size() - 1, unavailable + " of the " + loads.size() + " chunks the market area touches are not stored"
                                    + " as finished chunks; their columns read as empty.");
                        }
                        out.complete(lines);
                    } finally {
                        for (int[] c : chunks) {
                            terrain.release(c[0], c[1]);
                        }
                    }
                }));
            }));
        }));
        return out;
    }

    private List<String> report(WorldTerrain terrain, LocationSettings s, int x, int z, Region region, BitSet bits, boolean stored,
                                boolean wasLoaded, boolean loaded) {
        World world = terrain.world;
        List<String> lines = new ArrayList<>();
        lines.add("World: " + world.getName() + " (" + world.getEnvironment() + "), generator: " + terrain.generatorName()
                + ", build height " + world.getMinHeight() + ".." + (world.getMaxHeight() - 1));
        boolean configured = s.worlds().contains(world.getName());
        lines.add("Market worlds (location.worlds): " + s.worlds() + (configured ? "" : "  <-- THIS WORLD IS NOT ONE OF THEM")
                + "; loaded worlds: " + worldNames());
        lines.add("Settings in use: min-y " + s.minY() + ", max-y " + s.maxY() + ", generate-chunks " + s.generateChunks()
                + ", max-new-chunks-per-search " + s.maxNewChunks() + ", footprint-radius " + s.footprintRadius() + ", require-sky "
                + s.requireSky());
        s.problems().forEach(p -> lines.add("Setting problem: " + p));
        lines.add(terrain.overview());
        lines.add("Region file r." + region.x() + "." + region.z() + ".mca: " + (bits == null || !terrain.hasRegion(region)
                ? "does not exist" : bits.cardinality() + " of 1024 chunks stored"));
        lines.add("Chunk " + (x >> 4) + "," + (z >> 4) + ": " + (stored ? "stored on disk" : "NOT stored on disk (never generated)")
                + ", " + (wasLoaded ? "was loaded" : loaded ? "loaded for this check" : stored
                ? "could not be loaded as a finished chunk" : "not loaded (nothing was generated for this check)"));
        lines.add("New chunks: " + guard.describe(world.getName(), System.currentTimeMillis()));
        if (!loaded) {
            lines.add("Verdict: " + (stored ? Reject.UNFINISHED_CHUNK : Reject.NOT_GENERATED) + " - there is no usable terrain at this position.");
            return lines;
        }
        RawTerrain raw = terrain.terrain();
        SurfaceReader reader = new SurfaceReader(raw, 512);
        Reject pre = terrain.precheck(x, z);
        Reject reject = pre != null ? pre : TerrainValidator.check(reader, x, z, s).reject();
        TerrainSample sample = TerrainSample.take(world.getName(), raw, new SurfaceReader(raw, 8), x, z, reject, s, stored, false);
        lines.add("Column: " + sample.describe());
        String biome = raw.biome(x, Math.max(raw.minY(), sample.scannedSurface()), z);
        lines.add("Biome: " + biome);
        int r = s.footprintRadius();
        double snow = SpawnWeights.snowShare(new SurfaceReader(raw, 4096), x, z, r);
        SpawnWeights.Weight weight = weigh(world.getName(), x, z, biome, snow);
        lines.add("Snow or ice on the ground: " + Math.round(snow * 100) + "% of the market area (counts as ice-covered from "
                + Math.round(s.weights().iceCoveredShare() * 100) + "%)");
        lines.add("Spawn weight: " + weight.describe());
        int minG = Integer.MAX_VALUE;
        int maxG = Integer.MIN_VALUE;
        int emptyColumns = 0;
        int wrong = 0;
        SurfaceReader area = new SurfaceReader(raw, 4096);
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                int g = area.scannedSurfaceY(x + dx, z + dz);
                if (g < raw.minY()) {
                    emptyColumns++;
                } else {
                    minG = Math.min(minG, g);
                    maxG = Math.max(maxG, g);
                }
                if (raw.heightmap(RawTerrain.Heightmap.MOTION_BLOCKING_NO_LEAVES, x + dx, z + dz) != g) {
                    wrong++;
                }
            }
        }
        int columns = (2 * r + 1) * (2 * r + 1);
        lines.add("Market area (" + (2 * r + 1) + "x" + (2 * r + 1) + "): ground Y " + (emptyColumns == columns ? "none" : minG + ".." + maxG)
                + ", empty columns " + emptyColumns + "/" + columns + ", columns with a wrong stored heightmap " + wrong + "/" + columns);
        for (ProtectionCheck check : protections.get()) {
            String denied;
            try {
                int buffer = r + s.claimBuffer();
                denied = check.deny(world, x - buffer, z - buffer, x + buffer, z + buffer);
            } catch (Throwable t) {
                denied = "check failed: " + t;
            }
            lines.add(check.name() + ": " + (denied == null ? "free" : "blocked (" + denied + ")"));
        }
        lines.add("Verdict: " + (reject == null ? "ALLOWED - a market may appear here" : reject + " - " + meaning(reject, s)));
        return lines;
    }

    /** One sentence per reason, for staff. */
    public static String meaning(Reject reject, LocationSettings s) {
        return switch (reject) {
            case OUT_OF_BOUNDS -> "outside the search area (location.bounds / world border)";
            case EXCLUDED -> "inside a forbidden zone (location.exclusions)";
            case NEAR_SPAWN -> "closer than location.min-distance-from-spawn to the world spawn";
            case NEAR_PLAYER -> "closer than location.min-distance-from-players to a player";
            case NOT_GENERATED -> "the chunk is not stored on disk and may not be generated";
            case UNFINISHED_CHUNK -> "the chunk is stored on disk but is not a finished chunk";
            case CHUNK_NOT_LOADED -> "a chunk was not in memory when the place was examined; nothing was concluded";
            case CLAIMED -> "claimed land (Lands), or too close to it";
            case PROTECTED_REGION -> "a WorldGuard region, or too close to it";
            case EMPTY_CHUNK -> "there is no ground here at all (an empty chunk); Y limits do not matter";
            case KNOWN_EMPTY -> "only region files already found empty or unfinished were left to try";
            case TOO_LOW -> "the ground is below location.min-y (" + s.minY() + ")";
            case TOO_HIGH -> "the ground is above location.max-y (" + s.maxY() + ") or too close to the top of the world";
            case HEIGHTMAP_INVALID -> "the stored heightmaps contradict the blocks and the surface could not be established";
            case BIOME -> "a biome listed in location.denied-biomes";
            case WEIGHT_ZERO -> "a safe place, but its spawn weight is 0 (biome rule, weighted area or recent markets)";
            case WEIGHED_OUT -> "a safe place with a low spawn weight that lost its draw; kept as a fallback";
            case UNEVEN -> "the ground inside the market area is too uneven (location.max-height-difference)";
            case LIQUID -> "water or lava inside the market area";
            case HAZARD -> "a dangerous block inside or next to the market area";
            case UNSAFE_GROUND -> "ground that is not solid (leaves, ice, farmland...)";
            case OBSTRUCTED -> "something blocks the headroom (location.headroom)";
            case COVERED -> "not under open sky (location.require-sky)";
            case CLIFF -> "a deep drop next to the market area (location.max-drop)";
            case WORLD_MISSING -> "none of the configured worlds is loaded";
            case ERROR -> "a check failed with an error; see the console";
        };
    }

    private static String worldNames() {
        List<String> names = new ArrayList<>();
        for (World w : Bukkit.getWorlds()) {
            names.add(w.getName());
        }
        return names.toString();
    }

    // ---------------------------------------------------------------- per-world terrain access

    /** The rectangle candidates are drawn from in this world, or null when nothing is left of it. */
    public Area area(World world, LocationSettings s) {
        Area area = s.bounds().getOrDefault(world.getName(), new Area(-29_000_000, 29_000_000, -29_000_000, 29_000_000));
        if (s.useWorldBorder()) {
            WorldBorder border = world.getWorldBorder();
            double half = border.getSize() / 2.0;
            Location center = border.getCenter();
            Area inside = new Area((int) Math.ceil(center.getX() - half), (int) Math.floor(center.getX() + half),
                    (int) Math.ceil(center.getZ() - half), (int) Math.floor(center.getZ() + half));
            area = area.intersect(inside.shrink(s.borderMargin() + s.footprintRadius() + 2));
        }
        // random.nextInt needs a finite span
        area = area.intersect(new Area(-29_000_000, 29_000_000, -29_000_000, 29_000_000));
        return area.valid() ? area : null;
    }

    private WorldTerrain terrain(World world, LocationSettings s) {
        WorldTerrain existing = terrains.get(world.getName());
        if (existing == null || existing.world != world) {
            existing = new WorldTerrain(world);
            terrains.put(world.getName(), existing);
        }
        existing.s = s;
        return existing;
    }

    private void onMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    private final class WorldTerrain implements SearchWorld {
        private final World world;
        private final Map<Region, BitSet> headers = new LinkedHashMap<>(256, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<Region, BitSet> eldest) {
                return size() > 4096;
            }
        };
        private final TerrainMemory memory = new TerrainMemory();
        private LocationSettings s;
        private RegionIndex index;
        private boolean indexUnavailable;
        private CompletableFuture<Void> refreshing;

        WorldTerrain(World world) {
            this.world = world;
        }

        private Path regionDirectory() {
            Path folder = world.getWorldFolder().toPath();
            Path byEnvironment = switch (world.getEnvironment()) {
                case NETHER -> folder.resolve("DIM-1").resolve("region");
                case THE_END -> folder.resolve("DIM1").resolve("region");
                default -> folder.resolve("region");
            };
            if (Files.isDirectory(byEnvironment)) {
                return byEnvironment;
            }
            Path plain = folder.resolve("region");
            return Files.isDirectory(plain) ? plain : null;
        }

        /** Lists the region files again when the list is older than ten minutes. Off the server thread. */
        CompletableFuture<Void> refreshIndex() {
            long now = System.currentTimeMillis();
            if (index != null && now - index.scannedAt() < INDEX_MILLIS) {
                return CompletableFuture.completedFuture(null);
            }
            if (refreshing != null && !refreshing.isDone()) {
                return refreshing;
            }
            CompletableFuture<Void> done = new CompletableFuture<>();
            refreshing = done;
            Path directory = regionDirectory();
            if (directory == null || !plugin.isEnabled()) {
                indexUnavailable = directory == null;
                done.complete(null);
                return done;
            }
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                RegionIndex scanned = null;
                try {
                    scanned = RegionIndex.scan(directory, now);
                } catch (Exception e) {
                    plugin.getLogger().log(Level.WARNING, "Could not list the region files of world " + world.getName(), e);
                }
                RegionIndex result = scanned;
                onMain(() -> {
                    if (result != null) {
                        index = result;
                        indexUnavailable = false;
                        headers.clear();
                    } else {
                        indexUnavailable = true;
                    }
                    done.complete(null);
                });
            });
            return done;
        }

        String generatorName() {
            return world.getGenerator() == null ? "the server's default for this world (no plugin generator)"
                    : world.getGenerator().getClass().getName();
        }

        boolean hasRegion(Region region) {
            return index != null && index.has(region);
        }

        String overview() {
            Area area = area();
            String search = area == null ? "nothing (bounds and world border leave no room)"
                    : "x " + area.minX() + ".." + area.maxX() + ", z " + area.minZ() + ".." + area.maxZ()
                    + (areaDefined() ? "" : " (NOT LIMITED: default world border and no location.bounds." + world.getName() + ")");
            if (index == null) {
                return "World " + world.getName() + ": search area " + search + "; stored terrain: "
                        + (indexUnavailable ? "region files could not be read" : "not listed yet");
            }
            Area b = index.bounds();
            int inArea = area == null ? 0 : index.within(area).size();
            return "World " + world.getName() + ": search area " + search + "; stored terrain: " + index.size() + " region files"
                    + (b == null ? "" : " between x " + b.minX() + ".." + b.maxX() + ", z " + b.minZ() + ".." + b.maxZ()) + ", "
                    + inArea + " of them inside the search area; learned so far: " + memory.goodCount() + " regions with real terrain, "
                    + memory.poorCount() + " regions empty or unfinished, " + memory.finishedCount() + " finished and "
                    + memory.unfinishedCount() + " unfinished chunks";
        }

        @Override
        public String name() {
            return world.getName();
        }

        @Override
        public Area area() {
            return LocationFinder.this.area(world, s);
        }

        @Override
        public boolean areaDefined() {
            return s.bounds().containsKey(world.getName()) || (s.useWorldBorder() && world.getWorldBorder().getSize() < 5.0e7);
        }

        @Override
        public Reject precheck(int x, int z) {
            Area area = area();
            if (area == null || !area.contains(x, z)) {
                return Reject.OUT_OF_BOUNDS;
            }
            int r = s.footprintRadius();
            for (Exclusion exclusion : s.exclusions()) {
                if (exclusion.blocks(world.getName(), x - r, z - r, x + r, z + r)) {
                    return Reject.EXCLUDED;
                }
            }
            if (s.minSpawnDistance() > 0) {
                Location spawn = world.getSpawnLocation();
                if (Math.hypot(spawn.getX() - x, spawn.getZ() - z) < s.minSpawnDistance()) {
                    return Reject.NEAR_SPAWN;
                }
            }
            if (s.minPlayerDistance() > 0) {
                long min = (long) s.minPlayerDistance() * s.minPlayerDistance();
                for (Player player : world.getPlayers()) {
                    Location l = player.getLocation();
                    double dx = l.getX() - x;
                    double dz = l.getZ() - z;
                    if (dx * dx + dz * dz < min) {
                        return Reject.NEAR_PLAYER;
                    }
                }
            }
            int buffer = r + s.claimBuffer();
            for (ProtectionCheck check : protections.get()) {
                String reason;
                try {
                    reason = check.deny(world, x - buffer, z - buffer, x + buffer, z + buffer);
                } catch (Throwable t) {
                    // a broken protection plugin must fail closed: never spawn where we could not check
                    plugin.getLogger().log(Level.WARNING, check.name() + " check failed; position refused", t);
                    return Reject.ERROR;
                }
                if (reason != null) {
                    return check.name().equals("Lands") ? Reject.CLAIMED : Reject.PROTECTED_REGION;
                }
            }
            return null;
        }

        @Override
        public RegionIndex index() {
            return index;
        }

        @Override
        public CompletableFuture<BitSet> header(Region region) {
            BitSet cached = headers.get(region);
            if (cached != null) {
                return CompletableFuture.completedFuture(cached);
            }
            if (index == null || !index.has(region) || !plugin.isEnabled()) {
                return CompletableFuture.completedFuture(NOTHING);
            }
            CompletableFuture<BitSet> out = new CompletableFuture<>();
            Path file = index.file(region);
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                BitSet bits;
                try {
                    bits = RegionIndex.readHeader(file);
                } catch (Exception e) {
                    bits = NOTHING;
                }
                BitSet result = bits;
                onMain(() -> {
                    headers.put(region, result);
                    out.complete(result);
                });
            });
            return out;
        }

        @Override
        public boolean storedWithoutIndex(int cx, int cz) {
            return world.isChunkGenerated(cx, cz);
        }

        @Override
        public boolean loaded(int cx, int cz) {
            return world.isChunkLoaded(cx, cz);
        }

        @Override
        public CompletableFuture<Boolean> load(int cx, int cz, boolean generate) {
            CompletableFuture<Boolean> out = new CompletableFuture<>();
            try {
                world.getChunkAtAsync(cx, cz, generate).whenComplete((chunk, error) -> onMain(() -> {
                    boolean ok = error == null && chunk != null;
                    if (ok && plugin.isEnabled()) {
                        // held until release(): the chunk cannot unload while the candidate is examined
                        world.addPluginChunkTicket(cx, cz, plugin);
                    }
                    out.complete(ok);
                }));
            } catch (RuntimeException e) {
                out.complete(false);
            }
            return out;
        }

        @Override
        public void release(int cx, int cz) {
            world.removePluginChunkTicket(cx, cz, plugin);
        }

        @Override
        public RawTerrain terrain() {
            return new WorldRaw(world);
        }

        @Override
        public TerrainMemory memory() {
            return memory;
        }
    }

    /** Live world access that never loads or generates a chunk. */
    public static final class WorldRaw implements RawTerrain {
        private final World world;
        private int unavailable;

        public WorldRaw(World world) {
            this.world = world;
        }

        private boolean present(int x, int z) {
            if (world.isChunkLoaded(x >> 4, z >> 4)) {
                return true;
            }
            unavailable++;
            return false;
        }

        @Override
        public int unavailableReads() {
            return unavailable;
        }

        @Override
        public int minY() {
            return world.getMinHeight();
        }

        @Override
        public int maxY() {
            return world.getMaxHeight();
        }

        @Override
        public int heightmap(Heightmap kind, int x, int z) {
            if (!present(x, z)) {
                return world.getMinHeight() - 1;
            }
            return world.getHighestBlockYAt(x, z, switch (kind) {
                case MOTION_BLOCKING_NO_LEAVES -> HeightMap.MOTION_BLOCKING_NO_LEAVES;
                case MOTION_BLOCKING -> HeightMap.MOTION_BLOCKING;
                case WORLD_SURFACE -> HeightMap.WORLD_SURFACE;
                case OCEAN_FLOOR -> HeightMap.OCEAN_FLOOR;
            });
        }

        @Override
        public Material type(int x, int y, int z) {
            if (y < world.getMinHeight() || y >= world.getMaxHeight() || !present(x, z)) {
                return Material.AIR;
            }
            return world.getType(x, y, z);
        }

        @Override
        public String biome(int x, int y, int z) {
            if (!present(x, z)) {
                return "unknown";
            }
            return world.getBiome(x, Math.max(world.getMinHeight(), Math.min(world.getMaxHeight() - 1, y)), z).key().asString();
        }
    }
}
