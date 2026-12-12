package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.config.ConfigFile.ConfigException;
import com.cuffcl.blackmarket.config.ConfigFile;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * {@code /blackmarket setup import <name>}: copies a prepared arena (positions, dynamic seating, the
 * lighting cues and, when the file has one, the cinematic timeline) from {@code plugins/BlackMarket/arenas/<name>.yml}
 * into auction.yml. Meant for arenas built from a schematic, where a hundred seats cannot reasonably be
 * set one by one. auction.yml is backed up first; the arena stays disabled and the safe return point is
 * kept, so staff still validate, test and enable it themselves.
 */
public final class ArenaImport {
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,40}");
    private static final List<String> ARENA_KEYS = List.of("world", "centre", "radius", "audience", "auctioneer", "photographers",
            "extras", "display", "cameras", "entrance", "exit", "spectator", "protect");

    /** What happened; {@code error} is null when the import was done. */
    public record Result(String error, List<String> notes) {
    }

    private ArenaImport() {
    }

    public static Result run(BlackMarketPlugin plugin, String name) {
        return run(plugin, name, null);
    }

    /**
     * As {@link #run(BlackMarketPlugin, String)}; {@code world} (when not null) is the name the room's world
     * has on this server, for a world that was renamed after it was imported. Positions do not depend on the
     * world's name.
     */
    public static Result run(BlackMarketPlugin plugin, String name, String world) {
        List<String> notes = new ArrayList<>();
        if (plugin.auction().running()) {
            return new Result("Not during an auction.", notes);
        }
        if (name == null || !NAME.matcher(name).matches()) {
            return new Result("Usage: /blackmarket setup import <name> (the file arenas/<name>.yml; a-z, 0-9, _ and -)", notes);
        }
        File file = new File(plugin.getDataFolder(), "arenas/" + name + ".yml");
        if (!file.exists() && plugin.getResource("arenas/" + name + ".yml") != null) {
            plugin.saveResource("arenas/" + name + ".yml", false);
            notes.add("Copied the bundled arena file to arenas/" + name + ".yml");
        }
        if (!file.exists()) {
            return new Result("There is no " + file.getPath() + ".", notes);
        }
        YamlConfiguration in = new YamlConfiguration();
        try {
            in.load(file);
        } catch (IOException | InvalidConfigurationException e) {
            return new Result(file.getName() + " cannot be read: " + firstLine(e.getMessage()), notes);
        }
        ConfigurationSection a = in.getConfigurationSection("arena");
        if (a == null || a.getString("world", "").isBlank()) {
            return new Result(file.getName() + " has no arena.world.", notes);
        }
        Arena parsed = Arena.from(a);
        if (parsed.centre() == null || parsed.display() == null || parsed.auctioneer() == null) {
            return new Result(file.getName() + " needs at least arena.centre, arena.display and arena.auctioneer.", notes);
        }
        ConfigFile auction = plugin.configs().file("auction.yml");
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path backup = auction.path().resolveSibling("auction.yml.bak-" + stamp);
        for (int n = 2; Files.exists(backup); n++) {
            // two imports in the same second keep both backups
            backup = auction.path().resolveSibling("auction.yml.bak-" + stamp + "-" + n);
        }
        try {
            if (Files.exists(auction.path())) {
                Files.copy(auction.path(), backup);
                notes.add("Backup of the old auction.yml: " + backup.getFileName());
            }
        } catch (IOException e) {
            return new Result("Could not back up auction.yml (" + e.getMessage() + "); nothing was changed.", notes);
        }
        Map<String, Object> values = new LinkedHashMap<>();
        for (String key : ARENA_KEYS) {
            Object v = a.get(key);
            if (v instanceof ConfigurationSection) {
                continue;
            }
            values.put("arena." + key, v != null ? v : defaultFor(key));
        }
        values.put("arena.enabled", false);
        String fileWorld = a.getString("world", "");
        if (world != null && !world.isBlank()) {
            World loaded = AuctionService.findWorld(world);
            String use = loaded != null ? loaded.getName() : world.trim();
            values.put("arena.world", use);
            notes.add("arena.world is '" + use + "' (the arena file says '" + fileWorld + "')"
                    + (loaded == null ? "; that world is not loaded yet" : "") + ".");
        } else if (AuctionService.findWorld(fileWorld) == null) {
            String current = plugin.configs().auction().getString("arena.world", "");
            notes.add("The world '" + fileWorld + "' of the arena file is not loaded. If you renamed it, import with its name:"
                    + " /blackmarket setup import " + name + " <world>" + (current.isBlank() || current.equals(fileWorld) ? ""
                    : " (before this import arena.world was '" + current + "')") + ".");
        }
        ConfigurationSection seating = in.getConfigurationSection("seating");
        values.put("seating", seating == null ? Map.of("enabled", false) : toMap(seating));
        // 1.0.4 files capped the camera at 40 viewers (spectator mode was costly); the packet camera is not,
        // so a room with more seats lets every seat watch, and the old SPECTATOR mode becomes CAMERA
        var current = plugin.configs().auction();
        int seatCount = parsed.audience().size();
        if (current.getInt("cinematic.max-camera-viewers", 100) < seatCount) {
            values.put("cinematic.max-camera-viewers", seatCount);
            notes.add("cinematic.max-camera-viewers raised to " + seatCount + " so every seat sees the camera.");
        }
        if ("SPECTATOR".equalsIgnoreCase(current.getString("cinematic.camera-mode", "CAMERA"))) {
            values.put("cinematic.camera-mode", "CAMERA");
            notes.add("cinematic.camera-mode SPECTATOR (1.0.4) is now CAMERA: players stay seated in their own game mode.");
        }
        // lighting cues belong to a room: replaced by the file's (or removed when it has none)
        ConfigurationSection lights = in.getConfigurationSection("lights");
        values.put("lights", lights == null ? Map.of() : toMap(lights));
        if (lights != null) {
            notes.add("The lighting cues of the arena file were imported too (" + lights.getKeys(false).size() + " groups).");
        }
        if (in.isList("cinematic.timeline")) {
            List<Map<?, ?>> timeline = in.getMapList("cinematic.timeline");
            if (CinematicUpgrade.HALL.equals(name) && CinematicUpgrade.kind(timeline) == CinematicUpgrade.Kind.OLD_HALL
                    && !CinematicUpgrade.bundledHall().isEmpty()) {
                // a copy of the arena file saved by an earlier version: its positions, but the 1.0.9 cinematic
                timeline = CinematicUpgrade.bundledHall();
                notes.add("arenas/" + name + ".yml has the cinematic of an earlier version; the " + CinematicUpgrade.VERSION + " cinematic was imported instead"
                        + " (every position comes from the file).");
            } else {
                notes.add("The cinematic timeline of the arena file was imported too.");
            }
            values.put("cinematic.timeline", timeline);
        }
        try {
            auction.setAll(values);
        } catch (ConfigException e) {
            return new Result(e.getMessage() + ". Nothing was changed.", notes);
        }
        List<String> problems = plugin.reloadAll();
        notes.addAll(problems);
        int max = plugin.configs().auction().getInt("join.max-participants", 40);
        notes.add("Imported '" + name + "': " + seatCount + " audience spots, " + parsed.cameras().size() + " cameras, "
                + parsed.photographers().size() + " photographers, " + parsed.extras().size() + " extra NPCs.");
        if (max < seatCount) {
            notes.add("join.max-participants is " + max + "; the room seats " + seatCount + ". Raise it in auction.yml if you want more people.");
        }
        return new Result(null, notes);
    }

    private static Object defaultFor(String key) {
        return switch (key) {
            case "audience", "photographers", "extras", "cameras" -> List.of();
            case "radius" -> 48;
            case "protect" -> true;
            default -> "";
        };
    }

    static Map<String, Object> toMap(ConfigurationSection c) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : c.getKeys(false)) {
            Object v = c.get(k);
            out.put(k, v instanceof ConfigurationSection s ? toMap(s) : v);
        }
        return out;
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "";
        }
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }
}
