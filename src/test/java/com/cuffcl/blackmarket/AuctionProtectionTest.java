package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.util.Chunks;
import com.cuffcl.blackmarket.util.Teleports;
import com.cuffcl.blackmarket.util.TimeSource;
import java.io.File;
import java.nio.file.Files;
import java.util.concurrent.CompletableFuture;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The auction room is protected: no building without staff permission, no damage inside the arena. */
class AuctionProtectionTest {
    private ServerMock server;
    private World world;
    private World arenaWorld;
    private BlackMarketPlugin plugin;

    @BeforeEach
    void setUp() throws Exception {
        server = MockBukkit.mock();
        Teleports.use((p, l) -> CompletableFuture.completedFuture(p.teleport(l)));
        Chunks.use((w, x, z) -> CompletableFuture.completedFuture(w.getChunkAt(x, z)));
        world = server.addSimpleWorld("world");
        arenaWorld = server.addSimpleWorld("auction");
        plugin = MockBukkit.load(BlackMarketPlugin.class, new TimeSource.Manual(1_800_000_000_000L), new PluginTest.TextCodec());
        server.getScheduler().performTicks(21);
        File dir = new File(plugin.getDataFolder(), "arenas");
        dir.mkdirs();
        Files.writeString(new File(dir, "room.yml").toPath(), String.join("\n",
                "name: room",
                "arena:",
                "  world: auction",
                "  centre: \"0.5 64 0.5 0 0\"",
                "  radius: 20",
                "  audience:",
                "    - \"0.5 64 0.5 180 0\"",
                "  auctioneer: \"0.5 64 -8.5 0 0\"",
                "  display: \"2.5 64 -6.5 0 0\"",
                "  spectator: \"8.5 64 8.5 180 0\"",
                ""));
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import room"));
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
        for (int i = 0; i < 6; i++) {
            plugin.database().drain();
            server.getScheduler().performOneTick();
        }
    }

    private PlayerMock playerAt(World w, double x, double z) {
        PlayerMock p = server.addPlayer();
        p.teleport(new Location(w, x, 65, z));
        settle();
        return p;
    }

    private boolean breakCancelled(PlayerMock p, Block block) {
        BlockBreakEvent event = new BlockBreakEvent(block, p);
        server.getPluginManager().callEvent(event);
        return event.isCancelled();
    }

    @Test
    void playersCannotBreakBlocksInsideTheArena() {
        Block inside = arenaWorld.getBlockAt(3, 64, 3);
        inside.setType(Material.STONE);
        PlayerMock visitor = playerAt(arenaWorld, 3, 3);
        assertTrue(breakCancelled(visitor, inside));
    }

    @Test
    void staffWithThePermissionMayBuildThere() {
        Block inside = arenaWorld.getBlockAt(3, 64, 3);
        inside.setType(Material.STONE);
        PlayerMock staff = playerAt(arenaWorld, 3, 3);
        staff.addAttachment(plugin, "blackmarket.admin.auction", true);
        assertFalse(breakCancelled(staff, inside));
    }

    @Test
    void blocksOutsideTheArenaAreNotProtected() {
        Block elsewhere = world.getBlockAt(3, 64, 3);
        elsewhere.setType(Material.STONE);
        assertFalse(breakCancelled(playerAt(world, 3, 3), elsewhere));
        Block farAway = arenaWorld.getBlockAt(200, 64, 200);
        farAway.setType(Material.STONE);
        assertFalse(breakCancelled(playerAt(arenaWorld, 200, 200), farAway), "outside the arena's radius");
    }

    @Test
    void nobodyTakesDamageInsideTheArena() {
        PlayerMock inside = playerAt(arenaWorld, 3, 3);
        EntityDamageEvent hit = new EntityDamageEvent(inside, DamageCause.FALL, DamageSource.builder(DamageType.FALL).build(), 4);
        server.getPluginManager().callEvent(hit);
        assertTrue(hit.isCancelled());
        PlayerMock outside = playerAt(world, 3, 3);
        EntityDamageEvent other = new EntityDamageEvent(outside, DamageCause.FALL, DamageSource.builder(DamageType.FALL).build(), 4);
        server.getPluginManager().callEvent(other);
        assertFalse(other.isCancelled());
    }
}
