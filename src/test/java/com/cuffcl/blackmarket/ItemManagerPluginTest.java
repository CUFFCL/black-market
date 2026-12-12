package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.auction.AuctionStore;
import com.cuffcl.blackmarket.catalog.Catalogue;
import com.cuffcl.blackmarket.catalog.Draft;
import com.cuffcl.blackmarket.catalog.DraftStore;
import com.cuffcl.blackmarket.catalog.ItemManager;
import com.cuffcl.blackmarket.gui.AdminMenus;
import com.cuffcl.blackmarket.gui.ItemWizard;
import com.cuffcl.blackmarket.gui.Menu;
import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.util.TimeSource;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.event.inventory.ClickType;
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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1.0.11: the item manager through its menus, as staff use it: stage copies, NEXT, review with left/right clicks,
 * confirm and save, for the shop and the auction catalogue; resume, cancel, duplicates, a failing database, 1, 10
 * and 50 items, and permissions. The staff member's own inventory never changes.
 */
class ItemManagerPluginTest {
    private static final long START = 1_800_000_000_000L;
    private static final Material[] TEN = {Material.DIRT, Material.DIAMOND_SWORD, Material.NETHERITE_SWORD, Material.ELYTRA, Material.DRAGON_EGG,
        Material.ZOMBIE_SPAWN_EGG, Material.BEACON, Material.IRON_INGOT, Material.EMERALD, Material.NETHER_STAR};

    private ServerMock server;
    private BlackMarketPlugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        server.addSimpleWorld("world");
        plugin = MockBukkit.load(BlackMarketPlugin.class, new TimeSource.Manual(START), new PluginTest.TextCodec());
        server.getScheduler().performTicks(21);
        // the analysis runs on the calling thread in tests (on a server it runs off the main thread)
        assertNull(plugin.setConfig("rarity.yml", "analyse-async", false));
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

    private PlayerMock staff() {
        PlayerMock p = server.addPlayer("Staff");
        p.setOp(true);
        settle();
        return p;
    }

    private static void give(PlayerMock p, Material... types) {
        for (int i = 0; i < types.length; i++) {
            p.getInventory().setItem(i, new ItemStack(types[i], 1 + i % 3));
        }
    }

    private static List<String> inventory(PlayerMock p) {
        List<String> out = new ArrayList<>();
        for (ItemStack s : p.getInventory().getContents()) {
            out.add(s == null ? "-" : s.getType() + "x" + s.getAmount() + (s.hasItemMeta() ? s.getItemMeta().toString() : ""));
        }
        return out;
    }

    private static void click(PlayerMock p, int rawSlot, ClickType type) {
        p.simulateInventoryClick(p.getOpenInventory(), type, rawSlot);
    }

    /** A click on the staff member's own inventory slot (hotbar 0-8, then 9-35) below a six-row menu. */
    private static void clickOwn(PlayerMock p, int inventorySlot) {
        click(p, p.getOpenInventory().getTopInventory().getSize() + inventorySlot, ClickType.LEFT);
    }

    private static String name(PlayerMock p, int slot) {
        ItemStack s = p.getOpenInventory().getTopInventory().getItem(slot);
        return s == null || !s.hasItemMeta() || !s.getItemMeta().hasDisplayName() ? "" : Text.plain(s.getItemMeta().displayName());
    }

    private Draft draft(PlayerMock p, String cat) {
        return plugin.items().draft(p.getUniqueId(), cat);
    }

    private static Draft.Entry entry(Draft d, Material m, BlackMarketPlugin plugin) {
        for (Draft.Entry e : d.entries()) {
            if (plugin.shop().decode(e.data).getType() == m) {
                return e;
            }
        }
        throw new AssertionError(m + " is not in the draft");
    }

    // ---------------------------------------------------------------- the whole flow

    @Test
    void tenItemsAreStagedSortedReviewedAndSavedWithoutTouchingTheInventory() {
        PlayerMock staff = staff();
        give(staff, TEN);
        List<String> before = inventory(staff);
        int saved = plugin.shop().catalogue().size();
        ItemWizard.add(plugin, staff, "shop", new int[1]).open(staff);
        for (int i = 0; i < TEN.length; i++) {
            clickOwn(staff, i);
        }
        clickOwn(staff, 3);
        settle();
        Draft d = draft(staff, "shop");
        assertEquals(10, d.size(), "ten copies; clicking the same item twice adds it once");
        assertEquals(before, inventory(staff), "nothing was taken from the staff member");
        assertEquals(saved, plugin.shop().catalogue().size(), "a draft is never on sale");
        assertEquals(10, plugin.database().sync(DraftStore::all).get(0).size(), "the draft is in the database after every change");
        assertTrue(name(staff, 40).contains("10"), "the counter: " + name(staff, 40));

        // NEXT: sorted into rarities, the review opens
        click(staff, 53, ClickType.LEFT);
        settle();
        assertEquals(Draft.Step.REVIEW, d.step());
        assertTrue(d.entries().stream().allMatch(Draft.Entry::analysed));
        assertEquals(Rarity.MYTHIC, entry(d, Material.DRAGON_EGG, plugin).suggested, "a rule of rarity.yml");
        assertEquals(Rarity.COMMON, entry(d, Material.DIRT, plugin).suggested);
        for (Rarity r : Rarity.values()) {
            int slot = new int[] {19, 20, 21, 23, 24, 25}[r.ordinal()];
            assertTrue(name(staff, slot).startsWith(r.display()), "all six categories are shown, also empty ones: " + name(staff, slot));
        }

        // the Mythic category: left-click stays Mythic (no wrap to Common), right-click moves it down
        click(staff, 25, ClickType.LEFT);
        Draft.Entry egg = entry(d, Material.DRAGON_EGG, plugin);
        click(staff, 0, ClickType.LEFT);
        assertEquals(Rarity.MYTHIC, egg.effective(), "Mythic is the highest; nothing wraps around");
        click(staff, 0, ClickType.RIGHT);
        assertEquals(Rarity.LEGENDARY, egg.effective());
        assertTrue(egg.manual);
        assertEquals(1, d.manualCount());

        // the Common category: right-click stays Common, left-click moves the dirt up and back down = the suggestion again
        ItemWizard.category(plugin, staff, "shop", Rarity.COMMON, new int[1]).open(staff);
        Draft.Entry dirt = entry(d, Material.DIRT, plugin);
        int index = d.of(Rarity.COMMON).indexOf(dirt);
        click(staff, index, ClickType.RIGHT);
        assertEquals(Rarity.COMMON, dirt.effective(), "Common is the lowest");
        click(staff, index, ClickType.LEFT);
        assertEquals(Rarity.UNCOMMON, dirt.effective());
        ItemWizard.category(plugin, staff, "shop", Rarity.UNCOMMON, new int[1]).open(staff);
        click(staff, d.of(Rarity.UNCOMMON).indexOf(dirt), ClickType.RIGHT);
        assertEquals(Rarity.COMMON, dirt.effective());
        assertFalse(dirt.manual, "back at the suggestion is not a manual change");

        // shift-click: settings; a price for the elytra
        ItemWizard.options(plugin, staff, "shop", entry(d, Material.ELYTRA, plugin).entry, () -> ItemWizard.review(plugin, staff, "shop")).open(staff);
        click(staff, 31, ClickType.LEFT);
        assertFalse(entry(d, Material.ELYTRA, plugin).enabled, "disabled in the draft");

        // FINISH, then CONFIRM AND SAVE
        ItemWizard.finish(plugin, staff, "shop").open(staff);
        assertTrue(name(staff, 31).contains("CONFIRM"));
        click(staff, 31, ClickType.LEFT);
        assertNull(Menu.current(staff), "the menu closes at once, so the button cannot be pressed twice");
        settle();
        assertEquals(saved + 10, plugin.shop().catalogue().size(), "all ten, once");
        assertNull(draft(staff, "shop"), "the draft is gone");
        assertTrue(plugin.database().sync(DraftStore::all).isEmpty());
        ShopItem eggItem = plugin.shop().catalogue().stream().filter(i -> plugin.shop().decode(i.data()).getType() == Material.DRAGON_EGG)
                .findFirst().orElseThrow();
        assertEquals(Rarity.LEGENDARY, eggItem.rarity(), "the staff choice is saved");
        assertEquals(2500, eggItem.price(), "the default price of a Legendary item (rarity.yml)");
        assertFalse(plugin.shop().catalogue().stream().filter(i -> plugin.shop().decode(i.data()).getType() == Material.ELYTRA)
                .findFirst().orElseThrow().enabled());
        assertEquals(1, plugin.items().remembered(), "the changed rarity is remembered for this exact item");
        assertEquals(before, inventory(staff), "the staff member's items are untouched after saving too");

        // the same egg again: the remembered rarity is suggested
        ItemWizard.add(plugin, staff, "shop", new int[1]).open(staff);
        clickOwn(staff, 4);
        click(staff, 53, ClickType.LEFT);
        settle();
        Draft again = draft(staff, "shop");
        assertEquals(Rarity.LEGENDARY, again.entries().get(0).suggested);
        assertTrue(again.entries().get(0).duplicateOf > 0, "and it is recognised as already saved");
        assertTrue(again.entries().get(0).skipped(), "so it is skipped unless staff keep a second copy");
    }

    @Test
    void oneItemIntoTheAuctionCatalogueWithItsDefaults() {
        PlayerMock staff = staff();
        give(staff, Material.NETHER_STAR);
        int before = plugin.auction().items().cached().size();
        ItemWizard.add(plugin, staff, "auction", new int[1]).open(staff);
        clickOwn(staff, 0);
        click(staff, 52, ClickType.LEFT);
        settle();
        ItemWizard.finish(plugin, staff, "auction").open(staff);
        click(staff, 30, ClickType.LEFT);
        settle();
        List<AuctionStore.Item> items = plugin.database().sync(AuctionStore::items);
        assertEquals(before + 1, items.size());
        AuctionStore.Item star = items.get(items.size() - 1);
        assertEquals(Rarity.EPIC, star.rarity());
        assertEquals(2000, star.startPrice(), "the default starting bid of an Epic lot");
        assertEquals(200, star.increment(), "the default raise: 10% of the starting bid");
        assertEquals(10, star.weight());
        assertFalse(star.repeatable(), "one-off unless staff say otherwise");
        assertEquals(before + 1, plugin.auction().items().cached().size(), "the auction sees it at once");
        assertEquals(0, plugin.shop().catalogue().stream().filter(i -> plugin.shop().decode(i.data()).getType() == Material.NETHER_STAR).count(),
                "the catalogues stay separate");
    }

    @Test
    void fiftyItemsArePagedAndAllSaved() {
        PlayerMock staff = staff();
        Draft d = plugin.items().open(staff.getUniqueId(), "shop", Draft.Mode.ADD);
        for (int i = 1; i <= 50; i++) {
            ItemStack s = new ItemStack(Material.PAPER);
            int n = i;
            s.editMeta(m -> m.displayName(Component.text("Note " + n)));
            assertNotNull(plugin.items().stage(d, s));
        }
        plugin.items().persist(d);
        int[] page = new int[1];
        ItemWizard.add(plugin, staff, "shop", page).open(staff);
        assertEquals(Material.PAPER, staff.getOpenInventory().getTopInventory().getItem(35).getType(), "page 1 is full (36)");
        click(staff, 47, ClickType.LEFT);
        assertEquals(1, page[0]);
        assertEquals(Material.PAPER, staff.getOpenInventory().getTopInventory().getItem(13).getType(), "page 2 holds the other 14");
        assertEquals(Material.GRAY_STAINED_GLASS_PANE, staff.getOpenInventory().getTopInventory().getItem(14).getType());
        click(staff, 53, ClickType.LEFT);
        settle();
        int common = d.of(Rarity.COMMON).size();
        assertEquals(50, common);
        int[] cpage = new int[1];
        ItemWizard.category(plugin, staff, "shop", Rarity.COMMON, cpage).open(staff);
        click(staff, 47, ClickType.LEFT);
        assertEquals(1, cpage[0], "a second page of 5");
        assertEquals(Material.PAPER, staff.getOpenInventory().getTopInventory().getItem(4).getType());
        int before = plugin.shop().catalogue().size();
        ItemWizard.finish(plugin, staff, "shop").open(staff);
        click(staff, 31, ClickType.LEFT);
        settle();
        assertEquals(before + 50, plugin.shop().catalogue().size());
    }

    // ---------------------------------------------------------------- safety

    @Test
    void aDraftSurvivesClosingTheMenuAndARestart() {
        PlayerMock staff = staff();
        give(staff, Material.DIAMOND_SWORD, Material.ELYTRA, Material.BEACON);
        ItemWizard.add(plugin, staff, "shop", new int[1]).open(staff);
        clickOwn(staff, 0);
        clickOwn(staff, 1);
        clickOwn(staff, 2);
        click(staff, 53, ClickType.LEFT);
        settle();
        Draft d = draft(staff, "shop");
        Draft.Entry elytra = entry(d, Material.ELYTRA, plugin);
        plugin.items().choose(d, elytra, Rarity.MYTHIC);
        elytra.price = 7777;
        plugin.items().persist(d);
        staff.closeInventory();
        settle();
        // a restart: a fresh item manager reads what is in the database
        ItemManager fresh = new ItemManager(plugin);
        fresh.load();
        Draft back = fresh.draft(staff.getUniqueId(), "shop");
        assertNotNull(back);
        assertEquals(3, back.size());
        assertEquals(Draft.Step.REVIEW, back.step(), "it continues at the review");
        Draft.Entry e = back.entries().stream().filter(x -> x.entry == elytra.entry).findFirst().orElseThrow();
        assertEquals(Rarity.MYTHIC, e.effective());
        assertTrue(e.manual);
        assertEquals(7777, e.price);
        assertEquals(0, plugin.shop().catalogue().stream().filter(i -> plugin.shop().decode(i.data()).getType() == Material.ELYTRA).count(),
                "still nothing on sale");
        // the hub resumes it
        ItemWizard.resume(plugin, staff, "shop");
        assertTrue(name(staff, 4).contains("Your draft"), "the review opens again: " + name(staff, 4));
    }

    @Test
    void cancellingThrowsTheDraftAwayAndChangesNothing() {
        PlayerMock staff = staff();
        give(staff, Material.DIAMOND_SWORD, Material.ELYTRA);
        int before = plugin.shop().catalogue().size();
        ItemWizard.add(plugin, staff, "shop", new int[1]).open(staff);
        clickOwn(staff, 0);
        clickOwn(staff, 1);
        click(staff, 53, ClickType.LEFT);
        settle();
        click(staff, 47, ClickType.LEFT);
        assertTrue(name(staff, 11).contains("cancel"), name(staff, 11));
        click(staff, 11, ClickType.LEFT);
        settle();
        assertNull(draft(staff, "shop"));
        assertTrue(plugin.database().sync(DraftStore::all).isEmpty());
        assertEquals(before, plugin.shop().catalogue().size());
    }

    @Test
    void aDatabaseFailureSavesNothingAndKeepsTheDraft() {
        PlayerMock staff = staff();
        give(staff, Material.DIAMOND_SWORD, Material.ELYTRA, Material.BEACON, Material.EMERALD, Material.NETHER_STAR);
        ItemWizard.add(plugin, staff, "shop", new int[1]).open(staff);
        for (int i = 0; i < 5; i++) {
            clickOwn(staff, i);
        }
        click(staff, 53, ClickType.LEFT);
        settle();
        int before = plugin.shop().catalogue().size();
        int rows = plugin.database().sync(c -> {
            try (Statement st = c.createStatement(); var rs = st.executeQuery("SELECT COUNT(*) FROM shop_items")) {
                return rs.getInt(1);
            }
        });
        // the third insert fails, as a full disk would
        plugin.database().sync(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TRIGGER test_fail BEFORE INSERT ON shop_items WHEN (SELECT COUNT(*) FROM shop_items) >= " + (rows + 2)
                        + " BEGIN SELECT RAISE(ABORT, 'disk full (test)'); END");
            }
            return null;
        });
        AtomicReference<ItemManager.SaveResult> result = new AtomicReference<>();
        plugin.items().save(draft(staff, "shop")).thenAccept(result::set);
        settle();
        assertNotNull(result.get());
        assertTrue(result.get().error().contains("disk full"), result.get().toString());
        assertEquals(rows, (int) plugin.database().sync(c -> {
            try (Statement st = c.createStatement(); var rs = st.executeQuery("SELECT COUNT(*) FROM shop_items")) {
                return rs.getInt(1);
            }
        }), "no partial import: the two inserts before the failure were rolled back");
        assertEquals(before, plugin.shop().catalogue().size());
        assertEquals(5, draft(staff, "shop").size(), "the draft is kept");
        assertEquals(1, plugin.database().sync(DraftStore::all).size(), "also in the database");
        plugin.database().sync(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("DROP TRIGGER test_fail");
            }
            return null;
        });
        result.set(null);
        plugin.items().save(draft(staff, "shop")).thenAccept(result::set);
        settle();
        assertNull(result.get().error());
        assertEquals(before + 5, plugin.shop().catalogue().size(), "saved once the database works again");
    }

    @Test
    void withoutThePermissionNothingHappens() {
        PlayerMock guest = server.addPlayer("Guest");
        settle();
        guest.getInventory().setItem(0, new ItemStack(Material.DIAMOND));
        Menu add = ItemWizard.add(plugin, guest, "shop", new int[1]);
        add.open(guest);
        clickOwn(guest, 0);
        settle();
        Draft d = draft(guest, "shop");
        assertTrue(d == null || d.isEmpty(), "nothing was staged");
        assertTrue(Menu.current(guest) == null, "the menu was closed");
        assertEquals(Material.DIAMOND, guest.getInventory().getItem(0).getType());
    }

    @Test
    void savedRaritiesChangeOnlyAfterAPreviewAndAConfirmation() {
        PlayerMock staff = staff();
        Catalogue shop = plugin.items().catalogue("shop");
        // an Elytra saved as Common by hand earlier (as with the old one-item editor)
        plugin.shop().add(new ItemStack(Material.ELYTRA), 100);
        settle();
        ShopItem elytra = plugin.shop().catalogue().get(plugin.shop().catalogue().size() - 1);
        assertEquals(Rarity.COMMON, elytra.rarity());
        Draft d = plugin.items().reclassify(staff.getUniqueId(), "shop");
        plugin.items().analyse(d);
        settle();
        Draft.Entry e = d.entries().stream().filter(x -> x.refId == elytra.id()).findFirst().orElseThrow();
        assertEquals(Rarity.EPIC, e.suggested);
        assertEquals(Rarity.COMMON, e.effective(), "the preview keeps the saved rarity until staff choose");
        assertEquals(Rarity.COMMON, plugin.shop().item(elytra.id()).rarity(), "nothing is changed by a preview");
        plugin.items().acceptSuggestions(d);
        assertTrue(d.changedCount() >= 1);
        plugin.items().save(d);
        settle();
        assertEquals(Rarity.EPIC, plugin.shop().item(elytra.id()).rarity(), "changed after confirming");
        // the quick edit in Rarity Categories saves at once and is remembered
        Catalogue.Saved s = shop.saved().stream().filter(x -> x.id() == elytra.id()).findFirst().orElseThrow();
        plugin.items().setSavedRarity("shop", s, Rarity.LEGENDARY);
        settle();
        assertEquals(Rarity.LEGENDARY, plugin.shop().item(elytra.id()).rarity());
        assertTrue(plugin.items().remembered() >= 1);
    }

    @Test
    void theDashboardHasSevenCategoriesAndKeepsEachPermission() {
        PlayerMock staff = staff();
        AdminMenus.main(plugin, staff).open(staff);
        List<String> names = new ArrayList<>();
        for (int slot = 19; slot <= 25; slot++) {
            names.add(name(staff, slot));
        }
        assertEquals(List.of("Market Control", "Black Market Items", "Market Rarities & Spawns", "Secret Exchange", "Dirty Money", "Rewards",
                "Advanced Settings"), names);
        click(staff, 20, ClickType.LEFT);
        assertTrue(name(staff, 20).contains("Add Items"), "Black Market Items opens its hub: " + name(staff, 20));
        click(staff, 20, ClickType.LEFT);
        assertTrue(name(staff, 36).contains("How to add"), "and Add Items the staging area");

        // a shop-only staff member: only that category opens
        PlayerMock shopOnly = server.addPlayer("ShopStaff");
        shopOnly.addAttachment(plugin, "blackmarket.admin", true);
        shopOnly.addAttachment(plugin, "blackmarket.admin.shop", true);
        settle();
        AdminMenus.main(plugin, shopOnly).open(shopOnly);
        assertEquals(Material.BARRIER, shopOnly.getOpenInventory().getTopInventory().getItem(22).getType(), "no Secret Exchange without its permission");
        assertEquals(Material.BARRIER, shopOnly.getOpenInventory().getTopInventory().getItem(25).getType());
        click(shopOnly, 22, ClickType.LEFT);
        assertTrue(name(shopOnly, 22).startsWith("Secret Exchange"), "a refused category stays on the dashboard");
        click(shopOnly, 20, ClickType.LEFT);
        assertTrue(name(shopOnly, 20).contains("Add Items"));
        // the auction hub refuses a click without blackmarket.admin.auction
        ItemWizard.hub(plugin, shopOnly, "auction").open(shopOnly);
        click(shopOnly, 20, ClickType.LEFT);
        assertNull(Menu.current(shopOnly), "closed: no permission for the auction catalogue");
    }
}
