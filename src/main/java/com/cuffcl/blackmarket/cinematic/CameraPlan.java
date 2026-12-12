package com.cuffcl.blackmarket.cinematic;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Where the camera is at every moment of the introduction: the CAMERA steps of a {@link Timeline} turned
 * into moves between resolved poses, evaluated per tick (or between ticks). Pure maths, no Bukkit.
 *
 * <p>A move with {@code move: 0} is a cut. Any other move eases (smoothly by default) from wherever the
 * camera is when it starts to its target: position along a straight line, a curve through {@code via}, or
 * an arc around the subject ({@code orbit}); rotation along the shortest turn, or keeping the subject
 * ({@code look}) in frame. If a move starts while the previous one is still under way it continues from
 * the camera's current pose, so nothing ever jumps; {@link Timeline#timing()} reports such overlaps.
 *
 * <p>{@code camera: seat} is each viewer's own seat (eye height, looking at the stage): a {@link Track} is
 * made per viewer with their seat, so the last move brings every viewer back into their own chair. The
 * way down into the seat comes from above (an automatic {@code via} point over the chair) so the camera
 * never sweeps through the people in the rows.
 */
public final class CameraPlan {
    public static final String SEAT = "seat";

    /** Positions the timeline refers to. */
    public interface Anchors {
        /** "1".."n", "display", "auctioneer": a camera pose, or null when unknown. */
        Pose camera(String name);

        /** A point to look at: "display", "auctioneer", "stage", "audience", a camera number, or "x y z"; null when unknown. */
        double[] focus(String name);
    }

    /** True when a camera at this point would be inside something (a block, a person's head). */
    @FunctionalInterface
    public interface Blocked {
        boolean at(double x, double y, double z);
    }

    /** One move. {@code target} is null for a move to the viewer's seat. */
    public record Move(int index, int start, int duration, String label, Pose target, double[] via, double[] look, Ease ease, double orbit,
                       boolean seat, boolean arc) {
        public int end() {
            return start + duration;
        }

        public boolean cut() {
            return duration <= 0;
        }
    }

    private final List<Move> moves;
    private final double[] stage;

    private CameraPlan(List<Move> moves, double[] stage) {
        this.moves = List.copyOf(moves);
        this.stage = stage;
    }

    public static CameraPlan empty() {
        return new CameraPlan(List.of(), null);
    }

    public List<Move> moves() {
        return moves;
    }

    public boolean isEmpty() {
        return moves.isEmpty();
    }

    /** True when the last move brings viewers back to their seats. */
    public boolean endsAtSeat() {
        return !moves.isEmpty() && moves.get(moves.size() - 1).seat();
    }

    /** The point viewers look at when they are back in their seats (the stand), or null. */
    public double[] stage() {
        return stage == null ? null : stage.clone();
    }

    /** Builds the plan. Unknown camera names are reported and left out. */
    public static CameraPlan of(Timeline timeline, Anchors anchors, List<String> problems) {
        List<Move> out = new ArrayList<>();
        double[] stage = anchors.focus("display");
        if (stage == null) {
            stage = anchors.focus("auctioneer");
        }
        for (Timeline.Step s : timeline.cameraSteps()) {
            Timeline.Shot shot = s.shot() == null ? Timeline.Shot.PLAIN : s.shot();
            String name = s.camera().trim().toLowerCase(Locale.ROOT);
            double[] look = shot.look().isEmpty() ? null : anchors.focus(shot.look());
            if (!shot.look().isEmpty() && look == null) {
                problems.add("cinematic.timeline: the camera step at tick " + s.at() + " looks at '" + shot.look() + "', which is not a known point");
            }
            double[] via = null;
            boolean arc = shot.via().equalsIgnoreCase("arc");
            if (!shot.via().isEmpty() && !shot.via().equalsIgnoreCase("auto") && !arc) {
                Pose v = anchors.camera(shot.via());
                double[] f = v == null ? anchors.focus(shot.via()) : new double[] {v.x(), v.y(), v.z()};
                if (f == null) {
                    problems.add("cinematic.timeline: the camera step at tick " + s.at() + " goes via '" + shot.via() + "', which is not a known point");
                } else {
                    via = f;
                }
            }
            if (name.equals(SEAT)) {
                out.add(new Move(out.size(), s.at(), s.move(), SEAT, null, via, look, shot.ease(), 0, true, false));
                continue;
            }
            Pose base = anchors.camera(name);
            if (base == null) {
                problems.add("cinematic.timeline: the camera step at tick " + s.at() + " uses camera '" + s.camera() + "', which is not set");
                continue;
            }
            Pose target = base.withRotation(base.yaw() + shot.turn(), base.pitch() + shot.tilt())
                    .offset(shot.forward(), shot.up(), shot.right());
            double orbit = Math.max(-170, Math.min(170, shot.orbit()));
            if (orbit != 0) {
                double[] centre = look != null ? look : stage;
                if (centre == null) {
                    problems.add("cinematic.timeline: the camera step at tick " + s.at() + " orbits, but there is nothing to orbit around");
                    orbit = 0;
                } else {
                    double[] p = rotateAround(target.x(), target.z(), centre[0], centre[2], orbit);
                    target = Pose.looking(p[0], target.y(), p[1], centre[0], centre[1], centre[2]);
                    if (look == null) {
                        look = centre;
                    }
                }
            }
            if (look != null) {
                target = target.lookingAt(look[0], look[1], look[2]);
            }
            if (arc && look == null) {
                problems.add("cinematic.timeline: the camera step at tick " + s.at() + " moves in an arc but has no 'look' point to circle");
                arc = false;
            }
            out.add(new Move(out.size(), s.at(), s.move(), name, target, via, look, shot.ease(), orbit, false, arc || orbit != 0));
        }
        return new CameraPlan(out, stage);
    }

    /** Rotates a horizontal point around a centre; positive degrees move a camera that looks at the centre to its right. */
    static double[] rotateAround(double x, double z, double cx, double cz, double degrees) {
        double a = Math.atan2(z - cz, x - cx) - Math.toRadians(degrees);
        double r = Math.hypot(x - cx, z - cz);
        return new double[] {cx + Math.cos(a) * r, cz + Math.sin(a) * r};
    }

    /** The pose of a viewer back in their seat: at their eyes, looking at the stage. */
    public Pose seatPose(double eyeX, double eyeY, double eyeZ, double yaw, double pitch) {
        if (stage != null) {
            return Pose.looking(eyeX, eyeY, eyeZ, stage[0], stage[1], stage[2]);
        }
        return Pose.of(eyeX, eyeY, eyeZ, yaw, pitch);
    }

    /** A track for one viewer. {@code seat} may be null (no seat: seat moves keep the camera where it is). */
    public Track track(Pose seat, double[] seatVia) {
        return new Track(seat, seatVia);
    }

    /**
     * Picks the point above a seat that the way down passes through: the highest of a few heights whose
     * path does not touch anything. Null when every candidate path is blocked (the viewer then gets a cut).
     */
    public double[] seatVia(Pose seat, Blocked blocked) {
        Move m = lastSeatMove();
        if (m == null || seat == null) {
            return null;
        }
        if (m.via() != null) {
            return m.via();
        }
        for (double h : new double[] {4.5, 3.5, 2.5, 1.8}) {
            double[] via = {seat.x(), seat.y() + h, seat.z()};
            Track t = track(seat, via);
            if (t.clear(m, blocked, seat) == null) {
                return via;
            }
        }
        return null;
    }

    private Move lastSeatMove() {
        for (int i = moves.size() - 1; i >= 0; i--) {
            if (moves.get(i).seat()) {
                return moves.get(i);
            }
        }
        return null;
    }

    /**
     * Problems of the camera path for one sample viewer: turns or moves faster than the limits, and
     * places where the camera would pass through a block or a person. {@code end} is the END tick.
     */
    public List<String> check(Track track, int end, double maxTurnPerSecond, double maxBlocksPerSecond, Blocked blocked) {
        List<String> out = new ArrayList<>();
        for (Move m : moves) {
            if (m.cut()) {
                if (blocked != null) {
                    Pose p = track.at(m.start());
                    if (blocked.at(p.x(), p.y(), p.z())) {
                        out.add("camera " + m.label() + " (tick " + m.start() + ") is inside a block at " + p);
                    }
                }
                continue;
            }
            double turn = 0;
            double speed = 0;
            Pose prev = track.at(m.start());
            int until = nextStart(m) == Integer.MAX_VALUE ? m.end() : Math.min(m.end(), nextStart(m) - 1);
            for (int t = m.start() + 1; t <= until; t++) {
                Pose p = track.at(t);
                turn = Math.max(turn, prev.angleTo(p) * 20);
                speed = Math.max(speed, prev.distance(p) * 20);
                prev = p;
            }
            if (turn > maxTurnPerSecond) {
                out.add(String.format(Locale.ROOT, "the move to %s (ticks %d-%d) turns up to %.0f degrees a second (more than %.0f): give it more time",
                        m.label(), m.start(), m.end(), turn, maxTurnPerSecond));
            }
            if (speed > maxBlocksPerSecond) {
                out.add(String.format(Locale.ROOT, "the move to %s (ticks %d-%d) travels up to %.1f blocks a second (more than %.0f): give it more time",
                        m.label(), m.start(), m.end(), speed, maxBlocksPerSecond));
            }
            if (blocked != null) {
                String clip = track.clear(m, blocked, m.seat() ? track.seat : null);
                if (clip != null) {
                    out.add("the move to " + m.label() + " (ticks " + m.start() + "-" + m.end() + ") " + clip);
                }
            }
        }
        if (!moves.isEmpty()) {
            Move last = moves.get(moves.size() - 1);
            if (last.end() > end) {
                out.add("the last camera move ends at tick " + last.end() + ", after the END at tick " + end);
            }
        }
        if (blocked != null) {
            out.addAll(composition(track, blocked));
        }
        return out;
    }

    /**
     * What each shot actually shows, at its first and last frame (seat moves excepted): how much of the point it
     * keeps in frame the camera can see (a small cluster around it, so one lucky ray does not count), and how much
     * of the picture is blocks closer than {@link #NEAR} (a pillar or a wall in the face).
     */
    public List<String> composition(Track track, Blocked blocked) {
        List<String> out = new ArrayList<>();
        for (Move m : moves) {
            if (m.seat() || m.look() == null && m.cut() && nextStart(m) == m.start()) {
                continue;
            }
            int last = nextStart(m) == Integer.MAX_VALUE ? m.end() : Math.min(m.end(), nextStart(m) - 1);
            for (int t : new int[] {m.start(), last}) {
                Pose p = track.at(t);
                double near = nearShare(p, blocked);
                if (near > 0.3) {
                    out.add(String.format(Locale.ROOT, "the shot %s at tick %d has blocks within %.0f blocks over %.0f%% of the picture (a pillar or a wall in the face)",
                            m.label(), t, NEAR, near * 100));
                }
                if (m.look() != null) {
                    double seen = subjectShare(p, m.look(), blocked);
                    if (seen < 0.6) {
                        out.add(String.format(Locale.ROOT, "the shot %s at tick %d sees only %.0f%% of what it looks at (something is in the way)",
                                m.label(), t, seen * 100));
                    }
                }
            }
        }
        return out;
    }

    /** Blocks closer than this count as filling the picture. */
    static final double NEAR = 2.5;

    /** Share of a 16 x 9 grid of view rays (field of view 70, 16:9) that hit a block within {@link #NEAR}. */
    static double nearShare(Pose p, Blocked blocked) {
        double[] f = p.direction();
        double ry = Math.toRadians(p.yaw());
        double[] r = {-Math.cos(ry), 0, -Math.sin(ry)};
        double[] u = {r[1] * f[2] - r[2] * f[1], r[2] * f[0] - r[0] * f[2], r[0] * f[1] - r[1] * f[0]};
        if (u[1] < 0) {
            u = new double[] {-u[0], -u[1], -u[2]};
        }
        double th = Math.tan(Math.toRadians(35));
        int hit = 0;
        int n = 0;
        for (int j = 0; j < 9; j++) {
            for (int i = 0; i < 16; i++) {
                double a = (2 * (i + 0.5) / 16 - 1) * th * 16 / 9;
                double b = (1 - 2 * (j + 0.5) / 9) * th;
                double dx = f[0] + a * r[0] + b * u[0];
                double dy = f[1] + a * r[1] + b * u[1];
                double dz = f[2] + a * r[2] + b * u[2];
                double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (march(p.x(), p.y(), p.z(), dx / l, dy / l, dz / l, NEAR, blocked)) {
                    hit++;
                }
                n++;
            }
        }
        return hit / (double) n;
    }

    /** Share of points around a subject (head height cluster) the camera has a clear line to. */
    static double subjectShare(Pose p, double[] at, Blocked blocked) {
        int seen = 0;
        int n = 0;
        for (double ox : new double[] {-0.25, 0, 0.25}) {
            for (double oy : new double[] {-0.3, 0, 0.3}) {
                double tx = at[0] + ox;
                double ty = at[1] + oy;
                double tz = at[2] + ox * 0.5;
                double dx = tx - p.x();
                double dy = ty - p.y();
                double dz = tz - p.z();
                double l = Math.sqrt(dx * dx + dy * dy + dz * dz);
                if (!march(p.x(), p.y(), p.z(), dx / l, dy / l, dz / l, l - 0.4, blocked)) {
                    seen++;
                }
                n++;
            }
        }
        return seen / (double) n;
    }

    private static boolean march(double x, double y, double z, double dx, double dy, double dz, double limit, Blocked blocked) {
        for (double t = 0.1; t < limit; t += 0.1) {
            if (blocked.at(x + dx * t, y + dy * t, z + dz * t)) {
                return true;
            }
        }
        return false;
    }

    /**
     * When the camera stands still at a shot that is under way at {@code tick}: the end of the move it is in, or
     * {@code tick} when it is not moving. The reveal waits for this.
     */
    public int arrival(int tick) {
        Move current = null;
        for (Move m : moves) {
            if (m.start() <= tick) {
                current = m;
            }
        }
        return current == null || current.cut() || current.end() <= tick ? tick : current.end();
    }

    private int nextStart(Move m) {
        return m.index() + 1 < moves.size() ? moves.get(m.index() + 1).start() : Integer.MAX_VALUE;
    }

    /** One viewer's camera over time. */
    public final class Track {
        private final Pose seat;
        private final double[] seatVia;
        private final Pose[] from;
        private final Pose[] to;

        private Track(Pose seat, double[] seatVia) {
            this.seat = seat;
            this.seatVia = seatVia == null ? null : seatVia.clone();
            int n = moves.size();
            this.from = new Pose[n];
            this.to = new Pose[n];
            for (int i = 0; i < n; i++) {
                Move m = moves.get(i);
                if (i == 0) {
                    // the first move starts at the seat when it takes time (the view rises out of the chair)
                    to[0] = m.seat() ? (seat != null ? seat : null) : m.target();
                    from[0] = m.cut() || seat == null ? to[0] : seat;
                    if (to[0] == null) {
                        to[0] = from[0] = Pose.of(0, 0, 0, 0, 0);
                    }
                    continue;
                }
                from[i] = poseUsing(i - 1, m.start());
                to[i] = m.seat() ? (seat != null ? seat : from[i]) : m.target();
            }
        }

        /** The viewer's seat pose, or null. */
        public Pose seat() {
            return seat;
        }

        /** True when this viewer's way back to the seat is a cut (no clear path down). */
        public boolean seatCut() {
            return seat != null && seatVia == null && lastSeatMove() != null && lastSeatMove().via() == null;
        }

        /** The pose at a tick (fractions allowed). */
        public Pose at(double tick) {
            return poseUsing(moves.size() - 1, tick);
        }

        private Pose poseUsing(int last, double tick) {
            if (moves.isEmpty()) {
                return seat != null ? seat : Pose.of(0, 0, 0, 0, 0);
            }
            int j = -1;
            for (int i = 0; i <= last && i < moves.size(); i++) {
                if (moves.get(i).start() <= tick) {
                    j = i;
                }
            }
            if (j < 0) {
                return from[0];
            }
            return within(j, tick);
        }

        private Pose within(int j, double tick) {
            Move m = moves.get(j);
            Pose a = from[j];
            Pose b = to[j];
            if (m.cut() || tick >= m.end()) {
                return b;
            }
            if (m.seat() && seatCut()) {
                // no clear way down: hold, then cut into the seat when the move would have arrived
                return a;
            }
            double t = (tick - m.start()) / (double) m.duration();
            double e = m.ease().apply(t);
            double x;
            double y;
            double z;
            double[] via = m.via() != null ? m.via() : (m.seat() || (j == 0 && seat != null && !m.cut())) ? seatVia : null;
            if (m.arc() && m.look() != null) {
                double[] c = m.look();
                double a0 = Math.atan2(a.z() - c[2], a.x() - c[0]);
                double a1 = Math.atan2(b.z() - c[2], b.x() - c[0]);
                double da = a1 - a0;
                while (da > Math.PI) {
                    da -= 2 * Math.PI;
                }
                while (da < -Math.PI) {
                    da += 2 * Math.PI;
                }
                double r0 = Math.hypot(a.x() - c[0], a.z() - c[2]);
                double r1 = Math.hypot(b.x() - c[0], b.z() - c[2]);
                double ang = a0 + da * e;
                double r = r0 + (r1 - r0) * e;
                x = c[0] + Math.cos(ang) * r;
                z = c[2] + Math.sin(ang) * r;
                y = a.y() + (b.y() - a.y()) * e;
            } else if (via != null) {
                // the first move rises from the seat: through the via in the other direction
                double u = 1 - e;
                x = u * u * a.x() + 2 * u * e * via[0] + e * e * b.x();
                y = u * u * a.y() + 2 * u * e * via[1] + e * e * b.y();
                z = u * u * a.z() + 2 * u * e * via[2] + e * e * b.z();
            } else {
                x = a.x() + (b.x() - a.x()) * e;
                y = a.y() + (b.y() - a.y()) * e;
                z = a.z() + (b.z() - a.z()) * e;
            }
            double yaw;
            double pitch;
            if (m.look() != null) {
                // track the subject; only the start's own offset from it fades out (a camera that already looks at it
                // keeps it exactly in the middle all the way)
                double[] r = Pose.lookAngles(x, y, z, m.look()[0], m.look()[1], m.look()[2]);
                double[] r0 = Pose.lookAngles(a.x(), a.y(), a.z(), m.look()[0], m.look()[1], m.look()[2]);
                double offYaw = Pose.wrap(a.yaw() - r0[0]);
                double offPitch = a.pitch() - r0[1];
                double baseYaw = a.yaw() - offYaw;
                yaw = baseYaw + Pose.wrap(r[0] - baseYaw) + offYaw * (1 - e);
                pitch = r[1] + offPitch * (1 - e);
            } else {
                yaw = a.yaw() + Pose.wrap(b.yaw() - a.yaw()) * e;
                pitch = a.pitch() + (b.pitch() - a.pitch()) * e;
            }
            return new Pose(x, y, z, yaw, Pose.clampPitch(pitch));
        }

        /**
         * Null when move {@code m} is clear for this viewer, or what it hits. Points within 0.9 blocks of
         * {@code ignore} (the viewer's own eyes) do not count: the camera ends inside its own seat.
         */
        String clear(Move m, Blocked blocked, Pose ignore) {
            if (blocked == null) {
                return null;
            }
            int until = nextStart(m) == Integer.MAX_VALUE ? m.end() : Math.min(m.end(), nextStart(m) - 1);
            for (double t = m.start(); t <= until; t += 0.25) {
                Pose p = at(t);
                if (ignore != null && ignore.distanceSquared(p.x(), p.y(), p.z()) < 0.81) {
                    continue;
                }
                if (probe(blocked, p)) {
                    return String.format(Locale.ROOT, "passes through something at %.1f %.1f %.1f (tick %.0f)", p.x(), p.y(), p.z(), t);
                }
            }
            return null;
        }
    }

    /** The camera's near plane is about 0.05 blocks; a small box around the eye keeps blocks out of the picture. */
    static boolean probe(Blocked blocked, Pose p) {
        double r = 0.15;
        for (int i = 0; i < 8; i++) {
            double x = p.x() + ((i & 1) == 0 ? -r : r);
            double y = p.y() + ((i & 2) == 0 ? -r : r);
            double z = p.z() + ((i & 4) == 0 ? -r : r);
            if (blocked.at(x, y, z)) {
                return true;
            }
        }
        return false;
    }
}
