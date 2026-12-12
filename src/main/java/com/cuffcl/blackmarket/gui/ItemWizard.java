package com.cuffcl.blackmarket.gui;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.auction.AuctionSelector;
import com.cuffcl.blackmarket.auction.AuctionStore;
import com.cuffcl.blackmarket.catalog.Catalogue;
import com.cuffcl.blackmarket.catalog.Draft;
import com.cuffcl.blackmarket.catalog.ItemManager;
import com.cuffcl.blackmarket.gui.SettingsMenu.Entry;
import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * The item manager menus (1.0.11), the same for the Black Market shop and the Secret Exchange auction items:
 *
 * <ol>
 *   <li>ADD ITEMS: click items in your own inventory; a copy of each is staged in a draft (your items stay yours).</li>
 *   <li>NEXT: the items are read and sorted into the six rarities (off the main thread).</li>
 *   <li>REVIEW: the six categories; inside a category, left-click moves an item one rarity up, right-click one down.</li>
 *   <li>FINISH: a summary, then CONFIRM AND SAVE (all items or none), BACK TO REVIEW or CANCEL DRAFT.</li>
 * </ol>
 *
 * Every click checks the catalogue's admin permission again. Nothing in a draft is on sale or auctioned.
 */
public final class ItemWizard {
    /** The most items one draft holds (a full inventory is 36; this is fifteen of them). */
    public static final int MAX_DRAFT = 540;
    private static final String RARITY = "rarity.yml";
    private static final String AUCTION = "auction.yml";
    private static final int[] RARITY_SLOTS = {19, 20, 21, 23, 24, 25};

    private ItemWizard() {
    }

    // ---------------------------------------------------------------- helpers

    private static void say(BlackMarketPlugin plugin, Player viewer, String template, Object... kv) {
        viewer.sendMessage(plugin.messages().format("<prefix>" + template, kv));
    }

    private static void bar(Player viewer, String text) {
        viewer.sendActionBar(Text.mm(text));
    }

    private static Catalogue cat(BlackMarketPlugin plugin, String id) {
        return plugin.items().catalogue(id);
    }

    /** Runs a click only while the viewer still has the catalogue's permission (it can be taken away while a menu is open). */
    private static Consumer<InventoryClickEvent> guard(BlackMarketPlugin plugin, Player viewer, String catId,
                                                       Consumer<InventoryClickEvent> action) {
        return e -> {
            if (!AdminMenus.allowed(viewer, cat(plugin, catId).permission())) {
                viewer.closeInventory();
                say(plugin, viewer, "<red>You no longer have blackmarket.admin.<p>.", "p", cat(plugin, catId).permission());
                return;
            }
            action.accept(e);
        };
    }

    public static Material icon(Rarity r) {
        return switch (r) {
            case COMMON -> Material.LIGHT_GRAY_DYE;
            case UNCOMMON -> Material.LIME_DYE;
            case RARE -> Material.LIGHT_BLUE_DYE;
            case EPIC -> Material.PURPLE_DYE;
            case LEGENDARY -> Material.ORANGE_DYE;
            case MYTHIC -> Material.RED_DYE;
        };
    }

    private static String named(Rarity r) {
        return r.color() + r.display();
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, "%.1f%%", v * 100);
    }

    private static String safe(String s) {
        return s == null ? "" : s.replace("<", "\\<");
    }

    private static ItemStack counted(ItemStack stack, int count) {
        stack.setAmount(Math.max(1, Math.min(64, count)));
        return stack;
    }

    private static ItemStack glow(ItemStack stack) {
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.setEnchantmentGlintOverride(true);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** Splits a long reason into short lore lines. */
    private static List<String> wrap(String prefix, String text, int width) {
        List<String> out = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            if (line.length() + word.length() + 1 > width && line.length() > 0) {
                out.add(prefix + line);
                line.setLength(0);
            }
            if (line.length() > 0) {
                line.append(' ');
            }
            line.append(word);
        }
        if (line.length() > 0) {
            out.add(prefix + line);
        }
        return out;
    }

    private static ItemStack decoded(BlackMarketPlugin plugin, byte[] data) {
        try {
            return plugin.shop().decode(data);
        } catch (RuntimeException e) {
            return Menu.icon(Material.BARRIER, "<red>Unreadable item", "<gray>This item cannot be read on this server version.");
        }
    }

    private static void pager(SettingsMenu menu, int[] page, int pages) {
        if (page[0] > 0) {
            menu.button(45, Menu.icon(Material.ARROW, "<yellow>◀ Previous page"), e -> {
                page[0]--;
                menu.refresh();
            });
        }
        menu.button(46, Menu.icon(Material.PAPER, "<gold>Page " + (page[0] + 1) + " of " + pages), null);
        if (page[0] < pages - 1) {
            menu.button(47, Menu.icon(Material.ARROW, "<yellow>Next page ▶"), e -> {
                page[0]++;
                menu.refresh();
            });
        }
    }

    private static void frame(SettingsMenu menu, int... slots) {
        for (int s : slots) {
            menu.button(s, Menu.icon(Material.PURPLE_STAINED_GLASS_PANE, " "), null);
        }
    }

    // ---------------------------------------------------------------- hubs

    /** BLACK MARKET ITEMS or SECRET EXCHANGE AUCTION ITEMS: the entry point of a catalogue. */
    public static Menu hub(BlackMarketPlugin plugin, Player viewer, String catId) {
        Catalogue cat = cat(plugin, catId);
        boolean auction = cat.auction();
        Supplier<Menu> back = auction ? () -> EventMenus.auctions(plugin, viewer) : () -> AdminMenus.main(plugin, viewer);
        String title = auction ? "<dark_purple>✦ <gold>SECRET EXCHANGE</gold> — AUCTION ITEMS" : "<dark_purple>✦ <gold>BLACK MARKET ITEMS";
        return new SettingsMenu(plugin, viewer, 5, title, List.of(), back, menu -> {
            List<Catalogue.Saved> saved = cat.saved();
            long enabled = saved.stream().filter(Catalogue.Saved::enabled).count();
            List<String> info = new ArrayList<>();
            info.add("<gray>Saved items: <white>" + saved.size() + " <dark_gray>(" + enabled + " enabled)");
            for (Rarity r : Rarity.values()) {
                long n = saved.stream().filter(s -> s.rarity() == r).count();
                info.add("  " + named(r) + "<gray>: <white>" + n);
            }
            info.add("");
            info.add(auction ? "<gray>Only for the Secret Exchange. Market items are separate." : "<gray>Sold by the travelling merchant. Auction items are separate.");
            menu.button(4, Menu.icon(auction ? Material.GOLDEN_HELMET : Material.ENDER_CHEST, auction ? "<gold>Auction catalogue" : "<gold>Market catalogue", info), null);

            Draft d = plugin.items().draft(viewer.getUniqueId(), catId);
            List<String> addLore = new ArrayList<>(List.of("<gray>Put many items in at once: click them in", "<gray>your inventory, press NEXT, and they are",
                    "<gray>sorted into rarities for you to check.", "<gray>Copies are stored; your items stay yours."));
            if (d != null && !d.isEmpty()) {
                addLore.add("");
                addLore.add("<aqua>Unfinished " + (d.mode() == Draft.Mode.ADD ? "draft" : "rarity review") + ": <white>" + d.size() + " items");
                addLore.add("<aqua>Click to continue where you stopped.");
            }
            addLore.add("");
            addLore.add("<yellow>Click to open");
            menu.button(20, Menu.icon(Material.HOPPER, "<green>✚ Add Items", addLore), guard(plugin, viewer, catId, e -> resume(plugin, viewer, catId)));
            menu.button(21, Menu.icon(Material.CHEST, "<gold>Manage Items", "<gray>Every saved item: prices, stock, enable,", "<gray>delete. One item at a time.", "",
                    "<yellow>Click to open"), guard(plugin, viewer, catId, e -> (auction ? EventMenus.auctionItems(plugin, viewer)
                    : AdminMenus.shopEditor(plugin, viewer, new int[1])).open(viewer)));
            menu.button(22, Menu.icon(Material.AMETHYST_CLUSTER, "<light_purple>Rarity Categories", "<gray>Saved items sorted by rarity, with their", "<gray>chances.",
                    "<gray>Left/right-click an item to move it.", "", "<yellow>Click to open"), guard(plugin, viewer, catId, e -> saved(plugin, viewer, catId).open(viewer)));
            if (auction) {
                menu.button(23, Menu.icon(Material.RABBIT_FOOT, "<gold>Selection Chances", "<gray>In order, or a weighted random draw", "<gray>by rarity. Now: <white>"
                        + AuctionSelector.mode(plugin.configs().auction()).name(), "", "<yellow>Click to open"),
                        guard(plugin, viewer, catId, e -> selection(plugin, viewer).open(viewer)));
                menu.button(24, Menu.icon(Material.COMPARATOR, "<gold>Auction Settings", "<gray>Default starting bids and raises per", "<gray>rarity, scheduling and timing.",
                        "", "<yellow>Click to open"), guard(plugin, viewer, catId, e -> prices(plugin, viewer, catId).open(viewer)));
            } else {
                menu.button(23, Menu.icon(Material.COMPARATOR, "<gold>Shop Settings", "<gray>Stock rules, rotations, discounts and the", "<gray>default prices per rarity.",
                        "", "<yellow>Click to open"), guard(plugin, viewer, catId, e -> shopSettings(plugin, viewer).open(viewer)));
                menu.button(24, Menu.icon(Material.SPYGLASS, "<gold>Stock Preview", "<gray>What a normal market would sell now", "<gray>(only you see it).", "",
                        "<yellow>Click to preview"), guard(plugin, viewer, catId, e -> {
                            viewer.closeInventory();
                            EventMenus.previewStock(plugin, viewer, plugin.tiers().base().id());
                        }));
            }
            menu.button(31, Menu.icon(Material.BOOK, "<aqua>How this works", "<white>1. <gray>Add Items: click items in your inventory.",
                    "<white>2. <gray>NEXT: they are sorted into six rarities.", "<white>3. <gray>Review: left-click = rarer, right = more common.",
                    "<white>4. <gray>Finish: CONFIRM AND SAVE adds them all.", "<gray>Nothing is on sale before step 4."), null);
        });
    }

    /** Continues an unfinished draft where it stopped, or starts a new one. */
    public static void resume(BlackMarketPlugin plugin, Player viewer, String catId) {
        Draft d = plugin.items().draft(viewer.getUniqueId(), catId);
        if (d != null && !d.isEmpty() && (d.step() == Draft.Step.REVIEW || d.mode() == Draft.Mode.RECLASSIFY)) {
            review(plugin, viewer, catId).open(viewer);
        } else {
            add(plugin, viewer, catId, new int[1]).open(viewer);
        }
    }

    // ---------------------------------------------------------------- 1. add items

    public static Menu add(BlackMarketPlugin plugin, Player viewer, String catId, int[] page) {
        Catalogue cat = cat(plugin, catId);
        ItemManager items = plugin.items();
        SettingsMenu menu = new SettingsMenu(plugin, viewer, 6, "<dark_purple>✦ ITEM MANAGER — ADD ITEMS", List.of(), () -> hub(plugin, viewer, catId), m -> {
            Draft d = items.open(viewer.getUniqueId(), catId, Draft.Mode.ADD);
            List<Draft.Entry> entries = d.entries();
            int pages = Math.max(1, (entries.size() + 35) / 36);
            page[0] = Math.max(0, Math.min(page[0], pages - 1));
            for (int i = 0; i < 36; i++) {
                int index = page[0] * 36 + i;
                if (index >= entries.size()) {
                    break;
                }
                Draft.Entry entry = entries.get(index);
                List<Component> lore = List.of(Component.empty(), Text.item("<dark_purple>✦ <gray>Staged copy " + (index + 1) + " of " + entries.size()),
                        Text.item("<red>Click to take it out of the draft"));
                m.button(i, Menu.withExtraLore(decoded(plugin, entry.data), lore), guard(plugin, viewer, catId, e -> {
                    d.remove(entry.entry);
                    items.persist(d);
                    m.refresh();
                }));
            }
            frame(m, 37, 38, 39, 41);
            m.button(36, Menu.icon(Material.BOOK, "<aqua>How to add items", "<white>Click an item in your own inventory <gray>(below)",
                    "<gray>to stage a copy. Your item stays with you;", "<gray>every bit of its data is kept (names,", "<gray>enchantments, custom model, plugin data).",
                    "", "<gray>Click a staged item to take it out again.", "<gray>Press <green>NEXT</green> when you are done: the items", "<gray>are sorted into rarities for you to check.",
                    "", "<gray>Closing this menu keeps the draft, even", "<gray>over a restart. Nothing is on sale yet."), null);
            m.button(40, counted(Menu.icon(Material.BUNDLE, "<gold>Staged: <white>" + entries.size() + " items", "<gray>For: <white>" + cat.title(),
                    "<gray>A draft holds at most " + MAX_DRAFT + " items."), entries.size()), null);
            pager(m, page, pages);
            m.button(48, Menu.icon(Material.LAVA_BUCKET, "<red>Clear the draft", "<gray>Takes every staged copy out.", "<gray>Your own items are not touched."),
                    guard(plugin, viewer, catId, e -> {
                        if (d.isEmpty()) {
                            return;
                        }
                        AdminMenus.confirm(plugin, viewer, "Take all " + d.size() + " staged items out of the draft?", () -> items.discard(d),
                                add(plugin, viewer, catId, new int[1])).open(viewer);
                    }));
            m.button(50, Menu.icon(Material.CHEST_MINECART, "<green>Stage my whole inventory", "<gray>Stages a copy of every item in your", "<gray>inventory (not armour or off-hand).",
                    "<gray>Items already staged are skipped."), guard(plugin, viewer, catId, e -> {
                        int added = 0;
                        int same = 0;
                        for (ItemStack s : viewer.getInventory().getStorageContents()) {
                            if (s == null || s.getType().isAir()) {
                                continue;
                            }
                            if (d.size() >= MAX_DRAFT) {
                                break;
                            }
                            if (items.stage(d, s) == null) {
                                same++;
                            } else {
                                added++;
                            }
                        }
                        items.persist(d);
                        bar(viewer, "<green>Staged " + added + " items" + (same > 0 ? "<gray>, " + same + " were already staged" : ""));
                        m.refresh();
                    }));
            ItemStack next = Menu.icon(Material.LIME_CONCRETE, "<green><bold>NEXT ▶", "<gray>Sort the " + entries.size() + " staged items into", "<gray>rarities and review them.",
                    "", "<yellow>Click to continue");
            for (int s : new int[] {42, 43, 44, 51, 52, 53}) {
                m.button(s, next, guard(plugin, viewer, catId, e -> next(plugin, viewer, catId)));
            }
        });
        menu.onBottomClick(guard(plugin, viewer, catId, e -> {
            ItemStack clicked = e.getCurrentItem();
            if (clicked == null || clicked.getType().isAir()) {
                return;
            }
            Draft d = items.open(viewer.getUniqueId(), catId, Draft.Mode.ADD);
            if (d.mode() != Draft.Mode.ADD) {
                say(plugin, viewer, "<red>Finish or cancel your rarity review first.");
                return;
            }
            if (d.size() >= MAX_DRAFT) {
                bar(viewer, "<red>This draft is full (" + MAX_DRAFT + " items). Press NEXT and save it first.");
                return;
            }
            Draft.Entry staged = items.stage(d, clicked);
            if (staged == null) {
                bar(viewer, "<yellow>That exact item is already staged.");
                return;
            }
            items.persist(d);
            bar(viewer, "<green>Staged: <white>" + safe(staged.name) + " <gray>(" + d.size() + " in the draft)");
            page[0] = (d.size() - 1) / 36;
            menu.refresh();
        }));
        return menu;
    }

    /** NEXT: sorts the draft (off the main thread) and opens the review. */
    private static void next(BlackMarketPlugin plugin, Player viewer, String catId) {
        Draft d = plugin.items().draft(viewer.getUniqueId(), catId);
        if (d == null || d.isEmpty()) {
            bar(viewer, "<red>Stage at least one item first: click it in your inventory.");
            return;
        }
        Menu waiting = new SettingsMenu(plugin, viewer, 3, "<dark_purple>✦ Sorting your items…", List.of(), null, m -> m.button(13,
                Menu.icon(Material.CLOCK, "<gold>Reading " + d.size() + " items", "<gray>Enchantments, attributes, names, lore,",
                        "<gray>custom models and plugin data are checked.", "<gray>This takes a moment."), null));
        waiting.open(viewer);
        plugin.items().analyse(d).whenComplete((done, error) -> {
            if (error != null) {
                say(plugin, viewer, "<red>Sorting failed: <gray><e>. Your draft is kept.", "e", String.valueOf(error.getMessage()));
                if (Menu.current(viewer) == waiting) {
                    add(plugin, viewer, catId, new int[1]).open(viewer);
                }
                return;
            }
            if (Menu.current(viewer) == waiting) {
                review(plugin, viewer, catId).open(viewer);
            } else if (viewer.isOnline()) {
                say(plugin, viewer, "<green>Your " + d.size() + " items are sorted. Open Add Items again to review them.");
            }
        });
    }

    // ---------------------------------------------------------------- 3. review

    public static Menu review(BlackMarketPlugin plugin, Player viewer, String catId) {
        Catalogue cat = cat(plugin, catId);
        ItemManager items = plugin.items();
        Draft first = items.draft(viewer.getUniqueId(), catId);
        boolean reclassify = first != null && first.mode() == Draft.Mode.RECLASSIFY;
        String title = reclassify ? "<dark_purple>✦ REVIEW RARITIES" : "<dark_purple>✦ REVIEW YOUR ITEMS";
        return new SettingsMenu(plugin, viewer, 6, title, List.of(), () -> hub(plugin, viewer, catId), menu -> {
            Draft d = items.draft(viewer.getUniqueId(), catId);
            if (d == null || d.isEmpty()) {
                menu.button(22, Menu.icon(Material.BARRIER, "<gray>Nothing to review", "<gray>This draft is empty or was saved."), null);
                return;
            }
            if (d.entries().stream().anyMatch(e -> !e.analysed())) {
                menu.button(22, Menu.icon(Material.CLOCK, "<gold>Some items are not sorted yet", "", "<yellow>Click to sort them"),
                        guard(plugin, viewer, catId, e -> next(plugin, viewer, catId)));
                return;
            }
            Map<Rarity, Integer> counts = d.counts();
            Map<Rarity, Double> after = cat.chances(d.mode() == Draft.Mode.ADD ? d.entries() : List.of());
            Map<Rarity, Double> now = cat.chances();
            List<String> summary = new ArrayList<>();
            summary.add("<gray>Items: <white>" + d.size());
            summary.add("<gray>Need review: " + (d.reviewCount() > 0 ? "<yellow>" : "<white>") + d.reviewCount());
            summary.add("<gray>Changed by you: <white>" + d.manualCount());
            if (reclassify) {
                summary.add("<gray>Rarities that would change: <white>" + d.changedCount());
            } else if (d.skippedCount() > 0) {
                summary.add("<gray>Already in the catalogue (skipped): <red>" + d.skippedCount());
            }
            summary.add("<gray>For: <white>" + cat.title());
            menu.button(4, Menu.icon(Material.WRITABLE_BOOK, "<gold>Your draft", summary), null);
            for (Rarity r : Rarity.values()) {
                List<Draft.Entry> of = d.of(r);
                long enabled = of.stream().filter(e -> e.enabled).count();
                long review = of.stream().filter(e -> e.review && !e.manual).count();
                long manual = of.stream().filter(e -> e.manual).count();
                List<String> lore = new ArrayList<>();
                lore.add("<gray>Items: <white>" + of.size() + " <dark_gray>(" + enabled + " enabled)");
                if (review > 0) {
                    lore.add("<yellow>⚠ Need review: " + review);
                }
                if (manual > 0) {
                    lore.add("<aqua>✎ Changed by you: " + manual);
                }
                if (reclassify) {
                    lore.add("<gray>Chance now: <white>" + pct(now.get(r)));
                } else {
                    lore.add("<gray>Chance after saving: <white>" + pct(after.get(r)) + " <dark_gray>(now " + pct(now.get(r)) + ")");
                    lore.add("<gray>Default " + (cat.auction() ? "starting bid" : "price") + ": <gold>" + Text.number(items.defaultPrice(cat, r)));
                }
                lore.add("");
                lore.add("<yellow>Click <gray>open this category");
                if (!reclassify && !of.isEmpty()) {
                    lore.add("<yellow>Shift-click <gray>one " + (cat.auction() ? "starting bid" : "price") + " for all of them");
                }
                ItemStack icon = counted(Menu.icon(icon(r), named(r) + " <gray>(" + of.size() + ")", lore), of.size());
                menu.button(RARITY_SLOTS[r.ordinal()], icon, guard(plugin, viewer, catId, e -> {
                    if (e.getClick().isShiftClick() && !reclassify && !of.isEmpty()) {
                        batchPrice(plugin, viewer, catId, r);
                    } else {
                        category(plugin, viewer, catId, r, new int[1]).open(viewer);
                    }
                }));
            }
            int review = d.reviewCount();
            menu.button(22, counted(Menu.icon(review > 0 ? Material.BELL : Material.GREEN_CANDLE, review > 0 ? "<yellow>⚠ Needs review (" + review + ")"
                    : "<green>Nothing needs review", review > 0 ? List.of("<gray>Items where the evidence was weak or close", "<gray>to the border between two rarities.",
                    "<gray>Check them; left/right-click to adjust.", "", "<yellow>Click to open") : List.of("<gray>Every suggestion had clear evidence.")), review),
                    review > 0 ? guard(plugin, viewer, catId, e -> category(plugin, viewer, catId, null, new int[1]).open(viewer)) : null);
            menu.button(13, Menu.icon(Material.BOOK, "<aqua>How to review", "<gray>Open a rarity to see its items.", "<yellow>Left-click <gray>an item: one rarity higher.",
                    "<yellow>Right-click <gray>an item: one rarity lower.", "<yellow>Shift-click <gray>an item: its settings, an exact", "<gray>rarity, or remove it.",
                    "", "<gray>Your choices are remembered for the same", "<gray>item next time (once you save)."), null);
            frame(menu, 36, 37, 38, 39, 40, 41);
            if (!reclassify) {
                menu.button(45, Menu.icon(Material.HOPPER, "<green>✚ Add more items", "<gray>Back to the staging area. Your review", "<gray>choices are kept."),
                        guard(plugin, viewer, catId, e -> {
                            d.step(Draft.Step.ADD);
                            items.persist(d);
                            add(plugin, viewer, catId, new int[1]).open(viewer);
                        }));
            }
            menu.button(47, Menu.icon(Material.BARRIER, "<red>Cancel draft", "<gray>Throws the draft away. Nothing is saved;", "<gray>the catalogue stays as it is."),
                    guard(plugin, viewer, catId, e -> cancel(plugin, viewer, catId, () -> review(plugin, viewer, catId))));
            menu.button(48, Menu.icon(Material.MUSIC_DISC_CAT, "<gold>Reset all to suggestions", "<gray>Undo every rarity you changed in this", "<gray>draft."),
                    guard(plugin, viewer, catId, e -> {
                        if (d.manualCount() == 0) {
                            bar(viewer, "<gray>You have not changed any rarity.");
                            return;
                        }
                        AdminMenus.confirm(plugin, viewer, "Undo your " + d.manualCount() + " rarity changes?", () -> items.acceptSuggestions(d),
                                review(plugin, viewer, catId)).open(viewer);
                    }));
            ItemStack finish = Menu.icon(Material.LIME_CONCRETE, "<green><bold>FINISH ▶", "<gray>A summary, then confirm and save.", "", "<yellow>Click to continue");
            for (int s : new int[] {42, 43, 44, 51, 52, 53}) {
                menu.button(s, finish, guard(plugin, viewer, catId, e -> finish(plugin, viewer, catId).open(viewer)));
            }
        });
    }

    private static void cancel(BlackMarketPlugin plugin, Player viewer, String catId, Supplier<Menu> back) {
        Draft d = plugin.items().draft(viewer.getUniqueId(), catId);
        if (d == null) {
            hub(plugin, viewer, catId).open(viewer);
            return;
        }
        Menu no = back.get();
        new SettingsMenu(plugin, viewer, 3, "<red>Cancel this draft?", List.of(), null, m -> {
            m.button(13, Menu.icon(Material.PAPER, "<yellow>Throw away the draft of " + d.size() + " items?", "<gray>Nothing is saved. The catalogue and your",
                    "<gray>own items are not touched."), null);
            m.button(11, Menu.icon(Material.RED_CONCRETE, "<red>Yes, cancel the draft"), guard(plugin, viewer, catId, e -> {
                plugin.items().discard(d);
                say(plugin, viewer, "<gray>Draft cancelled. Nothing was saved.");
                hub(plugin, viewer, catId).open(viewer);
            }));
            m.button(15, Menu.icon(Material.LIME_CONCRETE, "<green>No, keep it"), e -> no.open(viewer));
        }).open(viewer);
    }

    private static void batchPrice(BlackMarketPlugin plugin, Player viewer, String catId, Rarity r) {
        Catalogue cat = cat(plugin, catId);
        Draft d = plugin.items().draft(viewer.getUniqueId(), catId);
        if (d == null) {
            return;
        }
        int n = d.of(r).size();
        viewer.closeInventory();
        String q = cat.auction() ? "Starting bid for all " + n + " " + r.display() + " items, optionally a minimum raise (e.g. 500 50), or 'default'"
                : "Price for all " + n + " " + r.display() + " items, or 'default'";
        plugin.prompts().ask(viewer, q, text -> {
            long[] parsed = parsePrice(text, cat.auction());
            if (parsed == null) {
                say(plugin, viewer, "<red>Type a whole number from <min> to <max>, or 'default'.", "min", cat.auction() ? 1 : 0, "max", Text.number(ShopItem.MAX_PRICE));
            } else {
                for (Draft.Entry e : d.of(r)) {
                    e.price = parsed[0];
                    if (cat.auction()) {
                        e.increment = parsed[1];
                    }
                }
                plugin.items().persist(d);
                say(plugin, viewer, "<green>Set for <n> <r> items.", "n", n, "r", Text.mm(named(r)));
            }
            review(plugin, viewer, catId).open(viewer);
        });
    }

    /** "500", "500 50", "default" -> {price, raise}, -1 = the default; null when invalid. */
    static long[] parsePrice(String text, boolean auction) {
        String t = text.trim().toLowerCase(Locale.ROOT).replace(",", "").replace("_", "");
        if (t.equals("default") || t.equals("reset")) {
            return new long[] {-1, -1};
        }
        String[] p = t.split("\\s+");
        try {
            long price = Long.parseLong(p[0]);
            long raise = p.length > 1 ? Long.parseLong(p[1]) : -1;
            if (price < (auction ? 1 : 0) || price > ShopItem.MAX_PRICE || (p.length > 1 && (raise < 1 || raise > ShopItem.MAX_PRICE))) {
                return null;
            }
            return new long[] {price, raise};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- a category of the draft

    /** The items of one rarity in the draft; {@code rarity} null = every item that needs review. */
    public static Menu category(BlackMarketPlugin plugin, Player viewer, String catId, Rarity rarity, int[] page) {
        Catalogue cat = cat(plugin, catId);
        ItemManager items = plugin.items();
        Draft first = items.draft(viewer.getUniqueId(), catId);
        String title = rarity == null ? "<dark_purple>✦ <yellow>Needs review" : "<dark_purple>✦ " + named(rarity) + " items";
        return new SettingsMenu(plugin, viewer, 6, title, List.of(), () -> review(plugin, viewer, catId), menu -> {
            Draft d = items.draft(viewer.getUniqueId(), catId);
            if (d == null || d != first) {
                menu.button(22, Menu.icon(Material.BARRIER, "<gray>This draft was saved or cancelled."), null);
                return;
            }
            List<Draft.Entry> list = new ArrayList<>();
            for (Draft.Entry e : d.entries()) {
                if (rarity == null ? e.review && !e.manual : e.effective() == rarity) {
                    list.add(e);
                }
            }
            int pages = Math.max(1, (list.size() + 44) / 45);
            page[0] = Math.max(0, Math.min(page[0], pages - 1));
            for (int i = 0; i < 45; i++) {
                int index = page[0] * 45 + i;
                if (index >= list.size()) {
                    break;
                }
                Draft.Entry entry = list.get(index);
                menu.button(i, Menu.withExtraLore(decoded(plugin, entry.data), toLore(entryLore(plugin, cat, d, entry, true))),
                        guard(plugin, viewer, catId, e -> {
                            ClickType click = e.getClick();
                            if (click.isShiftClick()) {
                                options(plugin, viewer, catId, entry.entry, () -> category(plugin, viewer, catId, rarity, page)).open(viewer);
                                return;
                            }
                            Rarity from = entry.effective();
                            Rarity to = click.isLeftClick() ? from.up() : click.isRightClick() ? from.down() : from;
                            if (to == from) {
                                bar(viewer, click.isLeftClick() ? "<gray>Already " + named(from) + "<gray>: the highest rarity."
                                        : click.isRightClick() ? "<gray>Already " + named(from) + "<gray>: the lowest rarity." : "<gray>Left or right-click.");
                                return;
                            }
                            items.choose(d, entry, to);
                            bar(viewer, "<white>" + safe(entry.name) + " <gray>→ " + named(to) + (entry.manual ? " <aqua>(changed by you)" : " <gray>(the suggestion)"));
                            menu.refresh();
                        }));
            }
            pager(menu, page, pages);
            menu.button(51, Menu.icon(Material.BOOK, "<aqua>Click actions", "<yellow>Left-click <gray>one rarity higher", "<yellow>Right-click <gray>one rarity lower",
                    "<yellow>Shift-click <gray>settings, exact rarity, remove", "", "<gray>An item you move goes to that rarity's", "<gray>page. Mythic is the highest, Common",
                    "<gray>the lowest: nothing wraps around."), null);
            if (list.isEmpty()) {
                menu.button(22, Menu.icon(Material.LIGHT_GRAY_STAINED_GLASS_PANE, "<gray>No items here"), null);
            }
        });
    }

    private static List<Component> toLore(List<String> lines) {
        List<Component> out = new ArrayList<>();
        for (String l : lines) {
            out.add(Text.item(l));
        }
        return out;
    }

    private static List<String> entryLore(BlackMarketPlugin plugin, Catalogue cat, Draft d, Draft.Entry e, boolean actions) {
        ItemManager items = plugin.items();
        List<String> lore = new ArrayList<>();
        lore.add("");
        lore.add("<dark_purple>✦ <gray>Rarity: " + named(e.effective()) + (e.manual ? " <aqua>✎ changed by you" : ""));
        if (e.current != null) {
            lore.add("<gray>Saved now as: " + named(e.current) + (e.current != e.effective() ? " <yellow>(will change)" : ""));
        }
        if (e.suggested != null) {
            lore.add("<gray>Suggested: " + named(e.suggested));
        }
        lore.addAll(wrap("<dark_gray>", "Why: " + safe(e.reason), 42));
        if (e.review && !e.manual) {
            lore.add("<yellow>⚠ Needs review: weak or borderline evidence");
        }
        if (e.duplicateOf > 0 && e.refId == 0) {
            lore.add(e.keepDuplicate ? "<green>Already saved as #" + e.duplicateOf + ": a second copy is kept"
                    : "<red>Already saved as #" + e.duplicateOf + ": skipped on save");
        }
        if (d.mode() == Draft.Mode.ADD) {
            long price = items.price(cat, e);
            String own = e.price >= 0 ? "" : " <dark_gray>(rarity default)";
            if (cat.auction()) {
                lore.add("<gray>Starting bid: <gold>" + Text.number(price) + own);
                lore.add("<gray>Minimum raise: <gold>" + Text.number(items.increment(e, price)) + (e.increment > 0 ? "" : " <dark_gray>(% of the bid)"));
                lore.add("<gray>" + (e.repeatable ? "Repeatable" : "One-off (sold once)") + ", weight " + e.weight);
            } else {
                lore.add("<gray>Price: <gold>" + Text.number(price) + " <gray>Dirty Money" + own);
                lore.add("<gray>Stock: <white>" + (e.stock < 0 ? "unlimited" : e.stock) + "<gray>, per player: <white>" + (e.playerLimit < 0 ? "no limit" : e.playerLimit));
            }
            lore.add(e.enabled ? "<green>Enabled" : "<red>Disabled (saved, but not offered)");
        }
        if (actions) {
            lore.add("");
            lore.add(e.effective() == Rarity.MYTHIC ? "<dark_gray>Left-click: already the highest" : "<yellow>Left-click <gray>→ " + named(e.effective().up()));
            lore.add(e.effective() == Rarity.COMMON ? "<dark_gray>Right-click: already the lowest" : "<yellow>Right-click <gray>→ " + named(e.effective().down()));
            lore.add("<yellow>Shift-click <gray>settings");
        }
        return lore;
    }

    // ---------------------------------------------------------------- item settings in the draft

    public static Menu options(BlackMarketPlugin plugin, Player viewer, String catId, int entryId, Supplier<Menu> back) {
        Catalogue cat = cat(plugin, catId);
        ItemManager items = plugin.items();
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>✦ Item settings", List.of(), back, menu -> {
            Draft d = items.draft(viewer.getUniqueId(), catId);
            Draft.Entry e = d == null ? null : d.get(entryId);
            if (e == null) {
                menu.button(22, Menu.icon(Material.BARRIER, "<gray>This item is no longer in the draft."), null);
                return;
            }
            menu.button(4, Menu.withExtraLore(decoded(plugin, e.data), toLore(entryLore(plugin, cat, d, e, false))), null);
            for (Rarity r : Rarity.values()) {
                boolean selected = e.effective() == r;
                ItemStack icon = Menu.icon(icon(r), (selected ? "<white>▶ " : "") + named(r) + (selected ? " <white>◀" : ""),
                        List.of(r == e.suggested ? "<gray>The suggestion" : "", selected ? "<green>Chosen" : "<yellow>Click to choose"));
                menu.button(10 + r.ordinal(), selected ? glow(icon) : icon, guard(plugin, viewer, catId, c -> {
                    items.choose(d, e, r);
                    menu.refresh();
                }));
            }
            menu.button(16, Menu.icon(Material.MUSIC_DISC_CAT, "<gold>Reset to the suggestion", "<gray>Suggested: " + (e.suggested == null ? "-" : named(e.suggested))),
                    guard(plugin, viewer, catId, c -> {
                        items.reset(d, e);
                        menu.refresh();
                    }));
            if (d.mode() == Draft.Mode.ADD) {
                Supplier<Menu> self = () -> options(plugin, viewer, catId, entryId, back);
                menu.button(28, Menu.icon(Material.GOLD_INGOT, "<gold>" + (cat.auction() ? "Starting bid" : "Price"), "<gray>Now: <white>"
                        + Text.number(items.price(cat, e)) + (e.price < 0 ? " <dark_gray>(rarity default)" : ""), "", "<yellow>Click to type a value or 'default'"),
                        guard(plugin, viewer, catId, c -> number(plugin, viewer, cat.auction() ? "Starting bid (or 'default')" : "Price in Dirty Money (or 'default')",
                                cat.auction() ? 1 : 0, ShopItem.MAX_PRICE, true, v -> e.price = v, d, self)));
                if (cat.auction()) {
                    menu.button(29, Menu.icon(Material.GOLD_NUGGET, "<gold>Minimum raise", "<gray>Now: <white>" + Text.number(items.increment(e, items.price(cat, e)))
                            + (e.increment > 0 ? "" : " <dark_gray>(% of the bid)"), "", "<yellow>Click to type a value or 'default'"),
                            guard(plugin, viewer, catId, c -> number(plugin, viewer, "Minimum raise (or 'default')", 1, ShopItem.MAX_PRICE, true,
                                    v -> e.increment = v, d, self)));
                    menu.button(30, Menu.icon(e.repeatable ? Material.REPEATER : Material.COMPARATOR, "<gold>Repeatable: " + (e.repeatable ? "<green>yes" : "<red>no"),
                            "<gray>A one-off item is auctioned once; after", "<gray>it is sold it is disabled.", "", "<yellow>Click to switch"),
                            guard(plugin, viewer, catId, c -> {
                                e.repeatable = !e.repeatable;
                                items.persist(d);
                                menu.refresh();
                            }));
                } else {
                    menu.button(29, Menu.icon(Material.CHEST, "<gold>Stock", "<gray>Now: <white>" + (e.stock < 0 ? "unlimited" : e.stock), "",
                            "<yellow>Click to type a number or 'unlimited'"), guard(plugin, viewer, catId, c -> number(plugin, viewer,
                            "Stock per market (or 'unlimited')", 0, ShopItem.MAX_STOCK, false, v -> e.stock = (int) v, d, self)));
                    menu.button(30, Menu.icon(Material.PLAYER_HEAD, "<gold>Per-player limit", "<gray>Now: <white>" + (e.playerLimit < 0 ? "no limit" : e.playerLimit), "",
                            "<yellow>Click to type a number or 'none'"), guard(plugin, viewer, catId, c -> number(plugin, viewer,
                            "Most one player may buy per market (or 'none')", 1, ShopItem.MAX_STOCK, false, v -> e.playerLimit = (int) v, d, self)));
                }
                menu.button(31, Menu.icon(e.enabled ? Material.LIME_DYE : Material.GRAY_DYE, "<gold>Enabled: " + (e.enabled ? "<green>yes" : "<red>no"),
                        "<gray>A disabled item is saved but never", "<gray>offered until you enable it.", "", "<yellow>Click to switch"),
                        guard(plugin, viewer, catId, c -> {
                            e.enabled = !e.enabled;
                            items.persist(d);
                            menu.refresh();
                        }));
                menu.button(32, Menu.icon(Material.RABBIT_FOOT, "<gold>Weight", "<gray>Now: <white>" + e.weight, "<gray>Inside its rarity, a higher weight is",
                        "<gray>chosen more often (1 to 1000).", "", "<yellow>Click to type a value"), guard(plugin, viewer, catId, c -> number(plugin, viewer,
                        "Weight from 1 to 1000", 1, 1000, false, v -> e.weight = (int) Math.max(1, v), d, self)));
                if (e.duplicateOf > 0) {
                    menu.button(33, Menu.icon(e.keepDuplicate ? Material.LIME_CANDLE : Material.RED_CANDLE, "<gold>Already saved as #" + e.duplicateOf,
                            e.keepDuplicate ? "<green>A second copy will be added." : "<red>Skipped on save (no double entry).", "", "<yellow>Click to switch"),
                            guard(plugin, viewer, catId, c -> {
                                e.keepDuplicate = !e.keepDuplicate;
                                items.persist(d);
                                menu.refresh();
                            }));
                }
                menu.button(34, Menu.icon(Material.LAVA_BUCKET, "<red>Remove from the draft", "<gray>Only the staged copy; nothing else."),
                        guard(plugin, viewer, catId, c -> {
                            d.remove(e.entry);
                            items.persist(d);
                            bar(viewer, "<gray>Removed from the draft.");
                            if (d.isEmpty()) {
                                hub(plugin, viewer, catId).open(viewer);
                            } else {
                                back.get().open(viewer);
                            }
                        }));
            } else {
                menu.button(31, Menu.icon(Material.PAPER, "<gray>Prices and stock", "<gray>A rarity review only changes rarities.", "<gray>Use Manage Items for the rest."), null);
            }
        });
    }

    /** Asks for a number ("default", "unlimited" and "none" are -1). */
    private static void number(BlackMarketPlugin plugin, Player viewer, String question, long min, long max, boolean allowDefault,
                               LongConsumer set, Draft d, Supplier<Menu> reopen) {
        viewer.closeInventory();
        plugin.prompts().ask(viewer, question, text -> {
            String t = text.trim().toLowerCase(Locale.ROOT).replace(",", "").replace("_", "");
            long v;
            if (t.equals("default") || t.equals("unlimited") || t.equals("none") || t.equals("reset")) {
                v = -1;
            } else {
                try {
                    v = Long.parseLong(t);
                } catch (NumberFormatException ex) {
                    v = Long.MIN_VALUE;
                }
                if (v < min || v > max) {
                    say(plugin, viewer, "<red>Type a whole number from <min> to <max>.", "min", Text.number(min), "max", Text.number(max));
                    reopen.get().open(viewer);
                    return;
                }
            }
            set.accept(v);
            plugin.items().persist(d);
            reopen.get().open(viewer);
        });
    }

    // ---------------------------------------------------------------- 5. finish

    public static Menu finish(BlackMarketPlugin plugin, Player viewer, String catId) {
        Catalogue cat = cat(plugin, catId);
        ItemManager items = plugin.items();
        boolean[] used = new boolean[1];
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>✦ CONFIRM AND SAVE", List.of(), null, menu -> {
            Draft d = items.draft(viewer.getUniqueId(), catId);
            if (d == null || d.isEmpty()) {
                menu.button(22, Menu.icon(Material.BARRIER, "<gray>This draft was saved or cancelled."), e -> hub(plugin, viewer, catId).open(viewer));
                return;
            }
            boolean add = d.mode() == Draft.Mode.ADD;
            int ready = add ? d.size() - d.skippedCount() : d.changedCount();
            List<String> lore = new ArrayList<>();
            if (add) {
                lore.add("<gray>Items ready: <white>" + ready + " <gray>→ <white>" + cat.title());
                if (d.skippedCount() > 0) {
                    lore.add("<gray>Already saved (skipped): <red>" + d.skippedCount());
                }
            } else {
                lore.add("<gray>Rarities that change: <white>" + ready + " <gray>of " + d.size());
            }
            lore.add("");
            Map<Rarity, Integer> counts = d.counts();
            for (Rarity r : Rarity.values()) {
                lore.add("  " + named(r) + "<gray>: <white>" + counts.get(r));
            }
            lore.add("");
            lore.add("<gray>Changed by you: <white>" + d.manualCount());
            lore.add("<gray>Need review: " + (d.reviewCount() > 0 ? "<yellow>" + d.reviewCount() + " (they keep their suggestion)" : "<white>0"));
            menu.button(13, Menu.icon(Material.WRITABLE_BOOK, "<gold>Summary", lore), null);
            menu.button(28, Menu.icon(Material.ARROW, "<yellow>◀ BACK TO REVIEW"), guard(plugin, viewer, catId, e -> review(plugin, viewer, catId).open(viewer)));
            menu.button(34, Menu.icon(Material.BARRIER, "<red>CANCEL DRAFT", "<gray>Nothing is saved."),
                    guard(plugin, viewer, catId, e -> cancel(plugin, viewer, catId, () -> finish(plugin, viewer, catId))));
            ItemStack confirm = Menu.icon(Material.LIME_CONCRETE, "<green><bold>✔ CONFIRM AND SAVE", add
                    ? List.of("<gray>Adds " + ready + " items to " + cat.title() + ".", "<gray>All of them or none: if anything fails,", "<gray>nothing is added and the draft stays.")
                    : List.of("<gray>Changes " + ready + " rarities.", "<gray>All of them or none."));
            for (int s : new int[] {30, 31, 32}) {
                menu.button(s, confirm, guard(plugin, viewer, catId, e -> {
                    if (used[0]) {
                        return;
                    }
                    if (ready == 0) {
                        if (!add) {
                            items.discard(d);
                            say(plugin, viewer, "<gray>No rarity changes, nothing to save. The review is closed.");
                        } else {
                            say(plugin, viewer, "<yellow>Every item is already saved; keep a second copy in its settings, or cancel the draft.");
                        }
                        hub(plugin, viewer, catId).open(viewer);
                        return;
                    }
                    used[0] = true;
                    viewer.closeInventory();
                    say(plugin, viewer, "<gray>Saving…");
                    items.save(d).thenAccept(r -> {
                        if (r.error() != null) {
                            say(plugin, viewer, "<red>✘ Nothing was saved: <gray><e></gray>. Your draft is kept; try again or cancel it.", "e", r.error());
                        } else if (add) {
                            say(plugin, viewer, "<green>✔ Saved <white><n></white> <w> into <t>.<s>", "n", r.saved(), "w", r.saved() == 1 ? "item" : "items",
                                    "t", cat.title(), "s", r.skipped() > 0 ? " " + r.skipped() + " already saved " + (r.skipped() == 1 ? "item was" : "items were")
                                    + " skipped." : "");
                        } else {
                            say(plugin, viewer, "<green>✔ Changed <white><n></white> <w> in <t>.", "n", r.changed(), "w", r.changed() == 1 ? "rarity" : "rarities",
                                    "t", cat.title());
                        }
                        if (viewer.isOnline()) {
                            (r.error() == null ? hub(plugin, viewer, catId) : review(plugin, viewer, catId)).open(viewer);
                        }
                    });
                }));
            }
        });
    }

    // ---------------------------------------------------------------- saved items by rarity

    public static Menu saved(BlackMarketPlugin plugin, Player viewer, String catId) {
        Catalogue cat = cat(plugin, catId);
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>✦ Rarity Categories", List.of(), () -> hub(plugin, viewer, catId), menu -> {
            List<Catalogue.Saved> saved = cat.saved();
            Map<Rarity, Double> chances = cat.chances();
            for (Rarity r : Rarity.values()) {
                List<Catalogue.Saved> of = saved.stream().filter(s -> s.rarity() == r).toList();
                long enabled = of.stream().filter(Catalogue.Saved::enabled).count();
                List<String> lore = new ArrayList<>();
                lore.add("<gray>Items: <white>" + of.size() + " <dark_gray>(" + enabled + " enabled)");
                lore.add("<gray>Chance: <white>" + pct(chances.get(r)));
                if (enabled == 0) {
                    lore.add("<dark_gray>No enabled item: its share goes to the others.");
                }
                lore.add("");
                lore.add("<yellow>Click to open");
                menu.button(RARITY_SLOTS[r.ordinal()], counted(Menu.icon(icon(r), named(r) + " <gray>(" + of.size() + ")", lore), of.size()),
                        guard(plugin, viewer, catId, e -> savedCategory(plugin, viewer, catId, r, new int[1]).open(viewer)));
            }
            menu.button(4, Menu.icon(Material.BOOK, "<aqua>What the chance means", wrap("<gray>", "The chance is " + cat.chanceExplanation() + ".", 40)), null);
            menu.button(38, Menu.icon(Material.SPYGLASS, "<gold>Suggest rarities for saved items", "<gray>Sorts the saved items again with the", "<gray>current rules. You see every change first:",
                    "<gray>nothing is changed until you confirm.", "<gray>Rarities you chose by hand are kept as", "<gray>they are unless you move them.", "", "<yellow>Click to preview"),
                    guard(plugin, viewer, catId, e -> {
                        Draft existing = plugin.items().draft(viewer.getUniqueId(), catId);
                        if (existing != null && !existing.isEmpty()) {
                            say(plugin, viewer, "<yellow>You have an unfinished draft for this catalogue. Finish or cancel it first.");
                            resume(plugin, viewer, catId);
                            return;
                        }
                        if (saved.isEmpty()) {
                            bar(viewer, "<gray>There are no saved items yet.");
                            return;
                        }
                        Draft d = plugin.items().reclassify(viewer.getUniqueId(), catId);
                        next(plugin, viewer, d.catalogue());
                    }));
            menu.button(42, Menu.icon(Material.CAULDRON, "<red>Forget learned rarities", "<gray>Remembered: <white>" + plugin.items().remembered() + " items",
                    "<gray>Rarities staff chose for exact items are", "<gray>used again for the same item. Forgetting", "<gray>them does not change saved items.", "",
                    "<yellow>Click to forget them (asks first)"), guard(plugin, viewer, catId, e -> AdminMenus.confirm(plugin, viewer,
                    "Forget " + plugin.items().remembered() + " learned rarities?", () -> plugin.items().forget().thenAccept(n -> say(plugin, viewer,
                    "<gray>Forgot <n> learned rarities.", "n", n)), saved(plugin, viewer, catId)).open(viewer)));
        });
    }

    public static Menu savedCategory(BlackMarketPlugin plugin, Player viewer, String catId, Rarity rarity, int[] page) {
        Catalogue cat = cat(plugin, catId);
        boolean[] busy = new boolean[1];
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>✦ Saved " + named(rarity) + " items", List.of(), () -> saved(plugin, viewer, catId), menu -> {
            List<Catalogue.Saved> list = cat.saved().stream().filter(s -> s.rarity() == rarity).toList();
            int pages = Math.max(1, (list.size() + 44) / 45);
            page[0] = Math.max(0, Math.min(page[0], pages - 1));
            for (int i = 0; i < 45; i++) {
                int index = page[0] * 45 + i;
                if (index >= list.size()) {
                    break;
                }
                Catalogue.Saved s = list.get(index);
                List<String> lore = new ArrayList<>();
                lore.add("");
                lore.add("<dark_purple>✦ <gray>#" + s.id() + " " + named(s.rarity()) + (s.enabled() ? " <green>enabled" : " <red>disabled"));
                lore.add("<gray>" + safe(s.detail()));
                lore.add("");
                lore.add(rarity == Rarity.MYTHIC ? "<dark_gray>Left-click: already the highest" : "<yellow>Left-click <gray>→ " + named(rarity.up()));
                lore.add(rarity == Rarity.COMMON ? "<dark_gray>Right-click: already the lowest" : "<yellow>Right-click <gray>→ " + named(rarity.down()));
                lore.add("<yellow>Shift-left <gray>edit in Manage Items");
                lore.add("<yellow>Shift-right <gray>copy to the " + (cat.auction() ? "Black Market" : "auction") + " draft");
                menu.button(i, Menu.withExtraLore(decoded(plugin, s.data()), toLore(lore)), guard(plugin, viewer, catId, e -> {
                    ClickType click = e.getClick();
                    if (click == ClickType.SHIFT_LEFT) {
                        (cat.auction() ? EventMenus.auctionItems(plugin, viewer) : AdminMenus.shopItem(plugin, viewer, s.id(), new int[1])).open(viewer);
                        return;
                    }
                    if (click == ClickType.SHIFT_RIGHT) {
                        copyToOther(plugin, viewer, catId, s, () -> savedCategory(plugin, viewer, catId, rarity, page));
                        return;
                    }
                    Rarity to = click.isLeftClick() ? rarity.up() : click.isRightClick() ? rarity.down() : rarity;
                    if (to == rarity || busy[0]) {
                        return;
                    }
                    busy[0] = true;
                    plugin.items().setSavedRarity(catId, s, to).thenAccept(error -> {
                        busy[0] = false;
                        bar(viewer, error == null ? "<white>#" + s.id() + " <gray>→ " + named(to) : "<red>Not changed: " + safe(error));
                        if (Menu.current(viewer) == menu) {
                            menu.refresh();
                        }
                    });
                }));
            }
            pager(menu, page, pages);
            menu.button(51, Menu.icon(Material.BOOK, "<aqua>Click actions", "<gray>Changes here are saved at once and", "<gray>remembered for the same item.",
                    "<yellow>Left <gray>rarer, <yellow>right <gray>more common."), null);
        });
    }

    /** Copies a saved item into the other catalogue's draft (after a confirmation); it is reviewed and saved there. */
    private static void copyToOther(BlackMarketPlugin plugin, Player viewer, String catId, Catalogue.Saved s, Supplier<Menu> back) {
        String other = catId.equals("shop") ? "auction" : "shop";
        Catalogue to = cat(plugin, other);
        if (!AdminMenus.allowed(viewer, to.permission())) {
            say(plugin, viewer, "<red>You need blackmarket.admin.<p> for <t>.", "p", to.permission(), "t", to.title());
            return;
        }
        AdminMenus.confirm(plugin, viewer, "Copy #" + s.id() + " into your " + to.title() + " draft?", () -> {
            Draft d = plugin.items().open(viewer.getUniqueId(), other, Draft.Mode.ADD);
            if (d.mode() != Draft.Mode.ADD) {
                say(plugin, viewer, "<red>Finish the rarity review of <t> first.", "t", to.title());
                return;
            }
            ItemStack stack;
            try {
                stack = plugin.shop().decode(s.data());
            } catch (RuntimeException ex) {
                say(plugin, viewer, "<red>This item cannot be read on this server.");
                return;
            }
            if (plugin.items().stage(d, stack) == null) {
                say(plugin, viewer, "<yellow>It is already in that draft.");
                return;
            }
            d.step(Draft.Step.ADD);
            plugin.items().persist(d);
            say(plugin, viewer, "<green>Copied into your <t> draft. Open its Add Items to review and save it; the two catalogues stay separate.",
                    "t", to.title());
        }, back.get()).open(viewer);
    }

    // ---------------------------------------------------------------- settings pages

    /** Shop Settings: the existing shop settings plus the default prices per rarity. */
    public static Menu shopSettings(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 4, "<dark_purple>✦ Shop Settings", List.of(), () -> hub(plugin, viewer, "shop"), menu -> {
            menu.button(11, Menu.icon(Material.COMPARATOR, "<gold>Stock and rotation rules", "<gray>Items per market, rotations, discounts,", "<gray>limits.", "",
                    "<yellow>Click to open"), guard(plugin, viewer, "shop", e -> AdminMenus.shopSettings(plugin, viewer).open(viewer)));
            menu.button(15, Menu.icon(Material.GOLD_INGOT, "<gold>Default prices per rarity", "<gray>Used for added items that have no own", "<gray>price.", "",
                    "<yellow>Click to open"), guard(plugin, viewer, "shop", e -> prices(plugin, viewer, "shop").open(viewer)));
        });
    }

    /** Default prices (shop) or starting bids and raises (auction) per rarity, from rarity.yml. */
    public static Menu prices(BlackMarketPlugin plugin, Player viewer, String catId) {
        boolean auction = cat(plugin, catId).auction();
        String base = auction ? "default-prices.auction-start." : "default-prices.shop.";
        List<Entry> entries = new ArrayList<>();
        int[] slots = {10, 11, 12, 14, 15, 16};
        for (Rarity r : Rarity.values()) {
            entries.add(Entry.number(slots[r.ordinal()], icon(r), r.display() + (auction ? " starting bid" : " price"), RARITY,
                    base + r.name().toLowerCase(Locale.ROOT), 50, auction ? 1 : 0, ShopItem.MAX_PRICE,
                    "For new " + r.display() + " items without their own\n" + (auction ? "starting bid." : "price.") + " Saved items keep theirs."));
        }
        if (auction) {
            entries.add(Entry.number(22, Material.GOLD_NUGGET, "Default minimum raise (%)", RARITY, "default-prices.auction-raise-percent", 1, 1, 100,
                    "Minimum raise as a percentage of the\nstarting bid, when an item has no own raise."));
        }
        String title = auction ? "<dark_purple>✦ Auction Settings" : "<dark_purple>✦ Default prices";
        Supplier<Menu> back = auction ? () -> hub(plugin, viewer, catId) : () -> shopSettings(plugin, viewer);
        return new SettingsMenu(plugin, viewer, 5, title, entries, back, menu -> {
            if (auction) {
                menu.button(29, Menu.icon(Material.CLOCK, "<gold>Scheduling and timing", "<gray>Automatic auctions, players needed,", "<gray>join window, bidding time.", "",
                        "<yellow>Click to open"), guard(plugin, viewer, catId, e -> EventMenus.scheduling(plugin, viewer).open(viewer)));
                menu.button(33, Menu.icon(Material.RABBIT_FOOT, "<gold>Selection Chances", "", "<yellow>Click to open"),
                        guard(plugin, viewer, catId, e -> selection(plugin, viewer).open(viewer)));
            }
        });
    }

    /** SECRET EXCHANGE → Selection Chances: the mode and the rarity weights, with the effective chances. */
    public static Menu selection(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = new ArrayList<>();
        entries.add(Entry.choice(4, Material.RABBIT_FOOT, "Selection mode", AUCTION, "selection.mode", List.of("SEQUENTIAL", "WEIGHTED_RANDOM"),
                "SEQUENTIAL: the first enabled items in\nthe catalogue order (as before).\nWEIGHTED_RANDOM: a rarity is drawn by\nweight, then an item of that rarity."));
        for (Rarity r : Rarity.values()) {
            entries.add(Entry.number(RARITY_SLOTS[r.ordinal()], icon(r), r.display() + " weight", AUCTION, "selection.rarity-weights."
                    + r.name().toLowerCase(Locale.ROOT), 1, 0, 1000, "Only used in WEIGHTED_RANDOM.\nDefault " + AuctionSelector.DEFAULT_WEIGHTS.get(r) + "."));
        }
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>✦ Selection Chances", entries, () -> hub(plugin, viewer, "auction"), menu -> {
            List<AuctionStore.Item> all = plugin.auction().items().cached();
            Map<Rarity, Integer> weights = AuctionSelector.weights(plugin.configs().auction());
            Map<Rarity, Double> chances = AuctionSelector.rarityChances(all, weights);
            List<String> lore = new ArrayList<>();
            lore.add("<gray>Chance that a lot is of each rarity now:");
            for (Rarity r : Rarity.values()) {
                long n = all.stream().filter(i -> i.enabled() && i.rarity() == r).count();
                lore.add("  " + named(r) + "<gray>: <white>" + pct(chances.get(r)) + " <dark_gray>(weight " + weights.get(r) + ", " + n + " items)");
            }
            lore.add("");
            lore.addAll(wrap("<gray>", "A rarity without enabled items gets 0%; its weight is shared among the others. The same item is never"
                    + " chosen twice in one auction, and the previous auction's items are left out when others are available."
                    + " One-off items that were sold are disabled.", 42));
            menu.button(31, Menu.icon(Material.BOOK, "<aqua>Effective chances", lore), null);
            menu.button(13, Menu.icon(Material.PAPER, "<gold>Mode now: <white>" + AuctionSelector.mode(plugin.configs().auction()).name()), null);
        });
    }
}
