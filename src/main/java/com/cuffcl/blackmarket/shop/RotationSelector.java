package com.cuffcl.blackmarket.shop;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/**
 * Chooses which catalogue items are on sale in one event. Featured items come first (up to the
 * featured slots), the remaining slots are drawn at random without repeats, weighted by each item's
 * own weight and its rarity weight. Pure logic.
 */
public final class RotationSelector {
    private RotationSelector() {
    }

    public static List<ShopItem> select(List<ShopItem> catalogue, String rotation, int slots, int featuredSlots, Random random) {
        return select(catalogue, rotation, slots, featuredSlots, ShopItem.Rarity.COMMON, null, random);
    }

    /** The items of a rotation that a tier may sell: enabled, in the rotation, at least {@code minRarity}. */
    public static List<ShopItem> pool(List<ShopItem> catalogue, String rotation, ShopItem.Rarity minRarity) {
        List<ShopItem> pool = new ArrayList<>();
        for (ShopItem item : catalogue) {
            if (item.enabled() && item.inRotation(rotation) && item.rarity().ordinal() >= minRarity.ordinal()) {
                pool.add(item);
            }
        }
        return pool;
    }

    /** Whether a rotation can keep a tier's promise: at least one item of {@code required} or higher. */
    public static boolean canGuarantee(List<ShopItem> catalogue, String rotation, ShopItem.Rarity minRarity, ShopItem.Rarity required) {
        List<ShopItem> pool = pool(catalogue, rotation, minRarity);
        if (required == null) {
            return !pool.isEmpty();
        }
        for (ShopItem item : pool) {
            if (item.rarity().ordinal() >= required.ordinal()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Chooses the stock of one market. With {@code guaranteed}, one item of that rarity or higher is
     * drawn first, so the market's promise is kept whenever such an item exists; the other slots are
     * drawn as usual.
     */
    public static List<ShopItem> select(List<ShopItem> catalogue, String rotation, int slots, int featuredSlots,
                                        ShopItem.Rarity minRarity, ShopItem.Rarity guaranteed, Random random) {
        List<ShopItem> pool = pool(catalogue, rotation, minRarity == null ? ShopItem.Rarity.COMMON : minRarity);
        List<ShopItem> promised = new ArrayList<>();
        if (guaranteed != null && slots > 0) {
            List<ShopItem> rare = new ArrayList<>();
            for (ShopItem item : pool) {
                if (item.rarity().ordinal() >= guaranteed.ordinal()) {
                    rare.add(item);
                }
            }
            promised.addAll(draw(rare, 1, random));
            pool.removeAll(promised);
            slots -= promised.size();
            featuredSlots -= (int) promised.stream().filter(ShopItem::featured).count();
        }
        List<ShopItem> featured = new ArrayList<>();
        for (ShopItem item : pool) {
            if (item.featured()) {
                featured.add(item);
            }
        }
        List<ShopItem> chosen = new ArrayList<>(draw(featured, Math.min(Math.max(0, featuredSlots), Math.max(0, slots)), random));
        pool.removeAll(chosen);
        chosen.addAll(draw(pool, Math.max(0, slots - chosen.size()), random));
        chosen.addAll(promised);
        chosen.sort(Comparator.comparing(ShopItem::featured).reversed().thenComparingInt(ShopItem::position)
                .thenComparingInt(ShopItem::id));
        return chosen;
    }

    private static List<ShopItem> draw(List<ShopItem> from, int count, Random random) {
        List<ShopItem> pool = new ArrayList<>(from);
        List<ShopItem> out = new ArrayList<>();
        while (out.size() < count && !pool.isEmpty()) {
            long total = 0;
            for (ShopItem item : pool) {
                total += weight(item);
            }
            long pick = (long) (random.nextDouble() * total);
            int index = pool.size() - 1;
            for (int i = 0; i < pool.size(); i++) {
                pick -= weight(pool.get(i));
                if (pick < 0) {
                    index = i;
                    break;
                }
            }
            out.add(pool.remove(index));
        }
        return out;
    }

    private static long weight(ShopItem item) {
        return (long) item.weight() * item.rarity().weight();
    }
}
