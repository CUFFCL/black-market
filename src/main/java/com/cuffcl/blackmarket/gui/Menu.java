package com.cuffcl.blackmarket.gui;

import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * A chest menu. Every click inside a menu is cancelled by {@link MenuListener}, so items can never be
 * taken out of or put into one; buttons run their action instead.
 */
public abstract class Menu implements InventoryHolder {
    private final Inventory inventory;
    private final Map<Integer, Consumer<InventoryClickEvent>> actions = new HashMap<>();

    protected Menu(int rows, Component title) {
        this.inventory = Bukkit.createInventory(this, rows * 9, title);
    }

    @Override
    public Inventory getInventory() {
        return inventory;
    }

    /** The menu this player is looking at, or null. */
    public static Menu current(Player player) {
        return of(player.getOpenInventory().getTopInventory());
    }

    /** The menu behind an inventory, or null when it is not one of ours. */
    public static Menu of(Inventory inventory) {
        if (inventory == null) {
            return null;
        }
        InventoryHolder holder;
        try {
            // false: never build a block snapshot just to find out that a chest is not a menu
            holder = inventory.getHolder(false);
        } catch (RuntimeException unsupported) {
            holder = inventory.getHolder();
        }
        return holder instanceof Menu menu ? menu : null;
    }

    /** Fills the menu. Called before opening and whenever the content should refresh. */
    protected abstract void render();

    public void open(Player player) {
        refresh();
        player.openInventory(inventory);
    }

    public void refresh() {
        inventory.clear();
        actions.clear();
        render();
    }

    protected void set(int slot, ItemStack item) {
        inventory.setItem(slot, item);
    }

    protected void set(int slot, ItemStack item, Consumer<InventoryClickEvent> action) {
        inventory.setItem(slot, item);
        actions.put(slot, action);
    }

    protected int size() {
        return inventory.getSize();
    }

    protected void fill(Material material) {
        ItemStack pane = icon(material, " ");
        for (int i = 0; i < inventory.getSize(); i++) {
            if (inventory.getItem(i) == null) {
                inventory.setItem(i, pane);
            }
        }
    }

    final void click(InventoryClickEvent event) {
        Consumer<InventoryClickEvent> action = actions.get(event.getRawSlot());
        if (action != null) {
            action.accept(event);
        }
    }

    /** A click in the player's own inventory while this menu is open. Nothing moves; override to react. */
    protected void bottomClick(InventoryClickEvent event) {
    }

    protected void closed(Player player) {
    }

    public static ItemStack icon(Material material, String name, String... lore) {
        return icon(new ItemStack(material), name, List.of(lore));
    }

    public static ItemStack icon(Material material, String name, List<String> lore) {
        return icon(new ItemStack(material), name, lore);
    }

    /** Names an item and replaces its lore (MiniMessage). */
    public static ItemStack icon(ItemStack base, String name, List<String> lore) {
        ItemStack item = base.clone();
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Text.item(name));
            List<Component> lines = new ArrayList<>(lore.size());
            for (String line : lore) {
                lines.add(Text.item(line));
            }
            meta.lore(lines);
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
            item.setItemMeta(meta);
        }
        return item;
    }

    /** Keeps the item as it is and adds lines below its own lore. */
    public static ItemStack withExtraLore(ItemStack base, List<Component> extra) {
        ItemStack item = base.clone();
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            List<Component> lines = meta.hasLore() && meta.lore() != null ? new ArrayList<>(meta.lore()) : new ArrayList<>();
            lines.addAll(extra);
            meta.lore(lines);
            item.setItemMeta(meta);
        }
        return item;
    }
}
