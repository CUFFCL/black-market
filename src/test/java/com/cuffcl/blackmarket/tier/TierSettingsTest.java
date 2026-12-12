package com.cuffcl.blackmarket.tier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.cinematic.Timeline;
import com.cuffcl.blackmarket.perf.Performance;
import com.cuffcl.blackmarket.shop.RotationSelector;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** Market tiers, their draw, item eligibility, the cinematic timeline and the effect budget. */
class TierSettingsTest {

    private static TierSettings bundled(List<String> problems) {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(
                TierSettingsTest.class.getResourceAsStream("/events.yml"), StandardCharsets.UTF_8));
        return TierSettings.from(yaml.getConfigurationSection("tiers"), problems);
    }

    private static ShopItem item(int id, Rarity rarity, Set<String> rotations) {
        return new ShopItem(id, new byte[] {1}, 10, 5, -1, rarity, "general", true, false, 10, rotations, id);
    }

    @Test
    void theBundledTiersAre75_19_5_1() {
        List<String> problems = new ArrayList<>();
        TierSettings tiers = bundled(problems);
        assertTrue(problems.isEmpty(), problems.toString());
        assertEquals(List.of("normal", "rare", "legendary", "mythic"), tiers.all().stream().map(MarketTier::id).toList());
        assertEquals(0.75, tiers.probability(tiers.get("normal")), 1e-9);
        assertEquals(0.19, tiers.probability(tiers.get("rare")), 1e-9);
        assertEquals(0.05, tiers.probability(tiers.get("legendary")), 1e-9);
        assertEquals(0.01, tiers.probability(tiers.get("mythic")), 1e-9);
        assertEquals(Rarity.MYTHIC, tiers.get("mythic").required());
        assertTrue(tiers.get("mythic").arrivalCinematic());
        assertFalse(tiers.get("normal").arrivalCinematic(), "ordinary markets stay lightweight");
        assertEquals("normal", tiers.base().id());
    }

    @Test
    void oneWeightedDrawGivesExactlyTheConfiguredChances() {
        TierSettings tiers = bundled(new ArrayList<>());
        Random random = new Random(1_000_003L);
        Map<String, Integer> counts = new HashMap<>();
        int n = 400_000;
        for (int i = 0; i < n; i++) {
            counts.merge(tiers.draw(random).id(), 1, Integer::sum);
        }
        // fixed seed: the same numbers on every run; the bound is about 5 standard deviations
        assertEquals(0.75, counts.get("normal") / (double) n, 0.004);
        assertEquals(0.19, counts.get("rare") / (double) n, 0.004);
        assertEquals(0.05, counts.get("legendary") / (double) n, 0.002);
        assertEquals(0.01, counts.get("mythic") / (double) n, 0.001);
    }

    @Test
    void weightsCanBeChangedWithoutRecompiling() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("tiers.normal.weight", 50);
        yaml.set("tiers.gold.weight", 50);
        yaml.set("tiers.gold.guaranteed-rarity", "LEGENDARY");
        yaml.set("tiers.gold.fallback", "normal");
        yaml.set("tiers.off.weight", 1000);
        yaml.set("tiers.off.enabled", false);
        yaml.set("tiers.zero.weight", 0);
        TierSettings tiers = TierSettings.from(yaml.getConfigurationSection("tiers"), new ArrayList<>());
        Random random = new Random(7);
        Map<String, Integer> counts = new HashMap<>();
        for (int i = 0; i < 100_000; i++) {
            counts.merge(tiers.draw(random).id(), 1, Integer::sum);
        }
        assertEquals(0.5, counts.get("gold") / 100_000.0, 0.01);
        assertFalse(counts.containsKey("off"), "a disabled tier is never drawn");
        assertFalse(counts.containsKey("zero"), "weight 0 is never drawn");
    }

    @Test
    void aTierThatCannotKeepItsPromiseFallsBackAlongItsChain() {
        TierSettings tiers = bundled(new ArrayList<>());
        // only rare items exist: mythic -> legendary -> rare
        TierSettings.Choice c = tiers.resolve(tiers.get("mythic"), t -> t.required() == null || t.required().ordinal() <= Rarity.RARE.ordinal());
        assertEquals("mythic", c.drawn().id());
        assertEquals("rare", c.tier().id());
        assertTrue(c.downgraded());
        assertEquals(List.of("mythic", "legendary"), c.skipped());
        // nothing special exists at all
        assertEquals("normal", tiers.resolve(tiers.get("legendary"), t -> t.required() == null).tier().id());
    }

    @Test
    void invalidTierSettingsAreReported() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("tiers.normal.weight", "lots");
        yaml.set("tiers.normal.min-item-rarity", "SHINY");
        yaml.set("tiers.normal.fallback", "nowhere");
        List<String> problems = new ArrayList<>();
        TierSettings tiers = TierSettings.from(yaml.getConfigurationSection("tiers"), problems);
        assertEquals(4, problems.size(), problems.toString());
        assertEquals(Rarity.COMMON, tiers.get("normal").minRarity());
    }

    @Test
    void theStockKeepsTheTiersPromiseAndRarityFloor() {
        List<ShopItem> catalogue = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            catalogue.add(item(i, Rarity.COMMON, Set.of()));
        }
        catalogue.add(item(40, Rarity.MYTHIC, Set.of("vault")));
        catalogue.add(item(41, Rarity.RARE, Set.of()));
        assertTrue(RotationSelector.canGuarantee(catalogue, "vault", Rarity.COMMON, Rarity.MYTHIC));
        assertFalse(RotationSelector.canGuarantee(catalogue, "default", Rarity.COMMON, Rarity.MYTHIC), "the mythic item is only in 'vault'");
        Random random = new Random(3);
        for (int i = 0; i < 500; i++) {
            List<ShopItem> stock = RotationSelector.select(catalogue, "vault", 6, 2, Rarity.COMMON, Rarity.MYTHIC, random);
            assertTrue(stock.stream().anyMatch(s -> s.rarity() == Rarity.MYTHIC), "the promised item is always in stock");
            assertEquals(6, stock.size());
            List<ShopItem> rare = RotationSelector.select(catalogue, "vault", 6, 2, Rarity.RARE, null, random);
            assertTrue(rare.stream().allMatch(s -> s.rarity().ordinal() >= Rarity.RARE.ordinal()), "nothing below the floor");
            assertEquals(2, rare.size(), "an almost empty pool gives fewer items, never filler below the floor");
        }
        assertTrue(RotationSelector.select(List.of(), "vault", 6, 2, Rarity.COMMON, Rarity.MYTHIC, random).isEmpty(), "empty catalogue: no crash");
    }

    @Test
    void theBundledCinematicTimelineIsComplete() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(
                TierSettingsTest.class.getResourceAsStream("/auction.yml"), StandardCharsets.UTF_8));
        List<String> problems = new ArrayList<>();
        Timeline t = Timeline.parse(yaml.getMapList("cinematic.timeline"), problems);
        assertTrue(problems.isEmpty(), problems.toString());
        assertEquals(590, t.length(), "29.5 seconds, never more than 30");
        assertTrue(t.steps().stream().anyMatch(s -> s.type() == Timeline.Type.REVEAL));
        assertTrue(t.steps().stream().anyMatch(s -> s.type() == Timeline.Type.NPC && "PHOTO".equals(s.action())), "a photographer takes pictures");
        assertTrue(t.timing().isEmpty(), "no move overlaps another or outlasts the END: " + t.timing());
        assertEquals("seat", t.cameraSteps().get(t.cameraSteps().size() - 1).camera(), "the camera ends in every viewer's seat");
        // every step runs exactly once when stepped two ticks at a time
        int seen = t.due(-1, 0).size();
        for (int tick = 0; tick < t.length() + 4; tick += 2) {
            seen += t.due(tick, tick + 2).size();
        }
        assertEquals(t.steps().size(), seen);
    }

    @Test
    void aBrokenTimelineIsRepairedAndReported() {
        List<Map<?, ?>> raw = new ArrayList<>();
        raw.add(Map.of("at", 40, "type", "TITLE", "title", "hi"));
        raw.add(Map.of("at", 10, "type", "DANCE"));
        raw.add(Map.of("at", 5, "type", "CAMERA", "move", 500));
        List<String> problems = new ArrayList<>();
        Timeline t = Timeline.parse(raw, problems);
        assertEquals(2, problems.size(), "an unknown type, and no REVEAL step: " + problems);
        assertEquals(Timeline.Type.CAMERA, t.steps().get(0).type(), "sorted by time");
        assertEquals(500, t.steps().get(0).move(), "since 1.0.9 a camera move may take as long as it needs");
        assertEquals(Timeline.Type.END, t.steps().get(t.steps().size() - 1).type(), "an END is added");
    }

    @Test
    void theParticleBudgetAndTheHealthCheckLimitEffects() {
        double[] tps = {20};
        Performance perf = new Performance(() -> tps[0], () -> 10);
        YamlConfiguration c = new YamlConfiguration();
        c.set("particle-budget-per-second", 100);
        c.set("min-tps", 18.0);
        perf.configure(c);
        perf.second();
        assertTrue(perf.effectsAllowed());
        assertEquals(60, perf.particles(60));
        assertEquals(40, perf.particles(60), "only what is left of this second's budget");
        assertEquals(0, perf.particles(10));
        perf.second();
        assertEquals(10, perf.particles(10), "the budget refills every second");
        tps[0] = 15;
        perf.second();
        assertFalse(perf.effectsAllowed(), "a slow server pauses optional effects");
        assertEquals(0, perf.particles(10));
        perf.time("work", () -> { });
        assertEquals(1, perf.timers().get(0).count());
    }

    @Test
    void theEffectiveChancesFollowTheFallbackAndNeverPromiseAMissingMythic() {
        TierSettings tiers = bundled(new ArrayList<>());
        // everything in stock: the configured weights 75, 19, 5, 1
        Map<String, Double> all = tiers.effective(t -> true);
        assertEquals(0.75, all.get("normal"), 1e-9);
        assertEquals(0.19, all.get("rare"), 1e-9);
        assertEquals(0.05, all.get("legendary"), 1e-9);
        assertEquals(0.01, all.get("mythic"), 1e-9);
        // no Mythic and no Legendary item: their chance falls to Rare along the chain, Mythic is never promised
        Map<String, Double> noTop = tiers.effective(t -> t.required() == null || t.required().ordinal() <= Rarity.RARE.ordinal());
        assertEquals(0.0, noTop.get("mythic"), 1e-9);
        assertEquals(0.0, noTop.get("legendary"), 1e-9);
        assertEquals(0.25, noTop.get("rare"), 1e-9);
        assertEquals(0.75, noTop.get("normal"), 1e-9);
        assertEquals("rare", tiers.resolve(tiers.get("mythic"), t -> t.required() == null || t.required() == Rarity.RARE).tier().id());
        // nothing promised can be kept: every market is a normal one
        Map<String, Double> none = tiers.effective(t -> t.required() == null);
        assertEquals(1.0, none.get("normal"), 1e-9);
        assertEquals(1.0, none.values().stream().mapToDouble(Double::doubleValue).sum(), 1e-9);
    }
}
