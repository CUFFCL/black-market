package com.cuffcl.blackmarket.config;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.function.Supplier;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * One YAML file with bundled defaults.
 *
 * <p>The file on disk is the single source of truth. Values missing from it fall back to the bundled
 * defaults without rewriting the file. In-game changes go through {@link #set}: if the file was edited
 * by hand since it was loaded, it is re-read first, so a GUI change never overwrites a manual edit, and
 * a file that no longer parses is never overwritten at all.
 */
public final class ConfigFile {
    private final String name;
    private final Path path;
    private final Supplier<InputStream> defaults;
    private YamlConfiguration yaml = new YamlConfiguration();
    private long stampModified = -1;
    private long stampSize = -1;

    public ConfigFile(String name, Path path, Supplier<InputStream> defaults) {
        this.name = name;
        this.path = path;
        this.defaults = defaults;
    }

    public String name() {
        return name;
    }

    public Path path() {
        return path;
    }

    public YamlConfiguration yaml() {
        return yaml;
    }

    /** Loads the file, creating it from the defaults when missing. */
    public void load() throws ConfigException {
        try {
            if (!Files.exists(path)) {
                Files.createDirectories(path.getParent());
                try (InputStream in = defaults.get()) {
                    if (in != null) {
                        Files.copy(in, path);
                    } else {
                        Files.createFile(path);
                    }
                }
            }
            YamlConfiguration loaded = new YamlConfiguration();
            loaded.loadFromString(Files.readString(path, StandardCharsets.UTF_8));
            try (InputStream in = defaults.get()) {
                if (in != null) {
                    loaded.setDefaults(YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8)));
                }
            }
            loaded.options().copyDefaults(false);
            this.yaml = loaded;
            stamp();
        } catch (IOException e) {
            throw new ConfigException(name + " could not be read: " + e.getMessage(), e);
        } catch (InvalidConfigurationException e) {
            throw new ConfigException(name + " is not valid YAML: " + firstLine(e.getMessage()), e);
        }
    }

    /** True when the file on disk differs from what was loaded or last saved. */
    public boolean changedOnDisk() {
        try {
            return !Files.exists(path) || Files.getLastModifiedTime(path).toMillis() != stampModified
                    || Files.size(path) != stampSize;
        } catch (IOException e) {
            return true;
        }
    }

    /** Sets one value and saves. Manual edits made since the last load are kept. */
    public void set(String key, Object value) throws ConfigException {
        if (changedOnDisk()) {
            load();
        }
        yaml.set(key, value);
        save();
    }

    /** Sets several values and saves once. A Map becomes a section. Manual edits since the last load are kept. */
    public void setAll(Map<String, Object> values) throws ConfigException {
        if (changedOnDisk()) {
            load();
        }
        for (Map.Entry<String, Object> e : values.entrySet()) {
            if (e.getValue() instanceof Map<?, ?> m) {
                yaml.set(e.getKey(), null);
                yaml.createSection(e.getKey(), m);
            } else {
                yaml.set(e.getKey(), e.getValue());
            }
        }
        save();
    }

    public void save() throws ConfigException {
        try {
            Files.createDirectories(path.getParent());
            Path tmp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(tmp, yaml.saveToString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            stamp();
        } catch (IOException e) {
            throw new ConfigException(name + " could not be saved: " + e.getMessage(), e);
        }
    }

    private void stamp() throws IOException {
        stampModified = Files.getLastModifiedTime(path).toMillis();
        stampSize = Files.size(path);
    }

    private static String firstLine(String s) {
        if (s == null) {
            return "unknown error";
        }
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }

    public static final class ConfigException extends Exception {
        private static final long serialVersionUID = 1L;

        public ConfigException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
