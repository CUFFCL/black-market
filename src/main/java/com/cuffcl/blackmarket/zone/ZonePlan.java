package com.cuffcl.blackmarket.zone;

import java.util.ArrayList;
import java.util.List;

/**
 * All search circles of one event, decided once when the market spawns and stored with the event, so
 * a restart shows exactly the same circles again.
 */
public record ZonePlan(List<Zone> zones) {

    public record Zone(Circle circle, int startSeconds) {
    }

    public ZonePlan {
        zones = List.copyOf(zones);
        if (zones.isEmpty()) {
            throw new IllegalArgumentException("a zone plan needs at least one zone");
        }
    }

    public int size() {
        return zones.size();
    }

    public Zone zone(int phase) {
        return zones.get(Math.max(0, Math.min(phase, zones.size() - 1)));
    }

    /** Index of the zone that applies {@code elapsedSeconds} into the event. */
    public int phaseAt(long elapsedSeconds) {
        int phase = 0;
        for (int i = 0; i < zones.size(); i++) {
            if (elapsedSeconds >= zones.get(i).startSeconds()) {
                phase = i;
            }
        }
        return phase;
    }

    /** Seconds into the event at which the next zone starts, or -1 after the last one. */
    public int nextStart(int phase) {
        return phase + 1 < zones.size() ? zones.get(phase + 1).startSeconds() : -1;
    }

    /** True when every zone contains the point and lies inside the zone before it. */
    public boolean validFor(double x, double z) {
        for (int i = 0; i < zones.size(); i++) {
            Circle c = zones.get(i).circle();
            if (!c.contains(x, z)) {
                return false;
            }
            if (i > 0 && !zones.get(i - 1).circle().containsCircle(c)) {
                return false;
            }
        }
        return true;
    }

    public String serialize() {
        StringBuilder sb = new StringBuilder();
        for (Zone zone : zones) {
            if (sb.length() > 0) {
                sb.append('|');
            }
            sb.append(zone.circle().x()).append(';').append(zone.circle().z()).append(';').append(zone.circle().radius())
                    .append(';').append(zone.startSeconds());
        }
        return sb.toString();
    }

    public static ZonePlan parse(String text) {
        List<Zone> zones = new ArrayList<>();
        for (String part : text.split("\\|")) {
            String[] f = part.split(";");
            if (f.length != 4) {
                throw new IllegalArgumentException("bad zone: " + part);
            }
            zones.add(new Zone(new Circle(Double.parseDouble(f[0]), Double.parseDouble(f[1]), Double.parseDouble(f[2])),
                    Integer.parseInt(f[3])));
        }
        return new ZonePlan(zones);
    }
}
