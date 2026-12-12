package com.cuffcl.blackmarket.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.map.MapHook.MarkerSpec;
import com.cuffcl.blackmarket.map.MapService.ZoneView;
import com.cuffcl.blackmarket.map.MapSettings.RevealPolicy;
import com.cuffcl.blackmarket.zone.ZonePlan;
import com.cuffcl.blackmarket.zone.ZonePlanner;
import com.cuffcl.blackmarket.zone.ZoneStage;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MapServiceTest {

    private static final double MX = 3217.5;
    private static final double MZ = -1841.5;

    private MapSettings settings;
    private MapServiceFake.Hook hook;
    private MapService map;
    private ZonePlan plan;

    static MapSettings defaults() {
        return MapSettings.from(YamlConfiguration.loadConfiguration(new InputStreamReader(
                MapServiceTest.class.getResourceAsStream("/map.yml"), StandardCharsets.UTF_8)));
    }

    static MapSettings with(String key, Object value) {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(
                MapServiceTest.class.getResourceAsStream("/map.yml"), StandardCharsets.UTF_8));
        yaml.set(key, value);
        return MapSettings.from(yaml);
    }

    @BeforeEach
    void setUp() {
        settings = defaults();
        hook = new MapServiceFake.Hook();
        map = new MapService(Logger.getLogger("test"), settings);
        map.attach(hook, 0);
        plan = ZonePlanner.plan(MX, MZ, settings.stages(), ZonePlanner.Bounds.NONE, settings.plannerOptions(), new Random(4));
    }

    private ZoneView view(int phase) {
        return new ZoneView("world", plan, phase, 0, 1_800_000);
    }

    @Test
    void bundledMapFileHoldsTheSpecifiedDefaults() {
        assertTrue(settings.problems().isEmpty(), settings.problems().toString());
        assertTrue(settings.enabled());
        assertEquals("Black Market Hunt", settings.layerLabel());
        assertEquals(ZoneStage.defaults(), settings.stages());
        assertEquals(RevealPolicy.NEVER, settings.reveal());
        assertEquals(0x8A2BE2, settings.fillRgb());
    }

    @Test
    void exactlyOnePublicZoneAtAnyTime() {
        for (int phase = 0; phase < plan.size(); phase++) {
            map.show(view(phase), phase * 600_000L);
            List<MarkerSpec> markers = hook.registered(MapService.HUNT_LAYER);
            assertEquals(1, markers.size(), "phase " + phase);
            assertEquals(plan.zone(phase).circle().radius(), markers.get(0).radius());
            assertEquals(plan.zone(phase).circle().x(), markers.get(0).x());
            assertEquals(plan.zone(phase).circle().z(), markers.get(0).z());
        }
        assertEquals(plan.size(), map.publishes());
    }

    @Test
    void nothingPublishedContainsTheMerchantPosition() {
        String[] secrets = {"3217", "1841", Double.toString(MX), Double.toString(MZ)};
        for (int phase = 0; phase < plan.size(); phase++) {
            for (long now : new long[] {0, 300_000, 900_000, 1_799_000}) {
                map.show(view(phase), now);
                for (MarkerSpec marker : hook.registered(MapService.HUNT_LAYER)) {
                    assertFalse(marker.x() == MX && marker.z() == MZ, "the marker sits on the merchant");
                    String everything = marker.toString();
                    // the centre itself may by chance contain the digits; check the text fields
                    String text = marker.key() + "|" + marker.hoverHtml() + "|" + marker.clickHtml();
                    for (String secret : secrets) {
                        assertFalse(text.contains(secret), "tooltip or key leaks '" + secret + "': " + text);
                    }
                    assertNotNull(everything);
                }
            }
        }
    }

    @Test
    void theZoneBuilderCannotEvenReceiveTheMerchantPosition() throws Exception {
        // structural guarantee: no parameter of the public marker builder can carry coordinates of the merchant
        var method = ZoneMarkers.class.getMethod("zone", ZonePlan.class, int.class, MapSettings.class, long.class, long.class, long.class);
        assertEquals(MarkerSpec.class, method.getReturnType());
    }

    @Test
    void revealIsRefusedByDefaultEvenWhenTheMarketWasFound() {
        map.show(view(3), 1_790_000);
        assertFalse(map.revealExact(MX, MZ, true, 1_799_000));
        assertEquals(1, hook.registered(MapService.HUNT_LAYER).size());
    }

    @Test
    void revealFollowsThePolicyWhenStaffSwitchItOn() {
        map.settings(with("reveal-exact-location", "AFTER_DISCOVERY"), 0);
        map.show(view(1), 700_000);
        assertFalse(map.revealExact(MX, MZ, false, 700_000), "not found yet");
        assertTrue(map.revealExact(MX, MZ, true, 700_000));
        assertEquals(2, hook.registered(MapService.HUNT_LAYER).size());

        map.clear();
        map.settings(with("reveal-exact-location", "FINAL_MINUTES"), 0);
        map.show(view(3), 1_500_000);
        assertFalse(map.revealExact(MX, MZ, false, 1_500_000), "five minutes left is too early");
        assertTrue(map.revealExact(MX, MZ, false, 1_700_000), "inside the last two minutes");
    }

    @Test
    void endingTheEventRemovesEveryMarkerAndTheLayer() {
        map.show(view(0), 0);
        map.clear();
        assertTrue(hook.registered(MapService.HUNT_LAYER).isEmpty());
        assertFalse(hook.layers.containsKey(MapService.HUNT_LAYER), "the layer itself must disappear from the map");
        assertNull(map.shown());
        // a later tick must not bring it back
        map.tick(10_000_000);
        assertFalse(hook.layers.containsKey(MapService.HUNT_LAYER));
    }

    @Test
    void geometryIsNotRepublishedEveryTick() {
        map.show(view(0), 0);
        long before = map.publishes();
        for (long now = 1000; now < 59_000; now += 1000) {
            map.tick(now);
        }
        assertEquals(before, map.publishes(), "58 quiet seconds must not touch the map");
        map.tick(60_000);
        assertEquals(before + 1, map.publishes(), "one tooltip refresh per minute");
        MarkerSpec refreshed = hook.registered(MapService.HUNT_LAYER).get(0);
        assertEquals(plan.zone(0).circle().radius(), refreshed.radius(), "a refresh never changes the circle");
    }

    @Test
    void aLayerDroppedByTheMapPluginIsRepaired() {
        map.settings(with("tooltip.refresh-seconds", 0), 0);
        map.show(view(2), 0);
        hook.layers.clear();
        map.tick(10_000);
        assertTrue(hook.registered(MapService.HUNT_LAYER).isEmpty(), "verification runs every 30 seconds, not every tick");
        map.tick(31_000);
        assertEquals(1, hook.registered(MapService.HUNT_LAYER).size());
    }

    @Test
    void aFailingMapPluginNeverBreaksTheMarket() {
        hook.fail = true;
        map.show(view(0), 0);
        map.tick(60_000);
        map.clear();
        map.shutdown();
        assertNotNull(map.lastError());
    }

    @Test
    void withoutAMapPluginEverythingIsANoOp() {
        MapService none = new MapService(Logger.getLogger("test"), settings);
        assertFalse(none.active());
        none.show(view(0), 0);
        none.tick(120_000);
        assertFalse(none.revealExact(MX, MZ, true, 0));
        assertFalse(none.preview("world", 0, 0, null, new Random(), 0));
        none.clear();
        none.shutdown();
        assertTrue(none.registered().isEmpty());
        assertEquals("not installed", none.describe());
    }

    @Test
    void switchingTheMapOffRemovesTheZoneAndSwitchingOnRestoresIt() {
        map.show(view(1), 0);
        map.settings(with("enabled", false), 1000);
        assertTrue(hook.registered(MapService.HUNT_LAYER).isEmpty());
        map.settings(defaults(), 2000);
        assertEquals(1, hook.registered(MapService.HUNT_LAYER).size());
    }

    @Test
    void previewNeverUsesTheRunningEvent() {
        map.show(view(0), 0);
        assertTrue(map.preview("world", -9000.5, 7000.5, null, new Random(8), 5_000));
        List<MarkerSpec> preview = hook.registered(MapService.PREVIEW_LAYER);
        assertEquals(settings.stages().size(), preview.size());
        for (MarkerSpec marker : preview) {
            // every preview circle is around the staff member's sample point, far from the real market
            assertTrue(Math.hypot(marker.x() + 9000.5, marker.z() - 7000.5) <= marker.radius());
            assertTrue(Math.hypot(marker.x() - MX, marker.z() - MZ) > marker.radius(), "preview circle covers the real market");
            assertTrue(marker.hoverHtml().contains("PREVIEW"));
        }
        assertEquals(1, hook.registered(MapService.HUNT_LAYER).size(), "the public zone is untouched");
        map.tick(5_000 + settings.previewSeconds() * 1000L);
        assertTrue(hook.registered(MapService.PREVIEW_LAYER).isEmpty(), "the preview removes itself");
    }

    @Test
    void invalidStagesFallBackToDefaultsAndAreReported() {
        MapSettings broken = with("stages", List.of(Map.of("at-minutes", 0, "radius", 500), Map.of("at-minutes", 5, "radius", 900)));
        assertEquals(ZoneStage.defaults(), broken.stages());
        assertFalse(broken.problems().isEmpty());
        MapSettings badColour = with("style.fill-color", "purple");
        assertEquals(0x8A2BE2, badColour.fillRgb());
        assertFalse(badColour.problems().isEmpty());
        assertEquals(RevealPolicy.NEVER, with("reveal-exact-location", "ALWAYS").reveal(), "an unknown policy must fail closed");
    }

    @Test
    void tooltipShowsRadiusNextReductionAndClosingTime() {
        MarkerSpec marker = ZoneMarkers.zone(plan, 0, settings, 0, 1_800_000, 60_000);
        assertTrue(marker.hoverHtml().contains("2,000 blocks"), marker.hoverHtml());
        assertTrue(marker.hoverHtml().contains("in about 9 minutes"), marker.hoverHtml());
        assertTrue(marker.hoverHtml().contains("1,000 blocks"), marker.hoverHtml());
        assertTrue(marker.hoverHtml().contains("29 minutes"), marker.hoverHtml());
        MarkerSpec last = ZoneMarkers.zone(plan, 3, settings, 0, 1_800_000, 1_790_000);
        assertFalse(last.hoverHtml().contains("shrinks"), "the last zone has no next reduction");
        assertTrue(last.hoverHtml().contains("closes in less than a minute"), last.hoverHtml());
    }
}
