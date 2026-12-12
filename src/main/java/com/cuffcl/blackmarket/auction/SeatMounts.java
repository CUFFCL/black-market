package com.cuffcl.blackmarket.auction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Real sitting: a participant rides an invisible mount on their chair, so every client shows them in the
 * vanilla sitting pose and the movement keys cannot walk them away. They can still look around, open the
 * bidding menu and use commands.
 *
 * <p>The mount is an empty block display: no model, no hitbox, no AI, no gravity, nothing to tick. One is
 * created only for an occupied chair, when the player sits down, and removed as soon as they stand up. It
 * is never saved with the world (not persistent) and carries a tag, so anything a crash leaves behind is
 * removed at the next start, when the chunk loads, or when the player joins again.
 *
 * <p>Standing up: only this class lets a seated participant off their mount ({@link #unseat}); sneaking
 * (the vanilla dismount key) is refused while they are at the auction. When the game dismounts them in a
 * way that cannot be refused (the mount was removed, a teleport by another plugin), they are put back on
 * the next tick without a teleport (a passenger is placed by its mount), at most a few times a minute.
 */
public final class SeatMounts {
    /** Height of the mount above the chair block's base: the thighs rest on the seat of a bottom-half stair. */
    public static final double DEFAULT_HEIGHT = 0.475;
    private static final int MAX_RESEATS = 4;
    private static final long RESEAT_WINDOW = 60_000;

    private final Plugin plugin;
    private final NamespacedKey tag;
    private final Logger log;
    private final Map<UUID, BlockDisplay> mounts = new HashMap<>();
    private final Map<UUID, Location> chairs = new HashMap<>();
    private final Set<UUID> releasing = new HashSet<>();
    private final Map<UUID, long[]> reseats = new HashMap<>();
    private double height = DEFAULT_HEIGHT;
    private long created;
    private long removed;
    private long refused;
    private long reseated;
    private long failures;

    public SeatMounts(Plugin plugin) {
        this.plugin = plugin;
        this.tag = new NamespacedKey(plugin, "auction_seat");
        this.log = plugin.getLogger();
    }

    public void height(double value) {
        this.height = Double.isFinite(value) ? Math.max(-1, Math.min(2, value)) : DEFAULT_HEIGHT;
    }

    public double height() {
        return height;
    }

    /** Where a player sits on a chair: the chair point (block centre, chair block height) raised by the mount height. */
    public Location mountPoint(Location chair) {
        return chair.clone().add(0, height, 0);
    }

    /**
     * Seats a player on the chair at {@code chair} (block centre at the chair block's height, facing the
     * stage). The player must already be in the chair's world. Returns false when the mount could not be
     * made; the player then simply stands.
     */
    public boolean seat(Player player, Location chair) {
        unseat(player);
        if (!player.isOnline() || chair.getWorld() == null || !chair.getWorld().equals(player.getWorld())) {
            failures++;
            return false;
        }
        Location at = mountPoint(chair);
        BlockDisplay mount;
        try {
            mount = chair.getWorld().spawn(at, BlockDisplay.class, d -> {
                d.setPersistent(false);
                d.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
                // cosmetic settings: a server that does not know one of them still gets a working seat
                quietly(() -> d.setGravity(false));
                quietly(() -> d.setInvulnerable(true));
                quietly(() -> d.setSilent(true));
                quietly(() -> d.setViewRange(0.01f));
                quietly(() -> d.setBillboard(Display.Billboard.FIXED));
            });
        } catch (RuntimeException e) {
            failures++;
            log.warning("Could not create a seat for " + player.getName() + " (" + e + "); they stand at their place");
            return false;
        }
        created++;
        boolean ok;
        try {
            ok = mount.addPassenger(player);
        } catch (RuntimeException e) {
            ok = false;
        }
        if (!ok) {
            failures++;
            mount.remove();
            removed++;
            return false;
        }
        mounts.put(player.getUniqueId(), mount);
        chairs.put(player.getUniqueId(), chair.clone());
        return true;
    }

    /** Lets a player stand up and removes their mount. Safe to call for anybody, seated or not. */
    public void unseat(Player player) {
        UUID id = player.getUniqueId();
        BlockDisplay mount = mounts.remove(id);
        chairs.remove(id);
        reseats.remove(id);
        Entity vehicle = player.getVehicle();
        if (mount == null && (vehicle == null || !isSeat(vehicle))) {
            return;
        }
        releasing.add(id);
        try {
            if (vehicle != null && (vehicle == mount || isSeat(vehicle))) {
                player.leaveVehicle();
            }
        } catch (RuntimeException e) {
            log.warning("Could not let " + player.getName() + " stand up: " + e);
        } finally {
            releasing.remove(id);
        }
        if (mount != null && mount.isValid()) {
            mount.remove();
            removed++;
        }
        if (vehicle != null && vehicle != mount && isSeat(vehicle) && vehicle.isValid()) {
            vehicle.remove();
            removed++;
        }
    }

    public boolean seated(Player player) {
        BlockDisplay mount = mounts.get(player.getUniqueId());
        return mount != null && mount.isValid() && mount.getPassengers().contains(player);
    }

    /** The chair a player was given, or null. */
    public Location chair(Player player) {
        Location l = chairs.get(player.getUniqueId());
        return l == null ? null : l.clone();
    }

    public boolean isSeat(Entity entity) {
        return entity != null && entity.getPersistentDataContainer().has(tag, PersistentDataType.BYTE);
    }

    /** True when the plugin itself is letting this player stand up right now. */
    public boolean releasing(Player player) {
        return releasing.contains(player.getUniqueId());
    }

    public boolean hasSeat(Player player) {
        return mounts.containsKey(player.getUniqueId());
    }

    /** A refused stand-up (sneak). Counted for the diagnostics. */
    public void refused() {
        refused++;
    }

    /**
     * After a dismount the game would not let us refuse: puts the player back on their chair on the next
     * tick, without a teleport. Gives up (they stand) after {@value #MAX_RESEATS} times in a minute.
     */
    public void reseatLater(Player player) {
        UUID id = player.getUniqueId();
        Location chair = chairs.get(id);
        if (chair == null) {
            return;
        }
        long now = System.currentTimeMillis();
        long[] r = reseats.computeIfAbsent(id, k -> new long[] {now, 0});
        if (now - r[0] > RESEAT_WINDOW) {
            r[0] = now;
            r[1] = 0;
        }
        if (++r[1] > MAX_RESEATS) {
            log.info(player.getName() + " was taken off their seat " + MAX_RESEATS + " times in a minute; they stand until the next seat change");
            BlockDisplay mount = mounts.remove(id);
            chairs.remove(id);
            if (mount != null) {
                mount.remove();
                removed++;
            }
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline() || !chairs.containsKey(id) || player.isInsideVehicle() || player.isDead()
                    || !player.getWorld().equals(chair.getWorld())) {
                return;
            }
            BlockDisplay mount = mounts.get(id);
            boolean ok = false;
            if (mount != null && mount.isValid()) {
                try {
                    ok = mount.addPassenger(player);
                } catch (RuntimeException ignored) {
                    ok = false;
                }
            }
            if (!ok) {
                Location keep = chair.clone();
                long[] counts = reseats.get(id);
                ok = seat(player, keep);
                if (counts != null) {
                    reseats.put(id, counts);
                }
            }
            if (ok) {
                reseated++;
            }
        });
    }

    /** Removes every mount (the auction is over, the plugin stops). Players stand up first. */
    public void removeAll() {
        for (UUID id : new ArrayList<>(mounts.keySet())) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                unseat(p);
            } else {
                BlockDisplay mount = mounts.remove(id);
                if (mount != null && mount.isValid()) {
                    mount.remove();
                    removed++;
                }
            }
        }
        mounts.clear();
        chairs.clear();
        reseats.clear();
    }

    /** Removes tagged mounts that belong to nobody (left by a crash), in loaded chunks. */
    public int sweep() {
        int n = 0;
        for (World w : Bukkit.getWorlds()) {
            n += sweep(w.getEntitiesByClass(BlockDisplay.class));
        }
        return n;
    }

    /** Removes the tagged mounts among these entities that belong to nobody. */
    public int sweep(Iterable<? extends Entity> entities) {
        int n = 0;
        List<Entity> stale = new ArrayList<>();
        for (Entity e : entities) {
            if (isSeat(e) && !mounts.containsValue(e)) {
                stale.add(e);
            }
        }
        for (Entity e : stale) {
            for (Entity passenger : new ArrayList<>(e.getPassengers())) {
                if (passenger instanceof Player p) {
                    releasing.add(p.getUniqueId());
                    try {
                        e.removePassenger(p);
                    } finally {
                        releasing.remove(p.getUniqueId());
                    }
                }
            }
            e.remove();
            removed++;
            n++;
        }
        return n;
    }

    private static void quietly(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException ignored) {
            // optional
        }
    }

    public int count() {
        int n = 0;
        for (BlockDisplay d : mounts.values()) {
            if (d.isValid()) {
                n++;
            }
        }
        return n;
    }

    public String diagnostics() {
        return "Seats (sitting): " + count() + " mounts now, " + created + " created, " + removed + " removed, " + refused
                + " stand-ups refused, " + reseated + " put back, " + failures + " failures";
    }

    public long created() {
        return created;
    }

    public long removedCount() {
        return removed;
    }

    public long failures() {
        return failures;
    }
}
