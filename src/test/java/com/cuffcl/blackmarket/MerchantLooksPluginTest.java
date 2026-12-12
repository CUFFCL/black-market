package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.gui.AdminMenus;
import com.cuffcl.blackmarket.gui.Menu;
import com.cuffcl.blackmarket.market.MarketState;
import com.cuffcl.blackmarket.npc.HologramLayout;
import com.cuffcl.blackmarket.npc.MerchantThemes;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.util.TimeSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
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
 * 1.0.12: the merchant's regional look on the whole plugin: a market on a calibrated Earth map gets its region's
 * look; the merchant's own name tag is hidden (the hologram shows the name); switching the looks off, the test
 * look and the admin page; the shop still opens.
 */
class MerchantLooksPluginTest {
    private static final long START = 1_800_000_000_000L;

    private ServerMock server;
    private World world;
    private BlackMarketPlugin plugin;
    private TimeSource.Manual clock;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        clock = new TimeSource.Manual(START);
        plugin = MockBukkit.load(BlackMarketPlugin.class, clock, new PluginTest.TextCodec());
        server.getScheduler().performTicks(21);
        // an Earth map at 10 blocks per degree, placed so that the market spot (1000, -2000) is Cairo (30.0 N, 31.2 E)
        double west = 1000 - (31.2 + 180) * 10;
        double north = -2000 - (90 - 30.0) * 10;
        assertNull(plugin.setConfig("themes.yml", "earth-map.west-x", west));
        assertNull(plugin.setConfig("themes.yml", "earth-map.east-x", west + 3600));
        assertNull(plugin.setConfig("themes.yml", "earth-map.north-z", north));
        assertNull(plugin.setConfig("themes.yml", "earth-map.south-z", north + 1800));
        assertNull(plugin.setConfig("themes.yml", "earth-map.world", "world"));
    }

    @AfterEach
    void tearDown() {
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

    private void openMarket() {
        CompletableFuture<String> result = plugin.market().spawn(new Location(world, 1000.5, 70, -2000.5));
        settle();
        assertNull(result.join(), "the market opens");
        assertEquals(MarketState.ACTIVE, plugin.market().state());
    }

    private void closeMarket() {
        assertTrue(plugin.market().close("test"));
        for (int i = 0; i < 6; i++) {
            clock.advance(10_000);
            server.getScheduler().performTicks(20);
            settle();
        }
        assertFalse(plugin.market().state().busy(), "closed: " + plugin.market().state());
    }

    private LivingEntity merchant() {
        for (Entity e : world.getEntities()) {
            if (e instanceof LivingEntity living && e.getPersistentDataContainer().has(plugin.presenter().tag(), PersistentDataType.STRING)) {
                return living;
            }
        }
        return null;
    }

    @Test
    void aMarketGetsTheLookOfItsRegionWithoutANameTag() {
        openMarket();
        MerchantThemes.Choice look = plugin.presenter().theme();
        assertNotNull(look);
        assertEquals("desert", look.theme().id(), look.reason());
        assertTrue(look.reason().contains("North Africa"), look.reason());
        assertTrue(look.skin().startsWith("blackmarket/merchant_desert_"), look.skin());
        LivingEntity merchant = merchant();
        assertNotNull(merchant, "the merchant stands there");
        assertFalse(merchant.isCustomNameVisible(), "no name tag over the merchant (and so no hearts under it): the hologram shows the name");
        assertTrue(plugin.diagnosticLines().stream().anyMatch(l -> l.contains("Desert Trader")), "the look is in the diagnostics");

        // the shop still opens on a right-click
        PlayerMock p = server.addPlayer("Buyer");
        settle();
        // the plugin refuses teleports next to the merchant; the test player may (bypass permission)
        p.addAttachment(plugin, "blackmarket.teleport.bypass", true);
        p.teleport(new Location(world, 1001.5, 70, -2000.5));
        server.getPluginManager().callEvent(new PlayerInteractEntityEvent(p, merchant, EquipmentSlot.HAND));
        settle();
        StringBuilder said = new StringBuilder();
        Component c;
        while ((c = p.nextComponentMessage()) != null) {
            said.append(Text.plain(c)).append(" | ");
        }
        assertNotNull(Menu.current(p), "the shop opened; the player was told: " + said + "; merchants " + world.getEntities().stream()
                .filter(e -> e.getPersistentDataContainer().has(plugin.presenter().tag(), PersistentDataType.STRING)).count());
    }

    /** 1.0.13: the title above the merchant: three text displays of their own size, no box, fully lit, just above the head. */
    @Test
    void theTitleIsCompactWithoutABox() {
        openMarket();
        List<TextDisplay> lines = new ArrayList<>();
        for (Entity e : world.getEntities()) {
            if (e instanceof TextDisplay t && e.getPersistentDataContainer().has(plugin.presenter().tag(), PersistentDataType.STRING)) {
                lines.add(t);
            }
        }
        assertEquals(3, lines.size(), "one text display per line");
        lines.sort(Comparator.comparingDouble((TextDisplay t) -> t.getTransformation().getTranslation().y()).reversed());
        String[] texts = lines.stream().map(t -> Text.plain(t.text())).toArray(String[]::new);
        assertEquals("The Underground Merchant", texts[0]);
        assertEquals("Right-click to trade", texts[1]);
        assertTrue(texts[2].startsWith("Leaves in "), texts[2]);
        float name = lines.get(0).getTransformation().getScale().x();
        float hint = lines.get(1).getTransformation().getScale().x();
        float timer = lines.get(2).getTransformation().getScale().x();
        assertTrue(name > timer && timer > hint, name + " " + hint + " " + timer);
        for (TextDisplay t : lines) {
            assertEquals(0, t.getBackgroundColor() == null ? -1 : t.getBackgroundColor().asARGB(), "no box behind the text");
            assertTrue(t.isShadowed(), "a letter shadow");
            assertEquals(new Display.Brightness(15, 15), t.getBrightness(), "fully lit: the same at night and underground");
            assertEquals(70 + 2.05, t.getLocation().getY(), 1e-6, "all lines stand just above the merchant's head");
        }
        // the countdown changes only the text of the bottom line
        clock.advance(60_000);
        server.getScheduler().performTicks(100);
        settle();
        assertTrue(lines.stream().allMatch(Entity::isValid), "the same displays stay");
    }

    /** 1.0.13: a config.yml with the old default title gets the compact one; a title of your own stays. */
    @Test
    void theOldDefaultTitleIsUpgraded() throws Exception {
        Path file = plugin.getDataFolder().toPath().resolve("config.yml");
        String text = Files.readString(file);
        YamlConfiguration y = new YamlConfiguration();
        y.loadFromString(text);
        y.set("merchant.hologram.lines", HologramLayout.OLD_LINES);
        y.set("merchant.hologram.height", 2.9);
        y.set("merchant.hologram.background", null);
        Files.writeString(file, y.saveToString());
        plugin.reloadAll();
        YamlConfiguration after = YamlConfiguration.loadConfiguration(file.toFile());
        assertEquals(2.05, after.getDouble("merchant.hologram.height"), 1e-9);
        assertEquals("none", after.getString("merchant.hologram.background"));
        assertEquals(3, after.getMapList("merchant.hologram.lines").size());

        after.set("merchant.hologram.lines", List.of("<gold>My own title"));
        Files.writeString(file, after.saveToString());
        plugin.reloadAll();
        assertEquals(List.of("<gold>My own title"),
                YamlConfiguration.loadConfiguration(file.toFile()).getStringList("merchant.hologram.lines"));
    }

    @Test
    void offTheTestLookAndTheHologramSwitch() {
        plugin.setConfig("config.yml", "merchant.themes.override", "northern");
        openMarket();
        assertEquals("northern", plugin.presenter().theme().theme().id(), "the test look wins");
        closeMarket();

        plugin.setConfig("config.yml", "merchant.themes.override", "none");
        plugin.setConfig("config.yml", "merchant.themes.enabled", false);
        openMarket();
        assertEquals("default", plugin.presenter().theme().theme().id(), "off: the Black Market Trader");
        closeMarket();

        // without the hologram the merchant shows its name itself
        plugin.setConfig("config.yml", "merchant.hologram.enabled", false);
        openMarket();
        assertTrue(merchant().isCustomNameVisible());
    }

    @Test
    void theAdminPageChangesTheSettings() {
        PlayerMock staff = server.addPlayer("Staff");
        staff.setOp(true);
        settle();
        AdminMenus.looks(plugin, staff).open(staff);
        assertTrue(plugin.merchantThemes().enabled());
        staff.simulateInventoryClick(staff.getOpenInventory(), ClickType.LEFT, 10);
        assertFalse(plugin.merchantThemes().enabled(), "Regional looks switched off");
        staff.simulateInventoryClick(staff.getOpenInventory(), ClickType.LEFT, 11);
        assertFalse(plugin.merchantThemes().props(), "Regional props switched off");
        staff.simulateInventoryClick(staff.getOpenInventory(), ClickType.LEFT, 13);
        assertEquals("", plugin.merchantThemes().override(), "the empty test look becomes the 'none' option");
        staff.simulateInventoryClick(staff.getOpenInventory(), ClickType.LEFT, 13);
        assertEquals("default", plugin.merchantThemes().override(), "then the first look");
        staff.simulateInventoryClick(staff.getOpenInventory(), ClickType.LEFT, 12);
        assertEquals("northern", plugin.merchantThemes().fallback().id(), "the fallback moved to the next look");
        // Market Control links to the page
        AdminMenus.marketControl(plugin, staff).open(staff);
        staff.simulateInventoryClick(staff.getOpenInventory(), ClickType.LEFT, 16);
        assertTrue(Menu.current(staff) != null);
        // the Earth map page: "use my X as the west edge"
        staff.teleport(new Location(world, -777, 70, 5));
        AdminMenus.earthMap(plugin, staff).open(staff);
        staff.simulateInventoryClick(staff.getOpenInventory(), ClickType.LEFT, 20);
        assertEquals(-777, plugin.configs().themes().getInt("earth-map.west-x"));
    }
}
