package com.cuffcl.blackmarket.command;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.config.Messages;
import com.cuffcl.blackmarket.gui.AdminMenus;
import com.cuffcl.blackmarket.gui.QuestMenu;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.market.WhenReport;
import com.cuffcl.blackmarket.util.Text;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

/** {@code /blackmarket} (alias {@code /bm}). */
public final class BlackMarketCommand implements TabExecutor {
    private final BlackMarketPlugin plugin;
    private final EventCommands events;

    public BlackMarketCommand(BlackMarketPlugin plugin) {
        this.plugin = plugin;
        this.events = new EventCommands(plugin);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Messages m = plugin.messages();
        String sub = args.length == 0 ? "info" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "info", "status" -> info(sender);
            case "when", "next" -> {
                if (sender.hasPermission("blackmarket.when")) {
                    when(sender).forEach(sender::sendMessage);
                } else {
                    m.send(sender, "general.no-permission");
                }
            }
            case "help" -> {
                m.rawList("help.player").forEach(line -> sender.sendMessage(m.format(line)));
                if (sender.hasPermission("blackmarket.admin")) {
                    m.rawList("help.admin").forEach(line -> sender.sendMessage(m.format(line)));
                }
            }
            case "quests", "quest" -> {
                if (!(sender instanceof Player player)) {
                    m.send(sender, "general.players-only");
                } else if (!player.hasPermission("blackmarket.quests")) {
                    m.send(sender, "general.no-permission");
                } else {
                    new QuestMenu(plugin, player).open(player);
                }
            }
            case "balance", "bal", "money" -> {
                if (sender instanceof Player player) {
                    m.send(sender, "money.balance", "amount", Text.number(plugin.money().cached(player.getUniqueId())), "currency", m.currency());
                } else {
                    m.send(sender, "general.players-only");
                }
            }
            case "claim" -> {
                if (!(sender instanceof Player player)) {
                    m.send(sender, "general.players-only");
                    break;
                }
                plugin.shop().deliverPending(player).thenAccept(counts -> {
                    if (counts[0] == 0 && counts[1] == 0) {
                        m.send(player, "shop.claim.nothing");
                    } else {
                        m.send(player, counts[1] == 0 ? "shop.claim.delivered" : "shop.claim.still-waiting", "delivered", counts[0],
                                "waiting", counts[1]);
                    }
                });
            }
            case "notify" -> {
                if (!(sender instanceof Player player)) {
                    m.send(sender, "general.players-only");
                    break;
                }
                boolean off = args.length > 1 ? args[1].equalsIgnoreCase("off") : !plugin.announcer().optedOut(player.getUniqueId());
                plugin.announcer().optOut(player.getUniqueId(), off);
                m.send(player, off ? "general.notify-off" : "general.notify-on");
            }
            case "admin" -> admin(sender, args);
            case "auction", "auctions" -> events.auction(sender, args);
            case "setup" -> events.setup(sender, args);
            default -> m.send(sender, "general.unknown-command");
        }
        return true;
    }

    private void info(CommandSender sender) {
        Messages m = plugin.messages();
        long now = plugin.time().now();
        MarketEvent event = plugin.market().active() ? plugin.market().current() : null;
        if (event != null) {
            m.send(sender, "market.info-active", "radius", Text.number(Math.round(event.plan().zone(event.phase()).circle().radius())),
                    "time", Text.duration(event.remainingSeconds(now)));
            m.send(sender, "market.info-find");
            String url = plugin.configs().main().getString("map-url", "");
            if (!url.isBlank()) {
                m.send(sender, "market.info-map", "url", url);
            }
        } else if (plugin.market().nextSpawnAt() > 0 && plugin.configs().main().getBoolean("market.show-next-spawn", false)) {
            m.send(sender, "market.info-next", "time", Text.duration((plugin.market().nextSpawnAt() - now) / 1000));
        } else {
            m.send(sender, "market.info-inactive");
        }
    }

    /** The lines of /blackmarket when. Public so the same text can be tested and reused. */
    public List<Component> when(CommandSender sender) {
        Messages m = plugin.messages();
        long now = plugin.time().now();
        int online = Bukkit.getOnlinePlayers().size();
        WhenReport.Report report = WhenReport.of(plugin.market().whenState(online), now);
        // players only ever see a countdown: no clock time, date or time zone (an international server)
        String in = report.at() <= 0 ? "" : WhenReport.countdown(report.at(), now);
        Object[] kv = {"in", in, "players", plugin.configs().main().getInt("market.min-players", 1), "online", online};
        List<Component> lines = new ArrayList<>();
        switch (report.kind()) {
            case OPEN -> {
                lines.add(countdownLine(m, "when.open", kv));
                lines.add(m.get("when.open-find", kv));
            }
            case CLOSING -> lines.add(m.get("when.closing", kv));
            case PREPARING -> lines.add(m.get("when.preparing", kv));
            case WAITING_FOR_PLAYERS -> lines.add(m.get("when.waiting", kv));
            case AUTO_OFF -> lines.add(m.get("when.none-auto-off", kv));
            case NOT_SCHEDULED -> lines.add(m.get("when.none", kv));
            case SCHEDULED -> {
                lines.add(countdownLine(m, "when.next", kv));
                if (report.retry()) {
                    lines.add(m.get("when.retry", kv));
                }
                if (report.byStaff()) {
                    lines.add(m.get("when.by-staff", kv));
                }
                List<String> reasons = new ArrayList<>();
                for (WhenReport.Condition condition : report.conditions()) {
                    if (condition == WhenReport.Condition.PLAYERS) {
                        reasons.add(m.raw("when.reason-players").replace("<players>", String.valueOf(kv[3])));
                    } else {
                        double chance = plugin.configs().main().getDouble("market.spawn-chance", 1.0);
                        reasons.add(m.raw("when.reason-chance").replace("<chance>", Long.toString(Math.round(chance * 100))));
                    }
                }
                if (!reasons.isEmpty()) {
                    lines.add(m.get("when.not-guaranteed", "reasons", String.join(m.raw("when.separator"), reasons)));
                }
                lines.add(m.get("when.scheduled-find", kv));
            }
        }
        // nobody, staff included, gets a clock time, date or time zone here (since 1.0.5): only the countdown
        return lines;
    }

    private boolean warnedOldWhen;

    /**
     * A countdown line. A line edited in an earlier version may still ask for a clock time ({@code <when>},
     * {@code <zone>}); players must never see one, so such a line is replaced by this version's default.
     */
    private Component countdownLine(Messages m, String key, Object[] kv) {
        String line = m.raw(key);
        if (line.contains("<when>") || line.contains("<zone>")) {
            if (!warnedOldWhen) {
                warnedOldWhen = true;
                plugin.getLogger().warning("messages.yml " + key + " shows a clock time (<when>/<zone>); players only see a countdown since"
                        + " 1.0.3, so the default text is used. Use <in> for the countdown.");
            }
            line = m.defaultRaw(key);
        }
        return m.format(line, kv);
    }

    /**
     * A reply that arrives after the command returned. A remote console (RCON, a panel) no longer receives
     * such a reply, so it is also written to the server log for it.
     */
    private void tell(CommandSender sender, Component line) {
        sender.sendMessage(line);
        if (sender instanceof RemoteConsoleCommandSender) {
            plugin.getLogger().info(Text.plain(line));
        }
    }

    private boolean need(CommandSender sender, String permission) {
        if (sender.hasPermission(permission)) {
            return true;
        }
        plugin.messages().send(sender, "general.no-permission");
        return false;
    }

    private void admin(CommandSender sender, String[] args) {
        Messages m = plugin.messages();
        if (!need(sender, "blackmarket.admin")) {
            return;
        }
        if (args.length == 1) {
            if (sender instanceof Player player) {
                AdminMenus.main(plugin, player).open(player);
            } else {
                m.rawList("help.admin").forEach(line -> sender.sendMessage(m.format(line)));
            }
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "spawn" -> {
                if (!need(sender, "blackmarket.admin.market")) {
                    return;
                }
                Location fixed = null;
                String tier = null;
                for (int i = 2; i < args.length; i++) {
                    if (args[i].equalsIgnoreCase("here")) {
                        if (!(sender instanceof Player player)) {
                            m.send(sender, "general.players-only");
                            return;
                        }
                        fixed = player.getLocation();
                    } else {
                        tier = args[i].toLowerCase(Locale.ROOT);
                    }
                }
                sender.sendMessage(m.format("<prefix><gray>" + (fixed == null ? "Looking for a safe place..." : "Opening a market at your position...")));
                plugin.market().spawn(fixed, tier).thenAccept(error -> sender.sendMessage(error == null
                        ? m.format("<prefix><green>The Black Market is open.")
                        : m.format("<prefix><red>No market: <gray><reason>", "reason", error)));
            }
            case "auction" -> events.adminAuction(sender, args);
            case "despawn", "close" -> {
                if (need(sender, "blackmarket.admin.market")) {
                    sender.sendMessage(m.format(plugin.market().close("ADMIN") ? "<prefix><green>The market is closing."
                            : "<prefix><gray>No market is active."));
                }
            }
            case "schedule" -> {
                if (!need(sender, "blackmarket.admin.market")) {
                    return;
                }
                double minutes;
                try {
                    minutes = args.length > 2 ? Double.parseDouble(args[2]) : -1;
                } catch (NumberFormatException e) {
                    minutes = -1;
                }
                if (minutes < 0 || minutes > 100_000) {
                    sender.sendMessage(m.format("<prefix><red>Usage: /blackmarket admin schedule <minutes>"));
                    return;
                }
                if (plugin.market().state().busy()) {
                    sender.sendMessage(m.format("<prefix><gray>A market is already running."));
                    return;
                }
                plugin.market().schedule(Math.round(minutes * 60_000), true);
                sender.sendMessage(m.format("<prefix><green>Next market in <time>.", "time", Text.duration(Math.round(minutes * 60))));
            }
            case "reload" -> {
                if (need(sender, "blackmarket.admin.debug")) {
                    List<String> problems = plugin.reloadAll();
                    sender.sendMessage(m.format(problems.isEmpty() ? "<prefix><green>Reloaded." : "<prefix><red>Reloaded with problems:"));
                    problems.forEach(p -> sender.sendMessage(m.format("<gray>- <problem>", "problem", p)));
                }
            }
            case "status" -> {
                if (need(sender, "blackmarket.admin.debug")) {
                    plugin.diagnosticLines().forEach(line -> sender.sendMessage(Text.mm(line)));
                    plugin.performance().lines().forEach(line -> sender.sendMessage(Text.mm("<gray>" + line.replace("<", "(").replace(">", ")"))));
                    plugin.auction().diagnostics().forEach(line -> sender.sendMessage(Text.mm("<gray>" + line.replace("<", "(").replace(">", ")"))));
                    sender.sendMessage(Text.mm("<gray>" + plugin.transfers().stats()));
                    sender.sendMessage(Text.mm("<gray>Plugin tasks scheduled: " + plugin.auction().activeTasks() + ", arrival cinematics " + plugin.arrival().played() + " (skipped "
                            + plugin.arrival().skipped() + "), first finder rewards " + plugin.firstFinder().paidCount()));
                    plugin.integrationStatus().forEach(i -> sender.sendMessage(Text.mm("<gray>" + i.name() + ": "
                            + (i.hooked() ? "<green>connected" : i.installed() ? "<yellow>installed, not connected" : "<dark_gray>not installed")
                            + " <gray><note>", "note", i.installed() ? i.version() + " " + i.note().replace('\n', ' ') : "")));
                }
            }
            case "selftest" -> {
                if (need(sender, "blackmarket.admin.debug")) {
                    plugin.selfTest(sender);
                }
            }
            case "where" -> {
                if (sender instanceof Player player) {
                    AdminMenus.where(plugin, player);
                } else if (need(sender, "blackmarket.admin.location")) {
                    MarketEvent e = plugin.market().current();
                    sender.sendMessage(e == null ? "No market is active." : "Merchant: " + e.world() + " " + e.x() + " " + e.y() + " " + e.z());
                }
            }
            case "preview" -> {
                if (!need(sender, "blackmarket.admin.map")) {
                    return;
                }
                if (!(sender instanceof Player player)) {
                    m.send(sender, "general.players-only");
                    return;
                }
                Location l = player.getLocation();
                boolean ok = plugin.map().preview(l.getWorld().getName(), l.getX(), l.getZ(), null, plugin.random(), plugin.time().now());
                sender.sendMessage(m.format(ok ? "<prefix><green>Preview is on the live map for a short time."
                        : "<prefix><red>No preview: the map plugin is missing or this world is not on the map."));
            }
            case "terrain" -> {
                // what the location search sees at one position: world, generator, stored chunks, heightmaps, blocks, verdict
                if (!need(sender, "blackmarket.admin.location")) {
                    return;
                }
                World world;
                int x;
                int z;
                try {
                    if (args.length >= 5) {
                        world = Bukkit.getWorld(args[2]);
                        x = Integer.parseInt(args[3]);
                        z = Integer.parseInt(args[4]);
                    } else if (sender instanceof Player player) {
                        world = player.getWorld();
                        x = player.getLocation().getBlockX();
                        z = player.getLocation().getBlockZ();
                    } else {
                        sender.sendMessage(m.format("<prefix><red>Usage: /blackmarket admin terrain <world> <x> <z>"));
                        return;
                    }
                } catch (NumberFormatException e) {
                    sender.sendMessage(m.format("<prefix><red>Usage: /blackmarket admin terrain <world> <x> <z>"));
                    return;
                }
                if (world == null) {
                    List<String> names = new ArrayList<>();
                    Bukkit.getWorlds().forEach(w -> names.add(w.getName()));
                    sender.sendMessage(m.format("<prefix><red>That world is not loaded. Loaded worlds: <gray><worlds>", "worlds", names));
                    return;
                }
                int fx = x;
                int fz = z;
                plugin.finder().inspect(world, x, z).thenAccept(lines -> {
                    tell(sender, m.format("<prefix><gray>Terrain at <white><world> <x> <z></white>:", "world", world.getName(), "x", fx, "z", fz));
                    lines.forEach(line -> tell(sender, Text.mm("<gray>- <line>", "line", line)));
                });
            }
            case "search" -> {
                // runs the real location search without opening a market and explains the result
                if (!need(sender, "blackmarket.admin.location")) {
                    return;
                }
                int runs = 1;
                if (args.length > 2) {
                    try {
                        runs = Math.max(1, Math.min(25, Integer.parseInt(args[2])));
                    } catch (NumberFormatException e) {
                        runs = 1;
                    }
                }
                if (runs == 1) {
                    sender.sendMessage(m.format("<prefix><gray>Searching (no market is opened)..."));
                    plugin.finder().find().thenAccept(result -> {
                        tell(sender, m.format(result.success() ? "<prefix><green><summary>" : "<prefix><red><summary>", "summary", result.summary()));
                        plugin.finder().explain(result).forEach(line -> tell(sender, Text.mm("<gray>- <line>", "line", line)));
                    });
                } else {
                    // a spawn preview: where markets would go, without opening one
                    sender.sendMessage(m.format("<prefix><gray>Running <runs> searches one after another (no market is opened)...", "runs", runs));
                    plugin.finder().sample(runs).thenAccept(lines -> lines.forEach(line -> tell(sender, Text.mm("<gray>- <line>", "line", line))));
                }
            }
            case "history" -> {
                if (!need(sender, "blackmarket.admin.location")) {
                    return;
                }
                int count = 10;
                if (args.length > 2) {
                    try {
                        count = Math.max(1, Math.min(50, Integer.parseInt(args[2])));
                    } catch (NumberFormatException e) {
                        count = 10;
                    }
                }
                ZoneId zone = plugin.time().zone();
                DateTimeFormatter format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
                plugin.market().history(count).thenAccept(list -> {
                    tell(sender, m.format("<prefix><gray>The last <count> markets (newest first):", "count", list.size()));
                    for (var h : list) {
                        String biome = h.biomeOrClue();
                        tell(sender, Text.mm("<gray>- <white><when></white> <world> <x>, <y>, <z> <dark_gray>|</dark_gray> biome <white><biome></white>"
                                + " <dark_gray>|</dark_gray> weight <white><weight></white> <dark_gray>|</dark_gray> <end>",
                                "when", format.format(Instant.ofEpochMilli(h.startedAt()).atZone(zone)), "world", h.world(), "x", h.x(),
                                "y", h.y(), "z", h.z(), "biome", biome == null ? "not recorded" : biome,
                                "weight", h.weight() == null ? "not recorded (before 1.0.2)" : h.weight(),
                                "end", h.endedAt() == null ? "open" : String.valueOf(h.endReason())));
                    }
                });
            }
            case "shop" -> {
                if (need(sender, "blackmarket.admin.shop") && sender instanceof Player player) {
                    if (plugin.market().active()) {
                        plugin.openShopMenu(player);
                    } else {
                        AdminMenus.shopEditor(plugin, player, new int[1]).open(player);
                    }
                }
            }
            default -> m.rawList("help.admin").forEach(line -> sender.sendMessage(m.format(line)));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.addAll(List.of("info", "when", "quests", "balance", "claim", "notify", "help"));
            if (sender.hasPermission("blackmarket.auction")) {
                options.add("auction");
            }
            if (sender.hasPermission("blackmarket.admin")) {
                options.add("admin");
            }
            if (sender.hasPermission("blackmarket.admin.auction")) {
                options.add("setup");
            }
        } else if (args.length == 2 && args[0].equalsIgnoreCase("admin") && sender.hasPermission("blackmarket.admin")) {
            options.addAll(List.of("spawn", "despawn", "schedule", "reload", "status", "selftest", "where", "preview", "shop", "terrain",
                    "search", "history", "auction"));
        } else if (args.length == 2 && args[0].equalsIgnoreCase("notify")) {
            options.addAll(List.of("on", "off"));
        } else if (args.length >= 3 && args[0].equalsIgnoreCase("admin") && args[1].equalsIgnoreCase("spawn")) {
            options.add("here");
            plugin.tiers().all().forEach(t -> options.add(t.id()));
        } else if (args.length == 3 && args[0].equalsIgnoreCase("admin") && args[1].equalsIgnoreCase("auction")
                && sender.hasPermission("blackmarket.admin.auction")) {
            options.addAll(EventCommands.ADMIN_AUCTION);
        } else if (args.length == 2 && args[0].equalsIgnoreCase("auction")) {
            options.addAll(EventCommands.AUCTION);
        } else if (args.length == 3 && args[0].equalsIgnoreCase("auction")) {
            if (args[1].equalsIgnoreCase("intro")) {
                options.addAll(List.of("on", "off"));
            } else if (args[1].equalsIgnoreCase("effects")) {
                options.addAll(List.of("low", "normal"));
            }
        } else if (args.length == 2 && args[0].equalsIgnoreCase("setup") && sender.hasPermission("blackmarket.admin.auction")) {
            options.addAll(EventCommands.SETUP);
        } else if (args.length == 3 && args[0].equalsIgnoreCase("setup")) {
            if (List.of("audience", "photographer", "camera").contains(args[1].toLowerCase(Locale.ROOT))) {
                options.addAll(List.of("add", "remove", "clear"));
            } else if (args[1].equalsIgnoreCase("extra")) {
                options.addAll(List.of("guard", "guest", "assistant", "clear"));
            }
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(o -> !o.startsWith(prefix));
        return options;
    }
}
