package com.cuffcl.blackmarket.util;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class ChunksTest {
    /** The packing every caller used before the helper existed; stored keys must keep their values. */
    private static long legacy(int blockX, int blockZ) {
        return ((long) (blockX >> 4) << 32) ^ ((blockZ >> 4) & 0xffffffffL);
    }

    @Test
    void blockKeysMatchThePreviousPackingIncludingNegativeCoordinates() {
        int[] coords = {0, 1, 15, 16, -1, -16, -17, 12_345, -30_000_000, 29_999_999};
        for (int x : coords) {
            for (int z : coords) {
                assertEquals(legacy(x, z), Chunks.keyOfBlock(x, z), x + "," + z);
            }
        }
    }

    @Test
    void positionsAreFlooredToTheirBlock() {
        assertEquals(Chunks.keyOfBlock(-1, -1), Chunks.keyOfBlock(-0.5, -0.01));
        assertEquals(Chunks.keyOfBlock(15, 15), Chunks.keyOfBlock(15.99, 15.5));
        assertNotEquals(Chunks.keyOfBlock(15, 0), Chunks.keyOfBlock(16.0, 0));
    }

    @Test
    void chunkKeysRoundTripThroughHoldAndRelease() {
        long key = Chunks.key(-3, 7);
        assertEquals(-3, (int) (key >> 32));
        assertEquals(7, (int) key);
    }
}
