package com.cuffcl.blackmarket.catalog;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.auction.AuctionSelector;
import com.cuffcl.blackmarket.auction.AuctionStore;
import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import com.cuffcl.blackmarket.util.Text;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** The Secret Exchange auction items as an item-manager catalogue. */
public final class AuctionCatalogue implements Catalogue {
    private final BlackMarketPlugin plugin;

    public AuctionCatalogue(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String id() {
        return "auction";
    }

    @Override
    public String title() {
        return "Auction Items";
    }

    @Override
    public String permission() {
        return "auction";
    }

    @Override
    public boolean auction() {
        return true;
    }

    @Override
    public List<Saved> saved() {
        List<Saved> out = new ArrayList<>();
        for (AuctionStore.Item i : plugin.auction().items().cached()) {
            out.add(new Saved(i.id(), i.data(), i.rarity(), i.enabled(), i.weight(), "start " + Text.number(i.startPrice()) + ", raise "
                    + Text.number(i.increment()) + (i.repeatable() ? ", repeatable" : ", one-off") + ", sold " + i.soldCount() + "x"));
        }
        return out;
    }

    @Override
    public Runnable insert(Connection c, List<Draft.Entry> entries, ItemManager prices, long now) throws SQLException {
        List<AuctionStore.Item> items = new ArrayList<>();
        for (Draft.Entry e : entries) {
            long start = prices.price(this, e);
            items.add(new AuctionStore.Item(0, e.data, e.effective(), start, prices.increment(e, start), e.enabled, e.repeatable, 0, 0, e.weight));
        }
        AuctionStore.addItems(c, items, now);
        return () -> plugin.auction().items().refresh();
    }

    @Override
    public Runnable setRarities(Connection c, Map<Integer, Rarity> changes, long now) throws SQLException {
        for (AuctionStore.Item i : AuctionStore.items(c)) {
            Rarity r = changes.get(i.id());
            if (r != null) {
                AuctionStore.updateItem(c, i.withRarity(r), now);
            }
        }
        return () -> plugin.auction().items().refresh();
    }

    @Override
    public Map<Rarity, Double> chances(List<Draft.Entry> adding) {
        List<AuctionStore.Item> items = new ArrayList<>(plugin.auction().items().cached());
        for (Draft.Entry e : adding) {
            if (!e.skipped()) {
                items.add(new AuctionStore.Item(0, e.data, e.effective(), 1, 1, e.enabled, e.repeatable, 0, 0, e.weight));
            }
        }
        return AuctionSelector.rarityChances(items, AuctionSelector.weights(plugin.configs().auction()));
    }

    @Override
    public String chanceExplanation() {
        return "the chance that a lot is of this rarity in the weighted random mode (configured weight, shared among the"
                + " rarities that have enabled items)";
    }
}
