package com.cuffcl.blackmarket.map;

import com.cuffcl.blackmarket.zone.ZonePlanner;
import com.cuffcl.blackmarket.zone.ZoneStage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;

/** Validated view of map.yml. Invalid values fall back to safe defaults and are reported in {@link #problems}. */
public record MapSettings(boolean enabled, String layerLabel, boolean showControls, boolean defaultHidden, int layerPriority,
                          int zIndex, List<ZoneStage> stages, int fillRgb, double fillOpacity, int strokeRgb,
                          double strokeOpacity, int strokeWeight, double minOffset, double maxOffset, String tooltipTitle,
                          boolean showRemaining, boolean showNextReduction, int tooltipRefreshSeconds, RevealPolicy reveal,
                          int revealFinalSeconds, boolean announceChanges, int previewSeconds, List<String> problems) {

    /** When, if ever, the exact merchant position may be drawn on the public map. */
    public enum RevealPolicy {
        /** Never. The default. */
        NEVER,
        /** During the last minutes of the event. */
        FINAL_MINUTES,
        /** After the first player has found the merchant in the world. */
        AFTER_DISCOVERY;

        public boolean allows(long now, long endsAt, int finalSeconds, boolean discovered) {
            return switch (this) {
                case NEVER -> false;
                case FINAL_MINUTES -> endsAt - now <= finalSeconds * 1000L;
                case AFTER_DISCOVERY -> discovered;
            };
        }
    }

    public ZonePlanner.Options plannerOptions() {
        return new ZonePlanner.Options(minOffset, maxOffset, 400);
    }

    public static MapSettings from(ConfigurationSection c) {
        List<String> problems = new ArrayList<>();
        List<ZoneStage> stages = new ArrayList<>();
        for (Map<?, ?> raw : c.getMapList("stages")) {
            try {
                double minutes = ((Number) raw.get("at-minutes")).doubleValue();
                double radius = ((Number) raw.get("radius")).doubleValue();
                stages.add(new ZoneStage((int) Math.round(minutes * 60), radius));
            } catch (RuntimeException e) {
                problems.add("map.yml stages: every stage needs numeric 'at-minutes' and 'radius'");
            }
        }
        List<String> stageProblems = ZoneStage.validate(stages);
        if (!stageProblems.isEmpty() || !problems.isEmpty()) {
            for (String p : stageProblems) {
                problems.add("map.yml stages: " + p);
            }
            problems.add("map.yml stages are invalid; using the default stages (2000 / 1000 / 450 / 200) until fixed");
            stages = ZoneStage.defaults();
        }
        int fill = color(c.getString("style.fill-color"), 0x8A2BE2, "style.fill-color", problems);
        int stroke = color(c.getString("style.stroke-color"), 0xFF3355, "style.stroke-color", problems);
        RevealPolicy reveal;
        try {
            reveal = RevealPolicy.valueOf(c.getString("reveal-exact-location", "NEVER").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            problems.add("map.yml reveal-exact-location must be NEVER, FINAL_MINUTES or AFTER_DISCOVERY; using NEVER");
            reveal = RevealPolicy.NEVER;
        }
        return new MapSettings(c.getBoolean("enabled", true), c.getString("layer.label", "Black Market Hunt"),
                c.getBoolean("layer.show-controls", true), c.getBoolean("layer.default-hidden", false),
                c.getInt("layer.priority", 50), c.getInt("layer.z-index", 250), List.copyOf(stages), fill,
                clamp(c.getDouble("style.fill-opacity", 0.25), 0, 1), stroke, clamp(c.getDouble("style.stroke-opacity", 0.9), 0, 1),
                (int) clamp(c.getInt("style.stroke-weight", 3), 0, 12), clamp(c.getDouble("randomization.min-center-offset", 0.15), 0, 0.9),
                clamp(c.getDouble("randomization.max-center-offset", 0.85), 0.05, 0.98),
                c.getString("tooltip.title", "Black Market search zone"), c.getBoolean("tooltip.show-remaining-time", true),
                c.getBoolean("tooltip.show-next-reduction", true), Math.max(0, c.getInt("tooltip.refresh-seconds", 60)), reveal,
                (int) Math.round(Math.max(0, c.getDouble("reveal-final-minutes", 2)) * 60), c.getBoolean("announce-zone-changes", true),
                Math.max(10, c.getInt("preview-seconds", 120)), List.copyOf(problems));
    }

    /** Parses {@code #RRGGBB}. */
    public static Integer parseColor(String text) {
        if (text == null) {
            return null;
        }
        String s = text.trim();
        if (s.startsWith("#")) {
            s = s.substring(1);
        }
        if (s.length() != 6) {
            return null;
        }
        try {
            return Integer.parseInt(s, 16);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static String formatColor(int rgb) {
        return String.format("#%06X", rgb & 0xFFFFFF);
    }

    private static int color(String text, int fallback, String key, List<String> problems) {
        Integer parsed = parseColor(text);
        if (parsed == null) {
            problems.add("map.yml " + key + " must look like #RRGGBB; using " + formatColor(fallback));
            return fallback;
        }
        return parsed;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
