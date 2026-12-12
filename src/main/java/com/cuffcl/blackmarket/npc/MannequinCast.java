package com.cuffcl.blackmarket.npc;

import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/**
 * Auction NPCs without FancyNpcs: vanilla mannequins (player-shaped, default skin). They are not saved
 * with the world (non-persistent), cannot be hurt or pushed, have no AI, and carry a tag so leftovers
 * after a crash are removed on the next start ({@link #sweep}).
 */
public final class MannequinCast implements AuctionCast, Listener {
    private final NamespacedKey tag;
    private final Map<String, Mannequin> npcs = new LinkedHashMap<>();
    private final Map<String, Consumer<Player>> clicks = new LinkedHashMap<>();

    public MannequinCast(Plugin plugin) {
        this.tag = new NamespacedKey(plugin, "auction_npc");
    }

    @Override
    public String kind() {
        return "built-in mannequins";
    }

    @Override
    public void spawn(String id, Location at, String name, String skin, ItemStack mainHand, Consumer<Player> onClick) {
        remove(id);
        Mannequin m = at.getWorld().spawn(at, Mannequin.class, e -> {
            e.setPersistent(false);
            e.setInvulnerable(true);
            e.setImmovable(true);
            e.setAI(false);
            e.setGravity(false);
            e.setSilent(true);
            e.setCollidable(false);
            e.customName(Text.item(name));
            e.setCustomNameVisible(true);
            e.getPersistentDataContainer().set(tag, PersistentDataType.STRING, id);
            if (mainHand != null) {
                e.getEquipment().setItem(EquipmentSlot.HAND, mainHand);
            }
        });
        npcs.put(id, m);
        if (onClick != null) {
            clicks.put(id, onClick);
        }
    }

    @Override
    public void look(String id, Location target) {
        Mannequin m = npcs.get(id);
        if (m == null || !m.isValid() || !m.getWorld().equals(target.getWorld())) {
            return;
        }
        Location from = m.getEyeLocation();
        double dx = target.getX() - from.getX();
        double dy = target.getY() - from.getY();
        double dz = target.getZ() - from.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
        m.setRotation(yaw, pitch);
    }

    @Override
    public void swing(String id) {
        Mannequin m = npcs.get(id);
        if (m != null && m.isValid()) {
            m.swingMainHand();
        }
    }

    @Override
    public void crouch(String id, boolean down) {
        Mannequin m = npcs.get(id);
        if (m != null && m.isValid()) {
            try {
                m.setPose(down ? Pose.SNEAKING : Pose.STANDING, down);
            } catch (RuntimeException ignored) {
                // a pose this entity does not take: no gesture
            }
        }
    }

    @Override
    public Location where(String id) {
        Mannequin m = npcs.get(id);
        return m == null ? null : m.getLocation();
    }

    @Override
    public int count() {
        npcs.values().removeIf(m -> !m.isValid());
        return npcs.size();
    }

    private void remove(String id) {
        Mannequin old = npcs.remove(id);
        clicks.remove(id);
        if (old != null) {
            old.remove();
        }
    }

    @Override
    public void removeAll() {
        for (Mannequin m : new ArrayList<>(npcs.values())) {
            m.remove();
        }
        npcs.clear();
        clicks.clear();
    }

    /** Removes mannequins left over from a crash, in loaded chunks. */
    public int sweep() {
        int removed = 0;
        for (World world : Bukkit.getWorlds()) {
            List<Entity> found = new ArrayList<>();
            for (Mannequin m : world.getEntitiesByClass(Mannequin.class)) {
                if (m.getPersistentDataContainer().has(tag, PersistentDataType.STRING) && !npcs.containsValue(m)) {
                    found.add(m);
                }
            }
            for (Entity e : found) {
                e.remove();
                removed++;
            }
        }
        return removed;
    }

    @EventHandler(ignoreCancelled = true)
    public void onInteract(PlayerInteractEntityEvent event) {
        String id = event.getRightClicked().getPersistentDataContainer().get(tag, PersistentDataType.STRING);
        if (id == null) {
            return;
        }
        event.setCancelled(true);
        Consumer<Player> click = clicks.get(id);
        if (click != null && event.getHand() == EquipmentSlot.HAND) {
            click.accept(event.getPlayer());
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity().getPersistentDataContainer().has(tag, PersistentDataType.STRING)) {
            event.setCancelled(true);
        }
    }
}
