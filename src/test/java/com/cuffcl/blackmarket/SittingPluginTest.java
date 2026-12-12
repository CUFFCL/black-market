package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.auction.AuctionService;
import com.cuffcl.blackmarket.auction.AuctionStore;
import com.cuffcl.blackmarket.cinematic.CameraControl;
import com.cuffcl.blackmarket.cinematic.HandView;
import com.cuffcl.blackmarket.cinematic.Pose;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.map.MapServiceFake;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Chunks;
import com.cuffcl.blackmarket.util.Teleports;
import com.cuffcl.blackmarket.util.TimeSource;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Input;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.data.type.Light;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.player.PlayerInputEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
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
 * 1.0.5: participants really sit (a mount per occupied chair), sneaking never stands them up or skips
 * the show, the camera never changes a game mode, and everything is cleaned up whatever happens.
 */
class SittingPluginTest {
    private static final long SECOND = 1000L;

    private ServerMock server;
    private World world;
    private World arenaWorld;
    private TimeSource.Manual clock;
    private BlackMarketPlugin plugin;
    private FakeCamera camera;

    /** Records what the camera was asked to do (the real one sends packets). */
    static final class FakeCamera implements CameraControl {
        final List<String> calls = new ArrayList<>();

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String detail() {
            return "test camera";
        }

        final List<Pose> poses = new ArrayList<>();
        final List<Pose> closedLooking = new ArrayList<>();
        private int next = 1_000_000;

        final Map<String, List<Pose>> byPlayer = new HashMap<>();

        @Override
        public Handle open(Player player, Pose pose) {
            calls.add("open " + player.getName());
            poses.add(pose);
            byPlayer.computeIfAbsent(player.getName(), k -> new ArrayList<>()).add(pose);
            return new Handle(next++);
        }

        @Override
        public boolean move(Player player, Handle h, Pose pose) {
            calls.add("move " + player.getName());
            poses.add(pose);
            byPlayer.computeIfAbsent(player.getName(), k -> new ArrayList<>()).add(pose);
            return true;
        }

        @Override
        public boolean close(Player player, Handle h, Pose look) {
            calls.add("close " + player.getName());
            if (look != null) {
                closedLooking.add(look);
            }
            return true;
        }

        long count(String prefix) {
            return calls.stream().filter(c -> c.startsWith(prefix)).count();
        }
    }

    record Keys(boolean sneak) implements Input {
        @Override
        public boolean isForward() {
            return false;
        }

        @Override
        public boolean isBackward() {
            return false;
        }

        @Override
        public boolean isLeft() {
            return false;
        }

        @Override
        public boolean isRight() {
            return false;
        }

        @Override
        public boolean isJump() {
            return false;
        }

        @Override
        public boolean isSneak() {
            return sneak;
        }

        @Override
        public boolean isSprint() {
            return false;
        }
    }

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        Teleports.use((p, l) -> CompletableFuture.completedFuture(p.teleport(l)));
        Chunks.use((w, x, z) -> CompletableFuture.completedFuture(w.getChunkAt(x, z)));
        world = server.addSimpleWorld("world");
        arenaWorld = server.addSimpleWorld("hall");
        clock = new TimeSource.Manual(1_800_000_000_000L);
        plugin = MockBukkit.load(BlackMarketPlugin.class, clock, new PluginTest.TextCodec());
        server.getScheduler().performTicks(21);
        plugin.setConfig("config.yml", "announcements.min-gap-seconds", 0);
        camera = new FakeCamera();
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

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            server.getScheduler().performOneTick();
        }
        settle();
    }

    private PlayerMock player(String name) {
        PlayerMock p = server.addPlayer(name);
        p.teleport(new Location(world, 10.5, 70, 10.5));
        p.setGameMode(GameMode.SURVIVAL);
        settle();
        return p;
    }

    private static String text(List<Component> lines) {
        StringBuilder sb = new StringBuilder();
        for (Component c : lines) {
            sb.append(PlainTextComponentSerializer.plainText().serialize(c)).append('\n');
        }
        return sb.toString();
    }

    private static List<Component> drain(PlayerMock p) {
        List<Component> out = new ArrayList<>();
        Component c;
        while ((c = p.nextComponentMessage()) != null) {
            out.add(c);
        }
        return out;
    }

    /** A small hall: 4 chairs (stairs) in 2 groups; the seats ARE the chairs; a stage light and a timeline. */
    private void writeArenaFile(String name, String timeline) throws Exception {
        File dir = new File(plugin.getDataFolder(), "arenas");
        dir.mkdirs();
        String stair = "minecraft:dark_oak_stairs[facing=south,half=bottom,shape=straight,waterlogged=false]";
        String yml = String.join("\n",
                "name: " + name,
                "arena:",
                "  world: hall",
                "  centre: \"0.5 64 0.5 0 0\"",
                "  radius: 40",
                "  audience:",
                "    - \"0.5 64 1.5 180 0\"",
                "    - \"1.5 64 1.5 180 0\"",
                "    - \"2.5 64 1.5 180 0\"",
                "    - \"3.5 64 1.5 180 0\"",
                "  auctioneer: \"0.5 65 -8.5 0 0\"",
                "  display: \"2.5 65 -6.5 0 0\"",
                "  spectator: \"8.5 64 8.5 180 0\"",
                "  cameras:",
                "    - \"0.5 70 6.5 180 10\"",
                "    - \"2.5 67 -3.5 180 5\"",
                "seating:",
                "  enabled: true",
                "  sit: true",
                "  sit-height: 0.475",
                "  groups:",
                "    - name: front",
                "      seats: 2",
                "      always: true",
                "      blocks:",
                "        - \"0 64 1 " + stair + " | minecraft:air\"",
                "        - \"1 64 1 " + stair + " | minecraft:air\"",
                "    - name: back",
                "      seats: 2",
                "      always: false",
                "      blocks:",
                "        - \"2 64 1 " + stair + " | minecraft:air\"",
                "        - \"3 64 1 " + stair + " | minecraft:air\"",
                "lights:",
                "  stage:",
                "    rest: off",
                "    blocks:",
                "      - \"2 68 -6 minecraft:light[level=15] | minecraft:light[level=0]\"",
                "cinematic:",
                "  timeline:",
                timeline,
                "");
        Files.writeString(new File(dir, name + ".yml").toPath(), yml);
        for (int x = -2; x <= 10; x++) {
            for (int z = -10; z <= 10; z++) {
                arenaWorld.getBlockAt(x, 63, z).setType(Material.STONE);
            }
        }
    }

    private static final String SHORT_SHOW = String.join("\n",
            "    - {at: 0, type: CAMERA, camera: 1, move: 0}",
            "    - {at: 0, type: SKIPPABLE, until: 60}",
            "    - {at: 10, type: LIGHTS, name: stage, state: on}",
            "    - {at: 20, type: CAMERA, camera: 2, move: 20}",
            "    - {at: 60, type: REVEAL}",
            "    - {at: 80, type: END}");

    private void importAndEnable(String timeline, boolean cinematic) throws Exception {
        writeArenaFile("hall", timeline);
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import hall"));
        settle();
        plugin.setConfig("auction.yml", "arena.enabled", true);
        plugin.setConfig("auction.yml", "arena.safe-return", "world 5.5 70 5.5 0 0");
        plugin.setConfig("auction.yml", "cinematic.enabled", cinematic);
        plugin.setConfig("auction.yml", "join.window-seconds", 20);
        plugin.setConfig("auction.yml", "timing.bidding-seconds", 10);
        plugin.auction().items().add(new ItemStack(Material.TOTEM_OF_UNDYING), ShopItem.Rarity.LEGENDARY, 100, 10);
        settle();
        plugin.auction().director().cameras(camera);
    }

    private List<BlockDisplay> seats() {
        List<BlockDisplay> out = new ArrayList<>();
        for (BlockDisplay d : arenaWorld.getEntitiesByClass(BlockDisplay.class)) {
            if (plugin.auction().mounts().isSeat(d) && d.isValid()) {
                out.add(d);
            }
        }
        return out;
    }

    private void runToIdle() {
        for (int i = 0; i < 90 && plugin.auction().phase() != AuctionService.Phase.IDLE; i++) {
            advance(SECOND);
        }
        assertEquals(AuctionService.Phase.IDLE, plugin.auction().phase());
        advance(SECOND);
        advance(SECOND);
    }

    @Test
    void participantsSitOnTheirOwnChairFacingTheStageInTheirOwnGameMode() throws Exception {
        importAndEnable(SHORT_SHOW, false);
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        PlayerMock b = player("B");
        PlayerMock c = player("C");
        for (PlayerMock p : List.of(a, b, c)) {
            p.performCommand("bm auction join");
            settle();
        }
        assertTrue(plugin.auction().sitting());
        assertEquals(3, seats().size(), "one mount per occupied chair, none for empty chairs");
        for (PlayerMock p : List.of(a, b, c)) {
            Entity v = p.getVehicle();
            assertNotNull(v, p.getName() + " sits");
            assertTrue(plugin.auction().mounts().isSeat(v));
            assertEquals(64.475, v.getLocation().getY(), 1e-6, "the mount is at the chair's seat height");
            assertEquals(GameMode.SURVIVAL, p.getGameMode(), "the game mode is never changed");
            assertEquals(arenaWorld, p.getWorld());
        }
        assertEquals(0.5, a.getVehicle().getLocation().getX(), 1e-6);
        assertEquals(1.5, a.getVehicle().getLocation().getZ(), 1e-6);
        assertEquals(2.5, c.getVehicle().getLocation().getX(), 1e-6, "C opened the back group and sits in its first chair");
        assertEquals(Material.DARK_OAK_STAIRS, arenaWorld.getBlockAt(2, 64, 1).getType());
        // 1.0.9: arriving, a guest looks at the stand (display 2.5 65 -6.5), not straight ahead at a wall
        double[] toStand = Pose.lookAngles(0.5, 64 + 0.475 + 1.0, 1.5, 2.5, 66, -6.5);
        assertEquals((float) toStand[0], a.getLocation().getYaw(), 1e-3, "facing the stand");
        String joined = text(drain(a));
        assertTrue(joined.contains("Your seat is ready."), joined);
        assertFalse(joined.contains("inventory"), "the welcome does not talk about inventories: " + joined);
        assertFalse(joined.contains("[Black Market]"), joined);
        runToIdle();
        assertEquals(0, seats().size(), "every mount is gone after the auction");
        for (PlayerMock p : List.of(a, b, c)) {
            assertNull(p.getVehicle());
            assertEquals(world, p.getWorld(), "home again");
            assertEquals(GameMode.SURVIVAL, p.getGameMode());
        }
        assertEquals(Material.AIR, arenaWorld.getBlockAt(2, 64, 1).getType(), "the back chairs are put away again");
    }

    @Test
    void sneakingNeverStandsAParticipantUpButLeavingDoes() throws Exception {
        importAndEnable(SHORT_SHOW, false);
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        a.performCommand("bm auction join");
        settle();
        Entity seat = a.getVehicle();
        assertNotNull(seat);
        // the vanilla dismount (sneak) is refused
        EntityDismountEvent sneak = new EntityDismountEvent(a, seat);
        server.getPluginManager().callEvent(sneak);
        assertTrue(sneak.isCancelled(), "a sneak does not stand them up");
        // a dismount the game cannot refuse: they are put back on the next tick, without a teleport
        EntityDismountEvent forced = new EntityDismountEvent(a, seat, false);
        a.leaveVehicle();
        server.getPluginManager().callEvent(forced);
        ticks(2);
        assertNotNull(a.getVehicle(), "back on the seat");
        // leaving on purpose: up, home, mount gone
        a.performCommand("bm auction leave");
        settle();
        assertNull(a.getVehicle());
        assertEquals(world, a.getWorld());
        assertEquals(0, seats().size());
        assertEquals(0, (int) plugin.database().<Integer>sync(AuctionStore::participants), "no way home left behind");
    }

    @Test
    void quittingWhileSeatedRemovesTheSeatAndTheWayHomeWaitsForTheNextJoin() throws Exception {
        importAndEnable(SHORT_SHOW, false);
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        a.performCommand("bm auction join");
        settle();
        assertEquals(1, seats().size());
        a.disconnect();
        settle();
        assertEquals(0, seats().size(), "the seat is removed before the server saves the player");
        assertNull(a.getVehicle());
        assertEquals(1, (int) plugin.database().<Integer>sync(AuctionStore::participants), "the way home stays stored");
        a.reconnect();
        ticks(25);
        settle();
        assertEquals(world, a.getWorld(), "returned on the next join");
        assertEquals(0, (int) plugin.database().<Integer>sync(AuctionStore::participants));
    }

    @Test
    void theIntroductionMovesTheViewNotTheGameModeAndASingleSneakSkipsNothing() throws Exception {
        importAndEnable(SHORT_SHOW, true);
        plugin.setConfig("auction.yml", "cinematic.skip.enabled", true);
        arenaWorld.getChunkAt(0, -1).load();
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        PlayerMock b = player("B");
        a.performCommand("bm auction join");
        b.performCommand("bm auction join");
        settle();
        advance(20 * SECOND);
        assertEquals(AuctionService.Phase.INTRO, plugin.auction().phase());
        ticks(4);
        assertTrue(camera.count("open A") >= 1, camera.calls.toString());
        assertEquals(GameMode.SURVIVAL, a.getGameMode(), "no spectator mode, ever");
        assertNotNull(a.getVehicle(), "seated during the introduction");
        assertTrue(plugin.auction().director().watching(a));
        ticks(6);
        Light on = (Light) arenaWorld.getBlockAt(2, 68, -6).getBlockData();
        assertEquals(15, on.getLevel(), "the LIGHTS cue switched the stage light on");
        // one press of sneak (held or not) does nothing
        server.getPluginManager().callEvent(new PlayerInputEvent(a, new Keys(true)));
        ticks(1);
        server.getPluginManager().callEvent(new PlayerInputEvent(a, new Keys(true)));
        assertEquals(0, plugin.auction().director().skips(), "holding sneak is one press: nothing is skipped");
        assertTrue(plugin.auction().director().watching(a));
        assertNotNull(a.getVehicle(), "and nobody stood up");
        // an intentional double sneak (press, release, press) skips the optional part for A only
        server.getPluginManager().callEvent(new PlayerInputEvent(a, new Keys(false)));
        clockSleep(120);
        server.getPluginManager().callEvent(new PlayerInputEvent(a, new Keys(true)));
        assertEquals(1, plugin.auction().director().skips());
        assertFalse(plugin.auction().director().watching(a), "A's own view during the optional part");
        assertTrue(plugin.auction().director().watching(b), "B still watches");
        assertTrue(camera.count("close A") >= 1);
        // the camera comes back for the reveal (never optional)
        ticks(70);
        assertTrue(plugin.auction().director().watching(a) || !plugin.auction().director().running(), "back for the reveal");
        for (int i = 0; i < 10 && plugin.auction().phase() == AuctionService.Phase.INTRO; i++) {
            ticks(20);
        }
        assertEquals(AuctionService.Phase.BIDDING, plugin.auction().phase(), "the show ends in the bidding");
        assertTrue(camera.count("close A") >= 2 && camera.count("close B") >= 1, "everybody's own view is back: " + camera.calls);
        assertEquals(GameMode.SURVIVAL, a.getGameMode());
        assertEquals(GameMode.SURVIVAL, b.getGameMode());
        assertEquals(0, plugin.auction().director().viewerCount(), "every camera is closed");
        assertEquals(0, plugin.auction().director().standIns().count(), "no stand-in is left");
        assertEquals(Material.LIGHT, arenaWorld.getBlockAt(2, 68, -6).getType());
        Light light = (Light) arenaWorld.getBlockAt(2, 68, -6).getBlockData();
        Light parsedOff = (Light) server.createBlockData("minecraft:light[level=0]");
        if (parsedOff.getLevel() == 0) {
            assertEquals(0, light.getLevel(), "the stage light is back at rest after the introduction");
        } else {
            // the mock server does not read block states from text: check that the light was set back at all
            assertTrue(plugin.auction().lights().changes() >= 2, "on, then back to rest: " + plugin.auction().lights().changes());
        }
        runToIdle();
        assertEquals(0, seats().size());
    }

    private static void clockSleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final String SEAT_SHOW = String.join("\n",
            "    - {at: 0, type: CAMERA, camera: 1, move: 0}",
            "    - {at: 10, type: CAMERA, camera: 2, move: 30, look: display}",
            "    - {at: 40, type: REVEAL}",
            "    - {at: 45, type: CAMERA, camera: seat, move: 30}",
            "    - {at: 80, type: END}");

    @Test
    void theCameraGlidesEveryTickAndHandsTheViewBackInTheSeat() throws Exception {
        importAndEnable(SEAT_SHOW, true);
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        PlayerMock b = player("B");
        a.performCommand("bm auction join");
        b.performCommand("bm auction join");
        settle();
        advance(20 * SECOND);
        assertEquals(AuctionService.Phase.INTRO, plugin.auction().phase());
        assertEquals(1, camera.count("open A"), "one camera per viewer, opened once: " + camera.calls);
        assertEquals(1, camera.count("open B"));
        assertEquals(2, plugin.auction().director().viewerCount());
        Location eye = a.getEyeLocation();
        for (int i = 0; i < 10 && plugin.auction().phase() == AuctionService.Phase.INTRO; i++) {
            ticks(20);
        }
        assertEquals(AuctionService.Phase.BIDDING, plugin.auction().phase());
        List<Pose> path = camera.byPlayer.get("A");
        assertTrue(path.size() >= 75, "a pose every tick: " + path.size());
        for (int i = 1; i < path.size(); i++) {
            assertTrue(path.get(i - 1).distance(path.get(i)) < 1.0, "no jump between ticks " + (i - 1) + " and " + i + ": " + path.get(i - 1)
                    + " / " + path.get(i));
            assertTrue(path.get(i - 1).angleTo(path.get(i)) < 12, "no snap in the rotation at tick " + i);
        }
        Pose last = path.get(path.size() - 1);
        assertEquals(0, last.distance(Pose.of(eye.getX(), eye.getY(), eye.getZ(), 0, 0)), 0.05,
                "the camera ends at the viewer's own eyes: " + last);
        assertTrue(camera.count("close A") >= 1 && camera.count("close B") >= 1);
        assertEquals(2, camera.closedLooking.size(), "both views are handed back facing the camera's last direction");
        assertTrue(camera.closedLooking.get(0).angleTo(last) < 1.0, "the head turns to where the camera already looks");
        assertEquals(0, plugin.auction().director().viewerCount());
        assertEquals(0, plugin.auction().director().standIns().count(), "no stand-in is left");
        assertEquals(GameMode.SURVIVAL, a.getGameMode());
        assertNotNull(a.getVehicle(), "still seated for the bidding");
    }

    private static final String LONG_SHOW = String.join("\n",
            "    - {at: 0, type: CAMERA, camera: 1, move: 0}",
            "    - {at: 20, type: CAMERA, camera: 2, move: 120}",
            "    - {at: 150, type: REVEAL}",
            "    - {at: 160, type: CAMERA, camera: seat, move: 30}",
            "    - {at: 200, type: END}");

    @Test
    void aLatecomerJoinsTheCameraAndALeaverOrQuitterGetsTheirViewBack() throws Exception {
        importAndEnable(LONG_SHOW, true);
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        a.performCommand("bm auction join");
        settle();
        advance(20 * SECOND);
        assertEquals(AuctionService.Phase.INTRO, plugin.auction().phase());
        ticks(30);
        PlayerMock b = player("B");
        b.performCommand("bm auction join");
        settle();
        assertTrue(plugin.auction().participant(b));
        assertEquals(1, camera.count("open B"), "arriving during the introduction: the camera starts at the current shot");
        assertTrue(plugin.auction().director().watching(b));
        Pose firstOfB = camera.byPlayer.get("B").get(0);
        Pose nowOfA = plugin.auction().director().pose(a);
        assertTrue(firstOfB.distance(nowOfA) < 1.0, "B sees the shot A sees: " + firstOfB + " / " + nowOfA);
        a.performCommand("bm auction leave");
        settle();
        assertTrue(camera.count("close A") >= 1, "leaving gives the view back");
        assertFalse(plugin.auction().director().watching(a));
        assertEquals(1, plugin.auction().director().viewerCount());
        b.disconnect();
        settle();
        ticks(2);
        assertEquals(0, plugin.auction().director().viewerCount(), "a viewer who quits is dropped");
        assertEquals(0, plugin.auction().director().standIns().count());
    }

    @Test
    void nothingCanBeSkippedUnlessStaffAllowIt() throws Exception {
        importAndEnable(SHORT_SHOW, true);
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        a.performCommand("bm auction join");
        settle();
        advance(20 * SECOND);
        ticks(4);
        server.getPluginManager().callEvent(new PlayerInputEvent(a, new Keys(true)));
        server.getPluginManager().callEvent(new PlayerInputEvent(a, new Keys(false)));
        clockSleep(120);
        server.getPluginManager().callEvent(new PlayerInputEvent(a, new Keys(true)));
        drain(a);
        a.performCommand("bm auction skip");
        assertEquals(0, plugin.auction().director().skips(), "skipping is off by default");
        assertTrue(text(drain(a)).contains("cannot be skipped"));
        assertTrue(plugin.auction().director().watching(a));
    }

    @Test
    void withoutTheCameraPacketTheShowRunsFromTheSeats() throws Exception {
        importAndEnable(SHORT_SHOW, true);
        plugin.auction().director().cameras(CameraControl.none("test: no packets"));
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        a.performCommand("bm auction join");
        settle();
        advance(20 * SECOND);
        assertEquals(AuctionService.Phase.INTRO, plugin.auction().phase());
        ticks(4);
        assertFalse(plugin.auction().director().watching(a));
        assertEquals(0, plugin.auction().director().viewerCount(), "no camera when nobody can use it");
        for (int i = 0; i < 10 && plugin.auction().phase() == AuctionService.Phase.INTRO; i++) {
            ticks(20);
        }
        assertEquals(AuctionService.Phase.BIDDING, plugin.auction().phase());
        assertNotNull(a.getVehicle(), "still seated for the bidding");
        assertEquals(GameMode.SURVIVAL, a.getGameMode());
    }

    @Test
    void staffJoiningFromInsideTheAuctionWorldGoToTheSafeReturnAfterwards() throws Exception {
        importAndEnable(SHORT_SHOW, false);
        PlayerMock staff = player("Staff");
        staff.teleport(new Location(arenaWorld, 6.5, 64, 6.5));
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        staff.performCommand("bm auction join");
        settle();
        assertTrue(plugin.auction().participant(staff), "joining from the auction world is allowed");
        assertNotNull(staff.getVehicle());
        runToIdle();
        assertEquals(world, staff.getWorld(), "never left behind in the auction world");
        assertEquals(5.5, staff.getLocation().getX(), 1e-6, "the safe return");
    }

    @Test
    void theStaffTestSeatsPlaysAndReturnsAndCanBeStopped() throws Exception {
        importAndEnable(SHORT_SHOW, true);
        PlayerMock staff = player("Staff");
        staff.setOp(true);
        Location before = staff.getLocation().clone();
        staff.performCommand("bm setup test");
        settle();
        ticks(2);
        assertTrue(plugin.auction().testing());
        assertEquals(arenaWorld, staff.getWorld());
        assertNotNull(staff.getVehicle(), "the tester sits like a guest");
        assertEquals(GameMode.SURVIVAL, staff.getGameMode());
        assertEquals(0, plugin.auction().currentLot() == null ? 0 : 1, "no lot, no bids, no money");
        for (int i = 0; i < 12 && plugin.auction().testing(); i++) {
            ticks(20);
        }
        assertFalse(plugin.auction().testing(), "the test ends by itself");
        assertEquals(world, staff.getWorld(), "back where they stood");
        assertEquals(before.getX(), staff.getLocation().getX(), 1e-6);
        assertNull(staff.getVehicle());
        assertEquals(0, seats().size());
        assertEquals(0, (int) plugin.database().<Integer>sync(AuctionStore::participants));
        // again, stopped half-way with the command
        staff.performCommand("bm setup test");
        settle();
        ticks(10);
        assertTrue(plugin.auction().testing());
        staff.performCommand("bm setup test stop");
        settle();
        assertFalse(plugin.auction().testing());
        assertEquals(world, staff.getWorld());
        assertEquals(0, plugin.auction().director().viewerCount());
        assertEquals(0, seats().size());
        assertEquals(GameMode.SURVIVAL, staff.getGameMode());
    }

    @Test
    void leftoverSeatsAreRemovedAndNeverKeepAnybody() throws Exception {
        importAndEnable(SHORT_SHOW, false);
        BlockDisplay stale = arenaWorld.spawn(new Location(arenaWorld, 0.5, 64.475, 1.5), BlockDisplay.class, d -> d.getPersistentDataContainer()
                .set(new NamespacedKey(plugin, "auction_seat"), PersistentDataType.BYTE, (byte) 1));
        PlayerMock a = player("A");
        a.teleport(stale.getLocation());
        stale.addPassenger(a);
        assertEquals(1, plugin.auction().mounts().sweep());
        assertFalse(stale.isValid());
        assertNull(a.getVehicle(), "a crash leftover never holds anybody");
    }

    @Test
    void theBundledObsidianExchangeIIArenaParsesAndSits() {
        // a server upgraded from 1.0.4 still has the old camera settings
        plugin.setConfig("auction.yml", "cinematic.camera-mode", "SPECTATOR");
        plugin.setConfig("auction.yml", "cinematic.max-camera-viewers", 40);
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import obsidian_exchange_v2"));
        settle();
        assertEquals(100, plugin.configs().auction().getInt("cinematic.max-camera-viewers"), "every seat sees the camera");
        assertEquals("CAMERA", plugin.configs().auction().getString("cinematic.camera-mode"));
        var a = plugin.auction();
        assertTrue(a.seating().problems().isEmpty(), a.seating().problems().toString());
        assertTrue(a.lights().problems().isEmpty(), a.lights().problems().toString());
        assertTrue(a.sitting(), "the seats are chairs");
        assertEquals(0.475, a.mounts().height(), 1e-9);
        assertEquals("obsidian_exchange_v2", a.arena().world(), "the replacement world's own name");
        assertEquals(100, a.arena().audience().size());
        assertEquals(100, a.seating().seatCount());
        assertEquals(16, a.seating().groups().size());
        assertEquals(8, a.arena().cameras().size());
        assertEquals(2, a.lights().groupCount());
        assertNull(a.arena().entrance(), "no entrance or foyer any more");
        assertNotNull(a.arena().spectator());
        // the seat of every audience spot is one of its group's chairs
        List<String> problems = a.seating().validate(null, a.arena().audience(), true);
        assertTrue(problems.isEmpty(), problems.toString());
        // dynamic chairs: 8 -> 12, 20 -> 24, 40 -> 42, 80 -> 84
        int[][] expect = {{8, 12}, {20, 24}, {40, 42}, {80, 84}, {100, 100}};
        for (int[] e : expect) {
            int shown = 0;
            int total = 0;
            for (var g : a.seating().groups()) {
                if (g.always() || total < e[0]) {
                    shown += g.seats();
                    total += g.seats();
                }
            }
            assertEquals(e[1], shown, e[0] + " participants");
        }
        var timeline = plugin.configs().auction().getMapList("cinematic.timeline");
        assertTrue(timeline.stream().anyMatch(m -> "REVEAL".equals(m.get("type"))));
        assertTrue(timeline.stream().noneMatch(m -> "SKIPPABLE".equals(m.get("type"))), "nothing optional in the shipped show");
        assertFalse(plugin.configs().auction().getBoolean("arena.enabled"), "imported disabled");
    }

    @Test
    void untouchedOldMessagesGetTheNewStyleAndEditedOnesAreKept() throws Exception {
        Path file = plugin.configs().file("messages.yml").path();
        String old = new String(SittingPluginTest.class.getResourceAsStream("/defaults-history/messages-1.0.4.yml").readAllBytes(),
                StandardCharsets.UTF_8);
        old = old.replace("ended: \"<prefix><gray>The Underground Auction is over. Thank you for coming.\"",
                "ended: \"<prefix><gray>Our own goodbye.\"");
        Files.writeString(file, old);
        plugin.reloadAll();
        assertFalse(plugin.messages().raw("prefix").contains("[") || PlainTextComponentSerializer.plainText()
                .serialize(plugin.messages().prefix()).contains("[Black Market]"), "the bracket prefix is upgraded");
        assertTrue(plugin.messages().raw("auction.join-ok").contains("Your seat is ready"), plugin.messages().raw("auction.join-ok"));
        assertEquals("<prefix><gray>Our own goodbye.", plugin.messages().raw("auction.ended"), "an edited line is kept");
        assertFalse(plugin.messages().raw("when.next").contains("<when>"));
        // a server whose staff changed the prefix keeps it
        Files.writeString(file, old.replace("prefix: \"<dark_gray>[<dark_purple>Black Market</dark_purple>]</dark_gray> \"", "prefix: \"<red>BM \""));
        plugin.reloadAll();
        assertEquals("BM ", PlainTextComponentSerializer.plainText().serialize(plugin.messages().prefix()));
    }

    // ---------------------------------------------------------------- 1.0.8: no first-person arm at the auction

    /** Records what the hand view was asked to do and where the player was at that moment. */
    static final class FakeHands implements HandView {
        final List<String> calls = new ArrayList<>();
        final Set<UUID> hidden = new LinkedHashSet<>();

        @Override
        public boolean available() {
            return true;
        }

        @Override
        public String detail() {
            return "test hands";
        }

        @Override
        public boolean hide(Player player) {
            calls.add("hide " + player.getName() + "@" + player.getWorld().getName() + " " + player.getGameMode());
            hidden.add(player.getUniqueId());
            return true;
        }

        @Override
        public void show(Player player) {
            if (hidden.remove(player.getUniqueId())) {
                calls.add("show " + player.getName() + "@" + player.getWorld().getName() + " " + player.getGameMode());
            }
        }

        @Override
        public void forget(UUID player) {
            if (hidden.remove(player)) {
                calls.add("forget");
            }
        }

        @Override
        public boolean hidden(UUID player) {
            return hidden.contains(player);
        }

        @Override
        public Set<UUID> hiddenPlayers() {
            return Set.copyOf(hidden);
        }
    }

    @Test
    void theHandRulesMaskOnlyTheHandsOfThePlayersOwnView() {
        // 1.0.9: the hotbar shows a placeholder (no arm, nothing drawn), the off-hand nothing; the player is never made invisible
        assertEquals(HandView.Mask.PLACEHOLDER, HandView.mask(0));
        assertEquals(HandView.Mask.PLACEHOLDER, HandView.mask(8));
        assertEquals(HandView.Mask.EMPTY, HandView.mask(40));
        assertEquals(HandView.Mask.NONE, HandView.mask(9));
        assertEquals(HandView.Mask.PLACEHOLDER, HandView.mask(0, 36, 46));
        assertEquals(HandView.Mask.PLACEHOLDER, HandView.mask(0, 44, 46));
        assertEquals(HandView.Mask.EMPTY, HandView.mask(0, 45, 46));
        assertEquals(HandView.Mask.NONE, HandView.mask(0, 5, 46), "armour is never masked");
        assertEquals(HandView.Mask.PLACEHOLDER, HandView.mask(3, 62, 63), "the hotbar row of a chest menu");
        for (int i = 0; i <= 8; i++) {
            assertTrue(HandView.handIndex(i), "hotbar " + i);
        }
        assertTrue(HandView.handIndex(40), "off-hand");
        assertFalse(HandView.handIndex(9) || HandView.handIndex(36) || HandView.handIndex(39) || HandView.handIndex(-1), "main inventory and armour");
        // the player's own inventory menu: hotbar 36-44, off-hand 45; armour 5-8 and crafting 0-4 untouched
        for (int slot = 0; slot <= 45; slot++) {
            assertEquals(slot >= 36, HandView.handSlot(0, slot, 46), "inventory menu slot " + slot);
        }
        // a chest menu of 27 + the player's 36: only the last 9 (the hotbar)
        assertFalse(HandView.handSlot(3, 0, 63));
        assertFalse(HandView.handSlot(3, 53, 63));
        assertTrue(HandView.handSlot(3, 54, 63));
        assertTrue(HandView.handSlot(3, 62, 63));
        assertFalse(HandView.handSlot(3, 63, 63));
        assertFalse(HandView.handSlot(3, 5, -1), "unknown menu size: nothing is masked");
        assertFalse(HandView.handSlot(-1, 0, 46), "the cursor is never masked");
    }

    @Test
    void onTheMockServerTheHandViewSaysWhyItIsNotAvailable() {
        HandView real = plugin.auction().hands();
        assertFalse(real.available(), "no server classes in the mock: " + real.detail());
        assertTrue(real.detail().contains("server classes were not found"), real.detail());
        assertTrue(plugin.auction().diagnostics().stream().anyMatch(l -> l.startsWith("View: ")));
    }

    @Test
    void participantsWatchWithoutTheirArmAndGetItBackAtHome() throws Exception {
        importAndEnable(SHORT_SHOW, true);
        FakeHands hands = new FakeHands();
        plugin.auction().hands(hands);
        arenaWorld.getChunkAt(0, -1).load();
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        PlayerMock b = player("B");
        a.performCommand("bm auction join");
        b.performCommand("bm auction join");
        settle();
        // hidden BEFORE the trip: the hall is never seen with a hand in view
        assertEquals("hide A@world SURVIVAL", hands.calls.get(0), hands.calls.toString());
        assertTrue(hands.hidden(a.getUniqueId()) && hands.hidden(b.getUniqueId()));
        assertNotNull(a.getVehicle(), "seated as before");
        advance(20 * SECOND);
        assertEquals(AuctionService.Phase.INTRO, plugin.auction().phase());
        ticks(4);
        assertTrue(camera.count("open A") >= 1, "the camera works as before: " + camera.calls);
        assertTrue(hands.hidden(a.getUniqueId()), "no arm during the introduction");
        for (int i = 0; i < 10 && plugin.auction().phase() == AuctionService.Phase.INTRO; i++) {
            ticks(20);
            assertTrue(hands.hidden(a.getUniqueId()), "no arm during the reveal");
        }
        assertEquals(AuctionService.Phase.BIDDING, plugin.auction().phase());
        assertTrue(hands.hidden(a.getUniqueId()) && hands.hidden(b.getUniqueId()), "no arm while seated in the bidding");
        assertNotNull(a.getVehicle());
        assertEquals(GameMode.SURVIVAL, a.getGameMode(), "never spectator mode");
        // bidding works with the hands hidden
        plugin.money().give(a.getUniqueId(), 1000, TxType.ADMIN_GIVE, "admin", null, "t");
        settle();
        a.performCommand("bm auction bid 100");
        settle();
        assertEquals(100, plugin.auction().currentLot().highBid(), "A's bid was accepted");
        runToIdle();
        // back home, standing, own game mode, hands back: given back AFTER the trip home
        assertEquals(world, a.getWorld());
        assertNull(a.getVehicle());
        assertTrue(hands.hiddenPlayers().isEmpty(), hands.calls.toString());
        assertTrue(hands.calls.contains("show A@world SURVIVAL") && hands.calls.contains("show B@world SURVIVAL"), hands.calls.toString());
        assertFalse(hands.calls.stream().anyMatch(c -> c.contains("SPECTATOR")), hands.calls.toString());
    }

    @Test
    void leavingQuittingAndOtherWaysOutAlwaysGiveTheHandsBack() throws Exception {
        importAndEnable(SHORT_SHOW, false);
        FakeHands hands = new FakeHands();
        plugin.auction().hands(hands);
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        PlayerMock b = player("B");
        PlayerMock c = player("C");
        for (PlayerMock p : List.of(a, b, c)) {
            p.performCommand("bm auction join");
        }
        settle();
        assertEquals(3, hands.hiddenPlayers().size());
        // leave on purpose
        a.performCommand("bm auction leave");
        settle();
        assertFalse(hands.hidden(a.getUniqueId()));
        assertTrue(hands.calls.contains("show A@world SURVIVAL"), hands.calls.toString());
        // a disconnect (or a crash: the next connection starts clean) only forgets them
        b.disconnect();
        settle();
        assertFalse(hands.hidden(b.getUniqueId()));
        // taken out of the auction world by another plugin
        c.teleport(new Location(world, 50, 70, 50));
        settle();
        assertFalse(hands.hidden(c.getUniqueId()));
        assertTrue(hands.calls.contains("show C@world SURVIVAL"), hands.calls.toString());
        // the safety net: anybody hidden who is not at the auction gets their hands back within a second
        PlayerMock d = player("D");
        hands.hide(d);
        advance(SECOND);
        assertFalse(hands.hidden(d.getUniqueId()), "a stray hidden player is released by the loop");
        // the plugin stops in the middle of an auction: everybody's hands come back
        PlayerMock e = player("E");
        e.performCommand("bm auction join");
        settle();
        assertTrue(hands.hidden(e.getUniqueId()));
        server.getPluginManager().disablePlugin(plugin);
        assertFalse(hands.hidden(e.getUniqueId()), "given back when the plugin stops");
        assertNull(e.getVehicle());
    }

    @Test
    void theStaffTestHidesTheArmAndGivesItBackWhenItEndsOrIsStopped() throws Exception {
        importAndEnable(SHORT_SHOW, true);
        FakeHands hands = new FakeHands();
        plugin.auction().hands(hands);
        PlayerMock staff = player("Staff");
        staff.setOp(true);
        staff.performCommand("bm setup test");
        settle();
        ticks(2);
        assertEquals("hide Staff@world SURVIVAL", hands.calls.get(0), "hidden before the trip to the hall");
        assertTrue(hands.hidden(staff.getUniqueId()));
        assertNotNull(staff.getVehicle(), "seated");
        for (int i = 0; i < 12 && plugin.auction().testing(); i++) {
            ticks(20);
            if (plugin.auction().testing()) {
                assertTrue(hands.hidden(staff.getUniqueId()), "hidden during the whole test");
            }
        }
        assertFalse(plugin.auction().testing());
        assertEquals(world, staff.getWorld());
        assertFalse(hands.hidden(staff.getUniqueId()));
        assertEquals("show Staff@world SURVIVAL", hands.calls.get(hands.calls.size() - 1), "given back at home");
        // stopped half-way
        staff.performCommand("bm setup test");
        settle();
        ticks(10);
        assertTrue(hands.hidden(staff.getUniqueId()));
        staff.performCommand("bm setup test stop");
        settle();
        assertFalse(hands.hidden(staff.getUniqueId()));
        assertEquals(world, staff.getWorld());
        assertEquals(GameMode.SURVIVAL, staff.getGameMode());
        assertNull(staff.getVehicle());
        // quitting during a test
        staff.performCommand("bm setup test");
        settle();
        ticks(10);
        staff.disconnect();
        settle();
        assertFalse(hands.hidden(staff.getUniqueId()));
        assertFalse(plugin.auction().testing());
    }

    @Test
    void staffAreToldWhenTheAuctionWorldIsOnThePublicMapAndNothingIsChanged() throws Exception {
        importAndEnable(SHORT_SHOW, false);
        MapServiceFake.Hook map = new MapServiceFake.Hook();
        plugin.map().attach(map, clock.now());
        map.worldOnMap = true;
        String warning = plugin.auction().mapExposure();
        assertNotNull(warning);
        assertTrue(warning.contains("'hall'") && warning.contains("world-settings") && warning.contains("map: enabled: false"), warning);
        assertTrue(plugin.auction().diagnostics().stream().anyMatch(l -> l.contains("shown on the public squaremap")));
        map.worldOnMap = false;
        assertNull(plugin.auction().mapExposure(), "hidden: no warning");
        assertTrue(plugin.auction().diagnostics().stream().anyMatch(l -> l.contains("hidden from the public map")));
        assertTrue(map.log.stream().noneMatch(l -> l.toLowerCase(Locale.ROOT).contains("config")), "the map is only asked, never changed");
        // the auction keeps working whatever the map shows
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        a.performCommand("bm auction join");
        settle();
        assertEquals(arenaWorld, a.getWorld());
        assertNotNull(a.getVehicle());
    }

    @Test
    void participantsAreLeftOffThePublicMapPlayerListAndStaffHidesAreKept() throws Exception {
        importAndEnable(SHORT_SHOW, false);
        MapServiceFake.Hook map = new MapServiceFake.Hook();
        plugin.map().attach(map, clock.now());
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        PlayerMock a = player("A");
        PlayerMock b = player("B");
        PlayerMock c = player("C");
        map.hiddenPlayers.add(c.getUniqueId());   // a staff member hid themselves on the map earlier
        for (PlayerMock p : List.of(a, b, c)) {
            p.performCommand("bm auction join");
        }
        settle();
        assertTrue(map.hiddenPlayers.containsAll(List.of(a.getUniqueId(), b.getUniqueId(), c.getUniqueId())), "nobody at the auction is listed");
        assertEquals(Set.of(a.getUniqueId(), b.getUniqueId()), plugin.auction().offMap(), "only the players this plugin hid");
        b.disconnect();
        settle();
        assertFalse(map.hiddenPlayers.contains(b.getUniqueId()), "listed again for their next visit");
        runToIdle();
        assertFalse(map.hiddenPlayers.contains(a.getUniqueId()), "listed again at home");
        assertTrue(map.hiddenPlayers.contains(c.getUniqueId()), "the staff member's own map hide is kept");
        assertTrue(plugin.auction().offMap().isEmpty());
    }
}
