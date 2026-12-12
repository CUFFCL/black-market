package com.cuffcl.blackmarket.announce;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * Ordering and rate limiting of Black Market announcements. Pure logic.
 *
 * <p>Rules: the same key is not repeated within the duplicate window; chat lines are at least
 * {@code minGap} apart (critical ones skip the wait); higher priority goes first; when the queue is
 * full the oldest low-priority entry is dropped; entries that waited too long are dropped as stale.
 */
public final class AnnouncementQueue<T> {

    public enum Priority { LOW, NORMAL, HIGH, CRITICAL }

    private record Entry<T>(String key, T payload, Priority priority, long queuedAt, long sequence) {
    }

    private final List<Entry<T>> queue = new ArrayList<>();
    private final Map<String, Long> lastAccepted = new HashMap<>();
    private long minGapMillis = 3000;
    private long duplicateMillis = 30_000;
    private long staleMillis = 60_000;
    private int maxQueue = 8;
    private long lastSentAt = Long.MIN_VALUE / 2;
    private long sequence;
    private long dropped;

    public void configure(long minGapMillis, long duplicateMillis, long staleMillis, int maxQueue) {
        this.minGapMillis = Math.max(0, minGapMillis);
        this.duplicateMillis = Math.max(0, duplicateMillis);
        this.staleMillis = Math.max(1000, staleMillis);
        this.maxQueue = Math.max(1, maxQueue);
    }

    /** Returns false when the announcement was suppressed as a duplicate. */
    public boolean offer(String key, T payload, Priority priority, long now) {
        Long last = lastAccepted.get(key);
        if (last != null && now - last < duplicateMillis) {
            dropped++;
            return false;
        }
        lastAccepted.put(key, now);
        queue.add(new Entry<>(key, payload, priority, now, sequence++));
        while (queue.size() > maxQueue) {
            Entry<T> victim = null;
            for (Entry<T> e : queue) {
                if (victim == null || e.priority().ordinal() < victim.priority().ordinal()
                        || (e.priority() == victim.priority() && e.sequence() < victim.sequence())) {
                    victim = e;
                }
            }
            queue.remove(victim);
            dropped++;
        }
        if (lastAccepted.size() > 256) {
            lastAccepted.values().removeIf(t -> now - t >= duplicateMillis);
        }
        return true;
    }

    /** The next announcement that may be sent now, or null. */
    public T poll(long now) {
        for (Iterator<Entry<T>> it = queue.iterator(); it.hasNext();) {
            Entry<T> e = it.next();
            if (e.priority() != Priority.CRITICAL && now - e.queuedAt() > staleMillis) {
                it.remove();
                dropped++;
            }
        }
        Entry<T> best = null;
        for (Entry<T> e : queue) {
            if (best == null || e.priority().ordinal() > best.priority().ordinal()
                    || (e.priority() == best.priority() && e.sequence() < best.sequence())) {
                best = e;
            }
        }
        if (best == null) {
            return null;
        }
        if (best.priority() != Priority.CRITICAL && now - lastSentAt < minGapMillis) {
            return null;
        }
        queue.remove(best);
        lastSentAt = now;
        return best.payload();
    }

    public int size() {
        return queue.size();
    }

    public long dropped() {
        return dropped;
    }

    public void clear() {
        queue.clear();
    }
}
