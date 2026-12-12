package com.cuffcl.blackmarket.npc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * The floating title above the merchant (1.0.13): one text display per line, each with its own size, stacked
 * close above the merchant's head. There is no box behind the text by default (a thin letter shadow keeps it
 * readable on sand and snow) and it is always fully lit, so it reads the same at night and in caves.
 *
 * <p>All lines stand at the same spot and are moved up with a translation in the display's own (camera-facing)
 * frame, so they keep their spacing from every angle, like one block of text.
 */
public final class HologramLayout {

    /** One line: its text (placeholders filled in), its size (1.0 = a player's name tag) and its height above the base. */
    public record Line(String text, float scale, float offset) {
    }

    /** {@code background} is an ARGB colour, or null for Minecraft's own grey box. */
    public record Style(Integer background, boolean shadow, String backgroundName) {
    }

    /** The height of one line of text at size 1.0, in blocks (9 pixels of font plus spacing, 40 pixels per block). */
    static final float LINE = 0.25f;
    /** The space between two lines, in blocks. */
    static final float GAP = 0.025f;

    /** A faint dark glass behind the text for {@code background: soft} (about 16 % dark violet). */
    public static final int SOFT = 0x2A0B0712;

    /** The 1.0.0 to 1.0.12 default lines: a config.yml that still has exactly these gets the new look. */
    public static final List<String> OLD_LINES = List.of("<dark_purple><bold>The Underground Merchant", "<gray>Right-click to trade",
            "<yellow>Leaves in <time>");
    public static final double OLD_HEIGHT = 2.9;

    public static final double HEIGHT = 2.05;
    public static final List<Map<String, Object>> LINES = List.of(
            line("<gradient:#a86aff:#dcc2ff><bold>The Underground Merchant</bold></gradient>", 0.9),
            line("<#cdc6d8>Right-click to trade", 0.62),
            line("<#e3bf68>Leaves in <#fff2d2><time>", 0.7));

    /** text first, then scale, when written to config.yml */
    private static Map<String, Object> line(String text, double scale) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("text", text);
        m.put("scale", scale);
        return Collections.unmodifiableMap(m);
    }

    /** The size of a line written as plain text (an older config.yml): the first line is the title. */
    static float defaultScale(int index) {
        return index == 0 ? 0.9f : 0.65f;
    }

    private HologramLayout() {
    }

    /** The lines of {@code merchant.hologram}, top to bottom, with their sizes and heights. */
    public static List<Line> lines(ConfigurationSection hologram, String time, String tier) {
        List<?> raw = hologram == null ? null : hologram.getList("lines");
        if (raw == null || raw.isEmpty()) {
            raw = LINES;
        }
        List<String> texts = new ArrayList<>();
        List<Float> scales = new ArrayList<>();
        for (Object entry : raw) {
            String text;
            float scale;
            if (entry instanceof Map<?, ?> map) {
                Object t = map.get("text");
                if (t == null) {
                    continue;
                }
                text = String.valueOf(t);
                scale = number(map.get("scale"), defaultScale(texts.size()));
            } else if (entry instanceof String || entry instanceof Number) {
                text = String.valueOf(entry);
                scale = defaultScale(texts.size());
            } else {
                continue;
            }
            texts.add(text.replace("<time>", time == null ? "" : time).replace("<tier>", tier == null ? "" : tier));
            scales.add(Math.max(0.2f, Math.min(scale, 3f)));
        }
        if (texts.isEmpty()) {
            return lines(null, time, tier);
        }
        // stacked from the bottom line up
        float[] offsets = new float[texts.size()];
        float y = 0;
        for (int i = texts.size() - 1; i >= 0; i--) {
            offsets[i] = y;
            y += LINE * scales.get(i) + GAP;
        }
        List<Line> out = new ArrayList<>(texts.size());
        for (int i = 0; i < texts.size(); i++) {
            out.add(new Line(texts.get(i), scales.get(i), offsets[i]));
        }
        return out;
    }

    /** The height of the whole title in blocks. */
    public static float height(List<Line> lines) {
        return lines.isEmpty() ? 0 : lines.get(0).offset() + LINE * lines.get(0).scale();
    }

    public static Style style(ConfigurationSection hologram) {
        String bg = hologram == null ? "none" : hologram.getString("background", "none");
        boolean shadow = hologram == null || hologram.getBoolean("shadow", true);
        return new Style(background(bg), shadow, bg == null ? "none" : bg.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * {@code none} (no box, the default), {@code soft} (a faint dark glass), {@code default} (Minecraft's grey box) or
     * a colour {@code #AARRGGBB} / {@code #RRGGBB} (then about 25 % opaque). Anything else is {@code none}.
     */
    public static Integer background(String value) {
        String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        switch (v) {
            case "", "none", "off", "false", "transparent" -> {
                return 0;
            }
            case "soft" -> {
                return SOFT;
            }
            case "default", "vanilla" -> {
                return null;
            }
            default -> {
                String hex = v.startsWith("#") ? v.substring(1) : v;
                try {
                    if (hex.length() == 8) {
                        return (int) Long.parseLong(hex, 16);
                    }
                    if (hex.length() == 6) {
                        return 0x40000000 | Integer.parseInt(hex, 16);
                    }
                } catch (NumberFormatException e) {
                    // not a colour
                }
                return 0;
            }
        }
    }

    /** True when the problem lines of a background value should mention it (an unknown word or colour). */
    public static boolean knownBackground(String value) {
        String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return List.of("", "none", "off", "false", "transparent", "soft", "default", "vanilla").contains(v)
                || v.matches("#?([0-9a-f]{6}|[0-9a-f]{8})");
    }

    /**
     * Brings a config.yml that still has the old default title (exactly the 1.0.0 to 1.0.12 lines) to the new one:
     * the lines, the height when it was the old default 2.9, and a background with no box. A title of your own is
     * never touched. Returns what was changed (for the log), or null when nothing was.
     */
    public static Map<String, Object> upgrade(YamlConfiguration config) {
        if (config == null || !config.contains("merchant.hologram.lines", true)) {
            return null;
        }
        List<?> lines = config.getList("merchant.hologram.lines");
        if (lines == null || !OLD_LINES.equals(lines.stream().map(String::valueOf).toList())) {
            return null;
        }
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("merchant.hologram.lines", LINES);
        if (!config.contains("merchant.hologram.height", true) || Math.abs(config.getDouble("merchant.hologram.height") - OLD_HEIGHT) < 1e-6) {
            changes.put("merchant.hologram.height", HEIGHT);
        }
        if (!config.contains("merchant.hologram.background", true)) {
            changes.put("merchant.hologram.background", "none");
        }
        if (!config.contains("merchant.hologram.shadow", true)) {
            changes.put("merchant.hologram.shadow", true);
        }
        return changes;
    }

    private static float number(Object o, float def) {
        if (o instanceof Number n) {
            return n.floatValue();
        }
        if (o != null) {
            try {
                return Float.parseFloat(String.valueOf(o));
            } catch (NumberFormatException e) {
                return def;
            }
        }
        return def;
    }
}
