package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.api.BlackMarketApi;
import com.cuffcl.blackmarket.api.event.BlackMarketDespawnEvent;
import com.cuffcl.blackmarket.api.event.BlackMarketDiscoverEvent;
import com.cuffcl.blackmarket.api.event.BlackMarketPurchaseEvent;
import com.cuffcl.blackmarket.api.event.BlackMarketSpawnEvent;
import com.cuffcl.blackmarket.api.event.BlackMarketZoneChangeEvent;
import com.cuffcl.blackmarket.api.event.DirtyMoneyBalanceChangeEvent;
import com.cuffcl.blackmarket.auction.AuctionStore;
import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.gui.AdminMenus;
import com.cuffcl.blackmarket.gui.Menu;
import com.cuffcl.blackmarket.integration.IntegrationInfo;
import com.cuffcl.blackmarket.integration.MoneyBridge;
import com.cuffcl.blackmarket.map.MapHook.MarkerSpec;
import com.cuffcl.blackmarket.map.MapService;
import com.cuffcl.blackmarket.map.MapServiceFake;
import com.cuffcl.blackmarket.market.EventStore;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.market.MarketState;
import com.cuffcl.blackmarket.placeholder.Placeholders;
import com.cuffcl.blackmarket.quest.QuestDefinition.Period;
import com.cuffcl.blackmarket.quest.QuestStore;
import com.cuffcl.blackmarket.shop.ItemCodec;
import com.cuffcl.blackmarket.shop.PurchaseStore;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.shop.ShopService.Result;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.util.TimeSource;
import com.cuffcl.blackmarket.zone.Circle;
import com.cuffcl.arcade.api.SessionView;
import com.cuffcl.arcade.api.event.ArcadeMatchEndEvent;
import com.cuffcl.arcade.api.event.ArcadeRewardActionEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The whole plugin on a mock server, with no optional plugin installed. These tests prove behaviour
 * of this plugin's own code; they are not evidence that a third-party plugin works with it (that is
 * checked on a real Paper server).
 */
class PluginTest {

    /** Items as text, because the mock server has no real item serializer. */
    static final class TextCodec implements ItemCodec {
        @Override
        public byte[] encode(ItemStack item) {
            String name = item.hasItemMeta() && item.getItemMeta().hasDisplayName() ? Text.plain(item.getItemMeta().displayName()) : "";
            return (item.getType().name() + ";" + item.getAmount() + ";" + name).getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public ItemStack decode(byte[] data) {
            String[] parts = new String(data, StandardCharsets.UTF_8).split(";", 3);
            ItemStack item = new ItemStack(Material.valueOf(parts[0]), Integer.parseInt(parts[1]));
            if (!parts[2].isEmpty()) {
                item.editMeta(meta -> meta.displayName(Component.text(parts[2])));
            }
            return item;
        }
    }

    public static final class Recorder implements Listener {
        final List<Event> events = new ArrayList<>();

        @EventHandler
        public void on(BlackMarketSpawnEvent e) {
            events.add(e);
        }

        @EventHandler
        public void on(BlackMarketDespawnEvent e) {
            events.add(e);
        }

        @EventHandler
        public void on(BlackMarketZoneChangeEvent e) {
            events.add(e);
        }

        @EventHandler
        public void on(BlackMarketDiscoverEvent e) {
            events.add(e);
        }

        @EventHandler
        public void on(BlackMarketPurchaseEvent e) {
            events.add(e);
        }

        @EventHandler
        public void on(DirtyMoneyBalanceChangeEvent e) {
            events.add(e);
        }

        <T extends Event> List<T> of(Class<T> type) {
            return events.stream().filter(type::isInstance).map(type::cast).toList();
        }
    }

    private static final long START = 1_763_553_600_000L;
    private static final long MINUTE = 60_000L;

    private ServerMock server;
    private World world;
    private TimeSource.Manual clock;
    private BlackMarketPlugin plugin;
    private MapServiceFake.Hook map;
    private Recorder recorder;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        clock = new TimeSource.Manual(START);
        plugin = MockBukkit.load(BlackMarketPlugin.class, clock, new TextCodec());
        recorder = new Recorder();
        server.getPluginManager().registerEvents(recorder, plugin);
        start();
    }

    /** First tick: integrations and market state. Then a fake map takes the place of squaremap. */
    private void start() {
        server.getScheduler().performTicks(21);
        assertTrue(plugin.started());
        map = new MapServiceFake.Hook();
        plugin.map().attach(map, clock.now());
    }

    @AfterEach
    void tearDown() {
        if (MockBukkit.isMocked()) {
            MockBukkit.unmock();
        }
    }

    /** Lets database work finish and its results arrive on the server thread. */
    private void settle() {
        for (int i = 0; i < 4; i++) {
            plugin.database().drain();
            server.getScheduler().performOneTick();
        }
    }

    /** Moves the clock and runs the once-a-second loop. */
    private void advance(long millis) {
        clock.advance(millis);
        server.getScheduler().performTicks(20);
        settle();
    }

    private Location marketSpot() {
        return new Location(world, 1000.5, 70, -2000.5);
    }

    private MarketEvent openMarket() {
        CompletableFuture<String> result = plugin.market().spawn(marketSpot());
        settle();
        assertNull(result.join(), "the market should open");
        assertEquals(MarketState.ACTIVE, plugin.market().state());
        return plugin.market().current();
    }

    /** Reads straight from the database; a future that completes on the server thread cannot be awaited from it. */
    private long balance(UUID id) {
        return plugin.database().sync(c -> EconomyStore.balance(c, id));
    }

    private PlayerMock player(String name) {
        PlayerMock p = server.addPlayer(name);
        settle();
        return p;
    }

    // ---------------------------------------------------------------- enable / disable

    @Test
    void loadsAndRunsWithoutAnyOptionalPlugin() {
        assertTrue(plugin.isEnabled());
        assertEquals(MarketState.SCHEDULING, plugin.market().state(), "automatic markets are scheduled");
        for (IntegrationInfo info : plugin.integrationStatus()) {
            assertFalse(info.installed(), info.name() + " is not on the mock server");
            assertFalse(info.hooked());
        }
        assertEquals(13, plugin.integrationStatus().size());
        assertNull(plugin.mapHook());
        assertEquals("built-in (vanilla mob)", plugin.presenter().bodyKind());
        assertTrue(plugin.protections().isEmpty());
        assertNotNull(server.getServicesManager().load(BlackMarketApi.class));
        for (String command : List.of("blackmarket", "dirtymoney", "bmreward", "bmquest", "bmannounce")) {
            assertNotNull(server.getPluginCommand(command), command);
        }
        long wait = plugin.market().nextSpawnAt() - clock.now();
        assertTrue(wait >= 180 * MINUTE && wait <= 300 * MINUTE, "next market in 3 to 5 hours, was " + wait / MINUTE + " min");
        assertFalse(plugin.diagnosticLines().isEmpty());
    }

    @Test
    void disablingRemovesEverythingAndEnablingAgainWorks() {
        openMarket();
        assertEquals(1, map.registered(MapService.HUNT_LAYER).size());
        server.getPluginManager().disablePlugin(plugin);
        assertFalse(plugin.isEnabled());
        assertTrue(map.registered(MapService.HUNT_LAYER).isEmpty(), "no marker stays on the map after disable");
        assertFalse(plugin.presenter().spawned());
        assertNull(server.getServicesManager().load(BlackMarketApi.class));
        server.getPluginManager().enablePlugin(plugin);
        start();
        assertTrue(plugin.isEnabled());
        assertEquals(MarketState.ACTIVE, plugin.market().state(), "the running market was picked up again");
    }

    // ---------------------------------------------------------------- lifecycle

    @Test
    void aMarketRunsThroughItsWholeLifecycle() {
        MarketEvent event = openMarket();
        assertEquals(1, recorder.of(BlackMarketSpawnEvent.class).size());
        assertEquals(4, event.plan().size());
        assertTrue(event.plan().validFor(1000.5, -2000.5));
        assertEquals(30 * MINUTE, event.endsAt() - event.startedAt());
        assertTrue(plugin.presenter().spawned());
        assertTrue(plugin.shop().isOpen());

        double[] expected = {2000, 1000, 450, 200};
        long[] at = {0, 10, 20, 25};
        long elapsed = 0;
        for (int phase = 0; phase < 4; phase++) {
            long target = at[phase] * MINUTE + 1000;
            advance(target - elapsed);
            elapsed = target;
            assertEquals(phase, event.phase(), "phase at minute " + at[phase]);
            List<MarkerSpec> markers = map.registered(MapService.HUNT_LAYER);
            assertEquals(1, markers.size(), "exactly one public circle in phase " + phase);
            assertEquals(expected[phase], markers.get(0).radius());
            Circle circle = event.plan().zone(phase).circle();
            assertEquals(circle.x(), markers.get(0).x());
            assertTrue(circle.contains(1000.5, -2000.5));
        }
        assertEquals(4, recorder.of(BlackMarketZoneChangeEvent.class).size(), "one zone event per phase");
        assertEquals(MarketState.ACTIVE, plugin.market().state());

        advance(30 * MINUTE - elapsed);
        assertEquals(MarketState.CLOSING, plugin.market().state(), "minute 30: the market closes");
        assertEquals(Result.CLOSED, plugin.shop().purchase(player("Late"), 1, 1).join());
        advance(4000);
        assertTrue(plugin.market().state() == MarketState.SCHEDULING, "after cleanup the next market is scheduled");
        assertNull(plugin.market().current());
        assertTrue(map.registered(MapService.HUNT_LAYER).isEmpty(), "the zone is gone from the map");
        assertFalse(map.layers.containsKey(MapService.HUNT_LAYER), "the layer is gone from the map");
        assertFalse(plugin.presenter().spawned());
        assertFalse(plugin.shop().isOpen());
        List<BlackMarketDespawnEvent> ended = recorder.of(BlackMarketDespawnEvent.class);
        assertEquals(1, ended.size());
        assertEquals("EXPIRED", ended.get(0).getReason());
        assertEquals(event.id(), ended.get(0).getEventId());
    }

    @Test
    void theMapIsOnlyTouchedWhenSomethingChanges() {
        openMarket();
        long before = plugin.map().publishes();
        for (int second = 0; second < 50; second++) {
            advance(1000);
        }
        assertEquals(before, plugin.map().publishes(), "50 seconds without a phase change: no map update");
    }

    @Test
    void onlyOneMarketCanExist() {
        MarketEvent first = openMarket();
        CompletableFuture<String> second = plugin.market().spawn(new Location(world, 5000, 70, 5000));
        settle();
        assertNotNull(second.join(), "a second market must be refused");
        assertEquals(first, plugin.market().current());
        assertEquals(1, recorder.of(BlackMarketSpawnEvent.class).size());
        // the timer cannot start another one either
        plugin.market().schedule(1000, true);
        advance(5000);
        assertEquals(first, plugin.market().current());
        assertEquals(1, map.registered(MapService.HUNT_LAYER).size());
    }

    @Test
    void anotherPluginCanCancelAMarket() {
        server.getPluginManager().registerEvents(new Listener() {
            @EventHandler
            public void on(BlackMarketSpawnEvent e) {
                e.setCancelled(true);
            }
        }, plugin);
        CompletableFuture<String> result = plugin.market().spawn(marketSpot());
        settle();
        assertNotNull(result.join());
        assertEquals(MarketState.SCHEDULING, plugin.market().state());
        assertNull(plugin.market().current());
        assertTrue(map.registered(MapService.HUNT_LAYER).isEmpty());
    }

    @Test
    void staffCanCloseAMarketEarly() {
        openMarket();
        assertTrue(plugin.market().close("ADMIN"));
        assertFalse(plugin.market().close("ADMIN"), "closing twice does nothing");
        advance(4000);
        assertEquals("ADMIN", recorder.of(BlackMarketDespawnEvent.class).get(0).getReason());
        assertTrue(map.registered(MapService.HUNT_LAYER).isEmpty());
    }

    @Test
    void theTimerOpensNoMarketWithoutPlayers() {
        plugin.market().schedule(1000, false);
        advance(5000);
        assertEquals(MarketState.SCHEDULING, plugin.market().state(), "nobody online: wait");
        assertNull(plugin.market().current());
    }

    // ---------------------------------------------------------------- restart recovery

    @Test
    void aRunningMarketResumesInTheRightPhaseAfterARestart() {
        MarketEvent before = openMarket();
        String plan = before.plan().serialize();
        advance(12 * MINUTE);
        assertEquals(1, before.phase());
        server.getPluginManager().disablePlugin(plugin);
        // the server is down for 9 minutes: the zone must be at stage 3 when it comes back
        clock.advance(9 * MINUTE);
        server.getPluginManager().enablePlugin(plugin);
        start();
        MarketEvent after = plugin.market().current();
        assertEquals(MarketState.ACTIVE, plugin.market().state());
        assertEquals(before.id(), after.id());
        assertEquals(plan, after.plan().serialize(), "exactly the same circles as before the restart");
        assertEquals(2, after.phase(), "21 minutes in: third stage (450)");
        assertEquals(before.x(), after.x());
        assertEquals(before.endsAt(), after.endsAt(), "the market does not get extra time");
        advance(1000);
        List<MarkerSpec> markers = map.registered(MapService.HUNT_LAYER);
        assertEquals(1, markers.size(), "one circle, no duplicate, after the restart");
        assertEquals(450, markers.get(0).radius());
        assertTrue(plugin.shop().isOpen());
        assertTrue(plugin.presenter().spawned());
    }

    @Test
    void aMarketThatExpiredWhileTheServerWasDownIsClosedNotResumed() {
        MarketEvent before = openMarket();
        server.getPluginManager().disablePlugin(plugin);
        clock.advance(45 * MINUTE);
        server.getPluginManager().enablePlugin(plugin);
        start();
        assertNull(plugin.market().current());
        assertEquals(MarketState.SCHEDULING, plugin.market().state());
        assertTrue(map.registered(MapService.HUNT_LAYER).isEmpty());
        assertTrue(plugin.database().sync(EventStore::open).isEmpty(), "no unfinished event is left: " + before.id());
        // and the next one can open normally
        openMarket();
        assertEquals(1, map.registered(MapService.HUNT_LAYER).size());
    }

    @Test
    void resumeCanBeSwitchedOff() {
        openMarket();
        plugin.setConfig("config.yml", "market.resume-after-restart", false);
        server.getPluginManager().disablePlugin(plugin);
        server.getPluginManager().enablePlugin(plugin);
        start();
        assertNull(plugin.market().current());
        assertEquals(MarketState.SCHEDULING, plugin.market().state());
    }

    // ---------------------------------------------------------------- shop

    private ShopItem addItem(Material material, long price, int stock, int limit) {
        CompletableFuture<ShopItem> added = plugin.shop().add(new ItemStack(material), price);
        settle();
        CompletableFuture<ShopItem> updated = plugin.shop().update(added.join().withStock(stock).withPlayerLimit(limit));
        settle();
        return updated.join();
    }

    private void fund(PlayerMock p, long amount) {
        plugin.money().give(p.getUniqueId(), amount, TxType.ADMIN_GIVE, "admin", null, "test");
        settle();
    }

    @Test
    void buyingChargesOnceDeliversTheItemAndFiresEvents() {
        ShopItem item = addItem(Material.DIAMOND, 150, 5, -1);
        PlayerMock buyer = player("Buyer");
        fund(buyer, 400);
        openMarket();
        assertEquals(List.of(item.id()), plugin.shop().onSale().stream().map(ShopItem::id).toList());
        CompletableFuture<Result> result = plugin.shop().purchase(buyer, item.id(), 150);
        settle();
        assertEquals(Result.BOUGHT, result.join());
        assertEquals(250, plugin.money().cached(buyer.getUniqueId()));
        assertEquals(250, balance(buyer.getUniqueId()));
        assertTrue(buyer.getInventory().contains(Material.DIAMOND, 1));
        assertEquals(4, plugin.shop().remaining(item.id()));
        assertEquals(1, recorder.of(BlackMarketPurchaseEvent.class).size());
        assertEquals(150, recorder.of(BlackMarketPurchaseEvent.class).get(0).getPrice());
        assertTrue(plugin.database().sync(c -> PurchaseStore.pending(c, buyer.getUniqueId())).isEmpty(), "marked as delivered");
        List<DirtyMoneyBalanceChangeEvent> changes = recorder.of(DirtyMoneyBalanceChangeEvent.class);
        assertEquals("PURCHASE", changes.get(changes.size() - 1).getType());
    }

    @Test
    void clickSpamBuysOnlyOnce() {
        ShopItem item = addItem(Material.EMERALD, 100, 10, -1);
        PlayerMock buyer = player("Spammer");
        fund(buyer, 1000);
        openMarket();
        List<CompletableFuture<Result>> clicks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            clicks.add(plugin.shop().purchase(buyer, item.id(), 100));
        }
        settle();
        long bought = clicks.stream().map(CompletableFuture::join).filter(r -> r == Result.BOUGHT).count();
        long busy = clicks.stream().map(CompletableFuture::join).filter(r -> r == Result.BUSY).count();
        assertEquals(1, bought);
        assertEquals(19, busy);
        assertEquals(900, balance(buyer.getUniqueId()));
        assertEquals(1, buyer.getInventory().all(Material.EMERALD).values().stream().mapToInt(ItemStack::getAmount).sum());
    }

    @Test
    void stockLimitsAndBalanceAreEnforcedForRealPlayers() {
        ShopItem rare = addItem(Material.NETHERITE_INGOT, 100, 1, -1);
        ShopItem limited = addItem(Material.GOLDEN_APPLE, 10, -1, 1);
        PlayerMock a = player("Alpha");
        PlayerMock b = player("Bravo");
        fund(a, 500);
        fund(b, 105);
        openMarket();
        CompletableFuture<Result> first = plugin.shop().purchase(a, rare.id(), 100);
        CompletableFuture<Result> second = plugin.shop().purchase(b, rare.id(), 100);
        settle();
        assertEquals(Result.BOUGHT, first.join());
        assertEquals(Result.SOLD_OUT, second.join());
        assertEquals(105, balance(b.getUniqueId()), "the slower buyer keeps their money");
        CompletableFuture<Result> one = plugin.shop().purchase(a, limited.id(), 10);
        settle();
        CompletableFuture<Result> two = plugin.shop().purchase(a, limited.id(), 10);
        settle();
        assertEquals(Result.BOUGHT, one.join());
        assertEquals(Result.LIMIT, two.join());
        // the price shown to the player is what counts
        assertEquals(Result.CHANGED, plugin.shop().purchase(b, limited.id(), 9).join());
        plugin.money().take(b.getUniqueId(), 100, TxType.ADMIN_REMOVE, "admin", null, "t");
        settle();
        CompletableFuture<Result> poor = plugin.shop().purchase(b, limited.id(), 10);
        settle();
        assertEquals(Result.INSUFFICIENT, poor.join());
        assertEquals(5, balance(b.getUniqueId()));
    }

    @Test
    void aFullInventoryIsRefusedBeforeAnythingIsCharged() {
        ShopItem item = addItem(Material.DIAMOND_SWORD, 50, 5, -1);
        PlayerMock buyer = player("Hoarder");
        fund(buyer, 500);
        for (int slot = 0; slot < 36; slot++) {
            buyer.getInventory().setItem(slot, new ItemStack(Material.DIRT, 64));
        }
        openMarket();
        CompletableFuture<Result> result = plugin.shop().purchase(buyer, item.id(), 50);
        settle();
        assertEquals(Result.INVENTORY_FULL, result.join());
        assertEquals(500, balance(buyer.getUniqueId()));
        assertEquals(5, plugin.shop().remaining(item.id()));
    }

    @Test
    void aPaidItemIsDeliveredExactlyOnceAfterARestart() {
        ShopItem item = addItem(Material.TOTEM_OF_UNDYING, 80, 5, -1);
        PlayerMock buyer = player("Crashed");
        fund(buyer, 300);
        MarketEvent event = openMarket();
        // the server stops right after the purchase was stored, before the item was handed over
        PurchaseStore.Outcome stored = plugin.database().sync(c -> PurchaseStore.commit(c, "crash-purchase", event.id(), item.id(),
                buyer.getUniqueId(), 80, clock.now()));
        assertTrue(stored.ok());
        assertFalse(buyer.getInventory().contains(Material.TOTEM_OF_UNDYING));
        CompletableFuture<int[]> first = plugin.shop().deliverPending(buyer);
        settle();
        assertEquals(1, first.join()[0]);
        assertEquals(1, buyer.getInventory().all(Material.TOTEM_OF_UNDYING).size());
        CompletableFuture<int[]> again = plugin.shop().deliverPending(buyer);
        settle();
        assertEquals(0, again.join()[0], "nothing left to deliver");
        assertEquals(1, buyer.getInventory().all(Material.TOTEM_OF_UNDYING).size());
        assertEquals(220, balance(buyer.getUniqueId()), "charged once");
    }

    @Test
    void aDeliveryWhoseConfirmationWasLostIsNotRepeated() {
        ShopItem item = addItem(Material.ELYTRA, 80, 5, -1);
        PlayerMock buyer = player("Lucky");
        fund(buyer, 300);
        MarketEvent event = openMarket();
        plugin.database().sync(c -> PurchaseStore.commit(c, "lost-confirmation", event.id(), item.id(), buyer.getUniqueId(), 80, clock.now()));
        CompletableFuture<int[]> first = plugin.shop().deliverPending(buyer);
        settle();
        assertEquals(1, first.join()[0]);
        // pretend the database never heard that the item arrived (crash between the two steps)
        plugin.database().sync(c -> {
            try (var ps = c.prepareStatement("UPDATE purchases SET status = 'PENDING', delivered_at = NULL WHERE id = 'lost-confirmation'")) {
                ps.executeUpdate();
            }
            return null;
        });
        CompletableFuture<int[]> second = plugin.shop().deliverPending(buyer);
        settle();
        assertEquals(1, second.join()[0], "it is reconciled as delivered");
        assertEquals(1, buyer.getInventory().all(Material.ELYTRA).size(), "but the player does not get a second item");
        assertTrue(plugin.database().sync(c -> PurchaseStore.pending(c, buyer.getUniqueId())).isEmpty());
    }

    @Test
    void shopEditsAreSavedImmediatelyAndSurviveARestart() {
        ItemStack named = new ItemStack(Material.BLAZE_ROD);
        named.editMeta(meta -> meta.displayName(Component.text("Smuggled Wand")));
        CompletableFuture<ShopItem> added = plugin.shop().add(named, 100);
        settle();
        ShopItem edited = added.join().withPrice(999).withStock(7).withPlayerLimit(2).withRarity(ShopItem.Rarity.LEGENDARY)
                .withCategory("Magic").withFeatured(true).withRotations(Set.of("default"));
        plugin.shop().update(edited);
        settle();
        server.getPluginManager().disablePlugin(plugin);
        server.getPluginManager().enablePlugin(plugin);
        start();
        ShopItem loaded = plugin.shop().item(edited.id());
        assertEquals(999, loaded.price());
        assertEquals(7, loaded.stock());
        assertEquals(2, loaded.playerLimit());
        assertEquals(ShopItem.Rarity.LEGENDARY, loaded.rarity());
        assertEquals("magic", loaded.category());
        assertTrue(loaded.featured());
        assertEquals("Smuggled Wand", Text.plain(plugin.shop().stack(loaded).getItemMeta().displayName()));
        plugin.shop().delete(loaded.id());
        settle();
        assertNull(plugin.shop().item(loaded.id()));
    }

    // ---------------------------------------------------------------- discovery, teleport, placeholders

    @Test
    void reachingTheMerchantCountsOncePerPlayerAndNeverRevealsCoordinates() {
        MarketEvent event = openMarket();
        PlayerMock finder = player("Finder");
        finder.setLocation(new Location(world, 1004, 70, -2003));
        advance(2000);
        advance(2000);
        List<BlackMarketDiscoverEvent> found = recorder.of(BlackMarketDiscoverEvent.class);
        assertEquals(1, found.size());
        assertTrue(found.get(0).isFirst());
        assertEquals(finder.getUniqueId(), event.discoveredBy());
        assertTrue(plugin.market().hasDiscovered(finder.getUniqueId()));
        String chat = "";
        Component line;
        while ((line = finder.nextComponentMessage()) != null) {
            chat += Text.plain(line) + "\n";
        }
        assertTrue(chat.contains("found"), chat);
        assertFalse(chat.contains("1000") || chat.contains("2000.5") || chat.contains("-2000"), "chat must not contain the position: " + chat);
        assertEquals(1, map.registered(MapService.HUNT_LAYER).size(), "by default the map never shows the exact place");
    }

    private boolean blocked(PlayerMock p, Location from, Location to, TeleportCause cause) {
        PlayerTeleportEvent event = new PlayerTeleportEvent(p, from, to, cause);
        plugin.teleportGuard().onTeleport(event);
        return event.isCancelled();
    }

    @Test
    void teleportingNextToTheMerchantIsBlockedButNormalPlayIsNot() {
        openMarket();
        PlayerMock p = player("Jumper");
        Location far = new Location(world, 9000, 70, 9000);
        Location near = new Location(world, 1050, 70, -2040);
        Location edge = new Location(world, 1000.5 + 151, 70, -2000.5);
        assertTrue(blocked(p, far, near, TeleportCause.COMMAND), "/home or /tpa into the area");
        assertTrue(blocked(p, far, near, TeleportCause.PLUGIN));
        assertFalse(blocked(p, far, edge, TeleportCause.COMMAND), "just outside the 150 block radius");
        assertFalse(blocked(p, far, near, TeleportCause.ENDER_PEARL), "ender pearls are gameplay");
        assertFalse(blocked(p, far, new Location(world, 8000, 70, 8000), TeleportCause.COMMAND), "unrelated teleports");
        assertFalse(blocked(p, near, far, TeleportCause.PLUGIN), "leaving, for example into a minigame");
        assertFalse(blocked(p, far, near, TeleportCause.PLUGIN), "and coming back afterwards");
        PlayerMock staff = player("Staff");
        staff.setOp(true);
        assertFalse(blocked(staff, far, near, TeleportCause.COMMAND), "staff bypass");
        assertEquals(2, plugin.teleportGuard().blocked());
        plugin.market().close("ADMIN");
        advance(4000);
        assertFalse(blocked(player("After"), far, near, TeleportCause.COMMAND), "no market, no restriction");
    }

    @Test
    void placeholdersAndApiReportTheMarket() {
        BlackMarketApi api = server.getServicesManager().load(BlackMarketApi.class);
        PlayerMock p = player("Viewer");
        fund(p, 1234);
        assertEquals("no", Placeholders.resolve(plugin, p.getUniqueId(), "active"));
        assertEquals("0", Placeholders.resolve(plugin, p.getUniqueId(), "search_radius"));
        assertEquals("-", Placeholders.resolve(plugin, null, "time_remaining"));
        assertFalse(api.isMarketActive());
        assertTrue(api.secondsUntilNextSpawn() > 0);
        openMarket();
        assertEquals("yes", Placeholders.resolve(plugin, p.getUniqueId(), "active"));
        assertEquals("2000", Placeholders.resolve(plugin, p.getUniqueId(), "search_radius"));
        assertEquals("1800", Placeholders.resolve(plugin, null, "time_remaining_seconds"));
        assertEquals("1234", Placeholders.resolve(plugin, p.getUniqueId(), "balance"));
        assertEquals("1,234", Placeholders.resolve(plugin, p.getUniqueId(), "balance_formatted"));
        assertEquals("0", Placeholders.resolve(plugin, null, "balance"), "safe value without a player");
        assertNull(Placeholders.resolve(plugin, p.getUniqueId(), "no_such_placeholder"));
        assertTrue(api.isMarketActive());
        assertEquals(2000, api.searchRadius());
        assertEquals(1800, api.secondsRemaining());
        assertEquals("ACTIVE", api.state());
        CompletableFuture<Boolean> gift = api.give(p.getUniqueId(), 66, "test");
        settle();
        assertTrue(gift.join());
        assertEquals(1300, api.cachedBalance(p.getUniqueId()));
        CompletableFuture<Boolean> tooMuch = api.take(p.getUniqueId(), 99_999, "test");
        settle();
        assertFalse(tooMuch.join());
    }

    // ---------------------------------------------------------------- permissions and commands

    @Test
    void playersCannotUseStaffOrConsoleCommands() {
        PlayerMock p = player("Normal");
        PlayerMock target = player("Target");
        assertFalse(p.hasPermission("blackmarket.admin"));
        assertTrue(p.hasPermission("blackmarket.shop"));
        assertTrue(p.hasPermission("blackmarket.quests"));
        assertFalse(p.hasPermission("blackmarket.teleport.bypass"));
        p.performCommand("blackmarket admin spawn here");
        p.performCommand("blackmarket admin despawn");
        p.performCommand("dirtymoney admin give Target 500");
        p.performCommand("dirtymoney admin set Normal 500");
        p.performCommand("bmreward Normal m1 victory hexfall");
        settle();
        assertEquals(MarketState.SCHEDULING, plugin.market().state());
        assertEquals(0, balance(target.getUniqueId()));
        assertEquals(0, balance(p.getUniqueId()));
        // even an operator cannot run the console-only commands as a player
        p.setOp(true);
        p.performCommand("bmreward Normal m1 victory hexfall");
        p.performCommand("bmquest Normal server_event 1");
        settle();
        assertEquals(0, balance(p.getUniqueId()), "console-only commands never work for players");
    }

    @Test
    void staffAndConsoleCommandsWork() {
        PlayerMock target = player("Target");
        server.dispatchCommand(server.getConsoleSender(), "dirtymoney admin give Target 500");
        settle();
        server.dispatchCommand(server.getConsoleSender(), "dirtymoney admin remove Target 120");
        settle();
        assertEquals(380, balance(target.getUniqueId()));
        for (String bad : List.of("-5", "1.5", "abc", "99999999999", "1e5")) {
            server.dispatchCommand(server.getConsoleSender(), "dirtymoney admin give Target " + bad);
            settle();
        }
        server.dispatchCommand(server.getConsoleSender(), "dirtymoney admin remove Target 9999");
        settle();
        assertEquals(380, balance(target.getUniqueId()), "invalid or impossible changes do nothing");
        server.dispatchCommand(server.getConsoleSender(), "dirtymoney admin set Target 42");
        settle();
        assertEquals(42, balance(target.getUniqueId()));

        server.dispatchCommand(server.getConsoleSender(), "bmreward Target match-9 victory hexfall skript");
        server.dispatchCommand(server.getConsoleSender(), "bmreward Target match-9 victory hexfall skript");
        server.dispatchCommand(server.getConsoleSender(), "bmreward Target match-9 participation hexfall skript");
        settle();
        assertEquals(42 + 25 + 5, balance(target.getUniqueId()), "the repeated report paid nothing");

        PlayerMock staff = player("Staff");
        staff.setOp(true);
        staff.performCommand("blackmarket admin schedule 2");
        long wait = plugin.market().nextSpawnAt() - clock.now();
        assertEquals(2 * MINUTE, wait);
        staff.performCommand("blackmarket admin spawn here");
        settle();
        assertEquals(MarketState.ACTIVE, plugin.market().state());
        staff.performCommand("blackmarket admin despawn");
        assertEquals(MarketState.CLOSING, plugin.market().state());
    }

    @Test
    void customQuestProgressComesFromTheConsoleCommand() {
        plugin.setConfig("quests.yml", "quests.server_event.enabled", true);
        plugin.setConfig("quests.yml", "settings.weekly-active", 0);
        PlayerMock p = player("Quester");
        server.dispatchCommand(server.getConsoleSender(), "bmquest Quester server_event 1");
        settle();
        assertEquals(1, plugin.quests().claimableCount(p.getUniqueId()));
        var claim = plugin.quests().claim(p.getUniqueId(), "server_event");
        settle();
        assertEquals(50, claim.join().money().applied());
        assertEquals(50, plugin.money().cached(p.getUniqueId()));
        assertTrue(plugin.quests().views(p.getUniqueId(), Period.WEEKLY, q -> true).stream().anyMatch(v -> v.claimed()));
    }

    // ---------------------------------------------------------------- optional exchange with the normal economy

    /** A normal economy with one account per player, in place of Vault. */
    static final class FakeEconomy implements MoneyBridge {
        final Map<UUID, Double> accounts = new HashMap<>();
        boolean refundCalled;

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String describe() {
            return "fake";
        }

        @Override
        public boolean has(OfflinePlayer player, double amount) {
            return accounts.getOrDefault(player.getUniqueId(), 0.0) >= amount;
        }

        @Override
        public boolean withdraw(OfflinePlayer player, double amount) {
            if (!has(player, amount)) {
                return false;
            }
            accounts.merge(player.getUniqueId(), -amount, Double::sum);
            return true;
        }

        @Override
        public boolean refund(OfflinePlayer player, double amount) {
            refundCalled = true;
            accounts.merge(player.getUniqueId(), amount, Double::sum);
            return true;
        }

        @Override
        public String format(double amount) {
            return "$" + amount;
        }
    }

    @Test
    void theNormalEconomyIsNeverTouchedUnlessTheExchangeIsSwitchedOn() {
        FakeEconomy economy = new FakeEconomy();
        plugin.useMoneyBridge(economy);
        PlayerMock p = player("Trader");
        economy.accounts.put(p.getUniqueId(), 10_000.0);
        p.performCommand("dirtymoney exchange 5");
        settle();
        assertEquals(10_000.0, economy.accounts.get(p.getUniqueId()), "exchange is off by default");
        assertEquals(0, balance(p.getUniqueId()));

        plugin.setConfig("integrations.yml", "vault.exchange.enabled", true);
        p.performCommand("dirtymoney exchange 5");
        settle();
        assertEquals(9_500.0, economy.accounts.get(p.getUniqueId()), "5 Dirty Money at 100 each");
        assertEquals(5, balance(p.getUniqueId()));
        for (String bad : List.of("0", "-3", "1.5", "5000", "abc")) {
            p.performCommand("dirtymoney exchange " + bad);
            settle();
        }
        p.performCommand("dirtymoney exchange 96");
        settle();
        assertEquals(9_500.0, economy.accounts.get(p.getUniqueId()), "invalid amounts and amounts the player cannot pay change nothing");
        assertEquals(5, balance(p.getUniqueId()));
    }

    @Test
    void aFailedExchangeGivesTheServerMoneyBack() {
        FakeEconomy economy = new FakeEconomy();
        plugin.useMoneyBridge(economy);
        plugin.setConfig("integrations.yml", "vault.exchange.enabled", true);
        PlayerMock p = player("Rich");
        economy.accounts.put(p.getUniqueId(), 10_000.0);
        // the Dirty Money balance is already at the maximum, so nothing can be added
        plugin.setConfig("config.yml", "economy.max-balance", 1000);
        fund(p, 1000);
        p.performCommand("dirtymoney exchange 5");
        settle();
        assertTrue(economy.refundCalled, "the payment was returned");
        assertEquals(10_000.0, economy.accounts.get(p.getUniqueId()));
        assertEquals(1000, balance(p.getUniqueId()));
    }

    // ---------------------------------------------------------------- admin gui

    @Test
    void adminMenuChangesAreSavedToTheFileAndAppliedAtOnce() throws Exception {
        PlayerMock staff = player("Admin");
        staff.setOp(true);
        Menu menu = AdminMenus.market(plugin, staff);
        menu.open(staff);
        assertTrue(plugin.configs().main().getBoolean("market.auto-events"));
        var click = staff.simulateInventoryClick(10);
        assertTrue(click.isCancelled(), "items can never be taken out of a menu");
        assertFalse(plugin.configs().main().getBoolean("market.auto-events"), "the toggle changed the setting");
        String onDisk = Files.readString(plugin.configs().file("config.yml").path());
        assertTrue(onDisk.contains("auto-events: false"), "and wrote it to config.yml");
        assertTrue(onDisk.contains("# Markets appear by themselves."), "comments in the file are kept");
        advance(1000);
        assertEquals(MarketState.INACTIVE, plugin.market().state(), "automatic markets stopped without a restart");
        staff.simulateInventoryClick(10);
        advance(1000);
        assertEquals(MarketState.SCHEDULING, plugin.market().state());
        // a number setting: duration +5 minutes
        staff.simulateInventoryClick(13);
        assertEquals(35.0, plugin.configs().main().getDouble("market.duration-minutes"));
    }

    @Test
    void mapSettingsFromTheGuiAreValidated() {
        assertNull(plugin.setConfig("map.yml", "style.fill-color", "#00FF00"));
        assertEquals(0x00FF00, plugin.map().settings().fillRgb());
        // a stage list that breaks the rules is not used
        plugin.setConfig("map.yml", "stages", List.of(Map.of("at-minutes", 0, "radius", 300), Map.of("at-minutes", 5, "radius", 800)));
        assertEquals(4, plugin.map().settings().stages().size(), "invalid stages fall back to the defaults");
        assertFalse(plugin.map().settings().problems().isEmpty());
        plugin.setConfig("map.yml", "stages", List.of(Map.of("at-minutes", 0, "radius", 800), Map.of("at-minutes", 5, "radius", 300)));
        assertEquals(2, plugin.map().settings().stages().size());
        MarketEvent event = openMarket();
        assertEquals(2, event.plan().size());
        assertEquals(800, map.registered(MapService.HUNT_LAYER).get(0).radius());
        // switching the map off removes the zone, the market itself goes on
        plugin.setConfig("map.yml", "enabled", false);
        assertTrue(map.registered(MapService.HUNT_LAYER).isEmpty());
        assertEquals(MarketState.ACTIVE, plugin.market().state());
    }

    @Test
    void everyCategoryOfTheAdminMenuOpens() {
        PlayerMock staff = player("Admin");
        staff.setOp(true);
        addItem(Material.DIAMOND, 10, 1, 1);
        openMarket();
        List<Menu> menus = List.of(AdminMenus.main(plugin, staff), AdminMenus.market(plugin, staff),
                AdminMenus.shopEditor(plugin, staff, new int[1]), AdminMenus.shopItem(plugin, staff, 1, new int[1]),
                AdminMenus.shopSettings(plugin, staff), AdminMenus.economy(plugin, staff), AdminMenus.minigames(plugin, staff),
                AdminMenus.quests(plugin, staff, new int[1]), AdminMenus.npc(plugin, staff), AdminMenus.map(plugin, staff),
                AdminMenus.stages(plugin, staff), AdminMenus.announcements(plugin, staff), AdminMenus.location(plugin, staff),
                AdminMenus.status(plugin, staff), AdminMenus.diagnostics(plugin, staff));
        for (Menu menu : menus) {
            menu.open(staff);
            settle();
            assertTrue(menu.getInventory().getContents().length >= 27);
            assertNotNull(menu.getInventory().getItem(0), "menus are filled completely");
        }
        // players without the category permission get no button
        PlayerMock limited = player("Helper");
        limited.addAttachment(plugin, "blackmarket.admin", true);
        assertFalse(AdminMenus.allowed(limited, "economy"));
        assertFalse(AdminMenus.allowed(limited, "shop"));
        limited.addAttachment(plugin, "blackmarket.admin.shop", true);
        assertTrue(AdminMenus.allowed(limited, "shop"));
    }

    // ---------------------------------------------------------------- Arcade bridge

    private static SessionView session(String id, Set<UUID> players, long seconds, boolean test) {
        return new SessionView() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public String gameId() {
                return "hexfall";
            }

            @Override
            public Set<UUID> participants() {
                return players;
            }

            @Override
            public long elapsedSeconds() {
                return seconds;
            }

            @Override
            public boolean isTestSession() {
                return test;
            }
        };
    }

    /** Reloads the plugin with a plugin called Arcade present, so the bridge connects. */
    private void withArcade() {
        MockBukkit.unmock();
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        MockBukkit.createMockPlugin("Arcade");
        clock = new TimeSource.Manual(START);
        plugin = MockBukkit.load(BlackMarketPlugin.class, clock, new TextCodec());
        recorder = new Recorder();
        server.getPluginManager().registerEvents(recorder, plugin);
        start();
    }

    @Test
    void arcadeMatchesPayEveryPlayerOnce() {
        withArcade();
        assertTrue(plugin.arcadeStatus().startsWith("hooked"), plugin.arcadeStatus());
        // all quests active, so the quest checks below do not depend on today's selection
        plugin.setConfig("quests.yml", "settings.daily-active", 0);
        plugin.setConfig("quests.yml", "settings.weekly-active", 0);
        PlayerMock a = player("A");
        PlayerMock b = player("B");
        PlayerMock c = player("C");
        Set<UUID> all = Set.of(a.getUniqueId(), b.getUniqueId(), c.getUniqueId());
        List<UUID> ranking = List.of(b.getUniqueId(), c.getUniqueId(), a.getUniqueId());
        ArcadeMatchEndEvent end = new ArcadeMatchEndEvent(session("match-1", all, 95, false), ranking, ArcadeMatchEndEvent.Outcome.COMPLETED);
        server.getPluginManager().callEvent(end);
        settle();
        assertEquals(5 + 25, balance(b.getUniqueId()), "winner: participation + victory");
        assertEquals(5 + 12, balance(c.getUniqueId()), "second place");
        assertEquals(5 + 6, balance(a.getUniqueId()), "third place");
        // the same match reported again (reload, duplicate event): nothing more is paid
        server.getPluginManager().callEvent(end);
        server.getPluginManager().callEvent(new ArcadeMatchEndEvent(session("match-1", all, 95, false), ranking,
                ArcadeMatchEndEvent.Outcome.COMPLETED));
        settle();
        assertEquals(30, balance(b.getUniqueId()));
        assertEquals(17, balance(c.getUniqueId()));
        assertEquals(11, balance(a.getUniqueId()));
        assertTrue(plugin.minigames().duplicateCount() >= 6);
        // playing and winning also count for quests
        assertEquals(1, questProgress(b, Period.DAILY, "arcade_player"));
        assertEquals(1, questProgress(b, Period.WEEKLY, "weekly_champion"));
        assertEquals(0, questProgress(c, Period.WEEKLY, "weekly_champion"), "only the winner wins");
    }

    private int questProgress(PlayerMock p, Period period, String quest) {
        return plugin.quests().views(p.getUniqueId(), period, q -> true).stream().filter(v -> v.quest().id().equals(quest))
                .mapToInt(v -> v.progress()).sum();
    }

    @Test
    void arcadeTestMatchesCancelledMatchesAndTinyMatchesPayNothing() {
        withArcade();
        PlayerMock a = player("A");
        PlayerMock b = player("B");
        Set<UUID> two = Set.of(a.getUniqueId(), b.getUniqueId());
        List<UUID> ranking = List.of(a.getUniqueId(), b.getUniqueId());
        server.getPluginManager().callEvent(new ArcadeMatchEndEvent(session("t1", two, 95, true), ranking, ArcadeMatchEndEvent.Outcome.COMPLETED));
        server.getPluginManager().callEvent(new ArcadeMatchEndEvent(session("t2", two, 95, false), List.of(), ArcadeMatchEndEvent.Outcome.CANCELLED));
        server.getPluginManager().callEvent(new ArcadeMatchEndEvent(session("t3", two, 95, false), ranking, ArcadeMatchEndEvent.Outcome.ERROR));
        server.getPluginManager().callEvent(new ArcadeMatchEndEvent(session("t4", Set.of(a.getUniqueId()), 95, false),
                List.of(a.getUniqueId()), ArcadeMatchEndEvent.Outcome.COMPLETED));
        server.getPluginManager().callEvent(new ArcadeMatchEndEvent(session("t5", two, 3, false), ranking, ArcadeMatchEndEvent.Outcome.COMPLETED));
        settle();
        assertEquals(0, balance(a.getUniqueId()));
        assertEquals(0, balance(b.getUniqueId()));
        plugin.setConfig("rewards.yml", "minigames.arcade.enabled", false);
        server.getPluginManager().callEvent(new ArcadeMatchEndEvent(session("t6", two, 95, false), ranking, ArcadeMatchEndEvent.Outcome.COMPLETED));
        settle();
        assertEquals(0, balance(a.getUniqueId()), "switched off in rewards.yml");
    }

    @Test
    void rewardStudioActionPaysOnceAndIsAcknowledged() {
        withArcade();
        PlayerMock a = player("A");
        ArcadeRewardActionEvent action = new ArcadeRewardActionEvent("dirtymoney", Map.of("amount", "75"), a.getUniqueId(), "hexfall", "m-5", 1, false);
        server.getPluginManager().callEvent(action);
        settle();
        assertTrue(action.isHandled(), "the Arcade must hear that the action ran");
        assertEquals(75, balance(a.getUniqueId()));
        server.getPluginManager().callEvent(new ArcadeRewardActionEvent("dirtymoney", Map.of("amount", "75"), a.getUniqueId(), "hexfall", "m-5", 1, false));
        settle();
        assertEquals(75, balance(a.getUniqueId()), "a repeated event pays nothing");
        ArcadeRewardActionEvent test = new ArcadeRewardActionEvent("dirtymoney", Map.of("amount", "500"), a.getUniqueId(), "hexfall", "m-6", 1, true);
        server.getPluginManager().callEvent(test);
        settle();
        assertTrue(test.isHandled());
        assertEquals(75, balance(a.getUniqueId()), "the Test button pays nothing");
        ArcadeRewardActionEvent other = new ArcadeRewardActionEvent("vip_crate", Map.of(), a.getUniqueId(), "hexfall", "m-7", 1, false);
        ArcadeRewardActionEvent bad = new ArcadeRewardActionEvent("dirtymoney", Map.of("amount", "-5"), a.getUniqueId(), "hexfall", "m-8", 1, false);
        server.getPluginManager().callEvent(other);
        server.getPluginManager().callEvent(bad);
        settle();
        assertFalse(other.isHandled(), "actions of other plugins are left alone");
        assertFalse(bad.isHandled(), "an invalid amount is reported to the Arcade as not handled");
        assertEquals(75, balance(a.getUniqueId()));
    }

    @Test
    void messageKeysUsedInTheCodeExistInMessagesFile() throws Exception {
        // every literal message key in the source must exist, so players never see "Missing message"
        Pattern pattern = Pattern.compile(
                "(?:\\.send\\([a-zA-Z]+, |\\bm\\.get\\(|messages\\(\\)\\.get\\(|\\.raw\\(|\\.rawList\\(|\\.announce\\()\"([a-z]+(?:[.-][a-z0-9-]+)*)\"");
        List<String> missing = new ArrayList<>();
        try (var files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                var matcher = pattern.matcher(Files.readString(file));
                while (matcher.find()) {
                    String key = matcher.group(1);
                    // announce("spawned") reads announcements.spawned; everything else is a full key
                    if (!plugin.configs().messages().contains(key) && !plugin.configs().messages().contains("announcements." + key)) {
                        missing.add(file.getFileName() + ": " + key);
                    }
                }
            }
        }
        assertTrue(missing.isEmpty(), "message keys missing from messages.yml: " + missing);
        for (Result r : Result.values()) {
            assertTrue(plugin.configs().messages().contains("shop.result." + r.name().toLowerCase().replace('_', '-')), r.name());
        }
        for (var status : QuestStore.ClaimStatus.values()) {
            assertTrue(plugin.configs().messages().contains("quests.result." + status.name().toLowerCase().replace('_', '-')), status.name());
        }
        for (var status : AuctionStore.BidStatus.values()) {
            String key = "auction.bid-" + (status == AuctionStore.BidStatus.OK ? "ok"
                    : status.name().toLowerCase().replace('_', '-'));
            assertTrue(plugin.configs().messages().contains(key), key);
        }
    }
}
