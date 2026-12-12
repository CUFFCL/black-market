package com.cuffcl.blackmarket.catalog;

import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 1.0.11: the automatic rarity suggestions with the bundled rarity.yml. Local, deterministic and explained. */
class RarityClassifierTest {
    private static final RarityClassifier BUNDLED = bundled();

    private static RarityClassifier bundled() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(new InputStreamReader(
                RarityClassifierTest.class.getResourceAsStream("/rarity.yml"), StandardCharsets.UTF_8));
        List<String> problems = new ArrayList<>();
        RarityClassifier c = RarityClassifier.from(y, problems);
        assertTrue(problems.isEmpty(), "the bundled rarity.yml is valid: " + problems);
        return c;
    }

    private static ItemFacts.Ench ench(String key, int level, int max) {
        return new ItemFacts.Ench(key, level, max, false, false);
    }

    private static ItemFacts custom(String material, String name, List<String> lore, boolean model, Set<String> plugins, int attributes) {
        return new ItemFacts(material, "COMMON", List.of(), attributes, name, lore, model, model ? "itemsadder:relic" : "", false, plugins,
                ItemFacts.hash((material + name + lore + plugins).getBytes(StandardCharsets.UTF_8)));
    }

    private static RarityClassifier.Suggestion of(ItemFacts f) {
        return BUNDLED.classify(f, null);
    }

    @Test
    void plainVanillaItemsGetSensibleRarities() {
        assertEquals(Rarity.COMMON, of(ItemFacts.vanilla("DIRT", "COMMON", List.of())).rarity());
        assertEquals(Rarity.UNCOMMON, of(ItemFacts.vanilla("DIAMOND_SWORD", "COMMON", List.of())).rarity());
        assertEquals(Rarity.EPIC, of(ItemFacts.vanilla("ELYTRA", "EPIC", List.of())).rarity());
        assertEquals(Rarity.EPIC, of(ItemFacts.vanilla("BEACON", "RARE", List.of())).rarity());
    }

    @Test
    void enchantmentsRaiseTheRarityAndAreExplained() {
        RarityClassifier.Suggestion plain = of(ItemFacts.vanilla("NETHERITE_SWORD", "COMMON", List.of()));
        RarityClassifier.Suggestion enchanted = of(ItemFacts.vanilla("NETHERITE_SWORD", "COMMON", List.of(ench("sharpness", 5, 5),
                ench("unbreaking", 3, 3), new ItemFacts.Ench("mending", 1, 1, true, false))));
        assertTrue(enchanted.rarity().ordinal() > plain.rarity().ordinal(), plain + " -> " + enchanted);
        assertEquals(Rarity.LEGENDARY, enchanted.rarity());
        assertTrue(enchanted.summary().contains("Sharpness V"), "the review screen says why: " + enchanted.summary());
        RarityClassifier.Suggestion god = of(ItemFacts.vanilla("NETHERITE_SWORD", "COMMON", List.of(ench("sharpness", 10, 5))));
        assertEquals(Rarity.MYTHIC, god.rarity(), "levels above the game's maximum are what makes a Mythic weapon");
        RarityClassifier.Suggestion cursed = of(ItemFacts.vanilla("DIAMOND_SWORD", "COMMON", List.of(new ItemFacts.Ench("vanishing_curse", 1, 1, true, true))));
        assertTrue(cursed.points() < of(ItemFacts.vanilla("DIAMOND_SWORD", "COMMON", List.of())).points(), "a curse lowers the value");
    }

    @Test
    void rulesComeFirst() {
        RarityClassifier.Suggestion egg = of(ItemFacts.vanilla("DRAGON_EGG", "EPIC", List.of()));
        assertEquals(Rarity.MYTHIC, egg.rarity());
        assertEquals(RarityClassifier.Source.RULE, egg.source());
        assertEquals(Rarity.EPIC, of(ItemFacts.vanilla("ZOMBIE_SPAWN_EGG", "COMMON", List.of())).rarity(), "a wildcard rule");
        assertEquals(Rarity.LEGENDARY, of(ItemFacts.vanilla("SPAWNER", "EPIC", List.of())).rarity());
    }

    @Test
    void customItemsAreNotAllMythic() {
        // a resource-pack item with plugin data and a grand name, but no enchantments or attributes
        RarityClassifier.Suggestion relic = of(custom("PAPER", "Mythic Godly Divine Relic", List.of("A legendary relic", "of the ancient kings"),
                true, Set.of("itemsadder"), 0));
        assertNotEquals(Rarity.MYTHIC, relic.rarity(), relic.toString());
        assertNotEquals(Rarity.LEGENDARY, relic.rarity(), "a custom item of unknown value is at most Epic");
        assertTrue(relic.review(), "and is marked for review");
        // the same item with real stats is judged on them
        RarityClassifier.Suggestion strong = of(custom("NETHERITE_SWORD", "Blade", List.of(), true, Set.of("mmoitems"), 4));
        assertFalse(strong.summary().contains("unknown value"), strong.summary());
        // fifty plain custom items: none is Mythic
        for (int i = 0; i < 50; i++) {
            assertNotEquals(Rarity.MYTHIC, of(custom("STICK", "Item " + i, List.of("custom"), i % 2 == 0, Set.of("oraxen"), 0)).rarity());
        }
    }

    @Test
    void aRenamedPlainItemIsNotRaisedByItsNameAlone() {
        RarityClassifier.Suggestion stick = of(new ItemFacts("STICK", "COMMON", List.of(), 0, "Mythic Legendary Godly Divine Stick", List.of("ancient"),
                false, "", false, Set.of(), "x"));
        assertTrue(stick.rarity().ordinal() <= Rarity.EPIC.ordinal(), "an anvil name cannot make Legendary or Mythic: " + stick);
        assertTrue(stick.review(), "it is marked for review");
    }

    @Test
    void aRarityStaffChoseBeforeIsUsedAgain() {
        ItemFacts f = ItemFacts.vanilla("DIRT", "COMMON", List.of());
        RarityClassifier.Suggestion s = BUNDLED.classify(f, Rarity.LEGENDARY);
        assertEquals(Rarity.LEGENDARY, s.rarity());
        assertEquals(RarityClassifier.Source.REMEMBERED, s.source());
        assertFalse(s.review());
    }

    @Test
    void theSameItemAlwaysGetsTheSameSuggestion() {
        ItemFacts f = custom("DIAMOND_CHESTPLATE", "Guardian", List.of("Epic armour"), false, Set.of(), 2);
        RarityClassifier.Suggestion a = of(f);
        for (int i = 0; i < 20; i++) {
            assertEquals(a, of(f));
        }
    }

    @Test
    void itemsNearABorderNeedReview() {
        // DIAMOND (14) + one level of an enchantment (3) + own name (3) = 20: two points under Rare
        RarityClassifier.Suggestion s = of(new ItemFacts("DIAMOND", "COMMON", List.of(ench("unbreaking", 1, 3)), 0, "Gem", List.of(), false, "",
                false, Set.of(), "y"));
        assertEquals(20, s.points());
        assertTrue(s.review());
    }

    @Test
    void brokenSettingsAreReportedAndTheDefaultsUsed() {
        YamlConfiguration y = new YamlConfiguration();
        y.set("thresholds.uncommon", 50);
        y.set("thresholds.rare", 20);
        y.set("rules", List.of(Map.of("material", "STONE", "rarity", "SUPER")));
        List<String> problems = new ArrayList<>();
        RarityClassifier c = RarityClassifier.from(y, problems);
        assertFalse(problems.isEmpty());
        assertEquals(Rarity.COMMON, c.classify(ItemFacts.vanilla("STONE", "COMMON", List.of()), null).rarity());
    }
}
