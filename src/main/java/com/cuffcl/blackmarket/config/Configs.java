package com.cuffcl.blackmarket.config;

import com.cuffcl.blackmarket.config.ConfigFile.ConfigException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.bukkit.configuration.file.YamlConfiguration;

/** All configuration files of the plugin. */
public final class Configs {
    public static final List<String> NAMES = List.of("config.yml", "messages.yml", "shop.yml", "quests.yml",
            "rewards.yml", "integrations.yml", "map.yml", "events.yml", "auction.yml", "rarity.yml", "themes.yml");

    private final Map<String, ConfigFile> files = new LinkedHashMap<>();

    public Configs(Path dataDir, Function<String, InputStream> resources) {
        for (String name : NAMES) {
            files.put(name, new ConfigFile(name, dataDir.resolve(name), () -> resources.apply(name)));
        }
    }

    /** Loads every file. Files that fail keep their previous content; the problems are returned. */
    public List<String> loadAll() {
        List<String> problems = new ArrayList<>();
        for (ConfigFile file : files.values()) {
            try {
                file.load();
            } catch (ConfigException e) {
                problems.add(e.getMessage());
            }
        }
        return problems;
    }

    public ConfigFile file(String name) {
        ConfigFile f = files.get(name);
        if (f == null) {
            throw new IllegalArgumentException("unknown config file " + name);
        }
        return f;
    }

    public YamlConfiguration main() {
        return file("config.yml").yaml();
    }

    public YamlConfiguration messages() {
        return file("messages.yml").yaml();
    }

    public YamlConfiguration shop() {
        return file("shop.yml").yaml();
    }

    public YamlConfiguration quests() {
        return file("quests.yml").yaml();
    }

    public YamlConfiguration rewards() {
        return file("rewards.yml").yaml();
    }

    public YamlConfiguration integrations() {
        return file("integrations.yml").yaml();
    }

    public YamlConfiguration map() {
        return file("map.yml").yaml();
    }

    /** Market tiers, first finder rewards, the Mythic arrival and effect budgets (1.0.3). */
    public YamlConfiguration events() {
        return file("events.yml").yaml();
    }

    /** Automatic rarity suggestions of the item manager (1.0.11). */
    public YamlConfiguration rarity() {
        return file("rarity.yml").yaml();
    }

    public YamlConfiguration themes() {
        return file("themes.yml").yaml();
    }

        /** The auction, its arena and its cinematic (1.0.3). */
    public YamlConfiguration auction() {
        return file("auction.yml").yaml();
    }
}
