package com.cuffcl.blackmarket.quest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;

/** One quest from quests.yml. Nothing about quests is hardcoded; staff define the list. */
public record QuestDefinition(String id, String name, String description, Type type, Set<String> targets, int amount,
                              long reward, Period period, Material icon, String permission, boolean enabled,
                              int ratePerMinute) {

    public enum Period { DAILY, WEEKLY }

    public enum Type {
        /** Break naturally generated blocks. Targets: block materials. */
        MINE,
        /** Harvest fully grown crops. Targets: crop materials. */
        HARVEST,
        /** Catch something with a fishing rod. Targets: caught item materials. */
        FISH,
        /** Kill mobs. Targets: entity types. */
        KILL,
        /** Enter chunks not visited before in this period. */
        EXPLORE,
        /** Take part in a minigame. Targets: game ids. */
        MINIGAME_PLAY,
        /** Win a minigame. Targets: game ids. */
        MINIGAME_WIN,
        /** Find the Black Market merchant. */
        MARKET_FIND,
        /** Buy something at the Black Market. */
        MARKET_BUY,
        /** Progress is reported by another plugin or a Skript (server events). */
        CUSTOM
    }

    public boolean matches(String target) {
        return targets.isEmpty() || (target != null && targets.contains(target.toUpperCase(Locale.ROOT)));
    }

    public static List<QuestDefinition> load(ConfigurationSection root, List<String> problems) {
        List<QuestDefinition> list = new ArrayList<>();
        if (root == null) {
            return list;
        }
        for (String id : root.getKeys(false)) {
            ConfigurationSection q = root.getConfigurationSection(id);
            if (q == null) {
                continue;
            }
            if (!id.matches("[a-z0-9_]{1,40}")) {
                problems.add("quests.yml: quest id '" + id + "' must be lowercase letters, digits or _ (max 40)");
                continue;
            }
            Type type;
            Period period;
            try {
                type = Type.valueOf(q.getString("type", "").toUpperCase(Locale.ROOT));
                period = Period.valueOf(q.getString("period", "DAILY").toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                problems.add("quests.yml: quest '" + id + "' has an unknown type or period");
                continue;
            }
            int amount = q.getInt("amount", 1);
            long reward = q.getLong("reward", 0);
            if (amount < 1 || amount > 1_000_000 || reward < 0 || reward > 1_000_000) {
                problems.add("quests.yml: quest '" + id + "' needs amount 1..1000000 and reward 0..1000000");
                continue;
            }
            Set<String> targets = new HashSet<>();
            for (String t : q.getStringList("targets")) {
                targets.add(t.toUpperCase(Locale.ROOT));
            }
            Material icon = Material.matchMaterial(q.getString("icon", "PAPER"));
            list.add(new QuestDefinition(id, q.getString("name", id), q.getString("description", ""), type, Set.copyOf(targets), amount,
                    reward, period, icon == null || !icon.isItem() ? Material.PAPER : icon, q.getString("permission", ""),
                    q.getBoolean("enabled", true), Math.max(0, q.getInt("max-progress-per-minute", 0))));
        }
        return list;
    }
}
