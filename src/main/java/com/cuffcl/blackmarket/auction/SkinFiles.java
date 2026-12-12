package com.cuffcl.blackmarket.auction;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

/**
 * The bundled auction skins (original artwork made for this plugin, free to use and change on this
 * server) are copied once into FancyNpcs' skin folder ({@code plugins/FancyNpcs/skins/blackmarket/}),
 * off the server thread, so FancyNpcs can load them by file name. An existing file is never overwritten,
 * so staff can replace a skin with their own. FancyNpcs uploads and caches the skin itself; nothing is
 * downloaded by the Black Market.
 */
public final class SkinFiles {
    public static final List<String> SKINS = skins();

    /** The auction NPCs and, since 1.0.12, the merchant's regional looks (three per theme). */
    private static List<String> skins() {
        List<String> out = new ArrayList<>(List.of("auctioneer", "photographer", "guard", "guest", "assistant"));
        for (String theme : List.of("default", "northern", "desert", "europe", "east_asia", "south_asia", "steppe", "tropical", "savanna",
                "north_america", "latin_america", "oceania")) {
            for (int i = 1; i <= 3; i++) {
                out.add("merchant_" + theme + "_" + i);
            }
        }
        return List.copyOf(out);
    }

    private SkinFiles() {
    }

    public static void install(Plugin plugin) {
        Plugin fancy = Bukkit.getPluginManager().getPlugin("FancyNpcs");
        if (fancy == null) {
            return;
        }
        Path folder = fancy.getDataFolder().toPath().resolve("skins").resolve("blackmarket");
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            int copied = 0;
            try {
                Files.createDirectories(folder);
                for (String name : SKINS) {
                    Path target = folder.resolve(name + ".png");
                    if (Files.exists(target)) {
                        continue;
                    }
                    try (InputStream in = plugin.getResource("skins/" + name + ".png")) {
                        if (in != null) {
                            Files.copy(in, target);
                            copied++;
                        }
                    }
                }
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Black Market skins could not be copied to " + folder + "; NPCs use the default skin", e);
                return;
            }
            if (copied > 0) {
                plugin.getLogger().info("Copied " + copied + " Black Market skins to " + folder);
            }
        });
    }
}
