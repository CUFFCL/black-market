package com.cuffcl.blackmarket.location;

import com.cuffcl.blackmarket.location.LocationSettings.Area;
import com.cuffcl.blackmarket.location.RegionIndex.Region;
import com.cuffcl.blackmarket.location.TerrainValidator.Reject;
import java.util.BitSet;
import java.util.concurrent.CompletableFuture;

/**
 * One world as the location search sees it. The server implementation is in {@link LocationFinder};
 * tests use an in-memory one. Every future completes on the thread that runs the search.
 */
public interface SearchWorld {

    String name();

    /** The rectangle candidates may come from (configured bounds and world border), or null when nothing is left. */
    Area area();

    /** True when staff set bounds for this world or the world border is not the default one. */
    boolean areaDefined();

    /** Bounds, forbidden zones, distances, Lands, WorldGuard: everything that needs no chunk. Null when allowed. */
    Reject precheck(int x, int z);

    /** Where this world has terrain on disk, or null when that cannot be read. */
    RegionIndex index();

    /** Which chunks of a region file are stored (1,024 bits). */
    CompletableFuture<BitSet> header(Region region);

    /** Only used when {@link #index()} is null: whether the chunk is stored as a finished chunk. */
    boolean storedWithoutIndex(int cx, int cz);

    /** Whether the chunk is in memory right now (it may not have been saved yet). */
    boolean loaded(int cx, int cz);

    /**
     * Loads the chunk asynchronously. With {@code generate} false nothing is ever generated: the result
     * is false when the chunk does not exist as a finished chunk.
     */
    CompletableFuture<Boolean> load(int cx, int cz, boolean generate);

    /**
     * Lets a chunk go again. A chunk that was loaded successfully stays in memory until this is called,
     * so it cannot disappear while the candidate is examined; it is called for every chunk of every
     * candidate, so nothing stays loaded after a search.
     */
    void release(int cx, int cz);

    RawTerrain terrain();

    /** What earlier searches learned about this world's regions. */
    TerrainMemory memory();
}
