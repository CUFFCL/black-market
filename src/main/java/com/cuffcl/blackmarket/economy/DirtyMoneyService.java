package com.cuffcl.blackmarket.economy;

import com.cuffcl.blackmarket.economy.EconomyStore.Entry;
import com.cuffcl.blackmarket.economy.EconomyStore.Result;
import com.cuffcl.blackmarket.economy.EconomyStore.Top;
import com.cuffcl.blackmarket.storage.Database;
import com.cuffcl.blackmarket.util.Futures;
import com.cuffcl.blackmarket.util.TimeSource;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

/**
 * The Dirty Money currency: persistent balances keyed by player UUID, independent of Vault.
 *
 * <p>Every change is one database transaction. Returned futures complete on the main thread. The
 * balance cache only serves displays (GUIs, placeholders); decisions are always made in the database.
 */
public final class DirtyMoneyService {

    /** Called on the main thread after a balance really changed. */
    public interface ChangeListener {
        void changed(UUID player, long before, long after, TxType type, String source);
    }

    public static final long HARD_MAX = 1_000_000_000_000L;

    private final Database database;
    private final Executor main;
    private final TimeSource time;
    private final Map<UUID, Long> cache = new ConcurrentHashMap<>();
    private volatile long maxBalance = 1_000_000_000L;
    private volatile long dailyCap = 500;
    private volatile ChangeListener listener = (p, b, a, t, s) -> { };

    public DirtyMoneyService(Database database, Executor main, TimeSource time) {
        this.database = database;
        this.main = main;
        this.time = time;
    }

    public void configure(long maxBalance, long dailyCap) {
        this.maxBalance = Math.max(1, Math.min(maxBalance, HARD_MAX));
        this.dailyCap = Math.max(0, dailyCap);
    }

    public void listener(ChangeListener listener) {
        this.listener = listener;
    }

    public long maxBalance() {
        return maxBalance;
    }

    public long dailyCap() {
        return dailyCap;
    }

    /** Loads a player's balance into the cache (on join). */
    public CompletableFuture<Long> load(UUID id, String name) {
        long now = time.now();
        return Futures.on(main, database.submit(c -> {
            EconomyStore.touch(c, id, name, now);
            return EconomyStore.balance(c, id);
        })).thenApply(balance -> {
            cache.put(id, balance);
            return balance;
        });
    }

    public void unload(UUID id) {
        cache.remove(id);
    }

    /** Last known balance of an online player, or 0 while it is still loading. */
    public long cached(UUID id) {
        Long v = cache.get(id);
        return v == null ? 0L : v;
    }

    public CompletableFuture<Long> balance(UUID id) {
        return Futures.on(main, database.submit(c -> EconomyStore.balance(c, id)));
    }

    public CompletableFuture<UUID> findByName(String name) {
        return Futures.on(main, database.submit(c -> EconomyStore.findByName(c, name)));
    }

    /** Adds money that does not count towards daily limits (staff, API). */
    public CompletableFuture<Result> give(UUID id, long amount, TxType type, String source, String detail, String actor) {
        long now = time.now();
        long max = maxBalance;
        return finish(id, type, source, database.submit(c -> EconomyStore.deposit(c, id, amount, type, source, detail, actor, now, max)));
    }

    /** Adds earned money, limited by the global daily limit and an optional limit for this source. */
    public CompletableFuture<Result> earn(UUID id, long amount, TxType type, String source, String detail, long sourceCap) {
        long now = time.now();
        long max = maxBalance;
        long cap = dailyCap;
        String day = time.dayKey();
        return finish(id, type, source,
                database.submit(c -> EconomyStore.earn(c, id, amount, type, source, detail, now, max, day, cap, sourceCap)));
    }

    public CompletableFuture<Result> take(UUID id, long amount, TxType type, String source, String detail, String actor) {
        long now = time.now();
        return finish(id, type, source, database.submit(c -> EconomyStore.withdraw(c, id, amount, type, source, detail, actor, now)));
    }

    public CompletableFuture<Result> set(UUID id, long amount, String actor) {
        long now = time.now();
        long max = maxBalance;
        return finish(id, TxType.ADMIN_SET, "admin", database.submit(c -> EconomyStore.set(c, id, amount, actor, now, max)));
    }

    /**
     * A player-to-player transfer as ONE database transaction ({@link EconomyStore#transfer}). Both cached
     * balances and both change events follow only when it was committed.
     */
    public CompletableFuture<EconomyStore.Transfer> transfer(String transferId, UUID sender, String senderName, UUID recipient,
                                                              String recipientName, long amount, long dailyLimit) {
        long now = time.now();
        long max = maxBalance;
        String day = time.dayKey();
        return Futures.on(main, database.submit(c -> EconomyStore.transfer(c, transferId, sender, senderName, recipient, recipientName, amount, now, day,
                max, dailyLimit))).thenApply(t -> {
                    if (t.ok()) {
                        applied(sender, new Result(EconomyStore.Status.OK, amount, t.senderAfter(), t.senderBefore()), TxType.PLAYER_TRANSFER_OUT,
                                "transfer");
                        applied(recipient, new Result(EconomyStore.Status.OK, amount, t.recipientAfter(), t.recipientBefore()),
                                TxType.PLAYER_TRANSFER_IN, "transfer");
                    }
                    return t;
                });
    }

    /** True once, for whoever marks the transfer as announced first. */
    public CompletableFuture<Boolean> markNotified(String transferId) {
        long now = time.now();
        return Futures.on(main, database.submit(c -> EconomyStore.markNotified(c, transferId, now)));
    }

    /** Transfers to this player that were not announced yet; they are marked as announced. */
    public CompletableFuture<List<EconomyStore.Notice>> claimNotices(UUID recipient) {
        long now = time.now();
        return Futures.on(main, database.submit(c -> EconomyStore.claimNotices(c, recipient, now)));
    }

    public CompletableFuture<Boolean> known(UUID id) {
        return Futures.on(main, database.submit(c -> EconomyStore.known(c, id)));
    }

    public CompletableFuture<String> name(UUID id) {
        return Futures.on(main, database.submit(c -> EconomyStore.name(c, id)));
    }

    public CompletableFuture<Long> sentToday(UUID id) {
        String day = time.dayKey();
        return Futures.on(main, database.submit(c -> EconomyStore.sentOn(c, id, day)));
    }

    public CompletableFuture<List<Entry>> history(UUID id, int limit) {
        return Futures.on(main, database.submit(c -> EconomyStore.history(c, id, limit)));
    }

    public CompletableFuture<Map<String, long[]>> flow(long since) {
        return Futures.on(main, database.submit(c -> EconomyStore.flow(c, since)));
    }

    public CompletableFuture<Long> supply() {
        return Futures.on(main, database.submit(EconomyStore::supply));
    }

    public CompletableFuture<List<Top>> top(int limit) {
        return Futures.on(main, database.submit(c -> EconomyStore.top(c, limit)));
    }

    public CompletableFuture<Long> earnedToday(UUID id) {
        String day = time.dayKey();
        return Futures.on(main, database.submit(c -> EconomyStore.earnedOn(c, id, day, null)));
    }

    /**
     * Reports a balance change made by another store inside its own transaction (a purchase, a quest
     * claim). Must be called on the main thread.
     */
    public void applied(UUID id, Result result, TxType type, String source) {
        if (result == null || !result.ok() || result.balance() == result.previous()) {
            return;
        }
        cache.computeIfPresent(id, (k, v) -> result.balance());
        try {
            listener.changed(id, result.previous(), result.balance(), type, source);
        } catch (RuntimeException ignored) {
            // a listener must never break a transaction that is already committed
        }
    }

    private CompletableFuture<Result> finish(UUID id, TxType type, String source, CompletableFuture<Result> work) {
        return Futures.on(main, work).thenApply(result -> {
            applied(id, result, type, source);
            return result;
        });
    }

}
