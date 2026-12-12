package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.cinematic.CameraPlan;
import com.cuffcl.blackmarket.cinematic.CinematicDirector;
import com.cuffcl.blackmarket.cinematic.Pose;
import com.cuffcl.blackmarket.cinematic.Timeline;
import com.cuffcl.blackmarket.util.Chunks;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Bukkit;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * Staff checks of the configured auction room: can people stand and sit at their positions, is the
 * introduction's camera path clear, and a particle preview of every position. They only read the arena
 * as it was when the check started; nothing here touches a running auction.
 */
final class ArenaChecks {
    private final BlackMarketPlugin plugin;
    private final Arena arena;
    private final Seating seating;
    private final boolean sitting;
    private final double seatHeight;
    private final Timeline timeline;

    ArenaChecks(BlackMarketPlugin plugin, Arena arena, Seating seating, boolean sitting, double seatHeight, Timeline timeline) {
        this.plugin = plugin;
        this.arena = arena;
        this.seating = seating;
        this.sitting = sitting;
        this.seatHeight = seatHeight;
        this.timeline = timeline;
    }

    /** Shows every arena position to one staff member for ten seconds (particles only they see). */
    void preview(Player staff) {
        World world = Bukkit.getWorld(arena.world());
        if (world == null || !staff.getWorld().equals(world)) {
            staff.sendMessage(plugin.messages().format("<prefix><red>Stand in the auction world first."));
            return;
        }
        List<Arena.Point> points = arena.allPoints();
        points.addAll(arena.cameras());
        int[] runs = {0};
        Bukkit.getScheduler().runTaskTimer(plugin, task -> {
            if (!staff.isOnline() || runs[0]++ >= 10) {
                task.cancel();
                return;
            }
            for (Arena.Point p : points) {
                staff.spawnParticle(Particle.HAPPY_VILLAGER, p.x(), p.y() + 1, p.z(), 6, 0.2, 0.5, 0.2, 0);
            }
            if (arena.display() != null) {
                Arena.Point d = arena.display();
                staff.spawnParticle(Particle.END_ROD, d.x(), d.y() + 1, d.z(), 4, 0.1, 0.3, 0.1, 0);
            }
        }, 0L, 20L);
        staff.sendMessage(plugin.messages().format("<prefix><gray>Showing <white><n></white> positions for 10 seconds (green: positions,"
                + " white: the display stand).", "n", points.size()));
    }

    /**
     * Checks the introduction's camera for this arena: timing (overlapping moves, a reveal while the camera
     * travels), speed of turns and moves, and whether the camera passes through blocks or seated people
     * (a full room is assumed). Also counts the seats without a clear way down (those viewers get a cut).
     */
    CompletableFuture<List<String>> checkCinematic() {
        World world = Bukkit.getWorld(arena.world());
        List<String> out = new ArrayList<>(timeline.timing());
        if (world == null) {
            out.add("the auction world is not loaded, so the camera path was not checked against the room");
            return CompletableFuture.completedFuture(out);
        }
        List<Arena.Point> points = new ArrayList<>(arena.cameras());
        points.addAll(arena.audience());
        if (arena.display() != null) {
            points.add(arena.display());
        }
        Set<Long> wanted = chunksOf(points);
        CompletableFuture<List<String>> result = new CompletableFuture<>();
        Chunks.hold(plugin, world, wanted).whenComplete((v, e) -> plugin.main().execute(() -> {
            try {
                cameraNotes(world, out);
            } catch (RuntimeException failure) {
                out.add("the camera could not be checked completely: " + failure);
            } finally {
                Chunks.release(plugin, world, wanted);
                result.complete(out);
            }
        }));
        return result;
    }

    private void cameraNotes(World world, List<String> out) {
        CameraPlan plan = CameraPlan.of(timeline, CinematicDirector.anchorsFor(arena), out);
        if (plan.isEmpty()) {
            out.add("the timeline has no camera steps (the introduction is watched from the seats)");
            return;
        }
        CameraPlan.Blocked grid = CinematicDirector.solidGrid(world, arena);
        List<double[]> eyes = new ArrayList<>();
        for (Arena.Point p : arena.audience()) {
            // a seated player's eyes: mount height, minus the rider offset (0.6), plus eye height (1.62)
            eyes.add(new double[] {p.x(), p.y() + seatHeight + 1.02, p.z()});
        }
        double turn = plugin.configs().auction().getDouble("cinematic.camera.max-turn-per-second", 75);
        double speed = plugin.configs().auction().getDouble("cinematic.camera.max-blocks-per-second", 10);
        int cuts = 0;
        CameraPlan.Track sample = null;
        for (double[] eye : eyes) {
            Pose seat = plan.seatPose(eye[0], eye[1], eye[2], 180, 0);
            List<double[]> others = new ArrayList<>(eyes);
            others.remove(eye);
            CameraPlan.Blocked around = CinematicDirector.withHeads(grid, others);
            double[] via = plan.seatVia(seat, around);
            if (via == null && plan.endsAtSeat()) {
                cuts++;
            }
            if (sample == null) {
                sample = plan.track(seat, via);
                out.addAll(plan.check(sample, timeline.length(), turn, speed, around));
            }
        }
        if (cuts > 0) {
            out.add(cuts + " of " + eyes.size() + " seats have no clear way down for the camera; those viewers get a cut back to their seat");
        }
        if (sample == null) {
            out.addAll(plan.check(plan.track(null, null), timeline.length(), turn, speed, grid));
        }
    }

    /**
     * Checks that people can stand at the audience spots and the entrance (feet and head free, solid
     * ground), reading at most one chunk per position, without generating anything.
     */
    CompletableFuture<List<String>> validateBlocks() {
        World world = Bukkit.getWorld(arena.world());
        List<String> problems = new ArrayList<>(arena.validate(world != null));
        if (world == null) {
            return CompletableFuture.completedFuture(problems);
        }
        List<Arena.Point> spots = new ArrayList<>(arena.audience());
        if (arena.entrance() != null) {
            spots.add(arena.entrance());
        }
        Set<Long> wanted = chunksOf(spots);
        CompletableFuture<List<String>> out = new CompletableFuture<>();
        // held with a ticket until the check is done: in an empty world a chunk would unload before it runs
        Chunks.hold(plugin, world, wanted).whenComplete((v, e) -> plugin.main().execute(() -> {
            try {
                standingProblems(world, spots, problems);
                problems.addAll(seating.validate(world, arena.audience(), sitting));
            } catch (RuntimeException failure) {
                problems.add("The arena could not be checked completely: " + failure);
            } finally {
                Chunks.release(plugin, world, wanted);
                out.complete(problems);
            }
        }));
        return out;
    }

    private void standingProblems(World world, List<Arena.Point> spots, List<String> problems) {
        for (Arena.Point p : spots) {
            int x = (int) Math.floor(p.x());
            int y = (int) Math.floor(p.y());
            int z = (int) Math.floor(p.z());
            if (!world.isChunkLoaded(x >> 4, z >> 4)) {
                problems.add("Position " + p.serialize() + " is in a chunk that does not exist yet (build the room first)");
                continue;
            }
            if (sitting && arena.audience().contains(p)) {
                // a chair: the seat itself is the block (or its hidden state), the head needs room above it
                if (!world.getBlockAt(x, y + 1, z).isPassable()) {
                    problems.add("Nobody can sit at " + p.serialize() + " (no room above the chair)");
                }
                continue;
            }
            boolean feet = world.getBlockAt(x, y, z).isPassable();
            boolean head = world.getBlockAt(x, y + 1, z).isPassable();
            boolean ground = world.getBlockAt(x, y - 1, z).getType().isSolid();
            if (!feet || !head || !ground) {
                problems.add("Nobody can stand at " + p.serialize() + (!ground ? " (no solid ground)" : " (blocked)"));
            }
        }
    }

    /** The chunks of these positions plus every chunk with a seating block. */
    private Set<Long> chunksOf(List<Arena.Point> points) {
        Set<Long> keys = new HashSet<>(seating.chunks());
        for (Arena.Point p : points) {
            keys.add(Chunks.keyOfBlock(p.x(), p.z()));
        }
        return keys;
    }
}
