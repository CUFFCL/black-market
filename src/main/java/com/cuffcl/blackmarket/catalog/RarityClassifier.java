package com.cuffcl.blackmarket.catalog;

import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import com.cuffcl.blackmarket.shop.ShopItem;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Suggests a rarity for an item, from {@code rarity.yml}. Deterministic and local: the same facts always give
 * the same suggestion, with the reasons spelled out, and nothing is ever random or asked of a remote service.
 *
 * <p>Order: a rarity staff chose before for exactly this item; the first matching rule; otherwise points (the
 * material or the game's own rarity, enchantments, custom data, keywords) against the thresholds. A custom item
 * whose value cannot be read from it (no enchantments, attributes or rule) is capped (Epic by default) and marked
 * for review, so an unknown plugin item is never declared Mythic just for being custom.
 */
public final class RarityClassifier {

    /** A suggestion: the rarity, the points, why, and whether staff should look at it. */
    public record Suggestion(Rarity rarity, int points, List<String> reasons, boolean review, Source source) {
        /** One short line for item lore. */
        public String summary() {
            return reasons.isEmpty() ? "nothing special" : String.join(", ", reasons);
        }
    }

    public enum Source { REMEMBERED, RULE, POINTS }

    /** One rule of {@code rarity.yml}. Empty parts match anything. */
    public record Rule(String material, String name, String lore, String plugin, String model, Rarity rarity) {
        boolean matches(ItemFacts f) {
            if (!material.isEmpty() && !glob(material, f.material())) {
                return false;
            }
            if (!name.isEmpty() && !f.name().toLowerCase(Locale.ROOT).contains(name)) {
                return false;
            }
            if (!lore.isEmpty() && f.lore().stream().noneMatch(l -> l.toLowerCase(Locale.ROOT).contains(lore))) {
                return false;
            }
            if (!plugin.isEmpty() && !f.plugins().contains(plugin)) {
                return false;
            }
            if (!model.isEmpty() && !(model.equals("any") ? f.customModel() : model.equalsIgnoreCase(f.model()))) {
                return false;
            }
            return !(material.isEmpty() && name.isEmpty() && lore.isEmpty() && plugin.isEmpty() && model.isEmpty());
        }

        String describe() {
            List<String> parts = new ArrayList<>();
            if (!material.isEmpty()) {
                parts.add(material.toLowerCase(Locale.ROOT));
            }
            if (!name.isEmpty()) {
                parts.add("name '" + name + "'");
            }
            if (!lore.isEmpty()) {
                parts.add("lore '" + lore + "'");
            }
            if (!plugin.isEmpty()) {
                parts.add(plugin + " item");
            }
            if (!model.isEmpty()) {
                parts.add("model " + model);
            }
            return String.join(" + ", parts);
        }
    }

    /** Everything {@code rarity.yml} sets. */
    public record Settings(Map<Rarity, Integer> thresholds, int reviewMargin, List<Rule> rules, Map<String, Integer> materials,
                           Map<String, Integer> vanilla, int perLevel, int overMax, int treasure, int curse, int maxEnchant,
                           int attribute, int maxAttribute, int customName, int loreLine, int customModel, int unbreakable,
                           int pluginData, Rarity unknownCustomCap, Map<String, Integer> keywords) {
    }

    private final Settings settings;

    public RarityClassifier(Settings settings) {
        this.settings = settings;
    }

    public Settings settings() {
        return settings;
    }

    /**
     * The suggestion for an item. {@code remembered} is the rarity staff chose before for exactly this item, or null.
     */
    public Suggestion classify(ItemFacts f, Rarity remembered) {
        if (remembered != null) {
            return new Suggestion(remembered, 0, List.of("you chose " + remembered.display() + " for this item before"), false,
                    Source.REMEMBERED);
        }
        for (Rule r : settings.rules()) {
            if (r.matches(f)) {
                return new Suggestion(r.rarity(), 0, List.of("rule: " + r.describe()), false, Source.RULE);
            }
        }
        List<String> reasons = new ArrayList<>();
        int base = 0;
        String baseWhy = null;
        int best = -1;
        String bestPattern = null;
        for (Map.Entry<String, Integer> e : settings.materials().entrySet()) {
            if (glob(e.getKey(), f.material()) && (best < 0 || e.getValue() > best || e.getValue() == best && e.getKey().length() > bestPattern.length())) {
                best = e.getValue();
                bestPattern = e.getKey();
            }
        }
        if (best > 0) {
            base = best;
            baseWhy = pretty(f.material()) + " (+" + best + ")";
        }
        int vanilla = settings.vanilla().getOrDefault(f.vanillaRarity().toLowerCase(Locale.ROOT), 0);
        if (vanilla > base) {
            base = vanilla;
            baseWhy = "the game's own " + f.vanillaRarity().toLowerCase(Locale.ROOT) + " item (+" + vanilla + ")";
        }
        if (baseWhy != null) {
            reasons.add(baseWhy);
        }
        int points = base;
        // enchantments
        int ench = 0;
        List<String> enchNames = new ArrayList<>();
        boolean strong = false;
        for (ItemFacts.Ench e : f.enchantments()) {
            if (e.curse()) {
                ench += settings.curse();
                continue;
            }
            int p = e.level() * settings.perLevel();
            if (e.level() > e.maxLevel()) {
                p += (e.level() - e.maxLevel()) * settings.overMax();
                strong = true;
            }
            if (e.treasure()) {
                p += settings.treasure();
            }
            ench += p;
            enchNames.add(pretty(e.key()) + " " + roman(e.level()));
        }
        ench = Math.min(ench, settings.maxEnchant());
        if (!f.enchantments().isEmpty()) {
            strong = true;
            reasons.add(enchNames.size() <= 3 ? String.join(", ", enchNames) + " (" + signed(ench) + ")"
                    : enchNames.size() + " enchantments (" + signed(ench) + ")");
            points += ench;
        }
        if (f.attributes() > 0) {
            int a = Math.min(settings.maxAttribute(), f.attributes() * settings.attribute());
            points += a;
            strong = true;
            reasons.add(f.attributes() + " attribute" + (f.attributes() == 1 ? "" : "s") + " (+" + a + ")");
        }
        int extra = 0;
        int text = 0;
        List<String> extras = new ArrayList<>();
        if (!f.name().isEmpty()) {
            extra += settings.customName();
            text += settings.customName();
            extras.add("own name");
        }
        if (!f.lore().isEmpty()) {
            extra += Math.min(6, f.lore().size()) * settings.loreLine();
            text += Math.min(6, f.lore().size()) * settings.loreLine();
            extras.add("lore");
        }
        if (f.customModel()) {
            extra += settings.customModel();
            extras.add("custom model");
        }
        if (f.unbreakable()) {
            extra += settings.unbreakable();
            extras.add("unbreakable");
            strong = true;
        }
        if (!f.plugins().isEmpty()) {
            extra += settings.pluginData();
            extras.add(String.join("/", f.plugins()) + " data");
        }
        if (extra > 0) {
            points += extra;
            reasons.add(String.join(", ", extras) + " (+" + extra + ")");
        }
        String words = (f.name() + " " + String.join(" ", f.lore())).toLowerCase(Locale.ROOT);
        for (Map.Entry<String, Integer> k : settings.keywords().entrySet()) {
            if (Pattern.compile("\\b" + Pattern.quote(k.getKey()) + "\\b").matcher(words).find()) {
                points += k.getValue();
                text += k.getValue();
                reasons.add("'" + k.getKey() + "' (+" + k.getValue() + ")");
            }
        }
        Rarity rarity = fromPoints(points);
        boolean review = nearThreshold(points);
        if (f.custom() && !strong) {
            review = true;
            if (rarity.ordinal() > settings.unknownCustomCap().ordinal()) {
                rarity = settings.unknownCustomCap();
                reasons.add("custom item of unknown value: at most " + rarity.display());
            } else {
                reasons.add("custom item of unknown value");
            }
        } else if (!strong && text > 0 && fromPoints(points - text) != rarity) {
            // only its name and lore made it rarer (anyone can rename a stick "Mythic Blade" on an anvil)
            review = true;
            if (rarity.ordinal() > settings.unknownCustomCap().ordinal()) {
                rarity = settings.unknownCustomCap();
                reasons.add("only its name and lore say so: at most " + rarity.display());
            }
        }
        return new Suggestion(rarity, points, List.copyOf(reasons), review, Source.POINTS);
    }

    Rarity fromPoints(int points) {
        Rarity out = Rarity.COMMON;
        for (Rarity r : Rarity.values()) {
            Integer t = settings.thresholds().get(r);
            if (t != null && points >= t) {
                out = r;
            }
        }
        return out;
    }

    private boolean nearThreshold(int points) {
        for (Map.Entry<Rarity, Integer> e : settings.thresholds().entrySet()) {
            if (e.getKey() != Rarity.COMMON && Math.abs(points - e.getValue()) < settings.reviewMargin()) {
                return true;
            }
        }
        return false;
    }

    static boolean glob(String pattern, String value) {
        String regex = "\\Q" + pattern.toUpperCase(Locale.ROOT).replace("*", "\\E.*\\Q") + "\\E";
        return value.toUpperCase(Locale.ROOT).matches(regex);
    }

    private static String pretty(String key) {
        String s = key.toLowerCase(Locale.ROOT).replace('_', ' ');
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static String signed(int v) {
        return v >= 0 ? "+" + v : Integer.toString(v);
    }

    static String roman(int n) {
        if (n <= 0 || n > 39) {
            return Integer.toString(n);
        }
        String[] ones = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX"};
        String[] tens = {"", "X", "XX", "XXX"};
        return tens[n / 10] + ones[n % 10];
    }

    // ---------------------------------------------------------------- loading

    public static RarityClassifier from(ConfigurationSection c, List<String> problems) {
        Map<Rarity, Integer> thresholds = new EnumMap<>(Rarity.class);
        thresholds.put(Rarity.COMMON, 0);
        int[] defaults = {10, 22, 38, 58, 80};
        Rarity[] keys = {Rarity.UNCOMMON, Rarity.RARE, Rarity.EPIC, Rarity.LEGENDARY, Rarity.MYTHIC};
        int previous = 0;
        for (int i = 0; i < keys.length; i++) {
            int v = c == null ? defaults[i] : c.getInt("thresholds." + keys[i].name().toLowerCase(Locale.ROOT), defaults[i]);
            if (v <= previous) {
                problems.add("rarity.yml thresholds." + keys[i].name().toLowerCase(Locale.ROOT) + " must be higher than the one before; using "
                        + Math.max(previous + 1, defaults[i]));
                v = Math.max(previous + 1, defaults[i]);
            }
            thresholds.put(keys[i], v);
            previous = v;
        }
        List<Rule> rules = new ArrayList<>();
        if (c != null) {
            int n = 0;
            for (Map<?, ?> row : c.getMapList("rules")) {
                n++;
                Rarity r = ShopItem.Rarity.parse(String.valueOf(row.get("rarity")), null);
                if (r == null) {
                    problems.add("rarity.yml rules #" + n + ": unknown rarity '" + row.get("rarity") + "'");
                    continue;
                }
                rules.add(new Rule(str(row.get("material")).toUpperCase(Locale.ROOT), str(row.get("name")).toLowerCase(Locale.ROOT),
                        str(row.get("lore")).toLowerCase(Locale.ROOT), str(row.get("plugin")).toLowerCase(Locale.ROOT),
                        str(row.get("model")).toLowerCase(Locale.ROOT), r));
            }
        }
        Map<String, Integer> materials = ints(c, "materials");
        Map<String, Integer> vanilla = ints(c, "vanilla-rarity");
        Map<String, Integer> keywords = ints(c, "keywords");
        Rarity cap = ShopItem.Rarity.parse(c == null ? "EPIC" : c.getString("custom.unknown-custom-cap", "EPIC"),
                Rarity.EPIC);
        return new RarityClassifier(new Settings(thresholds, c == null ? 3 : c.getInt("review-margin", 3), List.copyOf(rules), materials,
                vanilla, i(c, "enchantments.per-level", 3), i(c, "enchantments.over-max", 8), i(c, "enchantments.treasure", 6),
                i(c, "enchantments.curse", -4), i(c, "enchantments.max-points", 50), i(c, "custom.attribute-modifier", 6),
                i(c, "custom.max-attribute-points", 24), i(c, "custom.custom-name", 3), i(c, "custom.lore-line", 1),
                i(c, "custom.custom-model", 6), i(c, "custom.unbreakable", 8), i(c, "custom.plugin-data", 4), cap, keywords));
    }

    private static int i(ConfigurationSection c, String path, int def) {
        return c == null ? def : c.getInt(path, def);
    }

    private static Map<String, Integer> ints(ConfigurationSection c, String path) {
        Map<String, Integer> out = new LinkedHashMap<>();
        ConfigurationSection s = c == null ? null : c.getConfigurationSection(path);
        if (s != null) {
            for (String k : s.getKeys(false)) {
                out.put(k.toLowerCase(Locale.ROOT).equals(k) ? k : k.toUpperCase(Locale.ROOT), s.getInt(k));
            }
        }
        if (path.equals("keywords") || path.equals("vanilla-rarity")) {
            Map<String, Integer> lower = new LinkedHashMap<>();
            out.forEach((k, v) -> lower.put(k.toLowerCase(Locale.ROOT), v));
            return lower;
        }
        return out;
    }

    private static String str(Object o) {
        return o == null ? "" : o.toString().trim();
    }
}
