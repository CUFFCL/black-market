package com.cuffcl.blackmarket.tier;

import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.function.Predicate;
import org.bukkit.configuration.ConfigurationSection;

/**
 * The configured market tiers and the draw. A market's tier is chosen with ONE weighted draw over all
 * enabled tiers, so the configured weights are exactly the probabilities (no chain of independent
 * checks). Only when the drawn tier cannot keep its promise (no eligible item) does it fall back along
 * its {@code fallback} chain, and that is reported.
 */
public final class TierSettings {
    /** The result of a draw. {@code drawn} is what the dice said, {@code tier} what the market really is. */
    public record Choice(MarketTier drawn, MarketTier tier, List<String> skipped) {
        public boolean downgraded() {
            return !drawn.id().equals(tier.id());
        }
    }

    private final Map<String, MarketTier> tiers;

    public TierSettings(List<MarketTier> list) {
        Map<String, MarketTier> map = new LinkedHashMap<>();
        for (MarketTier t : list) {
            map.putIfAbsent(t.id(), t);
        }
        if (map.isEmpty()) {
            map.put("normal", MarketTier.plain());
        }
        this.tiers = map;
    }

    public List<MarketTier> all() {
        return new ArrayList<>(tiers.values());
    }

    public MarketTier get(String id) {
        return id == null ? null : tiers.get(id.toLowerCase(Locale.ROOT));
    }

    /** The tier used when nothing else fits: the first enabled tier without a promise, else the first one. */
    public MarketTier base() {
        for (MarketTier t : tiers.values()) {
            if (t.enabled() && t.required() == null) {
                return t;
            }
        }
        return tiers.values().iterator().next();
    }

    public double totalWeight() {
        double total = 0;
        for (MarketTier t : tiers.values()) {
            if (t.enabled()) {
                total += t.weight();
            }
        }
        return total;
    }

    /** The configured probability of a tier, from 0 to 1. */
    public double probability(MarketTier tier) {
        double total = totalWeight();
        return total <= 0 || !tier.enabled() ? 0 : tier.weight() / total;
    }

    /**
     * The real chance of each tier, from 0 to 1, after the fallback: a drawn tier that cannot keep its promise now
     * (no eligible item) gives its whole chance to the tier it falls back to. The values add up to 1 (or are all 0).
     */
    public Map<String, Double> effective(Predicate<MarketTier> eligible) {
        Map<String, Double> out = new LinkedHashMap<>();
        for (MarketTier t : tiers.values()) {
            out.put(t.id(), 0.0);
        }
        double total = totalWeight();
        if (total <= 0) {
            out.put(base().id(), 1.0);
            return out;
        }
        for (MarketTier t : tiers.values()) {
            double p = probability(t);
            if (p > 0) {
                out.merge(resolve(t, eligible).tier().id(), p, Double::sum);
            }
        }
        return out;
    }

    /** One weighted draw. Pure: the same random sequence gives the same tier. */
    public MarketTier draw(Random random) {
        double total = totalWeight();
        if (total <= 0) {
            return base();
        }
        double pick = random.nextDouble() * total;
        MarketTier last = null;
        for (MarketTier t : tiers.values()) {
            if (!t.enabled() || t.weight() <= 0) {
                continue;
            }
            last = t;
            pick -= t.weight();
            if (pick < 0) {
                return t;
            }
        }
        return last == null ? base() : last;
    }

    /**
     * Draws a tier and makes sure it can be offered. {@code eligible} says whether the shop can fill a
     * tier (its guaranteed item exists); a tier that cannot falls back along its chain to the base tier.
     */
    public Choice choose(Random random, Predicate<MarketTier> eligible) {
        MarketTier drawn = draw(random);
        return resolve(drawn, eligible);
    }

    public Choice resolve(MarketTier drawn, Predicate<MarketTier> eligible) {
        List<String> skipped = new ArrayList<>();
        MarketTier t = drawn;
        for (int guard = 0; guard < tiers.size() + 1 && t != null; guard++) {
            if (t.enabled() && eligible.test(t)) {
                return new Choice(drawn, t, skipped);
            }
            skipped.add(t.id());
            MarketTier next = get(t.fallback());
            t = next == null || skipped.contains(next.id()) ? null : next;
        }
        MarketTier base = base();
        return new Choice(drawn, base, skipped);
    }

    // ---------------------------------------------------------------- loading

    public static TierSettings from(ConfigurationSection section, List<String> problems) {
        List<MarketTier> list = new ArrayList<>();
        if (section != null) {
            for (String id : section.getKeys(false)) {
                ConfigurationSection t = section.getConfigurationSection(id);
                if (t == null) {
                    continue;
                }
                if (!id.matches("[A-Za-z0-9_-]{1,32}")) {
                    problems.add("events.yml tiers." + id + ": a tier name may only use letters, digits, - and _");
                    continue;
                }
                list.add(new MarketTier(id, t.getBoolean("enabled", true), t.getString("display-name", id), t.getString("color", "#8a2be2"),
                        number(t, "weight", 0, problems, id), number(t, "duration-minutes", 0, problems, id), t.getString("rotation", ""),
                        rarity(t.getString("min-item-rarity", "COMMON"), Rarity.COMMON, problems, id),
                        rarity(t.getString("guaranteed-rarity", "NONE"), null, problems, id), t.getString("merchant-name", ""),
                        t.getString("merchant-skin", ""), t.getString("announcement", "spawned"), t.getString("sound", ""),
                        t.getBoolean("effects", false), t.getBoolean("arrival-cinematic", false), t.getString("map-color", ""),
                        t.getString("fallback", "")));
            }
        }
        TierSettings settings = new TierSettings(list);
        if (settings.totalWeight() <= 0) {
            problems.add("events.yml: no enabled tier has a weight above 0; every market is '" + settings.base().id() + "'");
        }
        for (MarketTier t : settings.all()) {
            if (!t.fallback().isEmpty() && settings.get(t.fallback()) == null) {
                problems.add("events.yml tiers." + t.id() + ".fallback: unknown tier '" + t.fallback() + "'");
            }
        }
        return settings;
    }

    private static double number(ConfigurationSection t, String key, double def, List<String> problems, String id) {
        Object raw = t.get(key);
        if (raw == null) {
            return def;
        }
        if (raw instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() >= 0) {
            return n.doubleValue();
        }
        problems.add("events.yml tiers." + id + "." + key + " must be a number of 0 or more; using " + def);
        return def;
    }

    private static Rarity rarity(String raw, Rarity def, List<String> problems, String id) {
        if (raw == null || raw.isBlank() || raw.equalsIgnoreCase("NONE")) {
            return def;
        }
        try {
            return Rarity.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            problems.add("events.yml tiers." + id + ": unknown rarity '" + raw + "' (COMMON, UNCOMMON, RARE, EPIC, LEGENDARY, MYTHIC or NONE)");
            return def;
        }
    }
}
