package com.cuffcl.blackmarket.integration;

import com.cuffcl.blackmarket.location.ConfiguredProtection;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.protection.ApplicableRegionSet;
import com.sk89q.worldguard.protection.flags.Flag;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.managers.RegionManager;
import com.sk89q.worldguard.protection.regions.ProtectedCuboidRegion;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;

/**
 * WorldGuard regions. By default any region overlapping the footprint blocks the market (the
 * {@code __global__} region does not count). Staff can whitelist regions, and can add flag rules: a
 * named flag with a given state blocks the position. Flag names are looked up in WorldGuard's own
 * registry at runtime, so a flag added by another plugin (for example a claim flag) can be used
 * without this plugin guessing how it behaves. Only loaded when WorldGuard is installed.
 */
public final class WorldGuardProtection implements ConfiguredProtection {
    private record FlagRule(String name, StateFlag flag, StateFlag.State blockedState) {
    }

    private boolean denyAnyRegion = true;
    private Set<String> allowedRegions = Set.of();
    private List<FlagRule> flagRules = List.of();
    private List<String> unknownFlags = List.of();

    @Override
    public void configure(ConfigurationSection c) {
        if (c == null) {
            return;
        }
        denyAnyRegion = c.getBoolean("deny-any-region", true);
        Set<String> allowed = new HashSet<>();
        for (String id : c.getStringList("allowed-regions")) {
            allowed.add(id.toLowerCase(Locale.ROOT));
        }
        allowedRegions = allowed;
        List<FlagRule> rules = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        for (Map<?, ?> raw : c.getMapList("deny-flags")) {
            String name = String.valueOf(raw.get("flag"));
            String state = String.valueOf(raw.get("state")).toUpperCase(Locale.ROOT);
            Flag<?> flag = WorldGuard.getInstance().getFlagRegistry().get(name);
            if (flag instanceof StateFlag stateFlag && (state.equals("ALLOW") || state.equals("DENY"))) {
                rules.add(new FlagRule(name, stateFlag, StateFlag.State.valueOf(state)));
            } else {
                unknown.add(name);
            }
        }
        flagRules = rules;
        unknownFlags = unknown;
    }

    /** Configured flag names that WorldGuard does not know as state flags. Shown in the integration status. */
    @Override
    public List<String> warnings() {
        List<String> out = new ArrayList<>();
        for (String name : unknownFlags) {
            out.add("WorldGuard has no state flag called '" + name + "' (integrations.yml worldguard.deny-flags)");
        }
        return out;
    }

    @Override
    public String name() {
        return "WorldGuard";
    }

    @Override
    public String deny(World world, int minX, int minZ, int maxX, int maxZ) {
        RegionManager manager = WorldGuard.getInstance().getPlatform().getRegionContainer().get(BukkitAdapter.adapt(world));
        if (manager == null) {
            return null;
        }
        ProtectedCuboidRegion probe = new ProtectedCuboidRegion("blackmarket_probe", true,
                BlockVector3.at(minX, world.getMinHeight(), minZ), BlockVector3.at(maxX, world.getMaxHeight() - 1, maxZ));
        ApplicableRegionSet set = manager.getApplicableRegions(probe);
        boolean anyBlocking = false;
        for (ProtectedRegion region : set) {
            if (region.getId().equals(ProtectedRegion.GLOBAL_REGION)) {
                continue;
            }
            if (!allowedRegions.contains(region.getId().toLowerCase(Locale.ROOT))) {
                anyBlocking = true;
                if (denyAnyRegion) {
                    return "WorldGuard region '" + region.getId() + "'";
                }
            }
        }
        for (FlagRule rule : flagRules) {
            StateFlag.State state = set.queryState(null, rule.flag());
            if (state == rule.blockedState()) {
                return "WorldGuard flag " + rule.name() + "=" + state;
            }
        }
        // anyBlocking without deny-any-region: regions are tolerated unless a flag rule matched
        return anyBlocking && denyAnyRegion ? "WorldGuard region" : null;
    }
}
