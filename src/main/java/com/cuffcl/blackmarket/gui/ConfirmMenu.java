package com.cuffcl.blackmarket.gui;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.config.Messages;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Text;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** "Buy this for X?" The price shown here is the price that is charged, or the purchase is refused. */
public final class ConfirmMenu extends Menu {
    private final BlackMarketPlugin plugin;
    private final Player viewer;
    private final ShopItem item;
    private final ShopMenu back;
    private boolean used;

    public ConfirmMenu(BlackMarketPlugin plugin, Player viewer, ShopItem item, ShopMenu back) {
        super(3, Text.mm(plugin.messages().raw("shop.gui.confirm-title")));
        this.plugin = plugin;
        this.viewer = viewer;
        this.item = item;
        this.back = back;
    }

    @Override
    protected void render() {
        Messages m = plugin.messages();
        ItemStack stack = plugin.shop().stack(item);
        if (stack != null) {
            set(13, stack);
        }
        String price = m.raw("shop.gui.confirm-price").replace("<price>", Text.number(item.price())).replace("<currency>", m.currency());
        set(11, icon(Material.LIME_CONCRETE, m.raw("shop.gui.confirm-yes"), List.of(price)), e -> {
            if (used) {
                return;
            }
            used = true;
            ShopMenu.buy(plugin, viewer, item, back);
        });
        set(15, icon(Material.RED_CONCRETE, m.raw("shop.gui.confirm-no")), e -> back.open(viewer));
        fill(Material.GRAY_STAINED_GLASS_PANE);
    }
}
