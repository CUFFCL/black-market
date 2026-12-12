package com.cuffcl.blackmarket.reward;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.TestDb;
import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.market.EventStore;
import com.cuffcl.blackmarket.reward.FinderStore.Claim;
import com.cuffcl.blackmarket.reward.FinderStore.Status;
import com.cuffcl.blackmarket.shop.PurchaseStore;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** First Finder Rewards: one per market, paid once, limits, items delivered once, restarts. */
class FinderStoreTest {
    private static final long MAX = 1_000_000_000L;

    private static void market(TestDb t, String id) {
        t.db.sync(c -> {
            EventStore.insert(c, TestDb.event(id, List.of()));
            return null;
        });
    }

    private static Claim claim(TestDb t, String market, UUID who, long money, List<byte[]> items, int daily, long cooldown, long now) {
        return t.db.sync(c -> FinderStore.claim(c, market, who, "normal", new FinderStore.Reward(money, items, 0), daily, 0, cooldown, now, MAX));
    }

    @Test
    void theFirstFinderIsPaidOnceAndNobodyElse() {
        try (TestDb t = new TestDb()) {
            market(t, "m1");
            UUID alice = UUID.randomUUID();
            UUID bob = UUID.randomUUID();
            Claim first = claim(t, "m1", alice, 25, List.of(new byte[] {1}), 0, 0, 1000);
            assertEquals(Status.PAID, first.status());
            assertEquals(25, first.money());
            assertEquals(1, first.items());
            assertEquals(Status.NOT_FIRST, claim(t, "m1", bob, 25, List.of(), 0, 0, 1100).status());
            assertEquals(Status.ALREADY_CLAIMED, claim(t, "m1", alice, 25, List.of(new byte[] {1}), 0, 0, 1200).status(),
                    "the same player cannot claim the same market twice");
            t.reopen();
            assertEquals(Status.ALREADY_CLAIMED, claim(t, "m1", alice, 25, List.of(), 0, 0, 1300).status(), "not after a restart either");
            assertEquals(25, (long) t.db.sync(c -> EconomyStore.balance(c, alice)));
            assertEquals(0, (long) t.db.sync(c -> EconomyStore.balance(c, bob)));
            assertEquals(1, t.db.sync(c -> PurchaseStore.pending(c, alice)).size(), "one item queued, delivered exactly once later");
            assertEquals(alice, t.db.sync(c -> FinderStore.claimedBy(c, "m1")));
        }
    }

    @Test
    void manyDiscoveriesAtTheSameMomentPayExactlyOnce() throws Exception {
        try (TestDb t = new TestDb()) {
            market(t, "rush");
            List<UUID> players = new ArrayList<>();
            List<CompletableFuture<Claim>> all = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                UUID p = UUID.randomUUID();
                players.add(p);
                for (int k = 0; k < 3; k++) {
                    all.add(t.db.submit(c -> FinderStore.claim(c, "rush", p, "normal", new FinderStore.Reward(25, List.of(), 0), 0, 0, 0, 1000,
                            MAX)));
                }
            }
            CompletableFuture.allOf(all.toArray(new CompletableFuture[0])).get();
            long paid = all.stream().filter(f -> f.join().status() == Status.PAID).count();
            assertEquals(1, paid, "60 simultaneous discoveries, one reward");
            long total = 0;
            for (UUID p : players) {
                total += t.db.sync(c -> EconomyStore.balance(c, p));
            }
            assertEquals(25, total);
        }
    }

    @Test
    void theDailyLimitAndTheCooldownStopFarming() {
        try (TestDb t = new TestDb()) {
            UUID alice = UUID.randomUUID();
            for (int i = 1; i <= 4; i++) {
                market(t, "d" + i);
            }
            assertEquals(Status.PAID, claim(t, "d1", alice, 25, List.of(), 2, 0, 1000).status());
            assertEquals(Status.PAID, claim(t, "d2", alice, 25, List.of(), 2, 0, 2000).status());
            Claim third = claim(t, "d3", alice, 25, List.of(), 2, 0, 3000);
            assertEquals(Status.DAILY_LIMIT, third.status());
            assertEquals(0, third.money());
            assertEquals(50, (long) t.db.sync(c -> EconomyStore.balance(c, alice)));
            assertEquals(Status.NOT_FIRST, claim(t, "d3", UUID.randomUUID(), 25, List.of(), 2, 0, 3100).status(),
                    "the limited finder still was first: nobody else takes that market's reward");
            UUID bob = UUID.randomUUID();
            market(t, "c1");
            market(t, "c2");
            assertEquals(Status.PAID, claim(t, "c1", bob, 25, List.of(), 0, 3_600_000, 10_000).status());
            assertEquals(Status.COOLDOWN, claim(t, "c2", bob, 25, List.of(), 0, 3_600_000, 20_000).status());
            market(t, "c3");
            assertEquals(Status.PAID, claim(t, "c3", bob, 25, List.of(), 0, 3_600_000, 3_700_000).status(), "after the cooldown it pays again");
        }
    }

    @Test
    void rewardItemsAreStoredAndRemoved() {
        try (TestDb t = new TestDb()) {
            FinderStore.Item a = t.db.sync(c -> FinderStore.addItem(c, "first-finder", "*", new byte[] {5, 6}, 1));
            t.db.sync(c -> FinderStore.addItem(c, "first-finder", "mythic", new byte[] {7}, 1));
            assertEquals(2, t.db.sync(c -> FinderStore.items(c, "first-finder")).size());
            assertTrue(t.db.<Boolean>sync(c -> FinderStore.removeItem(c, a.id())));
            List<FinderStore.Item> left = t.db.sync(c -> FinderStore.items(c, "first-finder"));
            assertEquals(1, left.size());
            assertEquals("mythic", left.get(0).tier());
        }
    }
}
