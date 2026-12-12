package com.cuffcl.blackmarket.shop;

import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * One entry of the shop catalogue. {@code data} is the complete serialized item (all components:
 * name, lore, enchantments, custom model data, plugin data), exactly as staff added it.
 *
 * @param stock       units available per event, or -1 for unlimited
 * @param playerLimit units one player may buy per event, or -1 for unlimited
 * @param rotations   names of the rotations this item belongs to; empty means every rotation
 */
public record ShopItem(int id, byte[] data, long price, int stock, int playerLimit, Rarity rarity, String category,
                       boolean enabled, boolean featured, int weight, Set<String> rotations, int position) {

    public static final long MAX_PRICE = 1_000_000_000L;
    public static final int MAX_STOCK = 1_000_000;

    public enum Rarity {
        COMMON("<white>", 100), UNCOMMON("<green>", 60), RARE("<aqua>", 35), EPIC("<light_purple>", 18),
        LEGENDARY("<gold>", 8), MYTHIC("<red>", 3);

        private final String color;
        private final int weight;

        Rarity(String color, int weight) {
            this.color = color;
            this.weight = weight;
        }

        public String color() {
            return color;
        }

        /** Default chance weight in a random rotation. */
        public int weight() {
            return weight;
        }

        public Rarity next() {
            return values()[(ordinal() + 1) % values().length];
        }

        /** One rarity higher; Mythic stays Mythic (never wraps to Common). */
        public Rarity up() {
            return this == MYTHIC ? MYTHIC : values()[ordinal() + 1];
        }

        /** One rarity lower; Common stays Common (never wraps to Mythic). */
        public Rarity down() {
            return this == COMMON ? COMMON : values()[ordinal() - 1];
        }

        /** The rarity of a name ("rare", "RARE"), or {@code def}. */
        public static Rarity parse(String raw, Rarity def) {
            if (raw == null) {
                return def;
            }
            try {
                return valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return def;
            }
        }

        public String display() {
            return name().charAt(0) + name().substring(1).toLowerCase(Locale.ROOT);
        }
    }

    public ShopItem {
        price = Math.max(0, Math.min(price, MAX_PRICE));
        stock = stock < 0 ? -1 : Math.min(stock, MAX_STOCK);
        playerLimit = playerLimit <= 0 ? -1 : Math.min(playerLimit, MAX_STOCK);
        weight = Math.max(1, Math.min(weight, 1000));
        category = category == null || category.isBlank() ? "general" : category.trim().toLowerCase(Locale.ROOT);
        rotations = Set.copyOf(new TreeSet<>(rotations));
    }

    public boolean inRotation(String name) {
        if (rotations.isEmpty()) {
            return true;
        }
        for (String r : rotations) {
            if (r.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    public ShopItem withId(int v) {
        return new ShopItem(v, data, price, stock, playerLimit, rarity, category, enabled, featured, weight, rotations, position);
    }

    public ShopItem withPrice(long v) {
        return new ShopItem(id, data, v, stock, playerLimit, rarity, category, enabled, featured, weight, rotations, position);
    }

    public ShopItem withStock(int v) {
        return new ShopItem(id, data, price, v, playerLimit, rarity, category, enabled, featured, weight, rotations, position);
    }

    public ShopItem withPlayerLimit(int v) {
        return new ShopItem(id, data, price, stock, v, rarity, category, enabled, featured, weight, rotations, position);
    }

    public ShopItem withRarity(Rarity v) {
        return new ShopItem(id, data, price, stock, playerLimit, v, category, enabled, featured, weight, rotations, position);
    }

    public ShopItem withCategory(String v) {
        return new ShopItem(id, data, price, stock, playerLimit, rarity, v, enabled, featured, weight, rotations, position);
    }

    public ShopItem withEnabled(boolean v) {
        return new ShopItem(id, data, price, stock, playerLimit, rarity, category, v, featured, weight, rotations, position);
    }

    public ShopItem withFeatured(boolean v) {
        return new ShopItem(id, data, price, stock, playerLimit, rarity, category, enabled, v, weight, rotations, position);
    }

    public ShopItem withWeight(int v) {
        return new ShopItem(id, data, price, stock, playerLimit, rarity, category, enabled, featured, v, rotations, position);
    }

    public ShopItem withRotations(Set<String> v) {
        return new ShopItem(id, data, price, stock, playerLimit, rarity, category, enabled, featured, weight, v, position);
    }

    public ShopItem withData(byte[] v) {
        return new ShopItem(id, v, price, stock, playerLimit, rarity, category, enabled, featured, weight, rotations, position);
    }
}
