package com.cuffcl.blackmarket.tier;

import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.util.Locale;

/**
 * One market tier (Normal, Rare, Legendary, Mythic...). Market rarity and item rarity are separate:
 * {@code minRarity} and {@code guaranteed} only say which items this tier sells.
 *
 * @param weight          relative chance; a tier with weight 0 is never drawn
 * @param durationMinutes 0 = the normal market duration
 * @param rotation        rotation of shop.yml for this tier, or empty for the normal cycle
 * @param guaranteed      at least one item of this rarity or higher is in stock, or null for no promise
 * @param fallback        tier used when this one cannot be offered (no eligible item), or empty
 */
public record MarketTier(String id, boolean enabled, String displayName, String color, double weight, double durationMinutes,
                         String rotation, Rarity minRarity, Rarity guaranteed, String merchantName, String merchantSkin,
                         String announcement, String sound, boolean effects, boolean arrivalCinematic, String mapColor,
                         String fallback) {

    public MarketTier {
        id = id == null ? "normal" : id.toLowerCase(Locale.ROOT);
        displayName = displayName == null || displayName.isBlank() ? id : displayName;
        color = color == null || !color.matches("#[0-9a-fA-F]{6}") ? "#8a2be2" : color;
        weight = Double.isFinite(weight) ? Math.max(0, Math.min(weight, 1_000_000)) : 0;
        durationMinutes = Double.isFinite(durationMinutes) ? Math.max(0, Math.min(durationMinutes, 720)) : 0;
        rotation = rotation == null ? "" : rotation.trim();
        minRarity = minRarity == null ? Rarity.COMMON : minRarity;
        merchantName = merchantName == null ? "" : merchantName;
        merchantSkin = merchantSkin == null ? "" : merchantSkin;
        announcement = announcement == null || !announcement.matches("[a-z0-9_.-]{1,64}") ? "spawned" : announcement;
        sound = sound == null ? "" : sound.trim();
        mapColor = mapColor == null || !mapColor.matches("#[0-9a-fA-F]{6}") ? "" : mapColor;
        fallback = fallback == null ? "" : fallback.trim().toLowerCase(Locale.ROOT);
    }

    /** The display name in the tier's colour, as MiniMessage. */
    public String coloredName() {
        return "<" + color + ">" + displayName + "</" + color + ">";
    }

    /** The lowest item rarity that must be available for this tier to be offered. */
    public Rarity required() {
        if (guaranteed == null) {
            return null;
        }
        return guaranteed.ordinal() >= minRarity.ordinal() ? guaranteed : minRarity;
    }

    public static MarketTier plain() {
        return new MarketTier("normal", true, "Black Market", "#8a2be2", 1, 0, "", Rarity.COMMON, null, "", "", "spawned", "", false,
                false, "", "");
    }
}
