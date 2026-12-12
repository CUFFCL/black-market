package com.cuffcl.blackmarket.npc;

import de.oliver.fancynpcs.api.FancyNpcsPlugin;
import de.oliver.fancynpcs.api.Npc;
import de.oliver.fancynpcs.api.NpcAttribute;
import de.oliver.fancynpcs.api.NpcData;
import de.oliver.fancynpcs.api.utils.NpcEquipmentSlot;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

/**
 * Auction NPCs as FancyNpcs NPCs, created through the FancyNpcs API and never saved to FancyNpcs' own
 * files. Skins are resolved and cached by FancyNpcs itself (a skin file, a player name or a URL),
 * asynchronously; until a skin has loaded the NPC shows the default skin. Only loaded when FancyNpcs is
 * installed.
 */
public final class FancyNpcsCast implements AuctionCast {
    static final String PREFIX = "blackmarket_auction_";
    private static final UUID CREATOR = new UUID(0L, 0L);

    private final Plugin plugin;
    private final Map<String, Npc> npcs = new LinkedHashMap<>();

    public FancyNpcsCast(Plugin plugin) {
        this.plugin = plugin;
    }

    /** Removes auction NPCs left over from a reload. */
    public static int removeStale() {
        int removed = 0;
        for (Npc old : new ArrayList<>(FancyNpcsPlugin.get().getNpcManager().getAllNpcs())) {
            if (old.getData().getName().startsWith(PREFIX)) {
                old.removeForAll();
                FancyNpcsPlugin.get().getNpcManager().removeNpc(old);
                removed++;
            }
        }
        return removed;
    }

    @Override
    public String kind() {
        return "FancyNpcs";
    }

    @Override
    public void spawn(String id, Location at, String name, String skin, ItemStack mainHand, Consumer<Player> onClick) {
        remove(id);
        NpcData data = new NpcData(PREFIX + id, CREATOR, at);
        data.setDisplayName(name);
        data.setTurnToPlayer(false);
        data.setCollidable(false);
        data.setShowInTab(false);
        if (skin != null && !skin.isBlank()) {
            try {
                data.setSkin(skin);
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Skin '" + skin + "' for the auction NPC " + id + " could not be used (" + e.getMessage()
                        + "); the default skin is shown");
            }
        }
        if (mainHand != null) {
            data.addEquipment(NpcEquipmentSlot.MAINHAND, mainHand);
        }
        if (onClick != null) {
            data.setOnClick(player -> {
                if (Bukkit.isPrimaryThread()) {
                    onClick.accept(player);
                } else if (plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(plugin, () -> onClick.accept(player));
                }
            });
        }
        Npc npc = FancyNpcsPlugin.get().getNpcAdapter().apply(data);
        npc.setSaveToFile(false);
        FancyNpcsPlugin.get().getNpcManager().registerNpc(npc);
        npc.create();
        npc.spawnForAll();
        npcs.put(id, npc);
    }

    @Override
    public void look(String id, Location target) {
        Npc npc = npcs.get(id);
        if (npc == null) {
            return;
        }
        Location from = npc.getData().getLocation().clone();
        if (!from.getWorld().equals(target.getWorld())) {
            return;
        }
        double dx = target.getX() - from.getX();
        double dy = target.getY() - (from.getY() + 1.62);
        double dz = target.getZ() - from.getZ();
        from.setYaw((float) Math.toDegrees(Math.atan2(-dx, dz)));
        from.setPitch((float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz))));
        npc.getData().setLocation(from);
        // only players who can see the NPC (FancyNpcs' "for all" variants fail for players in other worlds)
        for (Player p : viewers(npc)) {
            try {
                npc.move(p, false);
            } catch (RuntimeException e) {
                // a player who just left the world: nothing to update
            }
        }
    }

    @Override
    public void swing(String id) {
        Npc npc = npcs.get(id);
        if (npc == null) {
            return;
        }
        for (Player p : viewers(npc)) {
            try {
                npc.update(p, true);
            } catch (RuntimeException e) {
                // a player who just left the world: nothing to update
            }
        }
    }

    @Override
    public void crouch(String id, boolean down) {
        Npc npc = npcs.get(id);
        if (npc == null) {
            return;
        }
        try {
            NpcAttribute pose = FancyNpcsPlugin.get().getAttributeManager()
                    .getAttributeByName(EntityType.PLAYER, "pose");
            if (pose == null) {
                return;
            }
            npc.getData().addAttribute(pose, down ? "crouching" : "standing");
            for (Player p : viewers(npc)) {
                npc.update(p, false);
            }
        } catch (RuntimeException | LinkageError e) {
            // an older FancyNpcs without poses: no gesture
        }
    }

    private static List<Player> viewers(Npc npc) {
        List<Player> list = new ArrayList<>();
        World world = npc.getData().getLocation().getWorld();
        if (world == null) {
            return list;
        }
        for (Player p : world.getPlayers()) {
            if (npc.isShownFor(p)) {
                list.add(p);
            }
        }
        return list;
    }

    @Override
    public Location where(String id) {
        Npc npc = npcs.get(id);
        return npc == null ? null : npc.getData().getLocation();
    }

    @Override
    public int count() {
        return npcs.size();
    }

    private void remove(String id) {
        Npc old = npcs.remove(id);
        if (old != null) {
            old.removeForAll();
            FancyNpcsPlugin.get().getNpcManager().removeNpc(old);
        }
    }

    @Override
    public void removeAll() {
        for (String id : new ArrayList<>(npcs.keySet())) {
            try {
                remove(id);
            } catch (RuntimeException e) {
                plugin.getLogger().warning("Could not remove auction NPC " + id + ": " + e);
            }
        }
        npcs.clear();
    }
}
