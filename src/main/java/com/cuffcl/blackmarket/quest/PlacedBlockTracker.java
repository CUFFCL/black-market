package com.cuffcl.blackmarket.quest;

import java.util.LinkedHashSet;
import java.util.UUID;

/**
 * Remembers blocks that players placed, so breaking them again gives no quest progress (the classic
 * place-and-break farm). Bounded: the oldest entries are forgotten first.
 */
public final class PlacedBlockTracker {
    private record Key(UUID world, int x, int y, int z) {
    }

    private final LinkedHashSet<Key> placed = new LinkedHashSet<>();
    private final int capacity;

    public PlacedBlockTracker(int capacity) {
        this.capacity = Math.max(16, capacity);
    }

    public void placed(UUID world, int x, int y, int z) {
        Key key = new Key(world, x, y, z);
        placed.remove(key);
        placed.add(key);
        if (placed.size() > capacity) {
            var it = placed.iterator();
            it.next();
            it.remove();
        }
    }

    /** True when the block was placed by a player; the entry is then forgotten because the block is gone. */
    public boolean brokenWasPlaced(UUID world, int x, int y, int z) {
        return placed.remove(new Key(world, x, y, z));
    }

    public int size() {
        return placed.size();
    }
}
