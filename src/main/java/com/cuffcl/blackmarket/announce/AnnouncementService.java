package com.cuffcl.blackmarket.announce;

import com.cuffcl.blackmarket.announce.AnnouncementQueue.Priority;
import com.cuffcl.blackmarket.config.Messages;
import com.cuffcl.blackmarket.storage.Database;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;

/**
 * All Black Market broadcasts go through here, so they are spaced out, never repeated, and can be
 * muted per player. Only this plugin's own messages are handled: chat from other plugins and Skripts
 * is never intercepted or cancelled. Other plugins may hand their own lines to {@link #announceRaw}.
 */
public final class AnnouncementService {
    public static final String NOTIFY_PERMISSION = "blackmarket.notify";

    private record Payload(Component chat) {
    }

    private final Messages messages;
    private final Database database;
    private final AnnouncementQueue<Payload> queue = new AnnouncementQueue<>();
    private final Set<UUID> optedOut = ConcurrentHashMap.newKeySet();
    private boolean chat = true;
    private boolean actionbar;
    private boolean bossbarEnabled;
    private String sound = "";
    private float soundVolume = 0.7f;
    private BossBar bossbar;
    private long sent;

    public AnnouncementService(Messages messages, Database database) {
        this.messages = messages;
        this.database = database;
    }

    public void configure(ConfigurationSection c) {
        if (c == null) {
            return;
        }
        chat = c.getBoolean("chat", true);
        actionbar = c.getBoolean("actionbar", false);
        bossbarEnabled = c.getBoolean("bossbar", false);
        sound = c.getString("sound", "");
        soundVolume = (float) c.getDouble("sound-volume", 0.7);
        queue.configure(Math.round(c.getDouble("min-gap-seconds", 3) * 1000), Math.round(c.getDouble("duplicate-seconds", 30) * 1000),
                Math.round(c.getDouble("stale-seconds", 60) * 1000), c.getInt("max-queue", 8));
        if (!bossbarEnabled) {
            hideBossbar();
        }
    }

    /** Loads the players who muted announcements. Blocking; startup only. */
    public void loadPreferences() {
        optedOut.clear();
        optedOut.addAll(database.sync(c -> {
            Set<UUID> ids = new HashSet<>();
            try (PreparedStatement ps = c.prepareStatement("SELECT uuid FROM player_prefs WHERE notifications = 0");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    ids.add(UUID.fromString(rs.getString(1)));
                }
            }
            return ids;
        }));
    }

    /** Queues the message {@code announcements.<key>} from messages.yml. */
    public boolean announce(String key, Priority priority, Object... kv) {
        return announceRaw(key, messages.get("announcements." + key, kv), priority);
    }

    /** Queues any line. {@code dedupeKey} identifies it for duplicate suppression. */
    public boolean announceRaw(String dedupeKey, Component message, Priority priority) {
        return queue.offer(dedupeKey, new Payload(message), priority, System.currentTimeMillis());
    }

    /** Once a second: sends at most one queued announcement. */
    public void tick() {
        Payload next = queue.poll(System.currentTimeMillis());
        if (next == null) {
            return;
        }
        sent++;
        Sound effect = null;
        if (sound != null && !sound.isBlank()) {
            try {
                effect = Sound.sound(Key.key(sound), Sound.Source.MASTER, soundVolume, 1f);
            } catch (RuntimeException invalidKey) {
                effect = null;
            }
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!receives(player)) {
                continue;
            }
            if (chat) {
                player.sendMessage(next.chat());
            }
            if (actionbar) {
                player.sendActionBar(next.chat());
            }
            if (effect != null) {
                player.playSound(effect);
            }
        }
        if (chat) {
            Bukkit.getConsoleSender().sendMessage(next.chat());
        }
    }

    public boolean receives(Player player) {
        return !optedOut.contains(player.getUniqueId()) && player.hasPermission(NOTIFY_PERMISSION);
    }

    public boolean optedOut(UUID id) {
        return optedOut.contains(id);
    }

    public void optOut(UUID id, boolean out) {
        if (out) {
            optedOut.add(id);
        } else {
            optedOut.remove(id);
        }
        database.submit(c -> {
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO player_prefs (uuid, notifications) VALUES (?, ?)"
                    + " ON CONFLICT(uuid) DO UPDATE SET notifications = excluded.notifications")) {
                ps.setString(1, id.toString());
                ps.setInt(2, out ? 0 : 1);
                ps.executeUpdate();
            }
            return null;
        });
        Player player = Bukkit.getPlayer(id);
        if (out && player != null && bossbar != null) {
            player.hideBossBar(bossbar);
        }
    }

    public boolean bossbarEnabled() {
        return bossbarEnabled;
    }

    /** Shows or updates the hunt boss bar for everyone who receives announcements. */
    public void bossbar(Component text, float progress) {
        if (!bossbarEnabled) {
            return;
        }
        float p = Math.max(0f, Math.min(1f, progress));
        if (bossbar == null) {
            bossbar = BossBar.bossBar(text, p, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS);
        } else {
            bossbar.name(text);
            bossbar.progress(p);
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (receives(player)) {
                player.showBossBar(bossbar);
            }
        }
    }

    public void hideBossbar() {
        if (bossbar != null) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.hideBossBar(bossbar);
            }
            bossbar = null;
        }
    }

    public int queued() {
        return queue.size();
    }

    public long sent() {
        return sent;
    }

    public long suppressed() {
        return queue.dropped();
    }

    public void shutdown() {
        queue.clear();
        hideBossbar();
    }
}
