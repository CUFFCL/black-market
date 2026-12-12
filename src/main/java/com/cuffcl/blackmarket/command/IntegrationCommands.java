package com.cuffcl.blackmarket.command;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.announce.AnnouncementQueue.Priority;
import com.cuffcl.blackmarket.minigame.MinigameRewardService.Kind;
import com.cuffcl.blackmarket.util.Text;
import java.util.Arrays;
import java.util.Locale;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;

/**
 * Commands for Skripts and other server-side automation: {@code bmreward}, {@code bmquest} and
 * {@code bmannounce}. They only work from the console (which is how Skript's "execute console
 * command" runs them). A player can never run them, whatever permissions they have, so a chat message
 * or a player-typed command can never create a reward.
 */
public final class IntegrationCommands implements CommandExecutor {
    private final BlackMarketPlugin plugin;

    public IntegrationCommands(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof Player || sender instanceof BlockCommandSender
                || !(sender instanceof ConsoleCommandSender || sender instanceof RemoteConsoleCommandSender)) {
            sender.sendMessage("This command can only be used from the server console.");
            return true;
        }
        switch (command.getName().toLowerCase(Locale.ROOT)) {
            case "bmreward" -> reward(sender, args);
            case "bmquest" -> quest(sender, args);
            case "bmannounce" -> announce(sender, args);
            default -> { }
        }
        return true;
    }

    /** bmreward <player> <matchId> <participation|victory|place:N> <game> [source] */
    private void reward(CommandSender sender, String[] args) {
        if (args.length < 4) {
            sender.sendMessage("Usage: bmreward <player> <matchId> <participation|victory|place:N> <game> [source]");
            return;
        }
        Kind kind;
        int placement = 0;
        String result = args[2].toLowerCase(Locale.ROOT);
        if (result.equals("participation") || result.equals("play")) {
            kind = Kind.PARTICIPATION;
        } else if (result.equals("victory") || result.equals("win")) {
            kind = Kind.VICTORY;
            placement = 1;
        } else if (result.startsWith("place:")) {
            kind = Kind.PLACEMENT;
            try {
                placement = Integer.parseInt(result.substring(6));
            } catch (NumberFormatException e) {
                sender.sendMessage("bmreward: place:N needs a number");
                return;
            }
        } else {
            sender.sendMessage("bmreward: result must be participation, victory or place:N");
            return;
        }
        String source = args.length > 4 ? args[4] : "skript";
        int place = placement;
        plugin.resolvePlayer(args[0]).thenAccept(id -> {
            if (id == null) {
                sender.sendMessage("bmreward: unknown player " + args[0]);
                return;
            }
            plugin.minigames().reward(id, source, args[1], args[3], kind, place).thenAccept(outcome ->
                    sender.sendMessage("bmreward: " + outcome.status() + (outcome.amount() > 0 ? " " + outcome.amount() : "") + " (" + args[0]
                            + ", " + args[1] + ", " + kind + ")"));
        });
    }

    /** bmquest <player> <questId> [amount] */
    private void quest(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("Usage: bmquest <player> <questId> [amount]");
            return;
        }
        Player player = plugin.getServer().getPlayerExact(args[0]);
        int amount = 1;
        if (args.length > 2) {
            try {
                amount = Integer.parseInt(args[2]);
            } catch (NumberFormatException e) {
                amount = 0;
            }
        }
        if (player == null || amount < 1 || amount > 10_000) {
            sender.sendMessage("bmquest: the player must be online and the amount 1-10000");
            return;
        }
        boolean ok = plugin.quests().progressQuest(player.getUniqueId(), args[1], amount);
        sender.sendMessage("bmquest: " + (ok ? "OK" : "quest '" + args[1] + "' is not active for " + args[0]));
    }

    /** bmannounce <LOW|NORMAL|HIGH|CRITICAL> <MiniMessage text...> */
    private void announce(CommandSender sender, String[] args) {
        if (args.length < 2) {
            sender.sendMessage("Usage: bmannounce <low|normal|high|critical> <message>");
            return;
        }
        Priority priority;
        try {
            priority = Priority.valueOf(args[0].toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            sender.sendMessage("bmannounce: priority must be low, normal, high or critical");
            return;
        }
        String text = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
        boolean accepted = plugin.announcer().announceRaw("external:" + text.hashCode(), plugin.messages().prefix().append(Text.mm(text)),
                priority);
        sender.sendMessage("bmannounce: " + (accepted ? "queued" : "suppressed (same line was sent a moment ago)"));
    }
}
