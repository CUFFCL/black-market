package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.util.Text;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** The boss bar over the audience while a lot is open: highest bid, the next minimum and the time left. */
final class AuctionHud {

    private final BlackMarketPlugin plugin;
    private BossBar bar;
    /** The longest time left seen for this lot, so the bar starts full and only ever shrinks. */
    private long total;
    private Component lastText;

    AuctionHud(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    boolean visible() {
        return bar != null;
    }

    void show(Iterable<Player> viewers, AuctionStore.Lot lot, Component itemName, long totalMs, long now) {
        hide();
        total = Math.max(1000, totalMs);
        bar = BossBar.bossBar(Component.empty(), 1f, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS);
        lastText = null;
        update(lot, itemName, now);
        for (Player p : viewers) {
            p.showBossBar(bar);
        }
    }

    void update(AuctionStore.Lot lot, Component itemName, long now) {
        if (bar == null) {
            return;
        }
        long left = Math.max(0, lot.endsAt() - now);
        long minimum = lot.highBidder() == null ? lot.startPrice() : lot.highBid() + Math.max(1, lot.increment());
        String time = Text.duration((left + 999) / 1000);
        Component text = lot.highBidder() == null
                ? plugin.messages().get("auction.hud-none", "item", itemName, "price", plugin.messages().money(lot.startPrice()), "time", time)
                : plugin.messages().get("auction.hud", "item", itemName, "bid", plugin.messages().money(lot.highBid()),
                        "minimum", plugin.messages().money(minimum), "time", time);
        if (!text.equals(lastText)) {
            bar.name(text);
            lastText = text;
        }
        total = Math.max(total, left);
        bar.progress(Math.max(0f, Math.min(1f, (float) left / total)));
        bar.color(left <= 10_000 ? BossBar.Color.RED : BossBar.Color.PURPLE);
    }

    void showTo(Player p) {
        if (bar != null) {
            p.showBossBar(bar);
        }
    }

    void hideFrom(Player p) {
        if (bar != null) {
            p.hideBossBar(bar);
        }
    }

    void hide() {
        if (bar == null) {
            return;
        }
        BossBar old = bar;
        bar = null;
        for (Player p : Bukkit.getOnlinePlayers()) {
            p.hideBossBar(old);
        }
    }
}
