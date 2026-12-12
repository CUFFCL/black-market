package com.cuffcl.blackmarket.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.TestDb;
import com.cuffcl.blackmarket.auction.AuctionStore.BidResult;
import com.cuffcl.blackmarket.auction.AuctionStore.BidStatus;
import com.cuffcl.blackmarket.auction.AuctionStore.Lot;
import com.cuffcl.blackmarket.auction.AuctionStore.SettleStatus;
import com.cuffcl.blackmarket.economy.EconomyStore;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.shop.PurchaseStore;
import com.cuffcl.blackmarket.shop.ShopItem;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/** The auction's money rules: escrow, refunds, anti-sniping, settling once, cancelling, restarts. */
class AuctionStoreTest {
    private static final AuctionStore.Snipe NO_SNIPE = new AuctionStore.Snipe(false, 0, 0, 0);
    private static final long MAX = 1_000_000_000L;

    private static UUID player(TestDb t, long balance) {
        UUID id = UUID.randomUUID();
        if (balance > 0) {
            t.db.sync(c -> EconomyStore.deposit(c, id, balance, TxType.ADMIN_GIVE, "test", null, "t", 1, MAX));
        }
        return id;
    }

    private static long balance(TestDb t, UUID id) {
        return t.db.sync(c -> EconomyStore.balance(c, id));
    }

    /** One lot of an item worth 100 with raises of 10, open until {@code endsAt}. */
    private static Lot openLot(TestDb t, long endsAt) {
        return t.db.sync(c -> {
            AuctionStore.Item item = AuctionStore.addItem(c, new byte[] {9, 9, 9}, ShopItem.Rarity.LEGENDARY, 100, 10, 1);
            Lot lot = AuctionStore.createLots(c, "s" + UUID.randomUUID().toString().substring(0, 6), List.of(item), 1).get(0);
            AuctionStore.open(c, lot.id(), 1000, endsAt);
            return AuctionStore.lot(c, lot.id());
        });
    }

    private static BidResult bid(TestDb t, Lot lot, UUID who, long amount, long now) {
        long seen = t.db.sync(c -> AuctionStore.lot(c, lot.id())).highBid();
        return t.db.sync(c -> AuctionStore.bid(c, lot.id(), who, "p", amount, seen, now, NO_SNIPE));
    }

    @Test
    void aBidHoldsTheMoneyAndBeingOutbidGivesItAllBack() {
        try (TestDb t = new TestDb()) {
            UUID alice = player(t, 1000);
            UUID bob = player(t, 1000);
            Lot lot = openLot(t, 60_000);
            BidResult first = bid(t, lot, alice, 100, 2000);
            assertEquals(BidStatus.OK, first.status());
            assertEquals(900, balance(t, alice), "the bid is held: it left the balance");
            BidResult second = bid(t, lot, bob, 150, 3000);
            assertEquals(BidStatus.OK, second.status());
            assertEquals(alice, second.refunded());
            assertEquals(100, second.refundAmount());
            assertEquals(1000, balance(t, alice), "outbid: every coin came back");
            assertEquals(850, balance(t, bob));
            long[] escrow = t.db.sync(AuctionStore::escrow);
            assertEquals(1, escrow[0], "only the highest bid holds money");
            assertEquals(150, escrow[1]);
        }
    }

    @Test
    void badBidsChangeNothing() {
        try (TestDb t = new TestDb()) {
            UUID alice = player(t, 1000);
            UUID poor = player(t, 50);
            Lot lot = openLot(t, 60_000);
            assertEquals(BidStatus.TOO_LOW, bid(t, lot, alice, 99, 2000).status(), "below the starting price");
            assertEquals(BidStatus.INSUFFICIENT, bid(t, lot, poor, 100, 2000).status(), "more than the balance");
            assertEquals(50, balance(t, poor), "never a negative or reduced balance");
            assertEquals(BidStatus.OK, bid(t, lot, alice, 100, 2000).status());
            assertEquals(BidStatus.ALREADY_HIGHEST, bid(t, lot, alice, 200, 2100).status(), "no bidding against yourself");
            assertEquals(BidStatus.TOO_LOW, bid(t, lot, player(t, 1000), 105, 2200).status(), "the minimum raise is 10");
            // a bid against an outdated highest bid is refused, not charged
            UUID carol = player(t, 1000);
            BidResult stale = t.db.sync(c -> AuctionStore.bid(c, lot.id(), carol, "c", 500, 0, 2300, NO_SNIPE));
            assertEquals(BidStatus.CHANGED, stale.status());
            assertEquals(1000, balance(t, carol));
            // after the end nothing is accepted
            assertEquals(BidStatus.CLOSED, bid(t, lot, carol, 500, 60_000).status());
            assertEquals(1000, balance(t, carol));
        }
    }

    @Test
    void settlingHappensExactlyOnceAndQueuesTheItemOnce() {
        try (TestDb t = new TestDb()) {
            UUID alice = player(t, 1000);
            Lot lot = openLot(t, 60_000);
            bid(t, lot, alice, 120, 2000);
            assertEquals(SettleStatus.NOT_YET, t.db.sync(c -> AuctionStore.settle(c, lot.id(), 59_000, false)).status());
            AuctionStore.Settlement s = t.db.sync(c -> AuctionStore.settle(c, lot.id(), 60_000, false));
            assertEquals(SettleStatus.SOLD, s.status());
            assertEquals(alice, s.winner());
            assertEquals(120, s.amount());
            for (int i = 0; i < 5; i++) {
                assertEquals(SettleStatus.ALREADY_SETTLED, t.db.sync(c -> AuctionStore.settle(c, lot.id(), 70_000, true)).status());
            }
            assertEquals(880, balance(t, alice), "paid once: the held bid became the payment, nothing more");
            List<PurchaseStore.Pending> pending = t.db.sync(c -> PurchaseStore.pending(c, alice));
            assertEquals(1, pending.size(), "the item is queued for delivery exactly once");
            assertEquals(PurchaseStore.AUCTION_ITEM, pending.get(0).itemId());
            assertEquals(0, t.db.sync(AuctionStore::escrow)[1], "nothing left in escrow");
            assertTrue(t.db.<Boolean>sync(c -> PurchaseStore.delivered(c, pending.get(0).id(), 80_000)));
            assertTrue(t.db.sync(c -> PurchaseStore.pending(c, alice)).isEmpty());
            assertEquals(1, t.db.sync(AuctionStore::items).get(0).soldCount());
            assertTrue(!t.db.sync(AuctionStore::items).get(0).enabled(), "a sold one-off item is not auctioned again");
            assertEquals(BidStatus.CLOSED, bid(t, lot, player(t, 1000), 500, 61_000).status(), "no bids after the close");
        }
    }

    @Test
    void anUnsoldLotKeepsItsItem() {
        try (TestDb t = new TestDb()) {
            Lot lot = openLot(t, 60_000);
            assertEquals(SettleStatus.UNSOLD, t.db.sync(c -> AuctionStore.settle(c, lot.id(), 60_000, false)).status());
            assertTrue(t.db.sync(AuctionStore::items).get(0).enabled(), "nobody bid: the item can be auctioned again");
        }
    }

    @Test
    void cancellingRefundsTheHeldBidOnce() {
        try (TestDb t = new TestDb()) {
            UUID alice = player(t, 1000);
            UUID bob = player(t, 1000);
            Lot lot = openLot(t, 60_000);
            bid(t, lot, alice, 100, 2000);
            bid(t, lot, bob, 300, 3000);
            AuctionStore.Refund r = t.db.sync(c -> AuctionStore.cancel(c, lot.id(), 4000));
            assertNotNull(r);
            assertEquals(bob, r.uuid());
            assertEquals(300, r.amount());
            assertNull(t.db.sync(c -> AuctionStore.cancel(c, lot.id(), 5000)), "a second cancel refunds nothing");
            assertEquals(1000, balance(t, alice));
            assertEquals(1000, balance(t, bob));
            assertEquals(0, t.db.sync(AuctionStore::escrow)[1]);
            assertEquals(SettleStatus.ALREADY_SETTLED, t.db.sync(c -> AuctionStore.settle(c, lot.id(), 70_000, true)).status(),
                    "a cancelled lot can never be won afterwards");
            assertTrue(t.db.sync(c -> PurchaseStore.pending(c, bob)).isEmpty());
        }
    }

    @Test
    void lateBidsExtendTheLotUpToTheCap() {
        try (TestDb t = new TestDb()) {
            AuctionStore.Snipe snipe = new AuctionStore.Snipe(true, 10_000, 10_000, 2);
            Lot lot = openLot(t, 60_000);
            UUID[] ps = {player(t, 10_000), player(t, 10_000)};
            long amount = 100;
            long now = 55_000;
            int extensions = 0;
            for (int i = 0; i < 5; i++) {
                Lot cur = t.db.sync(c -> AuctionStore.lot(c, lot.id()));
                if (now >= cur.endsAt()) {
                    break;
                }
                long a = amount;
                long n = now;
                UUID who = ps[i % 2];
                BidResult r = t.db.sync(c -> AuctionStore.bid(c, lot.id(), who, "p", a, cur.highBid(), n, snipe));
                assertEquals(BidStatus.OK, r.status());
                if (r.extended()) {
                    extensions++;
                    assertEquals(n + 10_000, r.endsAt());
                }
                amount += 10;
                now = r.endsAt() - 1000;
            }
            assertEquals(2, extensions, "extensions stop at max-extensions, so an auction cannot run forever");
            assertEquals(2, t.db.sync(c -> AuctionStore.lot(c, lot.id())).extensions());
        }
    }

    @Test
    void moneyIsNeverCreatedOrLostInALongDeterministicBiddingWar() {
        try (TestDb t = new TestDb()) {
            Random random = new Random(20261118L);
            List<UUID> players = new ArrayList<>();
            long total = 0;
            for (int i = 0; i < 6; i++) {
                long b = 2_000 + random.nextInt(50_000);
                players.add(player(t, b));
                total += b;
            }
            for (int round = 0; round < 40; round++) {
                Lot lot = openLot(t, 1_000_000);
                for (int k = 0; k < 60; k++) {
                    UUID who = players.get(random.nextInt(players.size()));
                    Lot cur = t.db.sync(c -> AuctionStore.lot(c, lot.id()));
                    long amount = cur.minimumBid() + random.nextInt(3) * cur.increment() - (random.nextInt(10) == 0 ? 5 : 0);
                    long seen = random.nextInt(15) == 0 ? cur.highBid() + 1 : cur.highBid();
                    t.db.sync(c -> AuctionStore.bid(c, lot.id(), who, "p", amount, seen, 2000, NO_SNIPE));
                    long sum = 0;
                    for (UUID p : players) {
                        sum += balance(t, p);
                    }
                    long held = t.db.sync(AuctionStore::escrow)[1];
                    assertEquals(total, sum + held, "balances + escrow are constant after every bid");
                    assertTrue(t.db.sync(AuctionStore::escrow)[0] <= 1, "at most one held bid per lot");
                }
                if (random.nextBoolean()) {
                    AuctionStore.Settlement s = t.db.sync(c -> AuctionStore.settle(c, lot.id(), 2_000_000, true));
                    total -= s.amount();
                } else {
                    t.db.sync(c -> AuctionStore.cancel(c, lot.id(), 2_000_000));
                }
                long sum = 0;
                for (UUID p : players) {
                    sum += balance(t, p);
                    long b = balance(t, p);
                    assertTrue(b >= 0, "never negative");
                }
                assertEquals(0, t.db.sync(AuctionStore::escrow)[1], "nothing is left in escrow after a lot ends");
                assertEquals(total, sum, "only winning bids leave the players' money");
            }
        }
    }

    @Test
    void concurrentBidsFromManyThreadsKeepTheRules() throws Exception {
        try (TestDb t = new TestDb()) {
            List<UUID> players = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                players.add(player(t, 100_000));
            }
            Lot lot = openLot(t, 1_000_000);
            // every player fires 25 bids at once, all against the price they saw at the start (click spam)
            List<CompletableFuture<BidResult>> all = new ArrayList<>();
            for (UUID p : players) {
                for (int k = 0; k < 25; k++) {
                    long amount = 100 + k * 10;
                    all.add(t.db.submit(c -> {
                        Lot cur = AuctionStore.lot(c, lot.id());
                        return AuctionStore.bid(c, lot.id(), p, "p", Math.max(amount, cur.minimumBid()), cur.highBid(), 2000, NO_SNIPE);
                    }));
                }
            }
            CompletableFuture.allOf(all.toArray(new CompletableFuture[0])).get();
            long sum = 0;
            for (UUID p : players) {
                sum += balance(t, p);
            }
            long[] escrow = t.db.sync(AuctionStore::escrow);
            assertEquals(1, escrow[0]);
            assertEquals(800_000, sum + escrow[1], "no money appeared or disappeared");
            Lot fin = t.db.sync(c -> AuctionStore.lot(c, lot.id()));
            assertEquals(fin.highBid(), escrow[1], "the held money is exactly the highest bid");
            int held = t.db.sync(c -> {
                try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM auction_bids WHERE status = 'HELD'");
                     ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    return rs.getInt(1);
                }
            });
            assertEquals(1, held);
        }
    }

    @Test
    void theDatabaseItselfForbidsTwoHeldBids() {
        try (TestDb t = new TestDb()) {
            Lot lot = openLot(t, 60_000);
            bid(t, lot, player(t, 1000), 100, 2000);
            assertThrows(RuntimeException.class, () -> t.db.sync(c -> {
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO auction_bids (auction_id, uuid, amount, status, created_at)"
                        + " VALUES (?, ?, 500, 'HELD', 1)")) {
                    ps.setString(1, lot.id());
                    ps.setString(2, UUID.randomUUID().toString());
                    return ps.executeUpdate();
                }
            }), "a second HELD bid on the same lot is rejected by the unique index");
        }
    }

    @Test
    void afterARestartBidsAndLotsAreStillThere() {
        try (TestDb t = new TestDb()) {
            UUID alice = player(t, 1000);
            Lot lot = openLot(t, 60_000);
            bid(t, lot, alice, 140, 2000);
            t.reopen();
            List<Lot> open = t.db.sync(AuctionStore::unfinished);
            assertEquals(1, open.size());
            assertEquals(140, open.get(0).highBid());
            assertEquals(alice, open.get(0).highBidder());
            // the restart policy: interrupted bidding is cancelled and refunded in full
            t.db.sync(c -> AuctionStore.cancel(c, lot.id(), 70_000));
            assertEquals(1000, balance(t, alice));
            assertTrue(t.db.sync(AuctionStore::unfinished).isEmpty());
        }
    }

    @Test
    void returnPositionsAndPreferencesSurviveARestart() {
        try (TestDb t = new TestDb()) {
            UUID id = UUID.randomUUID();
            t.db.sync(c -> {
                AuctionStore.saveParticipant(c, new AuctionStore.Participant(id, "s1", "world", 10.5, 64, -20.5, 90, 10, "SURVIVAL", null,
                        false), 1);
                AuctionStore.camera(c, id, "ADVENTURE");
                AuctionStore.prefs(c, id, true, false);
                return null;
            });
            t.reopen();
            AuctionStore.Participant p = t.db.sync(c -> AuctionStore.participant(c, id));
            assertEquals("world", p.world());
            assertEquals(10.5, p.x());
            assertEquals("SURVIVAL", p.gameMode());
            assertEquals("ADVENTURE", p.cameraGameMode());
            assertTrue(p.inCinematic());
            boolean[] prefs = t.db.sync(c -> AuctionStore.prefs(c, id));
            assertTrue(prefs[0]);
            t.db.sync(c -> {
                AuctionStore.removeParticipant(c, id);
                return null;
            });
            assertNull(t.db.sync(c -> AuctionStore.participant(c, id)));
        }
    }
}
