package com.cuffcl.blackmarket.announce;

import com.cuffcl.blackmarket.zone.Circle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Location hints. A clue narrows the search without giving coordinates: the kind of terrain, how high
 * it is, or which half of the current search zone to look in. Pure logic.
 */
public final class Clues {
    private Clues() {
    }

    /** A clue ready to announce: the message key under {@code hints.} and the value for {@code <value>}. */
    public record Clue(String messageKey, String value) {
    }

    /** Chooses the clues of an event, in the order they will be given. Stored with the event. */
    public static List<String> build(String biomeKey, int y, List<String> types) {
        List<String> clues = new ArrayList<>();
        for (String type : types) {
            switch (type.toUpperCase(Locale.ROOT)) {
                case "BIOME" -> clues.add("BIOME=" + biomeName(biomeKey));
                case "ELEVATION" -> clues.add("ELEVATION=" + (y <= 70 ? "LOW" : y <= 110 ? "MID" : "HIGH"));
                case "ZONE_HALF_NS" -> clues.add("ZONE_HALF_NS");
                case "ZONE_HALF_EW" -> clues.add("ZONE_HALF_EW");
                default -> { }
            }
        }
        return clues;
    }

    /** {@code minecraft:dark_forest} becomes {@code dark forest}. */
    public static String biomeName(String key) {
        String path = key.contains(":") ? key.substring(key.indexOf(':') + 1) : key;
        return path.replace('_', ' ').replace('/', ' ').toLowerCase(Locale.ROOT);
    }

    /**
     * Resolves a stored clue. Zone clues are relative to the search circle shown at that moment, so they
     * stay useful as the zone shrinks.
     */
    public static Clue resolve(String stored, Circle zone, double merchantX, double merchantZ) {
        int eq = stored.indexOf('=');
        String type = eq < 0 ? stored : stored.substring(0, eq);
        String value = eq < 0 ? "" : stored.substring(eq + 1);
        return switch (type) {
            case "BIOME" -> new Clue("biome", value);
            case "ELEVATION" -> new Clue("elevation-" + value.toLowerCase(Locale.ROOT), "");
            // in Minecraft, north is negative Z and west is negative X
            case "ZONE_HALF_NS" -> new Clue(merchantZ < zone.z() ? "half-north" : "half-south", "");
            case "ZONE_HALF_EW" -> new Clue(merchantX < zone.x() ? "half-west" : "half-east", "");
            default -> null;
        };
    }
}
