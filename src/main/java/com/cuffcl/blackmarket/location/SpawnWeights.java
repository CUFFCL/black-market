package com.cuffcl.blackmarket.location;

import com.cuffcl.blackmarket.location.LocationSettings.Area;
import com.cuffcl.blackmarket.location.TerrainValidator.BlockView;
import java.math.BigDecimal;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

/**
 * How likely a safe place is to be chosen. Every safe place the search finds gets a weight; the market
 * is then drawn from several safe places in proportion to their weights (see {@link LocationSearch}).
 *
 * <p>weight = climate x area x recent, where
 * <ul>
 *   <li><b>climate</b> comes from the biome key and the ground: a staff override for the biome wins;
 *       otherwise the lowest of the matching categories frozen biome, snowy biome and snow- or
 *       ice-covered ground, or {@code other-biomes} when none matches. The ground test is what catches
 *       maps that give snowy land an ordinary biome;</li>
 *   <li><b>area</b> multiplies the weights of every staff-defined rectangle the place lies in (for
 *       example the coordinates of Antarctica on the map);</li>
 *   <li><b>recent</b> lowers places close to the last markets.</li>
 * </ul>
 * A weight of 0 means never. Pure logic, unit tested.
 */
public record SpawnWeights(double snowy, double frozen, double iceCovered, double other, double iceCoveredShare,
                           List<BiomePattern> snowyPatterns, List<BiomePattern> frozenPatterns, List<BiomeRule> overrides,
                           List<WeightedArea> areas, int recentCount, int recentDistance, double recentWeight,
                           double poolWeight, int maxCandidates, Fallback fallback, double fallbackMinWeight, int maxPostpones) {

    public static final double MAX_WEIGHT = 100;

    /** What to do when every safe place found has a low weight. */
    public enum Fallback {
        /** Choose among them anyway, by weight. The market always opens. */
        ACCEPT,
        /** Postpone and search again later, at most {@code max-postpones} times in a row; then accept. */
        POSTPONE
    }

    /** A staff rule for biome keys. */
    public record BiomeRule(BiomePattern pattern, double weight) {
    }

    /** A staff rectangle with a weight, for example a continent or a latitude band. */
    public record WeightedArea(String name, String world, Area area, double weight) {
        public boolean contains(String otherWorld, int x, int z) {
            return world.equalsIgnoreCase(otherWorld) && area.contains(x, z);
        }
    }

    /** Where a market was. */
    public record RecentSpot(String world, int x, int z, long at) {
    }

    /** A weight and how it came about, for staff. */
    public record Weight(double value, double climate, String climateRule, double area, String areaRule, double recent,
                         String recentRule) {
        public String describe() {
            return fmt(value) + " = climate " + fmt(climate) + " (" + climateRule + ") x area " + fmt(area) + " (" + areaRule
                    + ") x recent " + fmt(recent) + " (" + recentRule + ")";
        }
    }

    /** A weight for people: up to six significant digits, no trailing zeros. */
    static String fmt(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) {
            return Long.toString((long) v);
        }
        return new BigDecimal(v).round(new MathContext(6)).stripTrailingZeros().toPlainString();
    }

    /** Ground that counts as snow or ice covered. */
    public static final Set<Material> SNOW_AND_ICE = EnumSet.of(Material.SNOW, Material.SNOW_BLOCK, Material.POWDER_SNOW, Material.ICE,
            Material.PACKED_ICE, Material.BLUE_ICE, Material.FROSTED_ICE);

    public static final List<String> DEFAULT_SNOWY = List.of("*snow*", "grove", "jagged_peaks");
    public static final List<String> DEFAULT_FROZEN = List.of("*frozen*", "*ice*", "*glacier*", "*polar*", "*arctic*", "*tundra*");

    public static SpawnWeights defaults() {
        return from(null, new ArrayList<>());
    }

    /**
     * The share of the market area's columns whose top is snow or ice: the surface block itself, or a snow
     * layer lying on it.
     */
    public static double snowShare(BlockView view, int x, int z, int radius) {
        int snowy = 0;
        int columns = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int g = view.surfaceY(x + dx, z + dz);
                if (g < view.minY()) {
                    continue;
                }
                columns++;
                if (SNOW_AND_ICE.contains(view.type(x + dx, g, z + dz)) || SNOW_AND_ICE.contains(view.type(x + dx, g + 1, z + dz))) {
                    snowy++;
                }
            }
        }
        return columns == 0 ? 0 : (double) snowy / columns;
    }

    /** The climate part only (biome and ground). */
    public double climate(String biome, double snowShare, StringBuilder rule) {
        for (BiomeRule override : overrides) {
            if (override.pattern().matches(biome)) {
                rule.append("biome rule '").append(override.pattern().text()).append("'");
                return override.weight();
            }
        }
        double weight = Double.MAX_VALUE;
        String name = null;
        for (BiomePattern p : frozenPatterns) {
            if (p.matches(biome)) {
                weight = frozen;
                name = "frozen biome ('" + p.text() + "')";
                break;
            }
        }
        for (BiomePattern p : snowyPatterns) {
            if (p.matches(biome)) {
                if (snowy < weight) {
                    weight = snowy;
                    name = "snowy biome ('" + p.text() + "')";
                }
                break;
            }
        }
        if (snowShare >= iceCoveredShare && iceCovered < weight) {
            weight = iceCovered;
            name = "snow- or ice-covered ground (" + Math.round(snowShare * 100) + "% of the market area)";
        }
        if (name == null) {
            rule.append("other biomes");
            return other;
        }
        rule.append(name);
        return weight;
    }

    public Weight evaluate(String world, int x, int z, String biome, double snowShare, List<RecentSpot> recent) {
        StringBuilder climateRule = new StringBuilder();
        double climate = climate(biome, snowShare, climateRule);
        double area = 1;
        List<String> names = new ArrayList<>();
        for (WeightedArea a : areas) {
            if (a.contains(world, x, z)) {
                area *= a.weight();
                names.add(a.name() + " x" + fmt(a.weight()));
            }
        }
        double recentFactor = 1;
        String recentRule = "no recent market nearby";
        if (recentDistance > 0 && recent != null) {
            long limit = (long) recentDistance * recentDistance;
            int checked = 0;
            for (RecentSpot spot : recent) {
                if (checked++ >= recentCount) {
                    break;
                }
                long dx = (long) spot.x() - x;
                long dz = (long) spot.z() - z;
                if (spot.world().equalsIgnoreCase(world) && dx * dx + dz * dz < limit) {
                    recentFactor = recentWeight;
                    recentRule = "within " + recentDistance + " blocks of a recent market at " + spot.x() + ", " + spot.z();
                    break;
                }
            }
        }
        double value = climate * area * recentFactor;
        return new Weight(value, climate, climateRule.toString(), area, names.isEmpty() ? "no weighted area" : String.join(", ", names),
                recentFactor, recentRule);
    }

    // ---------------------------------------------------------------- configuration

    private static double weight(ConfigurationSection c, String path, double def, List<String> problems, String where) {
        // get(path) also looks at the bundled defaults, so a file from an older version without the key works
        Object raw = c == null ? null : c.get(path);
        if (raw == null) {
            return def;
        }
        double v = raw instanceof Number n ? n.doubleValue() : Double.NaN;
        if (!(v >= 0) || v > MAX_WEIGHT) {
            problems.add(where + path + " must be a number from 0 to " + (int) MAX_WEIGHT + "; using " + fmt(def));
            return def;
        }
        return v;
    }

    private static List<BiomePattern> patterns(ConfigurationSection c, String path, List<String> def, List<String> problems, String where) {
        List<String> raw = c != null && c.contains(path) ? c.getStringList(path) : def;
        List<BiomePattern> out = new ArrayList<>();
        for (String s : raw) {
            BiomePattern p = BiomePattern.of(s);
            if (p == null) {
                problems.add(where + path + ": '" + s + "' is not a biome pattern (letters, digits, _ - . / : and *)");
            } else {
                out.add(p);
            }
        }
        return List.copyOf(out);
    }

    /** Reads the {@code location} section of config.yml. Problems are added to the list; safe defaults are used. */
    public static SpawnWeights from(ConfigurationSection location, List<String> problems) {
        String where = "config.yml location.spawn-weights.";
        ConfigurationSection w = location == null ? null : location.getConfigurationSection("spawn-weights");
        double snowy = weight(w, "snowy-biomes", 0.10, problems, where);
        double frozen = weight(w, "frozen-biomes", 0.10, problems, where);
        double ice = weight(w, "ice-covered-ground", 0.10, problems, where);
        double other = weight(w, "other-biomes", 1.0, problems, where);
        double share = w == null ? 0.5 : w.getDouble("ice-covered-share", 0.5);
        if (!(share > 0) || share > 1) {
            problems.add(where + "ice-covered-share must be above 0 and at most 1; using 0.5");
            share = 0.5;
        }
        List<BiomePattern> snowyPatterns = patterns(w, "snowy-patterns", DEFAULT_SNOWY, problems, where);
        List<BiomePattern> frozenPatterns = patterns(w, "frozen-patterns", DEFAULT_FROZEN, problems, where);
        List<BiomeRule> overrides = new ArrayList<>();
        Map<String, Object> rules = new LinkedHashMap<>();
        if (w != null && w.getConfigurationSection("biomes") != null) {
            ConfigurationSection o = w.getConfigurationSection("biomes");
            for (String key : o.getKeys(false)) {
                rules.put(key, o.get(key));
            }
        } else if (w != null && w.get("biomes") instanceof Map<?, ?> map) {
            map.forEach((k, v) -> rules.put(String.valueOf(k), v));
        }
        {
            for (Map.Entry<String, Object> rule : rules.entrySet()) {
                String key = rule.getKey();
                BiomePattern p = BiomePattern.of(key);
                double v = rule.getValue() instanceof Number n ? n.doubleValue() : Double.NaN;
                if (p == null || !(v >= 0) || v > MAX_WEIGHT) {
                    problems.add(where + "biomes: '" + key + "' is ignored (a biome pattern with a weight from 0 to " + (int) MAX_WEIGHT + ")");
                } else {
                    overrides.add(new BiomeRule(p, v));
                }
            }
        }
        List<WeightedArea> areas = new ArrayList<>();
        if (location != null) {
            for (Map<?, ?> raw : location.getMapList("weighted-areas")) {
                try {
                    String name = String.valueOf(raw.get("name"));
                    String world = String.valueOf(raw.get("world"));
                    Area area = new Area(num(raw.get("min-x")), num(raw.get("max-x")), num(raw.get("min-z")), num(raw.get("max-z")));
                    double v = ((Number) raw.get("weight")).doubleValue();
                    if (!area.valid() || !(v >= 0) || v > MAX_WEIGHT || raw.get("world") == null) {
                        throw new IllegalArgumentException();
                    }
                    areas.add(new WeightedArea(name, world, area, v));
                } catch (RuntimeException e) {
                    problems.add("config.yml location.weighted-areas: an entry is ignored (it needs name, world, min-x, max-x, min-z,"
                            + " max-z with min below max, and weight from 0 to " + (int) MAX_WEIGHT + ")");
                }
            }
        }
        ConfigurationSection r = location == null ? null : location.getConfigurationSection("recent-locations");
        int remember = r == null ? 8 : clamp(r.getInt("remember", 8), 0, 100);
        int distance = r == null ? 1000 : clamp(r.getInt("min-distance", 1000), 0, 1_000_000);
        double recentWeight = weight(r, "weight", 0.05, problems, "config.yml location.recent-locations.");
        ConfigurationSection sel = location == null ? null : location.getConfigurationSection("selection");
        double pool = sel == null ? 2.0 : sel.getDouble("pool-weight", 2.0);
        if (!(pool > 0) || pool > 100) {
            problems.add("config.yml location.selection.pool-weight must be above 0 and at most 100; using 2");
            pool = 2.0;
        }
        int maxCandidates = sel == null ? 8 : clamp(sel.getInt("max-candidates", 8), 1, 32);
        Fallback fallback = Fallback.ACCEPT;
        if (sel != null && sel.contains("fallback")) {
            try {
                fallback = Fallback.valueOf(sel.getString("fallback", "ACCEPT").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                problems.add("config.yml location.selection.fallback must be ACCEPT or POSTPONE; using ACCEPT");
            }
        }
        double minWeight = weight(sel, "fallback-min-weight", 0.5, problems, "config.yml location.selection.");
        int postpones = sel == null ? 2 : clamp(sel.getInt("max-postpones", 2), 0, 20);
        return new SpawnWeights(snowy, frozen, ice, other, share, snowyPatterns, frozenPatterns, List.copyOf(overrides), List.copyOf(areas),
                remember, distance, recentWeight, pool, maxCandidates, fallback, minWeight, postpones);
    }

    private static int num(Object o) {
        return ((Number) o).intValue();
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
