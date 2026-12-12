package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Which auction items become the lots of an auction (1.0.11). Pure: the same items, settings and random sequence
 * always give the same lots.
 *
 * <p>SEQUENTIAL (the behaviour of every earlier version): the first enabled items in catalogue order.
 * WEIGHTED_RANDOM: per lot, first a rarity, then an item of that rarity. Each rarity has a weight; only rarities that
 * have an eligible item take part, so the configured weights are shared among them (an empty rarity gives its share
 * to the others in proportion). Inside a rarity each item's own weight decides. An item is never chosen twice for
 * one auction, and the items of the previous auction are left out when other items are available.
 */
public final class AuctionSelector {
    public enum Mode { SEQUENTIAL, WEIGHTED_RANDOM }

    /** The default rarity weights of the weighted random mode. */
    public static final Map<Rarity, Integer> DEFAULT_WEIGHTS = defaults();

    private AuctionSelector() {
    }

    private static Map<Rarity, Integer> defaults() {
        Map<Rarity, Integer> m = new EnumMap<>(Rarity.class);
        m.put(Rarity.COMMON, 35);
        m.put(Rarity.UNCOMMON, 25);
        m.put(Rarity.RARE, 20);
        m.put(Rarity.EPIC, 12);
        m.put(Rarity.LEGENDARY, 6);
        m.put(Rarity.MYTHIC, 2);
        return m;
    }

    public static Mode mode(ConfigurationSection auctionYml) {
        String raw = auctionYml == null ? "SEQUENTIAL" : auctionYml.getString("selection.mode", "SEQUENTIAL");
        try {
            return Mode.valueOf(raw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException e) {
            return Mode.SEQUENTIAL;
        }
    }

    /** {@code selection.rarity-weights} of auction.yml, defaults where a rarity is missing; negative is 0. */
    public static Map<Rarity, Integer> weights(ConfigurationSection auctionYml) {
        Map<Rarity, Integer> out = new EnumMap<>(Rarity.class);
        for (Rarity r : Rarity.values()) {
            int def = DEFAULT_WEIGHTS.get(r);
            int v = auctionYml == null ? def : auctionYml.getInt("selection.rarity-weights." + r.name().toLowerCase(Locale.ROOT), def);
            out.put(r, Math.max(0, v));
        }
        return out;
    }

    /** Items that can be auctioned: enabled (a one-off item that was sold is disabled). */
    public static List<AuctionStore.Item> eligible(List<AuctionStore.Item> items) {
        List<AuctionStore.Item> out = new ArrayList<>();
        for (AuctionStore.Item i : items) {
            if (i.enabled()) {
                out.add(i);
            }
        }
        return out;
    }

    /** The chance that a lot is of each rarity in the weighted random mode, from 0 to 1. */
    public static Map<Rarity, Double> rarityChances(List<AuctionStore.Item> items, Map<Rarity, Integer> weights) {
        Map<Rarity, Double> out = new EnumMap<>(Rarity.class);
        double total = 0;
        for (Rarity r : Rarity.values()) {
            if (hasAny(items, r)) {
                total += weights.getOrDefault(r, 0);
            }
        }
        for (Rarity r : Rarity.values()) {
            out.put(r, total <= 0 || !hasAny(items, r) ? 0 : weights.getOrDefault(r, 0) / total);
        }
        return out;
    }

    /** The chance that one particular item is the first lot (rarity chance x its share of its rarity's weight). */
    public static double itemChance(AuctionStore.Item item, List<AuctionStore.Item> items, Map<Rarity, Integer> weights) {
        if (!item.enabled()) {
            return 0;
        }
        double inRarity = 0;
        for (AuctionStore.Item i : eligible(items)) {
            if (i.rarity() == item.rarity()) {
                inRarity += i.weight();
            }
        }
        return inRarity <= 0 ? 0 : rarityChances(items, weights).get(item.rarity()) * item.weight() / inRarity;
    }

    private static boolean hasAny(List<AuctionStore.Item> items, Rarity r) {
        for (AuctionStore.Item i : items) {
            if (i.enabled() && i.rarity() == r) {
                return true;
            }
        }
        return false;
    }

    /**
     * The lots of one auction. {@code recent} are the item ids of the previous auction: left out when enough other
     * items are available.
     */
    public static List<AuctionStore.Item> select(List<AuctionStore.Item> items, int count, Mode mode, Map<Rarity, Integer> weights,
                                                 Set<Integer> recent, Random random) {
        List<AuctionStore.Item> pool = eligible(items);
        List<AuctionStore.Item> chosen = new ArrayList<>();
        if (mode == Mode.SEQUENTIAL) {
            for (AuctionStore.Item i : pool) {
                if (chosen.size() < count) {
                    chosen.add(i);
                }
            }
            return chosen;
        }
        List<AuctionStore.Item> fresh = new ArrayList<>();
        for (AuctionStore.Item i : pool) {
            if (!recent.contains(i.id())) {
                fresh.add(i);
            }
        }
        if (fresh.size() >= Math.min(count, pool.size())) {
            pool = fresh;
        }
        while (chosen.size() < count && !pool.isEmpty()) {
            Map<Rarity, Double> chances = rarityChances(pool, weights);
            Rarity rarity = pick(chances, random);
            if (rarity == null) {
                // every present rarity has weight 0: fall back to item weights alone
                rarity = pool.get(0).rarity();
            }
            List<AuctionStore.Item> ofRarity = new ArrayList<>();
            for (AuctionStore.Item i : pool) {
                if (i.rarity() == rarity) {
                    ofRarity.add(i);
                }
            }
            AuctionStore.Item item = byWeight(ofRarity, random);
            chosen.add(item);
            pool.remove(item);
        }
        return chosen;
    }

    private static Rarity pick(Map<Rarity, Double> chances, Random random) {
        double total = 0;
        for (double v : chances.values()) {
            total += v;
        }
        if (total <= 0) {
            return null;
        }
        double roll = random.nextDouble() * total;
        Rarity last = null;
        for (Map.Entry<Rarity, Double> e : chances.entrySet()) {
            if (e.getValue() <= 0) {
                continue;
            }
            last = e.getKey();
            roll -= e.getValue();
            if (roll < 0) {
                return e.getKey();
            }
        }
        return last;
    }

    private static AuctionStore.Item byWeight(List<AuctionStore.Item> items, Random random) {
        long total = 0;
        for (AuctionStore.Item i : items) {
            total += i.weight();
        }
        long roll = (long) (random.nextDouble() * total);
        for (AuctionStore.Item i : items) {
            roll -= i.weight();
            if (roll < 0) {
                return i;
            }
        }
        return items.get(items.size() - 1);
    }

    /** For menus: "Common 35 (41.2%)" lines in rarity order. */
    public static Map<Rarity, String> describe(List<AuctionStore.Item> items, Map<Rarity, Integer> weights) {
        Map<Rarity, Double> chances = rarityChances(items, weights);
        Map<Rarity, String> out = new LinkedHashMap<>();
        for (Rarity r : Rarity.values()) {
            out.put(r, String.format(Locale.ROOT, "%d -> %.1f%%", weights.get(r), chances.get(r) * 100));
        }
        return out;
    }
}
