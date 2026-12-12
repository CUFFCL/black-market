package com.cuffcl.blackmarket.gui;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.config.Messages;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.shop.ShopService;
import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/** The Black Market shop a player sees after right-clicking the merchant. */
public final class ShopMenu extends Menu {
    private static final int[] SLOTS = {10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34,
        37, 38, 39, 40, 41, 42, 43};

    private final BlackMarketPlugin plugin;
    private final Player viewer;
    private int page;
    private String category;
    private long lastClick;

    public ShopMenu(BlackMarketPlugin plugin, Player viewer) {
        super(6, Text.mm(plugin.configs().shop().getString("gui.title", "<dark_purple>Black Market")));
        this.plugin = plugin;
        this.viewer = viewer;
    }

    public Player viewer() {
        return viewer;
    }

    @Override
    protected void render() {
        Messages m = plugin.messages();
        ShopService shop = plugin.shop();
        List<ShopItem> all = shop.onSale();
        TreeSet<String> categories = new TreeSet<>();
        for (ShopItem item : all) {
            categories.add(item.category());
        }
        if (category != null && !categories.contains(category)) {
            category = null;
        }
        List<ShopItem> items = new ArrayList<>();
        for (ShopItem item : all) {
            if (category == null || item.category().equals(category)) {
                items.add(item);
            }
        }
        int pages = Math.max(1, (items.size() + SLOTS.length - 1) / SLOTS.length);
        page = Math.max(0, Math.min(page, pages - 1));
        long balance = plugin.money().cached(viewer.getUniqueId());
        set(4, icon(Material.GOLD_NUGGET, m.raw("shop.gui.balance-name"), List.of(
                m.raw("shop.gui.balance-line").replace("<amount>", Text.number(balance)).replace("<currency>", m.currency()))));
        MarketEvent event = plugin.market().current();
        if (event != null) {
            set(8, icon(Material.CLOCK, m.raw("shop.gui.time-name"), List.of(m.raw("shop.gui.time-line").replace("<time>",
                    Text.duration(event.remainingSeconds(plugin.time().now()))))));
        }
        if (categories.size() > 1) {
            List<String> lore = new ArrayList<>();
            lore.add((category == null ? "<green>» " : "<gray>") + "All");
            for (String c : categories) {
                lore.add((c.equals(category) ? "<green>» " : "<gray>") + c);
            }
            lore.add("");
            lore.add("<yellow>Click to change");
            set(0, icon(Material.HOPPER, m.raw("shop.gui.category-name"), lore), e -> {
                List<String> order = new ArrayList<>(categories);
                int index = category == null ? -1 : order.indexOf(category);
                category = index + 1 >= order.size() ? null : order.get(index + 1);
                page = 0;
                refresh();
            });
        }
        for (int i = 0; i < SLOTS.length; i++) {
            int index = page * SLOTS.length + i;
            if (index >= items.size()) {
                break;
            }
            ShopItem item = items.get(index);
            ItemStack display = display(item, balance);
            if (display != null) {
                set(SLOTS[i], display, e -> click(item));
            }
        }
        if (items.isEmpty()) {
            set(22, icon(Material.BARRIER, m.raw("shop.gui.empty-name"), List.of(m.raw("shop.gui.empty-line"))));
        }
        if (page > 0) {
            set(45, icon(Material.ARROW, "<yellow>Previous page"), e -> {
                page--;
                refresh();
            });
        }
        if (page < pages - 1) {
            set(53, icon(Material.ARROW, "<yellow>Next page"), e -> {
                page++;
                refresh();
            });
        }
        set(47, icon(Material.WRITABLE_BOOK, m.raw("shop.gui.quests-name"), List.of(m.raw("shop.gui.quests-line"))),
                e -> new QuestMenu(plugin, viewer).open(viewer));
        set(49, icon(Material.BARRIER, "<red>Close"), e -> viewer.closeInventory());
        fill(Material.BLACK_STAINED_GLASS_PANE);
    }

    private ItemStack display(ShopItem item, long balance) {
        ItemStack stack = plugin.shop().stack(item);
        if (stack == null) {
            return null;
        }
        Messages m = plugin.messages();
        int remaining = plugin.shop().remaining(item.id());
        int bought = plugin.shop().boughtBy(viewer.getUniqueId(), item.id());
        boolean soldOut = remaining == 0;
        boolean limitReached = item.playerLimit() > 0 && bought >= item.playerLimit();
        List<Component> extra = new ArrayList<>();
        extra.add(Component.empty());
        if (item.featured()) {
            extra.add(Text.item(m.raw("shop.lore.featured")));
        }
        extra.add(Text.item(m.raw("shop.lore.rarity").replace("<rarity>", item.rarity().color() + item.rarity().display())));
        extra.add(Text.item(m.raw("shop.lore.price"), "price", Text.number(item.price()), "currency", m.currency()));
        extra.add(Text.item(m.raw("shop.lore.stock"), "stock", remaining < 0 ? "∞" : Text.number(remaining)));
        if (item.playerLimit() > 0) {
            extra.add(Text.item(m.raw("shop.lore.limit"), "bought", bought, "limit", item.playerLimit()));
        }
        extra.add(Component.empty());
        String state = soldOut ? "shop.lore.sold-out" : limitReached ? "shop.lore.limit-reached"
                : balance < item.price() ? "shop.lore.too-expensive" : "shop.lore.click-to-buy";
        extra.add(Text.item(m.raw(state)));
        if (soldOut) {
            // a clear sold-out marker that keeps the real item's name
            ItemStack marker = new ItemStack(Material.BARRIER);
            marker.editMeta(meta -> meta.displayName(stack.effectiveName()));
            return withExtraLore(marker, extra);
        }
        return withExtraLore(stack, extra);
    }

    private void click(ShopItem item) {
        long now = System.currentTimeMillis();
        if (now - lastClick < Math.max(50, plugin.configs().shop().getLong("gui.click-cooldown-ms", 300))) {
            return;
        }
        lastClick = now;
        ShopItem current = plugin.shop().item(item.id());
        if (current == null) {
            refresh();
            return;
        }
        if (plugin.configs().shop().getBoolean("gui.confirm-purchases", true)) {
            new ConfirmMenu(plugin, viewer, current, this).open(viewer);
        } else {
            buy(plugin, viewer, current, this);
        }
    }

    /** Runs the purchase and tells the player what happened. */
    static void buy(BlackMarketPlugin plugin, Player viewer, ShopItem item, ShopMenu back) {
        plugin.shop().purchase(viewer, item.id(), item.price()).thenAccept(result -> {
            Messages m = plugin.messages();
            String key = "shop.result." + result.name().toLowerCase(Locale.ROOT).replace('_', '-');
            ItemStack stack = plugin.shop().stack(item);
            Component name = stack == null ? Component.text("item") : stack.effectiveName();
            viewer.sendMessage(m.get(key, "item", name, "price", Text.number(item.price()), "currency", m.currency(), "balance",
                    Text.number(plugin.money().cached(viewer.getUniqueId()))));
            if (viewer.isOnline() && Menu.current(viewer) != null) {
                if (plugin.market().active()) {
                    back.open(viewer);
                } else {
                    viewer.closeInventory();
                }
            }
        });
    }
}
