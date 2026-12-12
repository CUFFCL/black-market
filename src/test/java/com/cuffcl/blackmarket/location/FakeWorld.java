package com.cuffcl.blackmarket.location;

import com.cuffcl.blackmarket.location.LocationSettings.Area;
import com.cuffcl.blackmarket.location.RegionIndex.Region;
import com.cuffcl.blackmarket.location.TerrainValidator.Reject;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import org.bukkit.Material;

/** A world kept in maps for the location tests: which chunks are stored, what they hold, what the generator would create. */
final class FakeWorld implements SearchWorld, RawTerrain {

    enum Stored { FINISHED, UNFINISHED }

    enum Heightmaps { CORRECT, ALL_ZERO, STALE_LOW, STALE_HIGH }

    /** What a chunk holds: ground at this Y (with this top block and biome), or nothing at all. */
    record Terrain(Integer groundY, Material top, String biome) {
        static final Terrain EMPTY = new Terrain(null, Material.AIR, "minecraft:the_void");

        static Terrain flat(int y) {
            return new Terrain(y, Material.GRASS_BLOCK, "minecraft:plains");
        }

        static Terrain of(int y, Material top, String biome) {
            return new Terrain(y, top, biome);
        }
    }

    final Map<Long, Stored> stored = new HashMap<>();
    final Map<Long, Terrain> terrain = new HashMap<>();
    final Set<Long> inMemory = new HashSet<>();
    final Set<Long> generated = new HashSet<>();
    final TerrainMemory memory = new TerrainMemory();
    final List<int[]> protectedRectangles = new ArrayList<>();
    Area area = new Area(-29_000_000, 29_000_000, -29_000_000, 29_000_000);
    boolean areaDefined;
    boolean indexAvailable = true;
    /** What the world's generator creates for a chunk that does not exist yet. */
    BiFunction<Integer, Integer, Terrain> generator = (cx, cz) -> Terrain.EMPTY;
    Heightmaps heightmaps = Heightmaps.CORRECT;
    boolean loadsLie;
    int loads;
    int generations;
    int unavailable;
    int headerReads;

    static long key(int cx, int cz) {
        return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
    }

    /** Stores a rectangle of finished chunks with this terrain. */
    void store(int cx1, int cz1, int cx2, int cz2, Terrain t) {
        for (int cx = cx1; cx <= cx2; cx++) {
            for (int cz = cz1; cz <= cz2; cz++) {
                stored.put(key(cx, cz), Stored.FINISHED);
                terrain.put(key(cx, cz), t);
            }
        }
    }

    /** What a stray left by chunk generation looks like: one finished empty chunk in a ring of unfinished ones. */
    void stray(int cx, int cz) {
        for (int dx = -7; dx <= 7; dx++) {
            for (int dz = -7; dz <= 7; dz++) {
                stored.put(key(cx + dx, cz + dz), dx == 0 && dz == 0 ? Stored.FINISHED : Stored.UNFINISHED);
                terrain.put(key(cx + dx, cz + dz), Terrain.EMPTY);
            }
        }
    }

    @Override
    public String name() {
        return "earth";
    }

    @Override
    public Area area() {
        return area;
    }

    @Override
    public boolean areaDefined() {
        return areaDefined;
    }

    @Override
    public Reject precheck(int x, int z) {
        if (!area.contains(x, z)) {
            return Reject.OUT_OF_BOUNDS;
        }
        for (int[] r : protectedRectangles) {
            if (x + 19 >= r[0] && x - 19 <= r[1] && z + 19 >= r[2] && z - 19 <= r[3]) {
                return r[4] == 0 ? Reject.CLAIMED : Reject.PROTECTED_REGION;
            }
        }
        return null;
    }

    @Override
    public RegionIndex index() {
        if (!indexAvailable) {
            return null;
        }
        refresh();
        return indexCache;
    }

    // headers and the index only depend on which chunks are stored; rebuilt when that number changes
    private int cachedSize = -1;
    private RegionIndex indexCache;
    private final Map<Region, BitSet> headerCache = new HashMap<>();

    private void refresh() {
        if (cachedSize == stored.size()) {
            return;
        }
        cachedSize = stored.size();
        headerCache.clear();
        for (long k : stored.keySet()) {
            int cx = (int) (k >> 32);
            int cz = (int) k;
            headerCache.computeIfAbsent(Region.ofChunk(cx, cz), r -> new BitSet(1024)).set(RegionIndex.bit(cx, cz));
        }
        indexCache = RegionIndex.of(new HashSet<>(headerCache.keySet()), null, 0);
    }

    @Override
    public CompletableFuture<BitSet> header(Region region) {
        headerReads++;
        refresh();
        BitSet bits = headerCache.get(region);
        return CompletableFuture.completedFuture(bits == null ? new BitSet(1024) : (BitSet) bits.clone());
    }

    @Override
    public boolean storedWithoutIndex(int cx, int cz) {
        return stored.get(key(cx, cz)) == Stored.FINISHED;
    }

    @Override
    public boolean loaded(int cx, int cz) {
        return inMemory.contains(key(cx, cz));
    }

    @Override
    public CompletableFuture<Boolean> load(int cx, int cz, boolean generate) {
        loads++;
        long k = key(cx, cz);
        Stored state = stored.get(k);
        if (state != Stored.FINISHED) {
            if (!generate) {
                return CompletableFuture.completedFuture(false);
            }
            generations++;
            generated.add(k);
            stored.put(k, Stored.FINISHED);
            terrain.put(k, generator.apply(cx, cz));
        }
        if (!loadsLie) {
            inMemory.add(k);
        }
        return CompletableFuture.completedFuture(true);
    }

    @Override
    public void release(int cx, int cz) {
        inMemory.remove(key(cx, cz));
    }

    @Override
    public RawTerrain terrain() {
        unavailable = 0;
        return this;
    }

    @Override
    public TerrainMemory memory() {
        return memory;
    }

    // ---- RawTerrain

    @Override
    public int minY() {
        return -64;
    }

    @Override
    public int maxY() {
        return 320;
    }

    private Integer ground(int x, int z) {
        long k = key(x >> 4, z >> 4);
        if (!inMemory.contains(k)) {
            unavailable++;
            return null;
        }
        Terrain t = terrain.get(k);
        return t == null ? null : t.groundY();
    }

    @Override
    public int heightmap(Heightmap kind, int x, int z) {
        Integer g = ground(x, z);
        if (g == null) {
            return minY() - 1;
        }
        return switch (heightmaps) {
            case CORRECT -> g;
            case ALL_ZERO -> minY() - 1;
            case STALE_LOW -> g - 12;
            case STALE_HIGH -> g + 20;
        };
    }

    @Override
    public Material type(int x, int y, int z) {
        Integer g = ground(x, z);
        if (g == null || y > g) {
            return Material.AIR;
        }
        if (y == g) {
            Terrain t = terrain.get(key(x >> 4, z >> 4));
            return t == null ? Material.GRASS_BLOCK : t.top();
        }
        return Material.STONE;
    }

    @Override
    public String biome(int x, int y, int z) {
        Terrain t = terrain.get(key(x >> 4, z >> 4));
        return t == null ? "minecraft:plains" : t.biome();
    }

    @Override
    public int unavailableReads() {
        return unavailable;
    }
}
