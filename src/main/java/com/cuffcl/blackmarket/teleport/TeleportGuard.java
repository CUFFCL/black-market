package com.cuffcl.blackmarket.teleport;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.teleport.TeleportRule.Decision;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * Stops players from skipping the hunt by teleporting next to the merchant (/tpa, /home, /warp, /back
 * and any other plugin teleport). It listens to the teleport event itself, so it does not depend on
 * command names. Ender pearls, portals and similar gameplay are not touched by default.
 *
 * <p>Players who already found the market, and players who were teleported out of the area by another
 * system (a minigame, for example) may return, so games that bring players back to where they stood
 * keep working. Staff with {@code blackmarket.teleport.bypass} are never blocked.
 */
public final class TeleportGuard implements Listener {
    public static final String BYPASS = "blackmarket.teleport.bypass";

    private final BlackMarketPlugin plugin;
    private final Set<UUID> leftByTeleport = new HashSet<>();
    private final Map<UUID, Long> lastMessage = new HashMap<>();
    private String trackedEvent = "";
    private long blocked;

    public TeleportGuard(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    public long blocked() {
        return blocked;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        MarketEvent market = plugin.market().active() ? plugin.market().current() : null;
        if (market == null) {
            return;
        }
        if (!market.id().equals(trackedEvent)) {
            trackedEvent = market.id();
            leftByTeleport.clear();
        }
        ConfigurationSection c = plugin.configs().main().getConfigurationSection("teleport-protection");
        if (c == null || !c.getBoolean("enabled", true)) {
            return;
        }
        Location from = event.getFrom();
        Location to = event.getTo();
        if (from.getWorld() == null || to.getWorld() == null) {
            return;
        }
        double radius = Math.max(1, c.getDouble("radius", 150));
        double r2 = radius * radius;
        boolean fromInside = market.distanceSquared(from.getWorld().getName(), from.getX(), from.getZ()) <= r2;
        boolean toInside = market.distanceSquared(to.getWorld().getName(), to.getX(), to.getZ()) <= r2;
        if (!fromInside && !toInside) {
            return;
        }
        Player player = event.getPlayer();
        List<String> causes = c.getStringList("causes");
        boolean causeListed = causes.isEmpty() ? isCommandLike(event.getCause())
                : causes.stream().anyMatch(s -> s.toUpperCase(Locale.ROOT).equals(event.getCause().name()));
        boolean returning = c.getBoolean("allow-return", true)
                && (leftByTeleport.contains(player.getUniqueId()) || plugin.market().hasDiscovered(player.getUniqueId()));
        Decision decision = TeleportRule.decide(true, c.getBoolean("block-into", true), c.getBoolean("block-out-of", false),
                causeListed, player.hasPermission(BYPASS), fromInside, toInside, returning);
        if (decision == Decision.ALLOW) {
            if (fromInside && !toInside) {
                leftByTeleport.add(player.getUniqueId());
            }
            return;
        }
        event.setCancelled(true);
        blocked++;
        long now = System.currentTimeMillis();
        Long last = lastMessage.put(player.getUniqueId(), now);
        if (last == null || now - last > 3000) {
            plugin.messages().send(player, decision == Decision.BLOCK_INTO ? "teleport.blocked-into" : "teleport.blocked-out-of");
        }
    }

    private static boolean isCommandLike(PlayerTeleportEvent.TeleportCause cause) {
        return cause == PlayerTeleportEvent.TeleportCause.COMMAND || cause == PlayerTeleportEvent.TeleportCause.PLUGIN
                || cause == PlayerTeleportEvent.TeleportCause.UNKNOWN;
    }
}
