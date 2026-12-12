package com.cuffcl.blackmarket.quest;

import com.cuffcl.blackmarket.quest.QuestDefinition.Type;
import com.cuffcl.blackmarket.util.Chunks;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.player.PlayerFishEvent;

/**
 * Turns gameplay into quest progress. Everything is checked on the server; events cancelled by
 * protection plugins (Lands, WorldGuard) never count because handlers run at MONITOR and ignore
 * cancelled events.
 */
public final class QuestListener implements Listener {
    private static final Set<SpawnReason> FARM_REASONS = Set.of(SpawnReason.SPAWNER, SpawnReason.SPAWNER_EGG,
            SpawnReason.TRIAL_SPAWNER, SpawnReason.DISPENSE_EGG, SpawnReason.BUILD_IRONGOLEM, SpawnReason.BUILD_SNOWMAN,
            SpawnReason.BUILD_WITHER, SpawnReason.CUSTOM, SpawnReason.COMMAND);

    private final QuestService quests;
    private final PlacedBlockTracker placed = new PlacedBlockTracker(50_000);
    private final Supplier<List<String>> exploreWorlds;
    private final Map<UUID, Long> lastChunk = new HashMap<>();
    private final Map<UUID, Set<Long>> visited = new HashMap<>();
    private String visitedPeriod = "";
    private boolean ignoreFarmMobs = true;

    public QuestListener(QuestService quests, Supplier<List<String>> exploreWorlds) {
        this.quests = quests;
        this.exploreWorlds = exploreWorlds;
    }

    public void configure(boolean ignoreFarmMobs) {
        this.ignoreFarmMobs = ignoreFarmMobs;
    }

    private boolean eligible(Player player) {
        return player.getGameMode() == GameMode.SURVIVAL || player.getGameMode() == GameMode.ADVENTURE;
    }

    private void progress(Player player, Type type, String target, int amount) {
        quests.progress(player.getUniqueId(), type, target, amount,
                quest -> quest.permission().isEmpty() || player.hasPermission(quest.permission()));
    }

    /** Progress reported by other parts of the plugin (market found, purchase, minigames). */
    public void report(Player player, Type type, String target) {
        progress(player, type, target, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        Block b = event.getBlock();
        placed.placed(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Block b = event.getBlock();
        boolean wasPlaced = placed.brokenWasPlaced(b.getWorld().getUID(), b.getX(), b.getY(), b.getZ());
        Player player = event.getPlayer();
        if (!eligible(player)) {
            return;
        }
        if (b.getBlockData() instanceof Ageable ageable) {
            // crops count only when fully grown; replanting and breaking seedlings gives nothing
            if (ageable.getAge() >= ageable.getMaximumAge()) {
                progress(player, Type.HARVEST, b.getType().name(), 1);
            }
            return;
        }
        if (!wasPlaced) {
            progress(player, Type.MINE, b.getType().name(), 1);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFish(PlayerFishEvent event) {
        if (event.getState() != PlayerFishEvent.State.CAUGHT_FISH || !eligible(event.getPlayer())) {
            return;
        }
        String target = event.getCaught() instanceof Item item ? item.getItemStack().getType().name() : "UNKNOWN";
        progress(event.getPlayer(), Type.FISH, target, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onKill(EntityDeathEvent event) {
        LivingEntity entity = event.getEntity();
        Player killer = entity.getKiller();
        if (killer == null || entity instanceof Player || !eligible(killer)) {
            return;
        }
        if (ignoreFarmMobs && FARM_REASONS.contains(entity.getEntitySpawnReason())) {
            return;
        }
        progress(killer, Type.KILL, entity.getType().name(), 1);
    }

    /**
     * Exploration, checked once a second instead of on every movement packet: a chunk the player has
     * not been in during this period counts once.
     */
    public void tick(String periodKey) {
        if (!periodKey.equals(visitedPeriod)) {
            visitedPeriod = periodKey;
            visited.clear();
            lastChunk.clear();
        }
        List<String> worlds = exploreWorlds.get();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!eligible(player) || !quests.loaded(player.getUniqueId()) || !worlds.contains(player.getWorld().getName())) {
                continue;
            }
            Location l = player.getLocation();
            long key = Chunks.keyOfBlock(l.getBlockX(), l.getBlockZ());
            Long last = lastChunk.put(player.getUniqueId(), key);
            if (last == null) {
                // the chunk a player starts in does not count
                visited.computeIfAbsent(player.getUniqueId(), k -> new HashSet<>()).add(key);
                continue;
            }
            if (last != key) {
                Set<Long> seen = visited.computeIfAbsent(player.getUniqueId(), k -> new HashSet<>());
                if (seen.size() < 20_000 && seen.add(key)) {
                    progress(player, Type.EXPLORE, null, 1);
                }
            }
        }
    }

    public void forget(UUID player) {
        lastChunk.remove(player);
        // visited chunks are kept for the period so relogging cannot be used to count chunks twice
    }
}
