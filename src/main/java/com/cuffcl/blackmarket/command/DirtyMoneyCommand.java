package com.cuffcl.blackmarket.command;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.config.Messages;
import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.PlayerTransfers;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.integration.MoneyBridge;
import com.cuffcl.blackmarket.util.Text;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

/**
 * {@code /dirtymoney} (alias {@code /dm}). Players can look and, since 1.0.8, send their own Dirty Money to
 * another player ({@code /dirtymoney pay}, see {@link com.cuffcl.blackmarket.economy.PlayerTransfers});
 * only staff and the console can change balances otherwise.
 */
public final class DirtyMoneyCommand implements TabExecutor {
    private static final long MAX_AMOUNT = 1_000_000_000L;

    private final BlackMarketPlugin plugin;

    public DirtyMoneyCommand(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    /** Whole positive numbers only: no signs, decimals, exponents or overflow. */
    public static long parseAmount(String text) {
        if (text == null || !text.matches("\\d{1,10}")) {
            return -1;
        }
        long value = Long.parseLong(text);
        return value > MAX_AMOUNT ? -1 : value;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Messages m = plugin.messages();
        String sub = args.length == 0 ? "balance" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "balance", "bal" -> {
                if (args.length > 1) {
                    if (!sender.hasPermission("blackmarket.money.others")) {
                        m.send(sender, "general.no-permission");
                        break;
                    }
                    lookup(sender, args[1]).thenAccept(id -> {
                        if (id != null) {
                            plugin.money().balance(id).thenAccept(balance -> m.send(sender, "money.balance-other", "player", args[1],
                                    "amount", Text.number(balance), "currency", m.currency()));
                        }
                    });
                } else if (sender instanceof Player player) {
                    plugin.money().balance(player.getUniqueId()).thenAccept(balance -> plugin.money().earnedToday(player.getUniqueId())
                            .thenAccept(today -> {
                                m.send(sender, "money.balance", "amount", Text.number(balance), "currency", m.currency());
                                if (plugin.money().dailyCap() > 0) {
                                    m.send(sender, "money.earned-today", "earned", Text.number(today), "cap",
                                            Text.number(plugin.money().dailyCap()), "currency", m.currency());
                                }
                            }));
                } else {
                    m.send(sender, "general.players-only");
                }
            }
            case "history" -> {
                if (sender instanceof Player player) {
                    history(sender, player.getUniqueId(), player.getName());
                } else {
                    m.send(sender, "general.players-only");
                }
            }
            case "top" -> plugin.money().top(10).thenAccept(top -> {
                m.send(sender, "money.top-header", "currency", m.currency());
                int place = 1;
                for (EconomyStore.Top t : top) {
                    m.send(sender, "money.top-line", "place", place++, "player", t.name() == null ? "?" : t.name(), "amount",
                            Text.number(t.balance()));
                }
            });
            case "exchange" -> exchange(sender, args);
            case "pay", "send" -> {
                if (sender instanceof Player player) {
                    plugin.transfers().pay(player, args);
                } else {
                    m.send(sender, "general.players-only");
                }
            }
            case "help", "?" -> {
                m.rawList("money.help").forEach(line -> sender.sendMessage(m.format(line)));
                if (sender.hasPermission("blackmarket.admin.economy")) {
                    m.send(sender, "money.admin-usage");
                }
            }
            case "admin" -> admin(sender, args);
            default -> m.send(sender, "general.unknown-command");
        }
        return true;
    }

    private CompletableFuture<UUID> lookup(CommandSender sender, String name) {
        return plugin.resolvePlayer(name).thenApply(id -> {
            if (id == null) {
                plugin.messages().send(sender, "money.unknown-player", "player", name);
            }
            return id;
        });
    }

    private void history(CommandSender sender, UUID id, String name) {
        Messages m = plugin.messages();
        int size = Math.max(1, Math.min(plugin.configs().main().getInt("economy.history-size", 10), 50));
        plugin.money().history(id, size).thenAccept(entries -> {
            m.send(sender, "money.history-header", "player", name);
            SimpleDateFormat format = new SimpleDateFormat("MM-dd HH:mm");
            for (EconomyStore.Entry e : entries) {
                m.send(sender, e.delta() >= 0 ? "money.history-plus" : "money.history-minus", "time", format.format(new Date(e.createdAt())),
                        "amount", Text.number(Math.abs(e.delta())), "balance", Text.number(e.balanceAfter()), "reason",
                        e.type().toLowerCase(Locale.ROOT).replace('_', ' ') + (e.detail() == null ? "" : " (" + e.detail() + ")"));
            }
            if (entries.isEmpty()) {
                m.send(sender, "money.history-empty");
            }
        });
    }

    private void admin(CommandSender sender, String[] args) {
        Messages m = plugin.messages();
        if (!sender.hasPermission("blackmarket.admin.economy")) {
            m.send(sender, "general.no-permission");
            return;
        }
        if (args.length < 3) {
            m.send(sender, "money.admin-usage");
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        String name = args[2];
        if (action.equals("history")) {
            lookup(sender, name).thenAccept(id -> {
                if (id != null) {
                    history(sender, id, name);
                }
            });
            return;
        }
        if (!List.of("give", "add", "remove", "take", "set").contains(action) || args.length < 4) {
            m.send(sender, "money.admin-usage");
            return;
        }
        long amount = parseAmount(args[3]);
        if (amount < 0 || (amount == 0 && !action.equals("set"))) {
            m.send(sender, "money.invalid-amount");
            return;
        }
        String actor = sender instanceof Player p ? p.getName() : "console";
        lookup(sender, name).thenAccept(id -> {
            if (id == null) {
                return;
            }
            CompletableFuture<EconomyStore.Result> work = switch (action) {
                case "give", "add" -> plugin.money().give(id, amount, TxType.ADMIN_GIVE, "admin", null, actor);
                case "remove", "take" -> plugin.money().take(id, amount, TxType.ADMIN_REMOVE, "admin", null, actor);
                default -> plugin.money().set(id, amount, actor);
            };
            work.whenComplete((result, error) -> {
                if (error != null) {
                    m.send(sender, "money.failed");
                    return;
                }
                switch (result.status()) {
                    case OK -> {
                        m.send(sender, "money.admin-done", "player", name, "balance", Text.number(result.balance()), "currency", m.currency());
                        plugin.getLogger().info(actor + " changed the Dirty Money of " + name + ": " + action + " " + amount + " -> "
                                + result.balance());
                    }
                    case INSUFFICIENT -> m.send(sender, "money.admin-insufficient", "player", name, "balance", Text.number(result.balance()));
                    case MAX_BALANCE -> m.send(sender, "money.admin-max", "max", Text.number(plugin.money().maxBalance()));
                    default -> m.send(sender, "money.invalid-amount");
                }
            });
        });
    }

    /** Optional: buy Dirty Money with the server's normal money (Vault). Off unless staff enable it. */
    private void exchange(CommandSender sender, String[] args) {
        Messages m = plugin.messages();
        ConfigurationSection c = plugin.configs().integrations().getConfigurationSection("vault.exchange");
        MoneyBridge bridge = plugin.moneyBridge();
        if (c == null || !c.getBoolean("enabled", false) || bridge == null || !bridge.available()) {
            m.send(sender, "money.exchange-disabled");
            return;
        }
        if (!(sender instanceof Player player)) {
            m.send(sender, "general.players-only");
            return;
        }
        if (!player.hasPermission("blackmarket.money.exchange")) {
            m.send(sender, "general.no-permission");
            return;
        }
        long amount = args.length > 1 ? parseAmount(args[1]) : -1;
        long maxPer = Math.max(1, c.getLong("max-per-exchange", 1000));
        double rate = c.getDouble("price-per-unit", 100);
        if (amount <= 0 || amount > maxPer || rate <= 0) {
            m.send(sender, "money.exchange-usage", "max", Text.number(maxPer), "rate", bridge.format(rate), "currency", m.currency());
            return;
        }
        double cost = amount * rate;
        if (!bridge.has(player, cost)) {
            m.send(sender, "money.exchange-poor", "cost", bridge.format(cost));
            return;
        }
        if (!bridge.withdraw(player, cost)) {
            m.send(sender, "money.failed");
            return;
        }
        plugin.money().give(player.getUniqueId(), amount, TxType.EXCHANGE, "exchange", "paid " + cost, null).whenComplete((result, error) -> {
            if (error != null || !result.ok()) {
                // the Dirty Money was not added: give the server money back
                boolean refunded = bridge.refund(player, cost);
                plugin.getLogger().warning("Exchange for " + player.getName() + " failed; refund of " + cost + (refunded ? " done" : " FAILED"));
                m.send(sender, "money.failed");
                return;
            }
            m.send(sender, "money.exchange-done", "amount", Text.number(amount), "currency", m.currency(), "cost", bridge.format(cost));
        });
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> options = new ArrayList<>();
        boolean admin = sender.hasPermission("blackmarket.admin.economy");
        boolean pay = sender.hasPermission(PlayerTransfers.PERMISSION);
        if (args.length == 1) {
            options.addAll(List.of("balance", "history", "top", "help"));
            if (pay) {
                options.add("pay");
            }
            if (admin) {
                options.add("admin");
            }
        } else if (args.length == 2 && args[0].equalsIgnoreCase("pay") && pay) {
            Bukkit.getOnlinePlayers().forEach(p -> {
                if (!p.getName().equals(sender.getName())) {
                    options.add(p.getName());
                }
            });
        } else if (args.length == 3 && args[0].equalsIgnoreCase("pay") && pay) {
            options.addAll(List.of("10", "100", "1000"));
        } else if (args.length == 2 && args[0].equalsIgnoreCase("admin") && admin) {
            options.addAll(List.of("give", "remove", "set", "history"));
        } else if (args.length == 3 && args[0].equalsIgnoreCase("admin") && admin) {
            Bukkit.getOnlinePlayers().forEach(p -> options.add(p.getName()));
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(o -> !o.toLowerCase(Locale.ROOT).startsWith(prefix));
        return options;
    }
}
