package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.auction.AuctionService;
import com.cuffcl.blackmarket.cinematic.Timeline;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Chunks;
import com.cuffcl.blackmarket.util.Teleports;
import com.cuffcl.blackmarket.util.TimeSource;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1.0.7: the venue is called "The Secret Exchange" everywhere players see it. Worlds, arena positions,
 * seating, cameras and lights are unchanged; texts of older files are upgraded unless staff wrote them.
 */
class BrandingTest {
    private static final String WORLD = "Secret_exchange_v2";
    /**
     * sha256 of the v2 arena file up to its cinematic section, without comments: the same as in 1.0.6 (1.0.9 changed
     * only the timeline; every position, seat, chair group, light and camera is unchanged).
     */
    private static final String V2_LAYOUT = "3744af0ec6494d7b1a6490972db8d2ca511ba13d6df885a6de9474408b79ab6a";
    private static final String V1_LAYOUT = "ee42b0292f561fc020a28a12c3e62c0c3d24729540bf732b03ceea11c2ea4300";
    /** The timeline an import of 1.0.5 or 1.0.6 put into auction.yml (the texts with the old name). */
    private static final String OLD_TITLE = "<gradient:#f2c14e:#ffdd8a><bold>THE OBSIDIAN EXCHANGE";
    private static final String OLD_WELCOME =
            "<#f2c14e>✦ <auctioneer></#f2c14e> <dark_gray>·</dark_gray> <white>Good evening, and welcome to the Obsidian Exchange.";

    private ServerMock server;
    private World hall;
    private BlackMarketPlugin plugin;
    private TimeSource.Manual clock;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        Teleports.use((p, l) -> CompletableFuture.completedFuture(p.teleport(l)));
        Chunks.use((w, x, z) -> CompletableFuture.completedFuture(w.getChunkAt(x, z)));
        server.addSimpleWorld("world");
        hall = server.addSimpleWorld(WORLD);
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

    private static String plain(List<Component> lines) {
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

    private static String resource(String name) throws IOException {
        try (InputStream in = BrandingTest.class.getResourceAsStream(name)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String layout(String arena) throws Exception {
        List<String> keep = new ArrayList<>();
        for (String line : arena.split("\n", -1)) {
            if (!line.startsWith("#") && !line.contains("type: TITLE") && !line.contains("type: CHAT")) {
                keep.add(line);
            }
        }
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(String.join("\n", keep).getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void noOldBrandingRemainsInAnythingPlayersCanSee() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path root : List.of(Path.of("src", "main", "resources"), Path.of("src", "main", "java"))) {
            try (Stream<Path> files = Files.walk(root)) {
                for (Path f : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                    if (f.toString().contains("defaults-history") || f.toString().endsWith(".png")) {
                        continue;   // the old defaults are kept on purpose: they are how unchanged lines are recognised
                    }
                    String text = Files.readString(f, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
                    if (text.contains("obsidian exchange") || text.contains("obsidianexchange")) {
                        // Timeline.java names the old texts it upgrades: that is the only allowed place
                        if (!f.getFileName().toString().equals("Timeline.java")) {
                            found.add(f.toString());
                        }
                    }
                }
            }
        }
        assertTrue(found.isEmpty(), "old branding in: " + found);
        for (String key : List.of("auction.announce-open", "auction.join-ok", "auction.join-ok-bidding")) {
            assertTrue(plugin.messages().defaultRaw(key).contains("THE SECRET EXCHANGE"), key);
        }
        assertTrue(plugin.messages().defaultRaw("auction.gui.title").contains("The Secret Exchange"));
    }

    @Test
    void theBundledArenasSayTheSecretExchangeAndKeepEveryPosition() throws Exception {
        String v2 = resource("/arenas/obsidian_exchange_v2.yml");
        String v1 = resource("/arenas/obsidian_exchange.yml");
        assertEquals(V2_LAYOUT, layout(v2.substring(0, v2.indexOf("cinematic:"))), "world, seats, chair groups, lights, NPCs and cameras are exactly as in 1.0.6");
        assertEquals(V1_LAYOUT, layout(v1), "the first venue's arena is unchanged except its texts");
        assertTrue(v2.contains("<bold>THE SECRET EXCHANGE\""), "the main cinematic title");
        assertTrue(v2.contains("welcome to the Secret Exchange."), "the auctioneer's welcome");
        assertTrue(v1.contains("welcome to the Secret Exchange.") && v1.contains("<gray>The Secret Exchange"));
        assertTrue(v2.contains("world: obsidian_exchange_v2"), "the internal world name stays (an import can name another world)");
    }

    @Test
    void anAlreadyImportedArenaShowsTheNewNameWithoutAReimportAndKeepsStaffTexts() throws Exception {
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import obsidian_exchange_v2 " + WORLD));
        settle();
        String coords = String.join("|", plugin.configs().auction().getStringList("arena.audience")) + String.join("|",
                plugin.configs().auction().getStringList("arena.cameras"));
        // the auction.yml of a server that imported the hall with 1.0.5 or 1.0.6: the old texts, and one staff line
        List<Map<?, ?>> old = new ArrayList<>(plugin.configs().auction().getMapList("cinematic.timeline"));
        List<Map<String, Object>> rewritten = new ArrayList<>();
        for (Map<?, ?> row : old) {
            Map<String, Object> m = new LinkedHashMap<>();
            row.forEach((k, v) -> m.put(String.valueOf(k), v));
            if ("TITLE".equals(m.get("type")) && String.valueOf(m.get("title")).contains("SECRET")) {
                m.put("title", OLD_TITLE);
            }
            if ("CHAT".equals(m.get("type")) && String.valueOf(m.get("text")).contains("welcome to the Secret Exchange")) {
                m.put("text", OLD_WELCOME);
            }
            rewritten.add(m);
        }
        rewritten.add(Map.of("at", 200, "type", "CHAT", "text", "<white>Our own line about the Obsidian Exchange."));
        plugin.setConfig("auction.yml", "cinematic.timeline", rewritten);
        String file = Files.readString(plugin.configs().file("auction.yml").path());
        assertTrue(file.contains("THE OBSIDIAN EXCHANGE"), "the old texts really are in the file");
        Timeline t = plugin.auction().timeline();
        assertTrue(t.steps().stream().anyMatch(s -> s.type() == Timeline.Type.TITLE && s.title().contains("THE SECRET EXCHANGE")));
        assertTrue(t.steps().stream().noneMatch(s -> s.title().contains("OBSIDIAN")));
        assertTrue(t.steps().stream().anyMatch(s -> s.text().contains("welcome to the Secret Exchange.")));
        assertTrue(t.steps().stream().anyMatch(s -> s.text().equals("<white>Our own line about the Obsidian Exchange.")), "a staff text is kept");
        assertEquals(file, Files.readString(plugin.configs().file("auction.yml").path()), "auction.yml itself is not rewritten");
        assertEquals(coords, String.join("|", plugin.configs().auction().getStringList("arena.audience")) + String.join("|",
                plugin.configs().auction().getStringList("arena.cameras")), "no position moved");
        assertEquals(WORLD, plugin.auction().arena().world(), "the renamed world stays");
        assertEquals(100, plugin.auction().seating().seatCount());
        assertEquals(8, plugin.auction().arena().cameras().size());
        assertTrue(plugin.auction().sitting());
    }

    @Test
    void theRealIntroductionWelcomesGuestsToTheSecretExchange() {
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "bm setup import obsidian_exchange_v2 " + WORLD));
        settle();
        plugin.setConfig("auction.yml", "arena.enabled", true);
        plugin.setConfig("auction.yml", "join.window-seconds", 10);
        // the mock server cannot turn mannequin NPCs (eye height); every title and dialogue line of the real timeline stays
        List<Map<?, ?>> steps = new ArrayList<>(plugin.configs().auction().getMapList("cinematic.timeline"));
        steps.removeIf(m -> "NPC".equals(m.get("type")) || "FLASH".equals(m.get("type")));
        plugin.setConfig("auction.yml", "cinematic.timeline", steps);
        plugin.auction().director().cameras(new SittingPluginTest.FakeCamera());
        plugin.auction().items().add(new ItemStack(Material.DIAMOND), ShopItem.Rarity.RARE, 100, 10);
        settle();
        PlayerMock guest = server.addPlayer("Guest");
        guest.teleport(new Location(server.getWorld("world"), 0.5, 70, 0.5));
        settle();
        CompletableFuture<String> opened = plugin.auction().begin(server.getConsoleSender(), null);
        settle();
        assertEquals(null, opened.getNow("still opening"), "the auction opened");
        StringBuilder heard = new StringBuilder();
        for (int i = 0; i < 3; i++) {
            clock.advance(1000);
            server.getScheduler().performTicks(20);
            settle();
            heard.append(plain(drain(guest)));
        }
        String announce = heard.toString();
        assertTrue(announce.contains("THE SECRET EXCHANGE"), announce);
        guest.performCommand("bm auction join");
        settle();
        String welcome = plain(drain(guest));
        assertTrue(welcome.contains("THE SECRET EXCHANGE") && welcome.contains("Your seat is ready"), welcome);
        assertNotNull(guest.getVehicle(), "seating is unchanged: the guest sits");
        StringBuilder show = new StringBuilder();
        for (int i = 0; i < 80 && plugin.auction().phase() != AuctionService.Phase.BIDDING; i++) {
            clock.advance(1000);
            server.getScheduler().performTicks(20);
            settle();
            show.append(plain(drain(guest)));
        }
        assertEquals(AuctionService.Phase.BIDDING, plugin.auction().phase());
        assertTrue(show.toString().contains("Good evening, and welcome to the Secret Exchange."), show.toString());
        assertFalse(show.toString().toLowerCase(Locale.ROOT).contains("obsidian"), show.toString());
        plugin.auction().cancel("TEST");
        settle();
    }

    @Test
    void unchangedMessagesOfOlderFilesGetTheNewNameAndEditedOnesAreKept() throws Exception {
        Path file = plugin.configs().file("messages.yml").path();
        String old = resource("/defaults-history/messages-1.0.6.yml");
        assertTrue(old.contains("THE OBSIDIAN EXCHANGE"), "the 1.0.5/1.0.6 defaults had the old name");
        String edited = old.replace("title: \"<#5b2a99>✦ The Obsidian Exchange\"", "title: \"<red>Our auction\"");
        Files.writeString(file, edited);
        plugin.reloadAll();
        assertTrue(plugin.messages().raw("auction.join-ok").contains("THE SECRET EXCHANGE"), plugin.messages().raw("auction.join-ok"));
        assertTrue(plugin.messages().raw("auction.announce-open").contains("THE SECRET EXCHANGE"));
        assertEquals("<red>Our auction", plugin.messages().raw("auction.gui.title"), "a line staff changed is kept");
        // and a 1.0.4 file (the bracket prefix) still upgrades straight to the new style and name
        Files.writeString(file, resource("/defaults-history/messages-1.0.4.yml"));
        plugin.reloadAll();
        assertTrue(plugin.messages().raw("auction.join-ok").contains("THE SECRET EXCHANGE"));
        assertFalse(plugin.messages().raw("prefix").contains("["));
    }
}
