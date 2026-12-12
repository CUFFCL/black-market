package com.cuffcl.blackmarket.auction;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;

/**
 * The auction room, read from {@code auction.yml arena}. Every position is stored as
 * {@code "x y z yaw pitch"} in the arena world and is set in-game from the admin's own position and
 * facing ({@code /blackmarket setup}). Nothing here touches the world; {@link #validate} only reads.
 */
public record Arena(boolean enabled, String world, Point centre, double radius, List<Point> audience, Point auctioneer,
                    List<Point> photographers, List<Extra> extras, Point display, List<Point> cameras, Point entrance, Point exit,
                    Point spectator, Point safeReturn, boolean protect) {

    /** A position with a facing. */
    public record Point(double x, double y, double z, float yaw, float pitch) {
        public static Point of(Location l) {
            return new Point(round(l.getX()), round(l.getY()), round(l.getZ()), (float) round(l.getYaw()), (float) round(l.getPitch()));
        }

        public static Point parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            String[] p = raw.trim().split("\\s+");
            if (p.length < 3) {
                return null;
            }
            try {
                double x = Double.parseDouble(p[0]);
                double y = Double.parseDouble(p[1]);
                double z = Double.parseDouble(p[2]);
                float yaw = p.length > 3 ? Float.parseFloat(p[3]) : 0;
                float pitch = p.length > 4 ? Float.parseFloat(p[4]) : 0;
                if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z) || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
                    return null;
                }
                return new Point(x, y, z, yaw, pitch);
            } catch (NumberFormatException e) {
                return null;
            }
        }

        public String serialize() {
            return String.format(Locale.ROOT, "%.2f %.2f %.2f %.1f %.1f", x, y, z, yaw, pitch);
        }

        public Location in(World world) {
            return new Location(world, x, y, z, yaw, pitch);
        }

        public double distanceSquared(Point o) {
            double dx = x - o.x;
            double dy = y - o.y;
            double dz = z - o.z;
            return dx * dx + dy * dy + dz * dz;
        }

        private static double round(double v) {
            return Math.round(v * 100) / 100.0;
        }
    }

    /** An extra NPC: guard, guest or assistant. */
    public record Extra(String role, Point at) {
        public static Extra parse(String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            String trimmed = raw.trim();
            int space = trimmed.indexOf(' ');
            if (space < 0) {
                return null;
            }
            String role = trimmed.substring(0, space).toLowerCase(Locale.ROOT);
            Point p = Point.parse(trimmed.substring(space + 1));
            return p == null || !List.of("guard", "guest", "assistant").contains(role) ? null : new Extra(role, p);
        }

        public String serialize() {
            return role + " " + at.serialize();
        }
    }

    public static Arena from(ConfigurationSection c) {
        if (c == null) {
            return new Arena(false, "", null, 48, List.of(), null, List.of(), List.of(), null, List.of(), null, null, null, null, true);
        }
        List<Extra> extras = new ArrayList<>();
        for (String raw : c.getStringList("extras")) {
            Extra e = Extra.parse(raw);
            if (e != null) {
                extras.add(e);
            }
        }
        return new Arena(c.getBoolean("enabled", false), c.getString("world", ""), Point.parse(c.getString("centre")),
                Math.max(8, Math.min(512, c.getDouble("radius", 48))), points(c.getStringList("audience")),
                Point.parse(c.getString("auctioneer")), points(c.getStringList("photographers")), List.copyOf(extras),
                Point.parse(c.getString("display")), points(c.getStringList("cameras")), Point.parse(c.getString("entrance")),
                Point.parse(c.getString("exit")), Point.parse(c.getString("spectator")), Point.parse(c.getString("safe-return")),
                c.getBoolean("protect", true));
    }

    private static List<Point> points(List<String> raw) {
        List<Point> out = new ArrayList<>();
        for (String s : raw) {
            Point p = Point.parse(s);
            if (p != null) {
                out.add(p);
            }
        }
        return List.copyOf(out);
    }

    /** The same arena in another world (a renamed Multiverse world, or the exact case of the loaded world's name). */
    public Arena withWorld(String name) {
        return new Arena(enabled, name, centre, radius, audience, auctioneer, photographers, extras, display, cameras, entrance, exit,
                spectator, safeReturn, protect);
    }

    /** Where arriving players stand: the audience spots in turn, else the entrance, else the centre. */
    public Point arrival(int index) {
        if (!audience.isEmpty()) {
            return audience.get(Math.floorMod(index, audience.size()));
        }
        return entrance != null ? entrance : centre;
    }

    public boolean inside(World w, Location l) {
        if (centre == null || w == null || !w.getName().equalsIgnoreCase(world) || !l.getWorld().equals(w)) {
            return false;
        }
        double dx = l.getX() - centre.x();
        double dz = l.getZ() - centre.z();
        return dx * dx + dz * dz <= radius * radius;
    }

    /**
     * What is missing or wrong. Empty means the arena can be used. {@code worldLoaded} tells whether the
     * world exists on the server right now.
     */
    public List<String> validate(boolean worldLoaded) {
        List<String> problems = new ArrayList<>();
        if (world == null || world.isBlank()) {
            problems.add("No auction world: stand in it and use /blackmarket setup world");
            return problems;
        }
        if (!worldLoaded) {
            problems.add("World '" + world + "' is not loaded (load it with Multiverse first)");
        }
        if (centre == null) {
            problems.add("No room centre: /blackmarket setup centre");
        }
        if (audience.isEmpty() && entrance == null) {
            problems.add("No audience spots and no entrance: /blackmarket setup audience add");
        }
        if (auctioneer == null) {
            problems.add("No auctioneer position: /blackmarket setup auctioneer");
        }
        if (display == null) {
            problems.add("No item display position: /blackmarket setup display");
        }
        if (centre != null) {
            double r2 = radius * radius;
            List<Point> all = new ArrayList<>(audience);
            all.addAll(photographers);
            all.addAll(cameras);
            for (Point p : new Point[] {auctioneer, display, entrance, exit, spectator}) {
                if (p != null) {
                    all.add(p);
                }
            }
            for (Extra e : extras) {
                all.add(e.at());
            }
            for (Point p : all) {
                double dx = p.x() - centre.x();
                double dz = p.z() - centre.z();
                if (dx * dx + dz * dz > r2) {
                    problems.add("Position " + p.serialize() + " is outside the protected radius (" + (int) radius + ") of the centre");
                }
            }
        }
        return problems;
    }

    /** Positions whose chunks are read during validation (bounded: one per point). */
    public List<Point> allPoints() {
        List<Point> all = new ArrayList<>();
        for (Point p : new Point[] {centre, auctioneer, display, entrance, exit, spectator}) {
            if (p != null) {
                all.add(p);
            }
        }
        all.addAll(audience);
        all.addAll(photographers);
        for (Extra e : extras) {
            all.add(e.at());
        }
        return all;
    }
}
