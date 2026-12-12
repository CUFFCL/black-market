package com.cuffcl.blackmarket.placeholder;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.util.Text;
import java.util.UUID;

/** The values behind {@code %blackmarket_<key>%}. No PlaceholderAPI types, so it also works without it. */
public final class Placeholders {
    private Placeholders() {
    }

    /** Returns null for an unknown key. Never touches the database. */
    public static String resolve(BlackMarketPlugin plugin, UUID player, String key) {
        long now = plugin.time().now();
        MarketEvent event = plugin.market().active() ? plugin.market().current() : null;
        switch (key) {
            case "active":
                return event != null ? "yes" : "no";
            case "state":
                return plugin.market().state().name();
            case "time_remaining":
                return event == null ? "-" : Text.duration(event.remainingSeconds(now));
            case "time_remaining_seconds":
                return event == null ? "0" : Long.toString(event.remainingSeconds(now));
            case "next_spawn": {
                long next = plugin.market().nextSpawnAt();
                return next <= 0 ? "-" : Text.duration(Math.max(0, (next - now) / 1000));
            }
            case "next_spawn_seconds": {
                long next = plugin.market().nextSpawnAt();
                return next <= 0 ? "-1" : Long.toString(Math.max(0, (next - now) / 1000));
            }
            case "search_radius":
                return event == null ? "0" : Long.toString(Math.round(event.plan().zone(event.phase()).circle().radius()));
            case "zone_phase":
                return event == null ? "0" : Integer.toString(event.phase() + 1);
            case "zone_phases":
                return event == null ? "0" : Integer.toString(event.plan().size());
            case "currency":
                return plugin.messages().currency();
            default:
                break;
        }
        if (player == null) {
            return key.startsWith("balance") || key.startsWith("quests") ? "0" : null;
        }
        return switch (key) {
            case "balance" -> Long.toString(plugin.money().cached(player));
            case "balance_formatted" -> Text.number(plugin.money().cached(player));
            case "quests_completed" -> Integer.toString(plugin.quests().completedCount(player));
            case "quests_claimable" -> Integer.toString(plugin.quests().claimableCount(player));
            case "found" -> plugin.market().hasDiscovered(player) ? "yes" : "no";
            default -> null;
        };
    }
}
