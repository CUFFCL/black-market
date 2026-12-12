package com.cuffcl.blackmarket.catalog;

import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One staff member's unfinished import (or rarity review) for one catalogue. Lives in memory while it is
 * edited and is written to its own tables after every change, so closing the menu or a restart loses nothing;
 * nothing in a draft is ever in a catalogue until it is confirmed.
 */
public final class Draft {
    /** ADD: new items from the staff member's inventory. RECLASSIFY: suggested rarities for items already saved. */
    public enum Mode { ADD, RECLASSIFY }

    /** Where the staff member is: adding items, or reviewing the sorted result. */
    public enum Step { ADD, REVIEW }

    /** One staged item: a copy of its data, never the staff member's real item. Prices of -1 follow the rarity's default. */
    public static final class Entry {
        public final int entry;
        public final byte[] data;
        /** RECLASSIFY: the saved item this entry is about; ADD: 0. */
        public final int refId;
        public Rarity suggested;
        public Rarity rarity;
        public boolean manual;
        public String reason = "";
        public boolean review;
        public long price = -1;
        public long increment = -1;
        public int stock = 1;
        public int playerLimit = -1;
        public boolean enabled = true;
        public boolean repeatable;
        public int weight = 10;
        public boolean keepDuplicate;
        /** Not stored: filled by the analysis. */
        public transient String fingerprint = "";
        public transient int duplicateOf;
        public transient String name = "";
        /** RECLASSIFY: the rarity the item has in the catalogue now. */
        public transient Rarity current;

        public Entry(int entry, byte[] data, int refId) {
            this.entry = entry;
            this.data = data;
            this.refId = refId;
        }

        public boolean analysed() {
            return suggested != null;
        }

        /** The rarity this entry will be saved with. */
        public Rarity effective() {
            return rarity != null ? rarity : suggested != null ? suggested : Rarity.COMMON;
        }

        /** Will be skipped on save: the same item is already in the catalogue and staff did not keep it. */
        public boolean skipped() {
            return duplicateOf > 0 && !keepDuplicate && refId == 0;
        }
    }

    private final UUID owner;
    private final String catalogue;
    private final Mode mode;
    private Step step = Step.ADD;
    private final List<Entry> entries = new ArrayList<>();
    private int next = 1;

    public Draft(UUID owner, String catalogue, Mode mode) {
        this.owner = owner;
        this.catalogue = catalogue;
        this.mode = mode;
    }

    public UUID owner() {
        return owner;
    }

    public String catalogue() {
        return catalogue;
    }

    public Mode mode() {
        return mode;
    }

    public Step step() {
        return step;
    }

    public void step(Step s) {
        step = s;
    }

    public List<Entry> entries() {
        return entries;
    }

    public Entry add(byte[] data, int refId) {
        Entry e = new Entry(next++, data, refId);
        entries.add(e);
        return e;
    }

    /** Restores an entry read from the database. */
    public void restore(Entry e) {
        entries.add(e);
        next = Math.max(next, e.entry + 1);
    }

    public Entry get(int entry) {
        for (Entry e : entries) {
            if (e.entry == entry) {
                return e;
            }
        }
        return null;
    }

    public boolean remove(int entry) {
        return entries.removeIf(e -> e.entry == entry);
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    public int size() {
        return entries.size();
    }

    /** Entries of one rarity, in the order they were added. */
    public List<Entry> of(Rarity r) {
        List<Entry> out = new ArrayList<>();
        for (Entry e : entries) {
            if (e.effective() == r) {
                out.add(e);
            }
        }
        return out;
    }

    public Map<Rarity, Integer> counts() {
        Map<Rarity, Integer> map = new EnumMap<>(Rarity.class);
        for (Rarity r : Rarity.values()) {
            map.put(r, 0);
        }
        for (Entry e : entries) {
            map.merge(e.effective(), 1, Integer::sum);
        }
        return map;
    }

    public int manualCount() {
        int n = 0;
        for (Entry e : entries) {
            if (e.manual) {
                n++;
            }
        }
        return n;
    }

    public int reviewCount() {
        int n = 0;
        for (Entry e : entries) {
            if (e.review && !e.manual) {
                n++;
            }
        }
        return n;
    }

    public int skippedCount() {
        int n = 0;
        for (Entry e : entries) {
            if (e.skipped()) {
                n++;
            }
        }
        return n;
    }

    /** RECLASSIFY: entries whose rarity would change. */
    public int changedCount() {
        int n = 0;
        for (Entry e : entries) {
            if (e.current != null && e.effective() != e.current) {
                n++;
            }
        }
        return n;
    }
}
