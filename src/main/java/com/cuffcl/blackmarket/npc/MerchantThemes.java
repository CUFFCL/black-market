package com.cuffcl.blackmarket.npc;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;

/**
 * The merchant's regional looks (1.0.12): a curated set of themes (skin pool, props, the climate the clothing is
 * made for) and the rules that pick one for the place where a market opens. Pure: the same place and settings
 * always give the same theme, and the same market always the same skin of its pool.
 *
 * <p>The choice, in this order:
 * <ol>
 *   <li>the test override, when staff set one;</li>
 *   <li>a staff-drawn region (block rectangle) around the place;</li>
 *   <li>the broad Earth region of the place, when the Earth map's edges are set (equirectangular: the west edge
 *       is 180 degrees west, the north edge 90 degrees north);</li>
 *   <li>the climate of the biome and the ground (snow or ice, desert, jungle, savanna);</li>
 *   <li>the fallback theme.</li>
 * </ol>
 * A cultural theme from 3 is replaced by the climate's theme when the clothing clearly does not fit the ground
 * (light clothing on snow, a heavy winter coat in a desert or jungle). Staff regions and the override are used
 * as they are.
 */
public final class MerchantThemes {
    /** What the clothing is made for. */
    public enum Climate { ANY, COLD, TEMPERATE, WARM, HOT, UNKNOWN }

    /** The climate of a place, from its biome and ground. */
    public enum Place { COLD, HOT_DRY, HOT_WET, SAVANNA, UNKNOWN }

    public record Prop(String block, double x, double y, double z, double scale) {
    }

    public record Theme(String id, String name, Climate climate, List<String> skins, List<Prop> props) {
    }

    /** A staff-drawn rectangle in block coordinates. */
    public record Region(String name, String world, int minX, int maxX, int minZ, int maxZ, String theme) {
        boolean contains(String w, double x, double z) {
            return world.equalsIgnoreCase(w) && x >= minX && x <= maxX + 1 && z >= minZ && z <= maxZ + 1;
        }
    }

    /** A broad Earth region in degrees. */
    public record EarthRegion(String name, double minLat, double maxLat, double minLon, double maxLon, String theme) {
        boolean contains(double lat, double lon) {
            return lat >= minLat && lat <= maxLat && lon >= minLon && lon <= maxLon;
        }
    }

    /** Where the Earth map lies: its edges in block coordinates. */
    public record EarthMap(String world, double westX, double eastX, double northZ, double southZ) {
        public boolean usable() {
            return !world.isBlank() && eastX > westX && southZ > northZ;
        }

        /** {lat, lon} of a block position, or null outside the map. */
        public double[] latLon(String w, double x, double z) {
            if (!usable() || !world.equalsIgnoreCase(w) || x < westX || x > eastX || z < northZ || z > southZ) {
                return null;
            }
            double lon = -180 + 360 * (x - westX) / (eastX - westX);
            double lat = 90 - 180 * (z - northZ) / (southZ - northZ);
            return new double[] {lat, lon};
        }
    }

    /** The result: the theme, the skin of its pool for this market, and why. */
    public record Choice(Theme theme, String skin, String reason) {
    }

    private final boolean enabled;
    private final boolean props;
    private final String fallback;
    private final String override;
    private final Map<String, Theme> themes;
    private final EarthMap earth;
    private final List<EarthRegion> earthRegions;
    private final List<Region> regions;
    private final Map<Place, List<String>> climatePatterns;
    private final Map<Place, String> climateThemes;

    public MerchantThemes(boolean enabled, boolean props, String fallback, String override, Map<String, Theme> themes, EarthMap earth,
                          List<EarthRegion> earthRegions, List<Region> regions, Map<Place, List<String>> climatePatterns,
                          Map<Place, String> climateThemes) {
        this.enabled = enabled;
        this.props = props;
        this.themes = themes;
        this.fallback = themes.containsKey(fallback) ? fallback : themes.keySet().iterator().next();
        this.override = override == null ? "" : override.trim().toLowerCase(Locale.ROOT);
        this.earth = earth;
        this.earthRegions = earthRegions;
        this.regions = regions;
        this.climatePatterns = climatePatterns;
        this.climateThemes = climateThemes;
    }

    public boolean enabled() {
        return enabled;
    }

    public boolean props() {
        return props;
    }

    public Theme fallback() {
        return themes.get(fallback);
    }

    public String override() {
        return override;
    }

    public Map<String, Theme> themes() {
        return themes;
    }

    public Theme get(String id) {
        return id == null ? null : themes.get(id.toLowerCase(Locale.ROOT));
    }

    public EarthMap earth() {
        return earth;
    }

    public List<Region> regions() {
        return regions;
    }

    public List<EarthRegion> earthRegions() {
        return earthRegions;
    }

    // ---------------------------------------------------------------- the choice

    /**
     * The theme for a place. {@code biome} is the biome key ("minecraft:desert"), {@code ground} the block under
     * the merchant ("minecraft:snow_block"); either may be null. {@code eventId} picks the skin of the pool.
     */
    public Choice choose(String world, double x, double z, String biome, String ground, String eventId) {
        if (!override.isEmpty() && themes.containsKey(override)) {
            return pick(themes.get(override), "the test look set by staff", eventId);
        }
        if (!enabled) {
            return pick(fallback(), "regional looks are off", eventId);
        }
        for (Region r : regions) {
            if (r.contains(world, x, z) && themes.containsKey(r.theme())) {
                return pick(themes.get(r.theme()), "inside the region '" + r.name() + "'", eventId);
            }
        }
        Place place = place(biome, ground);
        double[] ll = earth.latLon(world, x, z);
        if (ll != null) {
            for (EarthRegion r : earthRegions) {
                if (r.contains(ll[0], ll[1]) && themes.containsKey(r.theme())) {
                    Theme t = themes.get(r.theme());
                    String where = String.format(Locale.ROOT, "Earth region %s (%.1f%s %.1f%s)", r.name(), Math.abs(ll[0]), ll[0] >= 0 ? "N" : "S",
                            Math.abs(ll[1]), ll[1] >= 0 ? "E" : "W");
                    Theme fit = climateTheme(place);
                    if (fit != null && clashes(t.climate(), place)) {
                        return pick(fit, where + ", but the ground there is " + describe(place) + ", so the " + fit.name() + " fits better", eventId);
                    }
                    return pick(t, where, eventId);
                }
            }
        }
        Theme byClimate = climateTheme(place);
        if (byClimate != null) {
            return pick(byClimate, "the " + describe(place) + " ground" + (biome == null ? "" : " (" + biome + ")"), eventId);
        }
        return pick(fallback(), ll == null && !earth.usable() ? "no region matched (the Earth map's edges are not set)" : "no region or climate matched",
                eventId);
    }

    private Theme climateTheme(Place place) {
        String id = climateThemes.get(place);
        return id == null ? null : themes.get(id);
    }

    /** Light clothing on snow, or a winter coat in a hot place. */
    static boolean clashes(Climate clothing, Place place) {
        return switch (place) {
            case COLD -> clothing == Climate.HOT || clothing == Climate.WARM;
            case HOT_DRY, HOT_WET, SAVANNA -> clothing == Climate.COLD;
            default -> false;
        };
    }

    private static String describe(Place p) {
        return switch (p) {
            case COLD -> "snowy";
            case HOT_DRY -> "desert";
            case HOT_WET -> "tropical";
            case SAVANNA -> "savanna";
            default -> "unknown";
        };
    }

    private static Choice pick(Theme t, String reason, String eventId) {
        String skin = "";
        if (!t.skins().isEmpty()) {
            int h = eventId == null ? 0 : eventId.hashCode();
            skin = t.skins().get(Math.floorMod(h, t.skins().size()));
        }
        return new Choice(t, skin, reason);
    }

    /** The climate of a place: snow or ice on the ground counts first, then the biome's name. */
    public Place place(String biome, String ground) {
        String g = ground == null ? "" : strip(ground);
        if (g.equals("snow") || g.equals("snow_block") || g.equals("powder_snow") || g.endsWith("ice")) {
            return Place.COLD;
        }
        if (biome == null || biome.isBlank()) {
            return Place.UNKNOWN;
        }
        for (Map.Entry<Place, List<String>> e : climatePatterns.entrySet()) {
            for (String pattern : e.getValue()) {
                if (matches(pattern, biome)) {
                    return e.getKey();
                }
            }
        }
        return Place.UNKNOWN;
    }

    private static String strip(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        int colon = k.indexOf(':');
        return colon >= 0 ? k.substring(colon + 1) : k;
    }

    /** "*snow*" style patterns; a pattern without "namespace:" matches the biome's path in every namespace. */
    static boolean matches(String pattern, String biome) {
        String p = pattern.toLowerCase(Locale.ROOT).trim();
        String b = biome.toLowerCase(Locale.ROOT);
        String target = p.contains(":") ? b : strip(b);
        String regex = "\\Q" + p.replace("*", "\\E.*\\Q") + "\\E";
        return target.matches(regex);
    }

    // ---------------------------------------------------------------- loading

    /**
     * {@code themesYml} is themes.yml (themes, Earth map, regions, climate); {@code merchant} the merchant section of
     * config.yml (themes.enabled, props, fallback, override).
     */
    public static MerchantThemes from(ConfigurationSection themesYml, ConfigurationSection merchant, List<String> problems) {
        Map<String, Theme> themes = new LinkedHashMap<>();
        ConfigurationSection ts = themesYml == null ? null : themesYml.getConfigurationSection("themes");
        if (ts != null) {
            for (String id : ts.getKeys(false)) {
                ConfigurationSection t = ts.getConfigurationSection(id);
                if (t == null) {
                    continue;
                }
                String key = id.toLowerCase(Locale.ROOT);
                if (!key.matches("[a-z0-9_-]{1,32}")) {
                    problems.add("themes.yml themes." + id + ": a theme name may only use letters, digits, - and _");
                    continue;
                }
                Climate climate;
                try {
                    climate = Climate.valueOf(t.getString("climate", "ANY").trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    problems.add("themes.yml themes." + id + ".climate: ANY, COLD, TEMPERATE, WARM or HOT");
                    climate = Climate.ANY;
                }
                List<Prop> props = new ArrayList<>();
                for (Map<?, ?> raw : t.getMapList("props")) {
                    Object block = raw.get("block");
                    if (block == null) {
                        continue;
                    }
                    props.add(new Prop(String.valueOf(block), num(raw.get("x")), num(raw.get("y")), num(raw.get("z")),
                            raw.get("scale") == null ? 1 : num(raw.get("scale"))));
                    if (props.size() >= 8) {
                        break;
                    }
                }
                themes.put(key, new Theme(key, t.getString("name", id), climate, List.copyOf(t.getStringList("skins")), List.copyOf(props)));
            }
        }
        if (!themes.containsKey("default")) {
            themes.put("default", new Theme("default", "Black Market Trader", Climate.ANY, List.of(), List.of()));
        }
        String fallback = merchant == null ? "default" : merchant.getString("themes.fallback", "default").trim().toLowerCase(Locale.ROOT);
        if (!themes.containsKey(fallback)) {
            problems.add("config.yml merchant.themes.fallback: unknown theme '" + fallback + "'; using 'default'");
            fallback = "default";
        }
        String override = merchant == null ? "" : merchant.getString("themes.override", "");
        if (override == null || override.trim().equalsIgnoreCase("none")) {
            override = "";
        }
        if (override != null && !override.isBlank() && !themes.containsKey(override.trim().toLowerCase(Locale.ROOT))) {
            problems.add("config.yml merchant.themes.override: unknown theme '" + override + "'; the looks are chosen by region");
            override = "";
        }
        ConfigurationSection em = themesYml == null ? null : themesYml.getConfigurationSection("earth-map");
        EarthMap earth = em == null ? new EarthMap("", 0, 0, 0, 0)
                : new EarthMap(em.getString("world", ""), em.getDouble("west-x"), em.getDouble("east-x"), em.getDouble("north-z"), em.getDouble("south-z"));
        if (!earth.world().isBlank() && !earth.usable()) {
            problems.add("themes.yml earth-map: east-x must be larger than west-x and south-z larger than north-z; Earth regions are not used");
        }
        List<EarthRegion> earthRegions = new ArrayList<>();
        if (themesYml != null) {
            for (Map<?, ?> raw : themesYml.getMapList("earth-regions")) {
                double[] lat = pair(raw.get("lat"));
                double[] lon = pair(raw.get("lon"));
                String theme = String.valueOf(raw.get("theme")).toLowerCase(Locale.ROOT);
                if (lat == null || lon == null || !themes.containsKey(theme)) {
                    problems.add("themes.yml earth-regions: '" + raw.get("name") + "' is ignored (it needs lat: [min, max], lon: [min, max] and a known theme)");
                    continue;
                }
                earthRegions.add(new EarthRegion(String.valueOf(raw.get("name")), lat[0], lat[1], lon[0], lon[1], theme));
            }
        }
        List<Region> regions = new ArrayList<>();
        if (themesYml != null) {
            for (Map<?, ?> raw : themesYml.getMapList("regions")) {
                String theme = String.valueOf(raw.get("theme")).toLowerCase(Locale.ROOT);
                if (raw.get("world") == null || !themes.containsKey(theme)) {
                    problems.add("themes.yml regions: '" + raw.get("name") + "' is ignored (it needs world, min-x, max-x, min-z, max-z and a known theme)");
                    continue;
                }
                int x1 = (int) num(raw.get("min-x"));
                int x2 = (int) num(raw.get("max-x"));
                int z1 = (int) num(raw.get("min-z"));
                int z2 = (int) num(raw.get("max-z"));
                regions.add(new Region(String.valueOf(raw.get("name")), String.valueOf(raw.get("world")), Math.min(x1, x2), Math.max(x1, x2),
                        Math.min(z1, z2), Math.max(z1, z2), theme));
            }
        }
        Map<Place, List<String>> patterns = new LinkedHashMap<>();
        Map<Place, String> climateThemes = new LinkedHashMap<>();
        ConfigurationSection cl = themesYml == null ? null : themesYml.getConfigurationSection("climate");
        for (Place p : new Place[] {Place.COLD, Place.HOT_DRY, Place.HOT_WET, Place.SAVANNA}) {
            String key = p.name().toLowerCase(Locale.ROOT).replace('_', '-');
            List<String> list = cl == null ? List.of() : cl.getStringList(key + ".biomes");
            patterns.put(p, list.isEmpty() ? defaults(p) : list);
            String theme = cl == null ? null : cl.getString(key + ".theme");
            if (theme == null) {
                theme = switch (p) {
                    case COLD -> "northern";
                    case HOT_DRY -> "desert";
                    case HOT_WET -> "tropical";
                    default -> "savanna";
                };
            }
            theme = theme.toLowerCase(Locale.ROOT);
            if (themes.containsKey(theme)) {
                climateThemes.put(p, theme);
            } else if (!theme.isBlank()) {
                problems.add("themes.yml climate." + key + ".theme: unknown theme '" + theme + "'");
            }
        }
        boolean enabled = merchant == null || merchant.getBoolean("themes.enabled", true);
        boolean props = merchant == null || merchant.getBoolean("themes.props", true);
        return new MerchantThemes(enabled, props, fallback, override, themes, earth, List.copyOf(earthRegions), List.copyOf(regions), patterns,
                climateThemes);
    }

    private static List<String> defaults(Place p) {
        return switch (p) {
            case COLD -> List.of("*snow*", "*frozen*", "*ice*", "*glacier*", "*tundra*", "*polar*", "*arctic*", "grove", "jagged_peaks");
            case HOT_DRY -> List.of("*desert*", "*badlands*", "*dune*", "*arid*", "*mesa*");
            case HOT_WET -> List.of("*jungle*", "*mangrove*", "*bamboo*", "*rainforest*", "*tropical*");
            default -> List.of("*savanna*", "*shrubland*");
        };
    }

    private static double[] pair(Object o) {
        if (o instanceof List<?> l && l.size() == 2 && l.get(0) instanceof Number a && l.get(1) instanceof Number b) {
            return new double[] {Math.min(a.doubleValue(), b.doubleValue()), Math.max(a.doubleValue(), b.doubleValue())};
        }
        return null;
    }

    private static double num(Object o) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return o == null ? 0 : Double.parseDouble(String.valueOf(o));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
