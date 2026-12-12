package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.TextDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * The display stand: the lot on show as an item display that turns slowly, with its name and rarity
 * above it. Two entities in total, not saved with the world and tagged for clean-up. The turning is
 * interpolated by the client: the server sends one small update every few seconds, never per tick.
 */
public final class Stage {
    private final BlackMarketPlugin plugin;
    private final NamespacedKey tag;
    private ItemDisplay item;
    private TextDisplay label;
    private BukkitTask turner;
    private final List<BukkitTask> tasks = new ArrayList<>();
    private float angle;
    private long updates;

    public Stage(BlackMarketPlugin plugin) {
        this.plugin = plugin;
        this.tag = new NamespacedKey(plugin, "auction_stage");
    }

    public boolean showing() {
        return item != null && item.isValid();
    }

    public long updates() {
        return updates;
    }

    public int entities() {
        int n = 0;
        if (item != null && item.isValid()) {
            n++;
        }
        if (label != null && label.isValid()) {
            n++;
        }
        return n;
    }

    /** Shows a lot on the stand. */
    public void reveal(World world, Arena.Point at, ItemStack stack, Component text, double scale, int turnSeconds) {
        reveal(world, at, stack, text, scale, turnSeconds, null);
    }

    /**
     * Shows a lot on the stand with a short reveal: the item rises out of the pedestal while it grows to
     * full size (interpolated by the client over a little less than two seconds), then turns slowly; the name appears once it is
     * up. With a {@code glow} colour (Mythic and Legendary lots) the item has a coloured outline for three
     * seconds. Two entities, a handful of updates.
     */
    public void reveal(World world, Arena.Point at, ItemStack stack, Component text, double scale, int turnSeconds, Color glow) {
        clear();
        Location base = at.in(world);
        float s = (float) Math.max(0.3, Math.min(4, scale));
        item = world.spawn(base.clone().add(0, 0.6 * s, 0), ItemDisplay.class, d -> {
            d.setPersistent(false);
            d.setItemStack(stack);
            d.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
            quietly(() -> d.setBillboard(Display.Billboard.FIXED));
            quietly(() -> d.setViewRange(0.6f));
            // starts small and sunk into the pedestal
            quietly(() -> d.setTransformation(new Transformation(new Vector3f(0, (float) (-0.55 * s), 0), new Quaternionf(),
                    new Vector3f(0.05f, 0.05f, 0.05f), new Quaternionf())));
        });
        ItemDisplay shown = item;
        BukkitTask rise = Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (shown.isValid()) {
                quietly(() -> {
                    shown.setInterpolationDelay(0);
                    shown.setInterpolationDuration(36);
                    shown.setTransformation(new Transformation(new Vector3f(), new Quaternionf(new AxisAngle4f((float) Math.PI, 0, 1, 0)),
                            new Vector3f(s, s, s), new Quaternionf()));
                });
                if (glow != null) {
                    quietly(() -> {
                        shown.setGlowColorOverride(glow);
                        shown.setGlowing(true);
                    });
                }
            }
        }, 2L);
        tasks.add(rise);
        tasks.add(Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (shown.isValid()) {
                quietly(() -> shown.setGlowing(false));
            }
        }, 80L));
        angle = (float) Math.PI;
        tasks.add(Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!shown.isValid()) {
                return;
            }
            label = world.spawn(base.clone().add(0, 1.35 * s + 0.4, 0), TextDisplay.class, d -> {
                d.setPersistent(false);
                d.text(text);
                d.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
                quietly(() -> d.setBillboard(Display.Billboard.CENTER));
                quietly(() -> d.setViewRange(0.5f));
                quietly(() -> d.setShadowed(true));
            });
        }, 40L));
        int period = Math.max(1, Math.min(20, turnSeconds)) * 20;
        // a quarter turn per period, interpolated by the client over the whole period: smooth and cheap
        turner = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (item == null || !item.isValid()) {
                return;
            }
            long started = plugin.performance().start();
            angle += (float) (Math.PI / 2);
            quietly(() -> {
                Transformation t = item.getTransformation();
                item.setInterpolationDelay(0);
                item.setInterpolationDuration(period);
                item.setTransformation(new Transformation(t.getTranslation(), new Quaternionf(new AxisAngle4f(angle, 0, 1, 0)), t.getScale(),
                        t.getRightRotation()));
            });
            updates++;
            plugin.performance().stop("display stand turn", started);
        }, 40L, period);
    }

    private static void quietly(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException ignored) {
            // a cosmetic setting this server does not know
        }
    }

    public void clear() {
        for (BukkitTask t : tasks) {
            t.cancel();
        }
        tasks.clear();
        if (turner != null) {
            turner.cancel();
            turner = null;
        }
        if (item != null) {
            item.remove();
            item = null;
        }
        if (label != null) {
            label.remove();
            label = null;
        }
    }

    /** Removes stand entities left over from a crash (in loaded chunks). */
    public int sweep() {
        int removed = 0;
        for (World world : Bukkit.getWorlds()) {
            List<Entity> found = new ArrayList<>();
            for (Display d : world.getEntitiesByClass(Display.class)) {
                if (d.getPersistentDataContainer().has(tag, PersistentDataType.BYTE) && d != item && d != label) {
                    found.add(d);
                }
            }
            for (Entity e : found) {
                e.remove();
                removed++;
            }
        }
        return removed;
    }

    public NamespacedKey tag() {
        return tag;
    }
}
