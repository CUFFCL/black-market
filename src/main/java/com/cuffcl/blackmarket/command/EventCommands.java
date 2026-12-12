package com.cuffcl.blackmarket.command;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.auction.Arena;
import com.cuffcl.blackmarket.auction.ArenaImport;
import com.cuffcl.blackmarket.auction.AuctionService;
import com.cuffcl.blackmarket.auction.AuctionStore;
import com.cuffcl.blackmarket.auction.CinematicUpgrade;
import com.cuffcl.blackmarket.config.Messages;
import com.cuffcl.blackmarket.gui.EventMenus;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * The 1.0.3 commands (the tracker was removed in 1.0.8): {@code /blackmarket auction ...},
 * {@code /blackmarket setup ...} and {@code /blackmarket admin auction ...}.
 */
final class EventCommands {
    static final List<String> AUCTION = List.of("join", "leave", "info", "bid", "skip", "intro", "effects");
    static final List<String> SETUP = List.of("world", "centre", "radius", "audience", "auctioneer", "photographer", "extra", "display",
            "camera", "entrance", "exit", "spectator", "safereturn", "save", "preview", "test", "validate", "enable", "disable", "status", "import", "repair", "cinematic");
    static final List<String> ADMIN_AUCTION = List.of("start", "cancel", "schedule", "history", "items", "additem");

    private final BlackMarketPlugin plugin;

    EventCommands(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    private Messages m() {
        return plugin.messages();
    }

    private void say(CommandSender to, String template, Object... kv) {
        to.sendMessage(m().format("<prefix>" + template, kv));
    }

    // ---------------------------------------------------------------- /blackmarket auction

    void auction(CommandSender sender, String[] args) {
        AuctionService a = plugin.auction();
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "info";
        if (!sender.hasPermission("blackmarket.auction")) {
            m().send(sender, "general.no-permission");
            return;
        }
        if (sub.equals("info")) {
            a.info(sender);
            return;
        }
        if (!(sender instanceof Player p)) {
            m().send(sender, "general.players-only");
            return;
        }
        switch (sub) {
            case "join" -> a.join(p);
            case "leave" -> a.leave(p);
            case "skip" -> a.skip(p);
            case "bid" -> {
                if (args.length > 2) {
                    AuctionStore.Lot lot = a.currentLot();
                    try {
                        long amount = Long.parseLong(args[2].replace(",", ""));
                        a.bid(p, amount, lot == null ? 0 : lot.highBid());
                    } catch (NumberFormatException e) {
                        say(p, "<red>Usage: /blackmarket auction bid [amount]");
                    }
                } else {
                    a.openMenu(p);
                }
            }
            case "intro" -> a.preferences(p, args.length > 2 && args[2].equalsIgnoreCase("off"), null);
            case "effects" -> a.preferences(p, null, args.length > 2 && args[2].equalsIgnoreCase("low"));
            default -> say(p, "<gray>Usage: /blackmarket auction [join|leave|info|bid [amount]|skip|intro on|off|effects low|normal]");
        }
    }

    // ---------------------------------------------------------------- /blackmarket admin auction

    void adminAuction(CommandSender sender, String[] args) {
        if (!sender.hasPermission("blackmarket.admin.auction")) {
            m().send(sender, "general.no-permission");
            return;
        }
        AuctionService a = plugin.auction();
        String sub = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "help";
        switch (sub) {
            case "start" -> {
                List<Integer> ids = null;
                if (args.length > 3) {
                    ids = new ArrayList<>();
                    for (int i = 3; i < args.length; i++) {
                        try {
                            ids.add(Integer.parseInt(args[i]));
                        } catch (NumberFormatException ignored) {
                            // skip
                        }
                    }
                }
                a.begin(sender, ids).thenAccept(error -> say(sender, error == null ? "<green>The auction is open for joining."
                        : "<red>No auction: <gray><reason>", "reason", error == null ? "" : error));
            }
            case "cancel" -> {
                if (!a.running()) {
                    say(sender, "<gray>No auction is running.");
                } else {
                    a.cancel("ADMIN");
                    say(sender, "<green>The auction was cancelled; held bids are refunded.");
                }
            }
            case "schedule" -> {
                try {
                    double minutes = Double.parseDouble(args[3]);
                    if (minutes < 0 || minutes > 100_000) {
                        throw new NumberFormatException();
                    }
                    a.scheduleAt(minutes == 0 ? 0 : plugin.time().now() + Math.round(minutes * 60_000));
                    say(sender, minutes == 0 ? "<green>No automatic auction is planned." : "<green>Next automatic auction in <time>"
                            + " (needs schedule.auto: true).", "time", Text.duration(Math.round(minutes * 60)));
                } catch (RuntimeException e) {
                    say(sender, "<red>Usage: /blackmarket admin auction schedule <minutes>");
                }
            }
            case "history" -> {
                int n = 10;
                try {
                    n = args.length > 3 ? Math.max(1, Math.min(50, Integer.parseInt(args[3]))) : 10;
                } catch (NumberFormatException ignored) {
                    // default
                }
                a.history(n).thenAccept(list -> {
                    if (list.isEmpty()) {
                        tell(sender, "<gray>No auctions yet.");
                    }
                    for (AuctionStore.Lot l : list) {
                        tell(sender, "<gray>" + l.id() + " | " + l.state() + " | item " + l.itemId() + " | " + l.bids() + " bids | "
                                + (l.highBidder() == null ? "no winner" : l.highName() + " " + Text.number(l.highBid())));
                    }
                });
            }
            case "items" -> a.items().refresh().thenAccept(list -> {
                if (list.isEmpty()) {
                    tell(sender, "<gray>No auction items. Hold an item and use /blackmarket admin auction additem <start> <raise> [rarity]");
                }
                for (AuctionStore.Item i : list) {
                    tell(sender, "<gray>#" + i.id() + " " + i.rarity() + " start " + i.startPrice() + " raise " + i.increment()
                            + (i.enabled() ? "" : " (disabled)") + (i.repeatable() ? " repeatable" : "") + ", sold " + i.soldCount() + "x");
                }
            });
            case "additem" -> {
                if (!(sender instanceof Player p)) {
                    m().send(sender, "general.players-only");
                    return;
                }
                ItemStack hand = p.getInventory().getItemInMainHand();
                if (hand.getType().isAir()) {
                    say(p, "<red>Hold the item you want to auction.");
                    return;
                }
                try {
                    long start = Long.parseLong(args[3]);
                    long raise = Long.parseLong(args[4]);
                    ShopItem.Rarity rarity = args.length > 5 ? ShopItem.Rarity.valueOf(args[5].toUpperCase(Locale.ROOT)) : ShopItem.Rarity.LEGENDARY;
                    if (start < 1 || raise < 1 || start > ShopItem.MAX_PRICE || raise > ShopItem.MAX_PRICE) {
                        throw new IllegalArgumentException();
                    }
                    a.items().add(hand, rarity, start, raise).thenAccept(item -> say(p, "<green>Auction item #<id> added (an exact copy; your item"
                            + " stays with you).", "id", item.id()));
                } catch (RuntimeException e) {
                    say(p, "<red>Usage: /blackmarket admin auction additem <start price> <minimum raise> [rarity]");
                }
            }
            default -> say(sender, "<gray>Usage: /blackmarket admin auction start [item ids]|cancel|schedule <minutes>|history [n]|items|additem");
        }
    }

    private void tell(CommandSender sender, String line) {
        sender.sendMessage(Text.mm(line));
        if (sender instanceof RemoteConsoleCommandSender) {
            plugin.getLogger().info(Text.plain(Text.mm(line)));
        }
    }

    // ---------------------------------------------------------------- /blackmarket setup

    void setup(CommandSender sender, String[] args) {
        if (!sender.hasPermission("blackmarket.admin.auction")) {
            m().send(sender, "general.no-permission");
            return;
        }
        AuctionService a = plugin.auction();
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        if (sub.isEmpty() || sub.equals("status")) {
            if (sub.isEmpty() && sender instanceof Player p) {
                EventMenus.arena(plugin, p).open(p);
                return;
            }
            status(sender);
            return;
        }
        if (sub.equals("validate")) {
            a.validateBlocks().thenAccept(problems -> {
                if (problems.isEmpty()) {
                    tell(sender, "<green>The arena is valid. Enable it with /blackmarket setup enable.");
                } else {
                    tell(sender, "<red>The arena is not ready:");
                    problems.forEach(p -> tell(sender, "<gray>- " + p.replace("<", "(").replace(">", ")")));
                }
                a.checkCinematic().thenAccept(notes -> {
                    if (!notes.isEmpty()) {
                        tell(sender, "<yellow>Cinematic notes (the introduction still plays):");
                        notes.forEach(n -> tell(sender, "<gray>- " + n.replace("<", "(").replace(">", ")")));
                    }
                });
            });
            return;
        }
        if (sub.equals("cinematic")) {
            cinematic(sender, a, args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "status");
            return;
        }
        if (sub.equals("enable") || sub.equals("disable")) {
            boolean on = sub.equals("enable");
            if (on && !a.arenaProblems().isEmpty()) {
                say(sender, "<red>Fix these first: <gray><p>", "p", String.join("; ", a.arenaProblems()));
                return;
            }
            set(sender, "arena.enabled", on);
            return;
        }
        if (sub.equals("import")) {
            // the world keeps its own spelling: Multiverse world names may have capitals ("here" = where you stand)
            String world = args.length > 3 ? args[3] : null;
            if ("here".equalsIgnoreCase(world)) {
                world = sender instanceof Player pl ? pl.getWorld().getName() : null;
            }
            ArenaImport.Result r = ArenaImport.run(plugin,
                    args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "", world);
            if (r.error() != null) {
                tell(sender, "<red>No import: <gray>" + r.error().replace("<", "(").replace(">", ")"));
            } else {
                tell(sender, "<green>Arena imported. Now: /blackmarket setup safereturn (outside the arena world), validate, preview, test, enable.");
            }
            r.notes().forEach(n -> tell(sender, "<gray>- " + n.replace("<", "(").replace(">", ")")));
            return;
        }
        if (sub.equals("repair")) {
            String mode = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "preview";
            if (!List.of("preview", "confirm", "undo").contains(mode)) {
                say(sender, "<gray>Usage: /blackmarket setup repair [confirm|undo]");
                return;
            }
            a.repairSeating(mode).whenComplete((lines, error) -> {
                if (error != null) {
                    tell(sender, "<red>The repair failed: <gray>" + String.valueOf(error.getMessage()).replace("<", "(").replace(">", ")"));
                    return;
                }
                lines.forEach(l -> tell(sender, "<gray>" + l.replace("<", "(").replace(">", ")")));
                if (!"preview".equals(mode)) {
                    plugin.getLogger().info("Seating repair (" + mode + ") by " + sender.getName() + ": " + lines.get(lines.size() - 1));
                }
            });
            return;
        }
        if (sub.equals("save")) {
            List<String> problems = plugin.reloadAll();
            say(sender, "<green>Arena saved (every position is saved as soon as you set it) and reloaded.");
            problems.forEach(p -> say(sender, "<gray>- <p>", "p", p));
            status(sender);
            return;
        }
        if (!(sender instanceof Player p)) {
            m().send(sender, "general.players-only");
            return;
        }
        Location here = p.getLocation();
        String point = Arena.Point.of(here).serialize();
        String option = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "";
        if (!sub.equals("world") && !sub.equals("safereturn") && !sub.equals("preview") && !sub.equals("test")
                && !here.getWorld().getName().equalsIgnoreCase(a.arena().world())) {
            say(p, "<red>Stand in the auction world ('<w>') first, or set it with /blackmarket setup world.", "w", a.arena().world());
            return;
        }
        switch (sub) {
            case "world" -> set(p, "arena.world", here.getWorld().getName());
            case "centre", "center" -> set(p, "arena.centre", point);
            case "radius" -> {
                try {
                    set(p, "arena.radius", Math.max(8, Math.min(512, Integer.parseInt(option))));
                } catch (NumberFormatException e) {
                    say(p, "<red>Usage: /blackmarket setup radius <blocks>");
                }
            }
            case "auctioneer" -> set(p, "arena.auctioneer", point);
            case "display" -> set(p, "arena.display", point);
            case "entrance" -> set(p, "arena.entrance", point);
            case "exit" -> set(p, "arena.exit", point);
            case "spectator" -> set(p, "arena.spectator", point);
            case "safereturn" -> {
                if (here.getWorld().getName().equalsIgnoreCase(a.arena().world())) {
                    say(p, "<red>The safe return must be outside the auction world.");
                    return;
                }
                set(p, "arena.safe-return", here.getWorld().getName() + " " + point);
            }
            case "audience" -> list(p, "arena.audience", option, point, 128);
            case "photographer" -> list(p, "arena.photographers", option, point, 6);
            case "camera" -> list(p, "arena.cameras", option, point, 12);
            case "extra" -> {
                if (option.equals("clear")) {
                    set(p, "arena.extras", List.of());
                } else if (List.of("guard", "guest", "assistant").contains(option)) {
                    list(p, "arena.extras", "add", option + " " + point, 12);
                } else {
                    say(p, "<red>Usage: /blackmarket setup extra guard|guest|assistant|clear");
                }
            }
            case "preview" -> a.preview(p);
            case "test" -> {
                if (option.equals("stop") || option.equals("abort")) {
                    say(p, a.abortTest() ? "<gray>Stopping the cinematic test..." : "<gray>No cinematic test is running.");
                    return;
                }
                ItemStack hand = p.getInventory().getItemInMainHand();
                ItemStack shown = hand.getType().isAir() ? new ItemStack(Material.NETHER_STAR) : hand.clone();
                String error = a.testCinematic(p, shown);
                say(p, error == null ? "<gray>Cinematic test for you only: you are seated, the introduction plays, the item is revealed and the"
                        + " bidding opens (no lots, no bids, no money). <click:run_command:'/blackmarket setup test stop'><hover:show_text:'<gray>Stop the"
                        + " test now'><#4fd6e8>[Stop the test]</#4fd6e8></hover></click>"
                        : "<red>No test: <gray><e>", "e", error == null ? "" : error);
            }
            default -> say(p, "<gray>Usage: /blackmarket setup " + String.join("|", SETUP));
        }
    }

    /** /blackmarket setup cinematic [status|check|apply|undo] */
    private void cinematic(CommandSender sender, AuctionService a, String mode) {
        switch (mode) {
            case "apply", "undo" -> {
                if (a.running()) {
                    tell(sender, "<red>Not during an auction or a test.");
                    return;
                }
                CinematicUpgrade.Outcome o = mode.equals("apply") ? CinematicUpgrade.apply(plugin, a.arena()) : CinematicUpgrade.undo(plugin);
                if (o.changed()) {
                    List<String> problems = plugin.reloadAll();
                    tell(sender, "<green>Cinematic: <gray>" + o.message().replace("<", "(").replace(">", ")"));
                    problems.forEach(p -> tell(sender, "<gray>- " + p.replace("<", "(").replace(">", ")")));
                    plugin.getLogger().info("Cinematic " + mode + " by " + sender.getName() + ": " + o.message());
                } else {
                    tell(sender, "<red>Nothing changed: <gray>" + String.valueOf(o.message()).replace("<", "(").replace(">", ")"));
                }
            }
            case "check" -> a.checkCinematic().thenAccept(notes -> {
                if (notes.isEmpty()) {
                    tell(sender, "<green>The cinematic camera path is clear: no overlaps, no rushed moves, nothing in the way.");
                } else {
                    tell(sender, "<yellow>Cinematic notes (the introduction still plays):");
                    notes.forEach(n -> tell(sender, "<gray>- " + n.replace("<", "(").replace(">", ")")));
                }
            });
            default -> {
                var t = a.timeline();
                tell(sender, "<gray>Cinematic: <white>" + CinematicUpgrade.status(plugin, a.arena()) + "</white>, "
                        + String.format(Locale.ROOT, "%.1f", t.length() / 20.0) + " seconds, " + t.cameraSteps().size() + " camera steps, pacing "
                        + plugin.configs().auction().getDouble("cinematic.pacing", 1.0) + ".");
                tell(sender, "<gray>/blackmarket setup cinematic check | apply (the " + CinematicUpgrade.VERSION + " cinematic, auction.yml is backed up first) | undo");
            }
        }
    }

    private void list(Player p, String path, String option, String value, int max) {
        List<String> current = new ArrayList<>(plugin.configs().auction().getStringList(path));
        switch (option) {
            case "add" -> {
                if (current.size() >= max) {
                    say(p, "<red>At most <n> positions here.", "n", max);
                    return;
                }
                current.add(value);
                set(p, path, current);
            }
            case "clear" -> set(p, path, List.of());
            case "remove" -> {
                if (!current.isEmpty()) {
                    current.remove(current.size() - 1);
                }
                set(p, path, current);
            }
            default -> say(p, "<gray>Usage: ... add | remove (the last one) | clear. Now <n> set.", "n", current.size());
        }
    }

    private void set(CommandSender sender, String path, Object value) {
        String error = plugin.setConfig("auction.yml", path, value);
        if (error != null) {
            say(sender, "<red><e>", "e", error);
            return;
        }
        plugin.auction().configure();
        say(sender, "<green>Saved <white><path></white>.", "path", path);
        if (!plugin.auction().arenaProblems().isEmpty()) {
            say(sender, "<gray>Still to do: <p>", "p", plugin.auction().arenaProblems().get(0));
        }
    }

    private void status(CommandSender sender) {
        AuctionService a = plugin.auction();
        Arena arena = a.arena();
        tell(sender, "<dark_purple><bold>Auction arena</bold> <gray>(" + (arena.enabled() ? "<green>enabled" : "<red>disabled") + "<gray>)");
        tell(sender, "<gray>World: <white>" + (arena.world().isBlank() ? "-" : arena.world()) + "<gray>, radius " + (int) arena.radius());
        tell(sender, "<gray>Audience spots " + arena.audience().size() + ", photographers " + arena.photographers().size() + ", cameras "
                + arena.cameras().size() + ", extra NPCs " + arena.extras().size());
        tell(sender, "<gray>Auctioneer " + set(arena.auctioneer()) + ", display " + set(arena.display()) + ", entrance " + set(arena.entrance())
                + ", centre " + set(arena.centre()));
        if (a.arenaProblems().isEmpty()) {
            tell(sender, "<green>No problems found.");
        } else {
            a.arenaProblems().forEach(p -> tell(sender, "<red>- <gray>" + p.replace("<", "(").replace(">", ")")));
        }
        tell(sender, "<gray>Inventories: " + a.inventoryGroups().state() + " <dark_gray>" + a.inventoryGroups().detail());
    }

    private static String set(Arena.Point p) {
        return p == null ? "<red>missing<gray>" : "<green>set<gray>";
    }
}
