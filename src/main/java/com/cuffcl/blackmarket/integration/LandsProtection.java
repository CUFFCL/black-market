package com.cuffcl.blackmarket.integration;

import com.cuffcl.blackmarket.location.ProtectionCheck;
import me.angeschossen.lands.api.LandsIntegration;
import me.angeschossen.lands.api.land.LandWorld;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

/**
 * Lands claims through the official LandsAPI. A position is refused when any chunk touched by the
 * footprint (plus buffer) belongs to a land. Only loaded when Lands is installed.
 */
public final class LandsProtection implements ProtectionCheck {
    private final LandsIntegration lands;

    public LandsProtection(Plugin plugin) {
        this.lands = LandsIntegration.of(plugin);
    }

    @Override
    public String name() {
        return "Lands";
    }

    @Override
    public String deny(World world, int minX, int minZ, int maxX, int maxZ) {
        LandWorld landWorld = lands.getWorld(world);
        if (landWorld == null) {
            // Lands does not manage this world
            return null;
        }
        for (int cx = minX >> 4; cx <= maxX >> 4; cx++) {
            for (int cz = minZ >> 4; cz <= maxZ >> 4; cz++) {
                if (landWorld.getLandByUnloadedChunk(cx, cz) != null) {
                    return "claimed land";
                }
            }
        }
        return null;
    }
}
