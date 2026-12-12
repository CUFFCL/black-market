package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 1.0.11: which auction items become the lots (sequential as before, or a weighted random draw by rarity). */
class AuctionSelectorTest {
    private static int next = 1;

    private static AuctionStore.Item item(Rarity r, boolean enabled, int weight) {
        int id = next++;
        return new AuctionStore.Item(id, new byte[] {(byte) id}, r, 100, 10, enabled, true, id, 0, weight);
    }

    private static final Map<Rarity, Integer> W = AuctionSelector.DEFAULT_WEIGHTS;

    @Test
    void theDefaultsAreTheDocumentedWeights() {
        assertEquals(List.of(35, 25, 20, 12, 6, 2), new ArrayList<>(W.values()));
        YamlConfiguration y = new YamlConfiguration();
        assertEquals(AuctionSelector.Mode.SEQUENTIAL, AuctionSelector.mode(y), "nothing changes for existing servers");
        y.set("selection.mode", "weighted-random");
        y.set("selection.rarity-weights.mythic", -5);
        assertEquals(AuctionSelector.Mode.WEIGHTED_RANDOM, AuctionSelector.mode(y));
        assertEquals(0, AuctionSelector.weights(y).get(Rarity.MYTHIC), "a negative weight is 0");
        y.set("selection.mode", "nonsense");
        assertEquals(AuctionSelector.Mode.SEQUENTIAL, AuctionSelector.mode(y));
    }

    @Test
    void sequentialTakesTheFirstEnabledItemsInOrder() {
        AuctionStore.Item a = item(Rarity.COMMON, true, 10);
        AuctionStore.Item b = item(Rarity.MYTHIC, false, 10);
        AuctionStore.Item c = item(Rarity.RARE, true, 10);
        AuctionStore.Item d = item(Rarity.EPIC, true, 10);
        assertEquals(List.of(a, c), AuctionSelector.select(List.of(a, b, c, d), 2, AuctionSelector.Mode.SEQUENTIAL, W, Set.of(), new Random(1)));
    }

    @Test
    void emptyRaritiesGiveTheirShareToTheOthers() {
        List<AuctionStore.Item> items = List.of(item(Rarity.COMMON, true, 10), item(Rarity.MYTHIC, true, 10), item(Rarity.LEGENDARY, false, 10));
        Map<Rarity, Double> c = AuctionSelector.rarityChances(items, W);
        assertEquals(35.0 / 37, c.get(Rarity.COMMON), 1e-9);
        assertEquals(2.0 / 37, c.get(Rarity.MYTHIC), 1e-9);
        assertEquals(0, c.get(Rarity.LEGENDARY), "only disabled items: 0");
        assertEquals(1.0, c.values().stream().mapToDouble(Double::doubleValue).sum(), 1e-9);
        assertTrue(AuctionSelector.rarityChances(List.of(), W).values().stream().allMatch(v -> v == 0), "no items: nothing to draw");
    }

    @Test
    void anItemIsNeverChosenTwiceAndSoldOneOffsNever() {
        List<AuctionStore.Item> items = new ArrayList<>();
        for (Rarity r : Rarity.values()) {
            items.add(item(r, true, 10));
        }
        AuctionStore.Item sold = item(Rarity.MYTHIC, false, 1000);
        items.add(sold);
        for (int seed = 0; seed < 200; seed++) {
            List<AuctionStore.Item> lots = AuctionSelector.select(items, 4, AuctionSelector.Mode.WEIGHTED_RANDOM, W, Set.of(), new Random(seed));
            assertEquals(4, lots.size());
            assertEquals(4, new HashSet<>(lots).size(), "four different items");
            assertFalse(lots.contains(sold), "a sold one-off item is disabled and never auctioned again");
        }
        assertEquals(6, AuctionSelector.select(items, 10, AuctionSelector.Mode.WEIGHTED_RANDOM, W, Set.of(), new Random(3)).size(),
                "more lots than items: every item once");
    }

    @Test
    void thePreviousAuctionsItemsWaitWhenOthersAreAvailable() {
        AuctionStore.Item a = item(Rarity.LEGENDARY, true, 1000);
        AuctionStore.Item b = item(Rarity.COMMON, true, 1);
        AuctionStore.Item c = item(Rarity.COMMON, true, 1);
        for (int seed = 0; seed < 100; seed++) {
            List<AuctionStore.Item> lots = AuctionSelector.select(List.of(a, b, c), 1, AuctionSelector.Mode.WEIGHTED_RANDOM, W, Set.of(a.id()),
                    new Random(seed));
            assertFalse(lots.contains(a), "no repeat while alternatives exist");
        }
        List<AuctionStore.Item> only = AuctionSelector.select(List.of(a), 1, AuctionSelector.Mode.WEIGHTED_RANDOM, W, Set.of(a.id()), new Random(1));
        assertEquals(List.of(a), only, "with no alternative the item may come back (never an empty auction)");
    }

    @Test
    void theDrawMatchesTheShownChances() {
        List<AuctionStore.Item> items = new ArrayList<>();
        for (Rarity r : Rarity.values()) {
            items.add(item(r, true, 10));
            items.add(item(r, true, 30));
        }
        Map<Rarity, Double> expected = AuctionSelector.rarityChances(items, W);
        Map<Rarity, Integer> seen = new EnumMap<>(Rarity.class);
        Map<Integer, Integer> perItem = new HashMap<>();
        Random random = new Random(42);
        int n = 40_000;
        for (int i = 0; i < n; i++) {
            AuctionStore.Item lot = AuctionSelector.select(items, 1, AuctionSelector.Mode.WEIGHTED_RANDOM, W, Set.of(), random).get(0);
            seen.merge(lot.rarity(), 1, Integer::sum);
            perItem.merge(lot.id(), 1, Integer::sum);
        }
        for (Rarity r : Rarity.values()) {
            assertEquals(expected.get(r), seen.getOrDefault(r, 0) / (double) n, 0.01, r.name());
        }
        for (AuctionStore.Item it : items) {
            assertEquals(AuctionSelector.itemChance(it, items, W), perItem.getOrDefault(it.id(), 0) / (double) n, 0.01, "item weight inside its rarity");
        }
    }

    @Test
    void theSameSeedGivesTheSameLots() {
        List<AuctionStore.Item> items = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            items.add(item(Rarity.values()[i % 6], true, 1 + i));
        }
        assertEquals(AuctionSelector.select(items, 3, AuctionSelector.Mode.WEIGHTED_RANDOM, W, Set.of(), new Random(7)),
                AuctionSelector.select(items, 3, AuctionSelector.Mode.WEIGHTED_RANDOM, W, Set.of(), new Random(7)));
    }
}
