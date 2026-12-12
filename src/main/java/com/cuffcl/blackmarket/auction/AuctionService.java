package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.announce.AnnouncementQueue.Priority;
import com.cuffcl.blackmarket.cinematic.CameraControl;
import com.cuffcl.blackmarket.cinematic.CameraPlan;
import com.cuffcl.blackmarket.cinematic.CinematicDirector;
import com.cuffcl.blackmarket.cinematic.HandView;
import com.cuffcl.blackmarket.cinematic.Pose;
import com.cuffcl.blackmarket.cinematic.Timeline;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.gui.Menu;
import com.cuffcl.blackmarket.integration.IntegrationInfo;
import com.cuffcl.blackmarket.market.EventStore;
import com.cuffcl.blackmarket.npc.AuctionCast;
import com.cuffcl.blackmarket.npc.MannequinCast;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Futures;
import com.cuffcl.blackmarket.util.Teleports;
import com.cuffcl.blackmarket.util.Text;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInputEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * The Underground Auction.
 *
 * <p>An auction runs through: GATHERING (announced, players opt in with /blackmarket auction join) →
 * INTRO (the cinematic) → for every lot: REVEAL → BIDDING → SOLD → COOLDOWN → ENDING (everyone is
 * returned). One auction at a time. All money moves inside {@link AuctionStore} transactions; this
 * class only decides when, and shows what happened.
 *
 * <p><b>Seats.</b> Every participant sits in a real chair (see {@link SeatMounts}): the vanilla sitting
 * pose, the stage in front, movement keys locked by the seat, the mouse free. Everybody is in the same
 * room in their own game mode and sees everybody else; the introduction moves their view, never their
 * game mode (see {@link CinematicDirector}).
 *
 * <p><b>Transfers.</b> Before a player is moved into the auction world, their position and game mode
 * are stored in the database. A player who joins from inside the auction world (staff) is returned to
 * the safe return point afterwards, never left in the auction world. They are moved with normal teleports, so Multiverse-Core applies its world
 * rules and Multiverse-Inventories swaps inventories by its own group rules; this plugin never touches an
 * inventory. Items won are only delivered once the player is out of the auction world. A player who
 * disconnects is returned on their next join. If a safe transfer cannot be guaranteed (no valid arena,
 * the world is not loaded, Multiverse-Inventories' groups cannot be read), joining is refused.
 *
 * <p><b>Restart policy.</b> A lot whose bidding had already ended before the server stopped is settled:
 * the highest bid wins. Any other unfinished lot is cancelled and its held bid is refunded in full.
 * Outbid players were already refunded when they were outbid. Nothing is ever silently dropped.
 */
public final class AuctionService implements Listener {
    public enum Phase { IDLE, GATHERING, INTRO, REVEAL, BIDDING, SOLD, COOLDOWN, ENDING }

    private static final String KV_HEARTBEAT = "auction_heartbeat";
    private static final String KV_NEXT = "auction_next_at";
    private static final String KV_LAST_ITEMS = "auction_last_items";

    /** In memory: who is at the auction and where they came from. The database holds the same. */
    private record Guest(UUID uuid, Location from, GameMode mode, Location seat, int seatNo) {
    }

    private final BlackMarketPlugin plugin;
    private final Stage stage;
    private final CinematicDirector director;
    private final Map<UUID, Guest> guests = new LinkedHashMap<>();
    private final Set<UUID> transferring = new HashSet<>();
    /** Seats given to players who are still on their way (audience index). */
    private final Map<UUID, Integer> reservedSeats = new HashMap<>();
    private Seating seating = Seating.none();
    private final SeatMounts mounts;
    private final AuctionItems items;
    private final AuctionHud hud;
    private RoomLights lights = RoomLights.none();
    private boolean sitting;
    /** A new highest bid waiting to be announced (at most one announcement a second). */
    private String pendingHighName;
    private long pendingHighAmount;
    private long lastHighSound;
    /** Double sneak: when each player last pressed sneak (ms) and whether it is held. */
    private final Map<UUID, long[]> sneaks = new HashMap<>();
    /** The staff member in a cinematic test, or null; where they came from. */
    private UUID tester;
    /** The participants' own view of their arm and held items (hidden at the auction). */
    private HandView hands = HandView.none("not started");
    /** Participants this plugin took off the public live-map player list (only those: staff's own map hides stay). */
    private final Set<UUID> offMap = new HashSet<>();
    private Location testFrom;
    private BukkitTask testCleanup;
    private final Set<UUID> bidBusy = new HashSet<>();
    private final Map<UUID, boolean[]> prefs = new HashMap<>();
    private AuctionCast cast;
    private MannequinCast mannequins;
    private Arena arena = Arena.from(null);
    private Timeline timeline = new Timeline(List.of());
    private String lastCinematicNotes = "";
    private List<String> arenaProblems = List.of("not configured yet");
    private InventoryGroups groups = InventoryGroups.none();
    private Phase phase = Phase.IDLE;
    private String session;
    private List<AuctionStore.Lot> lots = List.of();
    private int lotIndex;
    private AuctionStore.Lot lot;
    private long phaseEndsAt;
    private long introStarted;
    private long nextAutoAt;
    private int goingIndex;
    private long lastHeartbeat;
    private long joins;
    private long leaves;
    private long transferFailures;
    private long bids;
    private long refusedBids;
    private long auctionsRun;
    private String lastProblem;

    public AuctionService(BlackMarketPlugin plugin) {
        this.plugin = plugin;
        this.stage = new Stage(plugin);
        this.director = new CinematicDirector(plugin);
        this.mounts = new SeatMounts(plugin);
        this.items = new AuctionItems(plugin);
        this.hud = new AuctionHud(plugin);
    }

    private YamlConfiguration cfg() {
        return plugin.configs().auction();
    }

    private long now() {
        return plugin.time().now();
    }

    // ---------------------------------------------------------------- queries

    public Phase phase() {
        return phase;
    }

    public boolean running() {
        return phase != Phase.IDLE;
    }

    public Arena arena() {
        return arena;
    }

    public List<String> arenaProblems() {
        return arenaProblems;
    }

    public InventoryGroups inventoryGroups() {
        return groups;
    }

    public AuctionStore.Lot currentLot() {
        return lot;
    }

    public boolean participant(Player p) {
        return guests.containsKey(p.getUniqueId());
    }

    public int participants() {
        return guests.size();
    }

    public long phaseEndsAt() {
        return phaseEndsAt;
    }

    public long nextAutoAt() {
        return nextAutoAt;
    }

    public CinematicDirector director() {
        return director;
    }

    public Timeline timeline() {
        return timeline;
    }

    public SeatMounts mounts() {
        return mounts;
    }

    public HandView hands() {
        return hands;
    }

    /** Replaces the hand view (tests, start). Anybody hidden by the previous one gets their hands back. */
    public void hands(HandView view) {
        for (UUID id : hands.hiddenPlayers()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                hands.show(p);
            } else {
                hands.forget(id);
            }
        }
        this.hands = view == null ? HandView.none("none") : view;
    }

    public RoomLights lights() {
        return lights;
    }

    /** True when participants sit on their chairs (arena files of 1.0.5 and later). */
    public boolean sitting() {
        return sitting;
    }

    public boolean testing() {
        return tester != null;
    }

    public Stage stage() {
        return stage;
    }

    public AuctionCast cast() {
        return cast;
    }

    public String lastProblem() {
        return lastProblem;
    }

    /** Items are only handed over outside the auction world and outside the camera. */
    public boolean deliveryAllowed(Player p) {
        if (transferring.contains(p.getUniqueId()) || director.watching(p)) {
            return false;
        }
        return arena.world() == null || arena.world().isBlank() || !p.getWorld().getName().equals(arena.world());
    }

    // ---------------------------------------------------------------- settings and startup

    /** Reads auction.yml again. Returns problems. */
    public List<String> configure() {
        List<String> problems = new ArrayList<>();
        arena = Arena.from(cfg().getConfigurationSection("arena"));
        // a renamed or differently written world name: use the loaded world's exact name everywhere
        World w = arena.world().isBlank() ? null : findWorld(arena.world());
        if (w != null && !w.getName().equals(arena.world())) {
            plugin.getLogger().info("auction.yml arena.world '" + arena.world() + "' is the loaded world '" + w.getName() + "'");
            arena = arena.withWorld(w.getName());
        }
        seating = Seating.from(cfg().getConfigurationSection("seating"), plugin.main());
        sitting = cfg().getBoolean("seating.sit", false);
        mounts.height(cfg().getDouble("seating.sit-height", SeatMounts.DEFAULT_HEIGHT));
        lights = RoomLights.from(cfg().getConfigurationSection("lights"));
        List<String> arenaIssues = new ArrayList<>(arena.validate(w != null));
        arenaIssues.addAll(seating.problems());
        arenaIssues.addAll(lights.problems());
        if (seating.enabled() && seating.seatCount() > arena.audience().size()) {
            arenaIssues.add("seating: the groups need " + seating.seatCount() + " audience spots but only " + arena.audience().size() + " are set");
        }
        arenaProblems = List.copyOf(arenaIssues);
        CinematicUpgrade.Outcome upgrade = CinematicUpgrade.automatic(plugin, arena);
        List<String> notes = new ArrayList<>();
        if (upgrade.message() != null) {
            notes.add("Cinematic: " + upgrade.message());
        }
        List<Map<?, ?>> rawTimeline = cfg().getMapList("cinematic.timeline");
        // pacing may stretch the show, but never past cinematic.max-seconds (30): a longer pacing is reduced
        double pacing = cfg().getDouble("cinematic.pacing", 1.0);
        int maxTicks = (int) Math.round(Math.max(5, cfg().getDouble("cinematic.max-seconds", 30)) * 20);
        int asWritten = Timeline.parse(rawTimeline, new ArrayList<>(), 1.0).length();
        if (pacing > 1.0 && asWritten > 0 && asWritten * pacing > maxTicks) {
            double allowed = Math.max(1.0, maxTicks / (double) asWritten);
            notes.add(String.format(Locale.ROOT, "Cinematic: pacing %.2f would make the introduction %.1f seconds, longer than cinematic.max-seconds;"
                    + " %.2f is used", pacing, asWritten * pacing / 20, allowed));
            pacing = allowed;
        }
        timeline = Timeline.parse(rawTimeline, problems, pacing);
        if (timeline.length() > maxTicks) {
            notes.add(String.format(Locale.ROOT, "Cinematic: the timeline itself lasts %.1f seconds, longer than cinematic.max-seconds (%.0f)",
                    timeline.length() / 20.0, maxTicks / 20.0));
        }
        List<String> planProblems = new ArrayList<>();
        CameraPlan.of(timeline, CinematicDirector.anchorsFor(arena), planProblems);
        if (arena.enabled()) {
            problems.addAll(planProblems);
        } else if (!planProblems.isEmpty()) {
            // a fresh install has no auction room yet: its camera points cannot exist, so this is not a problem
            notes.add("Cinematic: the camera path is checked once the auction arena is set up and enabled");
        }
        for (String t : timeline.timing()) {
            notes.add("Cinematic timing: " + t);
        }
        // a reload with nothing new says nothing again
        String said = String.join("|", notes);
        if (upgrade.changed() || !said.equals(lastCinematicNotes)) {
            notes.forEach(n -> plugin.getLogger().info(n));
        }
        lastCinematicNotes = said;
        int upgraded = Timeline.upgradedTexts(rawTimeline);
        if (upgraded > 0) {
            plugin.getLogger().info("Cinematic: " + upgraded + " text(s) of the timeline are the earlier defaults with the old venue name and"
                    + " are shown as \"The Secret Exchange\" (auction.yml itself is not changed; texts you wrote are kept)");
        }
        if (arena.enabled() && !arenaProblems.isEmpty()) {
            problems.add("auction.yml: the arena is enabled but not usable, so public auctions are off: " + String.join("; ", arenaProblems));
        }
        return problems;
    }

    /** A loaded world by name, ignoring case (as the game itself does). */
    public static World findWorld(String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        World exact = Bukkit.getWorld(name);
        if (exact != null) {
            return exact;
        }
        for (World w : Bukkit.getWorlds()) {
            if (w.getName().equalsIgnoreCase(name.trim())) {
                return w;
            }
        }
        return null;
    }

    /**
     * {@code /blackmarket setup repair [confirm|undo]} for the chairs of the arena world (see {@link SeatingRepair}).
     * Completes with the lines to show.
     */
    public CompletableFuture<List<String>> repairSeating(String mode) {
        World world = findWorld(arena.world());
        if (world == null) {
            return CompletableFuture.completedFuture(List.of("The auction world '" + arena.world() + "' is not loaded."));
        }
        if (!seating.enabled()) {
            return CompletableFuture.completedFuture(List.of("This arena has no dynamic seating; there is nothing to repair."));
        }
        if (!"preview".equals(mode) && (phase != Phase.IDLE || tester != null || director.running())) {
            return CompletableFuture.completedFuture(List.of("Not while an auction or a cinematic test runs."));
        }
        return SeatingRepair.withChunks(plugin, world, seating, plugin.main(), () -> switch (mode) {
            case "confirm" -> SeatingRepair.apply(world, seating, plugin.getDataFolder());
            case "undo" -> SeatingRepair.undo(world, plugin.getDataFolder());
            default -> SeatingRepair.preview(world, seating);
        });
    }

    /** Reports Multiverse-Inventories, read from its own groups file. */
    public void hookInventories(List<IntegrationInfo> integrations) {
        Plugin inv = Bukkit.getPluginManager().getPlugin("Multiverse-Inventories");
        if (inv == null || !inv.isEnabled()) {
            groups = InventoryGroups.none();
            return;
        }
        groups = InventoryGroups.read(inv.getDataFolder());
        String note = groups.detail() + (groups.state() == InventoryGroups.State.VERIFIED ? ""
                : "\nAuction joining is refused until this is fixed (or auction.yml inventory-safety.trust-unverified-inventory-plugin: true)");
        integrations.add(new IntegrationInfo("Multiverse-Inventories", true, inv.getPluginMeta().getVersion(),
                groups.state() == InventoryGroups.State.VERIFIED, note));
    }

    /** Startup: NPC adapter, clean-up of leftovers, crash recovery, returning players. Blocking; startup only. */
    public void start() {
        configure().forEach(p -> plugin.getLogger().warning("Configuration: " + p));
        items.refresh();
        mannequins = new MannequinCast(plugin);
        Bukkit.getPluginManager().registerEvents(mannequins, plugin);
        cast = mannequins;
        Plugin fancy = Bukkit.getPluginManager().getPlugin("FancyNpcs");
        if (fancy != null && fancy.isEnabled() && cfg().getBoolean("npcs.use-fancynpcs", true)) {
            try {
                Class<?> type = Class.forName("com.cuffcl.blackmarket.npc.FancyNpcsCast", true, plugin.getClass().getClassLoader());
                type.getMethod("removeStale").invoke(null);
                cast = (AuctionCast) type.getConstructor(Plugin.class).newInstance(plugin);
            } catch (Throwable t) {
                plugin.getLogger().log(Level.WARNING, "FancyNpcs is installed but auction NPCs could not use it; using built-in mannequins", t);
                cast = mannequins;
            }
        }
        String mode = cfg().getString("cinematic.camera-mode", "CAMERA");
        director.cameras("NONE".equalsIgnoreCase(mode) ? CameraControl.none("switched off (cinematic.camera-mode: NONE)") : CameraControl.packets());
        plugin.getLogger().info("Auction camera: " + director.cameras().detail());
        director.seats(p -> {
            Location chair = mounts.seated(p) ? mounts.chair(p) : null;
            return chair == null ? null : mounts.mountPoint(chair);
        });
        hands(cfg().getBoolean("cinematic.hide-hands", true) ? HandView.packets(plugin)
                : HandView.none("switched off (cinematic.hide-hands: false); the client draws the arm as usual"));
        plugin.getLogger().info("Auction view: " + hands.detail());
        int swept = mannequins.sweep() + stage.sweep() + director.sweep() + mounts.sweep();
        World room = arena.world().isBlank() ? null : Bukkit.getWorld(arena.world());
        if (room != null) {
            lights.rest(room);
        }
        if (swept > 0) {
            plugin.getLogger().info("Removed " + swept + " leftover auction entities");
        }
        SkinFiles.install(plugin);
        // the map plugin connects after everything has loaded: checked once a little later
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            String warning = mapExposure();
            if (warning != null) {
                plugin.getLogger().warning(warning);
            }
        }, 200L);
        recover();
        String next = plugin.database().sync(c -> EventStore.kv(c, KV_NEXT));
        try {
            nextAutoAt = next == null ? 0 : Long.parseLong(next);
        } catch (NumberFormatException e) {
            nextAutoAt = 0;
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            returnIfStranded(p);
        }
    }

    /** Settles or refunds lots that were interrupted by a stop or crash (see the class comment). */
    private void recover() {
        long now = now();
        String beat = plugin.database().sync(c -> EventStore.kv(c, KV_HEARTBEAT));
        long heartbeat;
        try {
            heartbeat = beat == null ? 0 : Long.parseLong(beat);
        } catch (NumberFormatException e) {
            heartbeat = 0;
        }
        long lastAlive = heartbeat;
        List<String> report = plugin.database().sync(c -> {
            List<String> lines = new ArrayList<>();
            for (AuctionStore.Lot l : AuctionStore.unfinished(c)) {
                if (AuctionStore.BIDDING.equals(l.state()) && l.endsAt() > 0 && l.endsAt() <= lastAlive) {
                    AuctionStore.Settlement s = AuctionStore.settle(c, l.id(), now, true);
                    lines.add("lot " + l.id() + " had finished bidding before the stop: " + s.status()
                            + (s.winner() == null ? "" : " to " + s.winnerName() + " for " + s.amount()));
                } else {
                    AuctionStore.Refund r = AuctionStore.cancel(c, l.id(), now);
                    lines.add("lot " + l.id() + " was interrupted and cancelled" + (r == null ? "" : "; " + r.amount() + " refunded to "
                            + r.uuid()));
                }
            }
            return lines;
        });
        report.forEach(line -> plugin.getLogger().info("Auction recovery: " + line));
    }

    // ---------------------------------------------------------------- the loop (once a second)

    /**
     * The auction hall should not be on the public live map (it would show the hall and who sits in it). Black
     * Market never edits the map plugin's files: it only says what to change. Null when the world is hidden,
     * no map plugin is connected or no arena world is set.
     */
    public String mapExposure() {
        if (arena.world().isBlank()) {
            return null;
        }
        World w = Bukkit.getWorld(arena.world());
        Boolean shown = plugin.map().publiclyShown(arena.world());
        if (w == null || shown == null || !shown) {
            return null;
        }
        return "The auction world '" + w.getName() + "' is shown on the public squaremap. Hide it (it keeps working): in"
                + " plugins/squaremap/config.yml add world-settings: \"" + w.getKey() + "\": map: enabled: false, then restart."
                + " See docs/integrations.md (squaremap).";
    }

    /**
     * At the auction: the player's own first-person arm and held items are not drawn on their screen, and they
     * are left out of the public live-map player list (the map would otherwise list them in the auction world).
     */
    private void conceal(Player p) {
        hands.hide(p);
        if (plugin.map().hidePlayer(p.getUniqueId())) {
            offMap.add(p.getUniqueId());
        }
    }

    /** Back to normal: own arm and items, and listed on the map again if this plugin was the one that hid them. */
    private void reveal(Player p) {
        hands.show(p);
        if (offMap.remove(p.getUniqueId())) {
            plugin.map().showPlayer(p.getUniqueId());
        }
    }

    /** The player is gone (quit): no packets, but the map lists them again for their next visit. */
    private void forgetView(UUID id) {
        hands.forget(id);
        if (offMap.remove(id)) {
            plugin.map().showPlayer(id);
        }
    }

    /** Players this plugin took off the live map's player list right now. */
    public Set<UUID> offMap() {
        return Set.copyOf(offMap);
    }

    /** Safety net: hands hidden for somebody who is no longer a participant, the tester or travelling come back. */
    private void releaseStrayHands() {
        Set<UUID> concealed = new HashSet<>(hands.hiddenPlayers());
        concealed.addAll(offMap);
        for (UUID id : concealed) {
            if (guests.containsKey(id) || transferring.contains(id) || id.equals(tester)) {
                continue;
            }
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                reveal(p);
            } else {
                forgetView(id);
            }
        }
    }

    public void tick() {
        long t0 = plugin.performance().start();
        try {
            long now = now();
            if (seating.pending() > 0) {
                seating.tick(arena.world().isBlank() ? null : Bukkit.getWorld(arena.world()));
            }
            announcePendingHigh();
            releaseStrayHands();
            if (phase != Phase.IDLE) {
                // keeps the scheduler state honest while an auction runs (JOINING, RUNNING)
                autoSchedule(now);
            }
            switch (phase) {
                case IDLE -> autoSchedule(now);
                case GATHERING -> gathering(now);
                case BIDDING -> bidding(now);
                case INTRO -> {
                    // watchdog: an introduction that never ended (a broken step, a lost callback) cannot hold the auction
                    long limit = timeline.length() * 50L + 30_000;
                    if (now - introStarted > limit) {
                        plugin.getLogger().warning("The auction introduction did not finish in time; bidding starts now");
                        director.stopAll(false);
                        beginBidding();
                    }
                }
                case REVEAL, SOLD, COOLDOWN -> {
                    if (now >= phaseEndsAt) {
                        advance();
                    }
                }
                default -> { }
            }
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Auction loop error", e);
        } finally {
            plugin.performance().stop("auction loop (once a second)", t0);
        }
    }

    /**
     * What the automatic auction is doing (1.0.11). Before, a due auction with too few players online was silently
     * pushed back a minute at a time, so the countdown jumped back to a minute; now it waits and says why.
     */
    public enum SchedulerState {
        DISABLED, SCHEDULED, WAITING_FOR_PLAYERS, WAITING_FOR_ITEMS, ARENA_UNAVAILABLE, STARTING, JOINING, RUNNING, RETRYING_AFTER_FAILURE
    }

    private SchedulerState schedulerState = SchedulerState.DISABLED;
    private String schedulerDetail = "";
    private long retryAt;
    private int startFailures;

    public SchedulerState schedulerState() {
        return schedulerState;
    }

    /** One line for staff: the state and what it is waiting for. */
    public String schedulerLine() {
        long now = now();
        return switch (schedulerState) {
            case DISABLED -> "off" + (schedulerDetail.isEmpty() ? "" : " (" + schedulerDetail + ")");
            case SCHEDULED -> nextAutoAt > now ? "next automatic auction in " + Text.duration((nextAutoAt - now + 999) / 1000) : "due now";
            case WAITING_FOR_PLAYERS -> "due, waiting for players: " + schedulerDetail;
            case WAITING_FOR_ITEMS -> "due, waiting for items: " + schedulerDetail;
            case ARENA_UNAVAILABLE -> "due, the arena is not ready: " + schedulerDetail;
            case STARTING -> "starting";
            case JOINING -> "an auction is open for joining";
            case RUNNING -> "an auction is running";
            case RETRYING_AFTER_FAILURE -> "the last start failed (" + schedulerDetail + "); trying again in "
                    + Text.duration(Math.max(0, retryAt - now) / 1000);
        };
    }

    private void scheduler(SchedulerState state, String detail) {
        boolean changed = state != schedulerState;
        boolean detailChanged = !detail.equals(schedulerDetail);
        schedulerState = state;
        schedulerDetail = detail;
        if (!changed && !(detailChanged && (state == SchedulerState.ARENA_UNAVAILABLE || state == SchedulerState.RETRYING_AFTER_FAILURE))) {
            return;
        }
        // a log line when the reason changes, never once a second
        switch (state) {
            case WAITING_FOR_PLAYERS -> plugin.getLogger().info("Automatic auction: due, waiting for players (" + detail + " online)");
            case WAITING_FOR_ITEMS -> plugin.getLogger().info("Automatic auction: due, but " + detail + "; it starts once items are enabled");
            case ARENA_UNAVAILABLE -> plugin.getLogger().warning("Automatic auction: due, but the arena is not ready: " + detail);
            case RETRYING_AFTER_FAILURE -> plugin.getLogger().warning("Automatic auction: could not start (" + detail + "); next try in "
                    + Text.duration(Math.max(0, retryAt - now()) / 1000));
            default -> { }
        }
    }

    private void autoSchedule(long now) {
        if (phase == Phase.GATHERING) {
            scheduler(SchedulerState.JOINING, "");
            return;
        }
        if (phase != Phase.IDLE || tester != null) {
            scheduler(SchedulerState.RUNNING, tester != null ? "a cinematic test is running" : "");
            return;
        }
        if (!cfg().getBoolean("schedule.auto", false)) {
            scheduler(SchedulerState.DISABLED, "schedule.auto is false");
            return;
        }
        if (!cfg().getBoolean("enabled", true)) {
            scheduler(SchedulerState.DISABLED, "auctions are switched off (enabled: false)");
            return;
        }
        if (nextAutoAt <= 0) {
            double min = Math.max(5, cfg().getDouble("schedule.interval-min-minutes", 360));
            double max = Math.max(min, cfg().getDouble("schedule.interval-max-minutes", 720));
            scheduleAt(now + Math.round((min + plugin.random().nextDouble() * (max - min)) * 60_000));
            startFailures = 0;
            scheduler(SchedulerState.SCHEDULED, "");
            return;
        }
        if (now < nextAutoAt) {
            scheduler(SchedulerState.SCHEDULED, "");
            return;
        }
        if (schedulerState == SchedulerState.STARTING) {
            return;
        }
        if (schedulerState == SchedulerState.RETRYING_AFTER_FAILURE && now < retryAt) {
            return;
        }
        // due: the countdown is over; it never jumps back, it waits for what is missing and says what that is
        String why = unusable();
        if (why != null) {
            scheduler(SchedulerState.ARENA_UNAVAILABLE, why);
            return;
        }
        long enabledItems = items.enabledCount();
        if (enabledItems == 0) {
            scheduler(SchedulerState.WAITING_FOR_ITEMS, "no auction item is enabled");
            return;
        }
        int online = Bukkit.getOnlinePlayers().size();
        int needed = Math.max(0, cfg().getInt("schedule.min-players", 3));
        if (online < needed) {
            scheduler(SchedulerState.WAITING_FOR_PLAYERS, online + "/" + needed);
            return;
        }
        scheduler(SchedulerState.STARTING, "");
        begin(Bukkit.getConsoleSender(), null).thenAccept(error -> {
            if (error == null) {
                startFailures = 0;
                // the next automatic auction is planned when this one is over (a fresh random interval)
                scheduleAt(0);
                scheduler(SchedulerState.JOINING, "");
            } else {
                startFailures++;
                long[] backoff = {60_000, 120_000, 300_000, 600_000};
                retryAt = now() + backoff[Math.min(backoff.length - 1, startFailures - 1)];
                scheduler(SchedulerState.RETRYING_AFTER_FAILURE, error);
            }
        });
    }

    /** Sets the time of the next automatic auction (0 = none). */
    public void scheduleAt(long at) {
        nextAutoAt = at;
        String value = Long.toString(at);
        plugin.database().submit(c -> {
            EventStore.kv(c, KV_NEXT, value);
            return null;
        });
    }

    private void gathering(long now) {
        if (session == null) {
            return;
        }
        long left = (phaseEndsAt - now + 999) / 1000;
        for (Object o : cfg().getList("join.reminders", List.of(30))) {
            if (o instanceof Number n && n.longValue() == left) {
                plugin.announcer().announceRaw("auction-reminder-" + session + "-" + left, plugin.messages().get("auction.announce-reminder",
                        "time", Text.duration(left)), Priority.NORMAL);
            }
        }
        if (now < phaseEndsAt) {
            // the camera checks need the room's blocks: read them now, not in the first tick of the show
            World room = Bukkit.getWorld(arena.world());
            if (room != null && cfg().getBoolean("cinematic.enabled", true) && !arena.cameras().isEmpty()) {
                director.prepare(room, arena);
            }
            return;
        }
        if (guests.isEmpty()) {
            plugin.getLogger().info("Nobody joined auction " + session + "; it is cancelled (nothing was paid)");
            cancel("NO_PARTICIPANTS");
            return;
        }
        intro();
    }

    // ---------------------------------------------------------------- starting

    /**
     * Opens an auction: creates the lots and announces it. {@code itemIds} chooses the lots (null = the
     * next enabled items in order). Completes with null on success or a reason.
     */
    public CompletableFuture<String> begin(CommandSender by, List<Integer> itemIds) {
        if (phase != Phase.IDLE) {
            return CompletableFuture.completedFuture("an auction is already running");
        }
        String unusable = unusable();
        if (unusable != null) {
            lastProblem = unusable;
            return CompletableFuture.completedFuture(unusable);
        }
        int count = Math.max(1, Math.min(10, cfg().getInt("timing.lots-per-auction", 1)));
        String id = UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        long now = now();
        // reserved while the lots are created; the join window only starts once they exist
        phase = Phase.GATHERING;
        phaseEndsAt = Long.MAX_VALUE;
        session = null;
        CompletableFuture<String> out = new CompletableFuture<>();
        AuctionSelector.Mode mode = AuctionSelector.mode(cfg());
        Map<ShopItem.Rarity, Integer> weights = AuctionSelector.weights(cfg());
        Random random = new Random(plugin.random().nextLong());
        plugin.database().submit(c -> {
            List<AuctionStore.Item> all = AuctionStore.items(c);
            List<AuctionStore.Item> chosen = new ArrayList<>();
            if (itemIds != null) {
                // lots chosen by staff: exactly those, in catalogue order
                for (AuctionStore.Item item : all) {
                    if (itemIds.contains(item.id()) && item.enabled() && chosen.size() < count) {
                        chosen.add(item);
                    }
                }
            } else {
                Set<Integer> recent = new HashSet<>();
                String last = EventStore.kv(c, KV_LAST_ITEMS);
                if (last != null) {
                    for (String part : last.split(",")) {
                        try {
                            recent.add(Integer.parseInt(part.trim()));
                        } catch (NumberFormatException ignored) {
                            // an old or empty value
                        }
                    }
                }
                chosen.addAll(AuctionSelector.select(all, count, mode, weights, recent, random));
            }
            if (chosen.isEmpty()) {
                return List.<AuctionStore.Lot>of();
            }
            StringBuilder ids = new StringBuilder();
            for (AuctionStore.Item item : chosen) {
                ids.append(ids.length() == 0 ? "" : ",").append(item.id());
            }
            EventStore.kv(c, KV_LAST_ITEMS, ids.toString());
            return AuctionStore.createLots(c, id, chosen, now);
        }).whenComplete((created, error) -> plugin.main().execute(() -> {
            if (error != null || created == null || created.isEmpty()) {
                phase = Phase.IDLE;
                String why = error != null ? "database error: " + error.getMessage() : "no enabled auction items (add them in /blackmarket admin)";
                lastProblem = why;
                out.complete(why);
                return;
            }
            session = id;
            lots = created;
            lotIndex = 0;
            lot = lots.get(0);
            reservedSeats.clear();
            resetSeating();
            auctionsRun++;
            long window = Math.max(10, Math.min(900, cfg().getLong("join.window-seconds", 90))) * 1000;
            phaseEndsAt = now() + window;
            spawnCast();
            plugin.announcer().announceRaw("auction-open-" + id, plugin.messages().get("auction.announce-open", "time",
                    Text.duration(window / 1000)), Priority.CRITICAL);
            plugin.getLogger().info("Auction " + id + " opened by " + by.getName() + " with " + lots.size() + " lot(s)"
                    + (itemIds == null ? " (" + mode.name().toLowerCase(Locale.ROOT).replace('_', ' ') + " selection)" : ""));
            out.complete(null);
        }));
        return out;
    }

    /** Why a public auction cannot run right now, or null. */
    public String unusable() {
        if (!cfg().getBoolean("enabled", true)) {
            return "auctions are switched off (auction.yml enabled: false)";
        }
        if (!arena.enabled()) {
            return "the auction arena is not enabled (/blackmarket setup validate, then /blackmarket setup enable)";
        }
        if (!arenaProblems.isEmpty()) {
            return "the auction arena is not usable: " + String.join("; ", arenaProblems);
        }
        if (Bukkit.getWorld(arena.world()) == null) {
            return "the auction world '" + arena.world() + "' is not loaded";
        }
        if (groups.state() == InventoryGroups.State.UNVERIFIED && !cfg().getBoolean("inventory-safety.trust-unverified-inventory-plugin", false)) {
            return "Multiverse-Inventories is installed but its groups could not be read (" + groups.detail() + "); joining would not be safe";
        }
        return null;
    }

    private void spawnCast() {
        World world = Bukkit.getWorld(arena.world());
        if (world == null || cast == null) {
            return;
        }
        long t0 = plugin.performance().start();
        int max = Math.max(1, Math.min(32, cfg().getInt("npcs.max", 8)));
        int made = 0;
        try {
            if (arena.auctioneer() != null) {
                spawnNpc(world, "auctioneer", "auctioneer", arena.auctioneer(), this::openMenu);
                made++;
            }
            for (int i = 0; i < arena.photographers().size() && made < max; i++) {
                spawnNpc(world, "photographer-" + (i + 1), "photographer", arena.photographers().get(i), null);
                made++;
            }
            for (int i = 0; i < arena.extras().size() && made < max; i++) {
                Arena.Extra e = arena.extras().get(i);
                spawnNpc(world, e.role() + "-" + (i + 1), e.role(), e.at(), null);
                made++;
            }
        } catch (Throwable t) {
            // NPCs are decoration: the auction works without them
            plugin.getLogger().log(Level.WARNING, "Auction NPCs could not be created (" + cast.kind() + "); the auction continues without them", t);
            safely(cast::removeAll);
        } finally {
            plugin.performance().stop("auction NPCs created", t0);
        }
    }

    private void spawnNpc(World world, String id, String role, Arena.Point at, Consumer<Player> click) {
        ConfigurationSection c = cfg().getConfigurationSection("npcs." + role);
        String name = c == null ? "<gray>" + role : c.getString("name", "<gray>" + role);
        String skin = c == null ? "" : c.getString("skin", "");
        ItemStack hand = null;
        if ("photographer".equals(role)) {
            Material prop = Material.matchMaterial(c == null ? "OBSERVER" : c.getString("prop", "OBSERVER"));
            if (prop != null && prop.isItem() && !prop.isAir()) {
                hand = new ItemStack(prop);
            }
        }
        cast.spawn(id, at.in(world), name, skin, hand, click);
    }

    // ---------------------------------------------------------------- joining and leaving

    /** /blackmarket auction join */
    public void join(Player p) {
        if (phase == Phase.IDLE || phase == Phase.ENDING || session == null) {
            plugin.messages().send(p, "auction.join-closed");
            return;
        }
        if (guests.containsKey(p.getUniqueId()) || transferring.contains(p.getUniqueId())) {
            plugin.messages().send(p, "auction.join-already");
            return;
        }
        if (guests.size() >= Math.max(1, cfg().getInt("join.max-participants", 40))) {
            plugin.messages().send(p, "auction.join-full");
            return;
        }
        String unusable = unusable();
        World world = Bukkit.getWorld(arena.world());
        if (unusable != null || world == null) {
            lastProblem = unusable;
            plugin.getLogger().warning("Auction join refused for " + p.getName() + ": " + unusable);
            plugin.messages().send(p, "auction.join-unavailable");
            return;
        }
        String from = p.getWorld().getName();
        boolean blocked = false;
        for (String b : cfg().getStringList("join.blocked-worlds")) {
            if (b.equalsIgnoreCase(from)) {
                blocked = true;
            }
        }
        if (blocked) {
            plugin.messages().send(p, "auction.join-not-here");
            return;
        }
        if (tester != null && tester.equals(p.getUniqueId())) {
            plugin.messages().send(p, "auction.join-busy");
            return;
        }
        if (cfg().getBoolean("inventory-safety.require-separate-group", false) && groups.shared(from, arena.world())) {
            plugin.getLogger().warning("Auction join refused for " + p.getName() + ": " + from + " and " + arena.world()
                    + " share an inventory group and inventory-safety.require-separate-group is true");
            plugin.messages().send(p, "auction.join-unavailable");
            return;
        }
        if ((p.isInsideVehicle() && !mounts.isSeat(p.getVehicle())) || p.isSleeping() || p.isDead() || p.getGameMode() == GameMode.SPECTATOR) {
            plugin.messages().send(p, "auction.join-busy");
            return;
        }
        UUID id = p.getUniqueId();
        mounts.unseat(p);
        // from inside the auction world (staff): the way back is the safe return, never this world
        Location back = from.equals(arena.world()) ? safeReturn() : p.getLocation().clone();
        GameMode mode = p.getGameMode();
        int seatNo = freeSeat();
        Arena.Point seatPoint = seatNo >= 0 ? arena.audience().get(seatNo) : overflow();
        Location seat = seatPoint.in(world);
        boolean sits = sitting && seatNo >= 0;
        Location arrive = facingStage(sits ? mounts.mountPoint(seat) : seat);
        AuctionStore.Participant row = new AuctionStore.Participant(id, session, back.getWorld().getName(), back.getX(), back.getY(),
                back.getZ(), back.getYaw(), back.getPitch(), mode.name(), null, false);
        transferring.add(id);
        if (seatNo >= 0) {
            reservedSeats.put(id, seatNo);
        }
        long t0 = plugin.performance().start();
        long now = now();
        // the way back is stored BEFORE the player is moved
        plugin.database().submit(c -> {
            AuctionStore.saveParticipant(c, row, now);
            return AuctionStore.prefs(c, id);
        }).whenComplete((pref, error) -> plugin.main().execute(() -> {
            if (error != null || !p.isOnline()) {
                transferring.remove(id);
                reservedSeats.remove(id);
                if (error != null) {
                    plugin.getLogger().log(Level.SEVERE, "Could not store the return position of " + p.getName() + "; not moved", error);
                    plugin.messages().send(p, "auction.join-unavailable");
                }
                return;
            }
            prefs.put(id, pref);
            // the arm and held items are hidden before the transfer: the hall is never seen with a hand in view
            conceal(p);
            // the chairs of this seat's group are put out before the player arrives
            CompletableFuture<Void> chairs = seatNo >= 0 ? seating.showFor(world, seatNo) : CompletableFuture.completedFuture(null);
            chairs.thenCompose(v -> p.isOnline() ? Teleports.to(p, arrive)
                    : CompletableFuture.completedFuture(false)).whenComplete((ok, terr) -> plugin.main().execute(() -> {
                transferring.remove(id);
                reservedSeats.remove(id);
                plugin.performance().stop("participant transfer (join, async teleport round trip)", t0);
                if (terr != null || !Boolean.TRUE.equals(ok) || !p.isOnline()) {
                    transferFailures++;
                    reveal(p);
                    plugin.database().submit(c -> {
                        AuctionStore.removeParticipant(c, id);
                        return null;
                    });
                    if (p.isOnline()) {
                        plugin.messages().send(p, "auction.join-unavailable");
                    }
                    return;
                }
                if (phase == Phase.IDLE || phase == Phase.ENDING) {
                    // the auction ended while they travelled
                    returnHome(p, row, "auction.ended");
                    return;
                }
                guests.put(id, new Guest(id, back, mode, seat, seatNo));
                joins++;
                if (sits) {
                    mounts.seat(p, seat);
                }
                if (phase == Phase.INTRO && director.running() && wantsCamera(p)) {
                    // arrived during the introduction: their camera starts at the current shot
                    director.join(p);
                }
                if (phase == Phase.BIDDING) {
                    plugin.messages().send(p, "auction.join-ok-bidding");
                    hud.showTo(p);
                } else {
                    plugin.messages().send(p, "auction.join-ok");
                }
            }));
        }));
    }

    /** The lowest audience spot nobody has (seated or on the way); -1 when all are taken. */
    private int freeSeat() {
        Set<Integer> taken = new HashSet<>(reservedSeats.values());
        for (Guest g : guests.values()) {
            taken.add(g.seatNo());
        }
        for (int i = 0; i < arena.audience().size(); i++) {
            if (!taken.contains(i)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Where a player stands when every audience spot is taken: with dynamic seating the spectator point
     * (standing room), else, as before 1.0.4, the audience spots in turn.
     */
    private Arena.Point overflow() {
        if (seating.enabled() || arena.audience().isEmpty()) {
            if (arena.spectator() != null) {
                return arena.spectator();
            }
            return arena.entrance() != null ? arena.entrance() : arena.centre();
        }
        return arena.arrival(guests.size() + reservedSeats.size());
    }

    private void resetSeating() {
        World w = arena.world().isBlank() ? null : Bukkit.getWorld(arena.world());
        if (w != null && seating.enabled()) {
            seating.reset(w);
        }
    }

    public Seating seating() {
        return seating;
    }

    /** /blackmarket auction leave */
    public void leave(Player p) {
        Guest g = guests.remove(p.getUniqueId());
        if (g == null) {
            plugin.messages().send(p, "auction.leave-not-in");
            return;
        }
        director.release(p);
        leaves++;
        returnHome(p, toRow(g), "auction.leave-ok");
    }

    private AuctionStore.Participant toRow(Guest g) {
        Location f = g.from();
        return new AuctionStore.Participant(g.uuid(), session, f.getWorld().getName(), f.getX(), f.getY(), f.getZ(), f.getYaw(), f.getPitch(),
                g.mode().name(), null, false);
    }

    /** Moves a player back where they came from, gives their game mode back, then delivers what they won. */
    private void returnHome(Player p, AuctionStore.Participant row, String messageKey) {
        UUID id = p.getUniqueId();
        World w = Bukkit.getWorld(row.world());
        Location target;
        if (w != null && !row.world().equals(arena.world())) {
            target = new Location(w, row.x(), row.y(), row.z(), row.yaw(), row.pitch());
        } else {
            target = safeReturn();
            if (w == null) {
                plugin.getLogger().warning("The return world '" + row.world() + "' of " + p.getName() + " is not loaded; using the safe return");
            }
        }
        // stand up first: a seated player cannot be teleported, and the seat must not travel with them
        mounts.unseat(p);
        hud.hideFrom(p);
        GameMode mode = parseMode(row.cameraGameMode() != null && row.inCinematic() ? row.gameMode() : row.gameMode());
        if (p.getGameMode() == GameMode.SPECTATOR && p.getSpectatorTarget() != null) {
            p.setSpectatorTarget(null);
        }
        transferring.add(id);
        long t0 = plugin.performance().start();
        Teleports.to(p, target).whenComplete((ok, error) -> plugin.main().execute(() -> {
            transferring.remove(id);
            // the hands come back after the trip home, so the hall is never seen with a hand in view
            reveal(p);
            plugin.performance().stop("participant transfer (return, async teleport round trip)", t0);
            if (error != null || !Boolean.TRUE.equals(ok)) {
                transferFailures++;
                plugin.getLogger().warning("Could not return " + p.getName() + " from the auction; they are returned on their next join");
                return;
            }
            if (mode != null && p.getGameMode() != mode) {
                p.setGameMode(mode);
            }
            plugin.database().submit(c -> {
                AuctionStore.removeParticipant(c, id);
                return null;
            });
            if (messageKey != null) {
                plugin.messages().send(p, messageKey);
            }
            plugin.shop().deliverPending(p).thenAccept(counts -> {
                if (counts[0] > 0 || counts[1] > 0) {
                    plugin.messages().send(p, counts[1] == 0 ? "shop.claim.delivered" : "shop.claim.still-waiting", "delivered", counts[0],
                            "waiting", counts[1]);
                }
            });
        }));
    }

    private Location safeReturn() {
        String raw = cfg().getString("arena.safe-return", "");
        if (raw != null && !raw.isBlank()) {
            String[] parts = raw.trim().split("\\s+", 2);
            World w = Bukkit.getWorld(parts[0]);
            Arena.Point p = parts.length > 1 ? Arena.Point.parse(parts[1]) : null;
            if (w != null && p != null && !w.getName().equals(arena.world())) {
                return p.in(w);
            }
        }
        for (World w : Bukkit.getWorlds()) {
            if (!w.getName().equals(arena.world())) {
                return w.getSpawnLocation();
            }
        }
        return Bukkit.getWorlds().get(0).getSpawnLocation();
    }

    private static GameMode parseMode(String raw) {
        try {
            return raw == null ? null : GameMode.valueOf(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** On join (and on start for online players): someone who was at the auction when they left goes home. */
    private void returnIfStranded(Player p) {
        UUID id = p.getUniqueId();
        plugin.database().submit(c -> AuctionStore.participant(c, id)).whenComplete((row, error) -> plugin.main().execute(() -> {
            if (error != null || row == null || !p.isOnline() || guests.containsKey(id) || transferring.contains(id) || id.equals(tester)) {
                return;
            }
            plugin.getLogger().info("Returning " + p.getName() + " from an earlier auction" + (row.inCinematic() ? " (and restoring their game mode)" : ""));
            if (row.inCinematic() && p.getGameMode() == GameMode.SPECTATOR) {
                GameMode before = parseMode(row.cameraGameMode());
                if (before != null) {
                    p.setGameMode(before);
                }
            }
            returnHome(p, row, "auction.returned");
        }));
    }

    // ---------------------------------------------------------------- the introduction

    private void intro() {
        phase = Phase.INTRO;
        introStarted = now();
        try {
            startIntro();
        } catch (RuntimeException e) {
            // the show must never hold the auction: straight to bidding
            plugin.getLogger().log(Level.WARNING, "The auction introduction failed; bidding starts without it", e);
            director.stopAll(false);
            beginBidding();
        }
    }

    private void startIntro() {
        World world = Bukkit.getWorld(arena.world());
        List<Player> audience = audience();
        boolean cinematic = cfg().getBoolean("cinematic.enabled", true) && world != null && !timeline.steps().isEmpty();
        if (!cinematic) {
            showLot();
            beginBidding();
            return;
        }
        // the view follows the camera; game modes are never changed, so nothing has to be stored first
        List<Player> cameraUsers = new ArrayList<>();
        if (!arena.cameras().isEmpty()) {
            for (Player p : audience) {
                if (wantsCamera(p, cameraUsers.size())) {
                    cameraUsers.add(p);
                }
            }
        }
        director.start(timeline, world, arena, cast, lights, audience, cameraUsers, placeholders(), lot.rarity().name().toLowerCase(Locale.ROOT),
                this::lowEffects, this::showLot, this::beginBidding);
    }

    /** Whether a participant watches through the camera (their preference, and room under the viewer limit). */
    private boolean wantsCamera(Player p) {
        return wantsCamera(p, director.viewerCount());
    }

    private boolean wantsCamera(Player p, int already) {
        if (arena.cameras().isEmpty()) {
            return false;
        }
        boolean[] pref = prefs.getOrDefault(p.getUniqueId(), new boolean[] {false, false});
        return !pref[0] && already < Math.max(0, cfg().getInt("cinematic.max-camera-viewers", 100));
    }

    /** A seat position turned towards the stand, so a player arrives looking at the stage, not at a wall. */
    private Location facingStage(Location at) {
        Arena.Point d = arena.display() != null ? arena.display() : arena.auctioneer();
        if (d == null || at == null) {
            return at;
        }
        Location eye = at.clone().add(0, 1.0, 0);
        double[] r = Pose.lookAngles(eye.getX(), eye.getY(), eye.getZ(), d.x(), d.y() + 1.0, d.z());
        Location out = at.clone();
        out.setYaw((float) r[0]);
        out.setPitch((float) Math.max(-25, Math.min(25, r[1])));
        return out;
    }

    private boolean lowEffects(Player p) {
        boolean[] pref = prefs.get(p.getUniqueId());
        return pref != null && pref[1];
    }

    private List<Player> audience() {
        List<Player> list = new ArrayList<>();
        for (UUID id : guests.keySet()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null && p.isOnline()) {
                list.add(p);
            }
        }
        return list;
    }

    private Map<String, Object> placeholders() {
        Map<String, Object> kv = new LinkedHashMap<>();
        ItemStack stack = stack(lot);
        kv.put("item", itemName(stack));
        kv.put("rarity", Text.mm(lot.rarity().color() + lot.rarity().display()));
        kv.put("price", plugin.messages().money(lot.startPrice()));
        kv.put("auctioneer", Text.mm(cfg().getString("npcs.auctioneer.name", "<gold>The Auctioneer")));
        kv.put("lot", lot.lot());
        return kv;
    }

    private ItemStack stack(AuctionStore.Lot l) {
        try {
            return plugin.shop().decode(l.item());
        } catch (RuntimeException e) {
            return new ItemStack(Material.BARRIER);
        }
    }

    private static Component itemName(ItemStack stack) {
        try {
            return stack.effectiveName();
        } catch (RuntimeException e) {
            return stack.hasItemMeta() && stack.getItemMeta().hasDisplayName() ? stack.getItemMeta().displayName()
                    : Component.translatable(stack.getType().translationKey());
        }
    }

    /** The outline colour of a revealed lot: only Mythic and Legendary lots glow. */
    private static Color glow(ShopItem.Rarity rarity) {
        return switch (rarity.name()) {
            case "MYTHIC" -> Color.fromRGB(0xB04DFF);
            case "LEGENDARY" -> Color.fromRGB(0xF2C14E);
            default -> null;
        };
    }

    /** Puts the current lot on the stand and introduces it. */
    private void showLot() {
        World world = Bukkit.getWorld(arena.world());
        if (world == null || arena.display() == null) {
            return;
        }
        ItemStack stack = stack(lot);
        Component label = Text.mm(lot.rarity().color() + lot.rarity().display()).appendNewline().append(itemName(stack));
        try {
            stage.reveal(world, arena.display(), stack, label, cfg().getDouble("cinematic.display-scale", 1.6),
                    cfg().getInt("cinematic.display-turn-seconds", 4), glow(lot.rarity()));
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "The display stand could not be shown; the auction continues", e);
        }
        Component intro = plugin.messages().get("auction.lot-intro", "lot", lot.lot(), "item", itemName(stack), "rarity",
                Text.mm(lot.rarity().color() + lot.rarity().display()), "price", plugin.messages().money(lot.startPrice()));
        for (Player p : audience()) {
            p.sendMessage(intro);
        }
    }

    // ---------------------------------------------------------------- bidding

    private void beginBidding() {
        if (phase == Phase.IDLE || phase == Phase.ENDING) {
            return;
        }
        long now = now();
        long endsAt = now + Math.max(10, Math.min(1800, cfg().getLong("timing.bidding-seconds", 60))) * 1000;
        String lotId = lot.id();
        phase = Phase.BIDDING;
        phaseEndsAt = endsAt;
        goingIndex = 0;
        plugin.database().submit(c -> {
            AuctionStore.open(c, lotId, now, endsAt);
            return AuctionStore.lot(c, lotId);
        }).whenComplete((opened, error) -> plugin.main().execute(() -> {
            if (error != null || opened == null) {
                plugin.getLogger().log(Level.SEVERE, "Lot " + lotId + " could not be opened; the auction is cancelled", error);
                cancel("ERROR");
                return;
            }
            lot = opened;
            Component line = plugin.messages().get("auction.bidding-open");
            Title title = Title.title(plugin.messages().get("auction.title-bidding"), plugin.messages().get("auction.subtitle-bidding",
                    "price", plugin.messages().money(lot.startPrice())), Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(1800),
                    Duration.ofMillis(500)));
            Sound open = Sound.sound(Key.key("minecraft:block.note_block.chime"), Sound.Source.MASTER, 0.7f, 1.2f);
            for (Player p : audience()) {
                p.sendMessage(line);
                p.showTitle(title);
                p.playSound(open, Sound.Emitter.self());
            }
            if (cast != null) {
                safely(() -> cast.swing("auctioneer"));
            }
            showHud(endsAt - now);
        }));
    }

    private void bidding(long now) {
        if (lot == null || !AuctionStore.BIDDING.equals(lot.state())) {
            return;
        }
        long endsAt = lot.endsAt();
        long left = (endsAt - now + 999) / 1000;
        updateHud(now);
        if (!"BOSSBAR".equalsIgnoreCase(cfg().getString("hud.style", "BOSSBAR"))) {
            Component bar = lot.highBidder() == null
                    ? plugin.messages().get("auction.actionbar-none", "price", plugin.messages().money(lot.startPrice()), "time", Text.duration(left))
                    : plugin.messages().get("auction.actionbar", "bid", plugin.messages().money(lot.highBid()), "time", Text.duration(left));
            for (Player p : audience()) {
                p.sendActionBar(bar);
            }
        }
        List<?> going = cfg().getList("timing.going-at-seconds", List.of(10));
        for (Object o : going) {
            if (o instanceof Number n && n.longValue() == left) {
                Component line = plugin.messages().get("auction.going", "time", Text.duration(left));
                for (Player p : audience()) {
                    p.sendMessage(line);
                }
            }
        }
        if (now - lastHeartbeat >= 5000) {
            heartbeat(now);
        }
        if (now >= endsAt) {
            settle();
        }
    }

    private void heartbeat(long now) {
        lastHeartbeat = now;
        String value = Long.toString(now);
        plugin.database().submit(c -> {
            EventStore.kv(c, KV_HEARTBEAT, value);
            return null;
        });
    }

    /** The highest bid a player saw and the amount they want to bid. */
    public CompletableFuture<AuctionStore.BidStatus> bid(Player p, long amount, long expectedHigh) {
        UUID id = p.getUniqueId();
        if (!guests.containsKey(id)) {
            plugin.messages().send(p, "auction.bid-not-participant");
            return CompletableFuture.completedFuture(AuctionStore.BidStatus.CLOSED);
        }
        if (phase != Phase.BIDDING || lot == null || !AuctionStore.BIDDING.equals(lot.state()) || now() >= lot.endsAt()) {
            plugin.messages().send(p, "auction.bid-closed");
            return CompletableFuture.completedFuture(AuctionStore.BidStatus.CLOSED);
        }
        if (!bidBusy.add(id)) {
            plugin.messages().send(p, "auction.bid-busy");
            return CompletableFuture.completedFuture(AuctionStore.BidStatus.CHANGED);
        }
        String lotId = lot.id();
        String name = p.getName();
        long now = now();
        AuctionStore.Snipe snipe = new AuctionStore.Snipe(cfg().getBoolean("anti-sniping.enabled", true),
                Math.max(0, cfg().getLong("anti-sniping.window-seconds", 10)) * 1000, Math.max(1, cfg().getLong("anti-sniping.extend-seconds", 10)) * 1000,
                Math.max(0, cfg().getInt("anti-sniping.max-extensions", 6)));
        long t0 = plugin.performance().start();
        CompletableFuture<AuctionStore.BidStatus> out = new CompletableFuture<>();
        plugin.database().submit(c -> {
            AuctionStore.BidResult result = AuctionStore.bid(c, lotId, id, name, amount, expectedHigh, now, snipe);
            return new Object[] {result, AuctionStore.lot(c, lotId)};
        }).whenComplete((pair, error) -> plugin.main().execute(() -> {
            bidBusy.remove(id);
            plugin.performance().stop("bid (database round trip, off the main thread)", t0);
            if (error != null) {
                refusedBids++;
                plugin.getLogger().log(Level.SEVERE, "Bid of " + name + " failed; nothing was charged", error);
                if (p.isOnline()) {
                    plugin.messages().send(p, "auction.bid-error");
                }
                out.complete(AuctionStore.BidStatus.CLOSED);
                return;
            }
            AuctionStore.BidResult result = (AuctionStore.BidResult) pair[0];
            AuctionStore.Lot fresh = (AuctionStore.Lot) pair[1];
            if (fresh != null && lot != null && fresh.id().equals(lot.id())) {
                lot = fresh;
            }
            afterBid(p, result);
            refreshMenus();
            out.complete(result.status());
        }));
        return out;
    }

    private void afterBid(Player p, AuctionStore.BidResult r) {
        switch (r.status()) {
            case OK -> {
                bids++;
                plugin.money().applied(p.getUniqueId(), r.money(), TxType.AUCTION_BID, "auction");
                plugin.messages().send(p, "auction.bid-ok", "amount", plugin.messages().money(r.amount()));
                if (r.refunded() != null) {
                    plugin.money().applied(r.refunded(), r.refundMoney(), TxType.AUCTION_REFUND, "auction");
                    Player outbid = Bukkit.getPlayer(r.refunded());
                    if (outbid != null) {
                        plugin.messages().send(outbid, "auction.bid-outbid", "amount", plugin.messages().money(r.amount()), "refund",
                                plugin.messages().money(r.refundAmount()));
                    }
                }
                // the room hears about the newest highest bid at most once a second (rapid bidding never floods chat)
                pendingHighName = cfg().getBoolean("bidding.show-highest-bidder", true) ? p.getName() : null;
                pendingHighAmount = r.amount();
                updateHud(now());
                if (r.extended()) {
                    Component ext = plugin.messages().get("auction.extended", "seconds", cfg().getLong("anti-sniping.extend-seconds", 10));
                    for (Player a : audience()) {
                        a.sendMessage(ext);
                    }
                }
            }
            case TOO_LOW -> {
                refusedBids++;
                plugin.messages().send(p, "auction.bid-too-low", "amount", plugin.messages().money(r.minimum()));
            }
            case CHANGED -> {
                refusedBids++;
                plugin.messages().send(p, "auction.bid-changed");
            }
            case ALREADY_HIGHEST -> {
                refusedBids++;
                plugin.messages().send(p, "auction.bid-already-highest");
            }
            case INSUFFICIENT -> {
                refusedBids++;
                plugin.messages().send(p, "auction.bid-insufficient", "currency", plugin.messages().currency());
            }
            default -> {
                refusedBids++;
                plugin.messages().send(p, "auction.bid-closed");
            }
        }
    }

    private void settle() {
        if (phase != Phase.BIDDING || lot == null) {
            return;
        }
        String lotId = lot.id();
        long now = now();
        phase = Phase.SOLD;
        phaseEndsAt = Long.MAX_VALUE;
        long t0 = plugin.performance().start();
        plugin.database().submit(c -> {
            AuctionStore.Settlement s = AuctionStore.settle(c, lotId, now, false);
            return new Object[] {s, AuctionStore.lot(c, lotId)};
        }).whenComplete((pair, error) -> plugin.main().execute(() -> {
            plugin.performance().stop("settlement (database round trip, off the main thread)", t0);
            if (error != null) {
                plugin.getLogger().log(Level.SEVERE, "Lot " + lotId + " could not be settled; it is cancelled and refunded", error);
                cancel("ERROR");
                return;
            }
            AuctionStore.Settlement s = (AuctionStore.Settlement) pair[0];
            AuctionStore.Lot fresh = (AuctionStore.Lot) pair[1];
            if (fresh != null) {
                lot = fresh;
            }
            if (s.status() == AuctionStore.SettleStatus.NOT_YET) {
                // a late bid extended the lot meanwhile: keep bidding
                phase = Phase.BIDDING;
                phaseEndsAt = lot.endsAt();
                return;
            }
            sold(s);
        }));
    }

    private void sold(AuctionStore.Settlement s) {
        ItemStack stack = stack(lot);
        if (s.status() == AuctionStore.SettleStatus.SOLD) {
            plugin.announcer().announceRaw("auction-won-" + lot.id(), plugin.messages().get("auction.announce-winner", "player",
                    s.winnerName() == null ? "?" : s.winnerName(), "item", itemName(stack), "amount", plugin.messages().money(s.amount())),
                    Priority.HIGH);
            Player winner = Bukkit.getPlayer(s.winner());
            if (winner != null) {
                plugin.messages().send(winner, "auction.won", "item", itemName(stack), "amount", plugin.messages().money(s.amount()));
                if (deliveryAllowed(winner)) {
                    plugin.shop().deliverPending(winner);
                }
            }
            pendingHighName = null;
            celebrate(s, stack);
            director.flash();
            plugin.getLogger().info("Auction lot " + lot.id() + " sold to " + s.winnerName() + " for " + s.amount());
        } else {
            Component line = plugin.messages().get("auction.announce-unsold", "item", itemName(stack));
            for (Player p : audience()) {
                p.sendMessage(line);
            }
            plugin.getLogger().info("Auction lot " + lot.id() + " was not sold (no bids)");
        }
        phaseEndsAt = now() + Math.max(1, cfg().getLong("timing.winner-seconds", 5)) * 1000;
        hud.hide();
        refreshMenus();
    }

    /** The winner on everybody's screen, one premium sound, one restrained burst at the stand. */
    private void celebrate(AuctionStore.Settlement s, ItemStack stack) {
        try {
            Title title = Title.title(plugin.messages().get("auction.title-sold"), plugin.messages().get("auction.subtitle-sold", "player",
                    s.winnerName() == null ? "?" : s.winnerName(), "item", itemName(stack), "amount", plugin.messages().money(s.amount())),
                    Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(2600), Duration.ofMillis(600)));
            Sound sold = Sound.sound(Key.key("minecraft:ui.toast.challenge_complete"), Sound.Source.MASTER, 0.5f, 1.0f);
            List<Player> room = audience();
            for (Player p : room) {
                p.showTitle(title);
                p.playSound(sold, Sound.Emitter.self());
            }
            World world = Bukkit.getWorld(arena.world());
            if (world != null) {
                director.audience(room, this::lowEffects);
                director.effect(world, arena, "celebrate");
            }
            if (cast != null) {
                cast.crouch("auctioneer", true);
                Bukkit.getScheduler().runTaskLater(plugin, () -> safely(() -> cast.crouch("auctioneer", false)), 10L);
            }
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "The winner presentation failed; the sale itself is done", e);
        }
    }

    /** Once a second: the newest highest bid, if any came in. */
    private void announcePendingHigh() {
        if (pendingHighAmount <= 0 || phase != Phase.BIDDING) {
            pendingHighAmount = 0;
            return;
        }
        String name = pendingHighName;
        long amount = pendingHighAmount;
        pendingHighAmount = 0;
        Component line = plugin.messages().get("auction.bid-new-high", "player", name == null ? plugin.messages().raw("auction.someone") : name,
                "amount", plugin.messages().money(amount));
        long major = Math.max(1, cfg().getLong("bidding.major-bid", 0));
        boolean big = cfg().getLong("bidding.major-bid", 0) > 0 && amount >= major;
        long now = System.currentTimeMillis();
        Sound tick = Sound.sound(Key.key("minecraft:block.note_block.bell"), Sound.Source.MASTER, 0.35f, 1.5f);
        boolean sound = now - lastHighSound > 1500;
        if (sound) {
            lastHighSound = now;
        }
        for (Player a : audience()) {
            if (name == null || !a.getName().equals(name)) {
                a.sendMessage(line);
            }
            if (sound) {
                a.playSound(tick, Sound.Emitter.self());
            }
            if (big) {
                a.sendActionBar(plugin.messages().get("auction.major-bid", "amount", plugin.messages().money(amount)));
            }
        }
    }

    // ---------------------------------------------------------------- the auction HUD (one boss bar, updated once a second)

    private void showHud(long total) {
        if ("BOSSBAR".equalsIgnoreCase(cfg().getString("hud.style", "BOSSBAR")) && lot != null) {
            hud.show(audience(), lot, itemName(stack(lot)), total, now());
        }
    }

    private void updateHud(long now) {
        if (hud.visible() && lot != null) {
            hud.update(lot, itemName(stack(lot)), now);
        }
    }

    /** After SOLD / COOLDOWN / REVEAL: the next step. */
    private void advance() {
        switch (phase) {
            case SOLD -> {
                if (lotIndex + 1 < lots.size()) {
                    phase = Phase.COOLDOWN;
                    phaseEndsAt = now() + Math.max(0, cfg().getLong("timing.cooldown-seconds", 10)) * 1000;
                    stage.clear();
                } else {
                    end();
                }
            }
            case COOLDOWN -> {
                lotIndex++;
                lot = lots.get(lotIndex);
                phase = Phase.REVEAL;
                phaseEndsAt = now() + 4000;
                showLot();
                director.flash();
            }
            case REVEAL -> beginBidding();
            default -> { }
        }
    }

    // ---------------------------------------------------------------- ending and cancelling

    private void end() {
        phase = Phase.ENDING;
        director.stopAll(false);
        stage.clear();
        safely(cast::removeAll);
        Component line = plugin.messages().get("auction.ended");
        for (Player p : audience()) {
            p.sendMessage(line);
        }
        returnEveryone(null);
        finishSession();
    }

    private void returnEveryone(String messageKey) {
        for (Guest g : new ArrayList<>(guests.values())) {
            Player p = Bukkit.getPlayer(g.uuid());
            if (p != null && p.isOnline()) {
                returnHome(p, toRow(g), messageKey);
            }
        }
        guests.clear();
    }

    private void finishSession() {
        hud.hide();
        pendingHighAmount = 0;
        for (UUID id : new ArrayList<>(sneaks.keySet())) {
            if (tester == null || !tester.equals(id)) {
                sneaks.remove(id);
            }
        }
        resetSeating();
        phase = Phase.IDLE;
        session = null;
        lots = List.of();
        lot = null;
        bidBusy.clear();
        closeMenus();
        // a sold one-off item is disabled by the settlement: the item list (and the scheduler) must know
        items.refresh();
    }

    /** Cancels the running auction: every held bid is refunded in full, everybody is returned. */
    public void cancel(String reason) {
        if (phase == Phase.IDLE) {
            return;
        }
        List<String> ids = new ArrayList<>();
        for (AuctionStore.Lot l : lots) {
            ids.add(l.id());
        }
        long now = now();
        director.stopAll(false);
        stage.clear();
        safely(cast::removeAll);
        plugin.database().submit(c -> {
            List<AuctionStore.Refund> refunds = new ArrayList<>();
            for (String id : ids) {
                AuctionStore.Refund r = AuctionStore.cancel(c, id, now);
                if (r != null) {
                    refunds.add(r);
                }
            }
            return refunds;
        }).whenComplete((refunds, error) -> plugin.main().execute(() -> {
            if (error != null) {
                plugin.getLogger().log(Level.SEVERE, "Cancelling the auction failed; held bids are refunded on the next start", error);
                return;
            }
            for (AuctionStore.Refund r : refunds) {
                plugin.money().applied(r.uuid(), r.money(), TxType.AUCTION_REFUND, "auction");
                Player p = Bukkit.getPlayer(r.uuid());
                if (p != null) {
                    plugin.messages().send(p, "auction.cancelled-refund", "amount", plugin.messages().money(r.amount()));
                }
            }
        }));
        if (!"NO_PARTICIPANTS".equals(reason)) {
            Component line = plugin.messages().get("auction.cancelled");
            for (Player p : audience()) {
                p.sendMessage(line);
            }
        }
        plugin.getLogger().info("Auction " + session + " cancelled (" + reason + ")");
        phase = Phase.ENDING;
        returnEveryone(null);
        finishSession();
    }

    /** Plugin disable: refund what is held (synchronously), give game modes back. Players are returned on their next join or start. */
    public void shutdown() {
        director.stopAll(false);
        stage.clear();
        hud.hide();
        // everybody stands up before the server saves them: no seat is ever stored with a player
        mounts.removeAll();
        hands(HandView.none("plugin stopped"));
        for (UUID id : new ArrayList<>(offMap)) {
            forgetView(id);
        }
        World room = arena.world().isBlank() ? null : Bukkit.getWorld(arena.world());
        if (room != null) {
            lights.rest(room);
        }
        if (cast != null) {
            safely(cast::removeAll);
        }
        if (phase != Phase.IDLE && !lots.isEmpty()) {
            long now = now();
            List<String> ids = new ArrayList<>();
            for (AuctionStore.Lot l : lots) {
                ids.add(l.id());
            }
            try {
                plugin.database().sync(c -> {
                    for (String id : ids) {
                        AuctionStore.cancel(c, id, now);
                    }
                    return null;
                });
                plugin.getLogger().info("The running auction was cancelled because the plugin stopped; held bids were refunded");
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "Could not cancel the auction on shutdown; it is refunded on the next start", e);
            }
        }
        phase = Phase.IDLE;
    }

    // ---------------------------------------------------------------- the bidding menu

    public void openMenu(Player p) {
        if (!guests.containsKey(p.getUniqueId())) {
            plugin.messages().send(p, "auction.bid-not-participant");
            return;
        }
        new AuctionMenu(plugin, this, p).open(p);
    }

    private void refreshMenus() {
        for (Player p : audience()) {
            if (Menu.current(p) instanceof AuctionMenu m) {
                m.refresh();
            }
        }
    }

    private void closeMenus() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (Menu.current(p) instanceof AuctionMenu) {
                p.closeInventory();
            }
        }
    }

    // ---------------------------------------------------------------- preferences

    public void preferences(Player p, Boolean skip, Boolean low) {
        UUID id = p.getUniqueId();
        plugin.database().submit(c -> {
            boolean[] cur = AuctionStore.prefs(c, id);
            boolean s = skip == null ? cur[0] : skip;
            boolean l = low == null ? cur[1] : low;
            AuctionStore.prefs(c, id, s, l);
            return new boolean[] {s, l};
        }).whenComplete((now, error) -> plugin.main().execute(() -> {
            if (error != null || now == null) {
                return;
            }
            prefs.put(id, now);
            if (skip != null) {
                plugin.messages().send(p, now[0] ? "auction.prefs-skip-on" : "auction.prefs-skip-off");
            }
            if (low != null) {
                plugin.messages().send(p, now[1] ? "auction.prefs-low-on" : "auction.prefs-low-off");
            }
        }));
    }

    /** /blackmarket auction skip: only optional parts, only when staff allowed it (see CinematicDirector#skip). */
    public void skip(Player p) {
        if (director.skip(p)) {
            plugin.messages().send(p, "auction.skipped");
        } else {
            plugin.messages().send(p, "auction.skip-not-now");
        }
    }

    /**
     * Double sneak: two separate presses (released in between) within {@code cinematic.skip.double-sneak-ms}.
     * Holding Shift is one press. Presses closer than 60 ms are packet noise and ignored. Only optional parts
     * of the introduction can be skipped; a single press never does anything.
     */
    @EventHandler
    public void onInput(PlayerInputEvent event) {
        Player p = event.getPlayer();
        UUID id = p.getUniqueId();
        boolean watchingSomething = director.running() && (guests.containsKey(id) || id.equals(tester));
        if (!watchingSomething) {
            sneaks.remove(id);
            return;
        }
        boolean down = event.getInput().isSneak();
        long[] state = sneaks.computeIfAbsent(id, k -> new long[] {0, 0});
        boolean wasDown = state[1] == 1;
        state[1] = down ? 1 : 0;
        if (!down || wasDown) {
            return;
        }
        long now = System.currentTimeMillis();
        long gap = now - state[0];
        long window = Math.max(150, Math.min(1500, cfg().getLong("cinematic.skip.double-sneak-ms", 450)));
        if (gap < 60) {
            return;
        }
        state[0] = now;
        if (gap <= window && cfg().getBoolean("cinematic.skip.enabled", false)
                && "DOUBLE_SNEAK".equalsIgnoreCase(cfg().getString("cinematic.skip.gesture", "DOUBLE_SNEAK"))) {
            state[0] = 0;
            if (director.skip(p)) {
                plugin.messages().send(p, "auction.skipped");
            }
        }
    }

    /** Sneaking does not stand a seated participant up; only leaving the auction does. */
    @EventHandler(ignoreCancelled = true)
    public void onDismount(EntityDismountEvent event) {
        if (!(event.getEntity() instanceof Player p) || !mounts.isSeat(event.getDismounted()) || mounts.releasing(p)) {
            return;
        }
        UUID id = p.getUniqueId();
        boolean seatedHere = mounts.hasSeat(p) && (guests.containsKey(id) || id.equals(tester));
        if (!seatedHere) {
            // a seat nobody owns any more (left from a crash): let them off and remove it
            Entity seat = event.getDismounted();
            Bukkit.getScheduler().runTask(plugin, seat::remove);
            return;
        }
        if (event.isCancellable()) {
            event.setCancelled(true);
            mounts.refused();
        } else {
            mounts.reseatLater(p);
        }
    }

    /** Seats left by a crash in chunks that load later. */
    @EventHandler
    public void onEntitiesLoad(EntitiesLoadEvent event) {
        if (!arena.world().isBlank() && event.getWorld().getName().equals(arena.world())) {
            int n = mounts.sweep(event.getEntities());
            if (n > 0) {
                plugin.getLogger().info("Removed " + n + " leftover auction seat(s)");
            }
        }
    }

    /** Another plugin teleporting a seated participant: they stand up first (Paper refuses to move a passenger). */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player p = event.getPlayer();
        if (mounts.hasSeat(p) && !transferring.contains(p.getUniqueId()) && event.getTo() != null
                && !event.getTo().getWorld().equals(p.getWorld())) {
            mounts.unseat(p);
        }
    }

    // ---------------------------------------------------------------- events

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        // a seat restored with the player after a crash: off it, and it is removed
        if (p.isInsideVehicle() && mounts.isSeat(p.getVehicle())) {
            mounts.unseat(p);
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline()) {
                returnIfStranded(p);
            }
        }, 20L);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onQuit(PlayerQuitEvent event) {
        Player p = event.getPlayer();
        // off the seat before the server saves them (a vehicle would be saved with the player); the way home
        // stays stored for their next join
        director.release(p);
        mounts.unseat(p);
        forgetView(p.getUniqueId());
        hud.hideFrom(p);
        sneaks.remove(p.getUniqueId());
        if (p.getUniqueId().equals(tester)) {
            endTest(false);
        }
        guests.remove(p.getUniqueId());
        transferring.remove(p.getUniqueId());
        bidBusy.remove(p.getUniqueId());
        prefs.remove(p.getUniqueId());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player p = event.getPlayer();
        UUID id = p.getUniqueId();
        if (transferring.contains(id) || !guests.containsKey(id) || !event.getFrom().getName().equals(arena.world())) {
            return;
        }
        // left the auction world some other way (/spawn, a portal): they are no longer at the auction
        guests.remove(id);
        director.release(p);
        mounts.unseat(p);
        reveal(p);
        hud.hideFrom(p);
        leaves++;
        plugin.database().submit(c -> {
            AuctionStore.removeParticipant(c, id);
            return null;
        });
        plugin.shop().deliverPending(p);
    }

    // ---------------------------------------------------------------- staff tests (never public)

    /**
     * The whole experience for one staff member only: they are taken to the first seat and sit down, the
     * NPCs appear, the introduction plays with the camera, lights, photographers and effects, the item is
     * revealed as a Mythic lot, the bidding opens (titles only: no lots, no bids, no money), and then
     * everything is removed and they are taken back where they stood. Nobody else sees the camera or the
     * titles. {@link #abortTest} stops it at any moment. The way back is stored first, so even a crash
     * returns them on their next join.
     */
    public String testCinematic(Player staff, ItemStack item) {
        if (phase != Phase.IDLE || director.running() || tester != null) {
            return "an auction or a test is already running";
        }
        World world = Bukkit.getWorld(arena.world());
        if (world == null) {
            return "the auction world is not set or not loaded";
        }
        if (timeline.steps().isEmpty()) {
            return "the cinematic timeline is empty";
        }
        if (arena.audience().isEmpty()) {
            return "the arena has no audience positions";
        }
        if (staff.isInsideVehicle() && !mounts.isSeat(staff.getVehicle())) {
            return "get off what you are riding first";
        }
        UUID id = staff.getUniqueId();
        tester = id;
        testFrom = staff.getLocation().clone();
        Location from = testFrom;
        int seatNo = 0;
        Location seat = arena.audience().get(seatNo).in(world);
        Location arrive = facingStage(sitting ? mounts.mountPoint(seat) : seat);
        String mode = staff.getGameMode().name();
        plugin.database().submit(c -> {
            AuctionStore.saveParticipant(c, new AuctionStore.Participant(id, "test", from.getWorld().getName(), from.getX(), from.getY(),
                    from.getZ(), from.getYaw(), from.getPitch(), mode, null, false), now());
            return null;
        }).whenComplete((v, error) -> plugin.main().execute(() -> {
            if (error != null || !staff.isOnline() || tester == null) {
                endTest(false);
                return;
            }
            transferring.add(id);
            director.prepare(world, arena);
            conceal(staff);
            seating.showFor(world, seatNo).thenCompose(x -> Teleports.to(staff, arrive))
                    .whenComplete((ok, terr) -> plugin.main().execute(() -> {
                        transferring.remove(id);
                        if (terr != null || !Boolean.TRUE.equals(ok) || !staff.isOnline() || tester == null) {
                            endTest(false);
                            return;
                        }
                        if (sitting) {
                            mounts.seat(staff, seat);
                        }
                        runTest(staff, world, item);
                    }));
        }));
        return null;
    }

    private void runTest(Player staff, World world, ItemStack item) {
        spawnCast();
        AuctionStore.Lot fake = new AuctionStore.Lot("test", "test", 1, 0, plugin.shop().encode(item), ShopItem.Rarity.MYTHIC, "TEST",
                100, 10, 0, 0, 0, 0, null, null, 0);
        AuctionStore.Lot saved = lot;
        lot = fake;
        Map<String, Object> kv = placeholders();
        lot = saved;
        Runnable reveal = () -> {
            ItemStack shown = item.clone();
            stage.reveal(world, arena.display(), shown, Text.mm(ShopItem.Rarity.MYTHIC.color() + ShopItem.Rarity.MYTHIC.display()).appendNewline()
                    .append(itemName(shown)), cfg().getDouble("cinematic.display-scale", 1.6), cfg().getInt("cinematic.display-turn-seconds", 4),
                    glow(ShopItem.Rarity.MYTHIC));
        };
        Runnable done = () -> {
            if (!staff.isOnline() || tester == null) {
                return;
            }
            staff.showTitle(Title.title(plugin.messages().get("auction.title-bidding"), plugin.messages().get("auction.subtitle-bidding",
                    "price", plugin.messages().money(100)), Title.Times.times(Duration.ofMillis(250), Duration.ofMillis(1800), Duration.ofMillis(500))));
            staff.playSound(Sound.sound(Key.key("minecraft:block.note_block.chime"), Sound.Source.MASTER, 0.7f, 1.2f),
                    Sound.Emitter.self());
            testCleanup = Bukkit.getScheduler().runTaskLater(plugin, () -> endTest(true), 80L);
        };
        director.start(timeline, world, arena, cast, lights, List.of(staff), arena.cameras().isEmpty() ? List.of() : List.of(staff), kv,
                "mythic", p -> false, reveal, done);
    }

    /** Stops a running cinematic test (staff command). True when one was running. */
    public boolean abortTest() {
        if (tester == null) {
            return false;
        }
        endTest(false);
        return true;
    }

    private void endTest(boolean finished) {
        UUID id = tester;
        if (id == null) {
            return;
        }
        tester = null;
        if (testCleanup != null) {
            testCleanup.cancel();
            testCleanup = null;
        }
        director.stopAll(false);
        stage.clear();
        safely(cast::removeAll);
        Player staff = Bukkit.getPlayer(id);
        Location back = testFrom;
        testFrom = null;
        sneaks.remove(id);
        if (staff != null) {
            mounts.unseat(staff);
        }
        resetSeating();
        if (staff == null || !staff.isOnline() || back == null || back.getWorld() == null) {
            // the stored way back is used on their next join
            if (staff != null) {
                reveal(staff);
            } else {
                forgetView(id);
            }
            return;
        }
        transferring.add(id);
        Teleports.to(staff, back).whenComplete((ok, error) -> plugin.main().execute(() -> {
            transferring.remove(id);
            reveal(staff);
            if (error != null || !Boolean.TRUE.equals(ok)) {
                plugin.getLogger().warning("Could not take " + staff.getName() + " back after the cinematic test; they are returned on their next join");
                return;
            }
            plugin.database().submit(c -> {
                AuctionStore.removeParticipant(c, id);
                return null;
            });
            if (staff.isOnline()) {
                staff.sendMessage(plugin.messages().format(finished ? "<prefix><green>Cinematic test finished; everything was removed."
                        : "<prefix><yellow>Cinematic test stopped; everything was removed."));
            }
        }));
    }

    private ArenaChecks checks() {
        return new ArenaChecks(plugin, arena, seating, sitting, mounts.height(), timeline);
    }

    /** Shows every arena position to one staff member for ten seconds (particles only they see). */
    public void preview(Player staff) {
        checks().preview(staff);
    }

    /** Camera timing, speed and clearance of the introduction in this arena; see {@link ArenaChecks}. */
    public CompletableFuture<List<String>> checkCinematic() {
        return checks().checkCinematic();
    }

    /** Whether people can stand and sit at the arena's positions; see {@link ArenaChecks}. */
    public CompletableFuture<List<String>> validateBlocks() {
        return checks().validateBlocks();
    }

    // ---------------------------------------------------------------- staff and diagnostics

    /** /blackmarket auction (info) */
    public void info(CommandSender to) {
        long now = now();
        switch (phase) {
            case IDLE -> {
                boolean staff = to.hasPermission("blackmarket.admin.auction");
                switch (schedulerState) {
                    case SCHEDULED -> {
                        if (nextAutoAt > now) {
                            plugin.messages().send(to, "auction.info-scheduled", "time", Text.duration((nextAutoAt - now + 999) / 1000));
                        } else {
                            plugin.messages().send(to, "auction.info-none");
                        }
                    }
                    case WAITING_FOR_PLAYERS -> {
                        String[] count = schedulerDetail.split("/");
                        plugin.messages().send(to, "auction.info-waiting-players", "online", count[0], "needed", count.length > 1 ? count[1] : "?");
                    }
                    case STARTING -> plugin.messages().send(to, "auction.info-starting");
                    case WAITING_FOR_ITEMS, ARENA_UNAVAILABLE, RETRYING_AFTER_FAILURE -> {
                        if (staff) {
                            plugin.messages().send(to, "auction.info-delayed-staff", "reason", schedulerLine());
                        } else {
                            plugin.messages().send(to, "auction.info-delayed");
                        }
                    }
                    default -> plugin.messages().send(to, "auction.info-none");
                }
            }
            case GATHERING -> plugin.messages().send(to, "auction.info-gathering", "time", Text.duration(Math.max(0, phaseEndsAt - now) / 1000));
            default -> {
                if (lot != null) {
                    plugin.messages().send(to, "auction.info-running", "item", itemName(stack(lot)), "bid",
                            lot.highBidder() == null ? "-" : plugin.messages().money(lot.highBid()), "time",
                            Text.duration(Math.max(0, (phase == Phase.BIDDING ? lot.endsAt() : phaseEndsAt) - now) / 1000));
                } else {
                    plugin.messages().send(to, "auction.info-none");
                }
            }
        }
    }

    public List<String> diagnostics() {
        List<String> out = new ArrayList<>();
        out.add("Automatic auctions: " + schedulerState + " - " + schedulerLine() + "; selection " + AuctionSelector.mode(cfg()).name()
                + ", " + items.enabledCount() + " of " + items.cached().size() + " auction items enabled");
        out.add("Auction: " + phase + (session == null ? "" : " (" + session + ", lot " + (lotIndex + 1) + "/" + lots.size() + ")") + ", "
                + guests.size() + " participants, " + director.viewerCount() + " watching the camera, " + mounts.count() + " seated");
        out.add("Auction entities: NPCs " + (cast == null ? 0 : cast.count()) + " (" + (cast == null ? "none" : cast.kind()) + "), stand "
                + stage.entities() + ", cinematic " + director.entities() + " (beam and stand-ins; cameras exist only on the viewers' clients)");
        out.add("Auctions run: " + auctionsRun + ", joins " + joins + ", leaves " + leaves + ", transfer failures " + transferFailures
                + ", bids " + bids + " (" + refusedBids + " refused), intro skips " + director.skips());
        out.add("Arena: " + (arena.enabled() ? "enabled" : "disabled") + ", world '" + arena.world() + "', "
                + (arenaProblems.isEmpty() ? "valid" : "problems: " + String.join("; ", arenaProblems)));
        out.add("Inventories: " + groups.state() + " - " + groups.detail());
        out.add(seating.diagnostics());
        out.add(mounts.diagnostics() + (sitting ? "" : " (sitting is off in this arena: seating.sit)"));
        out.add("View: " + hands.diagnostics());
        String exposure = mapExposure();
        Boolean onMap = arena.world().isBlank() ? null : plugin.map().publiclyShown(arena.world());
        out.add(exposure != null ? exposure : "Live map: the auction world is " + (onMap == null ? "not checked (no map plugin or no arena world)"
                : "hidden from the public map"));
        out.add("Camera: " + director.cameras().detail() + ", " + director.cameraPackets() + " camera packets sent, " + director.cameraFailures()
                + " not sent, " + director.seatCuts() + " viewers without a clear way back to their seat (cut), stand-ins " + director.standIns().created()
                + " made (" + director.standIns().failures() + " failed); timeline " + timeline.length() + " ticks, " + director.plan().moves().size()
                + " camera moves; " + lights.diagnostics()
                + (tester != null ? "; a staff cinematic test is running" : ""));
        if (lastProblem != null) {
            out.add("Last auction problem: " + lastProblem);
        }
        return out;
    }

    public int activeTasks() {
        int n = 0;
        for (var t : Bukkit.getScheduler().getPendingTasks()) {
            if (t.getOwner() == plugin) {
                n++;
            }
        }
        return n;
    }

    // ---------------------------------------------------------------- auction items (staff)

    public AuctionItems items() {
        return items;
    }

    public CompletableFuture<List<AuctionStore.Lot>> history(int limit) {
        return Futures.on(plugin.main(), plugin.database().submit(c -> AuctionStore.history(c, limit)));
    }


    private void safely(Runnable r) {
        try {
            r.run();
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Auction clean-up step failed", e);
        }
    }

    /** For tests: the session id of the running auction. */
    public String session() {
        return session;
    }

    public long bidsPlaced() {
        return bids;
    }

    static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
