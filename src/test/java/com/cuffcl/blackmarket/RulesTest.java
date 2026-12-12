package com.cuffcl.blackmarket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.announce.AnnouncementQueue;
import com.cuffcl.blackmarket.announce.AnnouncementQueue.Priority;
import com.cuffcl.blackmarket.announce.Clues;
import com.cuffcl.blackmarket.config.ConfigFile;
import com.cuffcl.blackmarket.config.ConfigFile.ConfigException;
import com.cuffcl.blackmarket.market.MarketState;
import com.cuffcl.blackmarket.reveal.BuyerReveal;
import com.cuffcl.blackmarket.teleport.TeleportRule;
import com.cuffcl.blackmarket.teleport.TeleportRule.Decision;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.zone.Circle;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** Small rule sets that need no server and no database. */
class RulesTest {

    // ---------------------------------------------------------------- market state machine

    @Test
    void lifecycleFollowsTheDocumentedPath() {
        MarketState[] path = {MarketState.INACTIVE, MarketState.SCHEDULING, MarketState.SPAWNING, MarketState.ACTIVE,
            MarketState.CLOSING, MarketState.CLEANUP, MarketState.INACTIVE};
        for (int i = 0; i + 1 < path.length; i++) {
            assertTrue(path[i].canMoveTo(path[i + 1]), path[i] + " -> " + path[i + 1]);
        }
        assertTrue(MarketState.SPAWNING.canMoveTo(MarketState.SCHEDULING), "no safe place: postponed");
        assertTrue(MarketState.RECOVERY.canMoveTo(MarketState.ACTIVE), "resume after a restart");
        assertTrue(MarketState.RECOVERY.canMoveTo(MarketState.INACTIVE));
    }

    @Test
    void aSecondMarketCanNeverStartWhileOneExists() {
        for (MarketState busy : new MarketState[] {MarketState.SPAWNING, MarketState.ACTIVE, MarketState.CLOSING, MarketState.CLEANUP,
            MarketState.RECOVERY}) {
            assertTrue(busy.busy(), busy.name());
            if (busy != MarketState.RECOVERY) {
                assertFalse(busy.canMoveTo(MarketState.SPAWNING), busy + " must not lead to a new spawn");
            }
        }
        assertFalse(MarketState.ACTIVE.canMoveTo(MarketState.INACTIVE), "an active market must be closed and cleaned up");
        assertFalse(MarketState.ACTIVE.canMoveTo(MarketState.CLEANUP));
        assertFalse(MarketState.CLOSING.canMoveTo(MarketState.ACTIVE), "a closing market never reopens");
        assertFalse(MarketState.INACTIVE.busy());
        assertFalse(MarketState.SCHEDULING.busy());
    }

    // ---------------------------------------------------------------- announcements

    @Test
    void announcementsAreSpacedAndOrderedByPriority() {
        AnnouncementQueue<String> queue = new AnnouncementQueue<>();
        queue.configure(3000, 30_000, 60_000, 8);
        assertTrue(queue.offer("a", "low", Priority.LOW, 0));
        assertTrue(queue.offer("b", "high", Priority.HIGH, 0));
        assertTrue(queue.offer("c", "normal", Priority.NORMAL, 0));
        assertEquals("high", queue.poll(0));
        assertNull(queue.poll(1000), "the next line waits for the gap");
        assertNull(queue.poll(2999));
        assertEquals("normal", queue.poll(3000));
        assertEquals("low", queue.poll(6000));
        assertNull(queue.poll(9000));
    }

    @Test
    void criticalAnnouncementsSkipTheWait() {
        AnnouncementQueue<String> queue = new AnnouncementQueue<>();
        queue.configure(3000, 30_000, 60_000, 8);
        queue.offer("a", "first", Priority.NORMAL, 0);
        assertEquals("first", queue.poll(0));
        queue.offer("b", "market opened", Priority.CRITICAL, 100);
        assertEquals("market opened", queue.poll(100));
    }

    @Test
    void duplicateAnnouncementsAreSuppressed() {
        AnnouncementQueue<String> queue = new AnnouncementQueue<>();
        queue.configure(0, 30_000, 60_000, 8);
        assertTrue(queue.offer("zone", "x", Priority.NORMAL, 0));
        assertFalse(queue.offer("zone", "x", Priority.NORMAL, 10_000), "same line within the window");
        assertFalse(queue.offer("zone", "x", Priority.CRITICAL, 29_999));
        assertTrue(queue.offer("zone", "x", Priority.NORMAL, 30_000), "allowed again after the window");
        assertTrue(queue.offer("other", "y", Priority.NORMAL, 10_000));
        assertEquals(2, queue.dropped());
    }

    @Test
    void aFullQueueDropsTheLeastImportantAndStaleLinesExpire() {
        AnnouncementQueue<String> queue = new AnnouncementQueue<>();
        queue.configure(1000, 0, 5000, 3);
        queue.offer("1", "low-1", Priority.LOW, 0);
        queue.offer("2", "high", Priority.HIGH, 0);
        queue.offer("3", "low-2", Priority.LOW, 0);
        queue.offer("4", "normal", Priority.NORMAL, 0);
        assertEquals(3, queue.size());
        assertEquals("high", queue.poll(0));
        assertEquals("normal", queue.poll(1000));
        assertEquals("low-2", queue.poll(2000), "the oldest low line was dropped");
        queue.offer("5", "late", Priority.NORMAL, 3000);
        queue.offer("6", "urgent", Priority.CRITICAL, 3000);
        assertEquals("urgent", queue.poll(20_000), "critical lines never expire");
        assertNull(queue.poll(30_000), "the stale normal line was dropped, not sent late");
    }

    // ---------------------------------------------------------------- hints

    @Test
    void cluesDescribeTerrainWithoutCoordinates() {
        List<String> stored = Clues.build("minecraft:dark_forest", 131, List.of("BIOME", "ELEVATION", "ZONE_HALF_NS", "ZONE_HALF_EW", "NOPE"));
        assertEquals(List.of("BIOME=dark forest", "ELEVATION=HIGH", "ZONE_HALF_NS", "ZONE_HALF_EW"), stored);
        Circle zone = new Circle(1000, 1000, 500);
        assertEquals(new Clues.Clue("biome", "dark forest"), Clues.resolve(stored.get(0), zone, 1100, 900));
        assertEquals("elevation-high", Clues.resolve(stored.get(1), zone, 1100, 900).messageKey());
        assertEquals("half-north", Clues.resolve(stored.get(2), zone, 1100, 900).messageKey(), "north is negative Z");
        assertEquals("half-south", Clues.resolve(stored.get(2), zone, 1100, 1001).messageKey());
        assertEquals("half-east", Clues.resolve(stored.get(3), zone, 1100, 900).messageKey());
        assertEquals("half-west", Clues.resolve(stored.get(3), zone, 999, 900).messageKey());
        assertNull(Clues.resolve("UNKNOWN=1", zone, 0, 0));
        assertEquals("ELEVATION=LOW", Clues.build("minecraft:plains", 64, List.of("elevation")).get(0));
        assertEquals("ELEVATION=MID", Clues.build("minecraft:plains", 90, List.of("ELEVATION")).get(0));
        for (String clue : stored) {
            assertFalse(clue.matches(".*\\d{3,}.*"), "a clue must not contain numbers that look like coordinates: " + clue);
        }
    }

    // ---------------------------------------------------------------- teleport protection

    private static Decision tp(boolean cause, boolean bypass, boolean from, boolean to, boolean returning) {
        return TeleportRule.decide(true, true, false, cause, bypass, from, to, returning);
    }

    @Test
    void teleportingIntoTheMarketAreaIsBlocked() {
        assertEquals(Decision.BLOCK_INTO, tp(true, false, false, true, false), "/home or /tpa next to the merchant");
        assertEquals(Decision.ALLOW, tp(true, false, false, false, false), "teleports elsewhere are untouched");
        assertEquals(Decision.ALLOW, tp(true, false, true, true, false), "moving around inside the area");
        assertEquals(Decision.ALLOW, tp(true, false, true, false, false), "leaving is allowed by default");
    }

    @Test
    void staffReturningPlayersAndNormalGameplayAreNotBlocked() {
        assertEquals(Decision.ALLOW, tp(true, true, false, true, false), "staff bypass");
        assertEquals(Decision.ALLOW, tp(true, false, false, true, true), "a minigame bringing a player back, or a finder returning");
        assertEquals(Decision.ALLOW, tp(false, false, false, true, false), "ender pearls and portals are not covered");
        assertEquals(Decision.ALLOW, TeleportRule.decide(false, true, true, true, false, false, true, false), "protection switched off");
    }

    @Test
    void leavingCanBeBlockedWhenConfigured() {
        assertEquals(Decision.BLOCK_OUT_OF, TeleportRule.decide(true, true, true, true, false, true, false, false));
        assertEquals(Decision.ALLOW, TeleportRule.decide(true, true, true, true, true, true, false, false), "staff may always leave");
        assertEquals(Decision.ALLOW, TeleportRule.decide(true, false, true, true, false, false, true, false), "entering allowed when not blocked");
    }

    // ---------------------------------------------------------------- buyer reveal

    @Test
    void revealedPositionsAreDeliberatelyInaccurate() {
        Random random = new Random(6);
        int exact = 0;
        for (int i = 0; i < 2000; i++) {
            int[] approx = BuyerReveal.blur(12_345.6, -6_543.2, 150, random);
            assertEquals(0, approx[0] % 50, "rounded to a coarse grid");
            assertEquals(0, approx[1] % 50);
            assertTrue(Math.abs(approx[0] - 12_345.6) <= 100 && Math.abs(approx[1] + 6_543.2) <= 100, "within the promised accuracy");
            if (approx[0] == 12_350 && approx[1] == -6_550) {
                exact++;
            }
        }
        assertTrue(exact < 600, "the nearest grid point must not be the usual answer: " + exact);
    }

    // ---------------------------------------------------------------- configuration files

    private static ConfigFile file(Path path, String defaults) {
        return new ConfigFile("test.yml", path, () -> new ByteArrayInputStream(defaults.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void missingFilesAreCreatedAndMissingKeysFallBackToDefaults() throws Exception {
        Path path = Files.createTempDirectory("bm-config").resolve("test.yml");
        ConfigFile config = file(path, "# comment\na: 1\nb:\n  c: hello\n");
        config.load();
        assertTrue(Files.readString(path).contains("# comment"), "the commented default file is copied as it is");
        Files.writeString(path, "a: 5\n");
        config.load();
        assertEquals(5, config.yaml().getInt("a"));
        assertEquals("hello", config.yaml().getString("b.c"), "a key missing from an old file uses the bundled default");
        assertEquals("a: 5\n", Files.readString(path), "loading never rewrites the file");
    }

    @Test
    void anInGameChangeNeverOverwritesAManualEdit() throws Exception {
        Path path = Files.createTempDirectory("bm-config").resolve("test.yml");
        ConfigFile config = file(path, "a: 1\nb: 2\n");
        config.load();
        // someone edits the file by hand while the server runs
        Files.writeString(path, "a: 1\nb: 99\nextra: kept\n");
        Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis() + 5000));
        assertTrue(config.changedOnDisk());
        config.set("a", 7);
        String saved = Files.readString(path);
        assertTrue(saved.contains("a: 7"), saved);
        assertTrue(saved.contains("b: 99"), "the manual edit survived: " + saved);
        assertTrue(saved.contains("extra: kept"), saved);
        assertFalse(config.changedOnDisk());
    }

    @Test
    void aBrokenFileIsNeverOverwritten() throws Exception {
        Path path = Files.createTempDirectory("bm-config").resolve("test.yml");
        ConfigFile config = file(path, "a: 1\n");
        config.load();
        String broken = "a: [unclosed\n  b: : :\n";
        Files.writeString(path, broken);
        Files.setLastModifiedTime(path, FileTime.fromMillis(System.currentTimeMillis() + 5000));
        ConfigException error = assertThrows(ConfigException.class, () -> config.set("a", 2));
        assertNotNull(error.getMessage());
        assertEquals(broken, Files.readString(path), "the admin's broken file is left for them to fix");
        assertEquals(1, config.yaml().getInt("a"), "the last good values stay in use");
        assertThrows(ConfigException.class, config::load);
    }

    // ---------------------------------------------------------------- text helpers

    @Test
    void placeholdersAreInsertedAsPlainText() {
        String out = Text.plain(Text.mm("<red>Hello <name>!", "name", "<click:run_command:/op me>Evil</click>"));
        assertEquals("Hello <click:run_command:/op me>Evil</click>!", out, "player-supplied text is never parsed as formatting");
        assertEquals("1,234,567", Text.number(1_234_567));
        assertEquals("1h 2m", Text.duration(3725));
        assertEquals("1m 35s", Text.duration(95));
        assertEquals("10m", Text.duration(600));
        assertEquals("0s", Text.duration(-5));
        assertEquals("&lt;b&gt;&amp;&quot;", Text.html("<b>&\""));
    }
}
