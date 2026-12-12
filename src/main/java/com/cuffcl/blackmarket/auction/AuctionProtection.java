package com.cuffcl.blackmarket.auction;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerDropItemEvent;

/**
 * Keeps the auction room safe: nobody takes damage inside a protected arena, participants do not get
 * hungry or drop items, and only staff with {@code blackmarket.admin.auction} may build there.
 */
public final class AuctionProtection implements Listener {
    private static final String BUILD_PERMISSION = "blackmarket.admin.auction";

    private final AuctionService auction;

    public AuctionProtection(AuctionService auction) {
        this.auction = auction;
    }

    private boolean protectedSpot(Location l) {
        Arena arena = auction.arena();
        if (!arena.protect() || arena.world().isBlank()) {
            return false;
        }
        World w = Bukkit.getWorld(arena.world());
        return w != null && arena.inside(w, l);
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof Player p && protectedSpot(p.getLocation())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onHunger(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player p && auction.participant(p)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (auction.participant(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        if (protectedSpot(event.getBlock().getLocation()) && !event.getPlayer().hasPermission(BUILD_PERMISSION)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        if (protectedSpot(event.getBlock().getLocation()) && !event.getPlayer().hasPermission(BUILD_PERMISSION)) {
            event.setCancelled(true);
        }
    }
}
