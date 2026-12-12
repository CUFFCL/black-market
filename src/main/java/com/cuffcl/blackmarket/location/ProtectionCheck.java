package com.cuffcl.blackmarket.location;

import org.bukkit.World;

/**
 * One protection system (Lands, WorldGuard...). The market only appears where every check agrees, so
 * it never bypasses an existing protection plugin.
 */
public interface ProtectionCheck {

    String name();

    /**
     * @return null when the rectangle (the whole market footprint plus buffer) is free, otherwise a short
     *         reason. Called on the main thread.
     */
    String deny(World world, int minX, int minZ, int maxX, int maxZ);

    /** Whether a single point is inside protected land (used for the optional buyer reveal). */
    default boolean protectedAt(World world, int x, int z) {
        return deny(world, x, z, x, z) != null;
    }
}
