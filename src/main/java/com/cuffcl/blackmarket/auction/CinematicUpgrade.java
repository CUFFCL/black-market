package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.cinematic.Timeline;
import com.cuffcl.blackmarket.config.ConfigFile;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Brings the current (1.0.10) cinematic to arenas that were imported with an earlier version.
 *
 * <p>An import copies the arena file's timeline into auction.yml, so a new jar alone does not change the
 * introduction of an existing server. On start, when auction.yml still holds a timeline that an earlier
 * version shipped, unchanged (recognised by {@link Timeline#fingerprint()}, so quotes, number types and the
 * 1.0.7 venue-name texts do not matter), and the arena's camera positions are still the bundled hall's,
 * the timeline is replaced by the bundled one. auction.yml is copied first
 * ({@code auction.yml.bak-<time>-before-1.0.10-cinematic}); nothing else in the file changes. A timeline that
 * is older than the last upgrade recorded in {@code cinematic.upgraded} was put back on purpose (undo) and stays.
 *
 * <p>A timeline staff changed is never replaced automatically. {@code /blackmarket setup cinematic apply}
 * replaces it on request (with the same backup), {@code undo} puts the backed-up timeline back.
 */
public final class CinematicUpgrade {
    /** The arena file whose timeline is the Secret Exchange cinematic. */
    public static final String HALL = "obsidian_exchange_v2";
    /** The version of the bundled cinematic. */
    public static final String VERSION = "1.0.11";
    static final String BACKUP_SUFFIX = "-before-" + VERSION + "-cinematic";
    /** Written with the new timeline: an automatic upgrade happens once, so an undo is not upgraded again. */
    static final String MARK = "cinematic.upgraded";

    /**
     * Fingerprints of timelines that earlier versions shipped, with the version: the Secret Exchange arena
     * (obsidian_exchange_v2) of 1.0.5 to 1.0.8 and of 1.0.9, and the auction.yml defaults of 1.0.3 to 1.0.9.
     * See CinematicUpgradeTest.
     */
    static final Map<String, String> OLD_HALL = Map.of("6c54997756c27f1b6faaecb4", "1.0.5", "0d54c206ba6bc12f53380101", "1.0.9",
            "bbd5393dbf5386d5afd34692", "1.0.10");
    static final Map<String, String> OLD_DEFAULT = Map.of("10f0a1b2a7aff6ae15822a5a", "1.0.3", "5168931e71637f3a417d21d4", "1.0.5",
            "005cc8ce8daa02fed1a10477", "1.0.9", "26e5b22533acb973b21bd735", "1.0.10");

    /** What happened; {@code message} is null when there is nothing to say. */
    public record Outcome(boolean changed, String message) {
    }

    private CinematicUpgrade() {
    }

    /** Which kind of timeline auction.yml holds. */
    public enum Kind { CURRENT_HALL, CURRENT_DEFAULT, OLD_HALL, OLD_DEFAULT, CUSTOM, EMPTY }

    public static Kind kind(List<Map<?, ?>> raw) {
        if (raw == null || raw.isEmpty()) {
            return Kind.EMPTY;
        }
        String fp = Timeline.parse(raw, new ArrayList<>()).fingerprint();
        if (fp.equals(bundledHallFingerprint())) {
            return Kind.CURRENT_HALL;
        }
        if (fp.equals(bundledDefaultFingerprint())) {
            return Kind.CURRENT_DEFAULT;
        }
        if (OLD_HALL.containsKey(fp)) {
            return Kind.OLD_HALL;
        }
        if (OLD_DEFAULT.containsKey(fp)) {
            return Kind.OLD_DEFAULT;
        }
        return Kind.CUSTOM;
    }

    /** The version that shipped this timeline, or null when it is not one of ours. */
    static String version(List<Map<?, ?>> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        String fp = Timeline.parse(raw, new ArrayList<>()).fingerprint();
        String v = OLD_HALL.get(fp);
        return v != null ? v : OLD_DEFAULT.get(fp);
    }

    /** Compares versions such as "1.0.9" and "1.0.10" by their numbers. */
    static int compare(String a, String b) {
        String[] x = a.split("\\.");
        String[] y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            int p = i < x.length ? number(x[i]) : 0;
            int q = i < y.length ? number(y[i]) : 0;
            if (p != q) {
                return Integer.compare(p, q);
            }
        }
        return 0;
    }

    private static int number(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Called on every (re)load: upgrades an unchanged old default, otherwise only reports. */
    public static Outcome automatic(BlackMarketPlugin plugin, Arena arena) {
        List<Map<?, ?>> raw = plugin.configs().auction().getMapList("cinematic.timeline");
        Kind kind = kind(raw);
        String mark = plugin.configs().auction().getString(MARK, null);
        String shipped = version(raw);
        if (mark != null && shipped != null && compare(shipped, mark) < 0) {
            return new Outcome(false, "the timeline of " + shipped + " was put back (/blackmarket setup cinematic undo) and is kept;"
                    + " /blackmarket setup cinematic apply switches to the " + VERSION + " one");
        }
        switch (kind) {
            case OLD_HALL -> {
                if (!hallCameras(arena)) {
                    return new Outcome(false, "auction.yml has the Secret Exchange timeline of " + shipped + ", but the hall's positions were"
                            + " changed, so it is kept. /blackmarket setup cinematic apply switches to the " + VERSION + " cinematic.");
                }
                return replace(plugin, bundledHall(), "the Secret Exchange cinematic of " + shipped + " was unchanged and is now the " + VERSION + " one");
            }
            case OLD_DEFAULT -> {
                return replace(plugin, bundledDefault(), "the default introduction of " + shipped + " was unchanged and is now the " + VERSION + " one");
            }
            case CUSTOM -> {
                return new Outcome(false, null);
            }
            default -> {
                return new Outcome(false, null);
            }
        }
    }

    /** {@code /blackmarket setup cinematic apply}: the bundled 1.0.9 cinematic for this arena, whatever is there now. */
    public static Outcome apply(BlackMarketPlugin plugin, Arena arena) {
        boolean hall = hallCameras(arena);
        List<Map<?, ?>> wanted = hall ? bundledHall() : bundledDefault();
        if (wanted.isEmpty()) {
            return new Outcome(false, "the bundled timeline could not be read");
        }
        Outcome o = replace(plugin, wanted, hall ? "the Secret Exchange cinematic of " + VERSION + " is now used"
                : "the " + VERSION + " default introduction is now used (this arena is not the bundled hall)");
        return o;
    }

    /** {@code /blackmarket setup cinematic undo}: the timeline of the newest backup this class made. */
    public static Outcome undo(BlackMarketPlugin plugin) {
        ConfigFile auction = plugin.configs().file("auction.yml");
        Path newest = newestBackup(auction.path());
        if (newest == null) {
            return new Outcome(false, "there is no backup of an earlier timeline (auction.yml.bak-*-before-*-cinematic)");
        }
        YamlConfiguration old = YamlConfiguration.loadConfiguration(newest.toFile());
        List<Map<?, ?>> timeline = old.getMapList("cinematic.timeline");
        if (timeline.isEmpty()) {
            return new Outcome(false, newest.getFileName() + " has no cinematic timeline");
        }
        try {
            auction.set("cinematic.timeline", timeline);
        } catch (ConfigFile.ConfigException e) {
            return new Outcome(false, e.getMessage());
        }
        return new Outcome(true, "the timeline from " + newest.getFileName() + " is back");
    }

    /** One line for staff: which timeline is used. */
    public static String status(BlackMarketPlugin plugin, Arena arena) {
        Kind kind = kind(plugin.configs().auction().getMapList("cinematic.timeline"));
        return switch (kind) {
            case CURRENT_HALL -> "the " + VERSION + " Secret Exchange cinematic";
            case CURRENT_DEFAULT -> "the " + VERSION + " default introduction";
            case OLD_HALL -> "the Secret Exchange cinematic of " + version(plugin.configs().auction().getMapList("cinematic.timeline"))
                    + (hallCameras(arena) ? "" : " (the hall's positions changed, so it was kept)");
            case OLD_DEFAULT -> "the default introduction of " + version(plugin.configs().auction().getMapList("cinematic.timeline"));
            case CUSTOM -> "a timeline of your own (kept as it is)";
            case EMPTY -> "no timeline";
        };
    }

    private static Outcome replace(BlackMarketPlugin plugin, List<Map<?, ?>> timeline, String what) {
        if (timeline.isEmpty()) {
            return new Outcome(false, null);
        }
        ConfigFile auction = plugin.configs().file("auction.yml");
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path backup = auction.path().resolveSibling("auction.yml.bak-" + stamp + BACKUP_SUFFIX);
        for (int n = 2; Files.exists(backup); n++) {
            backup = auction.path().resolveSibling("auction.yml.bak-" + stamp + "-" + n + BACKUP_SUFFIX);
        }
        try {
            if (Files.exists(auction.path())) {
                Files.copy(auction.path(), backup);
            }
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("cinematic.timeline", timeline);
            values.put(MARK, VERSION);
            auction.setAll(values);
        } catch (IOException | ConfigFile.ConfigException e) {
            return new Outcome(false, "the cinematic was not changed: " + e.getMessage());
        }
        return new Outcome(true, what + " (backup: " + backup.getFileName() + "; /blackmarket setup cinematic undo puts the old one back)");
    }

    private static Path newestBackup(Path auction) {
        Path dir = auction.getParent();
        if (dir == null || !Files.isDirectory(dir)) {
            return null;
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.filter(p -> {
                String n = p.getFileName().toString();
                return n.startsWith("auction.yml.bak-") && n.contains("-before-") && n.endsWith("-cinematic");
            }).max((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString())).orElse(null);
        } catch (IOException e) {
            return null;
        }
    }

    /** True when the arena's cameras are the bundled hall's (within a few centimetres). */
    static boolean hallCameras(Arena arena) {
        YamlConfiguration hall = resource("arenas/" + HALL + ".yml");
        if (hall == null || arena == null) {
            return false;
        }
        List<String> cams = hall.getStringList("arena.cameras");
        if (cams.isEmpty()) {
            return false;
        }
        // only what the new cinematic relies on: the camera positions it names, the stand and the auctioneer
        Set<Integer> used = new TreeSet<>();
        for (Map<?, ?> step : bundledHall()) {
            for (String key : List.of("camera", "via", "look")) {
                Object v = step.get(key);
                if (v != null && v.toString().trim().matches("\\d+")) {
                    used.add(Integer.parseInt(v.toString().trim()));
                }
            }
        }
        for (int n : used) {
            if (n < 1 || n > cams.size() || n > arena.cameras().size()) {
                return false;
            }
            if (!same(Arena.Point.parse(cams.get(n - 1)), arena.cameras().get(n - 1))) {
                return false;
            }
        }
        List<String> photographers = hall.getStringList("arena.photographers");
        if (photographers.size() != arena.photographers().size()) {
            return false;
        }
        for (int i = 0; i < photographers.size(); i++) {
            if (!same(Arena.Point.parse(photographers.get(i)), arena.photographers().get(i))) {
                return false;
            }
        }
        return same(Arena.Point.parse(hall.getString("arena.display", "")), arena.display())
                && same(Arena.Point.parse(hall.getString("arena.auctioneer", "")), arena.auctioneer())
                && hall.getStringList("arena.audience").size() == arena.audience().size();
    }

    private static boolean same(Arena.Point a, Arena.Point b) {
        if (a == null || b == null) {
            return false;
        }
        double dyaw = Math.abs(((a.yaw() - b.yaw()) % 360 + 540) % 360 - 180);
        return a.distanceSquared(b) <= 0.01 && dyaw <= 0.5 && Math.abs(a.pitch() - b.pitch()) <= 0.5;
    }

    static List<Map<?, ?>> bundledHall() {
        YamlConfiguration y = resource("arenas/" + HALL + ".yml");
        return y == null ? List.of() : y.getMapList("cinematic.timeline");
    }

    static List<Map<?, ?>> bundledDefault() {
        YamlConfiguration y = resource("auction.yml");
        return y == null ? List.of() : y.getMapList("cinematic.timeline");
    }

    static String bundledHallFingerprint() {
        return Timeline.parse(bundledHall(), new ArrayList<>()).fingerprint();
    }

    static String bundledDefaultFingerprint() {
        return Timeline.parse(bundledDefault(), new ArrayList<>()).fingerprint();
    }

    private static YamlConfiguration resource(String name) {
        try (InputStream in = CinematicUpgrade.class.getClassLoader().getResourceAsStream(name)) {
            if (in == null) {
                return null;
            }
            return YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return null;
        }
    }
}
