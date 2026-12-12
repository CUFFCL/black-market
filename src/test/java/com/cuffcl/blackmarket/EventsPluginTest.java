package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.auction.AuctionService;
import com.cuffcl.blackmarket.auction.AuctionStore;
import com.cuffcl.blackmarket.auction.InventoryGroups;
import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.gui.EventMenus;
import com.cuffcl.blackmarket.map.MapHook;
import com.cuffcl.blackmarket.map.MapServiceFake;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Teleports;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.util.TimeSource;
import com.cuffcl.blackmarket.zone.Circle;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Item;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.CompassMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.RegisteredListener;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 1.0.3 on the whole plugin: market tiers, first finder rewards and the auction (the tracker was removed in 1.0.8). */
class EventsPluginTest {
    private static final long START = 1_800_000_000_000L;
    private static final long SECOND = 1000L;
    private static final long MINUTE = 60_000L;

    private ServerMock server;
    private World world;
    private World arenaWorld;
    private TimeSource.Manual clock;
    private BlackMarketPlugin plugin;
    private MapServiceFake.Hook mapHook;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        // the mock server has no asynchronous teleport: use the synchronous one
        Teleports.use((p, l) -> CompletableFuture.completedFuture(p.teleport(l)));
        world = server.addSimpleWorld("world");
        arenaWorld = server.addSimpleWorld("auction");
        clock = new TimeSource.Manual(START);
        plugin = MockBukkit.load(BlackMarketPlugin.class, clock, new PluginTest.TextCodec());
        start();
        plugin.setConfig("config.yml", "announcements.min-gap-seconds", 0);
        // the tests open markets at a fixed spot (a staff placement); let those pay the first finder reward
        plugin.setConfig("events.yml", "first-finder.staff-placed-markets", true);
    }

    private void start() {
        server.getScheduler().performTicks(21);
        mapHook = new MapServiceFake.Hook();
        plugin.map().attach(mapHook, clock.now());
    }

    @AfterEach
    void tearDown() {
        Teleports.use(null);
        if (MockBukkit.isMocked()) {
            MockBukkit.unmock();
        }
    }

    private void settle() {
        for (int i = 0; i < 6; i++) {
            plugin.database().drain();
            server.getScheduler().performOneTick();
        }
    }

    private void advance(long millis) {
        clock.advance(millis);
        server.getScheduler().performTicks(20);
        settle();
    }

    private static String text(PlayerMock p) {
        StringBuilder sb = new StringBuilder();
        Component c;
        while ((c = p.nextComponentMessage()) != null) {
            sb.append(Text.plain(c)).append('\n');
        }
        return sb.toString();
    }

    private PlayerMock player(String name) {
        PlayerMock p = server.addPlayer(name);
        settle();
        text(p);
        return p;
    }

    private ShopItem shopItem(Material type, ShopItem.Rarity rarity) {
        ShopItem[] saved = new ShopItem[1];
        plugin.shop().add(new ItemStack(type), 10).thenAccept(i -> saved[0] = i);
        settle();
        plugin.shop().update(saved[0].withRarity(rarity));
        settle();
        return plugin.shop().item(saved[0].id());
    }

    private long balance(PlayerMock p) {
        return plugin.database().<Long>sync(c -> EconomyStore.balance(c, p.getUniqueId()));
    }

    private MarketEvent openMarket(String tier) {
        String[] error = {"pending"};
        plugin.market().spawn(new Location(world, 1000.5, 70, -2000.5), tier).thenAccept(e -> error[0] = e);
        settle();
        assertNull(error[0], "the market opened");
        return plugin.market().current();
    }

    // ---------------------------------------------------------------- special markets

    @Test
    void aMythicMarketIsOnlyOpenedWhenAMythicItemExists() {
        for (int i = 0; i < 5; i++) {
            shopItem(Material.STONE, ShopItem.Rarity.COMMON);
        }
        MarketEvent e = openMarket("mythic");
        assertEquals("normal", e.tier(), "no mythic, legendary or rare item: nothing special is promised");
        plugin.market().close("TEST");
        advance(10 * SECOND);
        ShopItem mythic = shopItem(Material.NETHER_STAR, ShopItem.Rarity.MYTHIC);
        PlayerMock p = player("Watcher");
        MarketEvent m = openMarket("mythic");
        assertEquals("mythic", m.tier());
        assertTrue(plugin.shop().onSale().stream().anyMatch(i -> i.id() == mythic.id()), "the promised mythic item is in stock");
        advance(SECOND);
        String out = text(p);
        assertTrue(out.contains("MYTHIC") && out.contains("has surfaced"), out);
        assertFalse(out.contains("1000") || out.contains("-2000"), "never the coordinates: " + out);
        assertEquals("Mythic Black Market", plugin.map().shown().title(), "the live map shows the tier, not the place");
    }

    @Test
    void theTierIsRememberedAcrossARestart() {
        shopItem(Material.DIAMOND, ShopItem.Rarity.LEGENDARY);
        openMarket("legendary");
        plugin.database().drain();
        server.getPluginManager().disablePlugin(plugin);
        server.getPluginManager().enablePlugin(plugin);
        start();
        assertTrue(plugin.market().active());
        assertEquals("legendary", plugin.market().currentTier().id());
    }

    @Test
    void theOldLocationHintsAreGone() {
        PlayerMock p = player("Listener");
        openMarket(null);
        advance(SECOND);
        text(p);
        for (int i = 0; i < 30; i++) {
            advance(MINUTE);
        }
        assertFalse(text(p).contains("A clue has been discovered"));
    }

    // ---------------------------------------------------------------- first finder

    @Test
    void theFirstFinderIsPaidOnceEvenAfterARestart() {
        PlayerMock finder = player("Finder");
        PlayerMock second = player("Second");
        MarketEvent e = openMarket(null);
        long before = balance(finder);
        finder.setLocation(new Location(world, 1003, 70, -2002));
        advance(3 * SECOND);
        advance(SECOND);
        assertEquals(before + 25, balance(finder), "25 Dirty Money by default: " + text(finder) + " discovered=" + e.discoveredBy());
        assertEquals(finder.getUniqueId(), e.discoveredBy());
        second.setLocation(new Location(world, 1002, 70, -2001));
        advance(3 * SECOND);
        assertEquals(0, balance(second), "only the first finder");
        plugin.database().drain();
        server.getPluginManager().disablePlugin(plugin);
        server.getPluginManager().enablePlugin(plugin);
        start();
        finder.setLocation(new Location(world, 1001, 70, -2001));
        advance(3 * SECOND);
        assertEquals(before + 25, balance(finder), "no second payment after a restart");
    }

    @Test
    void staffWhoLookedUpThePositionCannotTakeTheReward() {
        PlayerMock staff = player("Staff");
        staff.setOp(true);
        PlayerMock player = player("Player");
        openMarket(null);
        staff.setLocation(new Location(world, 1001, 70, -2001));
        advance(3 * SECOND);
        assertEquals(0, balance(staff), "ops are exempt by default");
        assertNull(plugin.market().current().discoveredBy(), "and do not take the first-finder place");
        player.setLocation(new Location(world, 1001, 70, -2001));
        advance(3 * SECOND);
        assertEquals(25, balance(player));
    }

    @Test
    void aMarketPlacedByStaffPaysNoRewardByDefault() {
        plugin.setConfig("events.yml", "first-finder.staff-placed-markets", false);
        PlayerMock p = player("Player");
        plugin.market().spawn(new Location(world, 1000.5, 70, -2000.5));
        settle();
        // spawn(Location) is a staff placement through the API as well
        MarketEvent e = plugin.market().current();
        assertNotNull(e);
        p.setLocation(new Location(world, 1001, 70, -2001));
        advance(3 * SECOND);
        assertTrue(e.staffPlaced());
        assertEquals(0, balance(p), "staff know where a hand-placed market is: no reward");
    }

    // ---------------------------------------------------------------- the tracker is gone (1.0.8)

    @Test
    void theTrackerIsGoneAndTheLiveMapStillShowsTheSearchZone() throws Exception {
        PlayerMock p = player("Hunter");
        MarketEvent e = openMarket(null);
        // every old command word is just an unknown command now: nothing is given
        for (String word : List.of("tracker", "track", "compass")) {
            p.performCommand("bm " + word);
            settle();
            assertTrue(text(p).contains("Unknown command"), word);
            p.performCommand("blackmarket " + word);
            settle();
            assertTrue(text(p).contains("Unknown command"), word);
        }
        assertTrue(Arrays.stream(p.getInventory().getContents()).noneMatch(i -> i != null && i.getType() == Material.COMPASS),
                "no compass is handed out");
        // tab completion and permissions no longer mention it
        List<String> tab = new ArrayList<>(server.getCommandTabComplete(p, "bm "));
        assertFalse(tab.contains("tracker") || tab.contains("track") || tab.contains("compass"), tab.toString());
        assertNull(server.getPluginManager().getPermission("blackmarket.tracker"));
        // no tracker class, listener or menu is left
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.cuffcl.blackmarket.tracker.TrackerService"));
        for (RegisteredListener l : HandlerList.getRegisteredListeners(plugin)) {
            assertFalse(l.getListener().getClass().getName().toLowerCase(Locale.ROOT).contains("tracker"),
                    l.getListener().getClass().getName());
        }
        for (Method m : EventMenus.class.getMethods()) {
            assertFalse(m.getName().toLowerCase(Locale.ROOT).contains("tracker"), m.getName());
        }
        for (String help : plugin.messages().rawList("help.player")) {
            assertFalse(help.toLowerCase(Locale.ROOT).contains("tracker"), help);
        }
        // a tracker compass handed out by an older version is an ordinary item now: it can be dropped, moved
        // and crafted with, and nothing rewrites it when the zone changes
        ItemStack old = new ItemStack(Material.COMPASS);
        CompassMeta meta = (CompassMeta) old.getItemMeta();
        meta.getPersistentDataContainer().set(new NamespacedKey(plugin, "tracker"), PersistentDataType.BYTE,
                (byte) 1);
        meta.setLodestone(new Location(world, 5, 64, 5));
        meta.setLodestoneTracked(false);
        old.setItemMeta(meta);
        ItemStack plain = new ItemStack(Material.COMPASS);
        p.getInventory().setItem(0, old);
        p.getInventory().setItem(1, plain);
        Item dropped = world.dropItem(p.getLocation(), old.clone());
        PlayerDropItemEvent drop = new PlayerDropItemEvent(p, dropped);
        server.getPluginManager().callEvent(drop);
        assertFalse(drop.isCancelled(), "an old tracker can be dropped like any item");
        advance(10 * MINUTE);
        advance(SECOND);
        assertEquals(old, p.getInventory().getItem(0), "an old tracker is not rewritten when the circle shrinks");
        assertEquals(plain, p.getInventory().getItem(1), "an ordinary compass is never touched");
        // the live map keeps the search zone: one circle, the current one, in the market's world
        List<MapHook.MarkerSpec> circles = new ArrayList<>();
        mapHook.layers.values().forEach(worlds -> worlds.forEach((w, list) -> {
            if (w.equals(world.getName())) {
                circles.addAll(list);
            }
        }));
        assertFalse(circles.isEmpty(), "the search circle is still published");
        Circle now = e.plan().zone(e.phase()).circle();
        assertTrue(circles.stream().anyMatch(c -> Math.abs(c.x() - now.x()) < 0.001 && Math.abs(c.z() - now.z()) < 0.001
                && Math.abs(c.radius() - now.radius()) < 0.001), "the current, shrunken circle is on the map");
        // /map still answers
        p.performCommand("bm help");
        settle();
        String help = text(p);
        assertTrue(help.contains("live map") && !help.toLowerCase(Locale.ROOT).contains("tracker"), help);
    }

    @Test
    void anOlderEventsFileWithATrackerSectionStillLoads() throws Exception {
        File file = new File(plugin.getDataFolder(), "events.yml");
        String old = Files.readString(file.toPath()) + "\ntracker:\n  enabled: true\n  mode: COMPASS\n  cooldown-seconds: 20\n"
                + "  item-name: \"<light_purple>Black Market Tracker\"\n";
        Files.writeString(file.toPath(), old);
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm admin reload"));
        settle();
        assertTrue(plugin.isEnabled());
        PlayerMock p = player("Later");
        p.performCommand("bm tracker");
        settle();
        assertTrue(text(p).contains("Unknown command"));
        assertTrue(plugin.configs().events().contains("tracker"), "the old section is left alone (ignored)");
    }

    // ---------------------------------------------------------------- the auction

    private void arena() {
        plugin.setConfig("auction.yml", "arena.world", "auction");
        plugin.setConfig("auction.yml", "arena.centre", "0 64 0 0 0");
        plugin.setConfig("auction.yml", "arena.audience", List.of("2 64 2 180 0", "-2 64 2 180 0"));
        plugin.setConfig("auction.yml", "arena.auctioneer", "0 65 -5 0 0");
        plugin.setConfig("auction.yml", "arena.display", "0 65 -3 0 0");
        plugin.setConfig("auction.yml", "arena.enabled", true);
        plugin.setConfig("auction.yml", "cinematic.enabled", false);
        plugin.setConfig("auction.yml", "join.window-seconds", 20);
        plugin.setConfig("auction.yml", "timing.bidding-seconds", 30);
        plugin.auction().configure();
    }

    private void auctionItem() {
        plugin.auction().items().add(new ItemStack(Material.TOTEM_OF_UNDYING), ShopItem.Rarity.MYTHIC, 100, 10);
        settle();
    }

    private void give(PlayerMock p, long amount) {
        plugin.money().give(p.getUniqueId(), amount, TxType.ADMIN_GIVE, "test", null, "test");
        settle();
    }

    @Test
    void anAuctionWithoutAValidArenaNeverStarts() {
        auctionItem();
        String[] why = {null};
        plugin.auction().begin(server.getConsoleSender(), null).thenAccept(r -> why[0] = r);
        settle();
        assertNotNull(why[0]);
        assertTrue(why[0].contains("arena"), why[0]);
        assertEquals(AuctionService.Phase.IDLE, plugin.auction().phase());
    }

    @Test
    void aFullAuctionPaysOnceDeliversOnceAndReturnsEveryone() {
        arena();
        auctionItem();
        PlayerMock alice = player("Alice");
        PlayerMock bob = player("Bob");
        PlayerMock idle = player("Idle");
        give(alice, 1000);
        give(bob, 1000);
        Location aliceHome = new Location(world, 50, 70, 50);
        alice.teleport(aliceHome);
        bob.teleport(new Location(world, -50, 70, -50));
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        assertEquals(AuctionService.Phase.GATHERING, plugin.auction().phase());
        assertTrue(text(idle).contains("The Underground Auction is opening."), "announced to everyone");
        alice.performCommand("bm auction join");
        bob.performCommand("bm auction join");
        settle();
        assertEquals(arenaWorld, alice.getWorld(), "opt-in players are moved to the arena");
        assertEquals(world, idle.getWorld(), "nobody is moved without opting in");
        assertEquals(2, plugin.auction().participants());
        advance(21 * SECOND);
        assertEquals(AuctionService.Phase.BIDDING, plugin.auction().phase());
        alice.performCommand("bm auction bid 100");
        settle();
        assertEquals(900, balance(alice));
        bob.performCommand("bm auction bid 150");
        settle();
        assertEquals(1000, balance(alice), "outbid: refunded");
        assertEquals(850, balance(bob));
        // click spam: many bids at once never charge twice
        for (int i = 0; i < 10; i++) {
            alice.performCommand("bm auction bid 200");
        }
        settle();
        assertEquals(800, balance(alice));
        assertEquals(1000, balance(bob));
        idle.performCommand("bm auction bid 5000");
        settle();
        assertEquals(0, balance(idle), "only participants can bid");
        advance(31 * SECOND);
        advance(SECOND);
        assertEquals(800, balance(alice), "the winning bid was charged once");
        for (int i = 0; i < 12; i++) {
            advance(SECOND);
        }
        assertEquals(AuctionService.Phase.IDLE, plugin.auction().phase());
        assertEquals(world, alice.getWorld(), "everyone is returned");
        assertEquals(aliceHome.getBlockX(), alice.getLocation().getBlockX());
        assertEquals(world, bob.getWorld());
        long totems = Arrays.stream(alice.getInventory().getContents())
                .filter(s -> s != null && s.getType() == Material.TOTEM_OF_UNDYING).count();
        assertEquals(1, totems, "the item is delivered once, after leaving the arena");
        assertEquals(0, (long) plugin.database().sync(AuctionStore::escrow)[1]);
        assertEquals(0, (int) plugin.database().<Integer>sync(AuctionStore::participants), "no return positions left behind");
        assertTrue(text(idle).contains("Alice won"), "the winner is announced");
    }

    @Test
    void cancellingOrARestartMidBiddingRefundsEverything() {
        arena();
        auctionItem();
        PlayerMock alice = player("Alice");
        give(alice, 1000);
        String[] why = {"pending"};
        plugin.auction().begin(server.getConsoleSender(), null).thenAccept(r -> why[0] = r);
        settle();
        assertNull(why[0], String.valueOf(why[0]));
        assertEquals(AuctionService.Phase.GATHERING, plugin.auction().phase(), plugin.auction().diagnostics().toString());
        alice.performCommand("bm auction join");
        settle();
        advance(21 * SECOND);
        alice.performCommand("bm auction bid 300");
        settle();
        assertEquals(700, balance(alice), plugin.auction().phase() + " " + text(alice));
        // the server stops in the middle of the bidding
        plugin.database().drain();
        server.getPluginManager().disablePlugin(plugin);
        server.getPluginManager().enablePlugin(plugin);
        assertEquals(1000, balance(alice), "the held bid was refunded when the plugin stopped");
        start();
        settle();
        advance(2 * SECOND);
        assertEquals(1000, balance(alice), "and not refunded twice");
        assertEquals(world, alice.getWorld(), "the participant was sent home after the restart");
        assertEquals(AuctionService.Phase.IDLE, plugin.auction().phase());
        assertTrue(plugin.database().sync(AuctionStore::unfinished).isEmpty());
    }

    @Test
    void aDisconnectedParticipantIsReturnedOnTheirNextJoin() {
        arena();
        auctionItem();
        PlayerMock alice = player("Alice");
        alice.setGameMode(GameMode.SURVIVAL);
        Location home = new Location(world, 77, 70, 77);
        alice.teleport(home);
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        alice.performCommand("bm auction join");
        settle();
        assertEquals(arenaWorld, alice.getWorld());
        alice.disconnect();
        settle();
        plugin.auction().cancel("TEST");
        settle();
        alice.reconnect();
        server.getScheduler().performTicks(40);
        settle();
        assertEquals(world, alice.getWorld(), "back home on the next join");
        assertEquals(77, alice.getLocation().getBlockX());
    }

    @Test
    void joiningIsRefusedWhenItCannotBeDoneSafely() {
        arena();
        auctionItem();
        PlayerMock alice = player("Alice");
        plugin.setConfig("auction.yml", "join.blocked-worlds", List.of("world"));
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        alice.performCommand("bm auction join");
        settle();
        assertTrue(text(alice).contains("cannot join the auction from this world"));
        assertEquals(world, alice.getWorld());
        alice.setGameMode(GameMode.SPECTATOR);
        plugin.setConfig("auction.yml", "join.blocked-worlds", List.of());
        alice.performCommand("bm auction join");
        settle();
        assertEquals(world, alice.getWorld(), "spectators cannot join");
    }

    @Test
    void inventoryGroupsAreReadFromMultiverseInventoriesOwnFile() throws Exception {
        Path dir = Files.createTempDirectory("mvinv");
        assertEquals(InventoryGroups.State.UNVERIFIED, InventoryGroups.read(dir.toFile()).state(), "no file: fail closed");
        Files.writeString(dir.resolve("groups.yml"), "groups:\n  survival:\n    worlds: [world, world_nether]\n    shares: [all]\n"
                + "  events:\n    worlds: [auction]\n");
        InventoryGroups g = InventoryGroups.read(dir.toFile());
        assertEquals(InventoryGroups.State.VERIFIED, g.state());
        assertTrue(g.shared("world", "world_nether"));
        assertFalse(g.shared("world", "auction"), "the auction world has its own inventories");
        assertEquals("events", g.groupOf("AUCTION"));
        Files.writeString(dir.resolve("groups.yml"), "this: [is: not yaml");
        assertEquals(InventoryGroups.State.UNVERIFIED, InventoryGroups.read(dir.toFile()).state());
        assertTrue(InventoryGroups.none().shared("a", "b"), "without the plugin every world shares one inventory");
    }

    @Test
    void auctionPreferencesAreStored() {
        PlayerMock p = player("Viewer");
        p.performCommand("bm auction intro off");
        settle();
        p.performCommand("bm auction effects low");
        settle();
        boolean[] prefs = plugin.database().sync(c -> AuctionStore.prefs(c, p.getUniqueId()));
        assertTrue(prefs[0], "introductions skipped");
        assertTrue(prefs[1], "low effects");
        List<String> tab = new ArrayList<>(server.getCommandTabComplete(p, "bm "));
        assertTrue(tab.contains("auction") && !tab.contains("tracker") && !tab.contains("setup") && !tab.contains("admin"), tab.toString());
    }
}
