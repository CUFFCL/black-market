package com.cuffcl.blackmarket.location;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;

/** Validated view of the {@code location} section of config.yml. */
public record LocationSettings(List<String> worlds, boolean useWorldBorder, int borderMargin, Map<String, Area> bounds,
                               int maxAttempts, boolean generateChunks, int maxNewChunks, int footprintRadius, int headroom,
                               int maxHeightDifference, int maxDrop, int minY, int maxY, boolean requireSky,
                               int claimBuffer, int minSpawnDistance, int minPlayerDistance, Set<String> deniedBiomes,
                               List<Exclusion> exclusions, SpawnWeights weights, List<String> problems) {

    /** A rectangle on the map plane. */
    public record Area(int minX, int maxX, int minZ, int maxZ) {
        public boolean valid() {
            return minX <= maxX && minZ <= maxZ;
        }

        public boolean contains(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }

        public Area intersect(Area o) {
            return new Area(Math.max(minX, o.minX), Math.min(maxX, o.maxX), Math.max(minZ, o.minZ), Math.min(maxZ, o.maxZ));
        }

        public Area shrink(int margin) {
            return new Area(minX + margin, maxX - margin, minZ + margin, maxZ - margin);
        }
    }

    /** A circle where the market must never appear (spawn, event areas, cities). */
    public record Exclusion(String name, String world, int x, int z, int radius) {
        public boolean blocks(String otherWorld, int minX, int minZ, int maxX, int maxZ) {
            if (!world.equalsIgnoreCase(otherWorld)) {
                return false;
            }
            int nearestX = Math.max(minX, Math.min(x, maxX));
            int nearestZ = Math.max(minZ, Math.min(z, maxZ));
            long dx = nearestX - x;
            long dz = nearestZ - z;
            return dx * dx + dz * dz <= (long) radius * radius;
        }
    }

    public boolean biomeDenied(String biomeKey) {
        String key = biomeKey.toLowerCase(Locale.ROOT);
        String path = key.contains(":") ? key.substring(key.indexOf(':') + 1) : key;
        for (String denied : deniedBiomes) {
            if (key.equals(denied) || path.equals(denied) || (denied.startsWith("*") && path.contains(denied.substring(1)))) {
                return true;
            }
        }
        return false;
    }

    public static LocationSettings from(ConfigurationSection c) {
        List<String> problems = new ArrayList<>();
        List<String> worlds = new ArrayList<>(c.getStringList("worlds"));
        if (worlds.isEmpty()) {
            problems.add("config.yml location.worlds is empty; using 'world'");
            worlds.add("world");
        }
        Map<String, Area> bounds = new HashMap<>();
        ConfigurationSection b = c.getConfigurationSection("bounds");
        if (b != null) {
            for (String world : b.getKeys(false)) {
                ConfigurationSection w = b.getConfigurationSection(world);
                if (w != null) {
                    Area area = new Area(w.getInt("min-x"), w.getInt("max-x"), w.getInt("min-z"), w.getInt("max-z"));
                    if (area.valid() && area.maxX() > area.minX() && area.maxZ() > area.minZ()) {
                        bounds.put(world, area);
                    } else {
                        problems.add("config.yml location.bounds." + world + " is ignored: min-x must be below max-x and min-z below max-z");
                    }
                }
            }
        }
        Set<String> denied = new HashSet<>();
        for (String s : c.getStringList("denied-biomes")) {
            denied.add(s.toLowerCase(Locale.ROOT));
        }
        List<Exclusion> exclusions = new ArrayList<>();
        for (Map<?, ?> raw : c.getMapList("exclusions")) {
            try {
                exclusions.add(new Exclusion(String.valueOf(raw.get("name")), String.valueOf(raw.get("world")),
                        ((Number) raw.get("x")).intValue(), ((Number) raw.get("z")).intValue(),
                        Math.max(1, ((Number) raw.get("radius")).intValue())));
            } catch (RuntimeException broken) {
                problems.add("config.yml location.exclusions: an entry is ignored (it needs name, world, x, z and radius)");
            }
        }
        int minY = c.getInt("min-y", 50);
        int maxY = c.getInt("max-y", 200);
        if (minY >= maxY) {
            problems.add("config.yml location.min-y (" + minY + ") must be below location.max-y (" + maxY + "); using 50 and 200");
            minY = 50;
            maxY = 200;
        }
        return new LocationSettings(List.copyOf(worlds), c.getBoolean("use-world-border", true), Math.max(0, c.getInt("border-margin", 64)),
                Map.copyOf(bounds), clamp(c.getInt("max-attempts", 60), 1, 500), c.getBoolean("generate-chunks", false),
                clamp(c.getInt("max-new-chunks-per-search", 48), 0, 256),
                clamp(c.getInt("footprint-radius", 3), 1, 8), clamp(c.getInt("headroom", 4), 2, 16),
                clamp(c.getInt("max-height-difference", 2), 0, 8), clamp(c.getInt("max-drop", 4), 1, 32), minY,
                maxY, c.getBoolean("require-sky", true), clamp(c.getInt("claim-buffer-blocks", 16), 0, 256),
                Math.max(0, c.getInt("min-distance-from-spawn", 200)), Math.max(0, c.getInt("min-distance-from-players", 0)),
                Set.copyOf(denied), List.copyOf(exclusions), SpawnWeights.from(c, problems), List.copyOf(problems));
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
