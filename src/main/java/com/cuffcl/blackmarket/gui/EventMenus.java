package com.cuffcl.blackmarket.gui;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.auction.AuctionService;
import com.cuffcl.blackmarket.auction.AuctionStore;
import com.cuffcl.blackmarket.catalog.ItemFacts;
import com.cuffcl.blackmarket.cinematic.ArrivalCinematic;
import com.cuffcl.blackmarket.gui.SettingsMenu.Entry;
import com.cuffcl.blackmarket.reward.FinderStore;
import com.cuffcl.blackmarket.reward.FirstFinderService;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.shop.ShopService;
import com.cuffcl.blackmarket.tier.MarketTier;
import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

/**
 * The 1.0.3 admin sections: Special Markets (tiers and their chances), First Finder Rewards, Auctions
 * (arena setup, items, scheduling, cinematic editor, NPCs and skins), Mythic Arrival and
 * Performance and Effects. Every change is saved to its file at once; destructive actions ask first.
 */
public final class EventMenus {
    private static final String EVENTS = "events.yml";
    private static final String AUCTION = "auction.yml";
    private static final List<String> RARITIES = List.of("COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY", "MYTHIC");

    private EventMenus() {
    }

    private static void say(BlackMarketPlugin plugin, Player viewer, String template, Object... kv) {
        viewer.sendMessage(plugin.messages().format("<prefix>" + template, kv));
    }

    private static void report(BlackMarketPlugin plugin, Player viewer, String error) {
        if (error != null) {
            say(plugin, viewer, "<red><e>", "e", error);
        }
    }

    // ---------------------------------------------------------------- special markets (tiers)

    public static Menu specialMarkets(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>Special Markets", List.of(), () -> raritiesSpawns(plugin, viewer), menu -> {
            List<MarketTier> tiers = plugin.tiers().all();
            int slot = 10;
            for (MarketTier t : tiers) {
                if (slot > 34) {
                    break;
                }
                double pct = plugin.tiers().probability(t) * 100;
                boolean offered = plugin.shop().canOffer(t);
                List<String> lore = new ArrayList<>();
                lore.add("<gray>Chance: <white>" + String.format(Locale.ROOT, "%.2f", pct) + "% <dark_gray>(weight " + t.weight() + ")");
                lore.add("<gray>Promise: <white>" + (t.guaranteed() == null ? "none" : "at least one " + t.guaranteed().display() + " item"));
                lore.add("<gray>Sells items from: <white>" + t.minRarity().display() + (t.rotation().isEmpty() ? "" : ", rotation " + t.rotation()));
                lore.add(offered ? "<green>Can be offered now" : "<red>No eligible item in stock: becomes '" + t.fallback() + "'");
                if (t.arrivalCinematic()) {
                    lore.add("<light_purple>Arrival cinematic");
                }
                lore.add("<gray>Opened since start: <white>" + plugin.market().tierCounts().getOrDefault(t.id(), 0L));
                lore.add("");
                lore.add("<yellow>Click to edit");
                menu.button(slot, Menu.icon(t.enabled() ? tierIcon(t) : Material.GRAY_DYE, t.coloredName(), lore),
                        e -> tier(plugin, viewer, t.id()).open(viewer));
                slot++;
                if (slot % 9 == 8) {
                    slot += 2;
                }
            }
            menu.button(48, Menu.icon(Material.LIME_DYE, "<green>Create a tier", "<gray>Type a name (letters, digits, - and _).",
                    "<gray>It starts as a copy of the base tier with weight 0."), e -> {
                viewer.closeInventory();
                plugin.prompts().ask(viewer, "Name of the new tier", text -> {
                    String id = text.trim().toLowerCase(Locale.ROOT);
                    if (!id.matches("[a-z0-9_-]{1,32}") || plugin.tiers().get(id) != null) {
                        say(plugin, viewer, "<red>That name is not allowed or already used.");
                    } else {
                        Map<String, Object> t = new LinkedHashMap<>();
                        t.put("enabled", true);
                        t.put("display-name", text.trim());
                        t.put("color", "#8a2be2");
                        t.put("weight", 0);
                        t.put("guaranteed-rarity", "NONE");
                        t.put("announcement", "spawned");
                        t.put("fallback", plugin.tiers().base().id());
                        report(plugin, viewer, plugin.setConfig(EVENTS, "tiers." + id, t));
                        tier(plugin, viewer, id).open(viewer);
                    }
                });
            });
            menu.button(50, Menu.icon(Material.BOOK, "<aqua>How tiers work", "<gray>One weighted draw per market: a tier's chance",
                    "<gray>is its weight divided by all enabled weights.", "<gray>A tier that promises an item is only used when",
                    "<gray>that item is in stock; otherwise its fallback.", "<gray>Test a tier: click it, then 'Preview stock'."), null);
        });
    }

    private static Material tierIcon(MarketTier t) {
        return switch (t.required() == null ? ShopItem.Rarity.COMMON : t.required()) {
            case RARE, EPIC -> Material.DIAMOND;
            case LEGENDARY -> Material.GOLD_BLOCK;
            case MYTHIC -> Material.NETHER_STAR;
            default -> Material.EMERALD;
        };
    }

    public static Menu tier(BlackMarketPlugin plugin, Player viewer, String id) {
        String b = "tiers." + id + ".";
        List<String> rarities = new ArrayList<>(RARITIES);
        List<String> guarantee = new ArrayList<>(List.of("NONE"));
        guarantee.addAll(RARITIES);
        List<Entry> entries = List.of(
                Entry.bool(10, Material.LEVER, "Enabled", EVENTS, b + "enabled", "Disabled tiers are never drawn."),
                Entry.decimal(11, Material.RABBIT_FOOT, "Weight (chance)", EVENTS, b + "weight", 1, 0, 1_000_000,
                        "Chance = weight / sum of enabled weights.\n75, 19, 5, 1 = 75%, 19%, 5%, 1%."),
                Entry.decimal(12, Material.CLOCK, "Duration (minutes)", EVENTS, b + "duration-minutes", 5, 0, 720, "0 = the normal duration."),
                Entry.text(13, Material.NAME_TAG, "Display name", EVENTS, b + "display-name", "Shown in announcements and on the map."),
                Entry.color(14, Material.CYAN_DYE, "Colour", EVENTS, b + "color", "The tier's colour theme."),
                Entry.choice(15, Material.IRON_INGOT, "Lowest item rarity", EVENTS, b + "min-item-rarity", rarities,
                        "Items below this rarity are not sold."),
                Entry.choice(16, Material.DIAMOND, "Promised item", EVENTS, b + "guaranteed-rarity", guarantee,
                        "At least one item of this rarity or higher.\nThe tier is only used when one exists."),
                Entry.text(19, Material.CHEST, "Shop rotation", EVENTS, b + "rotation", "A rotation of shop.yml, or empty for\nthe normal cycle."),
                Entry.text(20, Material.PLAYER_HEAD, "Merchant name", EVENTS, b + "merchant-name", "Empty = the normal merchant name."),
                Entry.text(21, Material.LEATHER_CHESTPLATE, "Merchant skin", EVENTS, b + "merchant-skin",
                        "A player name, skin URL or FancyNpcs skin file.\nEmpty = the normal skin."),
                Entry.text(22, Material.BELL, "Announcement", EVENTS, b + "announcement", "A message key under announcements:\nin messages.yml."),
                Entry.text(23, Material.NOTE_BLOCK, "Sound", EVENTS, b + "sound", "A sound key, played once for every player\nat their own position. Empty = none."),
                Entry.bool(24, Material.BLAZE_POWDER, "Spawn effects", EVENTS, b + "effects", "A short burst of particles when the\nmerchant appears."),
                Entry.bool(25, Material.END_CRYSTAL, "Arrival cinematic", EVENTS, b + "arrival-cinematic",
                        "Only for very rare tiers (see Mythic Arrival)."),
                Entry.color(28, Material.FILLED_MAP, "Map colour", EVENTS, b + "map-color", "Search circle colour; empty = map.yml."),
                Entry.text(29, Material.LADDER, "Fallback tier", EVENTS, b + "fallback", "Used when this tier cannot keep its promise."));
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>Tier: " + id, entries, () -> specialMarkets(plugin, viewer), menu -> {
            MarketTier t = plugin.tiers().get(id);
            menu.button(4, Menu.icon(Material.PAPER, t == null ? id : t.coloredName(), "<gray>Chance now: <white>"
                    + String.format(Locale.ROOT, "%.2f", t == null ? 0 : plugin.tiers().probability(t) * 100) + "%"), null);
            menu.button(37, Menu.icon(Material.SPYGLASS, "<green>Preview stock (only you)", "<gray>Shows what a market of this tier would",
                    "<gray>sell now, and plays its sound for you.", "<gray>Nothing is opened, nothing is announced."), e -> {
                viewer.closeInventory();
                previewStock(plugin, viewer, id);
            });
            menu.button(43, Menu.icon(Material.TNT, "<red>Delete this tier"), e -> {
                if (id.equals(plugin.tiers().base().id())) {
                    say(plugin, viewer, "<red>The base tier cannot be deleted.");
                    return;
                }
                AdminMenus.confirm(plugin, viewer, "Delete tier '" + id + "'?", () -> report(plugin, viewer, plugin.setConfig(EVENTS, "tiers." + id,
                        null)), specialMarkets(plugin, viewer)).open(viewer);
            });
        });
    }

    /** What a market of a tier would sell now, only for the viewer: nothing is opened or announced. */
    public static void previewStock(BlackMarketPlugin plugin, Player viewer, String id) {
        MarketTier tier = plugin.tiers().get(id);
        if (tier == null) {
            say(plugin, viewer, "<red>Unknown tier '<t>'.", "t", id);
            return;
        }
        if (!plugin.shop().canOffer(tier)) {
            say(plugin, viewer, "<red>This tier cannot be offered now: no <r> item in its rotation. It would become '<f>'.", "r",
                    tier.required() == null ? "-" : tier.required().display(), "f", plugin.tiers().resolve(tier, t -> plugin.shop().canOffer(t)).tier().id());
            return;
        }
        ShopService.Selection sel = plugin.shop().select(new Random(), tier);
        say(plugin, viewer, "<gray>A <t> <gray>would sell <white><n></white> items (rotation <r>):", "t", Text.mm(tier.coloredName()),
                "n", sel.items().size(), "r", sel.rotationName());
        for (ShopItem item : sel.items()) {
            ItemStack stack = plugin.shop().stack(item);
            viewer.sendMessage(Text.mm("<gray>- <i> <dark_gray>(" + item.rarity().display() + ", " + item.price() + ")", "i",
                    stack == null ? Text.mm("#" + item.id()) : stack.effectiveName()));
        }
        var sound = ArrivalCinematic.sound(tier.sound());
        if (sound != null) {
            viewer.playSound(sound, Sound.Emitter.self());
        }
        viewer.sendMessage(plugin.messages().get("announcements." + tier.announcement(), "radius", "1,000", "time", "30m", "tier",
                Text.mm(tier.coloredName())));
    }

    // ---------------------------------------------------------------- market rarities and spawns (1.0.11)

    /**
     * BLACK MARKET -> RARITY AND SPAWNS: per market tier the configured and the effective chance (after the fallback
     * for tiers that cannot keep their promise now), the eligible items, the lowest rarity, the promise, whether it
     * is available, and the arrival cinematic. Market tiers are not item rarities: a Legendary market is a market
     * event; the items it sells each have their own rarity.
     */
    public static Menu raritiesSpawns(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>✦ Market Rarities & Spawns", List.of(), () -> AdminMenus.main(plugin, viewer), menu -> {
            List<MarketTier> tiers = plugin.tiers().all();
            Map<String, Double> effective = plugin.tiers().effective(t -> plugin.shop().canOffer(t));
            List<ShopItem> catalogue = plugin.shop().catalogue();
            int[] slots = {19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34};
            int i = 0;
            for (MarketTier t : tiers) {
                if (i >= slots.length) {
                    break;
                }
                double configured = plugin.tiers().probability(t);
                double real = effective.getOrDefault(t.id(), 0.0);
                boolean offered = plugin.shop().canOffer(t);
                long eligible = catalogue.stream().filter(s -> s.enabled() && s.rarity().ordinal() >= t.minRarity().ordinal()).count();
                List<String> lore = new ArrayList<>();
                lore.add("<gray>Configured chance: <white>" + pct(configured) + " <dark_gray>(weight " + trim(t.weight()) + ")");
                lore.add("<gray>Effective chance now: " + (Math.abs(real - configured) > 1e-9 ? "<yellow>" : "<white>") + pct(real));
                lore.add("<gray>Eligible items: <white>" + eligible + " <dark_gray>(" + t.minRarity().display() + " or rarer)");
                lore.add("<gray>Lowest item rarity: " + t.minRarity().color() + t.minRarity().display());
                lore.add("<gray>Promise: " + (t.required() == null ? "<white>none" : t.required().color() + "at least one " + t.required().display() + " item"));
                if (!t.enabled()) {
                    lore.add("<red>Disabled: never drawn");
                } else if (offered) {
                    lore.add("<green>Available now");
                } else {
                    lore.add("<red>Not available: no " + (t.required() == null ? "" : t.required().display() + " ") + "item in stock.");
                    lore.add("<red>A draw becomes '" + plugin.tiers().resolve(t, x -> plugin.shop().canOffer(x)).tier().id() + "' (never a false promise).");
                }
                lore.add("<gray>Arrival cinematic: " + (t.arrivalCinematic() ? "<light_purple>yes" : "<white>no"));
                lore.add("");
                lore.add("<yellow>Left-click <gray>weight +1   <yellow>Right-click <gray>weight -1");
                lore.add("<yellow>Shift-left <gray>type a weight   <yellow>Shift-right <gray>all settings");
                menu.button(slots[i++], Menu.icon(t.enabled() ? tierIcon(t) : Material.GRAY_DYE, t.coloredName(), lore), ev -> {
                    if (!AdminMenus.allowed(viewer, "events")) {
                        viewer.closeInventory();
                        return;
                    }
                    switch (ev.getClick()) {
                        case SHIFT_RIGHT -> tier(plugin, viewer, t.id()).open(viewer);
                        case SHIFT_LEFT -> {
                            viewer.closeInventory();
                            plugin.prompts().ask(viewer, "Weight of " + t.id() + " (0 or more)", text -> {
                                try {
                                    double v = Double.parseDouble(text.trim().replace(',', '.'));
                                    if (v < 0 || v > 1_000_000 || !Double.isFinite(v)) {
                                        throw new NumberFormatException();
                                    }
                                    report(plugin, viewer, plugin.setConfig(EVENTS, "tiers." + t.id() + ".weight", v == Math.rint(v) ? (Object) (long) v : (Object) v));
                                } catch (NumberFormatException ex) {
                                    say(plugin, viewer, "<red>Type a number of 0 or more.");
                                }
                                raritiesSpawns(plugin, viewer).open(viewer);
                            });
                        }
                        case LEFT, RIGHT -> {
                            double v = Math.max(0, t.weight() + (ev.getClick() == ClickType.LEFT ? 1 : -1));
                            report(plugin, viewer, plugin.setConfig(EVENTS, "tiers." + t.id() + ".weight", v == Math.rint(v) ? (Object) (long) v : (Object) v));
                            menu.refresh();
                        }
                        default -> { }
                    }
                });
            }
            List<String> help = new ArrayList<>(List.of("<gray>Every market draws ONE tier by weight:",
                    "<gray>configured chance = weight / all enabled", "<gray>weights (75, 19, 5, 1 = 75%, 19%, 5%, 1%).", "",
                    "<gray>A tier that promises an item (for example", "<gray>a Mythic one) is only used when such an",
                    "<gray>item is in stock; otherwise its chance goes", "<gray>to its fallback. That is the effective", "<gray>chance.",
                    "", "<gray>Name, colours, announcement and the map", "<gray>circle always follow the tier the market", "<gray>really is."));
            menu.button(4, Menu.icon(Material.BOOK, "<aqua>Market tiers vs item rarities", help), null);
            menu.button(48, Menu.icon(Material.AMETHYST_CLUSTER, "<light_purple>Item rarities", "<gray>The Black Market items by rarity.", "",
                    "<yellow>Click to open"), ev -> {
                        if (AdminMenus.allowed(viewer, "shop")) {
                            ItemWizard.saved(plugin, viewer, "shop").open(viewer);
                        } else {
                            say(plugin, viewer, "<red>You need blackmarket.admin.shop.");
                        }
                    });
            menu.button(50, Menu.icon(Material.NETHER_STAR, "<gold>All tier settings", "<gray>Names, colours, rotations, merchant,", "<gray>announcements, new tiers.", "",
                    "<yellow>Click to open"), ev -> specialMarkets(plugin, viewer).open(viewer));
        });
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, "%.2f%%", v * 100);
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? Long.toString((long) v) : Double.toString(v);
    }

    // ---------------------------------------------------------------- first finder rewards

    public static Menu firstFinder(BlackMarketPlugin plugin, Player viewer) {
        String f = "first-finder.";
        List<Entry> entries = new ArrayList<>(List.of(
                Entry.bool(10, Material.LEVER, "Enabled", EVENTS, f + "enabled", "The first player to reach a market\ngets a reward, once."),
                Entry.number(11, Material.GOLD_INGOT, "Dirty Money", EVENTS, f + "money", 5, 0, 1_000_000_000, "Default reward."),
                Entry.bool(12, Material.BELL, "Announce publicly", EVENTS, f + "announce", "Tell everyone who found it first\n(never where)."),
                Entry.number(13, Material.CLOCK, "Daily limit per player", EVENTS, f + "daily-limit", 1, 0, 100, "0 = no limit."),
                Entry.decimal(14, Material.COMPASS, "Cooldown (minutes)", EVENTS, f + "cooldown-minutes", 30, 0, 100_000,
                        "Time between two rewards of one player."),
                Entry.bool(15, Material.COMMAND_BLOCK, "Staff-placed markets pay", EVENTS, f + "staff-placed-markets",
                        "Markets opened with 'spawn here' pay\na reward too (staff know the spot).")));
        int slot = 19;
        for (MarketTier t : plugin.tiers().all()) {
            if (slot > 25) {
                break;
            }
            entries.add(Entry.number(slot++, Material.GOLD_NUGGET, "Money: " + t.displayName(), EVENTS, f + "tiers." + t.id() + ".money", 5, 0,
                    1_000_000_000, "Reward for a " + t.displayName() + ".\nEmpty uses the default."));
        }
        SettingsMenu menu = new SettingsMenu(plugin, viewer, 6, "<dark_purple>First Finder Rewards", entries, () -> AdminMenus.rewards(plugin, viewer),
                m -> {
                    m.button(4, Menu.icon(Material.WRITABLE_BOOK, "<gold>Reward items", "<gray>Click an item in YOUR inventory below",
                            "<gray>to add an exact copy (all its data).", "<gray>Added for every tier; click an item here to remove it."), null);
                    plugin.firstFinder().items().thenAccept(items -> {
                        int s = 28;
                        for (FinderStore.Item item : items) {
                            if (s > 43) {
                                break;
                            }
                            ItemStack stack;
                            try {
                                stack = plugin.shop().decode(item.data());
                            } catch (RuntimeException ex) {
                                stack = new ItemStack(Material.BARRIER);
                            }
                            m.button(s++, Menu.withExtraLore(stack, List.of(Text.item("<gray>Tier: <white>" + item.tier()),
                                    Text.item("<red>Click to remove"))), e -> AdminMenus.confirm(plugin, viewer, "Remove this reward item?",
                                    () -> plugin.firstFinder().removeItem(item.id()), firstFinder(plugin, viewer)).open(viewer));
                        }
                    });
                    m.button(46, Menu.icon(Material.COMMAND_BLOCK, "<aqua>Reward commands", commandLore(plugin)), e -> {
                        viewer.closeInventory();
                        plugin.prompts().ask(viewer, "Console command (<player>, <uuid>, <tier>), or 'clear'", text -> {
                            List<String> list = new ArrayList<>(plugin.configs().events().getStringList("first-finder.commands"));
                            if (text.trim().equalsIgnoreCase("clear")) {
                                list.clear();
                            } else {
                                list.add(text.trim());
                            }
                            report(plugin, viewer, plugin.setConfig(EVENTS, "first-finder.commands", list));
                            firstFinder(plugin, viewer).open(viewer);
                        });
                    });
                });
        menu.onBottomClick(e -> {
            ItemStack clicked = e.getCurrentItem();
            if (clicked == null || clicked.getType().isAir()) {
                return;
            }
            plugin.firstFinder().addItem(clicked, "*").whenComplete((saved, error) -> {
                if (error != null) {
                    say(plugin, viewer, "<red>Not saved: <gray><e>", "e", String.valueOf(error.getMessage()));
                } else {
                    say(plugin, viewer, "<green>Reward item added (an exact copy; yours stays with you).");
                    firstFinder(plugin, viewer).open(viewer);
                }
            });
        });
        return menu;
    }

    private static List<String> commandLore(BlackMarketPlugin plugin) {
        List<String> lore = new ArrayList<>();
        List<String> commands = plugin.configs().events().getStringList("first-finder.commands");
        if (commands.isEmpty()) {
            lore.add("<gray>None.");
        }
        for (String c : commands) {
            lore.add("<white>/" + c.replace("<", "\\<"));
        }
        lore.add("");
        lore.add("<yellow>Click to add one (or type 'clear')");
        return lore;
    }

    // ---------------------------------------------------------------- auctions

    public static Menu auctions(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>✦ <gold>SECRET EXCHANGE", List.of(), () -> AdminMenus.main(plugin, viewer), menu -> {
            AuctionService a = plugin.auction();
            List<String> status = new ArrayList<>();
            for (String line : a.diagnostics()) {
                status.add("<gray>" + line.replace("<", "(").replace(">", ")"));
            }
            menu.button(4, Menu.icon(Material.ENDER_CHEST, "<gold>Auction status", status), null);
            menu.button(19, Menu.icon(Material.STRUCTURE_BLOCK, "<gold>Arena setup", "<gray>Positions, validation, test, enable."),
                    e -> arena(plugin, viewer).open(viewer));
            menu.button(20, Menu.icon(Material.CHEST, "<gold>Auction Items", "<gray>Add, manage and sort the lots by rarity;",
                    "<gray>selection chances; starting bids.", "", "<yellow>Click to open"), e -> ItemWizard.hub(plugin, viewer, "auction").open(viewer));
            menu.button(21, Menu.icon(Material.CLOCK, "<gold>Scheduling and timing", "<gray>Automatic auctions, join window, bidding.",
                    "<gray>Now: <white>" + a.schedulerLine().replace("<", "("), "", "<yellow>Click to open"), e -> scheduling(plugin, viewer).open(viewer));
            menu.button(22, Menu.icon(Material.RABBIT_FOOT, "<gold>Selection Chances", "<gray>In order, or a weighted random draw.", "",
                    "<yellow>Click to open"), e -> ItemWizard.selection(plugin, viewer).open(viewer));
            menu.button(23, Menu.icon(Material.REDSTONE, "<gray>Cinematic and NPCs", "<gray>Moved to Advanced Settings: the timeline",
                    "<gray>editor, camera positions, NPC skins.", "", "<yellow>Click to open"), e -> AdminMenus.advanced(plugin, viewer).open(viewer));
            menu.button(24, Menu.icon(Material.BOOK, "<gold>History", "<gray>The last lots in chat."), e -> {
                viewer.closeInventory();
                viewer.performCommand("blackmarket admin auction history 10");
            });
            if (a.running()) {
                menu.button(31, Menu.icon(Material.RED_CONCRETE, "<red>Cancel the running auction", "<gray>Every held bid is refunded."),
                        e -> AdminMenus.confirm(plugin, viewer, "Cancel the auction and refund all bids?", () -> a.cancel("ADMIN"),
                                auctions(plugin, viewer)).open(viewer));
            } else {
                String why = a.unusable();
                menu.button(31, Menu.icon(why == null ? Material.LIME_CONCRETE : Material.GRAY_CONCRETE, "<green>Start an auction now",
                        why == null ? "<gray>Announced to everyone; players opt in." : "<red>" + why.replace("<", "(")), e -> {
                    viewer.closeInventory();
                    a.begin(viewer, null).thenAccept(error -> say(plugin, viewer, error == null ? "<green>The auction is open for joining."
                            : "<red>No auction: <gray><r>", "r", error == null ? "" : error));
                });
            }
        });
    }

    public static Menu arena(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>Auction Arena Setup", List.of(
                Entry.number(40, Material.TARGET, "Protected radius", AUCTION, "arena.radius", 4, 8, 512,
                        "No damage, PvP or block changes inside."),
                Entry.bool(41, Material.SHIELD, "Protect the room", AUCTION, "arena.protect", "Damage, PvP, hunger, drops and block\nchanges are blocked inside."),
                Entry.bool(42, Material.LEVER, "Public auctions", AUCTION, "enabled", "Off = no auctions at all.")),
                () -> auctions(plugin, viewer), menu -> {
                    var arena = plugin.auction().arena();
                    String[][] buttons = {
                        {"10", "GRASS_BLOCK", "Auction world = this world", "world"},
                        {"11", "BEACON", "Room centre = here", "centre"},
                        {"12", "OAK_STAIRS", "Add an audience spot here", "audience add"},
                        {"13", "GOLD_BLOCK", "Auctioneer = here (and facing)", "auctioneer"},
                        {"14", "OBSERVER", "Add a photographer here", "photographer add"},
                        {"15", "ITEM_FRAME", "Item display stand = here", "display"},
                        {"16", "ENDER_EYE", "Add a camera position here", "camera add"},
                        {"19", "OAK_DOOR", "Entrance = here", "entrance"},
                        {"20", "IRON_DOOR", "Exit = here", "exit"},
                        {"21", "GLASS", "Spectator area = here", "spectator"},
                        {"22", "RED_BED", "Safe return = here (outside the arena world)", "safereturn"},
                        {"23", "IRON_CHESTPLATE", "Add a guard here", "extra guard"},
                        {"24", "GOLDEN_HELMET", "Add a guest here", "extra guest"},
                        {"25", "BOOK", "Add an assistant here", "extra assistant"}};
                    for (String[] b : buttons) {
                        menu.button(Integer.parseInt(b[0]), Menu.icon(Material.valueOf(b[1]), "<green>" + b[2],
                                "<gray>Uses your position and facing.", "<dark_gray>/blackmarket setup " + b[3]), e -> {
                            viewer.performCommand("blackmarket setup " + b[3]);
                            arena(plugin, viewer).open(viewer);
                        });
                    }
                    List<String> problems = new ArrayList<>();
                    for (String p : plugin.auction().arenaProblems()) {
                        problems.add("<red>- <gray>" + p.replace("<", "("));
                    }
                    if (problems.isEmpty()) {
                        problems.add("<green>Everything is set.");
                    }
                    problems.add("<gray>Audience " + arena.audience().size() + ", photographers " + arena.photographers().size() + ", cameras "
                            + arena.cameras().size() + ", extras " + arena.extras().size());
                    menu.button(4, Menu.icon(arena.enabled() ? Material.LIME_DYE : Material.GRAY_DYE, arena.enabled() ? "<green>Arena enabled"
                            : "<red>Arena disabled", problems), null);
                    menu.button(28, Menu.icon(Material.WRITABLE_BOOK, "<aqua>Validate", "<gray>Checks every position and that people",
                            "<gray>can stand on the audience spots."), e -> {
                        viewer.closeInventory();
                        viewer.performCommand("blackmarket setup validate");
                    });
                    menu.button(29, Menu.icon(Material.GLOWSTONE_DUST, "<aqua>Preview positions", "<gray>Particles at every position, for you."),
                            e -> {
                                viewer.closeInventory();
                                viewer.performCommand("blackmarket setup preview");
                            });
                    menu.button(30, Menu.icon(Material.SPYGLASS, "<aqua>Test the cinematic", "<gray>For you only, with the item in your hand.",
                            "<gray>No announcement, no bids."), e -> {
                        viewer.closeInventory();
                        viewer.performCommand("blackmarket setup test");
                    });
                    menu.button(32, Menu.icon(Material.LIME_CONCRETE, "<green>Enable the arena"), e -> {
                        viewer.performCommand("blackmarket setup enable");
                        arena(plugin, viewer).open(viewer);
                    });
                    menu.button(33, Menu.icon(Material.RED_CONCRETE, "<red>Disable the arena"), e -> {
                        viewer.performCommand("blackmarket setup disable");
                        arena(plugin, viewer).open(viewer);
                    });
                    menu.button(34, Menu.icon(Material.TNT, "<red>Clear lists", "<gray>Audience, photographers, cameras, extras."),
                            e -> AdminMenus.confirm(plugin, viewer, "Clear all audience spots, photographers, cameras and extras?", () -> {
                                for (String path : List.of("arena.audience", "arena.photographers", "arena.cameras", "arena.extras")) {
                                    plugin.setConfig(AUCTION, path, List.of());
                                }
                                plugin.auction().configure();
                            }, arena(plugin, viewer)).open(viewer));
                });
    }

    public static Menu auctionItems(BlackMarketPlugin plugin, Player viewer) {
        SettingsMenu menu = new SettingsMenu(plugin, viewer, 6, "<dark_purple>✦ Manage Auction Items", List.of(), () -> ItemWizard.hub(plugin, viewer, "auction"), m -> {
            m.button(4, Menu.icon(Material.WRITABLE_BOOK, "<gold>Add one item", "<gray>Click an item in YOUR inventory below.",
                    "<gray>An exact copy is stored (all its data);", "<gray>your item stays with you.", "",
                    "<gray>For many items at once (sorted by rarity", "<gray>for you), use <white>Add Items</white> in Auction Items."), null);
            plugin.auction().items().refresh().thenAccept(items -> {
                int s = 9;
                for (AuctionStore.Item item : items) {
                    if (s > 44) {
                        break;
                    }
                    ItemStack stack;
                    try {
                        stack = plugin.shop().decode(item.data());
                    } catch (RuntimeException ex) {
                        stack = new ItemStack(Material.BARRIER);
                    }
                    List<Component> lore = List.of(
                            Text.item("<gray>#" + item.id() + " " + item.rarity().color() + item.rarity().display()
                                    + (item.enabled() ? " <green>enabled" : " <red>disabled") + (item.repeatable() ? " <aqua>repeatable" : "")),
                            Text.item("<gray>Start: <gold>" + Text.number(item.startPrice()) + "<gray>, raise: <gold>" + Text.number(item.increment())),
                            Text.item("<gray>Sold: <white>" + item.soldCount() + "x<gray>, weight <white>" + item.weight()),
                            Text.item("<yellow>Left: edit  <yellow>Right: enable/disable  <red>Shift-right: delete"));
                    m.button(s++, Menu.withExtraLore(stack, lore), e -> {
                        if (e.getClick().isShiftClick() && e.getClick().isRightClick()) {
                            AdminMenus.confirm(plugin, viewer, "Delete auction item #" + item.id() + "?", () -> plugin.auction().items().delete(item.id())
                                    .thenAccept(ok -> say(plugin, viewer, ok ? "<green>Deleted." : "<red>It is in a running auction.")),
                                    auctionItems(plugin, viewer)).open(viewer);
                        } else if (e.getClick().isRightClick()) {
                            plugin.auction().items().update(item.withEnabled(!item.enabled()))
                                    .thenRun(() -> auctionItems(plugin, viewer).open(viewer));
                        } else {
                            viewer.closeInventory();
                            plugin.prompts().ask(viewer, "start price, minimum raise, rarity, repeatable (e.g. 500 50 LEGENDARY no)", text -> {
                                String[] p = text.trim().split("\\s+");
                                try {
                                    long start = Long.parseLong(p[0]);
                                    long raise = Long.parseLong(p[1]);
                                    ShopItem.Rarity r = p.length > 2 ? ShopItem.Rarity.valueOf(p[2].toUpperCase(Locale.ROOT)) : item.rarity();
                                    boolean rep = p.length > 3 ? p[3].toLowerCase(Locale.ROOT).startsWith("y") : item.repeatable();
                                    if (start < 1 || raise < 1 || start > ShopItem.MAX_PRICE || raise > ShopItem.MAX_PRICE) {
                                        throw new IllegalArgumentException();
                                    }
                                    plugin.auction().items().update(new AuctionStore.Item(item.id(), item.data(), r, start, raise, item.enabled(), rep,
                                            item.position(), item.soldCount(), item.weight())).thenRun(() -> auctionItems(plugin, viewer).open(viewer));
                                } catch (RuntimeException ex) {
                                    say(plugin, viewer, "<red>Type: start raise [rarity] [yes|no], for example 500 50 LEGENDARY no");
                                }
                            });
                        }
                    });
                }
            });
        });
        menu.onBottomClick(e -> {
            ItemStack clicked = e.getCurrentItem();
            if (clicked == null || clicked.getType().isAir()) {
                return;
            }
            ItemStack copy = clicked.clone();
            viewer.closeInventory();
            plugin.prompts().ask(viewer, "start price and minimum raise (e.g. 500 50)", text -> {
                String[] p = text.trim().split("\\s+");
                try {
                    long start = Long.parseLong(p[0]);
                    long raise = Long.parseLong(p[1]);
                    if (start < 1 || raise < 1 || start > ShopItem.MAX_PRICE || raise > ShopItem.MAX_PRICE) {
                        throw new IllegalArgumentException();
                    }
                    ShopItem.Rarity suggested;
                    try {
                        suggested = plugin.items().classifier().classify(ItemFacts.of(copy, plugin.items().one(copy)), null).rarity();
                    } catch (RuntimeException | LinkageError ex) {
                        suggested = ShopItem.Rarity.RARE;
                    }
                    plugin.auction().items().add(copy, suggested, start, raise).thenAccept(item -> {
                        say(plugin, viewer, "<green>Auction item #<id> added.", "id", item.id());
                        auctionItems(plugin, viewer).open(viewer);
                    });
                } catch (RuntimeException ex) {
                    say(plugin, viewer, "<red>Type two whole numbers, for example 500 50.");
                }
            });
        });
        return menu;
    }

    public static Menu scheduling(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>Auction Scheduling", List.of(
                Entry.bool(10, Material.LEVER, "Automatic auctions", AUCTION, "schedule.auto", "Auctions start by themselves."),
                Entry.decimal(11, Material.CLOCK, "Shortest wait (minutes)", AUCTION, "schedule.interval-min-minutes", 30, 5, 100_000, ""),
                Entry.decimal(12, Material.CLOCK, "Longest wait (minutes)", AUCTION, "schedule.interval-max-minutes", 30, 5, 100_000, ""),
                Entry.number(13, Material.PLAYER_HEAD, "Players needed", AUCTION, "schedule.min-players", 1, 0, 500, ""),
                Entry.number(14, Material.OAK_DOOR, "Join window (seconds)", AUCTION, "join.window-seconds", 10, 10, 900,
                        "Time between the announcement and the start."),
                Entry.number(15, Material.PLAYER_HEAD, "Most participants", AUCTION, "join.max-participants", 5, 1, 500, ""),
                Entry.number(16, Material.CHEST, "Lots per auction", AUCTION, "timing.lots-per-auction", 1, 1, 10, ""),
                Entry.number(19, Material.GOLD_INGOT, "Bidding time (seconds)", AUCTION, "timing.bidding-seconds", 10, 10, 1800, ""),
                Entry.number(20, Material.FIREWORK_ROCKET, "Winner announcement (seconds)", AUCTION, "timing.winner-seconds", 1, 1, 60, ""),
                Entry.number(21, Material.CLOCK, "Pause between lots (seconds)", AUCTION, "timing.cooldown-seconds", 5, 0, 600, ""),
                Entry.bool(23, Material.SHIELD, "Anti-sniping", AUCTION, "anti-sniping.enabled", "A late bid extends the bidding."),
                Entry.number(24, Material.CLOCK, "Late window (seconds)", AUCTION, "anti-sniping.window-seconds", 1, 1, 120, ""),
                Entry.number(25, Material.CLOCK, "Extend to (seconds)", AUCTION, "anti-sniping.extend-seconds", 1, 1, 120, ""),
                Entry.number(28, Material.BARRIER, "Most extensions", AUCTION, "anti-sniping.max-extensions", 1, 0, 100, ""),
                Entry.bool(29, Material.NAME_TAG, "Show highest bidder", AUCTION, "bidding.show-highest-bidder", "")),
                () -> auctions(plugin, viewer), menu -> menu.button(4, Menu.icon(Material.PAPER, "<gold>Automatic auction: <white>"
                        + plugin.auction().schedulerState().name(), "<gray>" + plugin.auction().schedulerLine().replace("<", "("), "",
                        "<gray>When the wait is over and too few players", "<gray>are online, it waits for them (it does not",
                        "<gray>start counting again). Lower 'Players needed'", "<gray>to start with fewer."), null));
    }

    public static Menu cinematic(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 6, "<#5b2a99>✦ Cinematic Editor", List.of(
                Entry.bool(1, Material.LEVER, "Introduction", AUCTION, "cinematic.enabled", "Off = straight to the item and bidding."),
                Entry.choice(2, Material.ENDER_EYE, "Camera", AUCTION, "cinematic.camera-mode", List.of("CAMERA", "NONE"),
                        "CAMERA: the view follows the camera positions\n(players stay seated, game mode unchanged).\nNONE: watched from the seats."),
                Entry.number(3, Material.PLAYER_HEAD, "Most camera viewers", AUCTION, "cinematic.max-camera-viewers", 5, 0, 200, ""),
                Entry.bool(5, Material.FEATHER, "Optional parts skippable", AUCTION, "cinematic.skip.enabled",
                        "Only SKIPPABLE parts, with a double sneak\nor the command. The reveal never."),
                Entry.number(6, Material.CLOCK, "Stand turn (seconds)", AUCTION, "cinematic.display-turn-seconds", 1, 1, 20, ""),
                Entry.decimal(7, Material.ITEM_FRAME, "Item size on the stand", AUCTION, "cinematic.display-scale", 0.1, 0.3, 4, ""),
                Entry.decimal(8, Material.GLOWSTONE_DUST, "Flash interval (seconds)", AUCTION, "cinematic.flash-interval-seconds", 0.1, 0.5, 10,
                        "Never two flashes at once.")), () -> AdminMenus.advanced(plugin, viewer), menu -> {
                    List<Map<?, ?>> steps = plugin.configs().auction().getMapList("cinematic.timeline");
                    int s = 18;
                    for (int i = 0; i < steps.size() && s < 45; i++) {
                        Map<?, ?> step = steps.get(i);
                        int index = i;
                        List<String> lore = new ArrayList<>();
                        for (Map.Entry<?, ?> en : step.entrySet()) {
                            lore.add("<gray>" + en.getKey() + ": <white>" + String.valueOf(en.getValue()).replace("<", "\\<"));
                        }
                        lore.add("");
                        lore.add("<yellow>Click: change the time  <red>Right-click: remove");
                        menu.button(s++, Menu.icon(stepIcon(String.valueOf(step.get("type"))), "<gold>" + step.get("at") + " ticks: " + step.get("type"),
                                lore), e -> {
                            if (e.getClick().isRightClick()) {
                                AdminMenus.confirm(plugin, viewer, "Remove this step?", () -> {
                                    List<Map<?, ?>> copy = new ArrayList<>(plugin.configs().auction().getMapList("cinematic.timeline"));
                                    if (index < copy.size()) {
                                        copy.remove(index);
                                    }
                                    report(plugin, viewer, plugin.setConfig(AUCTION, "cinematic.timeline", copy));
                                    plugin.auction().configure();
                                }, cinematic(plugin, viewer)).open(viewer);
                                return;
                            }
                            viewer.closeInventory();
                            plugin.prompts().ask(viewer, "New time of this step in ticks (20 = 1 second)", text -> {
                                try {
                                    int at = Math.max(0, Math.min(2400, Integer.parseInt(text.trim())));
                                    List<Map<?, ?>> copy = new ArrayList<>(plugin.configs().auction().getMapList("cinematic.timeline"));
                                    Map<Object, Object> changed = new LinkedHashMap<>(copy.get(index));
                                    changed.put("at", at);
                                    copy.set(index, changed);
                                    report(plugin, viewer, plugin.setConfig(AUCTION, "cinematic.timeline", copy));
                                    plugin.auction().configure();
                                } catch (RuntimeException ex) {
                                    say(plugin, viewer, "<red>Type a whole number of ticks.");
                                }
                                cinematic(plugin, viewer).open(viewer);
                            });
                        });
                    }
                    menu.button(47, Menu.icon(Material.LIME_DYE, "<green>Add a step", "<gray>Type: at TYPE key=value ...",
                            "<gray>e.g. 120 CHAT text=<gold>Silence, please!", "<gray>e.g. 60 CAMERA camera=2 move=40",
                            "<gray>e.g. 30 TITLE title=<red>WELCOME subtitle=<gray>to the vault"), e -> {
                        viewer.closeInventory();
                        plugin.prompts().ask(viewer, "at TYPE key=value ...", text -> {
                            Map<Object, Object> step = parseStep(text);
                            if (step == null) {
                                say(plugin, viewer, "<red>Start with a number of ticks and a type, for example: 120 CHAT text=Hello");
                            } else {
                                List<Map<?, ?>> copy = new ArrayList<>(plugin.configs().auction().getMapList("cinematic.timeline"));
                                copy.add(step);
                                copy.sort((a, b) -> Integer.compare(toInt(a.get("at")), toInt(b.get("at"))));
                                report(plugin, viewer, plugin.setConfig(AUCTION, "cinematic.timeline", copy));
                                plugin.auction().configure();
                            }
                            cinematic(plugin, viewer).open(viewer);
                        });
                    });
                    menu.button(51, Menu.icon(Material.SPYGLASS, "<aqua>Test it (only you)", "<gray>Stand in the auction world;",
                            "<gray>uses the item in your hand."), e -> {
                        viewer.closeInventory();
                        viewer.performCommand("blackmarket setup test");
                    });
                });
    }

    private static Material stepIcon(String type) {
        return switch (type.toUpperCase(Locale.ROOT)) {
            case "CAMERA" -> Material.ENDER_EYE;
            case "TITLE" -> Material.NAME_TAG;
            case "SOUND" -> Material.NOTE_BLOCK;
            case "CHAT" -> Material.PAPER;
            case "NPC" -> Material.ARMOR_STAND;
            case "FLASH" -> Material.GLOWSTONE_DUST;
            case "REVEAL" -> Material.ITEM_FRAME;
            case "END" -> Material.BARRIER;
            default -> Material.STONE;
        };
    }

    static Map<Object, Object> parseStep(String text) {
        String[] parts = text.trim().split("\\s+", 3);
        if (parts.length < 2) {
            return null;
        }
        Map<Object, Object> step = new LinkedHashMap<>();
        try {
            step.put("at", Math.max(0, Math.min(2400, Integer.parseInt(parts[0]))));
        } catch (NumberFormatException e) {
            return null;
        }
        String type = parts[1].toUpperCase(Locale.ROOT);
        if (!List.of("CAMERA", "TITLE", "SOUND", "CHAT", "NPC", "FLASH", "REVEAL", "END").contains(type)) {
            return null;
        }
        step.put("type", type);
        if (parts.length > 2) {
            // key=value pairs; a value runs until the next " key=" so texts may contain spaces
            String rest = parts[2];
            Matcher m = Pattern.compile("([a-z-]+)=(.*?)(?=\\s+[a-z-]+=|$)").matcher(rest);
            while (m.find()) {
                String value = m.group(2).trim();
                try {
                    step.put(m.group(1), Integer.parseInt(value));
                } catch (NumberFormatException e) {
                    step.put(m.group(1), value);
                }
            }
        }
        return step;
    }

    private static int toInt(Object o) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(o));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static Menu npcs(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = new ArrayList<>(List.of(
                Entry.bool(1, Material.LEVER, "Use FancyNpcs", AUCTION, "npcs.use-fancynpcs", "Off = built-in mannequins (default skin)."),
                Entry.number(2, Material.ARMOR_STAND, "Most NPCs", AUCTION, "npcs.max", 1, 1, 32, "Auctioneer + photographers + extras."),
                Entry.text(3, Material.OBSERVER, "Photographer prop", AUCTION, "npcs.photographer.prop", "An item name, e.g. OBSERVER.")));
        int s = 10;
        for (String role : List.of("auctioneer", "photographer", "guard", "guest", "assistant")) {
            entries.add(Entry.text(s, Material.NAME_TAG, "Name: " + role, AUCTION, "npcs." + role + ".name", ""));
            entries.add(Entry.text(s + 9, Material.LEATHER_CHESTPLATE, "Skin: " + role, AUCTION, "npcs." + role + ".skin",
                    "A FancyNpcs skin file (blackmarket/" + role + ".png\nis bundled), a player name or a URL.\nEmpty = the default skin."));
            s++;
        }
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>Auction NPCs and Skins", entries, () -> AdminMenus.advanced(plugin, viewer),
                menu -> menu.button(31, Menu.icon(Material.BOOK, "<aqua>About the skins", "<gray>The bundled skins are original artwork made",
                        "<gray>for this plugin. FancyNpcs loads and caches", "<gray>them itself; the Black Market downloads nothing.",
                        "<gray>NPC used now: <white>" + (plugin.auction().cast() == null ? "-" : plugin.auction().cast().kind())), null));
    }

    // ---------------------------------------------------------------- mythic arrival, performance

    public static Menu mythic(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 3, "<dark_purple>Mythic Arrival Cinematic", List.of(
                Entry.bool(10, Material.LEVER, "Enabled", EVENTS, "mythic-arrival.enabled", "Only for tiers with 'arrival cinematic'."),
                Entry.text(11, Material.NAME_TAG, "Title", EVENTS, "mythic-arrival.title", ""),
                Entry.text(12, Material.PAPER, "Subtitle", EVENTS, "mythic-arrival.subtitle", ""),
                Entry.text(13, Material.NOTE_BLOCK, "Sound", EVENTS, "mythic-arrival.sound", "Played at each player's own position."),
                Entry.decimal(14, Material.CLOCK, "Delay (seconds)", EVENTS, "mythic-arrival.delay-seconds", 0.5, 0, 10, ""),
                Entry.number(15, Material.BLAZE_POWDER, "Particles (total)", EVENTS, "mythic-arrival.particles", 10, 0, 400, "")),
                () -> AdminMenus.advanced(plugin, viewer), menu -> menu.button(16, Menu.icon(Material.BOOK, "<aqua>Played / skipped",
                        "<gray>Played: <white>" + plugin.arrival().played(), "<gray>Skipped: <white>" + plugin.arrival().skipped(),
                        "<gray>Last reason: <white>" + plugin.arrival().lastSkipReason()), null));
    }

    public static Menu performance(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 4, "<dark_purple>Performance and Effects", List.of(
                Entry.bool(10, Material.FEATHER, "Low-effects mode", EVENTS, "performance.low-effects", "Fewer particles, no flashes, for all."),
                Entry.decimal(11, Material.CLOCK, "Effects need TPS of", EVENTS, "performance.min-tps", 0.5, 0, 20, "Below: optional effects pause."),
                Entry.decimal(12, Material.CLOCK, "Effects need tick under (ms)", EVENTS, "performance.max-mspt", 5, 1, 1000, ""),
                Entry.number(13, Material.BLAZE_POWDER, "Particle budget per second", EVENTS, "performance.particle-budget-per-second", 20, 0, 5000, ""),
                Entry.number(14, Material.SPYGLASS, "Effect range (blocks)", EVENTS, "performance.effect-range", 8, 8, 256, ""),
                Entry.number(15, Material.ARMOR_STAND, "Most auction NPCs", AUCTION, "npcs.max", 1, 1, 32, ""),
                Entry.number(16, Material.ENDER_EYE, "Most camera viewers", AUCTION, "cinematic.max-camera-viewers", 5, 0, 200, ""),
                Entry.number(19, Material.PLAYER_HEAD, "Most auction participants", AUCTION, "join.max-participants", 5, 1, 500, "")),
                () -> AdminMenus.advanced(plugin, viewer), menu -> {
                    List<String> lines = new ArrayList<>();
                    for (String l : plugin.performance().lines()) {
                        lines.add("<gray>" + l.replace("<", "("));
                    }
                    menu.button(4, Menu.icon(Material.COMPARATOR, "<gold>Measurements", lines), null);
                });
    }

    /** Admin menu entry for first finder (kept here so AdminMenus only needs the category list). */
    public static String finderKind() {
        return FirstFinderService.KIND;
    }
}
