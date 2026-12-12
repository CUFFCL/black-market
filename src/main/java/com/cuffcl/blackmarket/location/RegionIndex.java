package com.cuffcl.blackmarket.location;

import com.cuffcl.blackmarket.location.LocationSettings.Area;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Where a world actually has terrain on disk.
 *
 * <p>A world is stored in region files ({@code r.X.Z.mca}), 32 by 32 chunks each. Listing those files
 * tells, without loading anything, which parts of the world exist; the first 4 KiB of a region file
 * tell which of its 1,024 chunks are stored. The location search draws its candidates from here, so
 * it lands on the real map however large the world border is and however small the map is inside it.
 */
public final class RegionIndex {
    private static final Pattern NAME = Pattern.compile("r\\.(-?\\d{1,7})\\.(-?\\d{1,7})\\.mca");
    /** A region file holding only its 8 KiB of tables stores no chunk. */
    private static final long EMPTY_FILE = 8192;

    /** One region file. Region (0,0) covers blocks 0..511. */
    public record Region(int x, int z) {
        public Area blocks() {
            return new Area(x << 9, (x << 9) + 511, z << 9, (z << 9) + 511);
        }

        public static Region ofChunk(int cx, int cz) {
            return new Region(cx >> 5, cz >> 5);
        }

        public static Region ofBlock(int x, int z) {
            return new Region(x >> 9, z >> 9);
        }
    }

    private final List<Region> regions;
    private final Set<Region> set;
    private final Path directory;
    private final long scannedAt;

    private RegionIndex(Collection<Region> regions, Path directory, long scannedAt) {
        this.regions = List.copyOf(regions);
        this.set = new HashSet<>(regions);
        this.directory = directory;
        this.scannedAt = scannedAt;
    }

    public static RegionIndex of(Collection<Region> regions, Path directory, long scannedAt) {
        return new RegionIndex(regions, directory, scannedAt);
    }

    /** Parses {@code r.-3.12.mca}; null for anything else. */
    public static Region parse(String fileName) {
        Matcher m = NAME.matcher(fileName);
        if (!m.matches()) {
            return null;
        }
        return new Region(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)));
    }

    /** Lists the region files that store at least one chunk. Reads no chunk data. Call off the server thread. */
    public static RegionIndex scan(Path directory, long now) throws IOException {
        List<Region> found = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "r.*.mca")) {
            for (Path file : stream) {
                Region region = parse(file.getFileName().toString());
                if (region != null && Files.size(file) > EMPTY_FILE) {
                    found.add(region);
                }
            }
        }
        return new RegionIndex(found, directory, now);
    }

    public Path directory() {
        return directory;
    }

    public long scannedAt() {
        return scannedAt;
    }

    public int size() {
        return regions.size();
    }

    public boolean isEmpty() {
        return regions.isEmpty();
    }

    public boolean has(Region region) {
        return set.contains(region);
    }

    public Path file(Region region) {
        return directory == null ? null : directory.resolve("r." + region.x() + "." + region.z() + ".mca");
    }

    /** Regions that overlap the area. */
    public List<Region> within(Area area) {
        List<Region> out = new ArrayList<>();
        for (Region r : regions) {
            Area b = r.blocks();
            if (b.maxX() >= area.minX() && b.minX() <= area.maxX() && b.maxZ() >= area.minZ() && b.minZ() <= area.maxZ()) {
                out.add(r);
            }
        }
        return out;
    }

    /** Block rectangle around all regions, or null when there are none. */
    public Area bounds() {
        if (regions.isEmpty()) {
            return null;
        }
        int minX = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (Region r : regions) {
            minX = Math.min(minX, r.x());
            maxX = Math.max(maxX, r.x());
            minZ = Math.min(minZ, r.z());
            maxZ = Math.max(maxZ, r.z());
        }
        return new Area(minX << 9, (maxX << 9) + 511, minZ << 9, (maxZ << 9) + 511);
    }

    /**
     * Which chunks a region file stores, from its location table: 1,024 entries of four bytes, zero for a
     * chunk that was never saved. Bit {@code (cz & 31) * 32 + (cx & 31)}.
     */
    public static BitSet parseHeader(byte[] table) {
        BitSet chunks = new BitSet(1024);
        int entries = Math.min(1024, table.length / 4);
        for (int i = 0; i < entries; i++) {
            if ((table[i * 4] | table[i * 4 + 1] | table[i * 4 + 2] | table[i * 4 + 3]) != 0) {
                chunks.set(i);
            }
        }
        return chunks;
    }

    /** Reads only the first 4 KiB of the file. Call off the server thread. */
    public static BitSet readHeader(Path file) throws IOException {
        byte[] table = new byte[4096];
        try (InputStream in = Files.newInputStream(file)) {
            int read = in.readNBytes(table, 0, table.length);
            if (read < table.length) {
                return new BitSet(1024);
            }
        }
        return parseHeader(table);
    }

    public static int bit(int cx, int cz) {
        return (cz & 31) * 32 + (cx & 31);
    }
}
