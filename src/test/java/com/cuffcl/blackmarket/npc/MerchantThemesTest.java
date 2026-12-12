package com.cuffcl.blackmarket.npc;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 1.0.12: the merchant's regional look, with the bundled themes.yml. */
class MerchantThemesTest {
    // a test Earth map: 2000 x 1000 blocks (5.6 blocks per degree), west edge X -1000, north edge Z -500
    private static final double WEST = -1000;
    private static final double EAST = 1000;
    private static final double NORTH = -500;
    private static final double SOUTH = 500;

    private static YamlConfiguration bundled(String name) {
        return YamlConfiguration.loadConfiguration(new InputStreamReader(MerchantThemesTest.class.getResourceAsStream("/" + name), StandardCharsets.UTF_8));
    }

    private static MerchantThemes themes(boolean earth, List<String> problems, Object... merchantKv) {
        YamlConfiguration t = bundled("themes.yml");
        if (earth) {
            t.set("earth-map.world", "world");
            t.set("earth-map.west-x", WEST);
            t.set("earth-map.east-x", EAST);
            t.set("earth-map.north-z", NORTH);
            t.set("earth-map.south-z", SOUTH);
        }
        YamlConfiguration config = bundled("config.yml");
        for (int i = 0; i < merchantKv.length; i += 2) {
            config.set("merchant." + merchantKv[i], merchantKv[i + 1]);
        }
        return MerchantThemes.from(t, config.getConfigurationSection("merchant"), problems);
    }

    private static MerchantThemes earth() {
        List<String> problems = new ArrayList<>();
        MerchantThemes t = themes(true, problems);
        assertTrue(problems.isEmpty(), problems.toString());
        return t;
    }

    private static double x(double lon) {
        return WEST + (lon + 180) / 360 * (EAST - WEST);
    }

    private static double z(double lat) {
        return NORTH + (90 - lat) / 180 * (SOUTH - NORTH);
    }

    private static String at(MerchantThemes t, double lat, double lon, String biome, String ground) {
        return t.choose("world", x(lon), z(lat), biome, ground, "event").theme().id();
    }

    @Test
    void theBundledLooksAreComplete() {
        List<String> problems = new ArrayList<>();
        MerchantThemes t = themes(false, problems);
        assertTrue(problems.isEmpty(), problems.toString());
        assertEquals(Set.of("default", "northern", "desert", "europe", "east_asia", "south_asia", "steppe", "tropical", "savanna", "north_america",
                "latin_america", "oceania"), t.themes().keySet());
        assertEquals("Black Market Trader", t.fallback().name(), "the fallback is the clean Black Market Trader");
        for (MerchantThemes.Theme th : t.themes().values()) {
            assertEquals(3, th.skins().size(), th.id() + ": a pool of three skins");
            for (String skin : th.skins()) {
                String file = skin.substring(skin.indexOf('/') + 1);
                assertNotNull(MerchantThemesTest.class.getResourceAsStream("/skins/" + file), "the skin " + file + " is bundled");
            }
            assertTrue(th.props().size() >= 4 && th.props().size() <= 6, th.id() + ": a few props, never many");
            assertTrue(th.props().stream().anyMatch(p -> p.block().startsWith("purple") || p.block().startsWith("amethyst")
                    || p.block().equals("soul_lantern")), th.id() + ": every set keeps a violet Black Market accent");
            for (MerchantThemes.Prop p : th.props()) {
                Material m = Material.matchMaterial(p.block());
                assertTrue(m != null && m.isBlock(), th.id() + ": '" + p.block() + "' is a block");
                assertTrue(Math.abs(p.x()) <= 2 && Math.abs(p.z()) <= 2 && p.scale() <= 2.2, "props stay next to the merchant");
            }
        }
        assertEquals(24, t.earthRegions().size());
    }

    @Test
    void placesOnTheEarthMapGetTheirRegionsLook() {
        MerchantThemes t = earth();
        Map<String, double[]> places = new LinkedHashMap<>();
        String[][] expected = {
            {"Cairo", "30.0", "31.2", "desert"}, {"Marrakesh", "31.6", "-8.0", "desert"}, {"Riyadh", "24.7", "46.7", "desert"},
            {"Paris", "48.9", "2.3", "europe"}, {"Madrid", "40.4", "-3.7", "europe"}, {"Reykjavik", "64.1", "-21.9", "europe"},
            {"Moscow", "55.8", "37.6", "europe"}, {"Tokyo", "35.7", "139.7", "east_asia"}, {"Beijing", "39.9", "116.4", "east_asia"},
            {"Seoul", "37.6", "127.0", "east_asia"}, {"Delhi", "28.6", "77.2", "south_asia"}, {"Dhaka", "23.8", "90.4", "south_asia"},
            {"Almaty", "43.2", "76.9", "steppe"}, {"Ulaanbaatar", "47.9", "106.9", "steppe"}, {"Bangkok", "13.8", "100.5", "tropical"},
            {"Jakarta", "-6.2", "106.8", "tropical"}, {"Havana", "23.1", "-82.4", "tropical"}, {"Honolulu", "21.3", "-157.9", "tropical"},
            {"Nairobi", "-1.3", "36.8", "savanna"}, {"Lagos", "6.5", "3.4", "savanna"}, {"Cape Town", "-33.9", "18.4", "savanna"},
            {"New York", "40.7", "-74.0", "north_america"}, {"Chicago", "41.9", "-87.6", "north_america"},
            {"Mexico City", "19.4", "-99.1", "latin_america"}, {"Bogota", "4.7", "-74.1", "latin_america"},
            {"Rio de Janeiro", "-22.9", "-43.2", "latin_america"}, {"Sydney", "-33.9", "151.2", "oceania"},
            {"Auckland", "-36.8", "174.8", "oceania"}, {"Svalbard", "78.2", "15.6", "northern"}, {"Antarctica", "-75", "0", "northern"},
            {"Nuuk", "64.2", "-51.7", "northern"}, {"Norilsk", "69.3", "88.2", "northern"}};
        for (String[] e : expected) {
            assertEquals(e[3], at(t, Double.parseDouble(e[1]), Double.parseDouble(e[2]), "minecraft:plains", "minecraft:grass_block"), e[0]);
        }
        MerchantThemes.Choice c = t.choose("world", x(31.2), z(30.0), "minecraft:plains", null, "e");
        assertTrue(c.reason().contains("North Africa") && c.reason().contains("30.0N"), "the reason names the region and the place: " + c.reason());
    }

    @Test
    void clothingThatDoesNotFitTheGroundIsSwapped() {
        MerchantThemes t = earth();
        assertEquals("northern", at(t, 30.0, 31.2, "minecraft:plains", "minecraft:snow_block"), "a desert robe on snow becomes the northern coat");
        assertEquals("northern", at(t, 28.0, 86.9, "minecraft:snowy_slopes", null), "the Himalaya in South Asia, on snow");
        assertEquals("desert", at(t, 78.2, 15.6, "minecraft:desert", null), "a winter coat in a desert becomes the desert robe");
        assertEquals("tropical", at(t, -75, 0, "minecraft:jungle", null), "or in a jungle the tropical look");
        assertEquals("europe", at(t, 46.5, 8.0, "minecraft:snowy_plains", null), "a temperate tailored coat is fine in the snowy Alps");
        assertEquals("east_asia", at(t, 35.7, 139.7, "minecraft:desert", null), "and in a dry place");
        MerchantThemes.Choice c = t.choose("world", x(31.2), z(30.0), null, "minecraft:snow", "e");
        assertTrue(c.reason().contains("snowy") && c.reason().contains("North Africa"), c.reason());
    }

    @Test
    void withoutTheEarthMapTheClimateDecides() {
        MerchantThemes t = themes(false, new ArrayList<>());
        assertEquals("desert", t.choose("world", 0, 0, "minecraft:desert", null, "e").theme().id());
        assertEquals("desert", t.choose("world", 0, 0, "minecraft:eroded_badlands", null, "e").theme().id());
        assertEquals("tropical", t.choose("world", 0, 0, "minecraft:bamboo_jungle", null, "e").theme().id());
        assertEquals("savanna", t.choose("world", 0, 0, "minecraft:windswept_savanna", null, "e").theme().id());
        assertEquals("northern", t.choose("world", 0, 0, "minecraft:snowy_taiga", null, "e").theme().id());
        assertEquals("northern", t.choose("world", 0, 0, "earth:antarctica", "minecraft:snow_block", "e").theme().id(),
                "snow on the ground counts whatever the biome is called");
        MerchantThemes.Choice plain = t.choose("world", 0, 0, "minecraft:plains", "minecraft:grass_block", "e");
        assertEquals("default", plain.theme().id(), "nothing certain: the clean default trader");
        assertTrue(plain.reason().contains("Earth map"), "and the reason says why: " + plain.reason());
        assertEquals("default", t.choose("world", 0, 0, null, null, "e").theme().id(), "no biome at all: the default");
        assertEquals("default", earth().choose("other_world", x(31.2), z(30.0), "minecraft:plains", null, "e").theme().id(),
                "another world is not on the Earth map");
    }

    @Test
    void staffRegionsTheOverrideTheFallbackAndTheSwitch() {
        YamlConfiguration y = bundled("themes.yml");
        y.set("earth-map.world", "world");
        y.set("earth-map.west-x", WEST);
        y.set("earth-map.east-x", EAST);
        y.set("earth-map.north-z", NORTH);
        y.set("earth-map.south-z", SOUTH);
        y.set("regions", List.of(Map.of("name", "old port", "world", "world", "min-x", 100, "max-x", 140, "min-z", -300, "max-z", -260, "theme", "europe")));
        YamlConfiguration config = bundled("config.yml");
        List<String> problems = new ArrayList<>();
        MerchantThemes t = MerchantThemes.from(y, config.getConfigurationSection("merchant"), problems);
        assertTrue(problems.isEmpty(), problems.toString());
        MerchantThemes.Choice port = t.choose("world", 120, -280, "minecraft:desert", "minecraft:sand", "e");
        assertEquals("europe", port.theme().id(), "a staff region wins, also over the climate");
        assertTrue(port.reason().contains("old port"));

        config.set("merchant.themes.override", "steppe");
        t = MerchantThemes.from(y, config.getConfigurationSection("merchant"), problems);
        assertEquals("steppe", t.choose("world", 120, -280, "minecraft:desert", null, "e").theme().id(), "the test look wins everywhere");
        config.set("merchant.themes.override", "none");
        t = MerchantThemes.from(y, config.getConfigurationSection("merchant"), problems);
        assertEquals("", t.override(), "none = chosen by region");
        config.set("merchant.themes.override", "pirate");
        t = MerchantThemes.from(y, config.getConfigurationSection("merchant"), problems);
        assertEquals("", t.override());
        assertFalse(problems.isEmpty(), "an unknown test look is reported");

        problems.clear();
        config.set("merchant.themes.override", "");
        config.set("merchant.themes.enabled", false);
        config.set("merchant.themes.fallback", "europe");
        t = MerchantThemes.from(y, config.getConfigurationSection("merchant"), problems);
        assertEquals("europe", t.choose("world", x(31.2), z(30.0), "minecraft:desert", null, "e").theme().id(), "off: always the fallback");
        config.set("merchant.themes.fallback", "nothing");
        t = MerchantThemes.from(y, config.getConfigurationSection("merchant"), problems);
        assertEquals("default", t.fallback().id(), "an unknown fallback is the default trader");
        assertFalse(problems.isEmpty());
    }

    @Test
    void theSameMarketAlwaysGetsTheSameSkinAndMarketsVary() {
        MerchantThemes t = earth();
        String a = t.choose("world", x(2.3), z(48.9), "minecraft:plains", null, "a1b2c3d4e5f6").skin();
        for (int i = 0; i < 5; i++) {
            assertEquals(a, t.choose("world", x(2.3), z(48.9), "minecraft:plains", null, "a1b2c3d4e5f6").skin(), "also after a restart");
        }
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 40; i++) {
            seen.add(t.choose("world", x(2.3), z(48.9), "minecraft:plains", null, "market-" + i).skin());
        }
        assertEquals(3, seen.size(), "every skin of the pool is used");
    }

    @Test
    void theEarthMapConversionAndBrokenSettings() {
        MerchantThemes.EarthMap m = new MerchantThemes.EarthMap("world", WEST, EAST, NORTH, SOUTH);
        double[] ll = m.latLon("world", x(-74.0), z(40.7));
        assertEquals(40.7, ll[0], 1e-9);
        assertEquals(-74.0, ll[1], 1e-9);
        assertNull(m.latLon("world", EAST + 10, 0), "outside the map");
        assertFalse(new MerchantThemes.EarthMap("world", 100, 50, 0, 10).usable());
        YamlConfiguration y = bundled("themes.yml");
        y.set("earth-map.world", "world");
        y.set("earth-map.west-x", 500);
        y.set("earth-map.east-x", 100);
        y.set("earth-regions", List.of(Map.of("name", "x", "lat", List.of(1, 2), "lon", List.of(3, 4), "theme", "pirates")));
        List<String> problems = new ArrayList<>();
        MerchantThemes t = MerchantThemes.from(y, null, problems);
        assertEquals(2, problems.size(), problems.toString());
        assertEquals("default", t.choose("world", 300, 0, "minecraft:plains", null, "e").theme().id(), "broken settings never stop a market");
        // every place on a whole map gets some look
        MerchantThemes e = earth();
        for (double lat = -90; lat <= 90; lat += 7.5) {
            for (double lon = -180; lon <= 180; lon += 7.5) {
                assertNotNull(e.choose("world", x(lon), z(lat), "minecraft:ocean", null, "e").theme());
            }
        }
    }
}
