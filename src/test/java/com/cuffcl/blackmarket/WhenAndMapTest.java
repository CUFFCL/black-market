package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.location.SpawnWeights;
import com.cuffcl.blackmarket.map.MapServiceFake;
import com.cuffcl.blackmarket.market.EventStore;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.market.MarketState;
import com.cuffcl.blackmarket.market.WhenReport;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.util.TimeSource;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Location;
import org.bukkit.World;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** /blackmarket when, the /map instructions, the market history and the upgrade of untouched messages. */
class WhenAndMapTest {
    /** 18 November 2026, 19:15 in Paris. */
    private static final long START = ZonedDateTime.of(2026, 11, 18, 19, 15, 0, 0, ZoneId.of("Europe/Paris"))
            .toInstant().toEpochMilli();
    private static final long MINUTE = 60_000L;

    private ServerMock server;
    private World world;
    private TimeSource.Manual clock;
    private BlackMarketPlugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        clock = new TimeSource.Manual(START);
        plugin = MockBukkit.load(BlackMarketPlugin.class, clock, new PluginTest.TextCodec());
        start();
    }

    private void start() {
        server.getScheduler().performTicks(21);
        plugin.map().attach(new MapServiceFake.Hook(), clock.now());
    }

    @AfterEach
    void tearDown() {
        if (MockBukkit.isMocked()) {
            MockBukkit.unmock();
        }
    }

    private void settle() {
        for (int i = 0; i < 4; i++) {
            plugin.database().drain();
            server.getScheduler().performOneTick();
        }
    }

    private void advance(long millis) {
        clock.advance(millis);
        server.getScheduler().performTicks(20);
        settle();
    }

    private static List<Component> drain(PlayerMock p) {
        List<Component> out = new ArrayList<>();
        Component c;
        while ((c = p.nextComponentMessage()) != null) {
            out.add(c);
        }
        return out;
    }

    private static String text(List<Component> lines) {
        StringBuilder sb = new StringBuilder();
        lines.forEach(l -> sb.append(Text.plain(l)).append('\n'));
        return sb.toString();
    }

    /** True when some part of the line runs /map when clicked. */
    private static boolean clickableMap(Component line) {
        if (line.clickEvent() != null && line.clickEvent().action() == ClickEvent.Action.RUN_COMMAND
                && line.clickEvent().value().equals("/map")) {
            return true;
        }
        for (Component child : line.children()) {
            if (clickableMap(child)) {
                return true;
            }
        }
        return false;
    }

    private List<Component> when(PlayerMock p) {
        drain(p);
        p.performCommand("bm when");
        return drain(p);
    }

    /** Players never see a clock time, a date or a time zone (1.0.3: an international server). */
    private static void assertNoClock(String out) {
        assertFalse(out.contains("Europe/") || out.contains("America/") || out.contains("UTC") || out.contains("November")
                || out.contains("Staff only") || Pattern.compile("\\b\\d{1,2}:\\d{2}\\b").matcher(out).find(),
                "a player saw a clock time, date or zone: " + out);
    }

    private PlayerMock player(String name) {
        PlayerMock p = server.addPlayer(name);
        settle();
        drain(p);
        return p;
    }

    // ---------------------------------------------------------------- /blackmarket when

    @Test
    void playersSeeOnlyACountdown() {
        PlayerMock p = player("Visitor");
        assertTrue(p.hasPermission("blackmarket.when"), "a normal player may use it");
        assertEquals(MarketState.SCHEDULING, plugin.market().state());
        long next = plugin.market().nextSpawnAt();
        String out = text(when(p));
        assertTrue(out.contains("Next market starts in " + WhenReport.countdown(next, clock.now())), out);
        assertNoClock(out);
        assertTrue(out.contains("/map"), "how to find it, once it appears: " + out);
        assertFalse(out.contains("Planned, not promised"), "one player needed and online, chance 1: nothing in the way");
    }

    @Test
    void theTimeFollowsAStaffChangeAndARestart() {
        PlayerMock p = player("Visitor");
        PlayerMock staff = player("Staff");
        staff.setOp(true);
        staff.performCommand("blackmarket admin schedule 90");
        long expected = START + 90 * MINUTE;
        assertEquals(expected, plugin.market().nextSpawnAt());
        String out = text(when(p));
        assertTrue(out.contains("Next market starts in 1h 30m"), out);
        assertTrue(out.contains("Set by staff"), out);
        assertNoClock(out);
        // staff see the same countdown and nothing else (1.0.5: no exact time, date or zone for anybody)
        staff.performCommand("bm when");
        String staffOut = text(drain(staff));
        assertTrue(staffOut.contains("Next market starts in 1h 30m"), staffOut);
        assertNoClock(staffOut);
        // a time on another day shows the date
        staff.performCommand("blackmarket admin schedule 600");
        out = text(when(p));
        assertTrue(out.contains("Next market starts in 10h 0m"), out);
        assertNoClock(out);
        // after a restart the same time is shown
        plugin.database().drain();
        server.getPluginManager().disablePlugin(plugin);
        clock.advance(5 * MINUTE);
        server.getPluginManager().enablePlugin(plugin);
        start();
        out = text(when(p));
        assertTrue(out.contains("Next market starts in 9h 55m"), "the countdown is right after a restart: " + out);
        assertTrue(out.contains("Set by staff"), "a staff time stays a staff time after the restart: " + out);
    }

    @Test
    void aStaffTimeSurvivesARestartEvenWithAutomaticMarketsOffAndSkipsTheChance() {
        PlayerMock p = player("Visitor");
        PlayerMock staff = player("Staff");
        staff.setOp(true);
        plugin.setConfig("config.yml", "market.auto-events", false);
        plugin.setConfig("config.yml", "market.spawn-chance", 0.0);
        advance(1000);
        staff.performCommand("blackmarket admin schedule 30");
        long expected = clock.now() + 30 * MINUTE;
        plugin.database().drain();
        server.getPluginManager().disablePlugin(plugin);
        clock.advance(2 * MINUTE);
        server.getPluginManager().enablePlugin(plugin);
        start();
        assertEquals(MarketState.SCHEDULING, plugin.market().state(), "the staff time came back");
        assertEquals(expected, plugin.market().nextSpawnAt());
        String out = text(when(p));
        assertTrue(out.contains("Set by staff"), out);
        assertFalse(out.contains("chance"), "a staff time is not subject to the chance: " + out);
        // and it really opens, although the chance is 0
        clock.set(expected + 1000);
        server.getScheduler().performTicks(40);
        settle();
        assertTrue(plugin.market().state().busy(), "the staff market opened after the restart: " + plugin.market().state());
    }

    @Test
    void anOpenMarketShowsItsClosingTime() {
        PlayerMock p = player("Visitor");
        plugin.market().spawn(new Location(world, 1000.5, 70, -2000.5));
        settle();
        MarketEvent event = plugin.market().current();
        assertEquals(START + 30 * MINUTE, event.endsAt());
        advance(4 * MINUTE);
        String out = text(when(p));
        assertTrue(out.contains("Market closes in 26m 0s"), out);
        assertTrue(out.contains("Use /map to find the search zone."), out);
        assertNoClock(out);
        advance(25 * MINUTE + 15_000);
        out = text(when(p));
        assertTrue(out.contains("Market closes in 45s"), out);
    }

    @Test
    void conditionsThatMayStillStopTheMarketAreNamed() {
        plugin.setConfig("config.yml", "market.min-players", 3);
        plugin.setConfig("config.yml", "market.spawn-chance", 0.5);
        PlayerMock p = player("Visitor");
        String out = text(when(p));
        assertTrue(out.contains("Planned, not promised: it needs at least 3 players online; the merchant only comes with a 50% chance"), out);
        // past the planned time, too few players: it says that it waits
        clock.set(plugin.market().nextSpawnAt() + 1000);
        server.getScheduler().performTicks(20);
        out = text(when(p));
        assertTrue(out.contains("waits until at least 3 players are online (now 1)"), out);
    }

    @Test
    void noPlannedMarketIsExplained() {
        PlayerMock p = player("Visitor");
        plugin.setConfig("config.yml", "market.auto-events", false);
        advance(1000);
        assertEquals(MarketState.INACTIVE, plugin.market().state());
        String out = text(when(p));
        assertTrue(out.contains("automatic markets are switched off"), out);
    }

    @Test
    void theZoneSettingIsUsedAndDefaultsToTheServerZone() {
        PlayerMock p = player("Visitor");
        assertEquals(ZoneId.systemDefault(), plugin.time().zone());
        plugin.setConfig("config.yml", "timezone", "Europe/Paris");
        assertEquals(ZoneId.of("Europe/Paris"), plugin.time().zone());
        plugin.setConfig("config.yml", "timezone", "America/New_York");
        long next = plugin.market().nextSpawnAt();
        String out = text(when(p));
        assertTrue(out.contains("Next market starts in " + WhenReport.countdown(next, clock.now())), out);
        assertNoClock(out);
        PlayerMock staff = player("Staff");
        staff.setOp(true);
        String staffOut = text(when(staff));
        assertTrue(staffOut.contains("Next market starts in " + WhenReport.countdown(next, clock.now())), staffOut);
        assertNoClock(staffOut);
        plugin.setConfig("config.yml", "timezone", "Mars/Olympus");
        assertEquals(ZoneId.systemDefault(), plugin.time().zone(), "an unknown zone falls back to the server's zone");
    }

    @Test
    void whenIsInTheHelpAndTabCompletion() {
        PlayerMock p = player("Visitor");
        p.performCommand("blackmarket help");
        String help = text(drain(p));
        assertTrue(help.contains("/blackmarket when"), help);
        assertTrue(help.contains("/map"), help);
        List<String> options = server.getCommandTabComplete(p, "blackmarket w");
        assertTrue(options.contains("when"), options.toString());
    }

    // ---------------------------------------------------------------- /map instructions

    @Test
    void theMerchantAnnouncementPointsToAClickableMapCommand() {
        // announcements are spaced in real time (3 s); this test moves the market clock faster than that
        plugin.setConfig("config.yml", "announcements.min-gap-seconds", 0);
        PlayerMock p = player("Visitor");
        plugin.market().spawn(new Location(world, 1000.5, 70, -2000.5));
        settle();
        advance(1000);
        List<Component> lines = drain(p);
        String out = text(lines);
        assertTrue(out.contains("A mysterious merchant has appeared. Use /map to find the search zone."), out);
        assertTrue(lines.stream().anyMatch(WhenAndMapTest::clickableMap), "clicking /map runs the server's map command");
        assertFalse(out.contains("A clue has been discovered"), "the old location hints are gone");
        assertFalse(out.contains("1000") || out.contains("-2000"), "never the coordinates: " + out);
        // the zone narrows: the line points to /map again, briefly
        advance(10 * MINUTE);
        advance(1000);
        String narrowed = text(drain(p));
        assertTrue(narrowed.contains("The search zone has narrowed to 1,000 blocks. See /map."), narrowed);
        // /blackmarket while the market is open
        p.performCommand("blackmarket");
        List<Component> info = drain(p);
        assertTrue(text(info).contains("Use /map to see the search zone"), text(info));
        assertTrue(info.stream().anyMatch(WhenAndMapTest::clickableMap));
    }

    @Test
    void theBlackMarketNeverRegistersOrReplacesMap() {
        assertNull(server.getPluginCommand("map"), "/map belongs to the map plugin");
        assertFalse(plugin.getDescription().getCommands().containsKey("map"));
    }

    @Test
    void untouchedOldMessagesAreUpgradedAndChangedOnesKept() throws Exception {
        // a server installed with 1.0.1 keeps that version's messages.yml; one line was changed by staff
        Path file = plugin.configs().file("messages.yml").path();
        String old = new String(WhenAndMapTest.class.getResourceAsStream("/defaults-history/messages-1.0.1.yml").readAllBytes(),
                StandardCharsets.UTF_8);
        old = old.replace("closed: \"<prefix><gray>The Underground Merchant has vanished into the shadows.\"",
                "closed: \"<prefix><gray>Our own goodbye text.\"");
        Files.writeString(file, old);
        plugin.reloadAll();
        String spawned = plugin.messages().raw("announcements.spawned");
        assertTrue(spawned.contains("A mysterious merchant has appeared."), "an untouched old default gets the new text: " + spawned);
        assertEquals("<prefix><gray>Our own goodbye text.", plugin.messages().raw("announcements.closed"), "a staff text is kept");
        assertTrue(plugin.messages().rawList("help.player").stream().anyMatch(l -> l.contains("/blackmarket when")),
                "the old help list is upgraded too");
        assertTrue(plugin.messages().raw("when.next").contains("Next market"), "new keys come from the bundled defaults");
        String file1 = Files.readString(file);
        assertTrue(file1.contains("Our own goodbye text."), "the file itself is never rewritten by an upgrade");
    }

    @Test
    void anOlderWhenFileOnlyEverShowsTheCountdown() throws Exception {
        // a server installed with 1.0.2: its untouched when.next showed a clock time and is upgraded...
        Path file = plugin.configs().file("messages.yml").path();
        String old = new String(WhenAndMapTest.class.getResourceAsStream("/defaults-history/messages-1.0.2.yml").readAllBytes(),
                StandardCharsets.UTF_8);
        Files.writeString(file, old);
        plugin.reloadAll();
        PlayerMock p = player("Visitor");
        String out = text(when(p));
        assertTrue(out.contains("Next market starts in "), out);
        assertNoClock(out);
        assertTrue(plugin.messages().raw("announcements.spawned").contains("Use <map> to find the search zone."),
                "the 1.0.2 announcement is upgraded too");
        // ...and a when.next that staff edited to show the clock is replaced by the countdown, with a warning
        Files.writeString(file, old.replace("next: \"<prefix><gray>Next market: <white><when></white> <dark_gray>(<zone>)\"",
                "next: \"<prefix>Our market: <when> <zone>\""));
        plugin.reloadAll();
        out = text(when(p));
        assertTrue(out.contains("Next market starts in "), out);
        assertNoClock(out);
    }

    // ---------------------------------------------------------------- history

    @Test
    void marketPlacesAreRememberedAcrossRestarts() {
        plugin.market().spawn(new Location(world, 1000.5, 70, -2000.5));
        settle();
        String id = plugin.market().current().id();
        plugin.market().close("ADMIN");
        advance(5000);
        assertEquals(1000, plugin.finder().recent().get(0).x());
        server.getPluginManager().disablePlugin(plugin);
        server.getPluginManager().enablePlugin(plugin);
        start();
        List<SpawnWeights.RecentSpot> recent = plugin.finder().recent();
        assertEquals(1, recent.size(), "loaded from the database at startup");
        assertEquals(1000, recent.get(0).x());
        assertEquals(-2001, recent.get(0).z());
        List<EventStore.History> history = plugin.database().sync(c -> EventStore.history(c, 10));
        assertEquals(id, history.get(0).id());
        assertTrue(history.get(0).biome() != null, "the biome is stored with the market");
        PlayerMock staff = player("Staff");
        staff.setOp(true);
        staff.performCommand("blackmarket admin history");
        settle();
        String out = text(drain(staff));
        assertTrue(out.contains("The last 1 markets"), out);
        assertTrue(out.contains("world 1000, 70, -2001"), out);
        PlayerMock visitor = player("Visitor");
        visitor.performCommand("blackmarket admin history");
        settle();
        assertFalse(text(drain(visitor)).contains("The last"), "staff only");
    }
}
