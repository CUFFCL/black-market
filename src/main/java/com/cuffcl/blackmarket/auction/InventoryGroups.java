package com.cuffcl.blackmarket.auction;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * What Multiverse-Inventories will do when a player goes to the auction world: read from its own
 * {@code groups.yml} (the file it keeps its world groups in), not from guessed API calls. When the file
 * cannot be read, the state is UNVERIFIED and joining fails closed unless staff explicitly trust it.
 *
 * <p>The Black Market itself never reads, changes, saves or restores an inventory.
 */
public final class InventoryGroups {
    public enum State { NOT_INSTALLED, VERIFIED, UNVERIFIED }

    private final State state;
    private final Map<String, List<String>> groups;
    private final String detail;

    private InventoryGroups(State state, Map<String, List<String>> groups, String detail) {
        this.state = state;
        this.groups = groups;
        this.detail = detail;
    }

    public static InventoryGroups none() {
        return new InventoryGroups(State.NOT_INSTALLED, Map.of(), "Multiverse-Inventories is not installed: every world shares one inventory");
    }

    /** Reads the groups of an installed Multiverse-Inventories from its data folder. */
    public static InventoryGroups read(File dataFolder) {
        File file = new File(dataFolder, "groups.yml");
        if (!file.isFile()) {
            return new InventoryGroups(State.UNVERIFIED, Map.of(), "Multiverse-Inventories is installed, but " + file + " was not found");
        }
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.load(file);
        } catch (Exception e) {
            return new InventoryGroups(State.UNVERIFIED, Map.of(), "Multiverse-Inventories groups.yml could not be read: " + e.getMessage());
        }
        ConfigurationSection section = yaml.getConfigurationSection("groups");
        if (section == null) {
            return new InventoryGroups(State.UNVERIFIED, Map.of(), "Multiverse-Inventories groups.yml has no 'groups' section");
        }
        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (String name : section.getKeys(false)) {
            List<String> worlds = new ArrayList<>();
            for (String w : section.getStringList(name + ".worlds")) {
                worlds.add(w.toLowerCase(Locale.ROOT));
            }
            groups.put(name, List.copyOf(worlds));
        }
        return new InventoryGroups(State.VERIFIED, Map.copyOf(groups), "Multiverse-Inventories groups read: " + groups.keySet());
    }

    public State state() {
        return state;
    }

    public String detail() {
        return detail;
    }

    /** The group of a world, or null when the world is in no group (it then has its own inventory). */
    public String groupOf(String world) {
        String w = world.toLowerCase(Locale.ROOT);
        for (Map.Entry<String, List<String>> e : groups.entrySet()) {
            if (e.getValue().contains(w)) {
                return e.getKey();
            }
        }
        return null;
    }

    /** Whether two worlds share one inventory. */
    public boolean shared(String a, String b) {
        if (state == State.NOT_INSTALLED || a.equalsIgnoreCase(b)) {
            return true;
        }
        String ga = groupOf(a);
        return ga != null && ga.equals(groupOf(b));
    }
}
