package com.cuffcl.blackmarket.cinematic;

import com.destroystokyo.paper.ClientOption;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * The viewer's own body in the cinematic shots.
 *
 * <p>The game never draws a player's own body while their view is on another entity (the client skips the
 * local player unless it is the camera; checked in the 1.21 client). Without help a viewer would see an
 * empty chair where they sit, while everybody else sees them seated. So for each camera viewer a stand-in
 * sits on their chair while their view is away: a mannequin with their skin, skin layers, main hand,
 * armour and held items, on its own invisible mount, in the same sitting pose. Only that viewer can see
 * it; to everybody else nothing changes (they see the real player, as always).
 *
 * <p>It is shown only while the camera is well away from the viewer's head (so the camera never looks out
 * of the stand-in's head on the way back) and removed when the introduction ends. Not saved with the
 * world, tagged, swept at start like every other auction entity.
 */
public final class StandIns {
    private final Plugin plugin;
    private final NamespacedKey tag;
    private final Map<UUID, Pair> pairs = new HashMap<>();
    private long created;
    private long failures;

    private record Pair(Mannequin body, BlockDisplay mount, boolean[] shown) {
    }

    public StandIns(Plugin plugin) {
        this.plugin = plugin;
        this.tag = new NamespacedKey(plugin, "auction_standin");
    }

    /**
     * Creates the stand-in of a seated viewer at their mount point (hidden until {@link #show}). Returns
     * false when it could not be made (the viewer then just does not see themselves).
     */
    public boolean create(Player viewer, Location mountPoint) {
        remove(viewer.getUniqueId());
        World world = mountPoint.getWorld();
        if (world == null || !viewer.isOnline()) {
            return false;
        }
        try {
            BlockDisplay mount = world.spawn(mountPoint, BlockDisplay.class, d -> {
                d.setVisibleByDefault(false);
                d.setPersistent(false);
                d.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
                quietly(() -> d.setGravity(false));
                quietly(() -> d.setViewRange(0.01f));
                quietly(() -> d.setBillboard(Display.Billboard.FIXED));
            });
            Location at = mountPoint.clone();
            Mannequin body = world.spawn(at, Mannequin.class, m -> {
                m.setVisibleByDefault(false);
                m.setPersistent(false);
                m.setInvulnerable(true);
                m.setSilent(true);
                m.setAI(false);
                m.setGravity(false);
                m.setCollidable(false);
                quietly(() -> m.setImmovable(true));
                quietly(() -> m.setDescription(null));
                m.setCustomNameVisible(false);
                m.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
                quietly(() -> m.setProfile(ResolvableProfile.resolvableProfile(viewer.getPlayerProfile())));
                quietly(() -> m.setSkinParts(viewer.getClientOption(ClientOption.SKIN_PARTS)));
                quietly(() -> m.setMainHand(viewer.getMainHand()));
                quietly(() -> dress(m.getEquipment(), viewer));
                m.setRotation(mountPoint.getYaw(), 0);
            });
            if (!mount.addPassenger(body)) {
                mount.remove();
                body.remove();
                failures++;
                return false;
            }
            pairs.put(viewer.getUniqueId(), new Pair(body, mount, new boolean[] {false}));
            created++;
            return true;
        } catch (RuntimeException | LinkageError e) {
            failures++;
            return false;
        }
    }

    private static void dress(EntityEquipment eq, Player viewer) {
        EntityEquipment from = viewer.getEquipment();
        for (EquipmentSlot slot : new EquipmentSlot[] {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET,
                EquipmentSlot.HAND, EquipmentSlot.OFF_HAND}) {
            ItemStack item = from.getItem(slot);
            eq.setItem(slot, item == null ? null : item.clone());
            eq.setDropChance(slot, 0f);
        }
    }

    /** Shows or hides a viewer's stand-in for that viewer (nobody else ever sees it). */
    public void show(Player viewer, boolean visible) {
        Pair p = pairs.get(viewer.getUniqueId());
        if (p == null || p.shown()[0] == visible || !viewer.isOnline()) {
            return;
        }
        p.shown()[0] = visible;
        if (visible) {
            viewer.showEntity(plugin, p.mount());
            viewer.showEntity(plugin, p.body());
        } else {
            viewer.hideEntity(plugin, p.body());
            viewer.hideEntity(plugin, p.mount());
        }
    }

    public boolean shown(UUID viewer) {
        Pair p = pairs.get(viewer);
        return p != null && p.shown()[0];
    }

    public boolean has(UUID viewer) {
        return pairs.containsKey(viewer);
    }

    /** The stand-in's body, or null. */
    public Entity body(UUID viewer) {
        Pair p = pairs.get(viewer);
        return p == null ? null : p.body();
    }

    public void remove(UUID viewer) {
        Pair p = pairs.remove(viewer);
        if (p != null) {
            p.body().remove();
            p.mount().remove();
        }
    }

    public void removeAll() {
        for (UUID id : new ArrayList<>(pairs.keySet())) {
            remove(id);
        }
    }

    public int count() {
        return pairs.size();
    }

    public long created() {
        return created;
    }

    public long failures() {
        return failures;
    }

    /** Removes stand-ins left over from a crash, in loaded chunks. */
    public int sweep() {
        int n = 0;
        for (World w : Bukkit.getWorlds()) {
            List<Entity> stale = new ArrayList<>();
            for (Entity e : w.getEntitiesByClasses(Mannequin.class, BlockDisplay.class)) {
                if (e.getPersistentDataContainer().has(tag, PersistentDataType.BYTE)
                        && !owned(e)) {
                    stale.add(e);
                }
            }
            for (Entity e : stale) {
                e.remove();
                n++;
            }
        }
        return n;
    }

    private boolean owned(Entity e) {
        for (Pair p : pairs.values()) {
            if (p.body() == e || p.mount() == e) {
                return true;
            }
        }
        return false;
    }

    public NamespacedKey tag() {
        return tag;
    }

    private static void quietly(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException | LinkageError ignored) {
            // a cosmetic setting this server does not know
        }
    }
}
