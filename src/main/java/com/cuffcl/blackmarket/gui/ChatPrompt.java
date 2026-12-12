package com.cuffcl.blackmarket.gui;

import com.cuffcl.blackmarket.config.Messages;
import com.cuffcl.blackmarket.util.Text;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

/**
 * Asks a staff member to type a value in chat (a price, a name). Only the answer of a player who was
 * asked is captured, it is never shown to anyone else, and the question expires after a minute.
 */
public final class ChatPrompt implements Listener {
    private record Pending(Consumer<String> handler, long expires) {
    }

    private final Plugin plugin;
    private final Messages messages;
    private final Map<UUID, Pending> waiting = new ConcurrentHashMap<>();

    public ChatPrompt(Plugin plugin, Messages messages) {
        this.plugin = plugin;
        this.messages = messages;
    }

    public void ask(Player player, String question, Consumer<String> handler) {
        player.closeInventory();
        waiting.put(player.getUniqueId(), new Pending(handler, System.currentTimeMillis() + 60_000));
        player.sendMessage(messages.format("<prefix><yellow><question></yellow> <gray>(type <white>cancel</white> to stop)", "question",
                question));
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        Pending pending = waiting.remove(event.getPlayer().getUniqueId());
        if (pending == null) {
            return;
        }
        if (pending.expires() < System.currentTimeMillis()) {
            return;
        }
        event.setCancelled(true);
        String text = Text.plain(event.message()).trim();
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (text.equalsIgnoreCase("cancel")) {
                player.sendMessage(messages.format("<prefix><gray>Cancelled."));
                return;
            }
            try {
                pending.handler().accept(text);
            } catch (RuntimeException e) {
                player.sendMessage(messages.format("<prefix><red>That did not work: <error>", "error", String.valueOf(e.getMessage())));
            }
        });
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        waiting.remove(event.getPlayer().getUniqueId());
    }
}
