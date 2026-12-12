package com.cuffcl.blackmarket.npc;

import de.oliver.fancynpcs.api.FancyNpcsPlugin;
import de.oliver.fancynpcs.api.Npc;
import de.oliver.fancynpcs.api.NpcData;
import java.util.ArrayList;
import java.util.UUID;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * The merchant as a FancyNpcs NPC, created through the FancyNpcs API. It is never saved to FancyNpcs'
 * own files, so nothing is left behind after the event or a restart. Only loaded when FancyNpcs is
 * installed.
 */
public final class FancyNpcsMerchant implements MerchantPresenter.Body {
    static final String PREFIX = "blackmarket_merchant_";
    private static final UUID CREATOR = new UUID(0L, 0L);

    private final Plugin plugin;
    private Npc npc;
    private final HiddenNameTag nameTag = new HiddenNameTag();

    public FancyNpcsMerchant(Plugin plugin) {
        this.plugin = plugin;
    }

    /** Removes merchants left over from a plugin reload. */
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
    public void spawn(String eventId, Location location, MerchantPresenter.Look look, Consumer<Player> onClick) {
        remove();
        NpcData data = new NpcData(PREFIX + eventId, CREATOR, location);
        // "<empty>" makes FancyNpcs hide the name tag (team visibility NEVER): the hologram shows the name, and
        // scores other plugins put under player names (hearts) are hidden with it
        data.setDisplayName(look.showName() ? look.name() : "<empty>");
        data.setTurnToPlayer(look.turnToPlayer());
        data.setCollidable(false);
        data.setShowInTab(false);
        if (look.skin() != null && !look.skin().isBlank()) {
            data.setSkin(look.skin());
        }
        // FancyNpcs may report the click from its own thread; the shop must open on the server thread
        data.setOnClick(player -> {
            if (Bukkit.isPrimaryThread()) {
                onClick.accept(player);
            } else if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, () -> onClick.accept(player));
            }
        });
        Npc created = FancyNpcsPlugin.get().getNpcAdapter().apply(data);
        created.setSaveToFile(false);
        FancyNpcsPlugin.get().getNpcManager().registerNpc(created);
        created.create();
        created.spawnForAll();
        this.npc = created;
        // the hologram shows the name: the NPC's own name tag (and any score under it, such as hearts) is hidden
        String profile = look.showName() ? null : HiddenNameTag.profileName(created);
        if (!look.showName() && profile == null) {
            plugin.getLogger().warning("The FancyNpcs merchant's internal name could not be read (another FancyNpcs version?),"
                    + " so its name tag cannot be hidden: scores under names, such as hearts, may show over it");
        }
        nameTag.start(profile);
        nameTag.update(location, Bukkit.getOnlinePlayers());
    }

    @Override
    public void ensure(Location location) {
        // FancyNpcs shows its NPCs to players by itself; the hidden name tag is sent here (see HiddenNameTag)
        if (npc != null) {
            nameTag.update(location, Bukkit.getOnlinePlayers());
        }
    }

    @Override
    public boolean present() {
        return npc != null;
    }

    @Override
    public void remove() {
        nameTag.stop();
        if (npc != null) {
            try {
                npc.removeForAll();
                FancyNpcsPlugin.get().getNpcManager().removeNpc(npc);
            } finally {
                npc = null;
            }
        }
    }
}
