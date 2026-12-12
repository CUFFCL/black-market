package com.cuffcl.blackmarket.placeholder;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import java.util.Locale;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

/**
 * PlaceholderAPI expansion {@code %blackmarket_...%}. Every value comes from memory, so placeholders
 * are safe to use in scoreboards and tab lists. Only loaded when PlaceholderAPI is installed.
 */
public final class BlackMarketExpansion extends PlaceholderExpansion {
    private final BlackMarketPlugin plugin;

    public BlackMarketExpansion(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getIdentifier() {
        return "blackmarket";
    }

    @Override
    public String getAuthor() {
        return "CUFFCL";
    }

    @Override
    public String getVersion() {
        return plugin.getPluginMeta().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        return Placeholders.resolve(plugin, player == null ? null : player.getUniqueId(), params.toLowerCase(Locale.ROOT));
    }
}
