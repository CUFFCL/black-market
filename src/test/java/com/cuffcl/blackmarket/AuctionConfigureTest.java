package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.util.TimeSource;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A fresh install has no auction room: its camera path is not reported until the arena is enabled. */
class AuctionConfigureTest {
    private ServerMock server;
    private BlackMarketPlugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        plugin = MockBukkit.load(BlackMarketPlugin.class, new TimeSource.Manual(1_800_000_000_000L), new PluginTest.TextCodec());
        server.getScheduler().performTicks(21);
    }

    @AfterEach
    void tearDown() {
        if (MockBukkit.isMocked()) {
            MockBukkit.unmock();
        }
    }

    private static boolean mentionsCamera(List<String> problems) {
        return problems.stream().anyMatch(p -> p.startsWith("cinematic.timeline: the camera step"));
    }

    @Test
    void aFreshInstallReportsNoCameraProblems() {
        assertFalse(mentionsCamera(plugin.auction().configure()));
    }

    @Test
    void anEnabledArenaWithoutCameraPointsIsReported() {
        plugin.setConfig("auction.yml", "arena.enabled", true);
        assertTrue(mentionsCamera(plugin.auction().configure()));
    }
}
