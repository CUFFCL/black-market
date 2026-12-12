package com.cuffcl.blackmarket.reward;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.announce.AnnouncementQueue.Priority;
import com.cuffcl.blackmarket.api.event.BlackMarketFirstFinderRewardEvent;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.market.EventStore;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.tier.MarketTier;
import com.cuffcl.blackmarket.util.Text;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * First Finder Rewards: the first player to physically reach a market gets the configured reward once.
 *
 * <p>Who is first is decided by the database ({@link FinderStore#claim}), not by memory, so two
 * discoveries in the same moment, a restart or a repeated event can never pay twice. Staff who looked up
 * the merchant's real position, players with {@code blackmarket.firstfinder.exempt} and (by default)
 * markets that staff placed by hand never take the reward.
 */
public final class FirstFinderService {
    public static final String KIND = "first-finder";
    public static final String EXEMPT_PERMISSION = "blackmarket.firstfinder.exempt";

    private final BlackMarketPlugin plugin;
    private final Set<UUID> revealed = new HashSet<>();
    private String revealedEvent;
    private long paid;

    public FirstFinderService(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    private ConfigurationSection cfg() {
        YamlConfiguration events = plugin.configs().events();
        ConfigurationSection c = events.getConfigurationSection("first-finder");
        return c == null ? events.createSection("first-finder") : c;
    }

    public boolean enabled() {
        return cfg().getBoolean("enabled", true);
    }

    /** Staff looked up the real position of this market: they can no longer be its first finder. */
    public void revealedTo(String eventId, UUID player) {
        if (!eventId.equals(revealedEvent)) {
            revealed.clear();
            revealedEvent = eventId;
        }
        revealed.add(player);
    }

    /** Whether this player may become the market's first finder (and take its reward). */
    public boolean eligible(Player player, MarketEvent event) {
        if (player.hasPermission(EXEMPT_PERMISSION)) {
            return false;
        }
        return !(event.id().equals(revealedEvent) && revealed.contains(player.getUniqueId()));
    }

    /** Money of a tier (a tier value overrides the general one). */
    public long money(String tier) {
        ConfigurationSection c = cfg();
        String path = "tiers." + tier + ".money";
        return Math.max(0, Math.min(1_000_000_000L, c.contains(path) ? c.getLong(path) : c.getLong("money", 25)));
    }

    public List<String> commands(String tier) {
        ConfigurationSection c = cfg();
        String path = "tiers." + tier + ".commands";
        return c.isList(path) ? c.getStringList(path) : c.getStringList("commands");
    }

    /**
     * Pays the first-finder reward, at most once per market. Completes with the claim (on the main
     * thread), or null when nothing was attempted.
     */
    public CompletableFuture<FinderStore.Claim> reward(Player player, MarketEvent event, MarketTier tier) {
        String eventId = event.id();
        UUID uuid = player.getUniqueId();
        long now = plugin.time().now();
        boolean active = enabled() && (!event.staffPlaced() || cfg().getBoolean("staff-placed-markets", false));
        if (!active) {
            // no reward: only remember who found it first
            plugin.database().submit(c -> {
                EventStore.discovered(c, eventId, uuid);
                return null;
            });
            return CompletableFuture.completedFuture(null);
        }
        BlackMarketFirstFinderRewardEvent call = new BlackMarketFirstFinderRewardEvent(eventId, player, tier.id(), money(tier.id()));
        Bukkit.getPluginManager().callEvent(call);
        long money = call.isCancelled() ? 0 : call.getMoney();
        List<String> commands = call.isCancelled() ? List.of() : commands(tier.id());
        boolean withItems = !call.isCancelled();
        int dailyLimit = Math.max(0, cfg().getInt("daily-limit", 3));
        long cooldown = Math.round(Math.max(0, cfg().getDouble("cooldown-minutes", 0)) * 60_000);
        long dayStart = plugin.time().today().atStartOfDay(plugin.time().zone()).toInstant().toEpochMilli();
        long maxBalance = plugin.money().maxBalance();
        String tierId = tier.id();
        CompletableFuture<FinderStore.Claim> out = new CompletableFuture<>();
        long started = plugin.performance().start();
        plugin.database().submit(c -> {
            List<byte[]> items = new ArrayList<>();
            if (withItems) {
                for (FinderStore.Item item : FinderStore.items(c, KIND)) {
                    if ("*".equals(item.tier()) || item.tier().equalsIgnoreCase(tierId)) {
                        items.add(item.data());
                    }
                }
            }
            return FinderStore.claim(c, eventId, uuid, tierId, new FinderStore.Reward(money, items, commands.size()), dailyLimit, dayStart,
                    cooldown, now, maxBalance);
        }).whenComplete((claim, error) -> plugin.main().execute(() -> {
            plugin.performance().stop("first finder reward (database round trip, off the main thread)", started);
            if (error != null) {
                plugin.getLogger().log(Level.SEVERE, "First finder reward for " + player.getName() + " failed; nothing was paid", error);
                out.complete(null);
                return;
            }
            afterClaim(player, uuid, tier, claim, commands);
            out.complete(claim);
        }));
        return out;
    }

    private void afterClaim(Player player, UUID uuid, MarketTier tier, FinderStore.Claim claim, List<String> commands) {
        switch (claim.status()) {
            case PAID -> {
                paid++;
                plugin.money().applied(uuid, claim.moneyResult(), TxType.FIRST_FINDER, "first-finder");
                // commands run once, after the payment is stored (at most once, even after a crash)
                for (String command : commands) {
                    String line = command.replace("<player>", player.getName()).replace("<uuid>", uuid.toString())
                            .replace("<tier>", tier.id());
                    try {
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), line.startsWith("/") ? line.substring(1) : line);
                    } catch (RuntimeException e) {
                        plugin.getLogger().log(Level.WARNING, "First finder command failed: " + line, e);
                    }
                }
                if (player.isOnline()) {
                    plugin.messages().send(player, "first-finder.reward", "amount", plugin.messages().money(claim.money()), "items",
                            claim.items());
                    if (claim.items() > 0) {
                        plugin.shop().deliverPending(player);
                    }
                }
                if (cfg().getBoolean("announce", true)) {
                    plugin.announcer().announce("first-finder-announce", Priority.HIGH, "player", player.getName(), "tier",
                            Text.mm(tier.coloredName()));
                }
                plugin.getLogger().info("First finder of market " + plugin.market().currentId() + ": " + player.getName() + " (" + claim.money()
                        + " Dirty Money, " + claim.items() + " items, " + commands.size() + " commands)");
            }
            case DAILY_LIMIT -> {
                if (player.isOnline()) {
                    plugin.messages().send(player, "first-finder.daily-limit");
                }
            }
            case COOLDOWN -> {
                if (player.isOnline()) {
                    plugin.messages().send(player, "first-finder.cooldown");
                }
            }
            default -> {
                // NOT_FIRST / ALREADY_CLAIMED: someone else was first, nothing to say
            }
        }
    }

    public long paidCount() {
        return paid;
    }

    // ---------------------------------------------------------------- reward items (admin)

    public CompletableFuture<List<FinderStore.Item>> items() {
        return onMain(plugin.database().submit(c -> FinderStore.items(c, KIND)));
    }

    public CompletableFuture<FinderStore.Item> addItem(ItemStack stack, String tier) {
        byte[] data = plugin.shop().encode(stack.clone());
        long now = plugin.time().now();
        return onMain(plugin.database().submit(c -> FinderStore.addItem(c, KIND, tier, data, now)));
    }

    public CompletableFuture<Boolean> removeItem(int id) {
        return onMain(plugin.database().submit(c -> FinderStore.removeItem(c, id)));
    }

    private <T> CompletableFuture<T> onMain(CompletableFuture<T> work) {
        CompletableFuture<T> out = new CompletableFuture<>();
        work.whenComplete((v, e) -> plugin.main().execute(() -> {
            if (e != null) {
                out.completeExceptionally(e);
            } else {
                out.complete(v);
            }
        }));
        return out;
    }
}
