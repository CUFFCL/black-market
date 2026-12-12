package com.cuffcl.blackmarket.reveal;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.announce.AnnouncementQueue.Priority;
import com.cuffcl.blackmarket.location.ProtectionCheck;
import com.cuffcl.blackmarket.shop.ShopItem;
import java.util.Locale;
import java.util.Random;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

/**
 * Optional competition feature, off by default: after someone buys a valuable item, their rough
 * position is announced once, some time later.
 *
 * <p>The position is deliberately inaccurate, and nothing is announced while the buyer stands in
 * claimed or protected land, so the feature never points other players at a base and never overrides
 * Lands or WorldGuard protection. It only sends one chat line; it changes no PvP rule.
 */
public final class BuyerReveal {
    private final BlackMarketPlugin plugin;
    private final Random random;
    private long reveals;

    public BuyerReveal(BlackMarketPlugin plugin, Random random) {
        this.plugin = plugin;
        this.random = random;
    }

    public long reveals() {
        return reveals;
    }

    /** The approximate position that is announced: shifted randomly and rounded to a coarse grid. */
    public static int[] blur(double x, double z, int accuracy, Random random) {
        int grid = Math.max(10, accuracy / 3);
        double bx = x + (random.nextDouble() * 2 - 1) * accuracy / 2.0;
        double bz = z + (random.nextDouble() * 2 - 1) * accuracy / 2.0;
        return new int[] {(int) Math.round(bx / grid) * grid, (int) Math.round(bz / grid) * grid};
    }

    public void purchased(Player buyer, ShopItem item) {
        ConfigurationSection c = plugin.configs().main().getConfigurationSection("buyer-reveal");
        if (c == null || !c.getBoolean("enabled", false)) {
            return;
        }
        ShopItem.Rarity min;
        try {
            min = ShopItem.Rarity.valueOf(c.getString("min-rarity", "LEGENDARY").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            min = ShopItem.Rarity.LEGENDARY;
        }
        if (item.rarity().ordinal() < min.ordinal() || buyer.hasPermission("blackmarket.reveal.exempt")) {
            return;
        }
        long delay = Math.max(0, c.getLong("delay-seconds", 30)) * 20L;
        int accuracy = Math.max(30, c.getInt("accuracy-blocks", 150));
        boolean respect = c.getBoolean("respect-protection", true);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!buyer.isOnline()) {
                return;
            }
            Location l = buyer.getLocation();
            if (respect) {
                for (ProtectionCheck check : plugin.protections()) {
                    try {
                        if (check.protectedAt(l.getWorld(), l.getBlockX(), l.getBlockZ())) {
                            return;
                        }
                    } catch (Throwable t) {
                        // if protection cannot be checked, stay silent
                        return;
                    }
                }
            }
            int[] approx = blur(l.getX(), l.getZ(), accuracy, random);
            reveals++;
            plugin.announcer().announce("buyer-revealed", Priority.NORMAL, "player", buyer.getName(), "x", approx[0], "z", approx[1],
                    "world", l.getWorld().getName(), "accuracy", accuracy);
        }, delay);
    }
}
