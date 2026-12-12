package com.cuffcl.blackmarket.shop;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.TestDb;
import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.market.EventStore;
import com.cuffcl.blackmarket.shop.PurchaseStore.Outcome;
import com.cuffcl.blackmarket.shop.PurchaseStore.Pending;
import com.cuffcl.blackmarket.shop.PurchaseStore.Status;
import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PurchaseTest {
    private static final long MAX = 1_000_000_000L;
    private TestDb test;

    @BeforeEach
    void setUp() {
        test = new TestDb();
    }

    @AfterEach
    void tearDown() {
        test.close();
    }

    private void fund(UUID player, long amount) {
        test.db.sync(c -> EconomyStore.deposit(c, player, amount, TxType.ADMIN_GIVE, "admin", null, "t", 1, MAX));
    }

    private long balance(UUID player) {
        return test.db.sync(c -> EconomyStore.balance(c, player));
    }

    private Outcome buy(String purchaseId, String event, ShopItem item, UUID player) {
        return test.db.sync(c -> PurchaseStore.commit(c, purchaseId, event, item.id(), player, item.price(), 5));
    }

    @Test
    void aPurchaseChargesTakesStockAndRecordsTogether() {
        ShopItem item = test.insert(TestDb.item(120, 3, -1));
        test.openEvent("e1", item);
        UUID player = UUID.randomUUID();
        fund(player, 500);
        Outcome outcome = buy("p1", "e1", item, player);
        assertTrue(outcome.ok());
        assertEquals(380, outcome.money().balance());
        assertEquals(2, outcome.remaining());
        assertEquals(1, outcome.bought());
        assertEquals(380, balance(player));
        assertEquals(2, test.db.sync(c -> ShopStore.stock(c, "e1")).get(item.id()));
        List<Pending> pending = test.db.sync(c -> PurchaseStore.pending(c, player));
        assertEquals(1, pending.size());
        assertArrayEquals(item.data(), pending.get(0).item(), "the purchase keeps its own copy of the item");
        assertEquals("PURCHASE", test.db.sync(c -> EconomyStore.history(c, player, 1)).get(0).type());
    }

    @Test
    void stockCanNeverBeOversold() {
        ShopItem item = test.insert(TestDb.item(10, 2, -1));
        test.openEvent("e1", item);
        UUID player = UUID.randomUUID();
        fund(player, 1000);
        assertTrue(buy("a", "e1", item, player).ok());
        assertTrue(buy("b", "e1", item, player).ok());
        Outcome third = buy("c", "e1", item, player);
        assertEquals(Status.SOLD_OUT, third.status());
        assertEquals(980, balance(player), "a refused purchase charges nothing");
        assertEquals(0, test.db.sync(c -> ShopStore.stock(c, "e1")).get(item.id()));
    }

    @Test
    void perPlayerLimitIsEnforcedPerEvent() {
        ShopItem item = test.insert(TestDb.item(10, -1, 2));
        test.openEvent("e1", item);
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        fund(alice, 1000);
        fund(bob, 1000);
        assertTrue(buy("a1", "e1", item, alice).ok());
        assertTrue(buy("a2", "e1", item, alice).ok());
        assertEquals(Status.LIMIT, buy("a3", "e1", item, alice).status());
        assertTrue(buy("b1", "e1", item, bob).ok(), "the limit is per player");
        assertEquals(980, balance(alice));
        // unlimited stock stays unlimited
        assertEquals(-1, test.db.sync(c -> ShopStore.stock(c, "e1")).get(item.id()));
        // a new event starts a new count
        test.db.sync(c -> {
            EventStore.end(c, "e1", "EXPIRED", 9);
            return null;
        });
        test.openEvent("e2", item);
        assertTrue(buy("a4", "e2", item, alice).ok());
    }

    @Test
    void notEnoughMoneyBuysNothing() {
        ShopItem item = test.insert(TestDb.item(500, 5, -1));
        test.openEvent("e1", item);
        UUID player = UUID.randomUUID();
        fund(player, 499);
        Outcome outcome = buy("p", "e1", item, player);
        assertEquals(Status.INSUFFICIENT, outcome.status());
        assertEquals(499, balance(player));
        assertEquals(5, test.db.sync(c -> ShopStore.stock(c, "e1")).get(item.id()), "stock untouched");
        assertTrue(test.db.sync(c -> PurchaseStore.pending(c, player)).isEmpty());
        assertEquals(Status.INSUFFICIENT, buy("q", "e1", item, UUID.randomUUID()).status(), "a player without an account");
    }

    @Test
    void theSamePurchaseIdIsNeverChargedTwice() {
        ShopItem item = test.insert(TestDb.item(50, 10, -1));
        test.openEvent("e1", item);
        UUID player = UUID.randomUUID();
        fund(player, 500);
        assertTrue(buy("same", "e1", item, player).ok());
        for (int i = 0; i < 5; i++) {
            assertEquals(Status.DUPLICATE, buy("same", "e1", item, player).status());
        }
        assertEquals(450, balance(player));
        assertEquals(9, test.db.sync(c -> ShopStore.stock(c, "e1")).get(item.id()));
    }

    @Test
    void aChangedPriceOrDisabledItemRefusesThePurchase() {
        ShopItem item = test.insert(TestDb.item(50, 10, -1));
        test.openEvent("e1", item);
        UUID player = UUID.randomUUID();
        fund(player, 5000);
        // staff raise the price while the player still sees 50
        test.db.sync(c -> {
            ShopStore.update(c, item.withPrice(900), 2);
            return null;
        });
        assertEquals(Status.CHANGED, buy("p1", "e1", item, player).status());
        test.db.sync(c -> {
            ShopStore.update(c, item.withEnabled(false), 3);
            return null;
        });
        assertEquals(Status.CHANGED, buy("p2", "e1", item, player).status());
        test.db.sync(c -> {
            ShopStore.delete(c, item.id());
            return null;
        });
        assertEquals(Status.CHANGED, buy("p3", "e1", item, player).status());
        assertEquals(5000, balance(player));
    }

    @Test
    void nothingCanBeBoughtOnceTheMarketIsClosing() {
        ShopItem item = test.insert(TestDb.item(50, 10, -1));
        test.openEvent("e1", item);
        UUID player = UUID.randomUUID();
        fund(player, 500);
        test.db.sync(c -> {
            EventStore.state(c, "e1", EventStore.CLOSING);
            return null;
        });
        assertEquals(Status.CLOSED, buy("p1", "e1", item, player).status());
        assertEquals(Status.CLOSED, buy("p2", "no-such-event", item, player).status());
        ShopItem notOnSale = test.insert(TestDb.item(5, 1, -1));
        test.openEvent("e2");
        assertEquals(Status.CLOSED, buy("p3", "e2", notOnSale, player).status(), "an item outside the rotation cannot be bought");
        assertEquals(500, balance(player));
    }

    @Test
    void manySimultaneousBuyersShareLimitedStockExactly() throws Exception {
        int stock = 25;
        int buyers = 120;
        ShopItem item = test.insert(TestDb.item(40, stock, 1));
        test.openEvent("e1", item);
        List<UUID> players = new ArrayList<>();
        for (int i = 0; i < buyers; i++) {
            UUID id = UUID.randomUUID();
            players.add(id);
            fund(id, 100);
        }
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<CompletableFuture<Outcome>> results = new ArrayList<>();
        for (UUID player : players) {
            // every buyer clicks three times at once
            for (int click = 0; click < 3; click++) {
                String purchaseId = UUID.randomUUID().toString();
                CompletableFuture<Outcome> future = new CompletableFuture<>();
                results.add(future);
                pool.submit(() -> {
                    try {
                        start.await();
                        test.db.submit(c -> PurchaseStore.commit(c, purchaseId, "e1", item.id(), player, 40, 5)).whenComplete((o, e) -> {
                            if (e != null) {
                                future.completeExceptionally(e);
                            } else {
                                future.complete(o);
                            }
                        });
                    } catch (InterruptedException e) {
                        future.completeExceptionally(e);
                    }
                });
            }
        }
        start.countDown();
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        Map<Status, Integer> counts = new HashMap<>();
        for (CompletableFuture<Outcome> future : results) {
            counts.merge(future.get(30, TimeUnit.SECONDS).status(), 1, Integer::sum);
        }
        assertEquals(stock, counts.get(Status.OK), "exactly the stock is sold: " + counts);
        assertEquals(0, test.db.sync(c -> ShopStore.stock(c, "e1")).get(item.id()));
        long charged = 0;
        int owners = 0;
        for (UUID player : players) {
            long paid = 100 - balance(player);
            assertTrue(paid == 0 || paid == 40, "a player paid " + paid);
            charged += paid;
            int owned = test.db.sync(c -> PurchaseStore.pending(c, player)).size();
            assertEquals(paid == 40 ? 1 : 0, owned, "paid and received must match");
            owners += owned;
        }
        assertEquals(stock * 40L, charged, "money taken equals units sold");
        assertEquals(stock, owners);
        long[] sales = test.db.sync(c -> PurchaseStore.sales(c, "e1"));
        assertEquals(stock, sales[0]);
        assertEquals(stock * 40L, sales[1]);
    }

    @Test
    void paidButUndeliveredPurchasesSurviveARestartAndAreDeliveredOnce() {
        ShopItem item = test.insert(TestDb.item(60, 4, -1));
        test.openEvent("e1", item);
        UUID player = UUID.randomUUID();
        fund(player, 200);
        assertTrue(buy("p1", "e1", item, player).ok());
        assertTrue(buy("p2", "e1", item, player).ok());
        test.reopen();
        assertEquals(80, balance(player), "the charge is durable");
        List<Pending> pending = test.db.sync(c -> PurchaseStore.pending(c, player));
        assertEquals(List.of("p1", "p2"), pending.stream().map(Pending::id).toList());
        assertEquals(2, test.db.sync(PurchaseStore::pendingCount));
        assertTrue(test.db.<Boolean>sync(c -> PurchaseStore.delivered(c, "p1", 9)));
        assertFalse(test.db.<Boolean>sync(c -> PurchaseStore.delivered(c, "p1", 9)), "a purchase is marked delivered only once");
        assertEquals(List.of("p2"), test.db.sync(c -> PurchaseStore.pending(c, player)).stream().map(Pending::id).toList());
        // the stock and the per-player count were restored from the database too
        assertEquals(2, test.db.sync(c -> ShopStore.stock(c, "e1")).get(item.id()));
        assertEquals(2, test.db.sync(c -> ShopStore.bought(c, "e1")).get(player).get(item.id()));
        // repeating the stock setup after a restart must not refill it
        test.db.sync(c -> {
            ShopStore.initStock(c, "e1", List.of(item));
            return null;
        });
        assertEquals(2, test.db.sync(c -> ShopStore.stock(c, "e1")).get(item.id()));
    }

    @Test
    void catalogueKeepsEveryFieldAndTheExactItemBytes() {
        byte[] data = new byte[4096];
        new Random(3).nextBytes(data);
        ShopItem saved = test.insert(new ShopItem(0, data, 7777, 12, 3, Rarity.MYTHIC, "Weapons", false, true, 55,
                Set.of("weekend", "default"), 9));
        test.reopen();
        ShopItem loaded = test.db.sync(ShopStore::all).get(0);
        assertEquals(saved.id(), loaded.id());
        assertArrayEquals(data, loaded.data(), "item bytes must come back unchanged");
        assertEquals(7777, loaded.price());
        assertEquals(12, loaded.stock());
        assertEquals(3, loaded.playerLimit());
        assertEquals(Rarity.MYTHIC, loaded.rarity());
        assertEquals("weapons", loaded.category());
        assertFalse(loaded.enabled());
        assertTrue(loaded.featured());
        assertEquals(55, loaded.weight());
        assertEquals(Set.of("weekend", "default"), loaded.rotations());
        ShopItem edited = loaded.withPrice(1).withStock(-5).withPlayerLimit(0).withRarity(Rarity.COMMON).withEnabled(true);
        test.db.sync(c -> {
            ShopStore.update(c, edited, 3);
            return null;
        });
        ShopItem again = test.db.sync(ShopStore::all).get(0);
        assertEquals(1, again.price());
        assertEquals(-1, again.stock(), "negative stock means unlimited");
        assertEquals(-1, again.playerLimit(), "zero limit means no limit");
        assertArrayEquals(data, again.data());
    }

    @Test
    void pricesAndStockAreClampedToSaneValues() {
        ShopItem item = TestDb.item(-50, Integer.MAX_VALUE, Integer.MAX_VALUE).withPrice(Long.MAX_VALUE);
        assertEquals(ShopItem.MAX_PRICE, item.price());
        assertEquals(ShopItem.MAX_STOCK, item.stock());
        assertEquals(ShopItem.MAX_STOCK, item.playerLimit());
        assertEquals(0, TestDb.item(-50, 1, 1).price());
        assertEquals(1, TestDb.item(1, 1, 1).withWeight(-9).weight());
    }

    @Test
    void rotationSelectionRespectsSlotsFeaturedItemsAndRotationNames() {
        List<ShopItem> catalogue = new ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            ShopItem item = new ShopItem(i, new byte[] {(byte) i}, 10, 1, -1, Rarity.values()[i % 6], "general", i != 30, i <= 5, 10,
                    i > 20 ? Set.of("weekend") : Set.of(), i);
            catalogue.add(item);
        }
        Random random = new Random(12);
        for (int run = 0; run < 300; run++) {
            List<ShopItem> picked = RotationSelector.select(catalogue, "default", 14, 3, random);
            assertEquals(14, picked.size());
            assertEquals(14, picked.stream().map(ShopItem::id).distinct().count(), "no item twice");
            assertTrue(picked.stream().filter(ShopItem::featured).count() >= 3, "the featured places are always filled");
            assertTrue(picked.stream().allMatch(ShopItem::enabled));
            assertTrue(picked.stream().noneMatch(i -> i.id() > 20), "weekend-only items are not in the default rotation");
            assertTrue(picked.get(0).featured() && picked.get(1).featured() && picked.get(2).featured(), "featured items come first");
        }
        List<ShopItem> weekend = RotationSelector.select(catalogue, "WEEKEND", 100, 0, random);
        assertEquals(29, weekend.size(), "all enabled items; rotation names ignore case");
        assertTrue(RotationSelector.select(List.of(), "default", 14, 3, random).isEmpty());
    }

    @Test
    void rarerItemsAreChosenLessOften() {
        List<ShopItem> catalogue = new ArrayList<>();
        catalogue.add(new ShopItem(1, new byte[] {1}, 1, 1, -1, Rarity.COMMON, "g", true, false, 10, Set.of(), 1));
        catalogue.add(new ShopItem(2, new byte[] {2}, 1, 1, -1, Rarity.MYTHIC, "g", true, false, 10, Set.of(), 2));
        Random random = new Random(99);
        int common = 0;
        for (int i = 0; i < 5000; i++) {
            if (RotationSelector.select(catalogue, "default", 1, 0, random).get(0).id() == 1) {
                common++;
            }
        }
        // weights 100 : 3
        assertTrue(common > 4700 && common < 4950, "common chosen " + common + " of 5000");
    }
}
