package com.cuffcl.blackmarket.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.TestDb;
import com.cuffcl.blackmarket.auction.AuctionStore;
import com.cuffcl.blackmarket.economy.EconomyStore.Transfer;
import com.cuffcl.blackmarket.economy.EconomyStore.TransferStatus;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.TimeSource;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 1.0.8: player-to-player Dirty Money transfers, on a real SQLite database. */
class TransferTest {
    private static final long MAX = 10_000L;
    private TestDb test;
    private TimeSource.Manual clock;
    private DirtyMoneyService money;
    private final UUID alex = UUID.randomUUID();
    private final UUID steve = UUID.randomUUID();
    private final UUID carol = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        test = new TestDb();
        clock = new TimeSource.Manual(1_800_000_000_000L);
        money = new DirtyMoneyService(test.db, Runnable::run, clock);
        money.configure(MAX, 500);
        money.load(alex, "Alex").join();
        money.load(steve, "Steve").join();
        money.load(carol, "Carol").join();
        assertTrue(money.give(alex, 1750, TxType.ADMIN_GIVE, "admin", null, "t").join().ok());
        assertTrue(money.give(steve, 100, TxType.ADMIN_GIVE, "admin", null, "t").join().ok());
    }

    @AfterEach
    void tearDown() {
        test.close();
    }

    private Transfer send(UUID from, UUID to, long amount) {
        return send(UUID.randomUUID().toString(), from, to, amount, 0);
    }

    private Transfer send(String id, UUID from, UUID to, long amount, long dailyLimit) {
        return money.transfer(id, from, name(from), to, name(to), amount, dailyLimit).join();
    }

    private String name(UUID id) {
        return id.equals(alex) ? "Alex" : id.equals(steve) ? "Steve" : "Carol";
    }

    private long bal(UUID id) {
        return money.balance(id).join();
    }

    private long total() {
        return money.supply().join();
    }

    private int rows(String sql) {
        return test.db.sync(c -> {
            try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        });
    }

    @Test
    void aTransferMovesExactlyTheAmountAndBothHistoriesShareOneId() {
        long before = total();
        Transfer t = send(alex, steve, 500);
        assertEquals(TransferStatus.COMPLETED, t.status());
        assertEquals(1250, t.senderAfter(), "the example from the request: 1,750 - 500 = 1,250");
        assertEquals(1250, bal(alex));
        assertEquals(600, bal(steve));
        assertEquals(before, total(), "no Dirty Money is created or destroyed");
        // both history lines, the shared id, the right types
        List<EconomyStore.Entry> a = money.history(alex, 5).join();
        List<EconomyStore.Entry> s = money.history(steve, 5).join();
        assertEquals("PLAYER_TRANSFER_OUT", a.get(0).type());
        assertEquals(-500, a.get(0).delta());
        assertTrue(a.get(0).detail().startsWith("to Steve #"), a.get(0).detail());
        assertEquals("PLAYER_TRANSFER_IN", s.get(0).type());
        assertEquals(500, s.get(0).delta());
        assertTrue(s.get(0).detail().startsWith("from Alex #"), s.get(0).detail());
        assertEquals(2, rows("SELECT COUNT(*) FROM transactions WHERE ref = '" + t.id() + "'"), "both entries carry the transfer id");
        assertEquals(1, rows("SELECT COUNT(*) FROM money_transfers WHERE id = '" + t.id() + "' AND status = 'COMPLETED'"
                + " AND sender = '" + alex + "' AND recipient = '" + steve + "' AND amount = 500"));
    }

    @Test
    void refusalsChangeNoBalanceAndAreRecorded() {
        long before = total();
        assertEquals(TransferStatus.INSUFFICIENT, send(steve, alex, 101).status(), "more than the sender owns");
        assertEquals(TransferStatus.SELF, send(alex, alex, 10).status());
        assertEquals(TransferStatus.INVALID, send(alex, steve, 0).status());
        assertEquals(TransferStatus.INVALID, send(alex, steve, -5).status());
        // the recipient's maximum balance (10,000): Carol gets close to it first
        assertTrue(money.give(carol, 9_900, TxType.ADMIN_GIVE, "admin", null, "t").join().ok());
        Transfer full = send(alex, carol, 101);
        assertEquals(TransferStatus.RECIPIENT_FULL, full.status());
        assertEquals(TransferStatus.COMPLETED, send(alex, carol, 100).status(), "exactly up to the maximum is fine");
        assertEquals(10_000, bal(carol));
        assertEquals(1650, bal(alex));
        assertEquals(100, bal(steve));
        assertEquals(before + 9_900, total());
        assertEquals(2, rows("SELECT COUNT(*) FROM money_transfers WHERE status IN ('INSUFFICIENT', 'RECIPIENT_FULL')"),
                "refused attempts are kept for staff");
        assertEquals(0, rows("SELECT COUNT(*) FROM money_transfers WHERE status <> 'COMPLETED' AND notified_at IS NULL"),
                "a refused transfer is never announced");
    }

    @Test
    void theSameTransferIdNeverRunsTwice() {
        String id = UUID.randomUUID().toString();
        assertEquals(TransferStatus.COMPLETED, send(id, alex, steve, 300, 0).status());
        Transfer again = send(id, alex, steve, 300, 0);
        assertEquals(TransferStatus.DUPLICATE, again.status(), "a retried request is refused");
        assertEquals(1450, bal(alex));
        assertEquals(400, bal(steve));
        assertEquals(2, rows("SELECT COUNT(*) FROM transactions WHERE type LIKE 'PLAYER_TRANSFER_%'"));
    }

    @Test
    void concurrentTransfersCannotSpendTheSameMoneyTwice() {
        // Steve has 100; twenty transfers of 30 are fired at once from several threads
        List<CompletableFuture<Transfer>> all = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            UUID to = i % 2 == 0 ? alex : carol;
            CompletableFuture<Transfer> f = new CompletableFuture<>();
            all.add(f);
            threads.add(new Thread(() -> money.transfer(UUID.randomUUID().toString(), steve, "Steve", to, name(to), 30, 0)
                    .whenComplete((t, e) -> {
                        if (e != null) {
                            f.completeExceptionally(e);
                        } else {
                            f.complete(t);
                        }
                    })));
        }
        long before = total();
        threads.forEach(Thread::start);
        long done = all.stream().map(CompletableFuture::join).filter(Transfer::ok).count();
        assertEquals(3, done, "only three transfers of 30 fit in 100");
        assertEquals(10, bal(steve));
        assertEquals(before, total());
        assertTrue(bal(steve) >= 0);
    }

    @Test
    void aFailureHalfWayRollsBackEverything() {
        // the credit to the recipient fails inside the transaction (after the debit was written)
        test.db.sync(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TRIGGER fail_credit BEFORE INSERT ON transactions WHEN NEW.type = 'PLAYER_TRANSFER_IN'"
                        + " BEGIN SELECT RAISE(ABORT, 'simulated failure'); END");
            }
            return null;
        });
        long before = total();
        CompletionException failure = assertThrows(CompletionException.class, () -> send(alex, steve, 500));
        assertNotNull(failure.getCause());
        assertEquals(1750, bal(alex), "the debit was rolled back");
        assertEquals(100, bal(steve));
        assertEquals(before, total());
        assertEquals(0, rows("SELECT COUNT(*) FROM money_transfers"), "not even the transfer row remains");
        assertEquals(0, rows("SELECT COUNT(*) FROM transactions WHERE type LIKE 'PLAYER_TRANSFER_%'"));
        test.db.sync(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("DROP TRIGGER fail_credit");
            }
            return null;
        });
        assertEquals(TransferStatus.COMPLETED, send(alex, steve, 500).status(), "works again afterwards");
    }

    @Test
    void theDailyLimitCountsCompletedTransfersOnlyAndResetsTheNextDay() {
        assertEquals(TransferStatus.COMPLETED, send(UUID.randomUUID().toString(), alex, steve, 600, 1000).status());
        Transfer over = send(UUID.randomUUID().toString(), alex, carol, 500, 1000);
        assertEquals(TransferStatus.DAILY_LIMIT, over.status());
        assertEquals(600, over.sentToday());
        assertEquals(TransferStatus.COMPLETED, send(UUID.randomUUID().toString(), alex, carol, 400, 1000).status(), "exactly the limit");
        clock.advance(24 * 3600_000L);
        assertEquals(TransferStatus.COMPLETED, send(UUID.randomUUID().toString(), alex, carol, 500, 1000).status(), "a new day");
    }

    @Test
    void transfersAreNeitherEarningsNorSpending() {
        send(alex, steve, 500);
        assertEquals(0, money.earnedToday(steve).join(), "the daily earning limit is untouched");
        long[] totals = test.db.sync(c -> {
            try (PreparedStatement ps = c.prepareStatement("SELECT earned_total, spent_total FROM balances WHERE uuid = ?")) {
                ps.setString(1, steve.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    long earned = rs.getLong(1);
                    ps.setString(1, alex.toString());
                    try (ResultSet ra = ps.executeQuery()) {
                        ra.next();
                        return new long[] {earned, ra.getLong(2)};
                    }
                }
            }
        });
        assertEquals(100, totals[0], "Steve's earned total is only the staff gift");
        assertEquals(0, totals[1], "Alex did not spend anything");
        // the daily earning limit still allows the full 500 from a quest afterwards
        assertEquals(500, money.earn(steve, 500, TxType.QUEST, "quest", null, 0).join().applied());
    }

    @Test
    void offlineRecipientsAreToldExactlyOnceEvenAfterARestart() {
        Transfer t1 = send(alex, steve, 200);
        Transfer t2 = send(alex, steve, 50);
        assertTrue(t1.ok() && t2.ok());
        test.reopen();
        DirtyMoneyService after = new DirtyMoneyService(test.db, Runnable::run, clock);
        List<EconomyStore.Notice> notices = after.claimNotices(steve).join();
        assertEquals(2, notices.size(), "both transfers survive the restart");
        assertEquals("Alex", notices.get(0).senderName());
        assertEquals(200, notices.get(0).amount());
        assertTrue(after.claimNotices(steve).join().isEmpty(), "never twice");
        // a transfer told live is not told again on join
        Transfer t3 = after.transfer(UUID.randomUUID().toString(), alex, "Alex", steve, "Steve", 10, 0).join();
        assertTrue(after.markNotified(t3.id()).join());
        assertFalse(after.markNotified(t3.id()).join(), "the second marker loses");
        assertTrue(after.claimNotices(steve).join().isEmpty());
        assertEquals(1490, after.balance(alex).join());
        assertEquals(360, after.balance(steve).join());
    }

    @Test
    void auctionEscrowIsNeverTransferredAndRefundsStillArrive() {
        // a real lot: Alex bids 300, which moves into escrow
        long now = clock.now();
        String lotId = test.db.sync(c -> {
            AuctionStore.Item item = AuctionStore.addItem(c, new byte[] {1, 2, 3}, ShopItem.Rarity.LEGENDARY, 100, 10, now);
            AuctionStore.Lot lot = AuctionStore.createLots(c, "s1", List.of(item), now).get(0);
            assertTrue(AuctionStore.open(c, lot.id(), now, now + 60_000));
            return lot.id();
        });
        AuctionStore.Snipe snipe = new AuctionStore.Snipe(false, 0, 0, 0);
        AuctionStore.BidResult bid = test.db.sync(c -> AuctionStore.bid(c, lotId, alex, "Alex", 300, 0, now, snipe));
        assertEquals(AuctionStore.BidStatus.OK, bid.status());
        assertEquals(1450, bal(alex));
        // the money in escrow cannot be sent
        assertEquals(TransferStatus.INSUFFICIENT, send(alex, carol, 1451).status());
        assertEquals(TransferStatus.COMPLETED, send(alex, carol, 1450).status());
        assertEquals(0, bal(alex));
        // Steve (with 100 + a transfer) outbids: Alex's escrow comes back in full
        assertEquals(TransferStatus.COMPLETED, send(carol, steve, 500).status());
        AuctionStore.BidResult outbid = test.db.sync(c -> AuctionStore.bid(c, lotId, steve, "Steve", 310, 300, now + 1000, snipe));
        assertEquals(AuctionStore.BidStatus.OK, outbid.status());
        assertEquals(300, bal(alex), "the refund arrives untouched by the transfers");
        assertEquals(290, bal(steve));
    }

    @Test
    void theStoreChecksTheTotalAndRefusesASecondRowForOneId() throws Exception {
        // the CHECK and PRIMARY KEY constraints of the table, used directly
        test.db.sync(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("INSERT INTO money_transfers (id, sender, recipient, amount, status, day, created_at) VALUES"
                        + " ('x', 'a', 'b', 5, 'COMPLETED', 'd', 1)");
            }
            return null;
        });
        assertThrows(CompletionException.class, () -> test.db.sync(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("INSERT INTO money_transfers (id, sender, recipient, amount, status, day, created_at) VALUES"
                        + " ('x', 'a', 'c', 5, 'COMPLETED', 'd', 1)");
            }
            return null;
        }));
        assertThrows(CompletionException.class, () -> test.db.sync(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("INSERT INTO money_transfers (id, sender, recipient, amount, status, day, created_at) VALUES"
                        + " ('y', 'a', 'a', 5, 'COMPLETED', 'd', 1)");
            }
            return null;
        }), "a player can never be both sides");
        assertThrows(CompletionException.class, () -> test.db.sync(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("INSERT INTO money_transfers (id, sender, recipient, amount, status, day, created_at) VALUES"
                        + " ('z', 'a', 'b', 0, 'COMPLETED', 'd', 1)");
            }
            return null;
        }), "no zero transfers");
    }
}
