package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.util.Chunks;
import java.io.File;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

/**
 * {@code /blackmarket setup repair}: puts the expected blocks back on chair positions whose block is neither
 * the chair nor its hidden state (a room changed after it was imported). Only those positions are touched,
 * nothing else in the world.
 *
 * <ul>
 *   <li>{@code repair}: lists every such position with the block found there and the block it would get.
 *       Changes nothing.</li>
 *   <li>{@code repair confirm}: first writes every found block state to
 *       {@code plugins/BlackMarket/repairs/seating-<world>-<time>.yml}, then sets the expected blocks
 *       (without block physics). A position where somebody stands is left alone and reported.</li>
 *   <li>{@code repair undo}: puts the blocks of the newest backup of that world back, where the repair's
 *       block is still in place.</li>
 * </ul>
 * Refused while an auction or a cinematic test runs. Chunks are loaded asynchronously first.
 */
public final class SeatingRepair {
    private SeatingRepair() {
    }

    public static File folder(File dataFolder) {
        return new File(dataFolder, "repairs");
    }

    /** Loads and holds the chunks of every chair position, runs {@code work} on the main thread, then lets them go. */
    static <T> CompletableFuture<T> withChunks(Plugin plugin, World world, Seating seating, Executor main,
                                               Supplier<T> work) {
        Set<Long> keys = seating.chunks();
        CompletableFuture<T> out = new CompletableFuture<>();
        Chunks.hold(plugin, world, keys).whenComplete((v, e) -> main.execute(() -> {
            try {
                out.complete(work.get());
            } catch (RuntimeException failure) {
                out.completeExceptionally(failure);
            } finally {
                Chunks.release(plugin, world, keys);
            }
        }));
        return out;
    }

    /** The lines of the preview (nothing is changed). */
    static List<String> preview(World world, Seating seating) {
        List<Seating.Mismatch> wrong = seating.mismatches(world);
        List<String> lines = new ArrayList<>();
        if (wrong.isEmpty()) {
            lines.add("Every chair position in '" + world.getName() + "' holds its chair or its hidden block. Nothing to repair.");
            return lines;
        }
        lines.add(wrong.size() + " chair position(s) in '" + world.getName() + "' differ from the arena file:");
        for (Seating.Mismatch m : wrong) {
            lines.add(m.describe() + " -> " + Seating.state(seating.expected(m)) + " (" + seating.groups().get(m.group()).name() + ")");
        }
        lines.add("Nothing was changed. /blackmarket setup repair confirm saves these blocks to a backup file and puts the expected"
                + " blocks back; /blackmarket setup repair undo restores the backup.");
        return lines;
    }

    /** Backs up and repairs. */
    static List<String> apply(World world, Seating seating, File dataFolder) {
        List<Seating.Mismatch> wrong = seating.mismatches(world);
        List<String> lines = new ArrayList<>();
        if (wrong.isEmpty()) {
            lines.add("Every chair position in '" + world.getName() + "' is already right. Nothing was changed.");
            return lines;
        }
        YamlConfiguration backup = new YamlConfiguration();
        backup.set("world", world.getName());
        backup.set("made", LocalDateTime.now().toString());
        List<String> saved = new ArrayList<>();
        List<Seating.Mismatch> todo = new ArrayList<>();
        int skipped = 0;
        for (Seating.Mismatch m : wrong) {
            Seating.Change c = m.change();
            if (Seating.occupied(world, c.x(), c.y(), c.z())) {
                skipped++;
                lines.add("Left alone (somebody is there): " + m.describe());
                continue;
            }
            saved.add(c.x() + " " + c.y() + " " + c.z() + " " + Seating.state(m.found()) + " | " + Seating.state(seating.expected(m)));
            todo.add(m);
        }
        if (todo.isEmpty()) {
            lines.add("Nothing was changed.");
            return lines;
        }
        backup.set("blocks", saved);
        File dir = folder(dataFolder);
        File file = new File(dir, "seating-" + safe(world.getName()) + "-"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS")) + ".yml");
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("cannot create " + dir);
            }
            backup.save(file);
        } catch (IOException e) {
            lines.add("The backup could not be written (" + e.getMessage() + "); nothing was changed.");
            return lines;
        }
        for (Seating.Mismatch m : todo) {
            Seating.Change c = m.change();
            world.getBlockAt(c.x(), c.y(), c.z()).setBlockData(seating.expected(m), false);
        }
        lines.add("Repaired " + todo.size() + " chair position(s)" + (skipped > 0 ? " (" + skipped + " left alone)" : "")
                + ". The old blocks are in repairs/" + file.getName() + "; /blackmarket setup repair undo puts them back.");
        return lines;
    }

    /** Restores the newest backup of this world. */
    static List<String> undo(World world, File dataFolder) {
        List<String> lines = new ArrayList<>();
        File newest = newest(dataFolder, world.getName());
        if (newest == null) {
            lines.add("No repair backup for '" + world.getName() + "' in repairs/.");
            return lines;
        }
        YamlConfiguration backup = YamlConfiguration.loadConfiguration(newest);
        int restored = 0;
        int kept = 0;
        for (String line : backup.getStringList("blocks")) {
            int bar = line.indexOf('|');
            String[] head = (bar < 0 ? line : line.substring(0, bar)).trim().split("\\s+", 4);
            if (head.length < 4 || bar < 0) {
                continue;
            }
            try {
                int x = Integer.parseInt(head[0]);
                int y = Integer.parseInt(head[1]);
                int z = Integer.parseInt(head[2]);
                BlockData old = Bukkit.createBlockData(head[3].trim());
                BlockData put = Bukkit.createBlockData(line.substring(bar + 1).trim());
                Block b = world.getBlockAt(x, y, z);
                if (!b.getBlockData().matches(put) || Seating.occupied(world, x, y, z)) {
                    kept++;
                    continue;
                }
                b.setBlockData(old, false);
                restored++;
            } catch (IllegalArgumentException e) {
                kept++;
            }
        }
        File done = new File(newest.getParentFile(), newest.getName().replace(".yml", ".undone.yml"));
        if (!newest.renameTo(done)) {
            lines.add("Note: " + newest.getName() + " could not be renamed; a second undo would use it again.");
        }
        lines.add("Put back " + restored + " block(s) from " + newest.getName() + (kept > 0 ? "; " + kept
                + " left as they are (changed since the repair, or somebody is there)" : "") + ".");
        return lines;
    }

    static File newest(File dataFolder, String world) {
        File[] files = folder(dataFolder).listFiles((d, n) -> n.startsWith("seating-" + safe(world) + "-") && n.endsWith(".yml")
                && !n.endsWith(".undone.yml"));
        File best = null;
        if (files != null) {
            for (File f : files) {
                if (best == null || f.getName().compareTo(best.getName()) > 0) {
                    best = f;
                }
            }
        }
        return best;
    }

    private static String safe(String name) {
        return name.replaceAll("[^A-Za-z0-9_.-]", "_");
    }
}
