package com.cuffcl.blackmarket.quest;

import com.cuffcl.blackmarket.economy.DirtyMoneyService;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.quest.QuestDefinition.Period;
import com.cuffcl.blackmarket.quest.QuestDefinition.Type;
import com.cuffcl.blackmarket.quest.QuestStore.Claim;
import com.cuffcl.blackmarket.quest.QuestStore.ClaimStatus;
import com.cuffcl.blackmarket.quest.QuestStore.Row;
import com.cuffcl.blackmarket.storage.Database;
import com.cuffcl.blackmarket.util.TimeSource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Daily and weekly quests. Progress of online players lives in memory and is written to the database
 * regularly and when they leave; claiming a reward is always a database transaction, so it can only
 * succeed once. No Bukkit types: the listener translates game events into {@link #progress} calls.
 */
public final class QuestService {

    /** A quest as one player sees it. */
    public record View(QuestDefinition quest, int progress, boolean completed, boolean claimed) {
    }

    public interface CompletionListener {
        void completed(UUID player, QuestDefinition quest);
    }

    private static final class Entry {
        String period;
        int progress;
        boolean completed;
        boolean claimed;
        boolean dirty;
        long windowStart;
        int windowCount;
    }

    private final Logger log;
    private final Database database;
    private final Executor main;
    private final TimeSource time;
    private final DirtyMoneyService money;
    private final Map<UUID, Map<String, Entry>> players = new HashMap<>();
    private List<QuestDefinition> definitions = List.of();
    private Map<String, QuestDefinition> byId = Map.of();
    private int dailyActive;
    private int weeklyActive;
    private boolean countTowardsCap;
    private String dayKey;
    private String weekKey;
    private List<QuestDefinition> activeDaily = List.of();
    private List<QuestDefinition> activeWeekly = List.of();
    private CompletionListener completionListener = (p, q) -> { };
    private long lastFlush;

    public QuestService(Logger log, Database database, Executor main, TimeSource time, DirtyMoneyService money) {
        this.log = log;
        this.database = database;
        this.main = main;
        this.time = time;
        this.money = money;
        this.dayKey = time.dayKey();
        this.weekKey = time.weekKey();
    }

    public void onComplete(CompletionListener listener) {
        this.completionListener = listener;
    }

    public void configure(List<QuestDefinition> definitions, int dailyActive, int weeklyActive, boolean countTowardsCap) {
        this.definitions = List.copyOf(definitions);
        Map<String, QuestDefinition> map = new HashMap<>();
        for (QuestDefinition d : definitions) {
            map.put(d.id(), d);
        }
        this.byId = map;
        this.dailyActive = dailyActive;
        this.weeklyActive = weeklyActive;
        this.countTowardsCap = countTowardsCap;
        recomputeActive();
    }

    public List<QuestDefinition> definitions() {
        return definitions;
    }

    public QuestDefinition definition(String id) {
        return byId.get(id);
    }

    private void recomputeActive() {
        activeDaily = pick(Period.DAILY, dailyActive, dayKey);
        activeWeekly = pick(Period.WEEKLY, weeklyActive, weekKey);
    }

    /** The same quests for every player in a period, and the same again after a restart. */
    private List<QuestDefinition> pick(Period period, int count, String key) {
        List<QuestDefinition> pool = new ArrayList<>();
        for (QuestDefinition d : definitions) {
            if (d.enabled() && d.period() == period) {
                pool.add(d);
            }
        }
        pool.sort(Comparator.comparing(QuestDefinition::id));
        if (count <= 0 || count >= pool.size()) {
            return List.copyOf(pool);
        }
        Collections.shuffle(pool, new Random(key.hashCode()));
        List<QuestDefinition> chosen = new ArrayList<>(pool.subList(0, count));
        chosen.sort(Comparator.comparing(QuestDefinition::id));
        return List.copyOf(chosen);
    }

    public List<QuestDefinition> active(Period period) {
        return period == Period.DAILY ? activeDaily : activeWeekly;
    }

    private String periodKey(Period period) {
        return period == Period.DAILY ? dayKey : weekKey;
    }

    private boolean isActive(QuestDefinition d) {
        return active(d.period()).contains(d);
    }

    // ---------------------------------------------------------------- players

    public CompletableFuture<Void> load(UUID uuid) {
        String day = dayKey;
        String week = weekKey;
        CompletableFuture<Void> out = new CompletableFuture<>();
        database.submit(c -> QuestStore.load(c, uuid, day, week)).whenComplete((rows, error) -> main.execute(() -> {
            Map<String, Entry> map = new HashMap<>();
            if (error != null) {
                log.log(Level.WARNING, "Could not load quest progress of " + uuid, error);
            } else {
                for (Row row : rows) {
                    Entry e = new Entry();
                    e.period = row.period();
                    e.progress = row.progress();
                    e.completed = row.completed();
                    e.claimed = row.claimed();
                    map.put(row.questId(), e);
                }
            }
            players.put(uuid, map);
            out.complete(null);
        }));
        return out;
    }

    public void unload(UUID uuid) {
        flush(uuid);
        players.remove(uuid);
    }

    public boolean loaded(UUID uuid) {
        return players.containsKey(uuid);
    }

    /**
     * Adds progress to every active quest of this type that accepts the target.
     *
     * @param allowed decides per quest whether this player may progress it (permission check)
     */
    public void progress(UUID uuid, Type type, String target, int amount, Predicate<QuestDefinition> allowed) {
        Map<String, Entry> map = players.get(uuid);
        if (map == null || amount <= 0) {
            return;
        }
        for (QuestDefinition quest : activeDaily) {
            if (quest.type() == type && quest.matches(target) && allowed.test(quest)) {
                add(uuid, map, quest, amount);
            }
        }
        for (QuestDefinition quest : activeWeekly) {
            if (quest.type() == type && quest.matches(target) && allowed.test(quest)) {
                add(uuid, map, quest, amount);
            }
        }
    }

    /** Adds progress to one quest by id (CUSTOM quests driven by other plugins or Skripts). */
    public boolean progressQuest(UUID uuid, String questId, int amount) {
        Map<String, Entry> map = players.get(uuid);
        QuestDefinition quest = byId.get(questId);
        if (map == null || quest == null || amount <= 0 || !quest.enabled() || !isActive(quest)) {
            return false;
        }
        add(uuid, map, quest, amount);
        return true;
    }

    private void add(UUID uuid, Map<String, Entry> map, QuestDefinition quest, int amount) {
        String period = periodKey(quest.period());
        Entry e = map.get(quest.id());
        if (e == null || !period.equals(e.period)) {
            e = new Entry();
            e.period = period;
            map.put(quest.id(), e);
        }
        if (e.completed) {
            return;
        }
        if (quest.ratePerMinute() > 0) {
            long now = time.now();
            if (now - e.windowStart >= 60_000) {
                e.windowStart = now;
                e.windowCount = 0;
            }
            amount = Math.min(amount, quest.ratePerMinute() - e.windowCount);
            if (amount <= 0) {
                return;
            }
            e.windowCount += amount;
        }
        e.progress = (int) Math.min((long) e.progress + amount, quest.amount());
        e.dirty = true;
        if (e.progress >= quest.amount()) {
            e.completed = true;
            save(uuid, quest.id(), e);
            try {
                completionListener.completed(uuid, quest);
            } catch (RuntimeException ex) {
                log.log(Level.WARNING, "Quest completion listener failed", ex);
            }
        }
    }

    public List<View> views(UUID uuid, Period period, Predicate<QuestDefinition> allowed) {
        Map<String, Entry> map = players.getOrDefault(uuid, Map.of());
        String key = periodKey(period);
        List<View> views = new ArrayList<>();
        for (QuestDefinition quest : active(period)) {
            if (!allowed.test(quest)) {
                continue;
            }
            Entry e = map.get(quest.id());
            if (e == null || !key.equals(e.period)) {
                views.add(new View(quest, 0, false, false));
            } else {
                views.add(new View(quest, e.progress, e.completed, e.claimed));
            }
        }
        return views;
    }

    /** Quests of the current periods this player has completed (claimed or not). */
    public int completedCount(UUID uuid) {
        return count(uuid, false);
    }

    /** Completed quests whose reward is still waiting. */
    public int claimableCount(UUID uuid) {
        return count(uuid, true);
    }

    private int count(UUID uuid, boolean unclaimedOnly) {
        Map<String, Entry> map = players.get(uuid);
        if (map == null) {
            return 0;
        }
        int n = 0;
        for (Map.Entry<String, Entry> me : map.entrySet()) {
            Entry e = me.getValue();
            QuestDefinition quest = byId.get(me.getKey());
            if (quest != null && e.completed && e.period.equals(periodKey(quest.period())) && (!unclaimedOnly || !e.claimed)) {
                n++;
            }
        }
        return n;
    }

    /** Pays the reward of a completed quest. Safe to call repeatedly: only the first call pays. */
    public CompletableFuture<Claim> claim(UUID uuid, String questId) {
        Map<String, Entry> map = players.get(uuid);
        QuestDefinition quest = byId.get(questId);
        if (map == null || quest == null) {
            return CompletableFuture.completedFuture(new Claim(ClaimStatus.NOT_COMPLETED, null));
        }
        Entry e = map.get(questId);
        String period = periodKey(quest.period());
        if (e == null || !period.equals(e.period) || !e.completed) {
            return CompletableFuture.completedFuture(new Claim(ClaimStatus.NOT_COMPLETED, null));
        }
        if (e.claimed) {
            return CompletableFuture.completedFuture(new Claim(ClaimStatus.ALREADY_CLAIMED, null));
        }
        long now = time.now();
        long max = money.maxBalance();
        long cap = countTowardsCap ? money.dailyCap() : 0;
        String day = time.dayKey();
        int progress = e.progress;
        e.dirty = false;
        CompletableFuture<Claim> out = new CompletableFuture<>();
        database.submit(c -> {
            QuestStore.save(c, uuid, questId, period, progress, true, now);
            return QuestStore.claim(c, uuid, questId, period, quest.reward(), now, max, day, cap);
        }).whenComplete((claim, error) -> main.execute(() -> {
            if (error != null) {
                log.log(Level.SEVERE, "Quest claim failed for " + uuid + " / " + questId + "; nothing was paid", error);
                out.completeExceptionally(error);
                return;
            }
            if (claim.status() == ClaimStatus.OK || claim.status() == ClaimStatus.ALREADY_CLAIMED) {
                e.claimed = true;
            }
            if (claim.status() == ClaimStatus.OK && claim.money() != null) {
                money.applied(uuid, claim.money(), TxType.QUEST, "quest");
            }
            out.complete(claim);
        }));
        return out;
    }

    // ---------------------------------------------------------------- housekeeping

    /** Once a second: period rollover and a periodic save. */
    public void tick() {
        String day = time.dayKey();
        String week = time.weekKey();
        if (!day.equals(dayKey) || !week.equals(weekKey)) {
            flushAll();
            dayKey = day;
            weekKey = week;
            for (Map<String, Entry> map : players.values()) {
                map.values().removeIf(e -> !e.period.equals(dayKey) && !e.period.equals(weekKey));
            }
            recomputeActive();
            long cutoff = time.now() - 30L * 24 * 3600 * 1000;
            database.submit(c -> QuestStore.prune(c, cutoff));
        }
        if (time.now() - lastFlush >= 30_000) {
            flushAll();
        }
    }

    public void flushAll() {
        lastFlush = time.now();
        for (UUID uuid : players.keySet()) {
            flush(uuid);
        }
    }

    private void flush(UUID uuid) {
        Map<String, Entry> map = players.get(uuid);
        if (map == null) {
            return;
        }
        for (Map.Entry<String, Entry> me : map.entrySet()) {
            if (me.getValue().dirty) {
                save(uuid, me.getKey(), me.getValue());
            }
        }
    }

    private void save(UUID uuid, String questId, Entry e) {
        e.dirty = false;
        String period = e.period;
        int progress = e.progress;
        boolean completed = e.completed;
        long now = time.now();
        database.submit(c -> {
            QuestStore.save(c, uuid, questId, period, progress, completed, now);
            return null;
        }).exceptionally(error -> {
            log.log(Level.WARNING, "Could not save quest progress", error);
            return null;
        });
    }
}
