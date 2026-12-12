package com.cuffcl.blackmarket.catalog;

import io.papermc.paper.datacomponent.DataComponentTypes;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemRarity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * What the rarity classifier looks at, read once from an item (the only part that touches Bukkit). The
 * classifier itself ({@link RarityClassifier}) is pure, so a suggestion can be tested and repeated exactly.
 *
 * @param material       the item type ("NETHERITE_SWORD")
 * @param vanillaRarity  the game's own rarity of the item ("COMMON".."EPIC"), the colour of its name
 * @param enchantments   enchantments on the item, and stored in an enchanted book
 * @param attributes     attribute modifiers the item carries itself (not the defaults of its type)
 * @param name           its own name (custom name or item name), plain text, or ""
 * @param lore           its lore, plain text
 * @param customModel    it has custom model data or an item model other than its type's
 * @param model          its item model ("namespace:path") when it is not the default, or ""
 * @param unbreakable    it cannot break
 * @param plugins        namespaces of plugin data on it ("mmoitems", "itemsadder"...), "minecraft" left out
 * @param fingerprint    the exact item (all data, amount ignored): the key for remembered rarities
 */
public record ItemFacts(String material, String vanillaRarity, List<Ench> enchantments, int attributes, String name, List<String> lore,
                        boolean customModel, String model, boolean unbreakable, Set<String> plugins, String fingerprint) {

    /** One enchantment: its key, level, the highest level the enchanting table gives, and its kind. */
    public record Ench(String key, int level, int maxLevel, boolean treasure, boolean curse) {
    }

    /** A custom item: something another plugin or a resource pack made, not just a vanilla item. */
    public boolean custom() {
        return customModel || !plugins.isEmpty();
    }

    /**
     * Reads the facts of an item. {@code oneItem} is the serialized form of ONE of it (the amount set to one, written
     * by the plugin's own item codec), so a stack of 16 and a single item are the same item.
     */
    public static ItemFacts of(ItemStack stack, byte[] oneItem) {
        String material = stack.getType().name();
        String vanilla = "COMMON";
        try {
            ItemRarity r = stack.getData(DataComponentTypes.RARITY);
            if (r != null) {
                vanilla = r.name();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // an API without data components: the type's default is good enough
        }
        List<Ench> enchants = new ArrayList<>();
        int attributes = 0;
        String name = "";
        List<String> lore = new ArrayList<>();
        boolean customModel = false;
        String model = "";
        boolean unbreakable = false;
        Set<String> plugins = new TreeSet<>();
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            addAll(enchants, meta.getEnchants());
            if (meta instanceof EnchantmentStorageMeta book) {
                addAll(enchants, book.getStoredEnchants());
            }
            if (meta.hasAttributeModifiers() && meta.getAttributeModifiers() != null) {
                attributes = meta.getAttributeModifiers().size();
            }
            Component title = meta.hasCustomName() ? meta.customName() : meta.hasItemName() ? meta.itemName() : null;
            if (title != null) {
                name = plain(title);
            }
            if (meta.hasLore() && meta.lore() != null) {
                for (Component line : meta.lore()) {
                    String text = plain(line).trim();
                    if (!text.isEmpty()) {
                        lore.add(text);
                    }
                }
            }
            try {
                customModel = meta.hasCustomModelDataComponent() || meta.hasCustomModelData();
            } catch (RuntimeException ignored) {
                customModel = false;
            }
            try {
                if (meta.hasItemModel()) {
                    NamespacedKey key = meta.getItemModel();
                    if (key != null && !key.equals(stack.getType().getKey())) {
                        model = key.toString();
                        customModel = true;
                    }
                }
            } catch (RuntimeException ignored) {
                // no item model on this API
            }
            unbreakable = meta.isUnbreakable();
            for (NamespacedKey key : meta.getPersistentDataContainer().getKeys()) {
                if (!key.getNamespace().equals("minecraft")) {
                    plugins.add(key.getNamespace().toLowerCase(Locale.ROOT));
                }
            }
        }
        return new ItemFacts(material, vanilla, List.copyOf(enchants), attributes, name, List.copyOf(lore), customModel, model, unbreakable,
                Set.copyOf(plugins), hash(oneItem));
    }

    private static void addAll(List<Ench> out, Map<Enchantment, Integer> map) {
        for (Map.Entry<Enchantment, Integer> e : map.entrySet()) {
            Enchantment ench = e.getKey();
            out.add(new Ench(ench.getKey().getKey(), e.getValue(), ench.getMaxLevel(), ench.isTreasure(), ench.isCursed()));
        }
    }

    private static String plain(Component c) {
        return PlainTextComponentSerializer.plainText().serialize(c);
    }

    /** SHA-256 of serialized data (of one item: see {@link #of}). */
    public static String hash(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes == null ? new byte[0] : bytes));
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(Arrays.hashCode(bytes));
        }
    }

    /** For tests and rules: facts of a plain vanilla item. */
    public static ItemFacts vanilla(String material, String vanillaRarity, List<Ench> enchantments) {
        return new ItemFacts(material, vanillaRarity, enchantments, 0, "", List.of(), false, "", false, Set.of(),
                hash((material + vanillaRarity + enchantments).getBytes(StandardCharsets.UTF_8)));
    }
}
