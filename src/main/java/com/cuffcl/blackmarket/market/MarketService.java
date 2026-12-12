package com.cuffcl.blackmarket.market;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.announce.AnnouncementQueue.Priority;
import com.cuffcl.blackmarket.api.event.BlackMarketDespawnEvent;
import com.cuffcl.blackmarket.api.event.BlackMarketDiscoverEvent;
import com.cuffcl.blackmarket.api.event.BlackMarketSpawnEvent;
import com.cuffcl.blackmarket.api.event.BlackMarketZoneChangeEvent;
import com.cuffcl.blackmarket.cinematic.ArrivalCinematic;
import com.cuffcl.blackmarket.location.LocationFinder;
import com.cuffcl.blackmarket.location.LocationSettings;
import com.cuffcl.blackmarket.location.SpawnWeights;
import com.cuffcl.blackmarket.map.MapService.ZoneView;
import com.cuffcl.blackmarket.map.MapSettings;
import com.cuffcl.blackmarket.npc.MerchantThemes;
import com.cuffcl.blackmarket.quest.QuestDefinition;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.shop.ShopService.Selection;
import com.cuffcl.blackmarket.shop.ShopStore;
import com.cuffcl.blackmarket.tier.MarketTier;
import com.cuffcl.blackmarket.tier.TierSettings;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.zone.Circle;
import com.cuffcl.blackmarket.zone.ZonePlan;
import com.cuffcl.blackmarket.zone.ZonePlanner;
import com.cuffcl.blackmarket.zone.ZoneStage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import net.kyori.adventure.sound.Sound;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/**
 * The market state machine. Runs on the main thread, driven by one task that ticks once a second.
 *
 * <p>There is never more than one market: a new one can only start from INACTIVE or SCHEDULING, and an
 * event that was running when the server stopped is either resumed (same place, same search circles,
 * the phase that matches the clock) or closed during RECOVERY before anything new is scheduled.
 */
public final class MarketService {
    private static final String KV_NEXT = "next_spawn_at";
    /** Why the stored time was set: "auto", "staff" or "retry"; restored with it after a restart. */
    private static final String KV_NEXT_KIND = "next_spawn_kind";
    private static final String KV_ROTATION = "rotation_counter";

    private final BlackMarketPlugin plugin;
    private final Random random;
    private MarketState state = MarketState.INACTIVE;
    private MarketEvent current;
    private long nextSpawnAt;
    private boolean manualSchedule;
    private boolean waitingForPlayers;
    private boolean retrying;
    private int lowWeightPostpones;
    private long closingUntil;
    private String closeReason = "EXPIRED";
    private String lastFailure;
    private long lastFailureAt;
    private long ticks;
    private final Set<UUID> discovered = new HashSet<>();
    private long spawned;
    private MarketTier currentTier = MarketTier.plain();
    private final Map<String, Long> tierCounts = new LinkedHashMap<>();

    public MarketService(BlackMarketPlugin plugin, Random random) {
        this.plugin = plugin;
        this.random = random;
    }

    // ---------------------------------------------------------------- queries

    public MarketState state() {
        return state;
    }

    public MarketEvent current() {
        return current;
    }

    /** Id of the running market, or "-" when none. */
    public String currentId() {
        return current == null ? "-" : current.id();
    }

    /** The tier of the running market (the base tier when none runs). */
    public MarketTier currentTier() {
        return current == null ? plugin.tiers().base() : currentTier;
    }

    /** How many markets of each tier opened since the server started. */
    public Map<String, Long> tierCounts() {
        return Collections.unmodifiableMap(tierCounts);
    }

    public boolean active() {
        return state == MarketState.ACTIVE && current != null;
    }

    public long nextSpawnAt() {
        return state == MarketState.SCHEDULING ? nextSpawnAt : 0;
    }

    /** Everything /blackmarket when needs, from the scheduler itself. */
    public WhenReport.Scheduler whenState(int online) {
        return new WhenReport.Scheduler(state, nextSpawnAt(), current == null ? 0 : current.endsAt(), manualSchedule, waitingForPlayers,
                retrying, auto(), cfg().getInt("market.min-players", 1), online, Math.max(0, Math.min(1, cfg().getDouble("market.spawn-chance", 1.0))));
    }

    public String lastFailure() {
        return lastFailure;
    }

    public long lastFailureAt() {
        return lastFailureAt;
    }

    public long spawnedCount() {
        return spawned;
    }

    public boolean hasDiscovered(UUID player) {
        return discovered.contains(player);
    }

    private YamlConfiguration cfg() {
        return plugin.configs().main();
    }

    private boolean auto() {
        return cfg().getBoolean("market.auto-events", true);
    }

    private long now() {
        return plugin.time().now();
    }

    private void transition(MarketState target) {
        if (state == target) {
            return;
        }
        if (!state.canMoveTo(target)) {
            throw new IllegalStateException("Black Market cannot go from " + state + " to " + target);
        }
        state = target;
    }

    // ---------------------------------------------------------------- startup and shutdown

    /** Restores or closes what was running before the restart, then starts the timer. Blocking; startup only. */
    public void start() {
        state = MarketState.RECOVERY;
        long now = now();
        List<EventStore.Stored> open = plugin.database().sync(EventStore::open);
        String storedNext = plugin.database().sync(c -> EventStore.kv(c, KV_NEXT));
        String storedKind = plugin.database().sync(c -> EventStore.kv(c, KV_NEXT_KIND));
        String storedCounter = plugin.database().sync(c -> EventStore.kv(c, KV_ROTATION));
        if (storedCounter != null) {
            try {
                plugin.shop().rotationCounter(Integer.parseInt(storedCounter));
            } catch (NumberFormatException ignored) {
                // start the cycle again
            }
        }
        try {
            // the last market places, so new markets keep away from them across restarts
            List<SpawnWeights.RecentSpot> spots = new ArrayList<>();
            for (EventStore.History h : plugin.database().sync(c -> EventStore.history(c, 100))) {
                spots.add(new SpawnWeights.RecentSpot(h.world(), h.x(), h.z(), h.startedAt()));
            }
            plugin.finder().recent(spots);
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Could not read the market history", e);
        }
        MarketEvent resume = null;
        for (EventStore.Stored stored : open) {
            MarketEvent e = stored.event();
            boolean usable = resume == null && EventStore.ACTIVE.equals(stored.state()) && e.endsAt() > now + 5000
                    && cfg().getBoolean("market.resume-after-restart", true) && Bukkit.getWorld(e.world()) != null;
            if (usable) {
                resume = e;
            } else {
                String reason = e.endsAt() <= now + 5000 ? "EXPIRED" : resume != null ? "DUPLICATE" : "RESTART";
                plugin.database().sync(c -> {
                    EventStore.end(c, e.id(), reason, now);
                    return null;
                });
                plugin.getLogger().info("Closed unfinished market " + e.id() + " (" + reason + ")");
            }
        }
        if (resume != null) {
            MarketEvent e = resume;
            current = e;
            MarketTier stored = plugin.tiers().get(e.tier());
            currentTier = stored == null ? plugin.tiers().base() : stored;
            int phase = e.plan().phaseAt(e.elapsedSeconds(now));
            if (phase != e.phase()) {
                e.phase(phase);
                plugin.database().submit(c -> {
                    EventStore.phase(c, e.id(), phase);
                    return null;
                });
            }
            plugin.shop().restore(e.id(), e.rotation());
            discovered.clear();
            if (e.discoveredBy() != null) {
                discovered.add(e.discoveredBy());
            }
            present(e, false);
            plugin.map().show(view(e), now);
            transition(MarketState.ACTIVE);
            plugin.getLogger().info("Resumed market " + e.id() + " in phase " + (phase + 1) + "/" + e.plan().size() + ", "
                    + Text.duration(e.remainingSeconds(now)) + " left");
            return;
        }
        plugin.map().clear();
        transition(MarketState.INACTIVE);
        long next = 0;
        try {
            next = storedNext == null ? 0 : Long.parseLong(storedNext);
        } catch (NumberFormatException ignored) {
            // schedule fresh
        }
        boolean byStaff = "staff".equals(storedKind);
        // a time set by staff also comes back when automatic markets are off
        if (next > now && (auto() || byStaff)) {
            nextSpawnAt = next;
            manualSchedule = byStaff;
            retrying = "retry".equals(storedKind);
            transition(MarketState.SCHEDULING);
        } else if (auto()) {
            schedule(randomInterval(), false);
        }
    }

    /** Plugin disable: removes what is visible. A running event stays stored so it can resume. */
    public void shutdown() {
        long now = now();
        if (current != null && (state == MarketState.CLOSING || state == MarketState.CLEANUP)) {
            String id = current.id();
            try {
                plugin.database().sync(c -> {
                    EventStore.end(c, id, closeReason, now);
                    return null;
                });
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Could not store the end of market " + id, e);
            }
        }
        plugin.presenter().remove();
        plugin.map().shutdown();
        plugin.announcer().hideBossbar();
    }

    // ---------------------------------------------------------------- the loop

    /** Once a second. */
    public void tick() {
        ticks++;
        long now = now();
        switch (state) {
            case INACTIVE -> {
                if (auto()) {
                    schedule(randomInterval(), false);
                }
            }
            case SCHEDULING -> {
                if (!auto() && !manualSchedule) {
                    nextSpawnAt = 0;
                    transition(MarketState.INACTIVE);
                } else if (now >= nextSpawnAt) {
                    if (Bukkit.getOnlinePlayers().size() < cfg().getInt("market.min-players", 1)) {
                        // nobody to play: look again in a minute, without noise
                        nextSpawnAt = now + 60_000;
                        waitingForPlayers = true;
                    } else if (!manualSchedule && random.nextDouble() >= cfg().getDouble("market.spawn-chance", 1.0)) {
                        plugin.getLogger().info("This Black Market was skipped by chance (market.spawn-chance)");
                        schedule(randomInterval(), false);
                    } else {
                        spawn(null);
                    }
                }
            }
            case ACTIVE -> activeTick(now);
            case CLOSING -> {
                if (now >= closingUntil) {
                    cleanup();
                }
            }
            default -> { }
        }
        plugin.map().tick(now);
    }

    private void activeTick(long now) {
        MarketEvent e = current;
        if (now >= e.endsAt()) {
            close("EXPIRED");
            return;
        }
        long elapsed = e.elapsedSeconds(now);
        int phase = e.plan().phaseAt(elapsed);
        if (phase != e.phase()) {
            changePhase(e, phase, now);
        }
        plugin.presenter().tick(Text.duration(e.remainingSeconds(now)));
        if (ticks % 2 == 0) {
            checkDiscovery(e, now);
        }
        MapSettings ms = plugin.map().settings();
        if (ms.reveal() == MapSettings.RevealPolicy.FINAL_MINUTES) {
            plugin.map().revealExact(e.x() + 0.5, e.z() + 0.5, e.discoveredBy() != null, now);
        }
        int every = Math.max(1, cfg().getInt("announcements.bossbar-update-seconds", 5));
        if (plugin.announcer().bossbarEnabled() && ticks % every == 0) {
            Circle c = e.plan().zone(e.phase()).circle();
            float progress = (float) (e.endsAt() - now) / Math.max(1, e.endsAt() - e.startedAt());
            plugin.announcer().bossbar(plugin.messages().get("bossbar", "radius", Text.number(Math.round(c.radius())), "time",
                    Text.duration(e.remainingSeconds(now))), progress);
        }
    }

    private void changePhase(MarketEvent e, int phase, long now) {
        e.phase(phase);
        plugin.database().submit(c -> {
            EventStore.phase(c, e.id(), phase);
            return null;
        });
        // the map and the chat line change together
        plugin.map().show(view(e), now);
        Circle circle = e.plan().zone(phase).circle();
        Bukkit.getPluginManager().callEvent(new BlackMarketZoneChangeEvent(e.id(), phase, e.world(), circle.x(), circle.z(),
                circle.radius()));
        if (plugin.map().settings().announceChanges()) {
            plugin.announcer().announce("zone-shrunk", Priority.HIGH, "radius", Text.number(Math.round(circle.radius())), "time",
                    Text.duration(e.remainingSeconds(now)));
        }
    }

    private void checkDiscovery(MarketEvent e, long now) {
        World world = Bukkit.getWorld(e.world());
        if (world == null) {
            return;
        }
        double radius = Math.max(2, cfg().getDouble("market.discovery-radius", 12));
        for (Player player : world.getPlayers()) {
            if (player.getGameMode() == GameMode.SPECTATOR || discovered.contains(player.getUniqueId())) {
                continue;
            }
            Location l = player.getLocation();
            if (e.distanceSquared(world.getName(), l.getX(), l.getZ()) > radius * radius || Math.abs(l.getY() - e.y()) > radius) {
                continue;
            }
            discovered.add(player.getUniqueId());
            // staff who looked up the real position (and exempt players) never take the first-finder place
            boolean first = e.discoveredBy() == null && plugin.firstFinder().eligible(player, e);
            if (first) {
                e.discoveredBy(player.getUniqueId());
            }
            Bukkit.getPluginManager().callEvent(new BlackMarketDiscoverEvent(e.id(), player, first));
            if (first) {
                boolean rewarded = plugin.firstFinder().enabled() && plugin.configs().events().getBoolean("first-finder.announce", true)
                        && (!e.staffPlaced() || plugin.configs().events().getBoolean("first-finder.staff-placed-markets", false));
                if (!rewarded && cfg().getBoolean("market.announce-discovery", true)) {
                    plugin.announcer().announce("discovered", Priority.HIGH, "player", player.getName());
                }
                plugin.firstFinder().reward(player, e, currentTier());
            }
            plugin.questListener().report(player, QuestDefinition.Type.MARKET_FIND, null);
            plugin.messages().send(player, "market.found");
            plugin.map().revealExact(e.x() + 0.5, e.z() + 0.5, true, now);
        }
    }

    // ---------------------------------------------------------------- spawning

    /** Starts a timer for the next market. */
    public void schedule(long delayMillis, boolean manual) {
        if (state.busy()) {
            return;
        }
        nextSpawnAt = now() + Math.max(1000, delayMillis);
        manualSchedule = manual;
        waitingForPlayers = false;
        retrying = false;
        long value = nextSpawnAt;
        String kind = manual ? "staff" : "auto";
        plugin.database().submit(c -> {
            EventStore.kv(c, KV_NEXT, Long.toString(value));
            EventStore.kv(c, KV_NEXT_KIND, kind);
            return null;
        });
        if (state == MarketState.INACTIVE) {
            transition(MarketState.SCHEDULING);
        }
    }

    public long randomInterval() {
        double min = Math.max(0.1, cfg().getDouble("market.interval-min-minutes", 180));
        double max = Math.max(min, cfg().getDouble("market.interval-max-minutes", 300));
        return Math.round((min + random.nextDouble() * (max - min)) * 60_000);
    }

    /**
     * Opens a market now.
     *
     * @param fixed where to put the merchant, or null to search for a safe place
     * @return null on success, otherwise why it did not start
     */
    public CompletableFuture<String> spawn(Location fixed) {
        return spawn(fixed, null);
    }

    /**
     * Opens a market now, of a given tier (staff) or of a tier drawn by weight ({@code tierId} null).
     */
    public CompletableFuture<String> spawn(Location fixed, String tierId) {
        if (state.busy()) {
            return CompletableFuture.completedFuture("a market is already " + state.name().toLowerCase());
        }
        TierSettings tiers = plugin.tiers();
        TierSettings.Choice choice;
        if (tierId != null) {
            MarketTier forced = tiers.get(tierId);
            if (forced == null) {
                return CompletableFuture.completedFuture("unknown tier '" + tierId + "'");
            }
            choice = tiers.resolve(forced, t -> plugin.shop().canOffer(t));
        } else {
            choice = tiers.choose(random, t -> plugin.shop().canOffer(t));
        }
        if (choice.downgraded()) {
            plugin.getLogger().info("Market tier '" + choice.drawn().id() + "' was drawn but cannot keep its promise (no eligible item in its"
                    + " rotation); this market is '" + choice.tier().id() + "'");
        }
        MarketTier tier = choice.tier();
        transition(MarketState.SPAWNING);
        manualSchedule = false;
        waitingForPlayers = false;
        retrying = false;
        CompletableFuture<String> out = new CompletableFuture<>();
        if (fixed != null) {
            create(fixed.getWorld(), fixed.getBlockX(), fixed.getBlockY(), fixed.getBlockZ(), null, null, tier, true, out);
            return out;
        }
        // with selection.fallback: POSTPONE, low-weight places are refused a few times, then accepted
        boolean acceptLowWeight = lowWeightPostpones >= plugin.locationSettings().weights().maxPostpones();
        plugin.finder().find(acceptLowWeight).whenComplete((result, error) -> {
            if (state != MarketState.SPAWNING) {
                out.complete("cancelled");
                return;
            }
            if (result != null && result.lowWeightPostponed()) {
                lowWeightPostpones++;
                failSpawn("Only low-weight places were found for the Black Market (postponement " + lowWeightPostpones + " of "
                        + plugin.locationSettings().weights().maxPostpones() + "): " + result.summary(), out);
                return;
            }
            if (error != null || result == null || !result.success()) {
                String why = error != null ? "search error: " + error : result == null ? "search failed" : result.summary();
                failSpawn("No safe place for the Black Market: " + why, out);
                // the full explanation with measured examples, at most once every 30 minutes
                if (result != null && plugin.finder().detailLogDue()) {
                    plugin.finder().explain(result).forEach(line -> plugin.getLogger().warning("  " + line));
                    plugin.getLogger().warning("  For one exact position use: blackmarket admin terrain <world> <x> <z>");
                }
                return;
            }
            lowWeightPostpones = 0;
            LocationFinder.Found found = result.found();
            plugin.getLogger().info("Black Market location " + result.summary());
            if (found.weight() != null) {
                plugin.getLogger().info("  biome " + found.biome() + ", weight " + found.weight().describe());
            }
            // the chosen place may have been examined a few ticks ago: load its chunk without blocking the server
            found.world().getChunkAtAsync(found.x() >> 4, found.z() >> 4, false).whenComplete((chunk, loadError) -> plugin.main().execute(() -> {
                if (state != MarketState.SPAWNING) {
                    out.complete("cancelled");
                    return;
                }
                create(found.world(), found.x(), found.y(), found.z(), found.biome(),
                        found.weight() == null ? null : found.weight().describe(), tier, false, out);
            }));
        });
        return out;
    }

    /** The last markets for staff, newest first. */
    public CompletableFuture<List<EventStore.History>> history(int limit) {
        CompletableFuture<List<EventStore.History>> out = new CompletableFuture<>();
        plugin.database().submit(c -> EventStore.history(c, limit)).whenComplete((list, error) -> plugin.main().execute(() -> {
            if (error != null) {
                out.completeExceptionally(error);
            } else {
                out.complete(list);
            }
        }));
        return out;
    }

    private void failSpawn(String reason, CompletableFuture<String> out) {
        lastFailure = reason;
        lastFailureAt = now();
        plugin.getLogger().warning(reason + ". The event is postponed.");
        transition(auto() ? MarketState.SCHEDULING : MarketState.INACTIVE);
        if (state == MarketState.SCHEDULING) {
            nextSpawnAt = now() + Math.round(Math.max(0.2, cfg().getDouble("market.retry-minutes", 5)) * 60_000);
            retrying = true;
            long value = nextSpawnAt;
            plugin.database().submit(c -> {
                EventStore.kv(c, KV_NEXT, Long.toString(value));
                EventStore.kv(c, KV_NEXT_KIND, "retry");
                return null;
            });
        }
        out.complete(reason);
    }

    private void create(World world, int x, int y, int z, String foundBiome, String weightText, MarketTier chosenTier, boolean staffPlaced,
                        CompletableFuture<String> out) {
        try {
            long now = now();
            Selection selection = plugin.shop().select(random, chosenTier);
            MarketTier tier = chosenTier;
            if (!keepsPromise(tier, selection)) {
                // cannot happen after canOffer(), unless an item could not be read: never promise what is not in stock
                plugin.getLogger().warning("Market tier '" + tier.id() + "' could not fill its promised item; opening a '"
                        + plugin.tiers().base().id() + "' market instead");
                tier = plugin.tiers().base();
                selection = plugin.shop().select(random, tier);
            }
            double minutes = tier.durationMinutes() > 0 ? tier.durationMinutes() : cfg().getDouble("market.duration-minutes", 30);
            long duration = Math.round(Math.max(0.5, minutes) * 60_000);
            MapSettings ms = plugin.map().settings();
            List<ZoneStage> stages = new ArrayList<>();
            for (ZoneStage stage : ms.stages()) {
                if (stages.isEmpty() || stage.startSeconds() * 1000L < duration) {
                    stages.add(stage);
                }
            }
            LocationSettings ls = plugin.locationSettings();
            LocationSettings.Area area = plugin.finder().area(world, ls);
            ZonePlanner.Bounds bounds = area == null ? ZonePlanner.Bounds.NONE
                    : new ZonePlanner.Bounds(area.minX(), area.minZ(), area.maxX(), area.maxZ());
            ZonePlan plan = ZonePlanner.plan(x + 0.5, z + 0.5, stages, bounds, ms.plannerOptions(), random);
            String biome = foundBiome != null ? foundBiome : world.getBiome(x, y, z).key().asString();
            // location hints (biome, height, half of the zone) were removed in 1.0.3: players use the live map
            List<String> clues = List.of();
            String id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            List<Integer> rotation = selection.items().stream().map(i -> i.id()).toList();
            MarketEvent event = new MarketEvent(id, world.getName(), x, y, z, now, now + duration, plan, 0, rotation,
                    selection.rotationName(), clues, null).tier(tier.id()).staffPlaced(staffPlaced);
            MarketTier finalTier = tier;
            Selection finalSelection = selection;
            BlackMarketSpawnEvent call = new BlackMarketSpawnEvent(id, new Location(world, x + 0.5, y, z + 0.5), event.endsAt(),
                    plan.zone(0).circle().radius());
            Bukkit.getPluginManager().callEvent(call);
            if (call.isCancelled()) {
                failSpawn("The market was cancelled by another plugin", out);
                return;
            }
            int counter = plugin.shop().rotationCounter();
            plugin.database().submit(c -> {
                // the event and its stock are stored together: either the market exists completely or not at all
                EventStore.insert(c, event);
                EventStore.annotate(c, id, biome, weightText);
                ShopStore.initStock(c, id, finalSelection.items());
                EventStore.kv(c, KV_ROTATION, Integer.toString(counter));
                EventStore.kv(c, KV_NEXT, "0");
                return null;
            }).whenComplete((v, error) -> plugin.main().execute(() -> {
                if (state != MarketState.SPAWNING) {
                    out.complete("cancelled");
                    return;
                }
                if (error != null) {
                    plugin.getLogger().log(Level.SEVERE, "Could not store the new market", error);
                    failSpawn("database error while creating the market", out);
                    return;
                }
                activate(event, finalSelection, finalTier);
                out.complete(null);
            }));
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not create the market", e);
            failSpawn("internal error: " + e, out);
        }
    }

    /** Whether the stock holds the item the tier promises. */
    static boolean keepsPromise(MarketTier tier, Selection selection) {
        ShopItem.Rarity required = tier.required();
        if (required == null) {
            return true;
        }
        for (ShopItem item : selection.items()) {
            if (item.rarity().ordinal() >= required.ordinal()) {
                return true;
            }
        }
        return false;
    }

    private void activate(MarketEvent event, Selection selection, MarketTier tier) {
        current = event;
        currentTier = tier;
        tierCounts.merge(tier.id(), 1L, Long::sum);
        discovered.clear();
        nextSpawnAt = 0;
        spawned++;
        plugin.finder().recordSpawn(event.world(), event.x(), event.z(), event.startedAt());
        plugin.shop().open(event.id(), selection.items());
        long now = now();
        plugin.map().show(view(event), now);
        transition(MarketState.ACTIVE);
        World world = Bukkit.getWorld(event.world());
        if (world != null) {
            Location at = new Location(world, event.x() + 0.5, event.y(), event.z() + 0.5);
            // the merchant appears right away, or at the end of the arrival cinematic of a very rare market
            plugin.arrival().play(tier, keepsPromise(tier, selection), at, () -> {
                if (current == event && state == MarketState.ACTIVE) {
                    present(event, true);
                }
            });
        }
        Circle circle = event.plan().zone(0).circle();
        plugin.announcer().announce(tier.announcement(), Priority.CRITICAL, "radius", Text.number(Math.round(circle.radius())), "time",
                Text.duration(event.remainingSeconds(now)), "tier", Text.mm(tier.coloredName()));
        tierSound(tier);
        Bukkit.getPluginManager().callEvent(new BlackMarketZoneChangeEvent(event.id(), 0, event.world(), circle.x(), circle.z(),
                circle.radius()));
        plugin.getLogger().info("Black Market " + event.id() + " opened: tier '" + tier.id() + "', " + selection.items().size()
                + " items (rotation '" + selection.rotationName() + "'), " + event.plan().size() + " search zones");
    }

    /** The tier's sound, once, for every player who receives announcements, at their own position. */
    private void tierSound(MarketTier tier) {
        Sound sound = ArrivalCinematic.sound(tier.sound());
        if (sound == null) {
            return;
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (plugin.announcer().receives(p)) {
                p.playSound(sound, Sound.Emitter.self());
            }
        }
    }

    private void present(MarketEvent event, boolean effects) {
        World world = Bukkit.getWorld(event.world());
        if (world == null) {
            return;
        }
        Location at = new Location(world, event.x() + 0.5, event.y(), event.z() + 0.5);
        MarketTier tier = event == current ? currentTier : plugin.tiers().get(event.tier());
        if (tier != null) {
            plugin.presenter().override(tier.merchantName(), tier.merchantSkin(), tier.coloredName());
        }
        // 1.0.12: the merchant's look for this region; the same market always gets the same look (also after a restart)
        try {
            MerchantThemes themes = plugin.merchantThemes();
            MerchantThemes.Choice look = plugin.lookAt(at, event.id());
            boolean themed = themes.enabled() || !themes.override().isEmpty();
            plugin.presenter().theme(look, themed, themed && themes.props());
            if (effects) {
                plugin.getLogger().info("Merchant look: " + look.theme().name() + " (" + look.reason() + ")"
                        + (look.skin().isEmpty() ? "" : ", skin " + look.skin()));
            }
        } catch (RuntimeException e) {
            plugin.presenter().theme(null, false, false);
            plugin.getLogger().log(Level.WARNING, "The merchant's regional look could not be chosen; the classic look is used", e);
        }
        plugin.presenter().spawn(event.id(), at, plugin::openShop, Text.duration(event.remainingSeconds(now())),
                effects && (tier == null || tier.effects()));
    }

    private ZoneView view(MarketEvent e) {
        MarketTier tier = plugin.tiers().get(e.tier());
        if (tier == null || tier.id().equals(plugin.tiers().base().id())) {
            return new ZoneView(e.world(), e.plan(), e.phase(), e.startedAt(), e.endsAt());
        }
        int rgb = tier.mapColor().isEmpty() ? -1 : Integer.parseInt(tier.mapColor().substring(1), 16);
        return new ZoneView(e.world(), e.plan(), e.phase(), e.startedAt(), e.endsAt(), tier.displayName(), rgb);
    }

    // ---------------------------------------------------------------- closing

    /** Closes the running market. Returns false when none is active. */
    public boolean close(String reason) {
        if (state != MarketState.ACTIVE || current == null) {
            return false;
        }
        MarketEvent e = current;
        closeReason = reason;
        transition(MarketState.CLOSING);
        closingUntil = now() + Math.round(Math.max(0, cfg().getDouble("market.closing-seconds", 3)) * 1000);
        // from this moment the database refuses purchases for this event
        plugin.database().submit(c -> {
            EventStore.state(c, e.id(), EventStore.CLOSING);
            return null;
        });
        plugin.closeShopMenus();
        plugin.arrival().cancel();
        plugin.presenter().farewell();
        plugin.announcer().announce("closed", Priority.HIGH);
        return true;
    }

    private void cleanup() {
        MarketEvent e = current;
        transition(MarketState.CLEANUP);
        try {
            plugin.presenter().remove();
            plugin.map().clear();
            plugin.shop().close();
            plugin.announcer().hideBossbar();
            long now = now();
            String reason = closeReason;
            plugin.database().submit(c -> {
                EventStore.end(c, e.id(), reason, now);
                return null;
            });
            Bukkit.getPluginManager().callEvent(new BlackMarketDespawnEvent(e.id(), reason));
            plugin.getLogger().info("Black Market " + e.id() + " closed (" + reason + ")");
        } finally {
            current = null;
            discovered.clear();
            transition(MarketState.INACTIVE);
            if (auto()) {
                schedule(randomInterval(), false);
            }
        }
    }
}
