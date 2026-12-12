package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.auction.CinematicUpgrade;
import com.cuffcl.blackmarket.cinematic.Timeline;
import com.cuffcl.blackmarket.util.Chunks;
import com.cuffcl.blackmarket.util.Teleports;
import com.cuffcl.blackmarket.util.TimeSource;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1.0.9: a server that imported the Secret Exchange with 1.0.5 to 1.0.8 gets the new cinematic without a
 * re-import, after a backup; a timeline staff changed is kept until they ask; undo gives the old one back.
 */
class CinematicUpgradeTest {
    private static final String WORLD = "Secret_exchange_v2";
    private ServerMock server;
    private BlackMarketPlugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        Teleports.use((p, l) -> CompletableFuture.completedFuture(p.teleport(l)));
        Chunks.use((w, x, z) -> CompletableFuture.completedFuture(w.getChunkAt(x, z)));
        server.addSimpleWorld("world");
        server.addSimpleWorld(WORLD);
        plugin = MockBukkit.load(BlackMarketPlugin.class, new TimeSource.Manual(1_800_000_000_000L), new PluginTest.TextCodec());
        server.getScheduler().performTicks(21);
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import obsidian_exchange_v2 " + WORLD));
        settle();
    }

    @AfterEach
    void tearDown() {
        Teleports.use(null);
        Chunks.use(null);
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

    private static List<Map<?, ?>> history(String name) {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(new InputStreamReader(
                CinematicUpgradeTest.class.getResourceAsStream("/history/" + name), StandardCharsets.UTF_8));
        return y.getMapList("cinematic.timeline");
    }

    private List<Path> backups() throws Exception {
        try (Stream<Path> s = Files.list(plugin.getDataFolder().toPath())) {
            return s.filter(p -> p.getFileName().toString().endsWith("-cinematic")).toList();
        }
    }

    private String fingerprint() {
        return plugin.auction().timeline().fingerprint();
    }

    private static String bundledHall() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(new InputStreamReader(
                CinematicUpgradeTest.class.getResourceAsStream("/arenas/obsidian_exchange_v2.yml"), StandardCharsets.UTF_8));
        return Timeline.parse(y.getMapList("cinematic.timeline"), new ArrayList<>()).fingerprint();
    }

    @Test
    void theEarlierVersionsTimelinesAreRecognised() {
        assertEquals(CinematicUpgrade.Kind.OLD_HALL, CinematicUpgrade.kind(history("arena-v2-1.0.5.yml")), "1.0.5 (old venue name)");
        assertEquals(CinematicUpgrade.Kind.OLD_HALL, CinematicUpgrade.kind(history("arena-v2-1.0.7.yml")), "1.0.7 and 1.0.8");
        assertEquals(CinematicUpgrade.Kind.OLD_DEFAULT, CinematicUpgrade.kind(history("auction-1.0.3.yml")), "1.0.3 and 1.0.4");
        assertEquals(CinematicUpgrade.Kind.OLD_DEFAULT, CinematicUpgrade.kind(history("auction-1.0.8.yml")), "1.0.5 to 1.0.8");
        assertEquals(CinematicUpgrade.Kind.OLD_HALL, CinematicUpgrade.kind(history("arena-v2-1.0.9.yml")), "the 52-second cinematic of 1.0.9");
        assertEquals(CinematicUpgrade.Kind.OLD_DEFAULT, CinematicUpgrade.kind(history("auction-1.0.9.yml")), "the 1.0.9 default");
        assertEquals(CinematicUpgrade.Kind.OLD_HALL, CinematicUpgrade.kind(history("arena-v2-1.0.10.yml")), "the 28-second cinematic of 1.0.10");
        assertEquals(CinematicUpgrade.Kind.OLD_DEFAULT, CinematicUpgrade.kind(history("auction-1.0.10.yml")), "the 1.0.10 default");
        assertEquals(CinematicUpgrade.Kind.CURRENT_HALL, CinematicUpgrade.kind(plugin.configs().auction().getMapList("cinematic.timeline")),
                "a fresh import brings the 1.0.9 cinematic");
    }

    @Test
    void anUnchangedOldSecretExchangeTimelineBecomesTheNewOneAfterABackup() throws Exception {
        String before = Files.readString(plugin.configs().file("auction.yml").path());
        String cameras = String.join("|", plugin.configs().auction().getStringList("arena.cameras"));
        plugin.setConfig("auction.yml", "join.window-seconds", 77);
        // what a 1.0.5 import left in auction.yml
        plugin.setConfig("auction.yml", "cinematic.timeline", history("arena-v2-1.0.5.yml"));
        assertEquals(bundledHall(), fingerprint(), "the 1.0.9 cinematic is used");
        assertTrue(plugin.auction().timeline().length() <= 20 * 30, "and it is the current one, 30 seconds at most");
        List<Path> b = backups();
        assertEquals(1, b.size(), "one backup");
        YamlConfiguration saved = YamlConfiguration.loadConfiguration(b.get(0).toFile());
        assertEquals(CinematicUpgrade.Kind.OLD_HALL, CinematicUpgrade.kind(saved.getMapList("cinematic.timeline")), "the backup holds the old timeline");
        assertEquals(77, plugin.configs().auction().getInt("join.window-seconds"), "nothing else in auction.yml changed");
        assertEquals(cameras, String.join("|", plugin.configs().auction().getStringList("arena.cameras")), "no camera moved");
        assertFalse(before.isEmpty());
        // undo puts the old one back
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup cinematic undo"));
        assertEquals(CinematicUpgrade.Kind.OLD_HALL, CinematicUpgrade.kind(plugin.configs().auction().getMapList("cinematic.timeline")));
    }

    @Test
    void aTimelineStaffChangedIsKeptUntilTheyApplyTheNewOne() throws Exception {
        List<Map<?, ?>> custom = new ArrayList<>(history("arena-v2-1.0.7.yml"));
        custom.add(Map.of("at", 300, "type", "CHAT", "text", "<white>Our own line."));
        plugin.setConfig("auction.yml", "cinematic.timeline", custom);
        assertEquals(CinematicUpgrade.Kind.CUSTOM, CinematicUpgrade.kind(plugin.configs().auction().getMapList("cinematic.timeline")));
        assertTrue(plugin.auction().timeline().steps().stream().anyMatch(s -> s.text().equals("<white>Our own line.")), "kept");
        assertTrue(backups().isEmpty(), "nothing was changed, nothing was backed up");
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup cinematic apply"));
        assertEquals(bundledHall(), fingerprint(), "apply switches to the 1.0.9 cinematic");
        assertEquals(1, backups().size());
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup cinematic undo"));
        assertTrue(plugin.auction().timeline().steps().stream().anyMatch(s -> s.text().equals("<white>Our own line.")), "undo brings it back");
    }

    @Test
    void anOldHallTimelineWithMovedCamerasIsKept() throws Exception {
        // the new cinematic is filmed around the auctioneer, the photographers and the stand: one of them moved
        plugin.setConfig("auction.yml", "arena.auctioneer", "-6.5 68 -15.5 -18.9 0");
        plugin.setConfig("auction.yml", "cinematic.timeline", history("arena-v2-1.0.7.yml"));
        assertEquals(CinematicUpgrade.Kind.OLD_HALL, CinematicUpgrade.kind(plugin.configs().auction().getMapList("cinematic.timeline")),
                "a room whose auctioneer was moved keeps its timeline");
        assertTrue(backups().isEmpty());
    }

    @Test
    void theLiveServersUnchanged109CinematicBecomesTheCurrentOne() throws Exception {
        // what 1.0.9 left on a server it upgraded: its own timeline and the mark
        plugin.setConfig("auction.yml", "cinematic.upgraded", "1.0.9");
        plugin.setConfig("auction.yml", "cinematic.timeline", history("arena-v2-1.0.9.yml"));
        assertEquals(bundledHall(), fingerprint(), "the 29.5-second 1.0.11 cinematic is used");
        assertTrue(plugin.auction().timeline().length() <= 600, "30 seconds at most");
        assertEquals("1.0.11", plugin.configs().auction().getString("cinematic.upgraded"));
        assertEquals(1, backups().size(), "after a backup");
        assertTrue(backups().get(0).getFileName().toString().endsWith("-before-1.0.11-cinematic"));
    }

    @Test
    void anUnchanged1010CinematicBecomesThe1011OneAfterABackup() throws Exception {
        // what 1.0.10 left on a server it upgraded: its own 28-second timeline and the mark 1.0.10
        plugin.setConfig("auction.yml", "cinematic.upgraded", "1.0.10");
        plugin.setConfig("auction.yml", "cinematic.timeline", history("arena-v2-1.0.10.yml"));
        assertEquals(bundledHall(), fingerprint(), "the 1.0.11 cinematic is used");
        assertEquals(590, plugin.auction().timeline().length(), "29.5 seconds");
        assertEquals("1.0.11", plugin.configs().auction().getString("cinematic.upgraded"));
        assertEquals(1, backups().size(), "after a backup");
        String backup = Files.readString(backups().get(0));
        assertTrue(backup.contains("cinematic"), "the backup holds the old file");
    }

    @Test
    void aChanged1010CinematicIsKept() throws Exception {
        plugin.setConfig("auction.yml", "cinematic.upgraded", "1.0.10");
        List<Map<?, ?>> custom = new ArrayList<>(history("arena-v2-1.0.10.yml"));
        Map<Object, Object> first = new LinkedHashMap<>(custom.get(3));
        first.put("pitch", 0.9);
        custom.set(3, first);
        plugin.setConfig("auction.yml", "cinematic.timeline", custom);
        assertEquals(CinematicUpgrade.Kind.CUSTOM, CinematicUpgrade.kind(plugin.configs().auction().getMapList("cinematic.timeline")),
                "a timeline staff changed is theirs");
        assertTrue(backups().isEmpty(), "nothing replaced, so nothing backed up");
    }

    @Test
    void aTimelinePutBackWithUndoIsNotUpgradedAgain() throws Exception {
        // a server where staff undid the 1.0.9 upgrade: the 1.0.5 timeline and the mark 1.0.9
        plugin.setConfig("auction.yml", "cinematic.upgraded", "1.0.9");
        plugin.setConfig("auction.yml", "cinematic.timeline", history("arena-v2-1.0.5.yml"));
        assertEquals(CinematicUpgrade.Kind.OLD_HALL, CinematicUpgrade.kind(plugin.configs().auction().getMapList("cinematic.timeline")),
                "kept: it was put back on purpose");
        assertTrue(backups().isEmpty());
    }

    @Test
    void pacingNeverStretchesTheIntroductionPastThirtySeconds() {
        plugin.setConfig("auction.yml", "cinematic.pacing", 2.0);
        assertTrue(plugin.auction().timeline().length() <= 600, "capped: " + plugin.auction().timeline().length());
        assertTrue(plugin.auction().timeline().length() >= 590, "but stretched as far as allowed: " + plugin.auction().timeline().length());
        plugin.setConfig("auction.yml", "cinematic.pacing", 0.8);
        assertEquals(472, plugin.auction().timeline().length(), "faster is always allowed");
    }

    @Test
    void reImportingAnOldCopyOfTheHallFileBringsTheNewCinematic() throws Exception {
        // a server that imported with 1.0.5 still has that copy in plugins/BlackMarket/arenas/
        Path file = plugin.getDataFolder().toPath().resolve("arenas/obsidian_exchange_v2.yml");
        try (var in = CinematicUpgradeTest.class.getResourceAsStream("/history/arena-v2-1.0.5.yml")) {
            Files.write(file, in.readAllBytes());
        }
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import obsidian_exchange_v2 " + WORLD));
        settle();
        assertEquals(bundledHall(), fingerprint(), "the positions of the file, the 1.0.9 cinematic");
        assertEquals(100, plugin.auction().arena().audience().size());
    }

    @Test
    void theOldDefaultIntroductionBecomesTheNewDefault() throws Exception {
        plugin.setConfig("auction.yml", "cinematic.timeline", history("auction-1.0.8.yml"));
        assertEquals(CinematicUpgrade.Kind.CURRENT_DEFAULT, CinematicUpgrade.kind(plugin.configs().auction().getMapList("cinematic.timeline")));
        assertEquals(1, backups().size());
    }
}
