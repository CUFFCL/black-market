package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.auction.AuctionService;
import com.cuffcl.blackmarket.auction.Seating;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Chunks;
import com.cuffcl.blackmarket.util.Teleports;
import com.cuffcl.blackmarket.util.TimeSource;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 1.0.4: dynamic seating, the lowest free seat, overflow, and /blackmarket setup import. */
class SeatingPluginTest {
    private static final long SECOND = 1000L;

    private ServerMock server;
    private World world;
    private World arenaWorld;
    private TimeSource.Manual clock;
    private BlackMarketPlugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        Teleports.use((p, l) -> CompletableFuture.completedFuture(p.teleport(l)));
        Chunks.use((w, x, z) -> CompletableFuture.completedFuture(w.getChunkAt(x, z)));
        world = server.addSimpleWorld("world");
        arenaWorld = server.addSimpleWorld("auction");
        clock = new TimeSource.Manual(1_800_000_000_000L);
        plugin = MockBukkit.load(BlackMarketPlugin.class, clock, new PluginTest.TextCodec());
        server.getScheduler().performTicks(21);
        plugin.setConfig("config.yml", "announcements.min-gap-seconds", 0);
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

    private PlayerMock player(String name) {
        PlayerMock p = server.addPlayer(name);
        p.teleport(new Location(world, 0, 70, 0));
        settle();
        return p;
    }

    /** A small room: 4 seats in 2 groups of 2 (the first always shown), chairs one block behind each seat. */
    private void writeArenaFile(String name) throws Exception {
        File dir = new File(plugin.getDataFolder(), "arenas");
        dir.mkdirs();
        String yml = String.join("\n",
                "name: " + name,
                "arena:",
                "  world: auction",
                "  centre: \"0.5 64 0.5 0 0\"",
                "  radius: 40",
                "  audience:",
                "    - \"0.5 64 0.5 180 0\"",
                "    - \"1.5 64 0.5 180 0\"",
                "    - \"2.5 64 0.5 180 0\"",
                "    - \"3.5 64 0.5 180 0\"",
                "  auctioneer: \"0.5 64 -8.5 0 0\"",
                "  display: \"2.5 64 -6.5 0 0\"",
                "  spectator: \"8.5 64 8.5 180 0\"",
                "  cameras:",
                "    - \"0.5 70 6.5 180 10\"",
                "seating:",
                "  enabled: true",
                "  groups:",
                "    - name: front",
                "      seats: 2",
                "      always: true",
                "      blocks:",
                "        - \"0 64 1 minecraft:oak_planks | minecraft:air\"",
                "        - \"1 64 1 minecraft:oak_planks | minecraft:air\"",
                "    - name: back",
                "      seats: 2",
                "      always: false",
                "      blocks:",
                "        - \"2 64 1 minecraft:oak_planks | minecraft:air\"",
                "        - \"3 64 1 minecraft:oak_planks | minecraft:air\"",
                "cinematic:",
                "  timeline:",
                "    - {at: 0, type: CAMERA, camera: 1, move: 0}",
                "    - {at: 20, type: END}",
                "");
        Files.writeString(new File(dir, name + ".yml").toPath(), yml);
        // the room: a floor under every position
        for (int x = -2; x <= 10; x++) {
            for (int z = -10; z <= 10; z++) {
                arenaWorld.getBlockAt(x, 63, z).setType(Material.STONE);
            }
        }
    }

    private Material chair(int x) {
        return arenaWorld.getBlockAt(x, 64, 1).getType();
    }

    private void importAndEnable() throws Exception {
        writeArenaFile("room");
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import room"));
        settle();
        plugin.setConfig("auction.yml", "arena.enabled", true);
        plugin.setConfig("auction.yml", "cinematic.enabled", false);
        plugin.setConfig("auction.yml", "join.window-seconds", 20);
        plugin.setConfig("auction.yml", "timing.bidding-seconds", 10);
        plugin.auction().items().add(new ItemStack(Material.TOTEM_OF_UNDYING), ShopItem.Rarity.RARE, 100, 10);
        settle();
    }

    @Test
    void importCopiesTheArenaKeepsItDisabledAndBacksUpAuctionYml() throws Exception {
        writeArenaFile("room");
        plugin.setConfig("auction.yml", "arena.safe-return", "world 1 70 1 0 0");
        plugin.setConfig("auction.yml", "arena.enabled", true);
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import room"));
        settle();
        var cfg = plugin.configs().auction();
        assertEquals(4, cfg.getStringList("arena.audience").size());
        assertFalse(cfg.getBoolean("arena.enabled"), "an imported arena stays disabled until staff enable it");
        assertEquals("world 1 70 1 0 0", cfg.getString("arena.safe-return"), "the safe return is kept");
        assertEquals(2, cfg.getMapList("seating.groups").size());
        assertEquals(2, cfg.getMapList("cinematic.timeline").size(), "the timeline came along");
        File[] backups = plugin.getDataFolder().listFiles((d, n) -> n.startsWith("auction.yml.bak-"));
        assertTrue(backups != null && backups.length == 1, "auction.yml was backed up first");
        Seating s = plugin.auction().seating();
        assertTrue(s.enabled());
        assertEquals(4, s.seatCount());
        assertTrue(s.problems().isEmpty(), s.problems().toString());
        // a bad name or a missing file changes nothing
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import ../config"));
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import missing"));
        assertEquals(4, plugin.configs().auction().getStringList("arena.audience").size());
    }

    @Test
    void theBundledObsidianExchangeArenaParses() {
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import obsidian_exchange"));
        settle();
        Seating s = plugin.auction().seating();
        assertTrue(s.problems().isEmpty(), s.problems().toString());
        assertEquals(16, s.groups().size());
        assertEquals(100, s.seatCount());
        assertEquals(100, plugin.auction().arena().audience().size());
        assertEquals(8, plugin.auction().arena().cameras().size());
        assertTrue(s.groups().get(0).always());
        // seats come in runs of 6 and 8: the first group is the front row centre
        assertEquals(6, s.groups().get(0).seats());
        assertEquals(8, s.groups().get(15).seats());
    }

    @Test
    void chairsAppearAsPeopleJoinAndAreHiddenAgainAfterwards() throws Exception {
        importAndEnable();
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        assertEquals(AuctionService.Phase.GATHERING, plugin.auction().phase());
        assertEquals(Material.OAK_PLANKS, chair(0), "the always-shown group is out");
        assertEquals(Material.AIR, chair(2), "the back group is hidden while nobody needs it");
        PlayerMock a = player("A");
        PlayerMock b = player("B");
        a.performCommand("bm auction join");
        b.performCommand("bm auction join");
        settle();
        assertEquals(arenaWorld, a.getWorld());
        assertEquals(Material.AIR, chair(2), "two people fit in the front group");
        PlayerMock c = player("C");
        c.performCommand("bm auction join");
        settle();
        assertEquals(Material.OAK_PLANKS, chair(2), "the third person opens the back group");
        assertEquals(Material.OAK_PLANKS, chair(3));
        Set<Integer> xs = new HashSet<>();
        for (PlayerMock p : List.of(a, b, c)) {
            xs.add(p.getLocation().getBlockX());
        }
        assertEquals(Set.of(0, 1, 2), xs, "everybody has their own seat, lowest first");
        // B leaves: the next person gets B's seat, not a new one
        b.performCommand("bm auction leave");
        settle();
        PlayerMock d = player("D");
        d.performCommand("bm auction join");
        settle();
        assertEquals(1, d.getLocation().getBlockX(), "the lowest free seat is reused");
        PlayerMock e = player("E");
        PlayerMock f = player("F");
        e.performCommand("bm auction join");
        f.performCommand("bm auction join");
        settle();
        assertEquals(3, e.getLocation().getBlockX());
        assertEquals(8, f.getLocation().getBlockX(), "all seats taken: standing room at the spectator point");
        assertEquals(arenaWorld, f.getWorld());
        // let the auction run out (nobody bids) and end
        for (int i = 0; i < 60 && plugin.auction().phase() != AuctionService.Phase.IDLE; i++) {
            advance(SECOND);
        }
        assertEquals(AuctionService.Phase.IDLE, plugin.auction().phase());
        for (int i = 0; i < 3; i++) {
            advance(SECOND);
        }
        assertEquals(world, a.getWorld());
        assertEquals(Material.AIR, chair(2), "after the auction the room is back to its resting state");
        assertEquals(Material.AIR, chair(3));
        assertEquals(Material.OAK_PLANKS, chair(0));
    }

    @Test
    void aChairNeverAppearsInsideSomebody() throws Exception {
        importAndEnable();
        // a staff member stands exactly where a back-row chair would appear
        PlayerMock staff = player("Staff");
        staff.teleport(new Location(arenaWorld, 2.5, 64, 1.5));
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        for (String n : List.of("A", "B", "C")) {
            player(n).performCommand("bm auction join");
            settle();
        }
        assertEquals(Material.AIR, chair(2), "not placed while somebody stands there");
        assertEquals(Material.OAK_PLANKS, chair(3), "the rest of the group is placed");
        assertEquals(1, plugin.auction().seating().pending());
        staff.teleport(new Location(arenaWorld, 8.5, 64, -3.5));
        advance(SECOND);
        assertEquals(Material.OAK_PLANKS, chair(2), "placed once the spot is free");
        assertEquals(0, plugin.auction().seating().pending());
    }

    @Test
    void validationReportsChairsInTheWayAndChangedRooms() throws Exception {
        importAndEnable();
        arenaWorld.getChunkAt(0, 0).load();
        assertTrue(arenaWorld.isChunkLoaded(0, 0));
        List<String> ok = plugin.auction().seating().validate(arenaWorld, plugin.auction().arena().audience());
        assertTrue(ok.isEmpty(), ok.toString());
        arenaWorld.getBlockAt(3, 64, 1).setType(Material.GLASS);
        List<String> changed = plugin.auction().seating().validate(arenaWorld, plugin.auction().arena().audience());
        assertTrue(changed.stream().anyMatch(p -> p.contains("neither the chair nor the hidden block")), changed.toString());
        // the whole arena check finishes and includes the seating
        List<List<String>> all = new ArrayList<>();
        plugin.auction().validateBlocks().whenComplete((p, err) -> all.add(p));
        settle();
        assertEquals(1, all.size(), "the validation always completes");
        assertTrue(all.get(0).stream().anyMatch(p -> p.contains("neither the chair") || p.contains("could not be checked")), all.get(0).toString());
        // a chair block on an audience spot is refused
        plugin.setConfig("auction.yml", "seating.groups", List.of(Map.of("name", "bad", "seats", 1, "always", true,
                "blocks", List.of("0 64 0 minecraft:oak_planks | minecraft:air"))));
        List<String> inTheWay = plugin.auction().seating().validate(arenaWorld, plugin.auction().arena().audience());
        assertTrue(inTheWay.stream().anyMatch(p -> p.contains("where somebody stands")), inTheWay.toString());
        assertNotEquals(0, inTheWay.size());
    }
}
