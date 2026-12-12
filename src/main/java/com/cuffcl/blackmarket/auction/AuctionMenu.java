package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.config.Messages;
import com.cuffcl.blackmarket.gui.Menu;
import com.cuffcl.blackmarket.gui.SettingsMenu;
import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * The bidding menu: the lot with its rarity, the highest bid (and bidder), the time left, the minimum
 * next bid, the player's balance, quick bid buttons and a custom amount. Every button sends the highest
 * bid the player was looking at, so a bid placed against an outdated price is refused instead of being
 * charged. Refreshed when a bid comes in.
 */
public final class AuctionMenu extends SettingsMenu {

    public AuctionMenu(BlackMarketPlugin plugin, AuctionService auction, Player viewer) {
        super(plugin, viewer, 5, plugin.messages().raw("auction.gui.title"), List.of(), null, menu -> fill(plugin, auction, viewer, menu));
    }

    private static void fill(BlackMarketPlugin plugin, AuctionService auction, Player viewer, SettingsMenu menu) {
        Messages m = plugin.messages();
        AuctionStore.Lot lot = auction.currentLot();
        if (lot == null) {
            menu.button(22, Menu.icon(Material.BARRIER, m.raw("auction.gui.closed")), null);
            return;
        }
        long now = plugin.time().now();
        boolean open = auction.phase() == AuctionService.Phase.BIDDING && AuctionStore.BIDDING.equals(lot.state()) && now < lot.endsAt();
        long balance = plugin.money().cached(viewer.getUniqueId());
        long minimum = lot.minimumBid();
        boolean mine = viewer.getUniqueId().equals(lot.highBidder());
        List<Component> lore = new ArrayList<>();
        lore.add(Text.item(m.raw("auction.gui.rarity"), "rarity", Text.mm(lot.rarity().color() + lot.rarity().display())));
        if (lot.highBidder() == null) {
            lore.add(Text.item(m.raw("auction.gui.none"), "price", m.money(lot.startPrice())));
        } else {
            lore.add(Text.item(m.raw("auction.gui.current"), "bid", m.money(lot.highBid())));
            if (plugin.configs().auction().getBoolean("bidding.show-highest-bidder", true)) {
                lore.add(Text.item(m.raw("auction.gui.bidder"), "player", lot.highName() == null ? "?" : lot.highName()));
            }
        }
        if (open) {
            lore.add(Text.item(m.raw("auction.gui.time"), "time", Text.duration((lot.endsAt() - now + 999) / 1000)));
            lore.add(Text.item(m.raw("auction.gui.minimum"), "amount", m.money(minimum)));
        }
        lore.add(Text.item(m.raw("auction.gui.balance"), "amount", m.money(balance)));
        if (mine) {
            lore.add(Text.item(m.raw("auction.gui.yours")));
        }
        ItemStack shown;
        try {
            shown = plugin.shop().decode(lot.item());
        } catch (RuntimeException e) {
            shown = new ItemStack(Material.BARRIER);
        }
        menu.button(13, Menu.withExtraLore(shown, lore), null);
        if (!open) {
            menu.button(31, Menu.icon(Material.BARRIER, m.raw("auction.gui.closed")), null);
            return;
        }
        long seen = lot.highBid();
        List<?> raises = plugin.configs().auction().getList("bidding.quick-raises", List.of(1, 2, 5, 10));
        int[] slots = {28, 29, 30, 32, 33, 34};
        int i = 0;
        for (Object o : raises) {
            if (i >= slots.length || !(o instanceof Number n) || n.longValue() < 1) {
                continue;
            }
            long amount = minimum + (n.longValue() - 1) * lot.increment();
            boolean affordable = amount <= balance;
            ItemStack button = Menu.icon(affordable ? Material.GOLD_NUGGET : Material.IRON_NUGGET,
                    m.raw(affordable ? "auction.gui.bid-button" : "auction.gui.bid-button-poor").replace("<amount>", Text.number(amount)),
                    List.of(m.raw("auction.gui.bid-help")));
            menu.button(slots[i++], button, mine ? null : e -> auction.bid(viewer, amount, seen));
        }
        menu.button(31, Menu.icon(Material.NAME_TAG, m.raw("auction.gui.custom"), m.raw("auction.gui.custom-help")), mine ? null : e -> {
            viewer.closeInventory();
            plugin.prompts().ask(viewer, "Your bid (at least " + Text.number(minimum) + ")", text -> {
                try {
                    long amount = Long.parseLong(text.trim().replace(",", "").replace(".", ""));
                    auction.bid(viewer, amount, seen);
                } catch (NumberFormatException ex) {
                    plugin.messages().send(viewer, "auction.bid-too-low", "amount", m.money(minimum));
                }
            });
        });
    }
}
