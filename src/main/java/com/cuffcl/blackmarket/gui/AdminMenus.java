package com.cuffcl.blackmarket.gui;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.gui.SettingsMenu.Entry;
import com.cuffcl.blackmarket.integration.IntegrationInfo;
import com.cuffcl.blackmarket.location.BiomePattern;
import com.cuffcl.blackmarket.location.LocationFinder;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.npc.MerchantThemes;
import com.cuffcl.blackmarket.quest.QuestDefinition;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.zone.ZoneStage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;

/**
 * The staff interface behind {@code /blackmarket admin}: the categories that cover daily operation
 * without touching files. Every category has its own permission ({@code blackmarket.admin.<name>}).
 */
public final class AdminMenus {
    private static final String CONFIG = "config.yml";
    private static final String MAP = "map.yml";
    private static final String SHOP = "shop.yml";
    private static final String QUESTS = "quests.yml";
    private static final String REWARDS = "rewards.yml";

    private AdminMenus() {
    }

    /**
     * A dashboard category (1.0.11: seven of them). It is open to staff with ANY of its permissions; inside, every
     * page still checks its own permission, exactly as before.
     */
    private record Category(int slot, Material icon, String name, List<String> permissions, List<String> description,
                            BiFunction<BlackMarketPlugin, Player, Menu> open) {
        boolean allowed(Player p) {
            return permissions.stream().anyMatch(x -> AdminMenus.allowed(p, x));
        }
    }

    private static final List<Category> CATEGORIES = List.of(
            new Category(19, Material.ENDER_EYE, "Market Control", List.of("market", "location", "map", "announcements", "npc"),
                    List.of("Start, stop and time markets; where they", "may appear; the map, announcements and", "the merchant."), AdminMenus::marketControl),
            new Category(20, Material.ENDER_CHEST, "Black Market Items", List.of("shop"),
                    List.of("Add many items at once, sorted by rarity;", "manage prices and stock; preview stock."), (p, v) -> ItemWizard.hub(p, v, "shop")),
            new Category(21, Material.NETHER_STAR, "Market Rarities & Spawns", List.of("events"),
                    List.of("Normal, Rare, Legendary and Mythic markets:", "their chances, promises and fallbacks."), EventMenus::raritiesSpawns),
            new Category(22, Material.GOLDEN_HELMET, "Secret Exchange", List.of("auction"),
                    List.of("The auction: items, selection chances,", "scheduling, arena, start or cancel."), EventMenus::auctions),
            new Category(23, Material.GOLD_INGOT, "Dirty Money", List.of("economy"),
                    List.of("Limits, balances, statistics and", "/dirtymoney pay."), AdminMenus::dirtyMoney),
            new Category(24, Material.GOLD_NUGGET, "Rewards", List.of("quests", "events"),
                    List.of("Quests and the First Finder reward."), AdminMenus::rewards),
            new Category(25, Material.REDSTONE, "Advanced Settings", List.of("status", "debug", "auction", "events"),
                    List.of("Cinematic timeline, camera, NPC skins,", "performance, integrations, diagnostics."), AdminMenus::advanced));

    public static boolean allowed(Player player, String category) {
        return player.hasPermission("blackmarket.admin." + category);
    }

    public static Menu main(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>✦ <gold>BLACK MARKET</gold> ADMIN", List.of(), null, menu -> {
            for (Category c : CATEGORIES) {
                boolean ok = c.allowed(viewer);
                List<String> lore = new ArrayList<>();
                for (String line : c.description()) {
                    lore.add("<gray>" + line);
                }
                lore.add("");
                lore.add(ok ? "<yellow>Click to open" : "<red>You need blackmarket.admin." + c.permissions().get(0));
                menu.button(c.slot(), Menu.icon(ok ? c.icon() : Material.BARRIER, (ok ? "<gold>" : "<red>") + c.name(), lore),
                        ok ? e -> {
                            if (c.allowed(viewer)) {
                                c.open().apply(plugin, viewer).open(viewer);
                            }
                        } : null);
            }
            menu.button(4, statusIcon(plugin), null);
            menu.button(40, Menu.icon(Material.BOOK, "<aqua>Where is…?", "<gray>Shop editor, prices: <white>Black Market Items",
                    "<gray>Market tiers: <white>Market Rarities & Spawns", "<gray>Auction items, scheduling: <white>Secret Exchange",
                    "<gray>Locations, map, NPC: <white>Market Control", "<gray>Quests, First Finder: <white>Rewards",
                    "<gray>Cinematic editor, debug: <white>Advanced Settings", "", "<gray>Every command and file still works as before."), null);
        });
    }

    /** One button of a sub-menu, checked against its own permission when shown and when clicked. */
    private static void link(SettingsMenu menu, Player viewer, int slot, Material icon, String name, String permission, List<String> lore,
                             Supplier<Menu> open) {
        boolean ok = allowed(viewer, permission);
        List<String> l = new ArrayList<>();
        for (String line : lore) {
            l.add("<gray>" + line);
        }
        l.add("");
        l.add(ok ? "<yellow>Click to open" : "<red>You need blackmarket.admin." + permission);
        menu.button(slot, Menu.icon(ok ? icon : Material.BARRIER, (ok ? "<gold>" : "<red>") + name, l), ok ? e -> {
            if (allowed(viewer, permission)) {
                open.get().open(viewer);
            }
        } : null);
    }

    public static Menu marketControl(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 4, "<dark_purple>✦ Market Control", List.of(), () -> main(plugin, viewer), menu -> {
            menu.button(4, statusIcon(plugin), null);
            link(menu, viewer, 11, Material.CLOCK, "Start, stop and timing", "market", List.of("Automatic markets, waits, duration,", "players needed."),
                    () -> market(plugin, viewer));
            link(menu, viewer, 12, Material.COMPASS, "Location Settings", "location", List.of("Where the market may appear."), () -> location(plugin, viewer));
            link(menu, viewer, 13, Material.FILLED_MAP, "Map Integration", "map", List.of("Search zone sizes, timing, colours."), () -> map(plugin, viewer));
            link(menu, viewer, 14, Material.BELL, "Announcements", "announcements", List.of("Chat, action bar, boss bar."), () -> announcements(plugin, viewer));
            link(menu, viewer, 15, Material.VILLAGER_SPAWN_EGG, "Merchant NPC", "npc", List.of("Name, look, hologram, effects."), () -> npc(plugin, viewer));
            link(menu, viewer, 16, Material.LEATHER_CHESTPLATE, "Merchant Looks", "npc", List.of("Regional clothing and props for the", "merchant, by where the market opens."),
                    () -> looks(plugin, viewer));
        });
    }

    // ---------------------------------------------------------------- merchant looks (1.0.12)

    private static final String THEMES = "themes.yml";
    private static final Map<UUID, Location> CORNERS = new ConcurrentHashMap<>();

    /** Market Control -> Merchant Looks: the four essential switches, a check for any place, the Earth map and regions. */
    public static Menu looks(BlackMarketPlugin plugin, Player viewer) {
        List<String> ids = new ArrayList<>(plugin.merchantThemes().themes().keySet());
        List<String> overrides = new ArrayList<>(List.of("none"));
        overrides.addAll(ids);
        List<Entry> entries = List.of(
                Entry.bool(10, Material.LEVER, "Regional looks", CONFIG, "merchant.themes.enabled",
                        "The merchant's clothing and props fit\nthe region and climate where the\nmarket opens. Off = the fallback look."),
                Entry.bool(11, Material.DECORATED_POT, "Regional props", CONFIG, "merchant.themes.props",
                        "A few props in the look's style around\nthe merchant (display entities, no\nblock changes). Off = the classic props."),
                Entry.choice(12, Material.ARMOR_STAND, "Fallback look", CONFIG, "merchant.themes.fallback", ids,
                        "Used when no region or climate matches,\nand when regional looks are off."),
                Entry.choice(13, Material.SPYGLASS, "Test look", CONFIG, "merchant.themes.override", overrides,
                        "For testing: every merchant gets this\nlook. none = chosen by region."));
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>✦ Merchant Looks", entries, () -> marketControl(plugin, viewer), menu -> {
            MerchantThemes t = plugin.merchantThemes();
            MerchantThemes.Choice now = plugin.presenter().theme();
            List<String> status = new ArrayList<>();
            status.add("<gray>Regional looks: " + (t.enabled() ? "<green>on" : "<red>off"));
            status.add("<gray>Earth map: " + (t.earth().usable() ? "<green>set up <gray>(" + t.earth().world() + ")" : "<yellow>not set up"));
            status.add("<gray>Your regions: <white>" + t.regions().size());
            if (now != null && plugin.presenter().spawned()) {
                status.add("");
                status.add("<gray>The merchant now: <white>" + now.theme().name());
                status.add("<dark_gray>" + shorten(now.reason()));
            }
            menu.button(4, Menu.icon(Material.ENDER_CHEST, "<gold>Merchant looks", status), null);
            menu.button(15, Menu.icon(Material.COMPASS, "<gold>Which look here?", "<gray>Shows the look a merchant would get", "<gray>where you stand, and why.", "",
                    "<yellow>Click to check"), e -> {
                        viewer.closeInventory();
                        MerchantThemes.Choice c = plugin.lookAt(viewer.getLocation(), "check");
                        say(plugin, viewer, "<gray>Here the merchant would be the <white><n></white> <dark_gray>(<r>)", "n", c.theme().name(), "r", c.reason());
                        say(plugin, viewer, "<gray><k> skins in this look; each market gets one of them.", "k", c.theme().skins().size());
                    });
            List<String> names = new ArrayList<>();
            for (MerchantThemes.Theme th : t.themes().values()) {
                names.add("<white>" + th.name() + " <dark_gray>(" + th.id() + ", " + th.skins().size() + " skins)");
            }
            names.add("");
            names.add("<gray>Change or add looks in themes.yml,");
            names.add("<gray>then /blackmarket admin reload.");
            menu.button(16, Menu.icon(Material.BOOK, "<aqua>The looks", names), null);
            menu.button(29, Menu.icon(Material.FILLED_MAP, "<gold>Earth map", "<gray>Where the Earth lies on your map, so a", "<gray>place's region can be known.", "",
                    "<yellow>Click to open"), e -> earthMap(plugin, viewer).open(viewer));
            menu.button(33, Menu.icon(Material.OAK_SIGN, "<gold>Your regions", "<gray>Rectangles with a look of their own,", "<gray>checked before everything else.", "",
                    "<yellow>Click to open"), e -> lookRegions(plugin, viewer, new int[1]).open(viewer));
            menu.button(31, Menu.icon(Material.PAPER, "<aqua>How the look is chosen", "<white>1. <gray>the test look, when set",
                    "<white>2. <gray>one of your regions", "<white>3. <gray>the Earth region (when the map is set up)",
                    "<white>4. <gray>snow, desert, jungle or savanna ground", "<white>5. <gray>the fallback look", "",
                    "<gray>Clothing that does not fit the ground", "<gray>(light clothes on snow, a winter coat in", "<gray>a desert) is swapped for the climate's look."), null);
        });
    }

    public static Menu earthMap(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = List.of(
                Entry.text(10, Material.GRASS_BLOCK, "World", THEMES, "earth-map.world", "The world with the Earth map.\nEmpty = not set up."),
                Entry.number(11, Material.ARROW, "West edge (X)", THEMES, "earth-map.west-x", 100, -30_000_000, 30_000_000,
                        "Block X of 180 degrees west."),
                Entry.number(12, Material.ARROW, "East edge (X)", THEMES, "earth-map.east-x", 100, -30_000_000, 30_000_000,
                        "Block X of 180 degrees east."),
                Entry.number(13, Material.ARROW, "North edge (Z)", THEMES, "earth-map.north-z", 100, -30_000_000, 30_000_000,
                        "Block Z of 90 degrees north."),
                Entry.number(14, Material.ARROW, "South edge (Z)", THEMES, "earth-map.south-z", 100, -30_000_000, 30_000_000,
                        "Block Z of 90 degrees south."));
        return new SettingsMenu(plugin, viewer, 4, "<dark_purple>✦ Earth map", entries, () -> looks(plugin, viewer), menu -> {
            MerchantThemes.EarthMap em = plugin.merchantThemes().earth();
            double[] ll = em.latLon(viewer.getWorld().getName(), viewer.getLocation().getX(), viewer.getLocation().getZ());
            menu.button(4, Menu.icon(Material.MAP, "<gold>Earth map: " + (em.usable() ? "<green>set up" : "<yellow>not set up"),
                    "<gray>For a map in the usual (equirectangular)", "<gray>projection. Use edges confirmed on your", "<gray>map (stand there, look at F3).", "",
                    ll == null ? "<gray>You are not on the map." : String.format(Locale.ROOT, "<gray>You stand at <white>%.1f%s %.1f%s", Math.abs(ll[0]),
                            ll[0] >= 0 ? "N" : "S", Math.abs(ll[1]), ll[1] >= 0 ? "E" : "W")), null);
            String[][] edges = {{"west-x", "X", "west"}, {"east-x", "X", "east"}, {"north-z", "Z", "north"}, {"south-z", "Z", "south"}};
            for (int i = 0; i < edges.length; i++) {
                String[] edge = edges[i];
                menu.button(20 + i, Menu.icon(Material.TARGET, "<yellow>Use my " + edge[1] + " as the " + edge[2] + " edge",
                        "<gray>Also sets the world to yours."), e -> {
                            double v = edge[1].equals("X") ? viewer.getLocation().getBlockX() : viewer.getLocation().getBlockZ();
                            report(plugin, viewer, plugin.setConfig(THEMES, "earth-map.world", viewer.getWorld().getName()));
                            report(plugin, viewer, plugin.setConfig(THEMES, "earth-map." + edge[0], (int) v));
                            earthMap(plugin, viewer).open(viewer);
                        });
            }
        });
    }

    public static Menu lookRegions(BlackMarketPlugin plugin, Player viewer, int[] page) {
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>✦ Your regions", List.of(), () -> looks(plugin, viewer), menu -> {
            List<Map<?, ?>> raw = plugin.configs().themes().getMapList("regions");
            int pages = Math.max(1, (raw.size() + 35) / 36);
            page[0] = Math.max(0, Math.min(page[0], pages - 1));
            for (int i = 0; i < 36; i++) {
                int index = page[0] * 36 + i;
                if (index >= raw.size()) {
                    break;
                }
                Map<?, ?> r = raw.get(index);
                menu.button(i, Menu.icon(Material.OAK_SIGN, "<gold>" + String.valueOf(r.get("name")).replace("<", ""),
                        "<gray>Look: <white>" + r.get("theme"), "<gray>World: <white>" + r.get("world"),
                        "<gray>X " + r.get("min-x") + " to " + r.get("max-x") + ", Z " + r.get("min-z") + " to " + r.get("max-z"), "",
                        "<red>Shift-right-click to delete"), e -> {
                            if (!e.getClick().isShiftClick() || !e.getClick().isRightClick()) {
                                return;
                            }
                            confirm(plugin, viewer, "Delete the region '" + r.get("name") + "'?", () -> {
                                List<Map<?, ?>> next = new ArrayList<>(plugin.configs().themes().getMapList("regions"));
                                next.remove(index);
                                report(plugin, viewer, plugin.setConfig(THEMES, "regions", next));
                            }, lookRegions(plugin, viewer, page)).open(viewer);
                        });
            }
            Location first = CORNERS.get(viewer.getUniqueId());
            menu.button(45, Menu.icon(Material.WHITE_BANNER, "<yellow>Mark corner 1 here", first == null ? "<gray>Stand at one corner of the region."
                    : "<gray>Corner 1: <white>" + first.getBlockX() + " " + first.getBlockZ()), e -> {
                        CORNERS.put(viewer.getUniqueId(), viewer.getLocation().clone());
                        say(plugin, viewer, "<gray>Corner 1 marked. Walk or fly to the opposite corner and mark corner 2.");
                        lookRegions(plugin, viewer, page).open(viewer);
                    });
            menu.button(46, Menu.icon(Material.BLACK_BANNER, "<yellow>Mark corner 2 here", "<gray>Then type the region's name and look."), e -> {
                Location a = CORNERS.get(viewer.getUniqueId());
                if (a == null || !a.getWorld().equals(viewer.getWorld())) {
                    say(plugin, viewer, "<red>Mark corner 1 first (in this world).");
                    return;
                }
                Location b = viewer.getLocation().clone();
                viewer.closeInventory();
                plugin.prompts().ask(viewer, "Name and look, e.g. 'old port europe' (looks: "
                        + String.join(", ", plugin.merchantThemes().themes().keySet()) + ")", text -> {
                    String[] words = text.trim().split("\\s+");
                    String theme = words[words.length - 1].toLowerCase(Locale.ROOT);
                    String name = words.length > 1 ? String.join(" ", Arrays.copyOf(words, words.length - 1)) : theme;
                    if (plugin.merchantThemes().get(theme) == null) {
                        say(plugin, viewer, "<red>Unknown look '<t>'. End with one of the look names.", "t", theme);
                    } else {
                        Map<String, Object> r = new LinkedHashMap<>();
                        r.put("name", name);
                        r.put("world", a.getWorld().getName());
                        r.put("min-x", Math.min(a.getBlockX(), b.getBlockX()));
                        r.put("max-x", Math.max(a.getBlockX(), b.getBlockX()));
                        r.put("min-z", Math.min(a.getBlockZ(), b.getBlockZ()));
                        r.put("max-z", Math.max(a.getBlockZ(), b.getBlockZ()));
                        r.put("theme", theme);
                        List<Map<?, ?>> next = new ArrayList<>(plugin.configs().themes().getMapList("regions"));
                        next.add(r);
                        report(plugin, viewer, plugin.setConfig(THEMES, "regions", next));
                        CORNERS.remove(viewer.getUniqueId());
                        say(plugin, viewer, "<green>Region '<n>' saved with the <t> look.", "n", name, "t", plugin.merchantThemes().get(theme).name());
                    }
                    lookRegions(plugin, viewer, page).open(viewer);
                });
            });
            if (page[0] > 0) {
                menu.button(48, Menu.icon(Material.ARROW, "<yellow>Previous page"), e -> {
                    page[0]--;
                    menu.refresh();
                });
            }
            if (page[0] < pages - 1) {
                menu.button(50, Menu.icon(Material.ARROW, "<yellow>Next page"), e -> {
                    page[0]++;
                    menu.refresh();
                });
            }
            menu.button(53, Menu.icon(Material.BOOK, "<aqua>About regions", "<gray>A region's look is used for every market", "<gray>inside it, whatever the climate.",
                    "<gray>Use them for exact borders the broad", "<gray>Earth regions do not catch."), null);
        });
    }

    public static Menu dirtyMoney(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 3, "<dark_purple>✦ Dirty Money", List.of(), () -> main(plugin, viewer), menu -> {
            link(menu, viewer, 11, Material.GOLD_INGOT, "Economy", "economy", List.of("Limits, statistics, player balances."), () -> economy(plugin, viewer));
            link(menu, viewer, 15, Material.EMERALD, "Player Transfers", "economy", List.of("/dirtymoney pay: limits and cooldown."), () -> transfers(plugin, viewer));
        });
    }

    public static Menu rewards(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 3, "<dark_purple>✦ Rewards", List.of(), () -> main(plugin, viewer), menu -> {
            link(menu, viewer, 11, Material.WRITABLE_BOOK, "Quests", "quests", List.of("Enable quests, set their rewards."), () -> quests(plugin, viewer, new int[1]));
            link(menu, viewer, 15, Material.GOLD_NUGGET, "First Finder Rewards", "events", List.of("The reward for the first player to", "find a market."),
                    () -> EventMenus.firstFinder(plugin, viewer));
        });
    }

    /** The technical settings, moved out of the daily menus in 1.0.11 (commands and files are unchanged). */
    public static Menu advanced(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 4, "<dark_purple>✦ Advanced Settings", List.of(), () -> main(plugin, viewer), menu -> {
            link(menu, viewer, 10, Material.SPYGLASS, "Cinematic Editor", "auction", List.of("Secret Exchange timeline: camera", "positions, titles, sounds."),
                    () -> EventMenus.cinematic(plugin, viewer));
            link(menu, viewer, 11, Material.ARMOR_STAND, "Auction NPCs and Skins", "auction", List.of("Auctioneer, photographers, extras."),
                    () -> EventMenus.npcs(plugin, viewer));
            link(menu, viewer, 12, Material.STRUCTURE_BLOCK, "Arena Setup", "auction", List.of("Positions, validation, test, enable."),
                    () -> EventMenus.arena(plugin, viewer));
            link(menu, viewer, 13, Material.END_CRYSTAL, "Mythic Arrival", "events", List.of("The arrival cinematic of very rare", "markets."),
                    () -> EventMenus.mythic(plugin, viewer));
            link(menu, viewer, 14, Material.COMPARATOR, "Performance and Effects", "debug", List.of("Effect budgets and measurements."),
                    () -> EventMenus.performance(plugin, viewer));
            link(menu, viewer, 15, Material.REDSTONE_TORCH, "Integration Status", "status", List.of("Which plugins are connected."), () -> status(plugin, viewer));
            link(menu, viewer, 16, Material.COMMAND_BLOCK, "Debugging and Diagnostics", "debug", List.of("State, self-test, reload."),
                    () -> diagnostics(plugin, viewer));
            List<String> rules = new ArrayList<>(List.of("<gray>Automatic rarities come from", "<white>plugins/BlackMarket/rarity.yml",
                    "<gray>(rules, points, thresholds, default", "<gray>prices). Edit it, then /blackmarket admin reload.", ""));
            rules.add("<gray>" + plugin.items().diagnostics().replace("<", "("));
            menu.button(22, Menu.icon(Material.KNOWLEDGE_BOOK, "<aqua>Rarity rules", rules), null);
        });
    }

    private static ItemStack statusIcon(BlackMarketPlugin plugin) {
        List<String> lore = new ArrayList<>();
        long now = plugin.time().now();
        lore.add("<gray>State: <white>" + plugin.market().state());
        MarketEvent e = plugin.market().current();
        if (e != null) {
            lore.add("<gray>Closes in: <white>" + Text.duration(e.remainingSeconds(now)));
            lore.add("<gray>Search zone: <white>" + (e.phase() + 1) + "/" + e.plan().size() + ", radius "
                    + Text.number(Math.round(e.plan().zone(e.phase()).circle().radius())));
            lore.add("<gray>Found: <white>" + (e.discoveredBy() == null ? "not yet" : "yes"));
        } else if (plugin.market().nextSpawnAt() > 0) {
            lore.add("<gray>Next market in: <white>" + Text.duration((plugin.market().nextSpawnAt() - now) / 1000));
        }
        if (plugin.market().lastFailure() != null) {
            lore.add("<red>Last problem: <gray>" + shorten(plugin.market().lastFailure()));
        }
        return Menu.icon(Material.ENDER_CHEST, "<light_purple>Current market", lore);
    }

    private static String shorten(String s) {
        String clean = s.replace("<", "(").replace(">", ")");
        return clean.length() > 90 ? clean.substring(0, 90) + "..." : clean;
    }

    private static void say(BlackMarketPlugin plugin, Player viewer, String template, Object... kv) {
        viewer.sendMessage(plugin.messages().format("<prefix>" + template, kv));
    }

    /** A yes/no question before something destructive. */
    public static Menu confirm(BlackMarketPlugin plugin, Player viewer, String question, Runnable yes, Menu back) {
        return new SettingsMenu(plugin, viewer, 3, "<red>Are you sure?", List.of(), null, menu -> {
            menu.button(13, Menu.icon(Material.PAPER, "<yellow>" + question), null);
            menu.button(11, Menu.icon(Material.LIME_CONCRETE, "<green>Yes"), e -> {
                yes.run();
                back.open(viewer);
            });
            menu.button(15, Menu.icon(Material.RED_CONCRETE, "<red>No, go back"), e -> back.open(viewer));
        });
    }

    // ---------------------------------------------------------------- 1. market control

    public static Menu market(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = List.of(
                Entry.bool(10, Material.LEVER, "Automatic markets", CONFIG, "market.auto-events", "Markets appear by themselves."),
                Entry.decimal(11, Material.CLOCK, "Shortest wait (minutes)", CONFIG, "market.interval-min-minutes", 10, 1, 10080,
                        "Shortest time between two markets."),
                Entry.decimal(12, Material.CLOCK, "Longest wait (minutes)", CONFIG, "market.interval-max-minutes", 10, 1, 10080,
                        "Longest time between two markets."),
                Entry.decimal(13, Material.CLOCK, "Market duration (minutes)", CONFIG, "market.duration-minutes", 5, 1, 720,
                        "How long a market stays open."),
                Entry.number(14, Material.PLAYER_HEAD, "Players needed", CONFIG, "market.min-players", 1, 0, 500,
                        "No market starts with fewer players online."),
                Entry.decimal(15, Material.RABBIT_FOOT, "Chance per timer", CONFIG, "market.spawn-chance", 0.05, 0, 1,
                        "1 = always. 0.5 = every second timer\nreally opens a market."),
                Entry.bool(16, Material.RECOVERY_COMPASS, "Resume after restart", CONFIG, "market.resume-after-restart",
                        "A running market continues after\na server restart."),
                Entry.number(19, Material.SPYGLASS, "Discovery distance", CONFIG, "market.discovery-radius", 1, 2, 64,
                        "How close a player must get to\ncount as having found the merchant."),
                Entry.bool(20, Material.BELL, "Announce first finder", CONFIG, "market.announce-discovery",
                        "Tell everyone who found it first\n(never where)."));
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>Market Control", entries, () -> marketControl(plugin, viewer), menu -> {
            menu.button(4, statusIcon(plugin), null);
            menu.button(37, Menu.icon(Material.ENDER_EYE, "<green>Open a market now", "<gray>Searches a safe, unclaimed place."), e -> {
                viewer.closeInventory();
                say(plugin, viewer, "<gray>Looking for a safe place...");
                plugin.market().spawn(null).thenAccept(error -> say(plugin, viewer, error == null
                        ? "<green>The Black Market is open." : "<red>No market: <gray><reason>", "reason", String.valueOf(error)));
            });
            menu.button(38, Menu.icon(Material.ENDER_PEARL, "<green>Open a market here", "<gray>Uses your position without",
                    "<gray>safety or claim checks.", "<red>Your responsibility."), e -> {
                viewer.closeInventory();
                plugin.market().spawn(viewer.getLocation()).thenAccept(error -> say(plugin, viewer, error == null
                        ? "<green>The Black Market is open at your position." : "<red>No market: <gray><reason>", "reason",
                        String.valueOf(error)));
            });
            menu.button(39, Menu.icon(Material.TNT, "<red>Close the market", "<gray>Ends the running market now."), e -> {
                if (!plugin.market().active()) {
                    say(plugin, viewer, "<gray>No market is active.");
                    return;
                }
                confirm(plugin, viewer, "Close the running market?", () -> plugin.market().close("ADMIN"), market(plugin, viewer)).open(viewer);
            });
            menu.button(41, Menu.icon(Material.CLOCK, "<yellow>Next market in 1 minute"), e -> {
                plugin.market().schedule(60_000, true);
                say(plugin, viewer, plugin.market().state().busy() ? "<gray>A market is already running." : "<green>Scheduled in 1 minute.");
                menu.refresh();
            });
            menu.button(42, Menu.icon(Material.REPEATER, "<yellow>Pick a new random time", "<gray>Uses the shortest and longest wait."), e -> {
                plugin.market().schedule(plugin.market().randomInterval(), false);
                menu.refresh();
            });
            menu.button(43, Menu.icon(Material.COMPASS, "<light_purple>Where is the merchant?", "<gray>Tells only you.",
                    "<gray>Needs blackmarket.admin.location"), e -> where(plugin, viewer));
        });
    }

    public static void where(BlackMarketPlugin plugin, Player viewer) {
        if (!viewer.hasPermission("blackmarket.admin.location")) {
            say(plugin, viewer, "<red>You need blackmarket.admin.location.");
            return;
        }
        MarketEvent e = plugin.market().current();
        if (e == null) {
            say(plugin, viewer, "<gray>No market is active.");
            return;
        }
        // whoever looked up the real position can no longer become this market's first finder
        plugin.firstFinder().revealedTo(e.id(), viewer.getUniqueId());
        String command = "/minecraft:execute in " + worldKey(e) + " run tp @s " + e.x() + " " + (e.y() + 1) + " " + e.z();
        viewer.sendMessage(plugin.messages().format("<prefix><gray>Merchant: <white><world> <x> <y> <z></white> <yellow>[click to copy a teleport command]",
                "world", e.world(), "x", e.x(), "y", e.y(), "z", e.z()).clickEvent(ClickEvent.suggestCommand(command)));
    }

    private static String worldKey(MarketEvent e) {
        World w = Bukkit.getWorld(e.world());
        return w == null ? "minecraft:overworld" : w.getKey().toString();
    }

    // ---------------------------------------------------------------- 2. shop editor

    public static Menu shopEditor(BlackMarketPlugin plugin, Player viewer, int[] page) {
        SettingsMenu editor = new SettingsMenu(plugin, viewer, 6, "<dark_purple>✦ Manage Black Market Items", List.of(), null, menu -> {
            List<ShopItem> items = plugin.shop().catalogue();
            int pages = Math.max(1, (items.size() + 44) / 45);
            page[0] = Math.max(0, Math.min(page[0], pages - 1));
            for (int i = 0; i < 45; i++) {
                int index = page[0] * 45 + i;
                if (index >= items.size()) {
                    break;
                }
                ShopItem item = items.get(index);
                ItemStack stack = plugin.shop().stack(item);
                if (stack == null) {
                    stack = new ItemStack(Material.BARRIER);
                }
                List<Component> lore = new ArrayList<>();
                lore.add(Component.empty());
                for (String line : describe(plugin, item)) {
                    lore.add(Text.item(line));
                }
                lore.add(Text.item("<yellow>Click to edit"));
                menu.button(i, Menu.withExtraLore(stack, lore), e -> shopItem(plugin, viewer, item.id(), page).open(viewer));
            }
            if (page[0] > 0) {
                menu.button(45, Menu.icon(Material.ARROW, "<yellow>Previous page"), e -> {
                    page[0]--;
                    menu.refresh();
                });
            }
            if (page[0] < pages - 1) {
                menu.button(53, Menu.icon(Material.ARROW, "<yellow>Next page"), e -> {
                    page[0]++;
                    menu.refresh();
                });
            }
            menu.button(47, Menu.icon(Material.HOPPER, "<green>Add an item", "<gray>Click any item in <white>your own inventory",
                    "<gray>(below). An exact copy is added to the", "<gray>shop; your item stays with you.", "",
                    "<gray>Name, lore, enchantments, custom model", "<gray>data and plugin data are all kept."), null);
            menu.button(49, Menu.icon(Material.ARROW, "<yellow>Back"), e -> ItemWizard.hub(plugin, viewer, "shop").open(viewer));
            menu.button(51, Menu.icon(Material.COMPARATOR, "<gold>Shop settings", "<gray>Items per market, rotations,",
                    "<gray>purchase confirmation"), e -> shopSettings(plugin, viewer).open(viewer));
            menu.button(48, Menu.icon(Material.BOOK, "<gold>Catalogue", "<gray>Items: <white>" + items.size(),
                    "<gray>Enabled: <white>" + items.stream().filter(ShopItem::enabled).count(),
                    "<gray>On sale now: <white>" + plugin.shop().onSale().size()), null);
        });
        editor.onBottomClick(e -> {
            ItemStack clicked = e.getCurrentItem();
            if (clicked == null || clicked.getType().isAir()) {
                return;
            }
            long price = Math.max(0, plugin.configs().shop().getLong("editor.default-price", 100));
            plugin.shop().add(clicked, price).whenComplete((saved, error) -> {
                if (error != null) {
                    say(plugin, viewer, "<red>The item could not be saved: <gray><error>", "error", String.valueOf(error.getMessage()));
                    return;
                }
                say(plugin, viewer, "<green>Added to the shop as item #<id>. Set its price and stock now.", "id", saved.id());
                if (viewer.isOnline()) {
                    shopItem(plugin, viewer, saved.id(), page).open(viewer);
                }
            });
        });
        return editor;
    }

    private static List<String> describe(BlackMarketPlugin plugin, ShopItem item) {
        return List.of("<gray>Shop item <white>#" + item.id() + (item.enabled() ? " <green>enabled" : " <red>disabled"),
                "<gray>Price: <gold>" + Text.number(item.price()) + " " + plugin.messages().currency(),
                "<gray>Stock per market: <white>" + (item.stock() < 0 ? "unlimited" : Text.number(item.stock())),
                "<gray>Limit per player: <white>" + (item.playerLimit() < 0 ? "none" : Text.number(item.playerLimit())),
                "<gray>Rarity: " + item.rarity().color() + item.rarity().display(),
                "<gray>Category: <white>" + item.category() + (item.featured() ? "  <gold>★ featured" : ""),
                "<gray>Rotations: <white>" + (item.rotations().isEmpty() ? "all" : String.join(", ", item.rotations())));
    }

    private static void update(BlackMarketPlugin plugin, Player viewer, SettingsMenu menu, ShopItem changed) {
        plugin.shop().update(changed).whenComplete((saved, error) -> {
            if (error != null) {
                say(plugin, viewer, "<red>Not saved: <gray><error>", "error", String.valueOf(error.getMessage()));
            }
            if (viewer.isOnline() && Menu.current(viewer) == menu) {
                menu.refresh();
            }
        });
    }

    /** Left +step, right -step, shift x10, Q to type. */
    private static void adjust(BlackMarketPlugin plugin, Player viewer, SettingsMenu menu, ClickType click, String label,
                               long current, long step, long min, long max, boolean allowUnlimited,
                               LongConsumer apply) {
        if (click == ClickType.DROP || click == ClickType.CONTROL_DROP) {
            plugin.prompts().ask(viewer, label + (allowUnlimited ? " (a number, or 'unlimited')" : " (a number)"), text -> {
                if (allowUnlimited && (text.equalsIgnoreCase("unlimited") || text.equalsIgnoreCase("none") || text.equals("-1"))) {
                    apply.accept(-1);
                } else {
                    try {
                        apply.accept(Math.max(min, Math.min(max, Long.parseLong(text.replace(",", "").replace(".", "").trim()))));
                    } catch (NumberFormatException ex) {
                        say(plugin, viewer, "<red>'<value>' is not a whole number.", "value", text);
                    }
                }
                menu.open(viewer);
            });
            return;
        }
        long delta = step * (click.isShiftClick() ? 10 : 1) * (click.isRightClick() ? -1 : 1);
        long base = current < 0 ? 0 : current;
        long next = base + delta;
        if (allowUnlimited && next < min) {
            apply.accept(-1);
        } else {
            apply.accept(Math.max(min, Math.min(max, next)));
        }
    }

    private static final List<String> NUMBER_HELP = List.of("", "<yellow>Left-click <gray>more  <yellow>Right-click <gray>less",
            "<yellow>Shift <gray>x10  <yellow>Q (drop key) <gray>type a value");

    private static List<String> lore(String now, String... help) {
        List<String> lore = new ArrayList<>();
        for (String h : help) {
            lore.add("<gray>" + h);
        }
        lore.add("<gray>Now: <white>" + now);
        lore.addAll(NUMBER_HELP);
        return lore;
    }

    public static Menu shopItem(BlackMarketPlugin plugin, Player viewer, int id, int[] page) {
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>Shop item #" + id, List.of(), null, menu -> {
            ShopItem item = plugin.shop().item(id);
            if (item == null) {
                menu.button(22, Menu.icon(Material.BARRIER, "<red>This item no longer exists"), null);
                menu.button(49, Menu.icon(Material.ARROW, "<yellow>Back"), e -> shopEditor(plugin, viewer, page).open(viewer));
                return;
            }
            ItemStack stack = plugin.shop().stack(item);
            menu.button(4, stack == null ? Menu.icon(Material.BARRIER, "<red>Unreadable item") : stack, null);
            menu.button(10, Menu.icon(Material.GOLD_INGOT, "<gold>Price", lore(Text.number(item.price()) + " " + plugin.messages().currency())),
                    e -> adjust(plugin, viewer, menu, e.getClick(), "Price", item.price(), 10, 0, ShopItem.MAX_PRICE, false,
                            v -> update(plugin, viewer, menu, item.withPrice(v))));
            menu.button(11, Menu.icon(Material.CHEST, "<gold>Stock per market", lore(item.stock() < 0 ? "unlimited" : Text.number(item.stock()),
                    "Units for all players together,", "refilled for every market.")),
                    e -> adjust(plugin, viewer, menu, e.getClick(), "Stock per market", item.stock(), 1, 0, ShopItem.MAX_STOCK, true,
                            v -> update(plugin, viewer, menu, item.withStock((int) v))));
            menu.button(12, Menu.icon(Material.PLAYER_HEAD, "<gold>Limit per player", lore(item.playerLimit() < 0 ? "none"
                    : Text.number(item.playerLimit()), "How many one player may buy", "in one market.")),
                    e -> adjust(plugin, viewer, menu, e.getClick(), "Limit per player", item.playerLimit(), 1, 1, ShopItem.MAX_STOCK, true,
                            v -> update(plugin, viewer, menu, item.withPlayerLimit((int) v))));
            menu.button(13, Menu.icon(Material.NETHER_STAR, "<gold>Rarity", "<gray>Now: " + item.rarity().color() + item.rarity().display(),
                    "<gray>Rarer items show up less often.", "", "<yellow>Click for the next rarity"),
                    e -> update(plugin, viewer, menu, item.withRarity(item.rarity().next())));
            menu.button(14, Menu.icon(Material.NAME_TAG, "<gold>Category", "<gray>Now: <white>" + item.category(), "",
                    "<yellow>Click to type a category"), e -> plugin.prompts().ask(viewer, "Category name", text -> {
                        if (text.matches("[A-Za-z0-9 _-]{1,24}")) {
                            update(plugin, viewer, menu, item.withCategory(text));
                        } else {
                            say(plugin, viewer, "<red>Use up to 24 letters, digits, spaces, _ or -.");
                        }
                        menu.open(viewer);
                    }));
            menu.button(15, Menu.icon(item.enabled() ? Material.LIME_DYE : Material.GRAY_DYE, "<gold>Enabled",
                    "<gray>Now: " + (item.enabled() ? "<green>ON" : "<red>OFF"), "<gray>Disabled items are never sold.", "",
                    "<yellow>Click to switch"), e -> update(plugin, viewer, menu, item.withEnabled(!item.enabled())));
            menu.button(16, Menu.icon(item.featured() ? Material.GLOWSTONE_DUST : Material.GUNPOWDER, "<gold>Featured",
                    "<gray>Now: " + (item.featured() ? "<green>ON" : "<red>OFF"), "<gray>Featured items are chosen first.", "",
                    "<yellow>Click to switch"), e -> update(plugin, viewer, menu, item.withFeatured(!item.featured())));
            menu.button(19, Menu.icon(Material.FEATHER, "<gold>Chance weight", lore(Text.number(item.weight()),
                    "Higher = chosen more often", "(together with the rarity).")),
                    e -> adjust(plugin, viewer, menu, e.getClick(), "Chance weight", item.weight(), 1, 1, 1000, false,
                            v -> update(plugin, viewer, menu, item.withWeight((int) v))));
            int slot = 28;
            for (String rotation : plugin.shop().rotationNames()) {
                if (slot > 34) {
                    break;
                }
                boolean in = !item.rotations().isEmpty() && item.inRotation(rotation);
                menu.button(slot++, Menu.icon(in ? Material.LIME_STAINED_GLASS_PANE : Material.WHITE_STAINED_GLASS_PANE,
                        "<gold>Rotation: " + rotation, "<gray>Now: " + (item.rotations().isEmpty() ? "<white>in all rotations"
                                : in ? "<green>included" : "<red>not included"), "<gray>With nothing selected the item",
                        "<gray>is part of every rotation.", "", "<yellow>Click to switch"), e -> {
                            TreeSet<String> set = new TreeSet<>(item.rotations());
                            if (!set.removeIf(r -> r.equalsIgnoreCase(rotation))) {
                                set.add(rotation);
                            }
                            update(plugin, viewer, menu, item.withRotations(set));
                        });
            }
            menu.button(37, Menu.icon(Material.ITEM_FRAME, "<yellow>Replace with the item in my hand",
                    "<gray>Keeps price, stock and the rest."), e -> {
                        ItemStack hand = viewer.getInventory().getItemInMainHand();
                        if (hand.getType().isAir()) {
                            say(plugin, viewer, "<red>Hold the new item in your main hand.");
                            return;
                        }
                        update(plugin, viewer, menu, item.withData(plugin.shop().encode(hand.clone())));
                    });
            menu.button(38, Menu.icon(Material.HOPPER_MINECART, "<yellow>Give me a copy", "<gray>To check the item."), e -> {
                ItemStack copy = plugin.shop().stack(item);
                if (copy != null && viewer.getInventory().addItem(copy).isEmpty()) {
                    say(plugin, viewer, "<green>A copy is in your inventory.");
                } else {
                    say(plugin, viewer, "<red>No room in your inventory.");
                }
            });
            menu.button(43, Menu.icon(Material.TNT, "<red>Delete this item", "<gray>Removes it from the shop for good."),
                    e -> confirm(plugin, viewer, "Delete shop item #" + id + "?", () -> plugin.shop().delete(id),
                            shopEditor(plugin, viewer, page)).open(viewer));
            menu.button(49, Menu.icon(Material.ARROW, "<yellow>Back to the list"), e -> shopEditor(plugin, viewer, page).open(viewer));
        });
    }

    public static Menu shopSettings(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = List.of(
                Entry.number(10, Material.CHEST, "Items per market", SHOP, "rotation.slots", 1, 1, 140, "How many items are on sale\nin one market."),
                Entry.number(11, Material.GLOWSTONE_DUST, "Featured places", SHOP, "rotation.featured-slots", 1, 0, 28,
                        "Places reserved for featured items."),
                Entry.choice(12, Material.REPEATER, "Rotation order", SHOP, "rotation.order", List.of("SEQUENTIAL", "RANDOM"),
                        "SEQUENTIAL: one rotation after another.\nRANDOM: a random rotation per market."),
                Entry.bool(13, Material.LIME_CONCRETE, "Ask before buying", SHOP, "gui.confirm-purchases", "Players confirm every purchase."),
                Entry.number(14, Material.CLOCK, "Click delay (ms)", SHOP, "gui.click-cooldown-ms", 50, 50, 5000, "Pause between two shop clicks."),
                Entry.number(15, Material.GOLD_NUGGET, "Price of new items", SHOP, "editor.default-price", 10, 0, 1_000_000,
                        "Starting price when staff add an item."),
                Entry.text(16, Material.OAK_SIGN, "Shop title", SHOP, "gui.title", "MiniMessage format."));
        return new SettingsMenu(plugin, viewer, 4, "<dark_purple>Shop settings", entries, () -> shopEditor(plugin, viewer, new int[1]), menu ->
                menu.button(22, Menu.icon(Material.PAPER, "<gold>Rotation names", "<gray>Now: <white>" + String.join(", ",
                        plugin.shop().rotationNames()), "<gray>Each market uses one rotation. Assign", "<gray>items to rotations in the item editor.", "",
                        "<yellow>Click to type names, separated by commas"), e -> plugin.prompts().ask(viewer, "Rotation names, separated by commas",
                        text -> {
                            List<String> names = new ArrayList<>();
                            for (String part : text.split(",")) {
                                String name = part.trim();
                                if (name.matches("[A-Za-z0-9_-]{1,20}") && !names.contains(name)) {
                                    names.add(name);
                                }
                            }
                            if (names.isEmpty()) {
                                say(plugin, viewer, "<red>Use names of letters, digits, _ or - (max 20).");
                            } else {
                                report(plugin, viewer, plugin.setConfig(SHOP, "rotation.names", names));
                            }
                            shopSettings(plugin, viewer).open(viewer);
                        })));
    }

    private static void report(BlackMarketPlugin plugin, Player viewer, String error) {
        if (error != null) {
            say(plugin, viewer, "<red><error>", "error", error);
        }
    }

    // ---------------------------------------------------------------- 3. dirty money

    public static Menu economy(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = List.of(
                Entry.number(10, Material.GOLD_BLOCK, "Daily earning limit", CONFIG, "economy.daily-earn-cap", 50, 0, 1_000_000,
                        "Most Dirty Money a player can earn\nper day from minigames (and quests,\nif enabled). 0 = no limit."),
                Entry.number(11, Material.BARREL, "Maximum balance", CONFIG, "economy.max-balance", 100_000, 1000, 1_000_000_000_000L,
                        "No balance can pass this."),
                Entry.text(12, Material.NAME_TAG, "Currency name", CONFIG, "economy.currency-name", "Shown in menus and messages."));
        String[] stats = {"<gray>Loading..."};
        boolean[] requested = {false};
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>Dirty Money", entries, () -> dirtyMoney(plugin, viewer), menu -> {
            if (!requested[0]) {
                requested[0] = true;
                long now = plugin.time().now();
                plugin.money().supply().thenCompose(supply -> plugin.money().flow(now - 24 * 3600_000L).thenCompose(day ->
                        plugin.money().flow(now - 7 * 24 * 3600_000L).thenCompose(week -> plugin.money().top(5).thenAccept(top -> {
                            List<String> lines = new ArrayList<>();
                            lines.add("<gray>In circulation: <gold>" + Text.number(supply));
                            lines.add("");
                            lines.add("<white>Last 24 hours");
                            flowLines(lines, day);
                            lines.add("<white>Last 7 days");
                            flowLines(lines, week);
                            lines.add("<white>Richest players");
                            top.forEach(t -> lines.add("<gray> " + (t.name() == null ? t.uuid().toString().substring(0, 8) : t.name())
                                    + ": <gold>" + Text.number(t.balance())));
                            stats[0] = String.join("\n", lines);
                            if (viewer.isOnline() && Menu.current(viewer) == menu) {
                                menu.refresh();
                            }
                        }))));
            }
            menu.button(4, Menu.icon(Material.KNOWLEDGE_BOOK, "<gold>Economy overview", Arrays.asList(stats[0].split("\n"))), null);
            menu.button(21, Menu.icon(Material.PLAYER_HEAD, "<gold>Manage a player", "<gray>Give, remove or set a balance", "<gray>and see the history.", "",
                    "<yellow>Click and type a player name"), e -> plugin.prompts().ask(viewer, "Player name", name ->
                    plugin.resolvePlayer(name).thenAccept(id -> {
                        if (id == null) {
                            say(plugin, viewer, "<red>No player called <name> is known.", "name", name);
                        } else {
                            plugin.prompts().ask(viewer, "Type: give <amount>, remove <amount>, set <amount> or history", action ->
                                    plugin.getServer().dispatchCommand(viewer, "dirtymoney admin " + (action.equalsIgnoreCase("history")
                                            ? "history " + name : action.split(" ")[0] + " " + name + " " + (action.contains(" ")
                                            ? action.substring(action.indexOf(' ') + 1) : ""))));
                        }
                    })));
            menu.button(23, Menu.icon(Material.DIAMOND_SWORD, "<gold>Minigame rewards", "<gray>Amounts, limits and the", "<gray>Arcade connection."),
                    e -> minigames(plugin, viewer).open(viewer));
            menu.button(25, Menu.icon(Material.EMERALD, "<gold>Player transfers", "<gray>/dirtymoney pay between players:", "<gray>limits and cooldown."),
                    e -> transfers(plugin, viewer).open(viewer));
        });
    }

    /** /dirtymoney pay (1.0.8). Every transfer is one database transaction; these only limit who may send what. */
    public static Menu transfers(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = List.of(
                Entry.bool(10, Material.LEVER, "Transfers enabled", CONFIG, "economy.transfers.enabled",
                        "Players may send their own Dirty\nMoney with /dirtymoney pay."),
                Entry.number(11, Material.IRON_NUGGET, "Smallest transfer", CONFIG, "economy.transfers.min-amount", 1, 1, 1_000_000_000,
                        "Smaller amounts are refused."),
                Entry.number(12, Material.GOLD_INGOT, "Largest transfer", CONFIG, "economy.transfers.max-amount", 1000, 0, 1_000_000_000,
                        "Most per transfer. 0 = only the\nmaximum balance limits it."),
                Entry.number(13, Material.CLOCK, "Pause between transfers (s)", CONFIG, "economy.transfers.cooldown-seconds", 5, 0, 86_400,
                        "Seconds a player waits after a\ntransfer before the next one."),
                Entry.number(14, Material.GOLD_BLOCK, "Daily sending limit", CONFIG, "economy.transfers.daily-limit", 1000, 0, 1_000_000_000,
                        "Most a player may send per day in\ntotal. 0 = no limit."));
        return new SettingsMenu(plugin, viewer, 3, "<dark_purple>Player Transfers", entries, () -> economy(plugin, viewer), menu ->
                menu.button(16, Menu.icon(Material.BOOK, "<aqua>How it works", "<gray>The sender is debited and the",
                        "<gray>recipient credited in one database", "<gray>transaction: both or neither.",
                        "<gray>Offline players are told on their", "<gray>next join. Transfers never count",
                        "<gray>as earned Dirty Money.", "", "<gray>" + plugin.transfers().stats()), null));
    }

    private static void flowLines(List<String> lines, Map<String, long[]> flow) {
        long in = 0;
        long out = 0;
        for (Map.Entry<String, long[]> e : flow.entrySet()) {
            in += e.getValue()[0];
            out += e.getValue()[1];
            lines.add("<gray> " + e.getKey().toLowerCase().replace('_', ' ') + ": <green>+" + Text.number(e.getValue()[0]) + " <red>-"
                    + Text.number(e.getValue()[1]));
        }
        lines.add("<gray> total: <green>+" + Text.number(in) + " <red>-" + Text.number(out));
    }

    public static Menu minigames(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = List.of(
                Entry.bool(10, Material.LEVER, "Minigame rewards", REWARDS, "minigames.enabled", "Pay Dirty Money for minigames."),
                Entry.number(11, Material.IRON_NUGGET, "Taking part", REWARDS, "minigames.default.participation", 1, 0, 100_000,
                        "For every player of a finished match."),
                Entry.number(12, Material.GOLD_NUGGET, "Winning", REWARDS, "minigames.default.victory", 5, 0, 100_000, "Extra for the winner."),
                Entry.number(13, Material.IRON_INGOT, "Second place", REWARDS, "minigames.default.placements.2", 1, 0, 100_000, "Extra for place 2."),
                Entry.number(14, Material.COPPER_INGOT, "Third place", REWARDS, "minigames.default.placements.3", 1, 0, 100_000, "Extra for place 3."),
                Entry.number(15, Material.GOLD_BLOCK, "Daily minigame limit", REWARDS, "minigames.daily-cap", 25, 0, 1_000_000,
                        "Most Dirty Money per player per day\nfrom minigames. 0 = no limit."),
                Entry.number(16, Material.CLOCK, "Pause between rewards (s)", REWARDS, "minigames.cooldown-seconds", 10, 0, 86_400,
                        "Seconds between two rewards of the\nsame kind for one player."),
                Entry.bool(19, Material.TARGET, "Arcade", REWARDS, "minigames.arcade.enabled", "Reward Arcade matches automatically."),
                Entry.number(20, Material.PLAYER_HEAD, "Arcade: players needed", REWARDS, "minigames.arcade.min-players", 1, 1, 100,
                        "Smaller matches pay nothing."),
                Entry.number(21, Material.CLOCK, "Arcade: shortest match (s)", REWARDS, "minigames.arcade.min-match-seconds", 5, 0, 3600,
                        "Shorter matches pay nothing."));
        return new SettingsMenu(plugin, viewer, 4, "<dark_purple>Minigame rewards", entries, () -> economy(plugin, viewer), menu ->
                menu.button(4, Menu.icon(Material.PAPER, "<gold>Status", "<gray>Arcade: <white>" + plugin.arcadeStatus(),
                        "<gray>Rewards paid: <white>" + plugin.minigames().rewardedCount(),
                        "<gray>Duplicates refused: <white>" + plugin.minigames().duplicateCount(), "",
                        "<gray>Per-game amounts: rewards.yml", "<gray>under minigames.games.<game>"), null));
    }

    // ---------------------------------------------------------------- 4. quests

    public static Menu quests(BlackMarketPlugin plugin, Player viewer, int[] page) {
        List<Entry> entries = List.of(
                Entry.number(45, Material.SUNFLOWER, "Daily quests per day", QUESTS, "settings.daily-active", 1, 0, 14,
                        "How many daily quests are active.\n0 = all enabled ones."),
                Entry.number(46, Material.NETHER_STAR, "Weekly quests per week", QUESTS, "settings.weekly-active", 1, 0, 14,
                        "How many weekly quests are active.\n0 = all enabled ones."),
                Entry.bool(47, Material.GOLD_BLOCK, "Count towards daily limit", QUESTS, "settings.count-towards-daily-cap",
                        "Quest rewards use up the daily\nearning limit."),
                Entry.bool(48, Material.SPAWNER, "Ignore farm mobs", QUESTS, "settings.ignore-farm-mobs",
                        "Mobs from spawners and eggs give\nno quest progress."));
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>Quests", entries, () -> rewards(plugin, viewer), menu -> {
            List<QuestDefinition> all = plugin.quests().definitions();
            int pages = Math.max(1, (all.size() + 35) / 36);
            page[0] = Math.max(0, Math.min(page[0], pages - 1));
            for (int i = 0; i < 36; i++) {
                int index = page[0] * 36 + i;
                if (index >= all.size()) {
                    break;
                }
                QuestDefinition q = all.get(index);
                boolean activeNow = plugin.quests().active(q.period()).contains(q);
                menu.button(i, Menu.icon(q.enabled() ? q.icon() : Material.GRAY_DYE, (q.enabled() ? "<green>" : "<red>") + q.name(), List.of(
                        "<gray>" + q.description(), "<gray>Id: <white>" + q.id(), "<gray>Type: <white>" + q.type() + " <gray>" + q.period(),
                        "<gray>Goal: <white>" + Text.number(q.amount()) + (q.targets().isEmpty() ? "" : " <gray>of " + String.join(", ", q.targets())),
                        "<gray>Reward: <gold>" + Text.number(q.reward()), "<gray>Active now: " + (activeNow ? "<green>yes" : "<gray>no"), "",
                        "<yellow>Left-click <gray>enable or disable", "<yellow>Right-click <gray>type reward and goal")), e -> {
                            if (e.getClick().isRightClick()) {
                                plugin.prompts().ask(viewer, "Type: <reward> <goal>, for example 25 64", text -> {
                                    String[] parts = text.trim().split("\\s+");
                                    try {
                                        long reward = Long.parseLong(parts[0]);
                                        int goal = parts.length > 1 ? Integer.parseInt(parts[1]) : q.amount();
                                        if (reward < 0 || reward > 1_000_000 || goal < 1 || goal > 1_000_000) {
                                            throw new NumberFormatException();
                                        }
                                        report(plugin, viewer, plugin.setConfig(QUESTS, "quests." + q.id() + ".reward", reward));
                                        report(plugin, viewer, plugin.setConfig(QUESTS, "quests." + q.id() + ".amount", goal));
                                    } catch (RuntimeException ex) {
                                        say(plugin, viewer, "<red>Type two whole numbers: reward 0-1000000 and goal 1-1000000.");
                                    }
                                    quests(plugin, viewer, page).open(viewer);
                                });
                            } else {
                                report(plugin, viewer, plugin.setConfig(QUESTS, "quests." + q.id() + ".enabled", !q.enabled()));
                                menu.refresh();
                            }
                        });
            }
            if (page[0] > 0) {
                menu.button(36, Menu.icon(Material.ARROW, "<yellow>Previous page"), e -> {
                    page[0]--;
                    menu.refresh();
                });
            }
            if (page[0] < pages - 1) {
                menu.button(44, Menu.icon(Material.ARROW, "<yellow>Next page"), e -> {
                    page[0]++;
                    menu.refresh();
                });
            }
            menu.button(53, Menu.icon(Material.BOOK, "<gold>New quests", "<gray>Add new quests in quests.yml,", "<gray>then use /blackmarket admin reload.",
                    "<gray>Everything else is edited here."), null);
        });
    }

    // ---------------------------------------------------------------- 5. npc

    public static Menu npc(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = List.of(
                Entry.text(10, Material.NAME_TAG, "Merchant name", CONFIG, "merchant.name", "MiniMessage format."),
                Entry.text(11, Material.PLAYER_HEAD, "Skin (FancyNpcs)", CONFIG, "merchant.skin", "A player name or skin URL.\nType 'none' for the default."),
                Entry.choice(12, Material.VILLAGER_SPAWN_EGG, "Mob without FancyNpcs", CONFIG, "merchant.fallback-entity",
                        List.of("WANDERING_TRADER", "VILLAGER", "WITCH", "PILLAGER", "PIGLIN", "ZOMBIE_VILLAGER", "ALLAY"),
                        "Used when FancyNpcs is not installed."),
                Entry.bool(13, Material.ENDER_EYE, "Look at players", CONFIG, "merchant.turn-to-player", "FancyNpcs only."),
                Entry.bool(14, Material.OAK_SIGN, "Hologram", CONFIG, "merchant.hologram.enabled", "Text above the merchant."),
                Entry.number(15, Material.CLOCK, "Hologram refresh (s)", CONFIG, "merchant.hologram.update-seconds", 1, 1, 60,
                        "How often the countdown updates."),
                Entry.decimal(16, Material.LADDER, "Hologram height", CONFIG, "merchant.hologram.height", 0.1, 1, 6, "Blocks above the ground."),
                Entry.bool(19, Material.BLAZE_POWDER, "Particles", CONFIG, "merchant.effects.particles", "Only shown when players are near."),
                Entry.choice(20, Material.GLOWSTONE_DUST, "Particle type", CONFIG, "merchant.effects.particle",
                        List.of("WITCH", "PORTAL", "SMOKE", "SOUL_FIRE_FLAME", "ENCHANT", "END_ROD", "DRAGON_BREATH", "SCULK_SOUL"), ""),
                Entry.number(21, Material.GUNPOWDER, "Particles per second", CONFIG, "merchant.effects.particle-count", 1, 0, 40, ""),
                Entry.number(22, Material.NOTE_BLOCK, "Sound every (s)", CONFIG, "merchant.effects.ambient-interval-seconds", 1, 0, 120,
                        "0 = no ambient sound."),
                Entry.text(23, Material.JUKEBOX, "Ambient sound", CONFIG, "merchant.effects.ambient-sound", "A sound key such as\nminecraft:block.portal.ambient"),
                Entry.bool(24, Material.LIGHTNING_ROD, "Lightning on arrival", CONFIG, "merchant.effects.spawn-lightning",
                        "Harmless effect. Can be seen from far away."),
                Entry.bool(25, Material.BARREL, "Decorations", CONFIG, "merchant.decorations.enabled",
                        "Display-only props around the merchant.\nNo blocks are placed in the world."),
                Entry.choice(26, Material.TINTED_GLASS, "Hologram background", CONFIG, "merchant.hologram.background",
                        List.of("none", "soft", "default"), "none: no box behind the text.\nsoft: a faint dark glass.\ndefault: Minecraft's grey box."));
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>NPC Settings", entries, () -> marketControl(plugin, viewer), menu ->
                menu.button(4, Menu.icon(Material.ARMOR_STAND, "<gold>In use", "<gray>Merchant: <white>" + plugin.presenter().bodyKind(),
                        "<gray>Hologram: <white>" + plugin.presenter().labelKind(), "", "<gray>Changes apply to the next market.",
                        "<gray>Hologram lines, sizes and decorations:", "<gray>config.yml, section merchant."), null));
    }

    // ---------------------------------------------------------------- 6. map

    public static Menu map(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = List.of(
                Entry.bool(10, Material.FILLED_MAP, "Show zone on the live map", MAP, "enabled", "Turns the squaremap search zone on or off."),
                Entry.color(11, Material.PURPLE_DYE, "Fill colour", MAP, "style.fill-color", "Inside of the circle."),
                Entry.decimal(12, Material.GLASS, "Fill transparency", MAP, "style.fill-opacity", 0.05, 0, 1, "0 = invisible, 1 = solid."),
                Entry.color(13, Material.RED_DYE, "Border colour", MAP, "style.stroke-color", "Edge of the circle."),
                Entry.decimal(14, Material.GLASS_PANE, "Border transparency", MAP, "style.stroke-opacity", 0.05, 0, 1, "0 = invisible, 1 = solid."),
                Entry.number(15, Material.STICK, "Border width", MAP, "style.stroke-weight", 1, 0, 12, "Pixels."),
                Entry.choice(16, Material.SPYGLASS, "Show the exact place", MAP, "reveal-exact-location",
                        List.of("NEVER", "FINAL_MINUTES", "AFTER_DISCOVERY"),
                        "NEVER: the map never shows it.\nFINAL_MINUTES: in the last minutes.\nAFTER_DISCOVERY: once a player found it."),
                Entry.decimal(19, Material.CLOCK, "Final minutes", MAP, "reveal-final-minutes", 1, 0, 60, "Used by FINAL_MINUTES."),
                Entry.bool(20, Material.BELL, "Announce zone changes", MAP, "announce-zone-changes", "Chat line when the zone shrinks."),
                Entry.bool(21, Material.ENDER_EYE, "Layer hidden by default", MAP, "layer.default-hidden",
                        "Players must tick the layer on the map."),
                Entry.text(22, Material.OAK_SIGN, "Layer name", MAP, "layer.label", "Shown in the map's layer list."),
                Entry.decimal(23, Material.TARGET, "Smallest centre offset", MAP, "randomization.min-center-offset", 0.05, 0, 0.9,
                        "The merchant is at least this share of\nthe radius away from the circle centre."),
                Entry.decimal(24, Material.TARGET, "Largest centre offset", MAP, "randomization.max-center-offset", 0.05, 0.05, 0.98,
                        "The merchant is at most this share of\nthe radius away from the circle centre."),
                Entry.number(25, Material.CLOCK, "Tooltip refresh (s)", MAP, "tooltip.refresh-seconds", 30, 0, 3600,
                        "How often the time in the tooltip\nis updated. 0 = never."));
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>Map Integration", entries, () -> marketControl(plugin, viewer), menu -> {
            List<String> status = new ArrayList<>();
            status.add("<gray>Map plugin: <white>" + plugin.map().describe());
            status.add("<gray>Zone shown: <white>" + (plugin.map().shown() == null ? "no" : "yes"));
            status.add("<gray>Updates sent: <white>" + plugin.map().publishes());
            if (plugin.map().lastError() != null) {
                status.add("<red>Last problem: <gray>" + shorten(plugin.map().lastError()));
            }
            for (String p : plugin.map().settings().problems()) {
                status.add("<red>" + shorten(p));
            }
            menu.button(4, Menu.icon(Material.PAPER, "<gold>Status", status), null);
            menu.button(30, Menu.icon(Material.CARTOGRAPHY_TABLE, "<gold>Search zone stages", stageLore(plugin)),
                    e -> stages(plugin, viewer).open(viewer));
            menu.button(32, Menu.icon(Material.SPYGLASS, "<gold>Preview on the map", "<gray>Draws all stages around <white>your",
                    "<white>position<gray> on a separate layer for", "<gray>" + plugin.map().settings().previewSeconds() + " seconds.",
                    "<gray>It never uses a real market."), e -> {
                        Location l = viewer.getLocation();
                        boolean ok = plugin.map().preview(l.getWorld().getName(), l.getX(), l.getZ(), null, plugin.random(), plugin.time().now());
                        say(plugin, viewer, ok ? "<green>Preview is on the live map (layer 'staff preview')."
                                : "<red>No preview: the map plugin is missing or this world is not on the map.");
                    });
        });
    }

    private static List<String> stageLore(BlackMarketPlugin plugin) {
        List<String> lore = new ArrayList<>();
        int i = 1;
        for (ZoneStage stage : plugin.map().settings().stages()) {
            lore.add("<gray>" + (i++) + ". from minute <white>" + trim(stage.startSeconds() / 60.0) + "<gray>: radius <white>"
                    + Text.number(Math.round(stage.radius())));
        }
        lore.add("");
        lore.add("<yellow>Click to edit");
        return lore;
    }

    private static String trim(double v) {
        return v == Math.rint(v) ? Long.toString((long) v) : Double.toString(Math.round(v * 100) / 100.0);
    }

    /** Edits the shrink stages. A list that breaks the rules is refused and nothing is saved. */
    public static Menu stages(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 4, "<dark_purple>Search zone stages", List.of(), () -> map(plugin, viewer), menu -> {
            List<ZoneStage> stages = plugin.map().settings().stages();
            for (int i = 0; i < stages.size() && i < 14; i++) {
                int index = i;
                ZoneStage stage = stages.get(i);
                menu.button(10 + i + (i >= 7 ? 2 : 0), Menu.icon(Material.FILLED_MAP, "<gold>Stage " + (i + 1),
                        "<gray>Starts at minute: <white>" + trim(stage.startSeconds() / 60.0),
                        "<gray>Radius: <white>" + Text.number(Math.round(stage.radius())) + " blocks", "",
                        "<yellow>Left-click <gray>type minute and radius", i == 0 ? "<gray>The first stage always starts at 0"
                                : "<yellow>Right-click <gray>remove this stage"), e -> {
                                    if (e.getClick().isRightClick()) {
                                        if (index > 0) {
                                            List<ZoneStage> copy = new ArrayList<>(stages);
                                            copy.remove(index);
                                            saveStages(plugin, viewer, copy);
                                            menu.refresh();
                                        }
                                        return;
                                    }
                                    plugin.prompts().ask(viewer, "Stage " + (index + 1) + ": type <minute> <radius>, for example 10 1000", text -> {
                                        ZoneStage parsed = parseStage(text, index == 0);
                                        if (parsed == null) {
                                            say(plugin, viewer, "<red>Type two numbers: the minute and the radius.");
                                        } else {
                                            List<ZoneStage> copy = new ArrayList<>(stages);
                                            copy.set(index, parsed);
                                            saveStages(plugin, viewer, copy);
                                        }
                                        stages(plugin, viewer).open(viewer);
                                    });
                                });
            }
            menu.button(30, Menu.icon(Material.LIME_DYE, "<green>Add a stage", "<gray>Type its minute and radius."), e ->
                    plugin.prompts().ask(viewer, "New stage: type <minute> <radius>, for example 27 100", text -> {
                        ZoneStage parsed = parseStage(text, false);
                        if (parsed == null) {
                            say(plugin, viewer, "<red>Type two numbers: the minute and the radius.");
                        } else {
                            List<ZoneStage> copy = new ArrayList<>(stages);
                            copy.add(parsed);
                            copy.sort(Comparator.comparingInt(ZoneStage::startSeconds));
                            saveStages(plugin, viewer, copy);
                        }
                        stages(plugin, viewer).open(viewer);
                    }));
            menu.button(32, Menu.icon(Material.PAPER, "<gold>Reset to the defaults", "<gray>0 min: 2,000   10 min: 1,000",
                    "<gray>20 min: 450   25 min: 200"), e -> {
                        saveStages(plugin, viewer, ZoneStage.defaults());
                        menu.refresh();
                    });
            menu.button(4, Menu.icon(Material.BOOK, "<gold>Rules", "<gray>Each stage starts later and is", "<gray>smaller than the one before.",
                    "<gray>Every circle contains the merchant", "<gray>and lies inside the previous circle.",
                    "<gray>Changes apply to the next market."), null);
        });
    }

    private static ZoneStage parseStage(String text, boolean first) {
        String[] parts = text.trim().replace(",", ".").split("\\s+");
        try {
            if (first && parts.length == 1) {
                return new ZoneStage(0, Double.parseDouble(parts[0]));
            }
            if (parts.length != 2) {
                return null;
            }
            return new ZoneStage(first ? 0 : (int) Math.round(Double.parseDouble(parts[0]) * 60), Double.parseDouble(parts[1]));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static void saveStages(BlackMarketPlugin plugin, Player viewer, List<ZoneStage> stages) {
        List<String> problems = ZoneStage.validate(stages);
        if (!problems.isEmpty()) {
            say(plugin, viewer, "<red>Not saved: <gray><problems>", "problems", String.join("; ", problems));
            return;
        }
        List<Map<String, Object>> raw = new ArrayList<>();
        for (ZoneStage stage : stages) {
            Map<String, Object> m = new LinkedHashMap<>();
            double minutes = stage.startSeconds() / 60.0;
            m.put("at-minutes", minutes == Math.rint(minutes) ? (Object) (long) minutes : (Object) minutes);
            m.put("radius", stage.radius() == Math.rint(stage.radius()) ? (Object) (long) stage.radius() : (Object) stage.radius());
            raw.add(m);
        }
        String error = plugin.setConfig(MAP, "stages", raw);
        say(plugin, viewer, error == null ? "<green>Stages saved. They apply to the next market." : "<red><error>", "error", String.valueOf(error));
    }

    // ---------------------------------------------------------------- 7. announcements

    public static Menu announcements(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = List.of(
                Entry.bool(10, Material.PAPER, "Chat messages", CONFIG, "announcements.chat", ""),
                Entry.bool(11, Material.OAK_SIGN, "Action bar", CONFIG, "announcements.actionbar", "Also show above the hotbar."),
                Entry.bool(12, Material.DRAGON_HEAD, "Boss bar", CONFIG, "announcements.bossbar", "A bar with radius and time left\nwhile a market is open."),
                Entry.text(13, Material.NOTE_BLOCK, "Sound", CONFIG, "announcements.sound", "A sound key, or 'none'."),
                Entry.decimal(14, Material.CLOCK, "Pause between lines (s)", CONFIG, "announcements.min-gap-seconds", 1, 0, 60,
                        "Black Market lines are at least\nthis far apart."),
                Entry.decimal(15, Material.SHEARS, "Repeat block (s)", CONFIG, "announcements.duplicate-seconds", 5, 0, 600,
                        "The same line is not repeated\nwithin this time."),
                Entry.number(16, Material.HOPPER, "Waiting lines", CONFIG, "announcements.max-queue", 1, 1, 50, "More than this: the least important\nline is dropped."));
        return new SettingsMenu(plugin, viewer, 4, "<dark_purple>Announcements", entries, () -> marketControl(plugin, viewer), menu -> {
            menu.button(4, Menu.icon(Material.BOOK, "<gold>Status", "<gray>Sent: <white>" + plugin.announcer().sent(),
                    "<gray>Held back: <white>" + plugin.announcer().suppressed(), "<gray>Waiting: <white>" + plugin.announcer().queued(), "",
                    "<gray>Only Black Market lines are managed.", "<gray>Other plugins' chat is never touched.", "<gray>Texts: messages.yml"), null);
        });
    }

    // ---------------------------------------------------------------- 8. location

    public static Menu location(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = List.of(
                Entry.number(10, Material.REPEATER, "Search attempts", CONFIG, "location.max-attempts", 10, 1, 500, "Places tried before the event is\npostponed."),
                Entry.number(11, Material.GRASS_BLOCK, "Market size", CONFIG, "location.footprint-radius", 1, 1, 8, "Blocks around the merchant that must\nbe free and safe."),
                Entry.number(12, Material.LADDER, "Headroom", CONFIG, "location.headroom", 1, 2, 16, "Free blocks above the ground."),
                Entry.number(13, Material.COBBLESTONE_STAIRS, "Allowed height difference", CONFIG, "location.max-height-difference", 1, 0, 8, ""),
                Entry.number(14, Material.DEEPSLATE, "Lowest ground (Y)", CONFIG, "location.min-y", 5, -64, 320, ""),
                Entry.number(15, Material.SNOW_BLOCK, "Highest ground (Y)", CONFIG, "location.max-y", 5, -64, 320, ""),
                Entry.bool(16, Material.SUNFLOWER, "Open sky required", CONFIG, "location.require-sky", "No caves, overhangs or tree cover."),
                Entry.number(19, Material.OAK_FENCE, "Distance to claims", CONFIG, "location.claim-buffer-blocks", 8, 0, 256,
                        "Blocks kept free between the market\nand claimed or protected land."),
                Entry.number(20, Material.RED_BED, "Distance to spawn", CONFIG, "location.min-distance-from-spawn", 50, 0, 100_000, ""),
                Entry.number(21, Material.PLAYER_HEAD, "Distance to players", CONFIG, "location.min-distance-from-players", 50, 0, 10_000,
                        "0 = no rule."),
                Entry.bool(22, Material.BARRIER, "Stay inside world border", CONFIG, "location.use-world-border", ""),
                Entry.number(23, Material.IRON_BARS, "Border margin", CONFIG, "location.border-margin", 16, 0, 10_000, "Blocks kept free at the border."),
                Entry.bool(24, Material.STONE, "May generate new chunks", CONFIG, "location.generate-chunks",
                        "OFF (recommended): only existing\nterrain is used."));
        return new SettingsMenu(plugin, viewer, 5, "<dark_purple>Location Settings", entries, () -> marketControl(plugin, viewer), menu -> {
            var s = plugin.locationSettings();
            menu.button(4, Menu.icon(Material.BOOK, "<gold>Now", "<gray>Worlds: <white>" + String.join(", ", s.worlds()),
                    "<gray>Fixed area: <white>" + (s.bounds().isEmpty() ? "none (world border only)" : s.bounds().toString()),
                    "<gray>Forbidden zones: <white>" + s.exclusions().size(),
                    "<gray>Last search: <white>" + (plugin.finder().last() == null ? "none yet" : shorten(plugin.finder().last().summary()))), null);
            menu.button(28, Menu.icon(Material.GRASS_BLOCK, "<gold>Worlds", "<gray>Now: <white>" + String.join(", ", s.worlds()), "",
                    "<yellow>Click to type world names, comma separated"), e -> plugin.prompts().ask(viewer, "World names, separated by commas", text -> {
                        List<String> worlds = new ArrayList<>();
                        for (String part : text.split(",")) {
                            if (Bukkit.getWorld(part.trim()) != null) {
                                worlds.add(part.trim());
                            }
                        }
                        if (worlds.isEmpty()) {
                            say(plugin, viewer, "<red>None of these worlds is loaded.");
                        } else {
                            report(plugin, viewer, plugin.setConfig(CONFIG, "location.worlds", worlds));
                        }
                        location(plugin, viewer).open(viewer);
                    }));
            menu.button(29, Menu.icon(Material.MAP, "<gold>Fixed area for this world", "<gray>The market only appears inside it.", "",
                    "<yellow>Click to type: minX maxX minZ maxZ", "<yellow>or 'none' to remove it"), e -> plugin.prompts().ask(viewer,
                    "Area for " + viewer.getWorld().getName() + ": minX maxX minZ maxZ (or none)", text -> {
                        String base = "location.bounds." + viewer.getWorld().getName();
                        if (text.equalsIgnoreCase("none")) {
                            report(plugin, viewer, plugin.setConfig(CONFIG, base, null));
                        } else {
                            try {
                                String[] p = text.trim().split("\\s+");
                                int minX = Integer.parseInt(p[0]);
                                int maxX = Integer.parseInt(p[1]);
                                int minZ = Integer.parseInt(p[2]);
                                int maxZ = Integer.parseInt(p[3]);
                                if (minX >= maxX || minZ >= maxZ) {
                                    throw new NumberFormatException();
                                }
                                Map<String, Object> area = new LinkedHashMap<>();
                                area.put("min-x", minX);
                                area.put("max-x", maxX);
                                area.put("min-z", minZ);
                                area.put("max-z", maxZ);
                                report(plugin, viewer, plugin.setConfig(CONFIG, base, area));
                            } catch (RuntimeException ex) {
                                say(plugin, viewer, "<red>Type four whole numbers: minX maxX minZ maxZ.");
                            }
                        }
                        location(plugin, viewer).open(viewer);
                    }));
            menu.button(30, Menu.icon(Material.RED_BANNER, "<gold>Forbid the area around me", "<gray>The market never appears there.", "",
                    "<yellow>Click to type: <name> <radius>"), e -> plugin.prompts().ask(viewer, "Forbidden zone: <name> <radius>", text -> {
                        String[] p = text.trim().split("\\s+");
                        try {
                            int radius = Integer.parseInt(p[1]);
                            if (!p[0].matches("[A-Za-z0-9_-]{1,24}") || radius < 1 || radius > 100_000) {
                                throw new NumberFormatException();
                            }
                            List<Map<?, ?>> list = new ArrayList<>(plugin.configs().main().getMapList("location.exclusions"));
                            Map<String, Object> zone = new LinkedHashMap<>();
                            zone.put("name", p[0]);
                            zone.put("world", viewer.getWorld().getName());
                            zone.put("x", viewer.getLocation().getBlockX());
                            zone.put("z", viewer.getLocation().getBlockZ());
                            zone.put("radius", radius);
                            list.add(zone);
                            report(plugin, viewer, plugin.setConfig(CONFIG, "location.exclusions", list));
                            say(plugin, viewer, "<green>Forbidden zone '<name>' added.", "name", p[0]);
                        } catch (RuntimeException ex) {
                            say(plugin, viewer, "<red>Type a name and a radius, for example: spawn 500");
                        }
                        location(plugin, viewer).open(viewer);
                    }));
            menu.button(31, Menu.icon(Material.WHITE_BANNER, "<red>Remove all forbidden zones", "<gray>Now: <white>" + s.exclusions().size()),
                    e -> confirm(plugin, viewer, "Remove all forbidden zones?", () -> report(plugin, viewer,
                            plugin.setConfig(CONFIG, "location.exclusions", new ArrayList<>())), location(plugin, viewer)).open(viewer));
            menu.button(33, Menu.icon(Material.SPYGLASS, "<green>Find a safe place (test)", "<gray>Runs the real search and tells",
                    "<gray>only you the result. No market starts.", "<gray>Needs blackmarket.admin.location"), e -> {
                        if (!viewer.hasPermission("blackmarket.admin.location")) {
                            say(plugin, viewer, "<red>You need blackmarket.admin.location.");
                            return;
                        }
                        viewer.closeInventory();
                        say(plugin, viewer, "<gray>Searching...");
                        plugin.finder().find().thenAccept(result -> {
                            if (!result.success()) {
                                say(plugin, viewer, "<red><summary>", "summary", result.summary());
                                plugin.finder().explain(result).forEach(line -> viewer.sendMessage(Text.mm("<gray>- <line>", "line", line)));
                                return;
                            }
                            LocationFinder.Found f = result.found();
                            viewer.sendMessage(plugin.messages().format("<prefix><green>Safe place: <white><world> <x> <y> <z></white> <gray>(<attempts> attempts, <ms> ms) <yellow>[click for a teleport command]",
                                    "world", f.world().getName(), "x", f.x(), "y", f.y(), "z", f.z(), "attempts", result.attempts(), "ms", result.millis())
                                    .clickEvent(ClickEvent.suggestCommand("/minecraft:execute in " + f.world().getKey() + " run tp @s " + f.x() + " " + f.y() + " " + f.z())));
                        });
                    });
            menu.button(35, Menu.icon(Material.SNOW_BLOCK, "<gold>Spawn spread", "<gray>Biome weights (snowy, frozen, ice),",
                    "<gray>weighted areas, recent markets,", "<gray>spawn preview and history."), e -> spawnSpread(plugin, viewer).open(viewer));
            menu.button(34, Menu.icon(Material.COMPASS, "<green>Check where I stand", "<gray>Shows what the search sees here: stored",
                    "<gray>chunks, heights, blocks and the verdict."), e -> {
                Location l = viewer.getLocation();
                viewer.closeInventory();
                // the full report: world, generator, stored chunks, heightmaps, blocks and the verdict
                plugin.finder().inspect(l.getWorld(), l.getBlockX(), l.getBlockZ()).thenAccept(lines -> {
                    say(plugin, viewer, "<gray>Terrain where you stand:");
                    lines.forEach(line -> viewer.sendMessage(Text.mm("<gray>- <line>", "line", line)));
                });
            });
        });
    }

    // ---------------------------------------------------------------- 8b. spreading markets over the map

    private static final String W = "location.spawn-weights.";

    public static Menu spawnSpread(BlackMarketPlugin plugin, Player viewer) {
        List<Entry> entries = List.of(
                Entry.decimal(10, Material.SNOWBALL, "Snowy biomes", CONFIG, W + "snowy-biomes", 0.05, 0, 100,
                        "Weight of biomes whose name matches\nthe snowy patterns. 1 = normal, 0 = never."),
                Entry.decimal(11, Material.PACKED_ICE, "Frozen biomes", CONFIG, W + "frozen-biomes", 0.05, 0, 100,
                        "Weight of biomes whose name matches\nthe frozen patterns."),
                Entry.decimal(12, Material.SNOW_BLOCK, "Snow or ice on the ground", CONFIG, W + "ice-covered-ground", 0.05, 0, 100,
                        "Weight when the ground itself is snow\nor ice, whatever the biome is called.\nCatches maps without snowy biome names."),
                Entry.decimal(13, Material.GRASS_BLOCK, "All other biomes", CONFIG, W + "other-biomes", 0.05, 0, 100, "Normally 1."),
                Entry.decimal(14, Material.POWDER_SNOW_BUCKET, "Snow share that counts", CONFIG, W + "ice-covered-share", 0.05, 0.05, 1,
                        "Share of the market area that must be\nsnow or ice to count as covered."),
                Entry.decimal(16, Material.HOPPER, "Places to choose from", CONFIG, "location.selection.pool-weight", 0.5, 0.5, 100,
                        "Places are collected until their\nweights add up to this (2 = two\nordinary places), then one is drawn."),
                Entry.number(19, Material.BOOK, "Recent markets remembered", CONFIG, "location.recent-locations.remember", 1, 0, 100,
                        "How many past markets new ones\nkeep away from. Survives restarts."),
                Entry.number(20, Material.COMPASS, "Distance to recent markets", CONFIG, "location.recent-locations.min-distance", 100, 0,
                        1_000_000, "Blocks. Closer places get the weight below."),
                Entry.decimal(21, Material.CLOCK, "Weight near recent markets", CONFIG, "location.recent-locations.weight", 0.05, 0, 100,
                        "0 = never within that distance."),
                Entry.number(22, Material.CHEST, "Most safe places per search", CONFIG, "location.selection.max-candidates", 1, 1, 32,
                        "Upper limit of the work per search."),
                Entry.choice(23, Material.REPEATER, "When only low weights are found", CONFIG, "location.selection.fallback",
                        List.of("ACCEPT", "POSTPONE"), "ACCEPT: choose among them anyway.\nPOSTPONE: try again later, then accept."),
                Entry.decimal(24, Material.FEATHER, "Low weight means below", CONFIG, "location.selection.fallback-min-weight", 0.05, 0, 100, ""),
                Entry.number(25, Material.REPEATER, "Postpone at most", CONFIG, "location.selection.max-postpones", 1, 0, 20,
                        "Times in a row; then the market opens."));
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>Spawn spread", entries, () -> location(plugin, viewer), menu -> {
            var w = plugin.locationSettings().weights();
            List<String> lore = new ArrayList<>();
            lore.add("<gray>weight = climate x areas x recent");
            lore.add("<gray>Snowy names: <white>" + w.snowyPatterns());
            lore.add("<gray>Frozen names: <white>" + w.frozenPatterns());
            lore.add("<gray>Biome rules: <white>" + w.overrides().size() + "<gray>, weighted areas: <white>" + w.areas().size());
            lore.add("<gray>Recent markets known: <white>" + plugin.finder().recent().size());
            menu.button(4, Menu.icon(Material.KNOWLEDGE_BOOK, "<gold>How places are chosen", lore), null);
            menu.button(37, Menu.icon(Material.MAP, "<gold>Weighted areas", "<gray>Rectangles with their own weight,", "<gray>for example a continent.",
                    "<gray>Now: <white>" + w.areas().size()), e -> weightedAreas(plugin, viewer).open(viewer));
            menu.button(38, Menu.icon(Material.NAME_TAG, "<gold>Biome rules", "<gray>Your own weight for single biomes", "<gray>or name patterns.",
                    "<gray>Now: <white>" + w.overrides().size()), e -> biomeRules(plugin, viewer).open(viewer));
            menu.button(40, Menu.icon(Material.SPYGLASS, "<green>Weight of where I stand", "<gray>Biome, ground, rule and weight."), e -> {
                Location l = viewer.getLocation();
                viewer.closeInventory();
                plugin.finder().inspect(l.getWorld(), l.getBlockX(), l.getBlockZ()).thenAccept(lines -> {
                    say(plugin, viewer, "<gray>Terrain where you stand:");
                    lines.forEach(line -> viewer.sendMessage(Text.mm("<gray>- <line>", "line", line)));
                });
            });
            menu.button(41, Menu.icon(Material.ENDER_EYE, "<green>Spawn preview", "<gray>Runs 10 searches and shows where", "<gray>markets would go,"
                    + " by rule and by band.", "<gray>No market is opened.", "<gray>Needs blackmarket.admin.location"), e -> {
                if (!viewer.hasPermission("blackmarket.admin.location")) {
                    say(plugin, viewer, "<red>You need blackmarket.admin.location.");
                    return;
                }
                viewer.closeInventory();
                say(plugin, viewer, "<gray>Running 10 searches...");
                plugin.finder().sample(10).thenAccept(lines -> lines.forEach(line -> viewer.sendMessage(Text.mm("<gray>- <line>", "line", line))));
            });
            menu.button(42, Menu.icon(Material.WRITABLE_BOOK, "<green>Where the last markets were", "<gray>With biome and weight."), e -> {
                viewer.closeInventory();
                viewer.performCommand("blackmarket admin history 10");
            });
        });
    }

    public static Menu weightedAreas(BlackMarketPlugin plugin, Player viewer) {
        String path = "location.weighted-areas";
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>Weighted areas", List.of(), () -> spawnSpread(plugin, viewer), menu -> {
            List<Map<?, ?>> raw = new ArrayList<>(plugin.configs().main().getMapList(path));
            for (int i = 0; i < raw.size() && i < 36; i++) {
                int index = i;
                Map<?, ?> a = raw.get(i);
                menu.button(i, Menu.icon(Material.FILLED_MAP, "<gold>" + a.get("name"), "<gray>World: <white>" + a.get("world"),
                        "<gray>x <white>" + a.get("min-x") + ".." + a.get("max-x") + "<gray>, z <white>" + a.get("min-z") + ".." + a.get("max-z"),
                        "<gray>Weight: <white>" + a.get("weight"), "", "<yellow>Left-click <gray>type a new weight", "<yellow>Right-click <gray>remove"),
                        e -> {
                            if (e.getClick().isRightClick()) {
                                confirm(plugin, viewer, "Remove the area '" + a.get("name") + "'?", () -> {
                                    List<Map<?, ?>> copy = new ArrayList<>(plugin.configs().main().getMapList(path));
                                    if (index < copy.size()) {
                                        copy.remove(index);
                                    }
                                    report(plugin, viewer, plugin.setConfig(CONFIG, path, copy));
                                }, weightedAreas(plugin, viewer)).open(viewer);
                                return;
                            }
                            plugin.prompts().ask(viewer, "New weight for '" + a.get("name") + "' (0 = never, 1 = normal)", text -> {
                                Double v = weightOf(text);
                                if (v == null) {
                                    say(plugin, viewer, "<red>Type a number from 0 to 100.");
                                } else {
                                    List<Map<?, ?>> copy = new ArrayList<>(plugin.configs().main().getMapList(path));
                                    if (index < copy.size()) {
                                        Map<String, Object> changed = new LinkedHashMap<>();
                                        copy.get(index).forEach((k, val) -> changed.put(String.valueOf(k), val));
                                        changed.put("weight", v);
                                        copy.set(index, changed);
                                        report(plugin, viewer, plugin.setConfig(CONFIG, path, copy));
                                    }
                                }
                                weightedAreas(plugin, viewer).open(viewer);
                            });
                        });
            }
            menu.button(45, Menu.icon(Material.LIME_DYE, "<green>Add an area by coordinates", "<gray>Type: name minX maxX minZ maxZ weight",
                    "<gray>in your current world. Use coordinates", "<gray>you checked on the map (F3), not guesses."), e ->
                    plugin.prompts().ask(viewer, "name minX maxX minZ maxZ weight", text -> {
                        String[] p = text.trim().split("\\s+");
                        try {
                            Double v = weightOf(p[5]);
                            int minX = Integer.parseInt(p[1]);
                            int maxX = Integer.parseInt(p[2]);
                            int minZ = Integer.parseInt(p[3]);
                            int maxZ = Integer.parseInt(p[4]);
                            if (!p[0].matches("[A-Za-z0-9_-]{1,24}") || v == null || minX >= maxX || minZ >= maxZ) {
                                throw new IllegalArgumentException();
                            }
                            addArea(plugin, viewer, p[0], minX, maxX, minZ, maxZ, v);
                        } catch (RuntimeException ex) {
                            say(plugin, viewer, "<red>Type six values: name min-x max-x min-z max-z weight, for example: icecap -500 500 2000 2400 0.05");
                        }
                        weightedAreas(plugin, viewer).open(viewer);
                    }));
            menu.button(46, Menu.icon(Material.BLUE_ICE, "<green>Everything south of me", "<gray>An area from your z position to the", "<gray>south edge,"
                    + " the whole width of the world.", "<gray>Type: name weight", "<red>Stand on the real coast first."), e ->
                    plugin.prompts().ask(viewer, "name weight (everything with z above " + viewer.getLocation().getBlockZ() + ")", text -> {
                        band(plugin, viewer, text, viewer.getLocation().getBlockZ(), 30_000_000);
                        weightedAreas(plugin, viewer).open(viewer);
                    }));
            menu.button(47, Menu.icon(Material.PACKED_ICE, "<green>Everything north of me", "<gray>An area from the north edge to your z.",
                    "<gray>Type: name weight"), e ->
                    plugin.prompts().ask(viewer, "name weight (everything with z below " + viewer.getLocation().getBlockZ() + ")", text -> {
                        band(plugin, viewer, text, -30_000_000, viewer.getLocation().getBlockZ());
                        weightedAreas(plugin, viewer).open(viewer);
                    }));
        });
    }

    private static Double weightOf(String text) {
        try {
            double v = Double.parseDouble(text.trim().replace(',', '.'));
            return v >= 0 && v <= 100 ? v : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static void band(BlackMarketPlugin plugin, Player viewer, String text, int minZ, int maxZ) {
        String[] p = text.trim().split("\\s+");
        Double v = p.length == 2 ? weightOf(p[1]) : null;
        if (v == null || !p[0].matches("[A-Za-z0-9_-]{1,24}") || minZ >= maxZ) {
            say(plugin, viewer, "<red>Type a name and a weight, for example: antarctica 0.05");
            return;
        }
        addArea(plugin, viewer, p[0], -30_000_000, 30_000_000, minZ, maxZ, v);
    }

    private static void addArea(BlackMarketPlugin plugin, Player viewer, String name, int minX, int maxX, int minZ, int maxZ, double weight) {
        List<Map<?, ?>> list = new ArrayList<>(plugin.configs().main().getMapList("location.weighted-areas"));
        Map<String, Object> area = new LinkedHashMap<>();
        area.put("name", name);
        area.put("world", viewer.getWorld().getName());
        area.put("min-x", minX);
        area.put("max-x", maxX);
        area.put("min-z", minZ);
        area.put("max-z", maxZ);
        area.put("weight", weight);
        list.add(area);
        String error = plugin.setConfig(CONFIG, "location.weighted-areas", list);
        say(plugin, viewer, error == null ? "<green>Area '<name>' added: x <x1>..<x2>, z <z1>..<z2>, weight <w>." : "<red><error>", "name", name,
                "x1", minX, "x2", maxX, "z1", minZ, "z2", maxZ, "w", weight, "error", String.valueOf(error));
    }

    public static Menu biomeRules(BlackMarketPlugin plugin, Player viewer) {
        String base = W + "biomes";
        return new SettingsMenu(plugin, viewer, 6, "<dark_purple>Biome rules", List.of(), () -> spawnSpread(plugin, viewer), menu -> {
            var section = plugin.configs().main().getConfigurationSection(base);
            List<String> keys = section == null ? List.of() : new ArrayList<>(section.getKeys(false));
            for (int i = 0; i < keys.size() && i < 36; i++) {
                String key = keys.get(i);
                double weight = section.getDouble(key);
                menu.button(i, Menu.icon(Material.NAME_TAG, "<gold>" + key, "<gray>Weight: <white>" + weight, "",
                        "<yellow>Left-click <gray>type a new weight", "<yellow>Right-click <gray>remove"), e -> {
                            if (e.getClick().isRightClick()) {
                                report(plugin, viewer, plugin.setConfig(CONFIG, base + "." + key, null));
                                menu.refresh();
                                return;
                            }
                            plugin.prompts().ask(viewer, "New weight for " + key + " (0 = never, 1 = normal)", text -> {
                                Double v = weightOf(text);
                                if (v == null) {
                                    say(plugin, viewer, "<red>Type a number from 0 to 100.");
                                } else {
                                    report(plugin, viewer, plugin.setConfig(CONFIG, base + "." + key, v));
                                }
                                biomeRules(plugin, viewer).open(viewer);
                            });
                        });
            }
            menu.button(45, Menu.icon(Material.LIME_DYE, "<green>Add a rule", "<gray>Type: pattern weight", "<gray>for example: *glacier* 0.05",
                    "<gray>or: minecraft:ice_spikes 0"), e -> plugin.prompts().ask(viewer, "pattern weight", text -> {
                        String[] p = text.trim().split("\\s+");
                        Double v = p.length == 2 ? weightOf(p[1]) : null;
                        if (v == null || BiomePattern.of(p[0]) == null || p[0].contains(".")) {
                            say(plugin, viewer, "<red>Type a biome pattern (letters, digits, _ - : *) and a weight from 0 to 100.");
                        } else {
                            report(plugin, viewer, plugin.setConfig(CONFIG, base + "." + p[0].toLowerCase(Locale.ROOT), v));
                        }
                        biomeRules(plugin, viewer).open(viewer);
                    }));
            String here = viewer.getWorld().getBiome(viewer.getLocation()).key().asString();
            menu.button(46, Menu.icon(Material.GRASS_BLOCK, "<green>A rule for the biome where I stand", "<gray>Biome here: <white>" + here,
                    "<gray>Type the weight."), e -> plugin.prompts().ask(viewer, "Weight for " + here + " (0 = never, 1 = normal)", text -> {
                        Double v = weightOf(text);
                        if (v == null) {
                            say(plugin, viewer, "<red>Type a number from 0 to 100.");
                        } else {
                            report(plugin, viewer, plugin.setConfig(CONFIG, base + "." + here, v));
                        }
                        biomeRules(plugin, viewer).open(viewer);
                    }));
        });
    }

    // ---------------------------------------------------------------- 9. integration status

    public static Menu status(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 4, "<dark_purple>Integration Status", List.of(), () -> advanced(plugin, viewer), menu -> {
            int slot = 10;
            for (IntegrationInfo info : plugin.integrationStatus()) {
                Material icon = info.hooked() ? Material.LIME_CONCRETE : info.installed() ? Material.YELLOW_CONCRETE : Material.GRAY_CONCRETE;
                List<String> lore = new ArrayList<>();
                lore.add("<gray>Installed: " + (info.installed() ? "<green>yes <gray>(" + info.version() + ")" : "<red>no"));
                lore.add("<gray>Connected: " + (info.hooked() ? "<green>yes" : "<red>no"));
                for (String line : info.note().split("\n")) {
                    if (!line.isBlank()) {
                        lore.add("<gray>" + shorten(line));
                    }
                }
                menu.button(slot, Menu.icon(icon, "<gold>" + info.name(), lore), null);
                slot += slot % 9 == 7 ? 3 : 1;
                if (slot > 25) {
                    break;
                }
            }
        });
    }

    // ---------------------------------------------------------------- 10. diagnostics

    public static Menu diagnostics(BlackMarketPlugin plugin, Player viewer) {
        return new SettingsMenu(plugin, viewer, 4, "<dark_purple>Diagnostics", List.of(), () -> advanced(plugin, viewer), menu -> {
            List<String> lines = plugin.diagnosticLines();
            int half = (lines.size() + 1) / 2;
            menu.button(11, Menu.icon(Material.BOOK, "<gold>State", lines.subList(0, half)), null);
            menu.button(12, Menu.icon(Material.BOOK, "<gold>State (continued)", lines.subList(half, lines.size())), null);
            menu.button(14, Menu.icon(Material.REDSTONE, "<green>Run the self-test", "<gray>Checks storage, item saving, zone maths",
                    "<gray>and the live map on this server.", "<gray>Changes nothing players can see."), e -> {
                        viewer.closeInventory();
                        plugin.selfTest(viewer);
                    });
            menu.button(15, Menu.icon(Material.COMPARATOR, "<yellow>Reload files", "<gray>Reads all .yml files again.",
                    "<gray>A running market keeps running."), e -> {
                        List<String> problems = plugin.reloadAll();
                        say(plugin, viewer, problems.isEmpty() ? "<green>Reloaded." : "<red>Reloaded with problems:");
                        problems.forEach(p -> say(plugin, viewer, "<gray>- <problem>", "problem", p));
                        menu.refresh();
                    });
            menu.button(16, Menu.icon(Material.CLOCK, "<yellow>Refresh"), e -> menu.refresh());
        });
    }
}
