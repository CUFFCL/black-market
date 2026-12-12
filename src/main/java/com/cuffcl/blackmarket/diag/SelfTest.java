package com.cuffcl.blackmarket.diag;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.map.MapHook;
import com.cuffcl.blackmarket.market.EventStore;
import com.cuffcl.blackmarket.shop.ItemCodec;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.zone.ZonePlan;
import com.cuffcl.blackmarket.zone.ZonePlanner;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Checks on the real server that the parts which depend on it work: storage, lossless item saving,
 * zone geometry and the live map. It only touches its own test rows and a test layer that it removes
 * again; players see nothing and no market is started.
 */
public final class SelfTest {
    private static final UUID TEST_PLAYER = UUID.fromString("00000000-0000-4000-8000-00000000b1ac");

    private final BlackMarketPlugin plugin;
    private final List<String> lines = new ArrayList<>();
    private int failed;

    public SelfTest(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    private interface Check {
        String run() throws Exception;
    }

    private void check(String name, Check check) {
        try {
            String detail = check.run();
            lines.add("PASS " + name + (detail == null ? "" : " - " + detail));
        } catch (Throwable t) {
            failed++;
            lines.add("FAIL " + name + " - " + t);
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }

    /** Runs every check and reports to the sender and the log. Returns the number of failures. */
    @SuppressWarnings("deprecation") // the legacy custom model data number is checked on purpose: resource packs still use it
    public int run(CommandSender sender) {
        check("database read/write", () -> {
            String token = Long.toString(System.nanoTime());
            plugin.database().sync(c -> {
                EventStore.kv(c, "selftest", token);
                return null;
            });
            require(token.equals(plugin.database().sync(c -> EventStore.kv(c, "selftest"))), "value read back differs");
            return "queue " + plugin.database().queued() + ", avg " + String.format(Locale.ROOT, "%.2f", plugin.database().averageMillis()) + " ms";
        });
        check("economy transaction", () -> {
            long now = plugin.time().now();
            EconomyStore.Result give = plugin.database().sync(c -> EconomyStore.deposit(c, TEST_PLAYER, 250, TxType.API, "selftest", null,
                    "selftest", now, plugin.money().maxBalance()));
            EconomyStore.Result tooMuch = plugin.database().sync(c -> EconomyStore.withdraw(c, TEST_PLAYER, give.balance() + 1,
                    TxType.API, "selftest", null, "selftest", now));
            EconomyStore.Result take = plugin.database().sync(c -> EconomyStore.withdraw(c, TEST_PLAYER, 250, TxType.API, "selftest", null,
                    "selftest", now));
            plugin.database().sync(c -> {
                for (String sql : new String[] {"DELETE FROM transactions WHERE uuid = ?", "DELETE FROM balances WHERE uuid = ?"}) {
                    try (PreparedStatement ps = c.prepareStatement(sql)) {
                        ps.setString(1, TEST_PLAYER.toString());
                        ps.executeUpdate();
                    }
                }
                return null;
            });
            require(give.ok() && take.ok(), "deposit or withdrawal refused");
            require(tooMuch.status() == EconomyStore.Status.INSUFFICIENT, "overdraft was not refused");
            require(take.balance() == give.previous(), "balance did not return to its start");
            return "overdraft refused, balance restored";
        });
        check("item saving keeps all data", () -> {
            ItemStack item = new ItemStack(Material.DIAMOND_SWORD);
            NamespacedKey key = new NamespacedKey(plugin, "selftest");
            ItemMeta meta = item.getItemMeta();
            meta.displayName(Text.item("<gradient:#ff0055:#8a2be2>BlackMarket Blade</gradient>"));
            meta.lore(List.of(Text.item("<gray>Line one"), Text.item("<red><bold>Line two")));
            meta.addEnchant(Enchantment.SHARPNESS, 7, true);
            meta.addEnchant(Enchantment.UNBREAKING, 3, true);
            meta.setCustomModelData(424242);
            meta.setUnbreakable(true);
            meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, "plugin-data-ünïcode");
            meta.addAttributeModifier(Attribute.ATTACK_DAMAGE, new AttributeModifier(key, 12.5, AttributeModifier.Operation.ADD_NUMBER,
                    EquipmentSlotGroup.MAINHAND));
            item.setItemMeta(meta);
            item.setAmount(1);
            byte[] bytes = ItemCodec.PAPER.encode(item);
            ItemStack back = ItemCodec.PAPER.decode(bytes);
            require(back.equals(item), "decoded item differs from the original");
            require(back.isSimilar(item), "decoded item is not similar");
            // the byte form may order its fields differently each time; what matters is that every further
            // save and load gives the identical item
            ItemStack again = ItemCodec.PAPER.decode(ItemCodec.PAPER.encode(ItemCodec.PAPER.decode(ItemCodec.PAPER.encode(back))));
            require(again.equals(item), "the item changed after being saved three times");
            ItemMeta m2 = back.getItemMeta();
            require(m2.getCustomModelData() == 424242 && m2.isUnbreakable() && m2.getEnchantLevel(Enchantment.SHARPNESS) == 7,
                    "meta values lost");
            require("plugin-data-ünïcode".equals(m2.getPersistentDataContainer().get(key, PersistentDataType.STRING)), "plugin data lost");
            return bytes.length + " bytes, name, lore, enchantments, model data, attributes and plugin data identical";
        });
        check("zone geometry (2000 random plans)", () -> {
            Random random = new Random(42);
            for (int i = 0; i < 2000; i++) {
                double x = random.nextInt(40_000) - 20_000 + 0.5;
                double z = random.nextInt(40_000) - 20_000 + 0.5;
                ZonePlan plan = ZonePlanner.plan(x, z, plugin.map().settings().stages(), null, plugin.map().settings().plannerOptions(), random);
                require(plan.validFor(x, z), "plan " + i + " breaks containment");
            }
            return plugin.map().settings().stages().size() + " stages each";
        });
        check("live map", () -> {
            MapHook hook = plugin.mapHook();
            if (hook == null) {
                return "skipped: no map plugin connected";
            }
            World world = null;
            for (World w : Bukkit.getWorlds()) {
                if (hook.worldEnabled(w.getName())) {
                    world = w;
                    break;
                }
            }
            if (world == null) {
                return "skipped: no world is enabled on the map";
            }
            String layer = "blackmarket_selftest";
            MapHook.MarkerSpec spec = new MapHook.MarkerSpec("blackmarket_selftest_marker", 1234.5, -987.25, 321, true, 0x8A2BE2, 0.25,
                    0xFF3355, 0.9, 3, "selftest", "selftest");
            try {
                hook.publish(world.getName(), new MapHook.LayerSpec(layer, "Black Market self-test", false, true, 1, 1), List.of(spec));
                List<MapHook.MarkerSpec> read = hook.registered(layer);
                require(read.size() == 1, "expected 1 marker, found " + read.size());
                MapHook.MarkerSpec got = read.get(0);
                require(got.x() == spec.x() && got.z() == spec.z() && got.radius() == spec.radius(), "geometry differs: " + got);
                require(got.fillRgb() == spec.fillRgb() && got.strokeRgb() == spec.strokeRgb(), "colours differ: " + got);
                hook.publish(world.getName(), new MapHook.LayerSpec(layer, "Black Market self-test", false, true, 1, 1), List.of(spec));
                require(hook.registered(layer).size() == 1, "publishing twice created a duplicate marker");
            } finally {
                hook.remove(layer);
            }
            require(hook.registered(layer).isEmpty(), "test layer was not removed");
            return hook.describe() + ", world " + world.getName() + ": marker added, read back, not duplicated, removed";
        });
        check("merchant presentation", () -> "merchant: " + plugin.presenter().bodyKind() + ", hologram: " + plugin.presenter().labelKind());
        check("shop catalogue readable", () -> {
            int broken = 0;
            for (var item : plugin.shop().catalogue()) {
                if (plugin.shop().stack(item) == null) {
                    broken++;
                }
            }
            require(broken == 0, broken + " stored items cannot be read");
            return plugin.shop().catalogue().size() + " items";
        });
        String summary = failed == 0 ? "Self-test passed (" + lines.size() + " checks)" : "Self-test: " + failed + " of " + lines.size() + " checks FAILED";
        for (String line : lines) {
            plugin.getLogger().info("[selftest] " + line);
            sender.sendMessage(Text.mm((line.startsWith("PASS") ? "<green>" : "<red>") + "<line>", "line", line));
        }
        plugin.getLogger().info("[selftest] " + summary);
        sender.sendMessage(Text.mm((failed == 0 ? "<green>" : "<red>") + "<line>", "line", summary));
        return failed;
    }
}
