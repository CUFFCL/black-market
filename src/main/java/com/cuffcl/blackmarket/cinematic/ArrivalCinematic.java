package com.cuffcl.blackmarket.cinematic;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.tier.MarketTier;
import com.cuffcl.blackmarket.util.Text;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

/**
 * The arrival of an extremely rare market. Only for tiers with {@code arrival-cinematic: true}, only when
 * the market really is that tier with its promised item in stock, and only while the server is healthy.
 *
 * <p>What it costs: one title and one sound per player (played at the player's own position, so it
 * never points at the merchant), and a short ring of particles that only players near the merchant
 * receive, within the shared particle budget. One task, about {@code delay-seconds} long, then gone. No
 * entities, no world changes, no chunk loading. If anything fails, the merchant simply appears.
 */
public final class ArrivalCinematic {
    private final BlackMarketPlugin plugin;
    private BukkitTask task;
    private long played;
    private long skipped;
    private String lastSkipReason = "";

    public ArrivalCinematic(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    private ConfigurationSection cfg() {
        ConfigurationSection c = plugin.configs().events().getConfigurationSection("mythic-arrival");
        return c == null ? plugin.configs().events().createSection("mythic-arrival") : c;
    }

    /** Why the arrival would not play for this tier now, or null when it may. */
    public String blocked(MarketTier tier, boolean promiseKept) {
        if (!tier.arrivalCinematic()) {
            return "the tier has no arrival cinematic";
        }
        if (!cfg().getBoolean("enabled", true)) {
            return "mythic-arrival.enabled is false";
        }
        if (!promiseKept) {
            return "the promised item is not in stock";
        }
        if (!plugin.performance().effectsAllowed()) {
            return "the server is busy (optional effects are paused)";
        }
        return null;
    }

    /**
     * Plays the arrival and calls {@code appear} when the merchant should show up. When the cinematic may
     * not play, {@code appear} runs at once. Returns whether the cinematic plays.
     */
    public boolean play(MarketTier tier, boolean promiseKept, Location at, Runnable appear) {
        String why = blocked(tier, promiseKept);
        if (why != null) {
            if (tier.arrivalCinematic()) {
                skipped++;
                lastSkipReason = why;
                plugin.getLogger().info("Arrival cinematic skipped: " + why);
            }
            appear.run();
            return false;
        }
        cancel();
        played++;
        long started = plugin.performance().start();
        try {
            Title title = Title.title(Text.mm(cfg().getString("title", "<#ff3355><bold>THE UNDERGROUND MERCHANT")),
                    Text.mm(cfg().getString("subtitle", "<gray>An extremely rare market has appeared")),
                    Title.Times.times(Duration.ofMillis(600), Duration.ofMillis(3500), Duration.ofMillis(900)));
            Sound sound = sound(cfg().getString("sound", "minecraft:block.beacon.activate"));
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (!plugin.announcer().receives(player)) {
                    continue;
                }
                player.showTitle(title);
                if (sound != null) {
                    // at the player's own position: the sound never gives away where the merchant is
                    player.playSound(sound, Sound.Emitter.self());
                }
            }
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Arrival title/sound failed; continuing", e);
        }
        int delayTicks = (int) Math.max(0, Math.min(200, Math.round(cfg().getDouble("delay-seconds", 3) * 20)));
        int totalParticles = Math.max(0, Math.min(400, cfg().getInt("particles", 60)));
        int steps = Math.max(1, delayTicks / 5);
        int perStep = Math.max(1, totalParticles / (steps + 1));
        int[] step = {0};
        Location centre = at.clone().add(0, 1, 0);
        task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            long tickStart = plugin.performance().start();
            try {
                if (step[0] >= steps) {
                    cancel();
                    safely(appear);
                    burst(centre, perStep * 2, Particle.REVERSE_PORTAL);
                    return;
                }
                double radius = 2.5 - 1.8 * step[0] / (double) steps;
                ring(centre, radius, perStep, step[0]);
                step[0]++;
            } catch (RuntimeException e) {
                cancel();
                safely(appear);
            } finally {
                plugin.performance().stop("arrival cinematic step (includes creating the merchant)", tickStart);
            }
        }, 1L, 5L);
        plugin.performance().stop("arrival cinematic start", started);
        return true;
    }

    private void ring(Location centre, double radius, int count, int step) {
        List<Player> near = near(centre);
        if (near.isEmpty()) {
            return;
        }
        int granted = plugin.performance().particles(count);
        for (int i = 0; i < granted; i++) {
            double angle = (Math.PI * 2 * i / Math.max(1, granted)) + step * 0.4;
            Location p = centre.clone().add(Math.cos(angle) * radius, step * 0.05, Math.sin(angle) * radius);
            centre.getWorld().spawnParticle(Particle.WITCH, near, null, p.getX(), p.getY(), p.getZ(), 1, 0, 0, 0, 0, null, false);
        }
    }

    private void burst(Location centre, int count, Particle particle) {
        List<Player> near = near(centre);
        int granted = near.isEmpty() ? 0 : plugin.performance().particles(count);
        if (granted > 0) {
            centre.getWorld().spawnParticle(particle, near, null, centre.getX(), centre.getY(), centre.getZ(), granted, 0.6, 0.8, 0.6, 0.02, null,
                    false);
        }
    }

    private List<Player> near(Location centre) {
        double range = plugin.performance().effectRange();
        List<Player> list = new ArrayList<>();
        for (Player p : centre.getWorld().getPlayers()) {
            if (p.getLocation().distanceSquared(centre) <= range * range) {
                list.add(p);
            }
        }
        return list;
    }

    private void safely(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Arrival step failed", e);
        }
    }

    public void cancel() {
        if (task != null) {
            task.cancel();
            task = null;
        }
    }

    public boolean running() {
        return task != null;
    }

    public long played() {
        return played;
    }

    public long skipped() {
        return skipped;
    }

    public String lastSkipReason() {
        return lastSkipReason;
    }

    /** A sound key such as minecraft:block.beacon.activate, or null when empty or invalid. */
    public static Sound sound(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        try {
            return Sound.sound(Key.key(key.trim()), Sound.Source.MASTER, 0.8f, 1.0f);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
