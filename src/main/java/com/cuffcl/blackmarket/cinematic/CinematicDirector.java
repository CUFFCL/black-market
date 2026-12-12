package com.cuffcl.blackmarket.cinematic;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.auction.Arena;
import com.cuffcl.blackmarket.auction.RoomLights;
import com.cuffcl.blackmarket.npc.AuctionCast;
import com.cuffcl.blackmarket.util.Chunks;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.logging.Level;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Transformation;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Runs the auction introduction for the players in the room. Players stay seated and keep their own game
 * mode the whole time: nobody is put in spectator mode, nobody flies, sneaking does nothing.
 *
 * <p><b>The camera (1.0.9).</b> The CAMERA steps become a {@link CameraPlan}: eased moves, curves, arcs
 * around the subject, and a last move back into each viewer's own seat. Every viewer has their own camera
 * on their own client ({@link CameraControl}); once a tick the plugin sends it the exact pose for that
 * moment, slightly ahead of time so the client's smoothing lands on it. A viewer's own body, which the
 * game does not draw while the view is elsewhere, is shown to them by a stand-in ({@link StandIns}).
 * At the end the view is handed back where the camera already is, in the seat, facing the stage.
 *
 * <p><b>Mandatory.</b> The introduction, the reveal and the opening of the bidding always play to the end.
 * A single sneak never skips anything. Staff can mark optional parts ({@code SKIPPABLE}); only those can
 * be skipped, and only with an intentional double sneak or the clickable command, when
 * {@code cinematic.skip.enabled} is true.
 *
 * <p><b>Effects.</b> Lighting fades a few prepared blocks (see {@link RoomLights}), the light beam is two
 * text displays, particles come from fixed presets. All of it has per-event limits, follows the
 * performance guard (nothing optional while the server is busy) and leaves players with low effects out.
 */
public final class CinematicDirector {
    /** The stand-in shows once the camera is this far from the viewer's eyes. */
    private static final double STAND_IN_DISTANCE = 1.6;
    /** Stand-ins made per tick at the start of a show (a full room's are spread over a few ticks). */
    private static final int STAND_INS_PER_TICK = 12;

    private final BlackMarketPlugin plugin;
    private final NamespacedKey tag;
    private final Map<UUID, Viewer> viewers = new LinkedHashMap<>();
    private final Map<UUID, Location> pendingStandIns = new LinkedHashMap<>();
    private final List<BukkitTask> tasks = new ArrayList<>();
    private final List<Entity> beam = new ArrayList<>();
    private final StandIns standIns;
    private CameraControl cameras = CameraControl.none("not started");
    private CameraPlan plan = CameraPlan.empty();
    private CameraPlan.Blocked blocked;
    private Function<Player, Location> seats = p -> null;
    private BukkitTask task;
    private Timeline timeline;
    private World world;
    private Arena arena;
    private AuctionCast cast;
    private RoomLights lights = RoomLights.none();
    private Map<String, Object> placeholders = Map.of();
    private Collection<Player> audience = List.of();
    private Runnable reveal = () -> { };
    private Runnable onEnd = () -> { };
    private Predicate<Player> lowEffects = p -> false;
    private String rarity = "";
    private int tick;
    private boolean revealed;
    private long started;
    private long runs;
    private long skips;
    private long cameraPackets;
    private long cameraFailures;
    private long seatCuts;
    private int particlesThisEvent;
    private final Map<String, BukkitTask> fades = new HashMap<>();
    /** The room's blocks, read before the show (reading them takes a few tens of milliseconds). */
    private CameraPlan.Blocked roomGrid;
    private World roomWorld;
    private Arena roomArena;
    private long roomRead;

    /**
     * Reads the room's blocks for the camera checks ahead of time (during the gathering), so the first tick of
     * the show has nothing heavy to do. Kept for ten minutes, or until the world or the arena changes.
     */
    public void prepare(World world, Arena arena) {
        room(world, arena);
    }

    private CameraPlan.Blocked room(World world, Arena arena) {
        long now = System.currentTimeMillis();
        if (roomGrid != null && world != null && world.equals(roomWorld) && arena != null && arena.equals(roomArena) && now - roomRead < 600_000) {
            return roomGrid;
        }
        long t0 = plugin.performance().start();
        roomGrid = solidGrid(world, arena);
        roomWorld = world;
        roomArena = arena;
        roomRead = now;
        plugin.performance().stop("cinematic room read (camera checks)", t0);
        return roomGrid;
    }

    /** One viewer's camera: their track through the plan and their client-side camera. */
    private static final class Viewer {
        final UUID id;
        CameraPlan.Track track;
        CameraControl.Handle camera;
        int awayUntil = -1;

        Viewer(UUID id) {
            this.id = id;
        }
    }

    public CinematicDirector(BlackMarketPlugin plugin) {
        this.plugin = plugin;
        this.tag = new NamespacedKey(plugin, "auction_camera");
        this.standIns = new StandIns(plugin);
    }

    /** The camera implementation (checked once at startup). */
    public void cameras(CameraControl control) {
        this.cameras = control == null ? CameraControl.none("none") : control;
    }

    public CameraControl cameras() {
        return cameras;
    }

    /** Where a viewer sits: the point of their seat's mount (or null when they stand). */
    public void seats(Function<Player, Location> seatOf) {
        this.seats = seatOf == null ? p -> null : seatOf;
    }

    public StandIns standIns() {
        return standIns;
    }

    public boolean running() {
        return task != null;
    }

    public boolean watching(Player player) {
        Viewer v = viewers.get(player.getUniqueId());
        return v != null && v.camera != null && v.awayUntil < 0;
    }

    public int viewerCount() {
        return viewers.size();
    }

    public long runs() {
        return runs;
    }

    public long skips() {
        return skips;
    }

    public long cameraPackets() {
        return cameraPackets;
    }

    public long cameraFailures() {
        return cameraFailures;
    }

    public int tick() {
        return tick;
    }

    public CameraPlan plan() {
        return plan;
    }

    /** Entities this director has in the world right now (beam and stand-ins; the cameras exist only on clients). */
    public int entities() {
        int n = 0;
        for (Entity e : beam) {
            if (e.isValid()) {
                n++;
            }
        }
        return n + standIns.count() * 2;
    }

    /** The pose a viewer's camera has at the current moment, or null (for checks). */
    public Pose pose(Player player) {
        Viewer v = viewers.get(player.getUniqueId());
        return v == null || v.track == null ? null : v.track.at(Math.max(0, tick));
    }

    /**
     * Starts the introduction.
     *
     * @param audience    everybody in the room (titles, chat, sounds, effects)
     * @param cameraUsers those whose view follows the camera
     * @param rarity      the lot's rarity (for the rarity effects), lower case
     * @param reveal      shows the lot on the stand (the REVEAL step, or the end when there is none)
     * @param onEnd       called once when the introduction is over (or stopped)
     */
    public void start(Timeline timeline, World world, Arena arena, AuctionCast cast, RoomLights lights, Collection<Player> audience,
                      Collection<Player> cameraUsers, Map<String, Object> placeholders, String rarity, Predicate<Player> lowEffects,
                      Runnable reveal, Runnable onEnd) {
        stopAll(false);
        this.timeline = timeline;
        this.world = world;
        this.arena = arena;
        this.cast = cast;
        this.lights = lights == null ? RoomLights.none() : lights;
        this.audience = new ArrayList<>(audience);
        this.placeholders = placeholders;
        this.rarity = rarity == null ? "" : rarity;
        this.lowEffects = lowEffects;
        this.reveal = reveal;
        this.onEnd = onEnd;
        this.tick = 0;
        this.revealed = false;
        this.particlesThisEvent = 0;
        this.started = System.currentTimeMillis();
        runs++;
        List<String> problems = new ArrayList<>();
        this.plan = CameraPlan.of(timeline, anchorsFor(arena), problems);
        this.blocked = null;
        if (!problems.isEmpty()) {
            plugin.getLogger().warning("Cinematic camera: " + String.join("; ", problems));
        }
        if (!plan.isEmpty() && cameras.available() && !cameraUsers.isEmpty()) {
            long t0 = plugin.performance().start();
            this.blocked = room(world, arena);
            for (Player p : cameraUsers) {
                addViewer(p, 0);
            }
            plugin.performance().stop("cinematic cameras opened", t0);
            makeStandIns();
        }
        if (skipAllowed()) {
            Component hint = plugin.messages().get("auction.skip-hint");
            for (Player p : this.audience) {
                if (watching(p)) {
                    p.sendMessage(hint);
                }
            }
        }
        // steps due at tick 0 run now, in the same tick as the cameras open
        runDue(-1, 0);
        if (stopped()) {
            return;
        }
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::step, 1L, 1L);
    }

    private boolean stopped() {
        return timeline == null;
    }

    /**
     * A player who joined during the introduction (or is let back after skipping): their camera starts at
     * the current shot. Returns true when they watch now.
     */
    public boolean join(Player p) {
        if (task == null || plan.isEmpty() || !cameras.available() || viewers.containsKey(p.getUniqueId())) {
            return false;
        }
        if (!audience.contains(p)) {
            List<Player> more = new ArrayList<>(audience);
            more.add(p);
            audience = more;
        }
        if (blocked == null) {
            blocked = room(world, arena);
        }
        return addViewer(p, tick);
    }

    private boolean addViewer(Player p, int now) {
        if (!p.isOnline() || !p.getWorld().equals(world)) {
            return false;
        }
        Viewer v = new Viewer(p.getUniqueId());
        Location mount = seats.apply(p);
        Pose seat = null;
        if (mount != null && p.isInsideVehicle()) {
            Location eye = p.getEyeLocation();
            seat = plan.seatPose(eye.getX(), eye.getY(), eye.getZ(), eye.getYaw(), eye.getPitch());
        }
        double[] via = seat == null ? null : plan.seatVia(seat, blockedFor(seat));
        if (seat != null && via == null && plan.endsAtSeat()) {
            seatCuts++;
        }
        v.track = plan.track(seat, via);
        v.camera = cameras.open(p, v.track.at(now));
        if (v.camera == null) {
            cameraFailures++;
            return false;
        }
        cameraPackets++;
        viewers.put(v.id, v);
        if (seat != null && mount != null) {
            pendingStandIns.put(v.id, mount);
        }
        return true;
    }

    /** The world check for one viewer: blocks and other people's heads, not their own. */
    private CameraPlan.Blocked blockedFor(Pose own) {
        if (blocked == null) {
            return null;
        }
        List<double[]> heads = new ArrayList<>();
        for (Player other : audience) {
            if (other.isOnline() && other.getWorld().equals(world)) {
                Location e = other.getEyeLocation();
                if (own == null || own.distanceSquared(e.getX(), e.getY(), e.getZ()) > 0.25) {
                    heads.add(new double[] {e.getX(), e.getY(), e.getZ()});
                }
            }
        }
        return withHeads(blocked, heads);
    }

    /** A world check that also keeps the camera out of seated people (head and shoulders around each eye point). */
    public static CameraPlan.Blocked withHeads(CameraPlan.Blocked grid, List<double[]> eyes) {
        return (x, y, z) -> {
            if (grid != null && grid.at(x, y, z)) {
                return true;
            }
            for (double[] h : eyes) {
                double dx = x - h[0];
                double dz = z - h[2];
                if (dx * dx + dz * dz < 0.2 && y > h[1] - 1.3 && y < h[1] + 0.45) {
                    return true;
                }
            }
            return false;
        };
    }

    private boolean skipAllowed() {
        return plugin.configs().auction().getBoolean("cinematic.skip.enabled", false) && timeline != null
                && timeline.steps().stream().anyMatch(s -> s.type() == Timeline.Type.SKIPPABLE);
    }

    private void later(long ticks, Runnable r) {
        tasks.add(Bukkit.getScheduler().runTaskLater(plugin, r, ticks));
        tasks.removeIf(t -> t.isCancelled() || !Bukkit.getScheduler().isQueued(t.getTaskId()));
    }

    private void runDue(int from, int to) {
        for (Timeline.Step s : timeline.due(from, to)) {
            try {
                run(s);
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Cinematic step " + s.type() + " at tick " + s.at() + " failed; skipped", e);
            }
            if (stopped()) {
                return;
            }
        }
    }

    private void step() {
        long t0 = plugin.performance().start();
        try {
            int previous = tick;
            tick = previous + 1;
            runDue(previous, tick);
            if (stopped()) {
                return;
            }
            moveCameras();
            if (tick > timeline.length() + 100) {
                plugin.getLogger().warning("The auction introduction ran too long and was ended by the watchdog");
                finish();
            }
        } finally {
            plugin.performance().stop("cinematic step", t0);
        }
    }

    /** A few stand-ins per tick: a full room's are spread over the first ticks of the show. */
    private void makeStandIns() {
        if (pendingStandIns.isEmpty()) {
            return;
        }
        long t0 = plugin.performance().start();
        int made = 0;
        for (var it = pendingStandIns.entrySet().iterator(); it.hasNext() && made < STAND_INS_PER_TICK; made++) {
            Map.Entry<UUID, Location> e = it.next();
            it.remove();
            Player p = Bukkit.getPlayer(e.getKey());
            if (p != null && p.isOnline() && viewers.containsKey(e.getKey())) {
                standIns.create(p, e.getValue());
            }
        }
        plugin.performance().stop("cinematic stand-ins made", t0);
    }

    /** Every viewer's camera to where it is a moment from now (the client's smoothing catches up). */
    private void moveCameras() {
        makeStandIns();
        int lead = cameras.lead();
        for (Viewer v : new ArrayList<>(viewers.values())) {
            Player p = Bukkit.getPlayer(v.id);
            if (p == null || !p.isOnline() || !p.getWorld().equals(world)) {
                drop(v.id, p);
                continue;
            }
            if (v.awayUntil >= 0) {
                if (tick >= v.awayUntil) {
                    v.awayUntil = -1;
                    v.camera = cameras.open(p, v.track.at(tick));
                    cameraPackets++;
                }
                continue;
            }
            if (cameras.move(p, v.camera, v.track.at(tick + lead))) {
                cameraPackets++;
            } else {
                cameraFailures++;
            }
            Pose seat = v.track.seat();
            if (seat != null && standIns.has(v.id)) {
                Pose now = v.track.at(tick);
                standIns.show(p, seat.distanceSquared(now.x(), now.y(), now.z()) > STAND_IN_DISTANCE * STAND_IN_DISTANCE);
            }
        }
    }

    private void run(Timeline.Step s) {
        switch (s.type()) {
            case CAMERA -> { }
            case TITLE -> {
                Title title = Title.title(plugin.messages().format(s.title(), flat()), plugin.messages().format(s.subtitle(), flat()),
                        Title.Times.times(Duration.ofMillis(s.fadeIn() * 50L), Duration.ofMillis(s.stay() * 50L),
                                Duration.ofMillis(s.fadeOut() * 50L)));
                for (Player p : online()) {
                    p.showTitle(title);
                }
            }
            case SOUND -> {
                Sound sound = ArrivalCinematic.sound(s.sound());
                if (sound != null) {
                    Sound tuned = Sound.sound(sound.name(), Sound.Source.MASTER, Math.max(0, Math.min(2, s.volume())),
                            Math.max(0.5f, Math.min(2, s.pitch())));
                    for (Player p : online()) {
                        p.playSound(tuned, Sound.Emitter.self());
                    }
                }
            }
            case CHAT -> {
                var line = plugin.messages().format(s.text(), flat());
                for (Player p : online()) {
                    p.sendMessage(line);
                }
            }
            case NPC -> npc(s.npc(), s.action());
            case FLASH -> flash();
            case REVEAL -> {
                // the lot rises only in front of a camera that has arrived: a move still under way is waited for
                int arrive = plan.arrival(tick);
                if (arrive > tick && arrive - tick <= 200) {
                    plugin.getLogger().info("Cinematic: the REVEAL at tick " + s.at() + " waits for the camera to arrive (tick " + arrive + ")");
                    later(arrive - tick, this::revealNow);
                } else {
                    revealNow();
                }
            }
            case LIGHTS -> {
                if (world != null && plugin.performance().healthy()) {
                    fadeLights(s.name(), !"off".equals(s.state()), s.fade());
                }
            }
            case BEAM -> {
                if ("off".equals(s.state())) {
                    beamOff();
                } else {
                    beamOn();
                }
            }
            case PARTICLES -> particles(s.name());
            case END -> finish();
            default -> { }
        }
    }

    /** A lighting cue, at once or faded over {@code ticks} (light blocks pass through their levels in between). */
    private void fadeLights(String group, boolean on, int ticks) {
        BukkitTask old = fades.remove(group);
        if (old != null) {
            old.cancel();
        }
        if (ticks <= 2) {
            lights.set(world, group, on);
            return;
        }
        double from = lights.fraction(world, group);
        double to = on ? 1 : 0;
        int[] t = {0};
        BukkitTask fade = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            t[0] += 2;
            double f = Math.min(1, t[0] / (double) ticks);
            double e = Ease.SMOOTH.apply(f);
            lights.level(world, group, from + (to - from) * e);
            if (f >= 1) {
                BukkitTask me = fades.remove(group);
                if (me != null) {
                    me.cancel();
                }
            }
        }, 0L, 2L);
        fades.put(group, fade);
    }

    private Object[] flat() {
        Object[] kv = new Object[placeholders.size() * 2];
        int i = 0;
        for (Map.Entry<String, Object> e : placeholders.entrySet()) {
            kv[i++] = e.getKey();
            kv[i++] = e.getValue();
        }
        return kv;
    }

    private List<Player> online() {
        List<Player> list = new ArrayList<>();
        for (Player p : audience) {
            if (p.isOnline() && p.getWorld().equals(world)) {
                list.add(p);
            }
        }
        return list;
    }

    /** The arena's positions for the camera plan. */
    public static CameraPlan.Anchors anchorsFor(Arena arena) {
        return new CameraPlan.Anchors() {
            @Override
            public Pose camera(String which) {
                if (arena == null) {
                    return null;
                }
                String w = which.trim().toLowerCase(Locale.ROOT);
                if (w.equals("display") || w.equals("auctioneer")) {
                    Arena.Point p = w.equals("display") ? arena.display() : arena.auctioneer();
                    if (p == null) {
                        return null;
                    }
                    double fy = p.y() + (w.equals("display") ? 1.0 : 1.6);
                    double yaw = Math.toRadians(p.yaw());
                    double fx = -Math.sin(yaw);
                    double fz = Math.cos(yaw);
                    if (Math.abs(fx) + Math.abs(fz) < 1e-6) {
                        fz = 1;
                    }
                    double ex = p.x() + fx * 3.2;
                    double ez = p.z() + fz * 3.2;
                    return Pose.looking(ex, fy + 0.4, ez, p.x(), fy, p.z());
                }
                Arena.Point photographer = photographer(arena, w);
                if (photographer != null) {
                    // a front three-quarter view of the photographer at three blocks, his camera and face in the picture
                    double yaw = Math.toRadians(photographer.yaw());
                    double fx = -Math.sin(yaw);
                    double fz = Math.cos(yaw);
                    double ex = photographer.x() + fx * 2.6 + fz * 1.5;
                    double ez = photographer.z() + fz * 2.6 - fx * 1.5;
                    double hy = photographer.y() + 1.4;
                    return Pose.looking(ex, hy + 0.3, ez, photographer.x(), hy, photographer.z());
                }
                Arena.Point literal = w.contains(" ") ? Arena.Point.parse(which.trim()) : null;
                if (literal != null) {
                    return Pose.of(literal.x(), literal.y(), literal.z(), literal.yaw(), literal.pitch());
                }
                try {
                    int index = Integer.parseInt(w) - 1;
                    if (index >= 0 && index < arena.cameras().size()) {
                        Arena.Point c = arena.cameras().get(index);
                        return Pose.of(c.x(), c.y(), c.z(), c.yaw(), c.pitch());
                    }
                } catch (NumberFormatException ignored) {
                    // not a number
                }
                return null;
            }

            @Override
            public double[] focus(String which) {
                if (arena == null) {
                    return null;
                }
                String w = which.trim().toLowerCase(Locale.ROOT);
                switch (w) {
                    case "display", "lot", "item" -> {
                        return arena.display() == null ? null : new double[] {arena.display().x(), arena.display().y() + 1.0, arena.display().z()};
                    }
                    case "auctioneer" -> {
                        return arena.auctioneer() == null ? null : new double[] {arena.auctioneer().x(), arena.auctioneer().y() + 1.6,
                                arena.auctioneer().z()};
                    }
                    case "photographer", "photographers" -> {
                        Arena.Point ph = photographer(arena, "photographer-1");
                        return ph == null ? null : new double[] {ph.x(), ph.y() + 1.4, ph.z()};
                    }
                    case "stage" -> {
                        Arena.Point d = arena.display() != null ? arena.display() : arena.auctioneer();
                        return d == null ? null : new double[] {d.x(), d.y() + 1.5, d.z() - 2.0};
                    }
                    case "audience" -> {
                        if (arena.audience().isEmpty()) {
                            return arena.centre() == null ? null : new double[] {arena.centre().x(), arena.centre().y() + 1.2, arena.centre().z()};
                        }
                        double x = 0;
                        double y = 0;
                        double z = 0;
                        for (Arena.Point p : arena.audience()) {
                            x += p.x();
                            y += p.y();
                            z += p.z();
                        }
                        int n = arena.audience().size();
                        return new double[] {x / n, y / n + 1.4, z / n};
                    }
                    default -> {
                        Arena.Point ph = photographer(arena, w);
                        if (ph != null) {
                            return new double[] {ph.x(), ph.y() + 1.4, ph.z()};
                        }
                        Pose c = camera(w);
                        if (c != null) {
                            return new double[] {c.x(), c.y(), c.z()};
                        }
                        String[] parts = w.split("\\s+");
                        if (parts.length == 3) {
                            try {
                                return new double[] {Double.parseDouble(parts[0]), Double.parseDouble(parts[1]), Double.parseDouble(parts[2])};
                            } catch (NumberFormatException ignored) {
                                return null;
                            }
                        }
                        return null;
                    }
                }
            }
        };
    }

    /** "photographer-N" (1-based) of the arena, or null. */
    static Arena.Point photographer(Arena arena, String name) {
        if (arena == null || !name.startsWith("photographer-")) {
            return null;
        }
        try {
            int n = Integer.parseInt(name.substring("photographer-".length()).trim());
            return n >= 1 && n <= arena.photographers().size() ? arena.photographers().get(n - 1) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * What a camera may not pass through, read once per introduction from the room's blocks into a grid
     * (the checks then cost nothing): anything but air and invisible light blocks.
     */
    public static CameraPlan.Blocked solidGrid(World world, Arena arena) {
        try {
            return grid(world, arena);
        } catch (RuntimeException | LinkageError e) {
            // without the room's blocks the camera still plays; the way down into the seats is then not checked
            return null;
        }
    }

    private static CameraPlan.Blocked grid(World world, Arena arena) {
        if (world == null || arena == null) {
            return null;
        }
        List<double[]> points = new ArrayList<>();
        for (Arena.Point p : arena.cameras()) {
            points.add(new double[] {p.x(), p.y(), p.z()});
        }
        for (Arena.Point p : arena.audience()) {
            points.add(new double[] {p.x(), p.y(), p.z()});
        }
        for (Arena.Point p : new Arena.Point[] {arena.display(), arena.auctioneer(), arena.centre(), arena.spectator()}) {
            if (p != null) {
                points.add(new double[] {p.x(), p.y(), p.z()});
            }
        }
        if (points.isEmpty()) {
            return null;
        }
        int x0 = Integer.MAX_VALUE;
        int y0 = Integer.MAX_VALUE;
        int z0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE;
        int y1 = Integer.MIN_VALUE;
        int z1 = Integer.MIN_VALUE;
        for (double[] p : points) {
            x0 = Math.min(x0, (int) Math.floor(p[0]) - 6);
            y0 = Math.min(y0, (int) Math.floor(p[1]) - 3);
            z0 = Math.min(z0, (int) Math.floor(p[2]) - 6);
            x1 = Math.max(x1, (int) Math.floor(p[0]) + 6);
            y1 = Math.max(y1, (int) Math.floor(p[1]) + 10);
            z1 = Math.max(z1, (int) Math.floor(p[2]) + 6);
        }
        y0 = Math.max(y0, world.getMinHeight());
        y1 = Math.min(y1, world.getMaxHeight() - 1);
        int sx = x1 - x0 + 1;
        int sy = y1 - y0 + 1;
        int sz = z1 - z0 + 1;
        if ((long) sx * sy * sz > 2_000_000) {
            return null;
        }
        // per block, which eighths (2 x 2 x 2) are filled: a full block all of them, a lectern, slab or stairs the ones
        // its shape covers, candles, chains and the like none (they do not hide what is behind them)
        byte[] solid = new byte[sx * sy * sz];
        Map<Long, ChunkSnapshot> snaps = new HashMap<>();
        for (int cx = x0 >> 4; cx <= x1 >> 4; cx++) {
            for (int cz = z0 >> 4; cz <= z1 >> 4; cz++) {
                if (world.isChunkLoaded(cx, cz)) {
                    snaps.put(Chunks.key(cx, cz), world.getChunkAt(cx, cz).getChunkSnapshot(false, false, false));
                }
            }
        }
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                ChunkSnapshot s = snaps.get(Chunks.keyOfBlock(x, z));
                if (s == null) {
                    continue;
                }
                for (int y = y0; y <= y1; y++) {
                    Material m = s.getBlockType(x & 15, y, z & 15);
                    if (m.isAir() || m == Material.LIGHT || m == Material.STRUCTURE_VOID) {
                        continue;
                    }
                    byte mask;
                    if (m.isOccluding() || m.name().endsWith("BANNER")) {
                        mask = (byte) 0xFF;
                    } else {
                        mask = eighths(world.getBlockAt(x, y, z).getCollisionShape().getBoundingBoxes(), x, y, z);
                    }
                    solid[((x - x0) * sy + (y - y0)) * sz + (z - z0)] = mask;
                }
            }
        }
        int fx = x0;
        int fy = y0;
        int fz = z0;
        return (x, y, z) -> {
            double ix = Math.floor(x);
            double iy = Math.floor(y);
            double iz = Math.floor(z);
            int bx = (int) ix - fx;
            int by = (int) iy - fy;
            int bz = (int) iz - fz;
            if (bx < 0 || by < 0 || bz < 0 || bx >= sx || by >= sy || bz >= sz) {
                return false;
            }
            byte mask = solid[(bx * sy + by) * sz + bz];
            if (mask == 0) {
                return false;
            }
            int bit = (x - ix >= 0.5 ? 1 : 0) | (y - iy >= 0.5 ? 2 : 0) | (z - iz >= 0.5 ? 4 : 0);
            return (mask & (1 << bit)) != 0;
        };
    }

    /** Which eighths of a block its collision boxes cover (an eighth counts when a box covers its centre). */
    static byte eighths(Collection<BoundingBox> boxes, int x, int y, int z) {
        int mask = 0;
        for (int bit = 0; bit < 8; bit++) {
            double cx = x + ((bit & 1) == 0 ? 0.25 : 0.75);
            double cy = y + ((bit & 2) == 0 ? 0.25 : 0.75);
            double cz = z + ((bit & 4) == 0 ? 0.25 : 0.75);
            for (BoundingBox box : boxes) {
                if (box.contains(cx, cy, cz)) {
                    mask |= 1 << bit;
                    break;
                }
            }
        }
        return (byte) mask;
    }

    private void npc(String who, String action) {
        if (cast == null) {
            return;
        }
        List<String> ids = new ArrayList<>();
        if ("auctioneer".equals(who) || "all".equals(who)) {
            ids.add("auctioneer");
        }
        if ("photographers".equals(who) || "all".equals(who)) {
            for (int i = 1; i <= arena.photographers().size(); i++) {
                ids.add("photographer-" + i);
            }
        }
        if (photographer(arena, who) != null) {
            // one photographer by name ("photographer-2"), for a shot about him
            ids.add(who);
        }
        Location display = arena.display() == null ? null : arena.display().in(world).add(0, 1, 0);
        Location audienceSpot = audienceCentre();
        for (String id : ids) {
            switch (action) {
                case "LOOK_DISPLAY" -> {
                    if (display != null) {
                        cast.look(id, display);
                    }
                }
                case "LOOK_AUDIENCE" -> {
                    if (audienceSpot != null) {
                        cast.look(id, audienceSpot);
                    }
                }
                case "BOW" -> {
                    // a deliberate bow: face the room, lower for most of a second, then stand again
                    if (audienceSpot != null) {
                        cast.look(id, audienceSpot);
                    }
                    later(2, () -> cast.crouch(id, true));
                    later(18, () -> cast.crouch(id, false));
                }
                case "PHOTO" -> photo(id, display);
                case "PRESENT" -> {
                    // turn to the stand, gesture towards it once, then back to the room
                    if (display != null) {
                        cast.look(id, display);
                    }
                    later(8, () -> cast.swing(id));
                    later(34, () -> {
                        if (audienceSpot != null) {
                            cast.look(id, audienceSpot);
                        }
                    });
                }
                default -> cast.swing(id);
            }
        }
    }

    /**
     * One photographer takes two pictures of the stand, slowly enough to read on screen: the camera held at the
     * chest (head lowered), raised to the eye, the shutter (the arm moves, a soft flash right in front of the
     * lens, a click), a look at the shot, raised again, the second picture. About two seconds.
     */
    private void photo(String id, Location display) {
        if (display == null) {
            return;
        }
        Location chest = display.clone().add(0, -1.6, 0);
        cast.look(id, chest);
        later(6, () -> cast.look(id, display));
        later(12, () -> shutter(id));
        later(22, () -> cast.look(id, chest));
        later(30, () -> cast.look(id, display));
        later(36, () -> shutter(id));
        later(48, () -> cast.look(id, display));
    }

    /** The moment a picture is taken: the arm moves, a soft flash at the lens, the shutter clicks for the whole room. */
    private void shutter(String id) {
        cast.swing(id);
        Location at = cast.where(id);
        if (at == null || world == null) {
            return;
        }
        double yaw = Math.toRadians(at.getYaw());
        double fx = -Math.sin(yaw);
        double fz = Math.cos(yaw);
        // the camera prop is held up in the right hand, just in front of the face
        Location lens = at.clone().add(fx * 0.55 - fz * 0.18, 1.5, fz * 0.55 + fx * 0.18);
        List<Player> receivers = effectReceivers(lens);
        if (!receivers.isEmpty() && particleBudget(1) == 1) {
            world.spawnParticle(Particle.FLASH, receivers, null, lens.getX(), lens.getY(), lens.getZ(), 1, 0, 0, 0, 0,
                    Color.fromARGB(150, 255, 246, 228), false);
        }
        Sound click = Sound.sound(Key.key("minecraft:ui.button.click"), Sound.Source.MASTER, 0.45f, 1.9f);
        Sound wind = Sound.sound(Key.key("minecraft:block.tripwire.click_on"), Sound.Source.MASTER, 0.3f, 1.5f);
        for (Player p : online()) {
            p.playSound(click, Sound.Emitter.self());
            p.playSound(wind, Sound.Emitter.self());
        }
    }

    private Location audienceCentre() {
        double[] f = anchorsFor(arena).focus("audience");
        return f == null ? null : new Location(world, f[0], f[1], f[2]);
    }

    // ---------------------------------------------------------------- effects

    private List<Player> effectReceivers(Location at) {
        List<Player> receivers = new ArrayList<>();
        if (plugin.performance().lowEffects() || !plugin.performance().effectsAllowed()) {
            return receivers;
        }
        for (Player p : online()) {
            if (!lowEffects.test(p) && p.getLocation().distanceSquared(at) <= 64 * 64) {
                receivers.add(p);
            }
        }
        return receivers;
    }

    private int particleBudget(int wanted) {
        int cap = Math.max(0, plugin.configs().auction().getInt("cinematic.effects.max-particles-per-event", 900));
        int allowed = Math.max(0, Math.min(wanted, cap - particlesThisEvent));
        allowed = plugin.performance().particles(allowed);
        particlesThisEvent += allowed;
        return allowed;
    }

    private void burst(Particle particle, Location at, int count, double spread, double speed, Object data) {
        List<Player> receivers = effectReceivers(at);
        if (receivers.isEmpty()) {
            return;
        }
        int n = particleBudget(count);
        if (n <= 0) {
            return;
        }
        world.spawnParticle(particle, receivers, null, at.getX(), at.getY(), at.getZ(), n, spread, spread, spread, speed, data, false);
    }

    /** A ring of particles around the base of the stand (below the item, never in front of it), drawn over a few moments. */
    private void ring(Particle particle, Object data, double radius, int points, int steps) {
        if (arena.display() == null) {
            return;
        }
        Location centre = arena.display().in(world).add(0, 0.15, 0);
        for (int k = 0; k < steps; k++) {
            int step = k;
            later(1 + step * 12L, () -> {
                List<Player> receivers = effectReceivers(centre);
                if (receivers.isEmpty()) {
                    return;
                }
                int n = particleBudget(points);
                for (int i = 0; i < n; i++) {
                    double a = 2 * Math.PI * i / Math.max(1, n) + step * 0.35;
                    world.spawnParticle(particle, receivers, null, centre.getX() + Math.cos(a) * radius, centre.getY() + step * 0.12,
                            centre.getZ() + Math.sin(a) * radius, 1, 0, 0, 0, 0, data, false);
                }
            });
        }
    }

    /** A named, fixed effect. Unknown names do nothing. */
    public void particles(String preset) {
        if (world == null || arena == null || arena.display() == null || !plugin.configs().auction().getBoolean("cinematic.effects.enabled", true)) {
            return;
        }
        Location stand = arena.display().in(world).add(0, 1.0, 0);
        switch (preset) {
            case "sparkle" -> burst(Particle.END_ROD, stand, 10, 0.7, 0.008, null);
            case "gold" -> burst(Particle.DUST, stand.clone().add(0, -0.4, 0), 18, 0.8, 0, new Particle.DustOptions(Color.fromRGB(0xF2C14E), 0.9f));
            case "purple" -> burst(Particle.DUST, stand.clone().add(0, -0.4, 0), 18, 0.8, 0, new Particle.DustOptions(Color.fromRGB(0x9B4DFF), 0.9f));
            case "ring-gold" -> ring(Particle.DUST, new Particle.DustOptions(Color.fromRGB(0xF2C14E), 0.9f), 1.25, 16, 4);
            case "ring-purple" -> ring(Particle.DUST, new Particle.DustOptions(Color.fromRGB(0x9B4DFF), 0.9f), 1.25, 16, 4);
            case "celebrate" -> {
                burst(Particle.DUST, stand.clone().add(0, 0.6, 0), 26, 1.0, 0, new Particle.DustOptions(Color.fromRGB(0xF2C14E), 1.1f));
                later(8, () -> burst(Particle.END_ROD, stand.clone().add(0, 0.8, 0), 12, 0.9, 0.03, null));
            }
            default -> { }
        }
    }

    /** The reveal of a Mythic or Legendary lot has its own colours; other rarities keep it simple. */
    private void rarityEffect() {
        switch (rarity) {
            case "mythic" -> {
                particles("ring-purple");
                later(30, () -> particles("purple"));
            }
            case "legendary" -> {
                particles("ring-gold");
                later(30, () -> particles("gold"));
            }
            default -> particles("sparkle");
        }
    }

    /**
     * A soft light shaft onto the stand: two text displays with a translucent warm background, turned to
     * every viewer by the client (billboard), opened and closed with the client's own interpolation.
     */
    private void beamOn() {
        if (world == null || arena == null || arena.display() == null || !beam.isEmpty()
                || !plugin.configs().auction().getBoolean("cinematic.effects.beam", true) || !plugin.performance().effectsAllowed()) {
            return;
        }
        double height = Math.max(3, Math.min(40, plugin.configs().auction().getDouble("cinematic.effects.beam-height", 14)));
        Location base = arena.display().in(world).add(0, 0.05, 0);
        float[][] layers = {{1.5f, 0x1c}, {0.7f, 0x28}};
        for (float[] layer : layers) {
            float width = layer[0];
            int alpha = (int) layer[1];
            TextDisplay d = world.spawn(base, TextDisplay.class, t -> {
                t.setPersistent(false);
                t.text(Component.text(" "));
                t.setBillboard(Display.Billboard.VERTICAL);
                t.setBackgroundColor(Color.fromARGB(alpha, 255, 236, 196));
                t.setBrightness(new Display.Brightness(15, 15));
                t.setViewRange(1.0f);
                t.setShadowed(false);
                t.setSeeThrough(false);
                t.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(0.01f, (float) (height / 0.25), 1),
                        new Quaternionf()));
                t.getPersistentDataContainer().set(tag, PersistentDataType.BYTE, (byte) 1);
            });
            beam.add(d);
            float sx = width / 0.15f;
            later(2, () -> {
                if (d.isValid()) {
                    d.setInterpolationDelay(0);
                    d.setInterpolationDuration(30);
                    d.setTransformation(new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(sx, (float) (height / 0.25), 1),
                            new Quaternionf()));
                }
            });
        }
    }

    private void beamOff() {
        List<Entity> old = new ArrayList<>(beam);
        beam.clear();
        for (Entity e : old) {
            if (e instanceof TextDisplay d && d.isValid()) {
                Transformation t = d.getTransformation();
                d.setInterpolationDelay(0);
                d.setInterpolationDuration(24);
                d.setTransformation(new Transformation(t.getTranslation(), t.getLeftRotation(), new Vector3f(0.01f, t.getScale().y(), 1),
                        t.getRightRotation()));
            }
        }
        Bukkit.getScheduler().runTaskLater(plugin, () -> old.forEach(Entity::remove), 26L);
    }

    /**
     * Photographers take pictures: each one turns to the stand, raises the camera (an arm swing) and a
     * single soft flash appears at the lens. Never two flashes at the same moment, at most one flash per
     * {@code flash-interval-seconds}, nothing for players in low-effects mode, nothing while the server
     * is busy.
     */
    public void flash() {
        if (cast == null || arena == null || world == null) {
            return;
        }
        int interval = (int) Math.max(10, Math.round(plugin.configs().auction().getDouble("cinematic.flash-interval-seconds", 1.2) * 20));
        Location display = arena.display() == null ? null : arena.display().in(world).add(0, 1, 0);
        for (int i = 0; i < arena.photographers().size(); i++) {
            String id = "photographer-" + (i + 1);
            if (display != null) {
                cast.look(id, display);
            }
            // turned first, then the camera comes up, then the flash
            later((long) i * interval + 4, () -> cast.swing(id));
            later((long) i * interval + 7, () -> {
                Location at = cast.where(id);
                if (at == null) {
                    return;
                }
                Location lens = at.clone().add(0, 1.5, 0).add(at.getDirection().setY(0).normalize().multiply(0.6));
                List<Player> receivers = effectReceivers(lens);
                if (!receivers.isEmpty() && particleBudget(1) == 1) {
                    world.spawnParticle(Particle.FLASH, receivers, null, lens.getX(), lens.getY(), lens.getZ(), 1, 0, 0, 0, 0,
                            Color.fromARGB(170, 255, 246, 228), false);
                }
                Sound shutter = Sound.sound(Key.key("minecraft:ui.button.click"), Sound.Source.MASTER, 0.35f, 1.8f);
                world.playSound(shutter, lens.getX(), lens.getY(), lens.getZ());
            });
        }
    }

    // ---------------------------------------------------------------- skipping (optional parts only)

    /**
     * An intentional request to skip (double sneak or the command). Only an optional part can be skipped,
     * only when staff allowed it, and only the viewer's own camera: the show itself goes on, and the
     * camera comes back where the optional part ends. Returns true when something was skipped.
     */
    public boolean skip(Player player) {
        Viewer v = viewers.get(player.getUniqueId());
        if (!skipAllowed() || v == null || v.awayUntil >= 0 || timeline == null || !timeline.skippable(tick)) {
            return false;
        }
        int until = timeline.skippableUntil(tick);
        if (until <= tick) {
            return false;
        }
        v.awayUntil = until;
        skips++;
        standIns.show(player, false);
        if (cameras.close(player, v.camera, v.track.seat())) {
            cameraPackets++;
        }
        v.camera = null;
        return true;
    }

    /** One player stops watching (they left, quit or changed world): their own view back, their stand-in removed. */
    public void release(Player player) {
        drop(player.getUniqueId(), player);
        if (audience.contains(player)) {
            List<Player> rest = new ArrayList<>(audience);
            rest.remove(player);
            audience = rest;
        }
    }

    private void drop(UUID id, Player p) {
        pendingStandIns.remove(id);
        Viewer v = viewers.remove(id);
        standIns.remove(id);
        if (v != null && v.camera != null && p != null && p.isOnline() && cameras.close(p, v.camera, null)) {
            cameraPackets++;
        }
    }

    private void revealNow() {
        if (!revealed && timeline != null) {
            revealed = true;
            reveal.run();
            rarityEffect();
        }
    }

    private void finish() {
        if (!revealed) {
            revealed = true;
            reveal.run();
        }
        Runnable end = onEnd;
        stopAll(true);
        end.run();
    }

    /**
     * Ends the introduction for everyone: views back (at the end of the show facing the stage from their
     * seat, exactly where the camera already is), cameras and stand-ins and beam removed, lights back at rest.
     */
    public void stopAll(boolean normal) {
        if (task != null) {
            task.cancel();
            task = null;
        }
        for (BukkitTask t : tasks) {
            t.cancel();
        }
        tasks.clear();
        for (BukkitTask t : fades.values()) {
            t.cancel();
        }
        fades.clear();
        for (Viewer v : new ArrayList<>(viewers.values())) {
            Player p = Bukkit.getPlayer(v.id);
            standIns.remove(v.id);
            if (p != null && p.isOnline() && v.camera != null) {
                Pose look = v.track == null ? null : v.track.seat();
                if (cameras.close(p, v.camera, look)) {
                    cameraPackets++;
                }
            }
        }
        viewers.clear();
        pendingStandIns.clear();
        standIns.removeAll();
        for (Entity e : beam) {
            e.remove();
        }
        beam.clear();
        if (world != null) {
            lights.rest(world);
        }
        timeline = null;
        onEnd = () -> { };
    }

    /** Removes beam displays and stand-ins left over from a crash (in loaded chunks). Cameras never exist on the server. */
    public int sweep() {
        int removed = 0;
        for (World w : Bukkit.getWorlds()) {
            for (Display d : w.getEntitiesByClass(Display.class)) {
                if (d.getPersistentDataContainer().has(tag, PersistentDataType.BYTE) && !beam.contains(d)) {
                    d.remove();
                    removed++;
                }
            }
        }
        return removed + standIns.sweep();
    }

    public Set<UUID> viewerIds() {
        return Set.copyOf(viewers.keySet());
    }

    public long runningMillis() {
        return task == null ? 0 : System.currentTimeMillis() - started;
    }

    public long seatCuts() {
        return seatCuts;
    }

    /** For effects outside the introduction (the winner): the same presets, limits and receivers. */
    public void effect(World world, Arena arena, String preset) {
        if (task != null) {
            particles(preset);
            return;
        }
        this.world = world;
        this.arena = arena;
        this.particlesThisEvent = 0;
        particles(preset);
    }

    /** Players who see effects outside the introduction (same rules as during it). */
    public void audience(Collection<Player> players, Predicate<Player> low) {
        if (task == null) {
            this.audience = new ArrayList<>(players);
            this.lowEffects = low;
        }
    }
}
