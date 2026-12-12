package com.cuffcl.blackmarket.location;

import com.cuffcl.blackmarket.location.LocationSettings.Area;
import com.cuffcl.blackmarket.location.RegionIndex.Region;
import com.cuffcl.blackmarket.location.TerrainValidator.Reject;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import org.bukkit.Material;

/**
 * One search for a market place.
 *
 * <p>Where candidates come from:
 * <ul>
 *   <li><b>Existing terrain.</b> A region file that stores terrain is picked (files that hold only a
 *       handful of chunks are almost never picked), then one of the chunks it really stores. This finds
 *       the map itself, wherever it lies inside the world border, and works for chunks that are stored
 *       but not loaded.</li>
 *   <li><b>New terrain</b>, only when {@code generate-chunks} is on: anywhere in the search area when
 *       staff defined one, otherwise only next to existing terrain. At most
 *       {@code max-new-chunks-per-search} chunks are generated per search, and generation stops for a
 *       world whose generator turns out to create empty chunks.</li>
 * </ul>
 * A place is only accepted when the blocks themselves, not just the stored heightmaps, show solid,
 * safe ground. An empty column is never a height: it is "no terrain here".
 *
 * <p>How the place is chosen: the search does not take the first safe place. Every safe place gets a
 * weight ({@link SpawnWeights}: biome, snow or ice on the ground, staff areas, distance to recent
 * markets).
 * <ol>
 *   <li>A place with a weight below 1 takes part with that probability (a place with weight 0.1 takes
 *       part one time in ten); the others are kept aside. This is exact weighting: a block of land with
 *       weight 0.1 ends up chosen ten times less often than a block with weight 1, however often each
 *       passes the safety checks.</li>
 *   <li>Taking part places are collected until their weights add up to {@code selection.pool-weight} or
 *       {@code selection.max-candidates} were collected, and one is drawn in proportion to its weight
 *       (this is where weights above 1 count).</li>
 *   <li>If the attempts run out first, the market is drawn by weight from everything found, including
 *       the places kept aside ({@code selection.fallback}).</li>
 * </ol>
 *
 * <p>No Bukkit types; the search runs on whatever thread calls {@link #start()} and continues on the
 * threads its futures complete on (the server thread in production).
 */
public final class LocationSearch {
    public static final int MAX_SAMPLES = 5;
    /** Region files looked at per candidate. */
    private static final int REGION_BATCH = 16;
    /** Stored chunks (of 1,024) from which a region file counts as filled. */
    private static final int FILLED_REGION = 768;

    public record Place(SearchWorld world, int x, int y, int z, String biome, SpawnWeights.Weight weight) {
    }

    /**
     * @param pool               every safe place found, with its weight; the chosen one is {@code place}
     * @param lowWeightPostponed true when only low-weight places were found and the fallback said to postpone
     */
    public record Result(Place place, int attempts, Map<Reject, Integer> rejects, long millis, List<TerrainSample> samples,
                         int newChunks, int heightmapCorrections, List<String> notes, List<Place> pool, boolean lowWeightPostponed) {
        public boolean success() {
            return place != null;
        }
    }

    private record ChunkPos(int x, int z) {
    }

    private final List<SearchWorld> worlds;
    private final LocationSettings s;
    private final Random random;
    private final GenerationGuard guard;
    private final Executor nextTick;
    private final LongSupplier clock;
    private final CompletableFuture<Result> future = new CompletableFuture<>();
    private final Map<Reject, Integer> rejects = new EnumMap<>(Reject.class);
    private final List<TerrainSample> samples = new ArrayList<>();
    private final Set<String> notes = new LinkedHashSet<>();
    private final Map<String, List<Region>> regionCache = new HashMap<>();
    private final long started;
    private final List<SpawnWeights.RecentSpot> recent;
    private final boolean acceptLowWeight;
    private final List<Place> pool = new ArrayList<>();
    private final List<Double> poolEffective = new ArrayList<>();
    private final List<Place> reserve = new ArrayList<>();
    private double poolWeight;
    private boolean lowWeightPostponed;
    private int attempts;
    private int newChunks;
    private int corrections;
    private boolean running;
    private boolean rerun;
    private boolean done;

    public LocationSearch(List<SearchWorld> worlds, LocationSettings settings, Random random, GenerationGuard guard,
                          Executor nextTick, LongSupplier clock) {
        this(worlds, settings, random, guard, nextTick, clock, List.of(), true);
    }

    /**
     * @param recent          the last market places, newest first
     * @param acceptLowWeight true to choose among low-weight places even when the fallback says POSTPONE
     */
    public LocationSearch(List<SearchWorld> worlds, LocationSettings settings, Random random, GenerationGuard guard,
                          Executor nextTick, LongSupplier clock, List<SpawnWeights.RecentSpot> recent, boolean acceptLowWeight) {
        this.recent = List.copyOf(recent);
        this.acceptLowWeight = acceptLowWeight;
        this.worlds = List.copyOf(worlds);
        this.s = settings;
        this.random = random;
        this.guard = guard;
        this.nextTick = nextTick;
        this.clock = clock;
        this.started = clock.getAsLong();
    }

    public CompletableFuture<Result> start() {
        if (worlds.isEmpty()) {
            reject(Reject.WORLD_MISSING);
            finish(null);
        } else {
            resume();
        }
        return future;
    }

    // ---------------------------------------------------------------- control flow

    /** Runs attempts one after another without recursion, wherever the previous one ended. */
    private void resume() {
        if (done) {
            return;
        }
        if (running) {
            rerun = true;
            return;
        }
        running = true;
        try {
            do {
                rerun = false;
                attempt();
            } while (rerun && !done);
        } catch (Throwable t) {
            notes.add("search error: " + t);
            reject(Reject.ERROR);
            finish(null);
        } finally {
            running = false;
        }
    }

    private void reject(Reject reason) {
        rejects.merge(reason, 1, Integer::sum);
    }

    private void rejectAndContinue(Reject reason) {
        reject(reason);
        resume();
    }

    private void finish(Place place) {
        if (done) {
            return;
        }
        done = true;
        List<Place> all = new ArrayList<>(pool);
        all.addAll(reserve);
        future.complete(new Result(place, attempts, Map.copyOf(rejects), clock.getAsLong() - started, List.copyOf(samples), newChunks,
                corrections, List.copyOf(notes), List.copyOf(all), lowWeightPostponed));
    }

    /** Draws the market place from the safe places found, in proportion to their weights. */
    private void choose() {
        SpawnWeights w = s.weights();
        double best = 0;
        for (Place p : pool) {
            best = Math.max(best, p.weight().value());
        }
        for (Place p : reserve) {
            best = Math.max(best, p.weight().value());
        }
        if (w.fallback() == SpawnWeights.Fallback.POSTPONE && !acceptLowWeight && best < w.fallbackMinWeight()) {
            lowWeightPostponed = true;
            notes.add("Only low-weight places were found (best weight " + SpawnWeights.fmt(best) + ", below selection.fallback-min-weight "
                    + SpawnWeights.fmt(w.fallbackMinWeight()) + "); the market is postponed (selection.fallback: POSTPONE).");
            finish(null);
            return;
        }
        if (!pool.isEmpty()) {
            finish(pool.get(pick(poolEffective.stream().mapToDouble(Double::doubleValue).toArray(), random)));
        } else {
            // nothing won its draw before the attempts ran out: the fallback draws from what was kept aside
            notes.add("Only low-weight places were found; one was drawn from them by weight (selection.fallback: ACCEPT).");
            finish(reserve.get(pick(reserve.stream().mapToDouble(p -> p.weight().value()).toArray(), random)));
        }
    }

    /** Index drawn with probability weight / sum of weights. Every weight must be above 0. */
    public static int pick(double[] weights, Random random) {
        double total = 0;
        for (double w : weights) {
            total += w;
        }
        double roll = random.nextDouble() * total;
        for (int i = 0; i < weights.length; i++) {
            roll -= weights[i];
            if (roll < 0) {
                return i;
            }
        }
        return weights.length - 1;
    }

    // ---------------------------------------------------------------- choosing a candidate

    private void attempt() {
        if (attempts >= s.maxAttempts()) {
            if (pool.isEmpty() && reserve.isEmpty()) {
                finish(null);
            } else {
                // the attempts are used up: choose among what was found
                choose();
            }
            return;
        }
        attempts++;
        SearchWorld world = worlds.get(random.nextInt(worlds.size()));
        Area area = world.area();
        if (area == null) {
            rejectAndContinue(Reject.OUT_OF_BOUNDS);
            return;
        }
        boolean mayGenerate = mayGenerate(world);
        RegionIndex index = world.index();
        List<Region> regions = index == null ? List.of() : regionCache.computeIfAbsent(world.name(), k -> index.within(area));
        if (regions.isEmpty()) {
            if (index != null && !mayGenerate) {
                notes.add("World '" + world.name() + "' stores no terrain inside the search area " + describe(area) + ".");
                rejectAndContinue(Reject.NOT_GENERATED);
                return;
            }
            candidate(world, area.minX() + random.nextInt(area.maxX() - area.minX() + 1),
                    area.minZ() + random.nextInt(area.maxZ() - area.minZ() + 1), mayGenerate);
            return;
        }
        TerrainMemory memory = world.memory();
        long now = clock.getAsLong();
        if (mayGenerate && random.nextBoolean()) {
            Area target = area;
            if (!world.areaDefined()) {
                // no limits were set: new terrain is only requested right next to terrain that exists
                Region known = memory.randomGood(random);
                Region base = known != null ? known : regions.get(random.nextInt(regions.size()));
                Region near = new Region(base.x() + random.nextInt(3) - 1, base.z() + random.nextInt(3) - 1);
                target = near.blocks().intersect(area);
                if (!target.valid()) {
                    rejectAndContinue(Reject.OUT_OF_BOUNDS);
                    return;
                }
            }
            candidate(world, target.minX() + random.nextInt(target.maxX() - target.minX() + 1),
                    target.minZ() + random.nextInt(target.maxZ() - target.minZ() + 1), true);
            return;
        }
        // how much to lean on what is known: nothing while random picks succeed (places stay spread over the
        // whole map), more and more while random picks keep landing on empty or unfinished chunks
        double lean = Math.min(0.8, memory.waste() * 1.5);
        Long known = memory.randomFinished(random);
        if (known != null && random.nextDouble() < lean) {
            // finished chunks lie together: look within a few chunks of one that is known to be finished
            int cx = TerrainMemory.chunkX(known) + random.nextInt(7) - 3;
            int cz = TerrainMemory.chunkZ(known) + random.nextInt(7) - 3;
            int x = (cx << 4) + random.nextInt(16);
            int z = (cz << 4) + random.nextInt(16);
            if (area.contains(x, z) && (mayGenerate || !memory.isUnfinished(cx, cz))) {
                candidate(world, x, z, mayGenerate);
                return;
            }
        }
        if (memory.goodCount() > 0 && random.nextDouble() < lean) {
            // a map is contiguous: look in and around regions where real terrain was found before
            Region base = memory.randomGood(random);
            Region near = new Region(base.x() + random.nextInt(3) - 1, base.z() + random.nextInt(3) - 1);
            Region use = world.index().has(near) && !memory.isPoor(near, now) ? near : base;
            if (use.blocks().intersect(area).valid() && world.index().has(use)) {
                fromRegion(world, use, area, mayGenerate);
                return;
            }
        }
        pickExisting(world, regions, area, mayGenerate);
    }

    /** A candidate from one given region: one of the chunks it stores. */
    private void fromRegion(SearchWorld world, Region region, Area area, boolean mayGenerate) {
        world.header(region).whenComplete((bits, error) -> {
            BitSet stored = error != null || bits == null ? new BitSet() : inside(bits, region, area);
            if (stored.isEmpty()) {
                world.memory().poor(region, clock.getAsLong());
                rejectAndContinue(Reject.NOT_GENERATED);
                return;
            }
            chunkCandidate(world, region, stored, area, mayGenerate);
        });
    }

    private void chunkCandidate(SearchWorld world, Region region, BitSet all, Area area, boolean mayGenerate) {
        BitSet stored = all;
        if (!mayGenerate && world.memory().unfinishedCount() > 0) {
            // chunks already seen to be unfinished cannot be used without generation: do not pick them again
            stored = (BitSet) all.clone();
            for (int bit = stored.nextSetBit(0); bit >= 0; bit = stored.nextSetBit(bit + 1)) {
                if (world.memory().isUnfinished((region.x() << 5) + (bit & 31), (region.z() << 5) + (bit >> 5))) {
                    stored.clear(bit);
                }
            }
            if (stored.isEmpty()) {
                world.memory().poor(region, clock.getAsLong());
                world.memory().miss();
                rejectAndContinue(Reject.KNOWN_EMPTY);
                return;
            }
        }
        int nth = random.nextInt(stored.cardinality());
        int bit = stored.nextSetBit(0);
        for (int i = 0; i < nth; i++) {
            bit = stored.nextSetBit(bit + 1);
        }
        int cx = (region.x() << 5) + (bit & 31);
        int cz = (region.z() << 5) + (bit >> 5);
        int x = Math.max(area.minX(), Math.min(area.maxX(), (cx << 4) + random.nextInt(16)));
        int z = Math.max(area.minZ(), Math.min(area.maxZ(), (cz << 4) + random.nextInt(16)));
        candidate(world, x, z, mayGenerate);
    }

    private boolean mayGenerate(SearchWorld world) {
        return s.generateChunks() && newChunks < s.maxNewChunks() && !guard.blocked(world.name(), clock.getAsLong());
    }

    /**
     * Looks at a handful of region files at once (only their 4 KiB tables, read off the server thread) and
     * takes one that is filled, as the inside of a map is. Only when none of them is filled is a sparse
     * one tried, weighted by how much it stores. Regions an earlier search found empty are skipped.
     */
    private void pickExisting(SearchWorld world, List<Region> regions, Area area, boolean mayGenerate) {
        TerrainMemory memory = world.memory();
        long now = clock.getAsLong();
        List<Region> batch = new ArrayList<>(REGION_BATCH);
        for (int draw = 0; draw < REGION_BATCH * 4 && batch.size() < REGION_BATCH && batch.size() < regions.size(); draw++) {
            Region region = regions.get(random.nextInt(regions.size()));
            if (!memory.isPoor(region, now) && !batch.contains(region)) {
                batch.add(region);
            }
        }
        if (batch.isEmpty()) {
            // every region file that stores chunks is already known to hold nothing usable
            memory.miss();
            rejectAndContinue(Reject.KNOWN_EMPTY);
            return;
        }
        List<CompletableFuture<BitSet>> headers = new ArrayList<>(batch.size());
        for (Region region : batch) {
            headers.add(world.header(region));
        }
        CompletableFuture.allOf(headers.toArray(CompletableFuture[]::new)).whenComplete((v, error) -> {
            List<Region> filled = new ArrayList<>();
            List<BitSet> filledBits = new ArrayList<>();
            List<Region> sparse = new ArrayList<>();
            List<BitSet> sparseBits = new ArrayList<>();
            double sparseWeight = 0;
            for (int i = 0; i < batch.size(); i++) {
                BitSet bits = error != null ? null : headers.get(i).getNow(null);
                BitSet stored = bits == null ? new BitSet() : inside(bits, batch.get(i), area);
                int count = stored.cardinality();
                if (count == 0) {
                    continue;
                }
                if (count >= FILLED_REGION || memory.isGood(batch.get(i))) {
                    filled.add(batch.get(i));
                    filledBits.add(stored);
                } else {
                    sparse.add(batch.get(i));
                    sparseBits.add(stored);
                    sparseWeight += (count / 1024.0) * (count / 1024.0);
                }
            }
            if (!filled.isEmpty()) {
                int pick = random.nextInt(filled.size());
                chunkCandidate(world, filled.get(pick), filledBits.get(pick), area, mayGenerate);
                return;
            }
            if (sparse.isEmpty()) {
                rejectAndContinue(Reject.NOT_GENERATED);
                return;
            }
            double roll = random.nextDouble() * sparseWeight;
            int pick = sparse.size() - 1;
            for (int i = 0; i < sparse.size(); i++) {
                double share = sparseBits.get(i).cardinality() / 1024.0;
                roll -= share * share;
                if (roll < 0) {
                    pick = i;
                    break;
                }
            }
            chunkCandidate(world, sparse.get(pick), sparseBits.get(pick), area, mayGenerate);
        });
    }

    /** The stored chunks of a region that lie inside the search area. */
    private static BitSet inside(BitSet bits, Region region, Area area) {
        BitSet out = new BitSet(1024);
        for (int bit = bits.nextSetBit(0); bit >= 0 && bit < 1024; bit = bits.nextSetBit(bit + 1)) {
            int minX = ((region.x() << 5) + (bit & 31)) << 4;
            int minZ = ((region.z() << 5) + (bit >> 5)) << 4;
            if (minX + 15 >= area.minX() && minX <= area.maxX() && minZ + 15 >= area.minZ() && minZ <= area.maxZ()) {
                out.set(bit);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- examining a candidate

    private void candidate(SearchWorld world, int x, int z, boolean mayGenerate) {
        Reject pre = world.precheck(x, z);
        if (pre != null) {
            rejectAndContinue(pre);
            return;
        }
        int reach = s.footprintRadius() + 2;
        List<ChunkPos> chunks = new ArrayList<>(4);
        for (int cx = (x - reach) >> 4; cx <= (x + reach) >> 4; cx++) {
            for (int cz = (z - reach) >> 4; cz <= (z + reach) >> 4; cz++) {
                chunks.add(new ChunkPos(cx, cz));
            }
        }
        if (world.index() == null) {
            boolean[] exists = new boolean[chunks.size()];
            for (int i = 0; i < exists.length; i++) {
                exists[i] = world.loaded(chunks.get(i).x(), chunks.get(i).z()) || world.storedWithoutIndex(chunks.get(i).x(), chunks.get(i).z());
            }
            prepare(world, x, z, chunks, exists, mayGenerate);
            return;
        }
        Map<Region, CompletableFuture<BitSet>> headers = new HashMap<>();
        for (ChunkPos c : chunks) {
            headers.computeIfAbsent(Region.ofChunk(c.x(), c.z()), world::header);
        }
        CompletableFuture.allOf(headers.values().toArray(CompletableFuture[]::new)).whenComplete((v, error) -> {
            boolean[] exists = new boolean[chunks.size()];
            for (int i = 0; i < exists.length; i++) {
                ChunkPos c = chunks.get(i);
                BitSet bits = headers.get(Region.ofChunk(c.x(), c.z())).getNow(null);
                exists[i] = world.loaded(c.x(), c.z()) || (error == null && bits != null && bits.get(RegionIndex.bit(c.x(), c.z())));
            }
            prepare(world, x, z, chunks, exists, mayGenerate);
        });
    }

    /** Loads the few chunks of the candidate. Nothing is generated unless generation is allowed and within budget. */
    private void prepare(SearchWorld world, int x, int z, List<ChunkPos> chunks, boolean[] exists, boolean mayGenerate) {
        int missing = 0;
        for (boolean e : exists) {
            if (!e) {
                missing++;
            }
        }
        if (missing > 0 && (!mayGenerate || newChunks + missing > s.maxNewChunks())) {
            rejectAndContinue(Reject.NOT_GENERATED);
            return;
        }
        newChunks += missing;
        List<CompletableFuture<Integer>> loads = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            loads.add(ensure(world, chunks.get(i), exists[i], mayGenerate));
        }
        int centre = chunks.indexOf(new ChunkPos(x >> 4, z >> 4));
        CompletableFuture.allOf(loads.toArray(CompletableFuture[]::new)).whenComplete((v, error) -> {
            List<ChunkPos> generated = new ArrayList<>(2);
            Reject failed = error != null ? Reject.ERROR : null;
            for (int i = 0; i < loads.size() && failed == null; i++) {
                int state = loads.get(i).getNow(-1);
                if (state < 0) {
                    failed = exists[i] ? Reject.UNFINISHED_CHUNK : Reject.NOT_GENERATED;
                }
                if (state == 1) {
                    generated.add(chunks.get(i));
                }
                if (state >= 0) {
                    world.memory().finished(chunks.get(i).x(), chunks.get(i).z());
                } else if (exists[i]) {
                    world.memory().unfinished(chunks.get(i).x(), chunks.get(i).z());
                }
            }
            try {
                if (failed != null) {
                    if (failed == Reject.UNFINISHED_CHUNK) {
                        // the chunk itself is remembered as unfinished; its region may still hold finished ones
                        world.memory().miss();
                    }
                    reject(failed);
                    nextTick.execute(this::resume);
                    return;
                }
                examine(world, x, z, centre >= 0 && exists[centre], generated);
            } finally {
                // the chunks were only needed for this one look
                for (ChunkPos c : chunks) {
                    world.release(c.x(), c.z());
                }
            }
        });
    }

    /** 0 = an existing chunk was loaded, 1 = the chunk was generated now, -1 = it is not available. */
    private CompletableFuture<Integer> ensure(SearchWorld world, ChunkPos c, boolean exists, boolean mayGenerate) {
        if (!exists) {
            return world.load(c.x(), c.z(), true).thenApply(ok -> ok ? 1 : -1);
        }
        return world.load(c.x(), c.z(), false).thenCompose(ok -> {
            if (ok) {
                return CompletableFuture.completedFuture(0);
            }
            // stored on disk but not a finished chunk: only generation can finish it
            if (!mayGenerate || newChunks >= s.maxNewChunks()) {
                return CompletableFuture.completedFuture(-1);
            }
            newChunks++;
            return world.load(c.x(), c.z(), true).thenApply(ok2 -> ok2 ? 1 : -1);
        });
    }

    private void examine(SearchWorld world, int x, int z, boolean existedBefore, List<ChunkPos> generatedChunks) {
        boolean generated = !generatedChunks.isEmpty();
        RawTerrain raw = world.terrain();
        int side = s.footprintRadius() * 2 + 1;
        // enough to scan every column of the market area once, should every stored heightmap be wrong
        int budget = side * side + 32;
        SurfaceReader reader = new SurfaceReader(raw, budget);
        TerrainValidator.Result result = TerrainValidator.check(reader, x, z, s);
        if (result.ok() && !reader.exhausted() && !confirmed(reader, x, z)) {
            // the stored heightmaps cannot be trusted here: decide from the blocks alone
            reader = new SurfaceReader(new ScanOnly(raw), budget);
            result = TerrainValidator.check(reader, x, z, s);
        }
        Reject reject = reader.exhausted() ? Reject.HEIGHTMAP_INVALID : result.reject();
        // do the chunks this search generated hold any ground at all?
        boolean generatedGround = false;
        for (ChunkPos c : generatedChunks) {
            for (int[] d : new int[][] {{8, 8}, {2, 2}, {13, 2}, {2, 13}, {13, 13}}) {
                generatedGround |= reader.scannedSurfaceY((c.x() << 4) + d[0], (c.z() << 4) + d[1]) >= raw.minY();
            }
        }
        if (raw.unavailableReads() > 0) {
            // a chunk was not in memory after all: its blocks read as air, which proves nothing about the terrain
            reject(Reject.CHUNK_NOT_LOADED);
            nextTick.execute(this::resume);
            return;
        }
        corrections += reader.corrected();
        long now = clock.getAsLong();
        Region region = Region.ofBlock(x, z);
        boolean centreEmpty = reject == Reject.EMPTY_CHUNK && result.y() < raw.minY();
        if (centreEmpty) {
            world.memory().strike(region, now);
            world.memory().miss();
        } else if (reject != Reject.HEIGHTMAP_INVALID && !generatedChunks.contains(new ChunkPos(x >> 4, z >> 4))) {
            // there is real, stored ground here, whatever else may be wrong with the spot
            world.memory().good(region);
            world.memory().hit();
        }
        if (generated) {
            if (generatedGround) {
                guard.terrain(world.name());
            } else if (guard.empty(world.name(), now)) {
                notes.add("New chunks in world '" + world.name() + "' are empty: its generator creates no terrain. "
                        + "No more chunks are generated there for 30 minutes; only existing terrain is used.");
            }
        }
        if (reject != null) {
            if (samples.size() < MAX_SAMPLES && (reject == Reject.EMPTY_CHUNK || reject == Reject.TOO_LOW || reject == Reject.TOO_HIGH
                    || reject == Reject.HEIGHTMAP_INVALID)) {
                samples.add(TerrainSample.take(world.name(), raw, new SurfaceReader(raw, 4), x, z, reject, s, existedBefore, generated));
            }
            reject(reject);
            // a candidate that needed chunks: the next one waits for the next tick
            nextTick.execute(this::resume);
            return;
        }
        // a safe place: weigh it, and decide whether enough places were collected to choose
        String biome = raw.biome(x, result.y(), z);
        double snow = SpawnWeights.snowShare(reader, x, z, s.footprintRadius());
        SpawnWeights.Weight weight = s.weights().evaluate(world.name(), x, z, biome, snow, recent);
        if (weight.value() <= 0) {
            reject(Reject.WEIGHT_ZERO);
            nextTick.execute(this::resume);
            return;
        }
        Place place = new Place(world, x, result.y(), z, biome, weight);
        if (weight.value() < 1.0 && random.nextDouble() >= weight.value()) {
            // takes part with probability = weight; otherwise kept for the fallback
            reserve.add(place);
            reject(Reject.WEIGHED_OUT);
            nextTick.execute(this::resume);
            return;
        }
        double effective = Math.max(1.0, weight.value());
        pool.add(place);
        poolEffective.add(effective);
        poolWeight += effective;
        if (poolWeight >= s.weights().poolWeight() || pool.size() >= s.weights().maxCandidates()) {
            choose();
            return;
        }
        nextTick.execute(this::resume);
    }

    /** The accepted surface must be what a full read of the column finds, at the centre and the four corners. */
    private boolean confirmed(SurfaceReader reader, int x, int z) {
        int r = s.footprintRadius();
        for (int[] d : new int[][] {{0, 0}, {r, r}, {r, -r}, {-r, r}, {-r, -r}}) {
            if (reader.scannedSurfaceY(x + d[0], z + d[1]) != reader.surfaceY(x + d[0], z + d[1])) {
                return false;
            }
        }
        return true;
    }

    private static String describe(Area a) {
        return "x " + a.minX() + ".." + a.maxX() + ", z " + a.minZ() + ".." + a.maxZ();
    }

    /** The same terrain with every heightmap reported as "unknown", which forces a scan of each column. */
    private record ScanOnly(RawTerrain raw) implements RawTerrain {
        @Override
        public int minY() {
            return raw.minY();
        }

        @Override
        public int maxY() {
            return raw.maxY();
        }

        @Override
        public int heightmap(Heightmap kind, int x, int z) {
            return raw.minY() - 1;
        }

        @Override
        public Material type(int x, int y, int z) {
            return raw.type(x, y, z);
        }

        @Override
        public String biome(int x, int y, int z) {
            return raw.biome(x, y, z);
        }
    }
}
