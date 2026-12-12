package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.util.Chunks;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.util.BoundingBox;

/**
 * Dynamic seating: the room shows only as many chairs as the auction needs.
 *
 * <p>The audience spots ({@code arena.audience}) are split, in order, into groups ({@code seating.groups}).
 * Each group lists the blocks that make its chairs visible: a "shown" and a "hidden" block state per
 * position (for example a stair and air). Before a player is given a seat, the group of that seat is
 * shown; when the auction is over every group that is not {@code always} is hidden again. Everybody stays
 * in the same world and room and sees everybody else; only chairs change.
 *
 * <p>Safety: a block is only changed when no player's body touches it (players standing on or in it
 * included); otherwise the change waits and is retried once a second. Changes are made without block
 * physics, only for the few blocks of one group, and only when the participation changes. The chunks are
 * loaded asynchronously first. Nothing runs per tick.
 */
public final class Seating {
    /** One block of a group. */
    public record Change(int x, int y, int z, BlockData shown, BlockData hidden) {
    }

    /** A run of consecutive audience spots and the blocks that show their chairs. */
    public record Group(String name, int first, int seats, boolean always, List<Change> blocks) {
        public boolean contains(int seat) {
            return seat >= first && seat < first + seats;
        }
    }

    private record Pos(int x, int y, int z) {
    }

    /** A chair position that holds neither its chair nor its hidden block. */
    public record Mismatch(int group, Change change, BlockData found) {
        public String describe() {
            return change.x() + " " + change.y() + " " + change.z() + " is " + state(found);
        }
    }

    /** The full block state as text ("minecraft:polished_blackstone_stairs[facing=north,...]"), or the block name. */
    public static String state(BlockData data) {
        try {
            return data.getAsString();
        } catch (RuntimeException | AbstractMethodError e) {
            return data.getMaterial().getKey().toString();
        }
    }

    private final boolean enabled;
    private final List<Group> groups;
    private final List<String> problems;
    private final Executor main;
    private final Set<Integer> shown = new HashSet<>();
    private final Map<Pos, BlockData> pending = new LinkedHashMap<>();
    private CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
    private final Map<Pos, Change> index = new HashMap<>();
    private long blocksChanged;
    private long deferred;
    private long foreign;
    private final Logger log = Logger.getLogger("BlackMarket");

    private Seating(boolean enabled, List<Group> groups, List<String> problems, Executor main) {
        this.enabled = enabled;
        this.groups = groups;
        this.problems = problems;
        this.main = main;
        for (Group g : groups) {
            for (Change c : g.blocks()) {
                index.put(new Pos(c.x(), c.y(), c.z()), c);
            }
        }
    }

    public static Seating none() {
        return new Seating(false, List.of(), List.of(), Runnable::run);
    }

    /** Reads {@code seating} from auction.yml. Block states are parsed with the server's block data parser. */
    public static Seating from(ConfigurationSection c, Executor main) {
        return from(c, main, Bukkit::createBlockData);
    }

    static Seating from(ConfigurationSection c, Executor main, Function<String, BlockData> parser) {
        if (c == null) {
            return none();
        }
        List<String> problems = new ArrayList<>();
        List<Group> groups = new ArrayList<>();
        int first = 0;
        List<Map<?, ?>> raw = c.getMapList("groups");
        for (int i = 0; i < raw.size(); i++) {
            Map<?, ?> g = raw.get(i);
            String name = String.valueOf(g.get("name") == null ? "group " + (i + 1) : g.get("name"));
            int seats;
            try {
                seats = Integer.parseInt(String.valueOf(g.get("seats")));
            } catch (NumberFormatException e) {
                problems.add("seating group '" + name + "': 'seats' is not a number");
                continue;
            }
            if (seats < 0 || seats > 512) {
                problems.add("seating group '" + name + "': 'seats' must be 0..512");
                continue;
            }
            boolean always = Boolean.parseBoolean(String.valueOf(g.get("always")));
            List<Change> blocks = new ArrayList<>();
            Object list = g.get("blocks");
            if (list instanceof List<?> lines) {
                for (Object line : lines) {
                    Change ch = parse(String.valueOf(line), parser, problems, name);
                    if (ch != null) {
                        blocks.add(ch);
                    }
                }
            }
            if (blocks.size() > 4096) {
                problems.add("seating group '" + name + "': more than 4096 blocks");
                continue;
            }
            groups.add(new Group(name, first, seats, always, List.copyOf(blocks)));
            first += seats;
        }
        return new Seating(c.getBoolean("enabled", false), List.copyOf(groups), List.copyOf(problems), main);
    }

    /** {@code "x y z <shown state> | <hidden state>"} */
    static Change parse(String line, Function<String, BlockData> parser, List<String> problems, String group) {
        int bar = line.indexOf('|');
        String[] head = (bar < 0 ? line : line.substring(0, bar)).trim().split("\\s+", 4);
        if (bar < 0 || head.length < 4) {
            problems.add("seating group '" + group + "': '" + line + "' should be 'x y z shown-block | hidden-block'");
            return null;
        }
        try {
            int x = Integer.parseInt(head[0]);
            int y = Integer.parseInt(head[1]);
            int z = Integer.parseInt(head[2]);
            BlockData shown = parser.apply(head[3].trim());
            BlockData hidden = parser.apply(line.substring(bar + 1).trim());
            return new Change(x, y, z, shown, hidden);
        } catch (IllegalArgumentException e) {
            problems.add("seating group '" + group + "': '" + line + "' is not valid (" + e.getMessage() + ")");
            return null;
        }
    }

    // ---------------------------------------------------------------- queries

    public boolean enabled() {
        return enabled && !groups.isEmpty();
    }

    public List<Group> groups() {
        return groups;
    }

    public List<String> problems() {
        return problems;
    }

    public int seatCount() {
        return groups.isEmpty() ? 0 : groups.get(groups.size() - 1).first() + groups.get(groups.size() - 1).seats();
    }

    public int groupIndex(int seat) {
        for (int i = 0; i < groups.size(); i++) {
            if (groups.get(i).contains(seat)) {
                return i;
            }
        }
        return -1;
    }

    public Set<Integer> shownGroups() {
        return Set.copyOf(shown);
    }

    public int pending() {
        return pending.size();
    }

    public String diagnostics() {
        if (!enabled()) {
            return "Seating: off" + (problems.isEmpty() ? "" : " (" + problems.size() + " problems)");
        }
        return "Seating: " + groups.size() + " groups, " + seatCount() + " seats, shown " + shown.size() + ", waiting changes " + pending.size()
                + ", blocks changed " + blocksChanged + " (" + deferred + " deferred because someone stood there, " + foreign
                + " left alone because they hold another block)";
    }

    // ---------------------------------------------------------------- changes

    /** Shows the chairs of the group that holds {@code seat}. Completes once they are in place (or queued). */
    public CompletableFuture<Void> showFor(World world, int seat) {
        int g = groupIndex(seat);
        if (!enabled() || world == null || g < 0 || shown.contains(g)) {
            return CompletableFuture.completedFuture(null);
        }
        shown.add(g);
        return enqueue(world, List.of(g), true);
    }

    /**
     * Back to the resting state: the {@code always} groups shown, every other group hidden. Used when an
     * auction opens (repairs whatever a crash left behind) and when it is over.
     */
    public CompletableFuture<Void> reset(World world) {
        if (!enabled() || world == null) {
            return CompletableFuture.completedFuture(null);
        }
        List<Integer> show = new ArrayList<>();
        List<Integer> hide = new ArrayList<>();
        for (int i = 0; i < groups.size(); i++) {
            (groups.get(i).always() ? show : hide).add(i);
        }
        shown.clear();
        shown.addAll(show);
        CompletableFuture<Void> a = enqueue(world, hide, false);
        return enqueue(world, show, true).thenCombine(a, (x, y) -> null);
    }

    /** Retries changes that waited because someone stood where the block changes. Once a second. */
    public void tick(World world) {
        if (pending.isEmpty() || world == null) {
            return;
        }
        var it = pending.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            Pos p = e.getKey();
            if (!world.isChunkLoaded(p.x() >> 4, p.z() >> 4)) {
                continue;
            }
            if (!occupied(world, p.x(), p.y(), p.z())) {
                Block b = world.getBlockAt(p.x(), p.y(), p.z());
                if (ours(b, p)) {
                    apply(b, e.getValue());
                } else {
                    foreign++;
                }
                it.remove();
            }
        }
    }

    private CompletableFuture<Void> enqueue(World world, List<Integer> which, boolean show) {
        CompletableFuture<Void> done = new CompletableFuture<>();
        chain = chain.handle((v, e) -> null).thenCompose(v -> run(world, which, show)).whenComplete((v, e) -> done.complete(null));
        return done;
    }

    private CompletableFuture<Void> run(World world, List<Integer> which, boolean show) {
        List<Change> changes = new ArrayList<>();
        for (int g : which) {
            changes.addAll(groups.get(g).blocks());
        }
        Set<Long> chunks = new HashSet<>();
        List<CompletableFuture<?>> loads = new ArrayList<>();
        for (Change c : changes) {
            int cx = c.x() >> 4;
            int cz = c.z() >> 4;
            if (chunks.add(Chunks.key(cx, cz)) && !world.isChunkLoaded(cx, cz)) {
                loads.add(Chunks.load(world, cx, cz));
            }
        }
        CompletableFuture<Void> out = new CompletableFuture<>();
        CompletableFuture.allOf(loads.toArray(new CompletableFuture[0])).whenComplete((v, e) -> main.execute(() -> {
            int skipped = 0;
            String example = null;
            try {
                for (Change c : changes) {
                    BlockData target = show ? c.shown() : c.hidden();
                    Pos p = new Pos(c.x(), c.y(), c.z());
                    if (!world.isChunkLoaded(c.x() >> 4, c.z() >> 4)) {
                        pending.put(p, target);
                        continue;
                    }
                    Block b = world.getBlockAt(c.x(), c.y(), c.z());
                    // never overwrite a block this plugin did not put there (a changed room, or the wrong world)
                    if (!ours(b, p)) {
                        pending.remove(p);
                        skipped++;
                        foreign++;
                        if (example == null) {
                            example = c.x() + " " + c.y() + " " + c.z() + " (" + state(b.getBlockData()) + ")";
                        }
                        continue;
                    }
                    if (occupied(world, c.x(), c.y(), c.z())) {
                        if (!b.getBlockData().matches(target)) {
                            pending.put(p, target);
                            deferred++;
                        } else {
                            pending.remove(p);
                        }
                        continue;
                    }
                    pending.remove(p);
                    apply(b, target);
                }
            } finally {
                if (skipped > 0) {
                    log.warning("[BlackMarket] Seating in '" + world.getName() + "': " + skipped + " chair position(s) hold a block that is"
                            + " neither the chair nor its hidden block and were left alone (for example " + example + "). /blackmarket setup"
                            + " validate lists them; /blackmarket setup repair puts them right.");
                }
                out.complete(null);
            }
        }));
        return out;
    }

    /** True when the block at a chair position is the chair or its hidden block (so it may be changed). */
    private boolean ours(Block b, Pos p) {
        Change c = index.get(p);
        if (c == null) {
            return false;
        }
        BlockData now = b.getBlockData();
        return now.matches(c.shown()) || now.matches(c.hidden());
    }

    public long foreign() {
        return foreign;
    }

    private void apply(Block b, BlockData target) {
        if (!b.getBlockData().matches(target)) {
            b.setBlockData(target, false);
            blocksChanged++;
        }
    }

    /** True when a player's body touches the block (standing in it, on it or right against it). */
    static boolean occupied(World world, int x, int y, int z) {
        BoundingBox block = new BoundingBox(x - 0.05, y - 0.05, z - 0.05, x + 1.05, y + 1.15, z + 1.05);
        for (Player p : world.getPlayers()) {
            if (p.getGameMode() == GameMode.SPECTATOR) {
                continue;
            }
            if (p.getBoundingBox().overlaps(block)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- validation

    /**
     * Problems with the seating in the world: groups that need more spots than the audience has, chairs
     * that would appear where somebody stands, and blocks that are neither the shown nor the hidden state
     * (the room was changed). Only checks blocks whose chunks are loaded.
     */
    public List<String> validate(World world, List<Arena.Point> audience) {
        return validate(world, audience, false);
    }

    /**
     * As {@link #validate(World, List)}; with {@code sitting} the audience spots ARE the chairs: every spot
     * must be one of its group's chair blocks (so the chair is there before anybody sits on it).
     */
    public List<String> validate(World world, List<Arena.Point> audience, boolean sitting) {
        List<String> out = new ArrayList<>(problems);
        if (!enabled()) {
            return out;
        }
        if (seatCount() > audience.size()) {
            out.add("seating: the groups need " + seatCount() + " audience spots but only " + audience.size() + " are set");
        }
        Set<Pos> standing = new HashSet<>();
        if (sitting) {
            for (Group g : groups) {
                Set<Pos> chairs = new HashSet<>();
                for (Change c : g.blocks()) {
                    chairs.add(new Pos(c.x(), c.y(), c.z()));
                }
                for (int i = g.first(); i < g.first() + g.seats() && i < audience.size(); i++) {
                    Arena.Point a = audience.get(i);
                    Pos at = new Pos((int) Math.floor(a.x()), (int) Math.floor(a.y()), (int) Math.floor(a.z()));
                    if (!chairs.contains(at)) {
                        out.add("seating group '" + g.name() + "': seat " + (i + 1) + " at " + at.x() + " " + at.y() + " " + at.z()
                                + " is not one of the group's chairs");
                    }
                }
            }
        }
        for (Arena.Point a : audience) {
            if (sitting) {
                break;
            }
            int x = (int) Math.floor(a.x());
            int y = (int) Math.floor(a.y());
            int z = (int) Math.floor(a.z());
            standing.add(new Pos(x, y, z));
            standing.add(new Pos(x, y + 1, z));
        }
        for (Group g : groups) {
            for (Change c : g.blocks()) {
                if (standing.contains(new Pos(c.x(), c.y(), c.z()))) {
                    out.add("seating group '" + g.name() + "': the block at " + c.x() + " " + c.y() + " " + c.z()
                            + " is where somebody stands (an audience spot)");
                }
            }
        }
        List<Mismatch> wrong = mismatches(world);
        if (!wrong.isEmpty()) {
            List<String> where = new ArrayList<>();
            for (Mismatch m : wrong.subList(0, Math.min(12, wrong.size()))) {
                where.add(m.describe() + " (" + groups.get(m.group()).name() + ")");
            }
            out.add("seating: " + wrong.size() + " chair positions hold neither the chair nor the hidden block, so the world differs from"
                    + " the arena file there: " + String.join("; ", where) + (wrong.size() > 12 ? "; ..." : "")
                    + ". /blackmarket setup repair shows them and puts the expected blocks back (with a backup and undo).");
        }
        return out;
    }

    /**
     * Every chair position in a loaded chunk that holds neither the chair nor the hidden block, in group
     * order. Reads only; nothing is changed.
     */
    public List<Mismatch> mismatches(World world) {
        List<Mismatch> out = new ArrayList<>();
        if (!enabled() || world == null) {
            return out;
        }
        for (int gi = 0; gi < groups.size(); gi++) {
            for (Change c : groups.get(gi).blocks()) {
                if (!world.isChunkLoaded(c.x() >> 4, c.z() >> 4)) {
                    continue;
                }
                BlockData now = world.getBlockAt(c.x(), c.y(), c.z()).getBlockData();
                if (!now.matches(c.shown()) && !now.matches(c.hidden())) {
                    out.add(new Mismatch(gi, c, now));
                }
            }
        }
        return out;
    }

    /** The state a chair position should have right now: the chair when its group is out (or always out), else hidden. */
    public BlockData expected(Mismatch m) {
        boolean out = shown.contains(m.group()) || groups.get(m.group()).always();
        return out ? m.change().shown() : m.change().hidden();
    }

    /** Every chunk that holds a seating block (to load them before {@link #validate}). */
    public Set<Long> chunks() {
        Set<Long> out = new HashSet<>();
        for (Group g : groups) {
            for (Change c : g.blocks()) {
                out.add(Chunks.keyOfBlock(c.x(), c.z()));
            }
        }
        return out;
    }
}
