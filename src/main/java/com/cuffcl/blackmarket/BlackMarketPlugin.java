package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.announce.AnnouncementQueue.Priority;
import com.cuffcl.blackmarket.announce.AnnouncementService;
import com.cuffcl.blackmarket.api.BlackMarketApi;
import com.cuffcl.blackmarket.api.event.BlackMarketPurchaseEvent;
import com.cuffcl.blackmarket.api.event.DirtyMoneyBalanceChangeEvent;
import com.cuffcl.blackmarket.auction.AuctionProtection;
import com.cuffcl.blackmarket.auction.AuctionService;
import com.cuffcl.blackmarket.catalog.ItemManager;
import com.cuffcl.blackmarket.cinematic.ArrivalCinematic;
import com.cuffcl.blackmarket.command.BlackMarketCommand;
import com.cuffcl.blackmarket.command.DirtyMoneyCommand;
import com.cuffcl.blackmarket.command.IntegrationCommands;
import com.cuffcl.blackmarket.config.ConfigFile.ConfigException;
import com.cuffcl.blackmarket.config.Configs;
import com.cuffcl.blackmarket.config.Messages;
import com.cuffcl.blackmarket.diag.SelfTest;
import com.cuffcl.blackmarket.diag.StatusReport;
import com.cuffcl.blackmarket.economy.DirtyMoneyService;
import com.cuffcl.blackmarket.economy.PlayerTransfers;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.gui.ChatPrompt;
import com.cuffcl.blackmarket.gui.ConfirmMenu;
import com.cuffcl.blackmarket.gui.Menu;
import com.cuffcl.blackmarket.gui.MenuListener;
import com.cuffcl.blackmarket.gui.ShopMenu;
import com.cuffcl.blackmarket.integration.IntegrationInfo;
import com.cuffcl.blackmarket.integration.MoneyBridge;
import com.cuffcl.blackmarket.location.ConfiguredProtection;
import com.cuffcl.blackmarket.location.LocationFinder;
import com.cuffcl.blackmarket.location.LocationSettings;
import com.cuffcl.blackmarket.location.ProtectionCheck;
import com.cuffcl.blackmarket.map.MapHook;
import com.cuffcl.blackmarket.map.MapService;
import com.cuffcl.blackmarket.map.MapSettings;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.market.MarketService;
import com.cuffcl.blackmarket.market.WhenReport;
import com.cuffcl.blackmarket.minigame.ArcadeBridge;
import com.cuffcl.blackmarket.minigame.MinigameRewardService.Kind;
import com.cuffcl.blackmarket.minigame.MinigameRewardService;
import com.cuffcl.blackmarket.npc.HologramLayout;
import com.cuffcl.blackmarket.npc.MerchantPresenter;
import com.cuffcl.blackmarket.npc.MerchantThemes;
import com.cuffcl.blackmarket.perf.Performance;
import com.cuffcl.blackmarket.quest.QuestDefinition;
import com.cuffcl.blackmarket.quest.QuestListener;
import com.cuffcl.blackmarket.quest.QuestService;
import com.cuffcl.blackmarket.reveal.BuyerReveal;
import com.cuffcl.blackmarket.reward.FirstFinderService;
import com.cuffcl.blackmarket.shop.ItemCodec;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.shop.ShopService;
import com.cuffcl.blackmarket.storage.Database;
import com.cuffcl.blackmarket.teleport.TeleportGuard;
import com.cuffcl.blackmarket.tier.TierSettings;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.util.TimeSource;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.command.PluginCommand;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * BlackMarket. This class only wires the services together; each service lives in its own
 * package. Optional plugins are connected through adapter classes that are loaded by name, so a
 * missing plugin can never stop the Black Market from loading.
 */
public class BlackMarketPlugin extends JavaPlugin implements Listener {
    private final Random random = new Random();
    private final TimeSource time;
    private final ItemCodec codec;
    private final List<ProtectionCheck> protections = new ArrayList<>();
    private final List<IntegrationInfo> integrations = new ArrayList<>();
    private Configs configs;
    private Messages messages;
    private Database database;
    private DirtyMoneyService money;
    private ShopService shop;
    private MarketService market;
    private MapService map;
    private MapHook mapHook;
    private AnnouncementService announcer;
    private QuestService quests;
    private QuestListener questListener;
    private MinigameRewardService minigames;
    private ArcadeBridge arcade;
    private LocationFinder finder;
    private MerchantPresenter presenter;
    private TeleportGuard teleportGuard;
    private BuyerReveal buyerReveal;
    private ChatPrompt prompts;
    private MoneyBridge moneyBridge;
    private volatile LocationSettings locationSettings;
    private volatile TierSettings tiers = new TierSettings(List.of());
    private volatile MerchantThemes merchantThemes =
            MerchantThemes.from(null, null, new ArrayList<>());
    private Performance performance;
    private FirstFinderService firstFinder;
    private PlayerTransfers transfers;
    private ArrivalCinematic arrival;
    private AuctionService auction;
    private ItemManager items;
    private boolean started;
    private long loopNanos;
    private long loopMaxNanos;
    private long loops;

    private final Executor main = task -> {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else if (isEnabled()) {
            try {
                Bukkit.getScheduler().runTask(this, task);
            } catch (RuntimeException shuttingDown) {
                // the plugin is stopping: unfinished work is picked up from the database on the next start
            }
        }
    };

    public BlackMarketPlugin() {
        this(new TimeSource(), ItemCodec.PAPER);
    }

    /** For tests: a controllable clock and item codec. */
    public BlackMarketPlugin(TimeSource time, ItemCodec codec) {
        this.time = time;
        this.codec = codec;
    }

    // ---------------------------------------------------------------- lifecycle

    @Override
    public void onEnable() {
        started = false;
        mapHook = null;
        moneyBridge = null;
        Path dataDir = getDataFolder().toPath();
        configs = new Configs(dataDir, this::getResource);
        List<String> problems = new ArrayList<>(configs.loadAll());
        upgradeHologram();
        messages = new Messages(configs);
        try {
            database = Database.open(dataDir.resolve(configs.main().getString("storage.file", "blackmarket.db")));
        } catch (Exception e) {
            getLogger().log(Level.SEVERE, "The Black Market database could not be opened. The plugin is disabled; nothing was changed.", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        money = new DirtyMoneyService(database, main, time);
        money.listener((player, before, after, type, source) -> Bukkit.getPluginManager()
                .callEvent(new DirtyMoneyBalanceChangeEvent(player, before, after, type.name(), source)));
        shop = new ShopService(getLogger(), database, main, time, codec, money, () -> configs.shop(), new NamespacedKey(this, "delivered"));
        shop.loadCatalogue();
        shop.onChange(this::refreshShopMenus);
        shop.onPurchase(this::purchased);
        map = new MapService(getLogger(), MapSettings.from(configs.map()));
        announcer = new AnnouncementService(messages, database);
        announcer.loadPreferences();
        quests = new QuestService(getLogger(), database, main, time, money);
        quests.onComplete((uuid, quest) -> {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) {
                messages.send(player, "quests.completed", "quest", quest.name());
            }
        });
        questListener = new QuestListener(quests, () -> locationSettings.worlds());
        minigames = new MinigameRewardService(getLogger(), database, main, time, money);
        minigames.listener(this::minigameRewarded);
        arcade = new ArcadeBridge(this, minigames, () -> configs.rewards().getConfigurationSection("minigames"));
        presenter = new MerchantPresenter(this);
        performance = new Performance(() -> Bukkit.getTPS()[0], () -> Bukkit.getAverageTickTime());
        firstFinder = new FirstFinderService(this);
        transfers = new PlayerTransfers(this);
        arrival = new ArrivalCinematic(this);
        auction = new AuctionService(this);
        items = new ItemManager(this);
        items.load();
        shop.deliveryGate(auction::deliveryAllowed);
        finder = new LocationFinder(this, () -> locationSettings, () -> protections, random);
        market = new MarketService(this, random);
        teleportGuard = new TeleportGuard(this);
        buyerReveal = new BuyerReveal(this, random);
        prompts = new ChatPrompt(this, messages);
        problems.addAll(applySettings());

        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new MenuListener(this), this);
        getServer().getPluginManager().registerEvents(prompts, this);
        getServer().getPluginManager().registerEvents(questListener, this);
        getServer().getPluginManager().registerEvents(presenter, this);
        getServer().getPluginManager().registerEvents(teleportGuard, this);
        getServer().getPluginManager().registerEvents(transfers, this);
        getServer().getPluginManager().registerEvents(auction, this);
        getServer().getPluginManager().registerEvents(new AuctionProtection(auction), this);

        BlackMarketCommand marketCommand = new BlackMarketCommand(this);
        command("blackmarket").setExecutor(marketCommand);
        command("blackmarket").setTabCompleter(marketCommand);
        DirtyMoneyCommand moneyCommand = new DirtyMoneyCommand(this);
        command("dirtymoney").setExecutor(moneyCommand);
        command("dirtymoney").setTabCompleter(moneyCommand);
        IntegrationCommands integrationCommands = new IntegrationCommands(this);
        command("bmreward").setExecutor(integrationCommands);
        command("bmquest").setExecutor(integrationCommands);
        command("bmannounce").setExecutor(integrationCommands);

        getServer().getServicesManager().register(BlackMarketApi.class, new Api(), this, ServicePriority.Normal);
        for (Player player : Bukkit.getOnlinePlayers()) {
            loadPlayer(player);
        }
        // the first run happens after every plugin and world has finished loading
        Bukkit.getScheduler().runTaskTimer(this, this::loop, 20L, 20L);
        problems.forEach(p -> getLogger().warning("Configuration: " + p));
        getLogger().info("BlackMarket " + getPluginMeta().getVersion() + " enabled; " + shop.catalogue().size() + " shop items, "
                + quests.definitions().size() + " quests");
    }

    private PluginCommand command(String name) {
        PluginCommand command = getCommand(name);
        if (command == null) {
            throw new IllegalStateException("command '" + name + "' is missing from plugin.yml");
        }
        return command;
    }

    /** Connects optional plugins and restores the market state. Runs once, on the first tick. */
    private void startup() {
        started = true;
        hookIntegrations();
        applySettings().forEach(p -> getLogger().warning("Configuration: " + p));
        try {
            int swept = presenter.sweep();
            if (swept > 0) {
                getLogger().info("Removed " + swept + " leftover market entities");
            }
            market.start();
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, "The market state could not be restored; no market will start until this is fixed", e);
        }
        try {
            // an auction interrupted by a restart is settled or refunded before anything else happens
            auction.start();
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, "The auction state could not be restored; auctions stay closed until this is fixed", e);
        }
    }

    private void loop() {
        long start = System.nanoTime();
        try {
            if (!started) {
                startup();
            }
            performance.second();
            announcer.tick();
            long marketStart = performance.start();
            market.tick();
            performance.stop("market loop (once a second)", marketStart);
            auction.tick();
            quests.tick();
            questListener.tick(time.dayKey());
        } catch (RuntimeException e) {
            getLogger().log(Level.SEVERE, "Black Market loop error", e);
        }
        long took = System.nanoTime() - start;
        loops++;
        loopNanos += took;
        loopMaxNanos = Math.max(loopMaxNanos, took);
    }

    @Override
    public void onDisable() {
        Bukkit.getScheduler().cancelTasks(this);
        if (database == null) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (Menu.current(player) != null) {
                player.closeInventory();
            }
        }
        try {
            if (auction != null) {
                auction.shutdown();
            }
            if (arrival != null) {
                arrival.cancel();
            }
            market.shutdown();
            quests.flushAll();
            announcer.shutdown();
        } catch (RuntimeException e) {
            getLogger().log(Level.WARNING, "Problem while shutting down", e);
        }
        getServer().getServicesManager().unregisterAll(this);
        database.close();
        getLogger().info("BlackMarket disabled; all temporary entities and map markers removed");
    }

    // ---------------------------------------------------------------- settings

    /** Reads every setting again from the loaded files and hands it to the services. Returns problems found. */
    public List<String> applySettings() {
        List<String> problems = new ArrayList<>();
        YamlConfiguration c = configs.main();
        String zone = c.getString("timezone", "");
        time.zone(WhenReport.zone(zone));
        if (zone != null && !zone.isBlank() && !WhenReport.zone(zone).getId().equals(zone.trim())) {
            problems.add("config.yml timezone '" + zone + "' is unknown; using the server's time zone");
        }
        money.configure(c.getLong("economy.max-balance", 1_000_000_000L), c.getLong("economy.daily-earn-cap", 500));
        if (c.getDouble("market.interval-min-minutes", 180) > c.getDouble("market.interval-max-minutes", 300)) {
            problems.add("config.yml market.interval-min-minutes is larger than interval-max-minutes; the larger value is used for both");
        }
        MapSettings ms = MapSettings.from(configs.map());
        problems.addAll(ms.problems());
        map.settings(ms, time.now());
        double last = ms.stages().get(ms.stages().size() - 1).startSeconds() / 60.0;
        if (last >= c.getDouble("market.duration-minutes", 30)) {
            problems.add("map.yml: the last zone stage starts at minute " + last + ", after the market has closed; it will never be shown");
        }
        if (c.getConfigurationSection("location") != null) {
            locationSettings = LocationSettings.from(c.getConfigurationSection("location"));
            problems.addAll(locationSettings.problems());
            if (started) {
                // worlds of other plugins are only known once the server has finished starting
                List<String> loaded = new ArrayList<>();
                Bukkit.getWorlds().forEach(w -> loaded.add(w.getName()));
                for (String name : locationSettings.worlds()) {
                    if (Bukkit.getWorld(name) == null) {
                        problems.add("config.yml location.worlds: world '" + name + "' is not loaded. Loaded worlds: " + loaded);
                    }
                }
            }
        }
        announcer.configure(c.getConfigurationSection("announcements"));
        tiers = TierSettings.from(configs.events().getConfigurationSection("tiers"), problems);
        merchantThemes = MerchantThemes.from(configs.themes(), c.getConfigurationSection("merchant"), problems);
        if (items != null) {
            items.configure(configs.rarity(), problems);
        }
        performance.configure(configs.events().getConfigurationSection("performance"));
        if (started) {
            problems.addAll(auction.configure());
        }
        presenter.configure(c.getConfigurationSection("merchant"));
        if (!HologramLayout.knownBackground(c.getString("merchant.hologram.background", "none"))) {
            problems.add("config.yml merchant.hologram.background: '" + c.getString("merchant.hologram.background")
                    + "' is not none, soft, default or a colour #AARRGGBB; no box is used");
        }
        YamlConfiguration q = configs.quests();
        quests.configure(QuestDefinition.load(q.getConfigurationSection("quests"), problems), q.getInt("settings.daily-active", 3),
                q.getInt("settings.weekly-active", 2), q.getBoolean("settings.count-towards-daily-cap", false));
        questListener.configure(q.getBoolean("settings.ignore-farm-mobs", true));
        minigames.configure(configs.rewards().getConfigurationSection("minigames"));
        for (ProtectionCheck check : protections) {
            if (check instanceof ConfiguredProtection configured) {
                try {
                    configured.configure(configs.integrations().getConfigurationSection(check.name().toLowerCase(Locale.ROOT)));
                    problems.addAll(configured.warnings());
                } catch (Throwable t) {
                    problems.add(check.name() + " settings could not be applied: " + t);
                }
            }
        }
        return problems;
    }

    /**
     * 1.0.13: a config.yml that still has the old default merchant title (the big three lines in a grey box) gets the
     * new compact one. A title of your own is never changed.
     */
    private void upgradeHologram() {
        try {
            Map<String, Object> changes = HologramLayout.upgrade(configs.main());
            if (changes != null) {
                configs.file("config.yml").setAll(changes);
                getLogger().info("The merchant's title had the old default look and now uses the compact 1.0.13 one ("
                        + String.join(", ", changes.keySet()) + " in config.yml)");
            }
        } catch (ConfigException | RuntimeException e) {
            getLogger().warning("The merchant's title could not be brought to the 1.0.13 look: " + e.getMessage());
        }
    }

    /** Changes one setting from the admin GUI: saved to its file at once and applied. Returns an error or null. */
    public String setConfig(String file, String path, Object value) {
        try {
            configs.file(file).set(path, value);
        } catch (ConfigException e) {
            return e.getMessage() + ". Nothing was changed; fix the file or run /blackmarket admin reload.";
        }
        applySettings();
        return null;
    }

    public List<String> reloadAll() {
        List<String> problems = new ArrayList<>(configs.loadAll());
        upgradeHologram();
        problems.addAll(applySettings());
        return problems;
    }

    // ---------------------------------------------------------------- optional plugins

    private Object adapter(String className, Class<?>[] types, Object... args) throws Exception {
        return Class.forName(className, true, getClassLoader()).getConstructor(types).newInstance(args);
    }

    private void hook(String display, String pluginName, String configKey, Callable<String> connect, String without) {
        Plugin other = Bukkit.getPluginManager().getPlugin(pluginName);
        boolean installed = other != null && other.isEnabled();
        String version = other == null ? "" : other.getPluginMeta().getVersion();
        if (!installed) {
            integrations.add(new IntegrationInfo(display, false, version, false, without));
            return;
        }
        if (configKey != null && !configs.integrations().getBoolean(configKey + ".enabled", true)) {
            integrations.add(new IntegrationInfo(display, true, version, false, "switched off in integrations.yml\n" + without));
            return;
        }
        try {
            String note = connect == null ? "" : connect.call();
            integrations.add(new IntegrationInfo(display, true, version, true, note == null ? "" : note));
        } catch (Throwable t) {
            getLogger().log(Level.WARNING, display + " is installed but could not be connected; continuing without it", t);
            integrations.add(new IntegrationInfo(display, true, version, false, "could not connect: " + t + "\n" + without));
        }
    }

    private void hookIntegrations() {
        integrations.clear();
        protections.clear();
        hook("squaremap", "squaremap", "squaremap", () -> {
            mapHook = (MapHook) adapter("com.cuffcl.blackmarket.map.SquaremapHook", new Class<?>[0]);
            map.attach(mapHook, time.now());
            return "Search zone on the live map (layer '" + map.settings().layerLabel() + "')";
        }, "The search zone is not shown on a live map; everything else works.");
        hook("FancyNpcs", "FancyNpcs", "fancynpcs", () -> {
            Class<?> type = Class.forName("com.cuffcl.blackmarket.npc.FancyNpcsMerchant", true, getClassLoader());
            type.getMethod("removeStale").invoke(null);
            presenter.useBody((MerchantPresenter.Body) type.getConstructor(Plugin.class).newInstance(this));
            return "The merchant is a FancyNpcs NPC (not saved to FancyNpcs files)";
        }, "The merchant is a vanilla mob that cannot move or be hurt.");
        hook("FancyHolograms", "FancyHolograms", "fancyholograms", () -> {
            Class<?> type = Class.forName("com.cuffcl.blackmarket.npc.FancyHologram", true, getClassLoader());
            type.getMethod("removeStale").invoke(null);
            presenter.useLabel((MerchantPresenter.Label) type.getConstructor().newInstance());
            return "The merchant's hologram is a FancyHolograms hologram (not persistent)";
        }, "The hologram is a built-in text display.");
        hook("Lands", "Lands", "lands", () -> {
            protections.add((ProtectionCheck) adapter("com.cuffcl.blackmarket.integration.LandsProtection", new Class<?>[] {Plugin.class}, this));
            return "Markets never appear on or next to claimed land (LandsAPI)";
        }, "No claim check through Lands.");
        hook("WorldGuard", "WorldGuard", "worldguard", () -> {
            protections.add((ProtectionCheck) adapter("com.cuffcl.blackmarket.integration.WorldGuardProtection", new Class<?>[0]));
            return "Markets never appear inside WorldGuard regions (see integrations.yml for exceptions and flag rules)";
        }, "No region check through WorldGuard.");
        hook("Vault", "Vault", null, () -> {
            moneyBridge = (MoneyBridge) adapter("com.cuffcl.blackmarket.integration.VaultExchange", new Class<?>[0]);
            boolean exchange = configs.integrations().getBoolean("vault.exchange.enabled", false);
            return moneyBridge.describe() + "\nDirty Money is separate from this economy.\nExchange: " + (exchange ? "ON" : "off (default)");
        }, "Dirty Money does not need Vault.");
        hook("PlaceholderAPI", "PlaceholderAPI", "placeholderapi", () -> {
            Object expansion = adapter("com.cuffcl.blackmarket.placeholder.BlackMarketExpansion",
                    new Class<?>[] {BlackMarketPlugin.class}, this);
            Object registered = expansion.getClass().getMethod("register").invoke(expansion);
            if (!Boolean.TRUE.equals(registered)) {
                throw new IllegalStateException("PlaceholderAPI refused the expansion");
            }
            return "Placeholders %blackmarket_...% registered";
        }, "No placeholders.");
        Plugin arcadePlugin = Bukkit.getPluginManager().getPlugin("Arcade");
        boolean arcadeHooked = arcade.hook();
        integrations.add(new IntegrationInfo("Arcade", arcadePlugin != null && arcadePlugin.isEnabled(),
                arcadePlugin == null ? "" : arcadePlugin.getPluginMeta().getVersion(), arcadeHooked,
                arcadeHooked ? "Matches pay Dirty Money automatically.\nReward Studio action: dirtymoney amount=N"
                        : "Other minigames can report results with the bmreward console command."));
        hook("LuckPerms", "LuckPerms", null, () -> "All permissions are normal Bukkit permissions; manage them with LuckPerms.",
                "Permissions work with any permission plugin.");
        hook("Skript", "Skript", null, () -> "Use the console commands bmreward, bmquest, bmannounce\nand the placeholders. Examples: skript/ folder.",
                "Skript examples are included but Skript is not installed.");
        hook("ItemEdit", "ItemEdit", null, () -> "Items made with ItemEdit are stored with all their data.",
                "Any item can be added to the shop.");
        hook("Essentials", "Essentials", null, () -> "/tpa, /home, /warp and /back are covered by the teleport protection.",
                "Teleport protection works with any teleport plugin.");
        hook("Multiverse-Core", "Multiverse-Core", null, () -> "Worlds loaded by Multiverse can be used as market worlds and as the auction world.\n"
                + "Players reach the auction through normal teleports, so Multiverse applies its own world rules.", "");
        auction.hookInventories(integrations);
        for (IntegrationInfo info : integrations) {
            if (info.installed()) {
                getLogger().info("Integration " + info.name() + " " + info.version() + ": " + (info.hooked() ? "connected" : "NOT connected"));
            }
        }
    }

    // ---------------------------------------------------------------- players

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        loadPlayer(event.getPlayer());
    }

    private void loadPlayer(Player player) {
        UUID id = player.getUniqueId();
        money.load(id, player.getName()).exceptionally(e -> {
            getLogger().log(Level.WARNING, "Could not load the balance of " + player.getName(), e);
            return 0L;
        });
        quests.load(id);
        // paid items that could not be handed over earlier (restart, full inventory)
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (player.isOnline()) {
                shop.deliverPending(player).thenAccept(counts -> {
                    if (counts[0] > 0 || counts[1] > 0) {
                        messages.send(player, counts[1] == 0 ? "shop.claim.delivered" : "shop.claim.still-waiting", "delivered", counts[0],
                                "waiting", counts[1]);
                    }
                });
            }
        }, 40L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        money.unload(id);
        quests.unload(id);
        questListener.forget(id);
    }

    /** The merchant was clicked. */
    public void openShop(Player player) {
        MarketEvent event = market.active() ? market.current() : null;
        if (event == null) {
            messages.send(player, "shop.result.closed");
            return;
        }
        if (!player.hasPermission("blackmarket.shop")) {
            messages.send(player, "general.no-permission");
            return;
        }
        // the shop only opens next to the merchant, whatever caused this call
        if (event.distanceSquared(player.getWorld().getName(), player.getLocation().getX(), player.getLocation().getZ()) > 12 * 12) {
            return;
        }
        openShopMenu(player);
    }

    public void openShopMenu(Player player) {
        new ShopMenu(this, player).open(player);
    }

    private void refreshShopMenus() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (Menu.current(player) instanceof ShopMenu menu) {
                menu.refresh();
            }
        }
    }

    public void closeShopMenus() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            Object holder = Menu.current(player);
            if (holder instanceof ShopMenu || holder instanceof ConfirmMenu) {
                player.closeInventory();
            }
        }
    }

    private void purchased(Player player, ShopItem item, String purchaseId, long price) {
        MarketEvent event = market.current();
        ItemStack stack = shop.stack(item);
        Bukkit.getPluginManager().callEvent(new BlackMarketPurchaseEvent(player, event == null ? "" : event.id(), purchaseId, item.id(),
                stack == null ? new ItemStack(Material.AIR) : stack, price));
        questListener.report(player, QuestDefinition.Type.MARKET_BUY, null);
        buyerReveal.purchased(player, item);
    }

    private void minigameRewarded(UUID id, String game, Kind kind, int placement, long amount) {
        Player player = Bukkit.getPlayer(id);
        if (player == null) {
            return;
        }
        if (kind == Kind.PARTICIPATION) {
            questListener.report(player, QuestDefinition.Type.MINIGAME_PLAY, game);
        } else if (kind == Kind.VICTORY) {
            questListener.report(player, QuestDefinition.Type.MINIGAME_WIN, game);
        }
        if (amount > 0) {
            messages.send(player, "money.minigame-reward", "amount", Text.number(amount), "currency", messages.currency(), "game", game,
                    "result", kind == Kind.PLACEMENT ? "place " + placement : kind.name().toLowerCase(Locale.ROOT));
        }
    }

    /** Finds a player by name: online first, then players this plugin has seen, then the server's cache. */
    public CompletableFuture<UUID> resolvePlayer(String name) {
        Player online = Bukkit.getPlayerExact(name);
        if (online != null) {
            return CompletableFuture.completedFuture(online.getUniqueId());
        }
        if (name == null || !name.matches("[A-Za-z0-9_.*]{1,32}")) {
            return CompletableFuture.completedFuture(null);
        }
        return money.findByName(name).thenApply(id -> {
            if (id != null) {
                return id;
            }
            OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(name);
            return cached == null ? null : cached.getUniqueId();
        });
    }

    // ---------------------------------------------------------------- diagnostics

    public void selfTest(CommandSender sender) {
        new SelfTest(this).run(sender);
    }

    public List<IntegrationInfo> integrationStatus() {
        return List.copyOf(integrations);
    }

    public String arcadeStatus() {
        return arcade.status() + (arcade.hooked() ? ", " + arcade.matches() + " matches rewarded" : "");
    }

    /** Short status lines in MiniMessage format, for the diagnostics menu and /blackmarket admin status. */
    public List<String> diagnosticLines() {
        return StatusReport.lines(this);
    }

    /** Average and slowest run of the once-a-second loop. */
    public String loopTiming() {
        return String.format(Locale.ROOT, "%.3f ms avg, %.2f ms max", loops == 0 ? 0 : loopNanos / 1e6 / loops, loopMaxNanos / 1e6);
    }

    // ---------------------------------------------------------------- access for the other packages

    public Configs configs() {
        return configs;
    }

    public Messages messages() {
        return messages;
    }

    public Database database() {
        return database;
    }

    public TimeSource time() {
        return time;
    }

    public Executor main() {
        return main;
    }

    public Random random() {
        return random;
    }

    public DirtyMoneyService money() {
        return money;
    }

    public ShopService shop() {
        return shop;
    }

    public MarketService market() {
        return market;
    }

    public MapService map() {
        return map;
    }

    public MapHook mapHook() {
        return mapHook;
    }

    public AnnouncementService announcer() {
        return announcer;
    }

    public QuestService quests() {
        return quests;
    }

    public QuestListener questListener() {
        return questListener;
    }

    public MinigameRewardService minigames() {
        return minigames;
    }

    public LocationFinder finder() {
        return finder;
    }

    public LocationSettings locationSettings() {
        return locationSettings;
    }

    public MerchantThemes merchantThemes() {
        return merchantThemes;
    }

    /**
     * The merchant's look for a place (1.0.12): its theme, the skin of the theme's pool for {@code eventId}, and why.
     * Reads the biome and the block under the place (the chunk is loaded by the caller).
     */
    public MerchantThemes.Choice lookAt(Location at, String eventId) {
        String biome = null;
        String ground = null;
        World w = at.getWorld();
        if (w != null) {
            try {
                biome = w.getBiome(at.getBlockX(), at.getBlockY(), at.getBlockZ()).getKey().asString();
            } catch (RuntimeException | LinkageError e) {
                biome = null;
            }
            try {
                Material here = w.getBlockAt(at.getBlockX(), at.getBlockY(), at.getBlockZ()).getType();
                Material below = w.getBlockAt(at.getBlockX(), at.getBlockY() - 1, at.getBlockZ()).getType();
                ground = (here == Material.SNOW ? here : below).getKey().asString();
            } catch (RuntimeException | LinkageError e) {
                ground = null;
            }
        }
        return merchantThemes.choose(w == null ? "" : w.getName(), at.getX(), at.getZ(), biome, ground, eventId);
    }

    public MerchantPresenter presenter() {
        return presenter;
    }

    public TierSettings tiers() {
        return tiers;
    }

    public Performance performance() {
        return performance;
    }

    public FirstFinderService firstFinder() {
        return firstFinder;
    }

    /** The item manager (1.0.11): drafts, automatic rarities, bulk import. */
    public ItemManager items() {
        return items;
    }

    public PlayerTransfers transfers() {
        return transfers;
    }

    public ArrivalCinematic arrival() {
        return arrival;
    }

    public AuctionService auction() {
        return auction;
    }

    public List<ProtectionCheck> protections() {
        return protections;
    }

    public ChatPrompt prompts() {
        return prompts;
    }

    public MoneyBridge moneyBridge() {
        return moneyBridge;
    }

    /** Replaces the link to the server's normal economy (Vault by default) used by the optional exchange. */
    public void useMoneyBridge(MoneyBridge bridge) {
        this.moneyBridge = bridge;
    }

    public BuyerReveal buyerReveal() {
        return buyerReveal;
    }

    public TeleportGuard teleportGuard() {
        return teleportGuard;
    }

    public boolean started() {
        return started;
    }

    // ---------------------------------------------------------------- public API

    private final class Api implements BlackMarketApi {
        @Override
        public boolean isMarketActive() {
            return market.active();
        }

        @Override
        public String state() {
            return market.state().name();
        }

        @Override
        public long secondsRemaining() {
            return market.active() ? market.current().remainingSeconds(time.now()) : 0;
        }

        @Override
        public long secondsUntilNextSpawn() {
            long next = market.nextSpawnAt();
            return next <= 0 ? -1 : Math.max(0, (next - time.now()) / 1000);
        }

        @Override
        public double searchRadius() {
            MarketEvent e = market.active() ? market.current() : null;
            return e == null ? 0 : e.plan().zone(e.phase()).circle().radius();
        }

        @Override
        public long cachedBalance(UUID player) {
            return money.cached(player);
        }

        @Override
        public CompletableFuture<Long> balance(UUID player) {
            return money.balance(player);
        }

        @Override
        public CompletableFuture<Boolean> give(UUID player, long amount, String reason) {
            return money.give(player, amount, TxType.API, "api", reason, "api").thenApply(r -> r.ok());
        }

        @Override
        public CompletableFuture<Boolean> take(UUID player, long amount, String reason) {
            return money.take(player, amount, TxType.API, "api", reason, "api").thenApply(r -> r.ok());
        }

        @Override
        public CompletableFuture<String> rewardMinigame(UUID player, String source, String matchId, String game, String kind, int placement) {
            Kind parsed;
            try {
                parsed = Kind.valueOf(kind.toUpperCase(Locale.ROOT));
            } catch (RuntimeException e) {
                return CompletableFuture.completedFuture("INVALID");
            }
            return minigames.reward(player, source, matchId, game, parsed, placement).thenApply(o -> o.status().name());
        }

        @Override
        public boolean questProgress(UUID player, String questId, int amount) {
            return quests.progressQuest(player, questId, amount);
        }

        @Override
        public boolean announce(String key, String miniMessage, String priority) {
            Priority parsed;
            try {
                parsed = Priority.valueOf(priority.toUpperCase(Locale.ROOT));
            } catch (RuntimeException e) {
                parsed = Priority.NORMAL;
            }
            return announcer.announceRaw("api:" + key, messages.prefix().append(Text.mm(miniMessage)), parsed);
        }
    }
}
