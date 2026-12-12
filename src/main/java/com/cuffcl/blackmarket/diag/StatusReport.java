package com.cuffcl.blackmarket.diag;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.tier.MarketTier;
import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The status lines of /blackmarket admin status and the diagnostics menu. */
public final class StatusReport {

    private StatusReport() {
    }

    public static List<String> lines(BlackMarketPlugin plugin) {
        List<String> lines = new ArrayList<>();
        long now = plugin.time().now();
        lines.add("<gray>State: <white>" + plugin.market().state());
        MarketEvent e = plugin.market().current();
        if (e != null) {
            lines.add("<gray>Market: <white>" + e.id() + "<gray>, zone <white>" + (e.phase() + 1) + "/" + e.plan().size() + "<gray>, closes in <white>"
                    + Text.duration(e.remainingSeconds(now)));
        } else if (plugin.market().nextSpawnAt() > 0) {
            lines.add("<gray>Next market in: <white>" + Text.duration((plugin.market().nextSpawnAt() - now) / 1000));
        }
        lines.add("<gray>Markets opened since start: <white>" + plugin.market().spawnedCount());
        if (plugin.market().lastFailure() != null) {
            lines.add("<gray>Last problem (" + Text.duration((now - plugin.market().lastFailureAt()) / 1000) + " ago): <red>"
                    + clean(plugin.market().lastFailure()));
        }
        if (plugin.finder().last() != null) {
            lines.add("<gray>Last search: <white>" + clean(plugin.finder().last().summary()));
        }
        lines.add("<gray>Loop (once a second): <white>" + plugin.loopTiming());
        lines.add("<gray>Database: <white>" + plugin.database().operations() + " ops, " + String.format(Locale.ROOT, "%.2f ms avg, %.1f ms max",
                plugin.database().averageMillis(), plugin.database().slowestMillis()) + ", queue " + plugin.database().queued() + ", errors " + plugin.database().failures());
        lines.add("<gray>Map: <white>" + clean(plugin.map().describe()) + "<gray>, updates sent <white>" + plugin.map().publishes()
                + (plugin.map().lastError() == null ? "" : "<gray>, last problem <red>" + clean(plugin.map().lastError())));
        lines.add("<gray>Merchant: <white>" + plugin.presenter().bodyKind() + "<gray>, hologram: <white>" + plugin.presenter().labelKind()
                + "<gray>, decorations: <white>" + plugin.presenter().entityCount());
        lines.add("<gray>Merchant looks: <white>" + (plugin.merchantThemes().enabled() ? "by region" : "off (" + plugin.merchantThemes().fallback().name() + ")")
                + (plugin.merchantThemes().override().isEmpty() ? "" : "<gray>, test look <white>" + plugin.merchantThemes().override()) + "<gray>, Earth map <white>"
                + (plugin.merchantThemes().earth().usable() ? "set" : "not set") + "<gray>, own regions <white>" + plugin.merchantThemes().regions().size()
                + (plugin.presenter().theme() == null ? "" : "<gray>; now <white>" + plugin.presenter().theme().theme().name() + " <gray>(" + clean(plugin.presenter().theme().reason()) + ")"));
        lines.add("<gray>Shop: <white>" + plugin.shop().catalogue().size() + " items, " + plugin.shop().purchases() + " bought, " + plugin.shop().refused() + " refused");
        // market tiers: the real chance after the fallback, and every tier that cannot keep its promise now
        Map<String, Double> effective = plugin.tiers().effective(t -> plugin.shop().canOffer(t));
        StringBuilder tierLine = new StringBuilder("<gray>Market tiers (effective): <white>");
        for (MarketTier t : plugin.tiers().all()) {
            if (t.enabled()) {
                tierLine.append(t.id()).append(' ').append(String.format(Locale.ROOT, "%.1f%%", effective.getOrDefault(t.id(), 0.0) * 100)).append("  ");
                if (!plugin.shop().canOffer(t)) {
                    lines.add("<gray>Tier <white>" + t.id() + "<gray>: <yellow>no " + (t.required() == null ? "" : t.required().display() + " ")
                            + "item in stock<gray>, a draw becomes <white>" + plugin.tiers().resolve(t, x -> plugin.shop().canOffer(x)).tier().id());
                }
            }
        }
        lines.add(tierLine.toString().trim());
        if (plugin.items() != null) {
            lines.add("<gray>" + clean(plugin.items().diagnostics()));
        }
        lines.add("<gray>Announcements: <white>" + plugin.announcer().sent() + " sent, " + plugin.announcer().suppressed() + " held back, " + plugin.announcer().queued()
                + " waiting");
        lines.add("<gray>Minigame rewards: <white>" + plugin.minigames().rewardedCount() + " paid, " + plugin.minigames().duplicateCount() + " duplicates refused");
        lines.add("<gray>Teleports blocked: <white>" + plugin.teleportGuard().blocked() + "<gray>, buyer reveals: <white>" + plugin.buyerReveal().reveals());
        return lines;
    }

    private static String clean(String s) {
        String out = s.replace("<", "(").replace(">", ")").replace("\n", " ");
        return out.length() > 160 ? out.substring(0, 160) + "..." : out;
    }
}
