package com.cuffcl.blackmarket.economy;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.command.DirtyMoneyCommand;
import com.cuffcl.blackmarket.config.Messages;
import com.cuffcl.blackmarket.util.Text;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * {@code /dirtymoney pay <player> <amount>} (1.0.8): players send their own Dirty Money to each other.
 *
 * <p>The money moves in ONE database transaction ({@link EconomyStore#transfer}): debit, credit, both
 * history entries and the transfer row commit together or not at all. Around it:
 * <ul>
 *   <li>one transfer at a time per sender (a double click cannot send twice), plus a cooldown;</li>
 *   <li>each command gets a fresh transfer id, and the database refuses an id it has seen;</li>
 *   <li>minimum, maximum and an optional daily limit (counted in the database, so it survives restarts);</li>
 *   <li>the recipient must be known to the server (online, or seen before); never the sender;</li>
 *   <li>an offline recipient is told on their next join, exactly once (the notice is marked in the database).</li>
 * </ul>
 * Transfers are not earnings: they never count towards daily earning limits or quests.
 */
public final class PlayerTransfers implements Listener {
    public static final String PERMISSION = "blackmarket.money.pay";

    private final BlackMarketPlugin plugin;
    private final Set<UUID> busy = new HashSet<>();
    private final Map<UUID, Long> lastSent = new HashMap<>();
    private long completed;
    private long rejected;
    private long failed;

    public PlayerTransfers(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    private ConfigurationSection cfg() {
        ConfigurationSection c = plugin.configs().main().getConfigurationSection("economy.transfers");
        return c == null ? plugin.configs().main().createSection("economy.transfers") : c;
    }

    public boolean enabled() {
        return cfg().getBoolean("enabled", true);
    }

    public long minAmount() {
        return Math.max(1, cfg().getLong("min-amount", 1));
    }

    /** 0 = only the maximum balance limits it. */
    public long maxAmount() {
        return Math.max(0, cfg().getLong("max-amount", 100_000));
    }

    public long cooldownMillis() {
        return Math.max(0, cfg().getLong("cooldown-seconds", 10)) * 1000L;
    }

    /** Most a player may send per day in total; 0 = no limit. */
    public long dailyLimit() {
        return Math.max(0, cfg().getLong("daily-limit", 0));
    }

    public String stats() {
        return "Player transfers: " + (enabled() ? "on" : "off") + ", completed " + completed + ", refused " + rejected + ", failed " + failed;
    }

    private Messages m() {
        return plugin.messages();
    }

    /** /dirtymoney pay <player> <amount> */
    public void pay(Player sender, String[] args) {
        Messages m = m();
        if (!sender.hasPermission(PERMISSION)) {
            m.send(sender, "general.no-permission");
            return;
        }
        if (!enabled()) {
            m.send(sender, "money.pay-disabled", "currency", m.currency());
            return;
        }
        if (args.length < 3) {
            m.send(sender, "money.pay-usage");
            return;
        }
        String targetName = args[1];
        long amount = DirtyMoneyCommand.parseAmount(args[2]);
        if (amount <= 0) {
            m.send(sender, "money.pay-invalid");
            return;
        }
        if (amount < minAmount()) {
            m.send(sender, "money.pay-min", "min", Text.number(minAmount()), "currency", m.currency());
            return;
        }
        if (maxAmount() > 0 && amount > maxAmount()) {
            m.send(sender, "money.pay-max", "max", Text.number(maxAmount()), "currency", m.currency());
            return;
        }
        if (targetName.equalsIgnoreCase(sender.getName())) {
            m.send(sender, "money.pay-self", "currency", m.currency());
            return;
        }
        UUID from = sender.getUniqueId();
        if (busy.contains(from)) {
            m.send(sender, "money.pay-busy");
            return;
        }
        long now = plugin.time().now();
        Long last = lastSent.get(from);
        long cooldown = cooldownMillis();
        if (last != null && now - last < cooldown) {
            m.send(sender, "money.pay-cooldown", "time", Text.duration((cooldown - (now - last) + 999) / 1000));
            return;
        }
        busy.add(from);
        resolve(targetName).whenComplete((target, error) -> {
            if (error != null || target == null) {
                busy.remove(from);
                if (error != null) {
                    failed++;
                    m.send(sender, "money.failed");
                } else {
                    m.send(sender, "money.unknown-player", "player", targetName);
                }
                return;
            }
            if (target.id().equals(from)) {
                busy.remove(from);
                m.send(sender, "money.pay-self", "currency", m.currency());
                return;
            }
            String transferId = UUID.randomUUID().toString();
            plugin.money().transfer(transferId, from, sender.getName(), target.id(), target.name(), amount, dailyLimit())
                    .whenComplete((t, terr) -> {
                        busy.remove(from);
                        if (terr != null) {
                            failed++;
                            plugin.getLogger().log(Level.WARNING, "Dirty Money transfer " + transferId + " from " + sender.getName() + " to "
                                    + target.name() + " failed; nothing was changed", terr);
                            if (sender.isOnline()) {
                                m.send(sender, "money.failed");
                            }
                            return;
                        }
                        finished(sender, target, t);
                    });
        });
    }

    private void finished(Player sender, Target target, EconomyStore.Transfer t) {
        Messages m = m();
        String cur = m.currency();
        switch (t.status()) {
            case COMPLETED -> {
                completed++;
                lastSent.put(sender.getUniqueId(), plugin.time().now());
                plugin.getLogger().info("Dirty Money transfer " + t.id() + ": " + sender.getName() + " -> " + target.name() + " " + t.amount());
                if (sender.isOnline()) {
                    m.send(sender, "money.pay-sent", "amount", Text.number(t.amount()), "player", target.name(), "balance",
                            Text.number(t.senderAfter()), "currency", cur);
                }
                Player to = Bukkit.getPlayer(target.id());
                if (to != null && to.isOnline()) {
                    // whoever marks it first tells them: this, or their join at the same moment
                    plugin.money().markNotified(t.id()).thenAccept(first -> {
                        if (first && to.isOnline()) {
                            m.send(to, "money.pay-received", "player", sender.getName(), "amount", Text.number(t.amount()), "currency", cur,
                                    "balance", Text.number(t.recipientAfter()));
                        }
                    });
                }
            }
            case INSUFFICIENT -> {
                rejected++;
                m.send(sender, "money.pay-insufficient", "balance", Text.number(t.senderBefore()), "currency", cur);
            }
            case RECIPIENT_FULL -> {
                rejected++;
                m.send(sender, "money.pay-recipient-full", "player", target.name(), "max", Text.number(plugin.money().maxBalance()),
                        "currency", cur);
            }
            case DAILY_LIMIT -> {
                rejected++;
                m.send(sender, "money.pay-daily-limit", "limit", Text.number(dailyLimit()), "left",
                        Text.number(Math.max(0, dailyLimit() - t.sentToday())), "currency", cur);
            }
            case SELF -> {
                rejected++;
                m.send(sender, "money.pay-self", "currency", m.currency());
            }
            default -> {
                rejected++;
                m.send(sender, "money.failed");
            }
        }
    }

    /** The recipient and the name to show for them. */
    record Target(UUID id, String name) {
    }

    /**
     * Online players by exact name; otherwise a player the plugin has a balance row for (they joined while
     * it was installed) or the server knows from an earlier visit. Anything else is unknown.
     */
    CompletableFuture<Target> resolve(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return CompletableFuture.completedFuture(new Target(online.getUniqueId(), online.getName()));
        }
        if (name == null || !name.matches("[A-Za-z0-9_.*]{1,32}")) {
            return CompletableFuture.completedFuture(null);
        }
        return plugin.money().findByName(name).thenCompose(id -> {
            if (id != null) {
                return plugin.money().name(id).thenApply(stored -> new Target(id, stored == null ? name : stored));
            }
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
            if (cached == null || !cached.hasPlayedBefore()) {
                return CompletableFuture.completedFuture(null);
            }
            return CompletableFuture.completedFuture(new Target(cached.getUniqueId(), cached.getName() == null ? name : cached.getName()));
        });
    }

    /** Transfers received while away: told once, a few seconds after joining. */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!p.isOnline()) {
                return;
            }
            plugin.money().claimNotices(p.getUniqueId()).thenAccept(notices -> tell(p, notices)).exceptionally(e -> {
                plugin.getLogger().log(Level.WARNING, "Could not read the Dirty Money transfers for " + p.getName(), e);
                return null;
            });
        }, 60L);
    }

    private void tell(Player p, List<EconomyStore.Notice> notices) {
        if (notices.isEmpty() || !p.isOnline()) {
            return;
        }
        Messages m = m();
        SimpleDateFormat format = new SimpleDateFormat("MM-dd HH:mm");
        int shown = 0;
        for (EconomyStore.Notice n : notices) {
            if (shown++ == 5) {
                m.send(p, "money.pay-received-more", "count", notices.size() - 5);
                break;
            }
            m.send(p, "money.pay-received-offline", "player", n.senderName() == null ? "?" : n.senderName(), "amount",
                    Text.number(n.amount()), "currency", m.currency(), "time", format.format(new Date(n.createdAt())));
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        // the cooldown survives leaving and joining again; only expired entries are dropped
        long now = plugin.time().now();
        long cooldown = cooldownMillis();
        lastSent.values().removeIf(t -> now - t >= cooldown);
    }
}
