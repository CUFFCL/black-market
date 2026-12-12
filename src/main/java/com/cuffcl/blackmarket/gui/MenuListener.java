package com.cuffcl.blackmarket.gui;

import java.util.logging.Level;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.plugin.Plugin;

/** Routes clicks to menus and makes sure no item ever moves while a menu is open. */
public final class MenuListener implements Listener {
    private final Plugin plugin;

    public MenuListener(Plugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onClick(InventoryClickEvent event) {
        Menu menu = Menu.of(event.getView().getTopInventory());
        if (menu == null) {
            return;
        }
        // cancel first: whatever the handler does, the click itself never moves an item
        event.setCancelled(true);
        try {
            if (event.getClickedInventory() == event.getView().getTopInventory()) {
                menu.click(event);
            } else if (event.getClickedInventory() != null) {
                menu.bottomClick(event);
            }
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Menu click failed in " + menu.getClass().getSimpleName(), e);
        }
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onDrag(InventoryDragEvent event) {
        if (Menu.of(event.getView().getTopInventory()) != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        Menu menu = Menu.of(event.getInventory());
        if (menu != null && event.getPlayer() instanceof Player player) {
            try {
                menu.closed(player);
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Menu close failed", e);
            }
        }
    }
}
