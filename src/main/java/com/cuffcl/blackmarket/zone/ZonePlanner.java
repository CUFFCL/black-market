package com.cuffcl.blackmarket.zone;

import com.cuffcl.blackmarket.zone.ZonePlan.Zone;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Builds the shrinking search zones around a hidden point.
 *
 * <p>Guarantees, checked again before a plan is returned:
 * <ul>
 *   <li>every circle contains the merchant,</li>
 *   <li>every circle lies entirely inside the one before it: distance(C1, C2) + R2 <= R1,</li>
 *   <li>the merchant is never at a circle's centre (unless the configuration leaves no room), and
 *       never closer to the edge than the configured margin.</li>
 * </ul>
 * Circle centres are random, so a centre says nothing exact about where the merchant is. Pure
 * geometry: no Bukkit, fully unit tested.
 */
public final class ZonePlanner {
    private ZonePlanner() {
    }

    /** Area the circle centres should stay in when possible (the playable map). */
    public record Bounds(double minX, double minZ, double maxX, double maxZ) {
        public static final Bounds NONE = new Bounds(Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY,
                Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY);

        public boolean contains(double x, double z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }
    }

    /**
     * @param minOffset smallest distance between merchant and centre, as a fraction of the radius
     * @param maxOffset largest distance between merchant and centre, as a fraction of the radius (below 1,
     *                  so the merchant is never on the edge)
     */
    public record Options(double minOffset, double maxOffset, int attempts) {
        public static final Options DEFAULT = new Options(0.15, 0.85, 400);

        public Options {
            maxOffset = Math.max(0.05, Math.min(maxOffset, 0.98));
            minOffset = Math.max(0, Math.min(minOffset, maxOffset - 0.02));
            attempts = Math.max(20, attempts);
        }
    }

    private static final double EPS = 1e-6;

    public static ZonePlan plan(double mx, double mz, List<ZoneStage> stages, Bounds bounds, Options opt, Random random) {
        List<String> problems = ZoneStage.validate(stages);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("invalid zone stages: " + problems);
        }
        Bounds area = bounds == null ? Bounds.NONE : bounds;
        List<Zone> zones = new ArrayList<>(stages.size());
        Circle previous = null;
        for (ZoneStage stage : stages) {
            Circle circle = place(mx, mz, stage.radius(), previous, area, opt, random);
            zones.add(new Zone(circle, stage.startSeconds()));
            previous = circle;
        }
        ZonePlan plan = new ZonePlan(zones);
        if (!plan.validFor(mx, mz)) {
            // cannot happen; a wrong zone must never be published
            throw new IllegalStateException("zone plan failed its own containment check");
        }
        return plan;
    }

    private static Circle place(double mx, double mz, double radius, Circle previous, Bounds bounds, Options opt, Random random) {
        double reach = opt.maxOffset() * radius;
        double min = opt.minOffset() * radius;
        // how far the new centre may be from the previous centre so the new circle stays inside it
        double room = previous == null ? Double.POSITIVE_INFINITY : previous.radius() - radius - EPS;
        Circle relaxed = null;
        for (int i = 0; i < opt.attempts(); i++) {
            // uniform over the ring [min, reach] around the merchant
            double r = Math.sqrt(random.nextDouble() * (reach * reach - min * min) + min * min);
            double angle = random.nextDouble() * Math.PI * 2;
            // whole blocks: live maps publish circle centres as whole numbers, so the rules are enforced
            // on exactly the numbers players will see
            double cx = Math.rint(mx + Math.cos(angle) * r);
            double cz = Math.rint(mz + Math.sin(angle) * r);
            double offset = Math.hypot(cx - mx, cz - mz);
            if (offset > reach || offset < min || (previous != null && previous.distanceTo(cx, cz) > room)) {
                continue;
            }
            if (bounds.contains(cx, cz)) {
                return new Circle(cx, cz, radius);
            }
            if (relaxed == null) {
                relaxed = new Circle(cx, cz, radius);
            }
        }
        if (relaxed != null) {
            // valid, but the centre is outside the preferred map area
            return relaxed;
        }
        return fallback(mx, mz, radius, previous, reach, min);
    }

    /**
     * Deterministic placement for the rare case where random sampling found nothing (a thin sliver of
     * valid positions). Always returns a circle that satisfies both containment rules.
     */
    private static Circle fallback(double mx, double mz, double radius, Circle previous, double reach, double min) {
        if (previous == null) {
            return new Circle(Math.floor(mx + Math.max(1, min)), Math.floor(mz), radius);
        }
        double room = Math.max(0, previous.radius() - radius - EPS);
        Circle best = null;
        double bestOffset = -1;
        for (int ring = 4; ring >= 1; ring--) {
            double r = reach * ring / 4.0;
            for (int step = 0; step < 72; step++) {
                double angle = Math.PI * 2 * step / 72;
                double cx = Math.rint(mx + Math.cos(angle) * r);
                double cz = Math.rint(mz + Math.sin(angle) * r);
                double offset = Math.hypot(cx - mx, cz - mz);
                if (previous.distanceTo(cx, cz) <= room && offset <= reach && offset > bestOffset) {
                    best = new Circle(cx, cz, radius);
                    bestOffset = offset;
                }
            }
            if (best != null) {
                return best;
            }
        }
        // last resort: the point of the allowed disc closest to the merchant
        double d = previous.distanceTo(mx, mz);
        double ex = mx;
        double ez = mz;
        if (d > room) {
            double k = room / d;
            ex = previous.x() + (mx - previous.x()) * k;
            ez = previous.z() + (mz - previous.z()) * k;
        }
        // prefer a whole-block centre next to it when one satisfies both rules
        for (double cx : new double[] {Math.floor(ex), Math.ceil(ex)}) {
            for (double cz : new double[] {Math.floor(ez), Math.ceil(ez)}) {
                if (previous.distanceTo(cx, cz) <= room && Math.hypot(cx - mx, cz - mz) <= reach) {
                    return new Circle(cx, cz, radius);
                }
            }
        }
        return new Circle(ex, ez, radius);
    }
}
