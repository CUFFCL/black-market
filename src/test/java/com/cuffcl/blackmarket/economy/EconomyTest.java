package com.cuffcl.blackmarket.economy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.TestDb;
import com.cuffcl.blackmarket.command.DirtyMoneyCommand;
import com.cuffcl.blackmarket.economy.EconomyStore.Result;
import com.cuffcl.blackmarket.economy.EconomyStore.Status;
import com.cuffcl.blackmarket.util.TimeSource;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EconomyTest {
    private static final long MAX = 1_000_000_000L;
    private TestDb test;
    private TimeSource.Manual clock;
    private DirtyMoneyService money;
    private final UUID alice = UUID.randomUUID();
    private final UUID bob = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        test = new TestDb();
        clock = new TimeSource.Manual(1_700_000_000_000L);
        money = new DirtyMoneyService(test.db, Runnable::run, clock);
        money.configure(MAX, 500);
    }

    @AfterEach
    void tearDown() {
        test.close();
    }

    @Test
    void balancesSurviveARestart() {
        assertTrue(money.give(alice, 750, TxType.ADMIN_GIVE, "admin", null, "tester").join().ok());
        assertTrue(money.take(alice, 200, TxType.ADMIN_REMOVE, "admin", null, "tester").join().ok());
        test.reopen();
        DirtyMoneyService after = new DirtyMoneyService(test.db, Runnable::run, clock);
        assertEquals(550, after.balance(alice).join());
        assertEquals(0, after.balance(bob).join(), "an unknown player has nothing");
        assertEquals(2, after.history(alice, 10).join().size());
    }

    @Test
    void insufficientFundsChangeNothing() {
        money.give(alice, 100, TxType.ADMIN_GIVE, "admin", null, "t").join();
        Result result = money.take(alice, 101, TxType.PURCHASE, "shop", null, null).join();
        assertEquals(Status.INSUFFICIENT, result.status());
        assertEquals(100, money.balance(alice).join());
        assertEquals(1, money.history(alice, 10).join().size(), "a refused withdrawal leaves no history entry");
        assertEquals(Status.INSUFFICIENT, money.take(bob, 1, TxType.PURCHASE, "shop", null, null).join().status());
    }

    @Test
    void negativeAndZeroAmountsAreRejected() {
        for (long bad : new long[] {0, -1, -500, Long.MIN_VALUE}) {
            assertEquals(Status.INVALID, money.give(alice, bad, TxType.ADMIN_GIVE, "admin", null, "t").join().status());
            assertEquals(Status.INVALID, money.take(alice, bad, TxType.ADMIN_REMOVE, "admin", null, "t").join().status());
            assertEquals(Status.INVALID, money.earn(alice, bad, TxType.QUEST, "quest", null, 0).join().status());
        }
        assertEquals(Status.INVALID, money.set(alice, -5, "t").join().status());
        assertEquals(0, money.balance(alice).join());
    }

    @Test
    void balancesCannotOverflowOrPassTheMaximum() {
        assertTrue(money.give(alice, MAX, TxType.ADMIN_GIVE, "admin", null, "t").join().ok());
        assertEquals(Status.MAX_BALANCE, money.give(alice, 1, TxType.ADMIN_GIVE, "admin", null, "t").join().status());
        assertEquals(Status.MAX_BALANCE, money.give(alice, Long.MAX_VALUE, TxType.ADMIN_GIVE, "admin", null, "t").join().status());
        assertEquals(Status.INVALID, money.set(alice, MAX + 1, "t").join().status());
        assertEquals(MAX, money.balance(alice).join());
        // the configurable maximum can never exceed the hard limit
        money.configure(Long.MAX_VALUE, 0);
        assertEquals(DirtyMoneyService.HARD_MAX, money.maxBalance());
    }

    @Test
    void commandAmountsAcceptOnlyPlainPositiveNumbers() {
        assertEquals(250, DirtyMoneyCommand.parseAmount("250"));
        assertEquals(1_000_000_000L, DirtyMoneyCommand.parseAmount("1000000000"));
        for (String bad : new String[] {"-5", "+5", "1.5", "1e9", "1,000", "", " 5", "abc", "99999999999", "1000000001", "0x10", "NaN", null}) {
            assertEquals(-1, DirtyMoneyCommand.parseAmount(bad), "accepted '" + bad + "'");
        }
    }

    @Test
    void dailyLimitCapsEarningsAndResetsTheNextDay() {
        assertEquals(300, money.earn(alice, 300, TxType.MINIGAME, "minigame", null, 0).join().applied());
        Result partial = money.earn(alice, 300, TxType.QUEST, "quest", null, 0).join();
        assertTrue(partial.ok());
        assertEquals(200, partial.applied(), "only what still fits under the limit is paid");
        assertEquals(Status.CAPPED, money.earn(alice, 1, TxType.MINIGAME, "minigame", null, 0).join().status());
        assertEquals(500, money.balance(alice).join());
        assertEquals(500, money.earnedToday(alice).join());
        // staff gifts are not earnings
        assertTrue(money.give(alice, 1000, TxType.ADMIN_GIVE, "admin", null, "t").join().ok());
        // another player has their own limit
        assertEquals(500, money.earn(bob, 900, TxType.MINIGAME, "minigame", null, 0).join().applied());
        clock.advance(24 * 3600_000L);
        assertEquals(120, money.earn(alice, 120, TxType.MINIGAME, "minigame", null, 0).join().applied());
        assertEquals(1620, money.balance(alice).join());
    }

    @Test
    void perSourceLimitIsSeparateFromTheGlobalLimit() {
        money.configure(MAX, 0);
        assertEquals(200, money.earn(alice, 250, TxType.MINIGAME, "minigame", null, 200).join().applied());
        assertEquals(Status.CAPPED, money.earn(alice, 10, TxType.MINIGAME, "minigame", null, 200).join().status());
        assertEquals(50, money.earn(alice, 50, TxType.QUEST, "quest", null, 200).join().applied());
    }

    @Test
    void concurrentChangesNeverLoseOrInventMoney() throws Exception {
        money.configure(MAX, 0);
        money.give(alice, 10_000, TxType.ADMIN_GIVE, "admin", null, "t").join();
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<CompletableFuture<Result>> takes = new ArrayList<>();
        List<CompletableFuture<Result>> gives = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            pool.submit(() -> {
                synchronized (takes) {
                    takes.add(money.take(alice, 100, TxType.PURCHASE, "shop", null, null));
                }
            });
            pool.submit(() -> {
                synchronized (gives) {
                    gives.add(money.give(alice, 7, TxType.ADMIN_GIVE, "admin", null, "t"));
                }
            });
        }
        pool.shutdown();
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        test.db.drain();
        long taken = takes.stream().map(CompletableFuture::join).filter(Result::ok).count() * 100;
        long given = gives.stream().map(CompletableFuture::join).filter(Result::ok).count() * 7;
        long balance = money.balance(alice).join();
        assertEquals(10_000 + given - taken, balance);
        assertTrue(balance >= 0);
        assertEquals(400 * 7, given);
        // the history adds up to the balance
        long sum = money.history(alice, 5000).join().stream().mapToLong(EconomyStore.Entry::delta).sum();
        assertEquals(balance, sum);
    }

    @Test
    void historyAndStatisticsDescribeTheFlow() {
        money.give(alice, 500, TxType.ADMIN_GIVE, "admin", "welcome", "staff").join();
        clock.advance(1000);
        money.take(alice, 120, TxType.PURCHASE, "shop", "item 3", null).join();
        clock.advance(1000);
        money.earn(bob, 40, TxType.QUEST, "quest", "miner", 0).join();
        List<EconomyStore.Entry> history = money.history(alice, 10).join();
        assertEquals(-120, history.get(0).delta(), "newest first");
        assertEquals(380, history.get(0).balanceAfter());
        assertEquals("staff", history.get(1).actor());
        var flow = money.flow(0).join();
        assertEquals(500, flow.get("ADMIN_GIVE")[0]);
        assertEquals(120, flow.get("PURCHASE")[1]);
        assertEquals(40, flow.get("QUEST")[0]);
        assertEquals(420, money.supply().join());
        assertEquals(alice, money.top(5).join().get(0).uuid());
    }

    @Test
    void cacheFollowsChangesAndListenersHearThem() {
        List<String> heard = new ArrayList<>();
        money.listener((player, before, after, type, source) -> heard.add(before + ">" + after + " " + type + " " + source));
        assertEquals(0, money.load(alice, "Alice").join());
        money.give(alice, 90, TxType.ADMIN_GIVE, "admin", null, "t").join();
        assertEquals(90, money.cached(alice));
        money.take(alice, 500, TxType.PURCHASE, "shop", null, null).join();
        assertEquals(List.of("0>90 ADMIN_GIVE admin"), heard, "a refused change is not announced");
        assertEquals(alice, money.findByName("alice").join(), "names are matched without case");
        assertNull(money.findByName("nobody").join());
        money.unload(alice);
        assertEquals(0, money.cached(alice));
        assertFalse(heard.isEmpty());
    }
}
