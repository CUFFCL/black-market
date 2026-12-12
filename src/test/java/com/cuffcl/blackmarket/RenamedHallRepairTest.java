package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.auction.AuctionService;
import com.cuffcl.blackmarket.auction.Seating;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Chunks;
import com.cuffcl.blackmarket.util.Teleports;
import com.cuffcl.blackmarket.util.TimeSource;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1.0.6: the Secret Exchange hall (then called the Obsidian Exchange II) imported under another name (a renamed Multiverse world), and chair
 * positions that were changed in the world after the import: validation names every such position, the
 * repair shows them first, keeps a backup, puts the expected blocks back, and can be undone.
 */
class RenamedHallRepairTest {
    private static final String WORLD = "Secret_exchange_v2";
    /** The twelve positions of the report: VIP balcony chairs that hold polished blackstone stairs. */
    private static final int[][] CHANGED = {
        {-5, 76, 13}, {5, 76, 13}, {-6, 76, 13}, {6, 76, 13}, {-9, 76, 13}, {9, 76, 13}, {-10, 76, 13}, {10, 76, 13},
        {-5, 77, 15}, {5, 77, 15}, {-6, 77, 15}, {6, 77, 15},
    };

    private ServerMock server;
    private World hall;
    private BlackMarketPlugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        Teleports.use((p, l) -> CompletableFuture.completedFuture(p.teleport(l)));
        Chunks.use((w, x, z) -> CompletableFuture.completedFuture(w.getChunkAt(x, z)));
        server.addSimpleWorld("world");
        hall = server.addSimpleWorld(WORLD);
        plugin = MockBukkit.load(BlackMarketPlugin.class, new TimeSource.Manual(1_800_000_000_000L), new PluginTest.TextCodec());
        server.getScheduler().performTicks(21);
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

    private List<String> run(String command) {
        PlayerMock staff = server.getPlayer("Staff") == null ? server.addPlayer("Staff") : (PlayerMock) server.getPlayer("Staff");
        staff.setOp(true);
        while (staff.nextComponentMessage() != null) {
            // drop older lines
        }
        staff.performCommand(command);
        settle();
        List<String> out = new ArrayList<>();
        Component c;
        while ((c = staff.nextComponentMessage()) != null) {
            out.add(PlainTextComponentSerializer.plainText().serialize(c));
        }
        return out;
    }

    private void loadHallChunks() {
        for (long key : plugin.auction().seating().chunks()) {
            hall.getChunkAt((int) (key >> 32), (int) key).load();
        }
    }

    private void damage() {
        for (int[] p : CHANGED) {
            hall.getBlockAt(p[0], p[1], p[2]).setType(Material.POLISHED_BLACKSTONE_STAIRS);
        }
    }

    private int stairs() {
        int n = 0;
        for (int[] p : CHANGED) {
            if (hall.getBlockAt(p[0], p[1], p[2]).getType() == Material.POLISHED_BLACKSTONE_STAIRS) {
                n++;
            }
        }
        return n;
    }

    @Test
    void theHallCanBeImportedUnderItsRenamedWorldName() {
        List<String> plain = run("bm setup import obsidian_exchange_v2");
        assertTrue(String.join(" ", plain).contains("is not loaded. If you renamed it"), plain.toString());
        List<String> lines = run("bm setup import obsidian_exchange_v2 " + WORLD);
        assertTrue(String.join(" ", lines).contains("arena.world is '" + WORLD + "'"), lines.toString());
        assertEquals(WORLD, plugin.configs().auction().getString("arena.world"), "the world keeps its own spelling");
        assertEquals(WORLD, plugin.auction().arena().world());
        // written in other case: the loaded world's own name is used everywhere
        plugin.setConfig("auction.yml", "arena.world", "secret_exchange_v2");
        assertEquals(WORLD, plugin.auction().arena().world());
        assertTrue(plugin.auction().arena().inside(hall, new Location(hall, 0.5, 70, 0.5)));
        assertNotNull(AuctionService.findWorld("SECRET_EXCHANGE_V2"));
    }

    @Test
    void changedChairPositionsAreListedRepairedWithABackupAndCanBeUndone() {
        run("bm setup import obsidian_exchange_v2 " + WORLD);
        loadHallChunks();
        Seating seating = plugin.auction().seating();
        assertTrue(seating.mismatches(hall).isEmpty(), "an empty (all air) hall is the resting state");
        damage();
        List<Seating.Mismatch> wrong = seating.mismatches(hall);
        assertEquals(12, wrong.size());
        assertEquals("-5 76 13", wrong.get(0).change().x() + " " + wrong.get(0).change().y() + " " + wrong.get(0).change().z(),
                "the first one in group order, as in the report");
        List<String> problems = seating.validate(hall, plugin.auction().arena().audience(), true);
        String validation = String.join(" ", problems);
        assertTrue(validation.contains("12 chair positions"), validation);
        for (int[] p : CHANGED) {
            assertTrue(validation.contains(p[0] + " " + p[1] + " " + p[2] + " is "), "every position is named: " + p[0] + " " + p[1] + " " + p[2]);
        }
        assertTrue(validation.contains("/blackmarket setup repair"), validation);
        // the preview changes nothing
        List<String> preview = run("bm setup repair");
        assertTrue(String.join(" ", preview).contains("12 chair position(s)"), preview.toString());
        assertEquals(12, stairs(), "the preview changed nothing");
        // nobody may be where a block changes: a player standing on one position keeps it
        PlayerMock guest = server.addPlayer("Guest");
        guest.teleport(new Location(hall, 9.5, 77.0, 13.5));
        List<String> done = run("bm setup repair confirm");
        assertTrue(String.join(" ", done).contains("Repaired 11"), done.toString());
        assertTrue(String.join(" ", done).contains("Left alone"), done.toString());
        assertEquals(1, stairs());
        guest.teleport(new Location(hall, 0.5, 71, 10.5));
        assertTrue(String.join(" ", run("bm setup repair confirm")).contains("Repaired 1"));
        assertEquals(0, stairs());
        assertTrue(seating.mismatches(hall).isEmpty());
        assertTrue(seating.validate(hall, plugin.auction().arena().audience(), true).isEmpty(), "validate is clean after the repair");
        // the backups hold what was there
        File[] backups = new File(plugin.getDataFolder(), "repairs").listFiles();
        assertNotNull(backups);
        assertEquals(2, backups.length);
        int lines = 0;
        for (File f : backups) {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
            assertEquals(WORLD, y.getString("world"));
            for (String l : y.getStringList("blocks")) {
                assertTrue(l.contains("polished_blackstone_stairs") && l.contains("| minecraft:air"), l);
                lines++;
            }
        }
        assertEquals(12, lines);
        // undo puts the newest backup back (the one position repaired last), then the older one
        assertTrue(String.join(" ", run("bm setup repair undo")).contains("Put back 1"));
        assertEquals(1, stairs());
        assertTrue(String.join(" ", run("bm setup repair undo")).contains("Put back 11"));
        assertEquals(12, stairs());
        assertTrue(String.join(" ", run("bm setup repair undo")).contains("No repair backup"));
        // and repaired again
        run("bm setup repair confirm");
        assertEquals(0, stairs());
        assertFalse(plugin.auction().running());
    }

    @Test
    void theRepairIsRefusedDuringAnAuctionButThePreviewWorks() {
        run("bm setup import obsidian_exchange_v2 " + WORLD);
        loadHallChunks();
        damage();
        plugin.setConfig("auction.yml", "arena.enabled", true);
        plugin.auction().items().add(new ItemStack(Material.DIAMOND), ShopItem.Rarity.RARE, 100, 10);
        settle();
        plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        assertTrue(plugin.auction().running());
        assertTrue(String.join(" ", run("bm setup repair confirm")).contains("Not while an auction"));
        assertEquals(12, stairs());
        assertTrue(String.join(" ", run("bm setup repair")).contains("12 chair position(s)"));
        plugin.auction().cancel("TEST");
    }
}
