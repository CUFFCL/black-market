package com.cuffcl.blackmarket.auction;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Lighting cues for the introduction: named groups of prepared blocks ({@code auction.yml lights}), each
 * with an "on" and an "off" block state (usually invisible light blocks of two levels, or candles lit and
 * unlit). A cue changes at most {@value #MAX_BLOCKS} blocks of one group, without block physics, and only
 * in loaded chunks; the light engine does the rest. Every group has a resting state that the room returns
 * to when the introduction ends, is cancelled, or the plugin starts.
 *
 * <pre>
 * lights:
 *   stage:
 *     rest: off
 *     blocks:
 *       - "0 70 -20 minecraft:light[level=15] | minecraft:light[level=0]"
 * </pre>
 */
public final class RoomLights {
    public static final int MAX_BLOCKS = 128;

    private record Group(String name, boolean rest, List<Seating.Change> blocks) {
    }

    private final Map<String, Group> groups;
    private final List<String> problems;
    private long changes;

    private RoomLights(Map<String, Group> groups, List<String> problems) {
        this.groups = groups;
        this.problems = problems;
    }

    public static RoomLights none() {
        return new RoomLights(Map.of(), List.of());
    }

    public static RoomLights from(ConfigurationSection c) {
        return from(c, Bukkit::createBlockData);
    }

    static RoomLights from(ConfigurationSection c, Function<String, BlockData> parser) {
        if (c == null) {
            return none();
        }
        Map<String, Group> groups = new LinkedHashMap<>();
        List<String> problems = new ArrayList<>();
        for (String key : c.getKeys(false)) {
            ConfigurationSection g = c.getConfigurationSection(key);
            if (g == null) {
                continue;
            }
            List<Seating.Change> blocks = new ArrayList<>();
            for (String line : g.getStringList("blocks")) {
                Seating.Change ch = Seating.parse(line, parser, problems, "lights." + key);
                if (ch != null) {
                    blocks.add(ch);
                }
            }
            if (blocks.size() > MAX_BLOCKS) {
                problems.add("lights." + key + ": more than " + MAX_BLOCKS + " blocks; only the first " + MAX_BLOCKS + " are used");
                blocks = blocks.subList(0, MAX_BLOCKS);
            }
            String name = key.toLowerCase(Locale.ROOT);
            groups.put(name, new Group(name, on(g.get("rest"), true), List.copyOf(blocks)));
        }
        return new RoomLights(Map.copyOf(groups), List.copyOf(problems));
    }

    /** YAML reads a bare on/off as true/false: both spellings are accepted. */
    static boolean on(Object value, boolean fallback) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value == null) {
            return fallback;
        }
        String s = value.toString().trim().toLowerCase(Locale.ROOT);
        return switch (s) {
            case "on", "true", "yes", "1" -> true;
            case "off", "false", "no", "0" -> false;
            default -> fallback;
        };
    }

    public List<String> problems() {
        return problems;
    }

    public int groupCount() {
        return groups.size();
    }

    public long changes() {
        return changes;
    }

    /** Switches one group on or off. Unknown groups do nothing. */
    public void set(World world, String group, boolean on) {
        Group g = groups.get(group == null ? "" : group.toLowerCase(Locale.ROOT));
        if (g == null || world == null) {
            return;
        }
        for (Seating.Change c : g.blocks()) {
            if (!world.isChunkLoaded(c.x() >> 4, c.z() >> 4)) {
                continue;
            }
            Block b = world.getBlockAt(c.x(), c.y(), c.z());
            BlockData target = on ? c.shown() : c.hidden();
            if (!b.getBlockData().equals(target)) {
                b.setBlockData(target, false);
                changes++;
            }
        }
    }

    /**
     * Where a group is between off (0) and on (1), read from its first loaded block: light blocks by their
     * level, anything else by which of its two states it shows.
     */
    public double fraction(World world, String group) {
        Group g = groups.get(group == null ? "" : group.toLowerCase(Locale.ROOT));
        if (g == null || world == null) {
            return 0;
        }
        for (Seating.Change c : g.blocks()) {
            if (!world.isChunkLoaded(c.x() >> 4, c.z() >> 4)) {
                continue;
            }
            BlockData now = world.getBlockAt(c.x(), c.y(), c.z()).getBlockData();
            if (now instanceof Levelled l && c.shown() instanceof Levelled on && c.hidden() instanceof Levelled off
                    && on.getMaterial() == off.getMaterial() && now.getMaterial() == on.getMaterial() && on.getLevel() != off.getLevel()) {
                return Math.max(0, Math.min(1, (l.getLevel() - off.getLevel()) / (double) (on.getLevel() - off.getLevel())));
            }
            return now.equals(c.shown()) ? 1 : 0;
        }
        return 0;
    }

    /**
     * Sets a group part of the way between off (0) and on (1): light blocks get the level in between, so a
     * cue fades instead of switching; other blocks switch at the half-way point. Only changed blocks are set.
     */
    public void level(World world, String group, double fraction) {
        Group g = groups.get(group == null ? "" : group.toLowerCase(Locale.ROOT));
        if (g == null || world == null) {
            return;
        }
        double f = Math.max(0, Math.min(1, fraction));
        for (Seating.Change c : g.blocks()) {
            if (!world.isChunkLoaded(c.x() >> 4, c.z() >> 4)) {
                continue;
            }
            BlockData target;
            if (c.shown() instanceof Levelled on && c.hidden() instanceof Levelled off && on.getMaterial() == off.getMaterial()) {
                Levelled mid = (Levelled) off.clone();
                mid.setLevel((int) Math.round(off.getLevel() + (on.getLevel() - off.getLevel()) * f));
                target = mid;
            } else {
                target = f >= 0.5 ? c.shown() : c.hidden();
            }
            Block b = world.getBlockAt(c.x(), c.y(), c.z());
            if (!b.getBlockData().equals(target)) {
                b.setBlockData(target, false);
                changes++;
            }
        }
    }

    /** Every group back to its resting state. */
    public void rest(World world) {
        for (Group g : groups.values()) {
            set(world, g.name(), g.rest());
        }
    }

    public String diagnostics() {
        return "Lighting cues: " + groups.size() + " groups, " + changes + " block changes" + (problems.isEmpty() ? "" : ", " + problems.size()
                + " problems");
    }
}
