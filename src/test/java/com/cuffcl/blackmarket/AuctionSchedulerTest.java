package com.cuffcl.blackmarket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.auction.AuctionService.SchedulerState;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.util.TimeSource;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

/**
 * 1.0.11: the automatic auction says what it is doing. A due auction that cannot start waits and tells staff why;
 * its countdown never jumps back (before 1.0.11 it was pushed back a minute at a time). The waiting-for-players
 * state needs a usable arena, so it is not covered by this mocked test.
 */
class AuctionSchedulerTest {
    private static final long START = 1_800_000_000_000L;

    private ServerMock server;
    private TimeSource.Manual clock;
    private BlackMarketPlugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        clock = new TimeSource.Manual(START);
        plugin = MockBukkit.load(BlackMarketPlugin.class, clock, new PluginTest.TextCodec());
        server.getScheduler().performTicks(21);
    }

    @AfterEach
    void tearDown() {
        if (MockBukkit.isMocked()) {
            MockBukkit.unmock();
        }
    }

    private void advance(long millis) {
        clock.advance(millis);
        server.getScheduler().performTicks(20);
        for (int i = 0; i < 4; i++) {
            plugin.database().drain();
            server.getScheduler().performOneTick();
        }
    }

    private static String text(PlayerMock p) {
        StringBuilder sb = new StringBuilder();
        Component c;
        while ((c = p.nextComponentMessage()) != null) {
            sb.append(Text.plain(c)).append('\n');
        }
        return sb.toString();
    }

    @Test
    void offUntilStaffSwitchItOn() {
        advance(1000);
        assertEquals(SchedulerState.DISABLED, plugin.auction().schedulerState());
        assertTrue(plugin.auction().schedulerLine().startsWith("off"), plugin.auction().schedulerLine());
    }

    @Test
    void aDueAuctionThatCannotStartWaitsWithoutResettingItsCountdown() {
        assertNull(plugin.setConfig("auction.yml", "schedule.auto", true));
        plugin.setConfig("auction.yml", "schedule.interval-min-minutes", 5);
        plugin.setConfig("auction.yml", "schedule.interval-max-minutes", 5);
        advance(1000);
        assertEquals(SchedulerState.SCHEDULED, plugin.auction().schedulerState());
        long due = plugin.auction().nextAutoAt();
        assertEquals(clock.now() + 5 * 60_000, due, 1000);
        assertTrue(plugin.auction().schedulerLine().contains("next automatic auction in"), plugin.auction().schedulerLine());
        for (int i = 0; i < 8; i++) {
            advance(60_000);
        }
        // the test server has no arena: the auction is due but cannot start, and says so
        assertEquals(SchedulerState.ARENA_UNAVAILABLE, plugin.auction().schedulerState());
        assertEquals(due, plugin.auction().nextAutoAt(), "the countdown is not moved: it never jumps back to a minute");
        assertTrue(plugin.auction().schedulerLine().contains("arena"), plugin.auction().schedulerLine());
        assertTrue(plugin.auction().diagnostics().get(0).startsWith("Automatic auctions: ARENA_UNAVAILABLE"), plugin.auction().diagnostics().get(0));

        PlayerMock player = server.addPlayer("Player");
        PlayerMock staff = server.addPlayer("Staff");
        staff.setOp(true);
        advance(1000);
        text(player);
        text(staff);
        player.performCommand("blackmarket auction");
        staff.performCommand("blackmarket auction");
        advance(100);
        String forPlayer = text(player);
        String forStaff = text(staff);
        assertTrue(forPlayer.contains("delayed"), forPlayer);
        assertFalse(forPlayer.contains("arena"), "players are not shown staff details: " + forPlayer);
        assertTrue(forStaff.contains("arena"), "staff see the reason: " + forStaff);
        assertFalse(forPlayer.contains("starts in"), "no misleading countdown: " + forPlayer);

        // switched off: no auction, no waiting
        plugin.setConfig("auction.yml", "schedule.auto", false);
        advance(1000);
        assertEquals(SchedulerState.DISABLED, plugin.auction().schedulerState());
    }
}
