package com.cuffcl.blackmarket.catalog;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import com.cuffcl.blackmarket.shop.ShopStore;
import com.cuffcl.blackmarket.util.Text;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The Black Market shop (merchant markets on the map) as an item-manager catalogue. */
public final class ShopCatalogue implements Catalogue {
    private final BlackMarketPlugin plugin;

    public ShopCatalogue(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String id() {
        return "shop";
    }

    @Override
    public String title() {
        return "Black Market Items";
    }

    @Override
    public String permission() {
        return "shop";
    }

    @Override
    public boolean auction() {
        return false;
    }

    @Override
    public List<Saved> saved() {
        List<Saved> out = new ArrayList<>();
        for (ShopItem i : plugin.shop().catalogue()) {
            out.add(new Saved(i.id(), i.data(), i.rarity(), i.enabled(), i.weight(), Text.number(i.price()) + " Dirty Money, stock "
                    + (i.stock() < 0 ? "unlimited" : i.stock()) + (i.featured() ? ", featured" : "")));
        }
        return out;
    }

    @Override
    public Runnable insert(Connection c, List<Draft.Entry> entries, ItemManager prices, long now) throws SQLException {
        int position = plugin.shop().catalogue().stream().mapToInt(ShopItem::position).max().orElse(0) + 1;
        List<ShopItem> saved = new ArrayList<>();
        for (Draft.Entry e : entries) {
            ShopItem item = new ShopItem(0, e.data, prices.price(this, e), e.stock, e.playerLimit, e.effective(), "general", e.enabled, false,
                    e.weight, Set.of(), position++);
            saved.add(ShopStore.insert(c, item, now));
        }
        return () -> plugin.shop().adopt(saved);
    }

    @Override
    public Runnable setRarities(Connection c, Map<Integer, Rarity> changes, long now) throws SQLException {
        List<ShopItem> updated = new ArrayList<>();
        for (Map.Entry<Integer, Rarity> ch : changes.entrySet()) {
            ShopItem item = plugin.shop().item(ch.getKey());
            if (item != null) {
                ShopItem next = item.withRarity(ch.getValue());
                ShopStore.update(c, next, now);
                updated.add(next);
            }
        }
        return () -> plugin.shop().adopt(updated);
    }

    @Override
    public Map<Rarity, Double> chances(List<Draft.Entry> adding) {
        Map<Rarity, Double> weight = new EnumMap<>(Rarity.class);
        double total = 0;
        for (ShopItem i : plugin.shop().catalogue()) {
            if (i.enabled()) {
                double w = (double) i.weight() * i.rarity().weight();
                weight.merge(i.rarity(), w, Double::sum);
                total += w;
            }
        }
        for (Draft.Entry e : adding) {
            if (e.enabled && !e.skipped()) {
                double w = (double) e.weight * e.effective().weight();
                weight.merge(e.effective(), w, Double::sum);
                total += w;
            }
        }
        Map<Rarity, Double> out = new EnumMap<>(Rarity.class);
        for (Rarity r : Rarity.values()) {
            out.put(r, total <= 0 ? 0 : weight.getOrDefault(r, 0.0) / total);
        }
        return out;
    }

    @Override
    public String chanceExplanation() {
        return "the chance that one random shop slot holds an item of this rarity (item weight x rarity weight; featured and"
                + " guaranteed items come first)";
    }
}
