package com.cuffcl.blackmarket.catalog;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.shop.ShopItem.Rarity;
import com.cuffcl.blackmarket.shop.ShopItem;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.inventory.ItemStack;

/**
 * The item manager behind the five-step menus: staff stage copies of items, the classifier suggests rarities,
 * staff review and change them, and only "Confirm and save" puts them into a catalogue, all of them or none.
 *
 * <p>Safety: a staged item is a serialized copy; the staff member's own item is never taken or changed. Drafts
 * live in their own tables (never on sale), are written after every change, and survive a closed menu, a quit or
 * a restart. The analysis decodes and inspects the items off the main thread. Saving is one database transaction
 * (the items, the remembered rarities and the removal of the draft): if anything fails, nothing is added and the
 * draft stays as it was.
 */
public final class ItemManager {
    private final BlackMarketPlugin plugin;
    private final Map<String, Catalogue> catalogues = new HashMap<>();
    private final Map<String, Draft> drafts = new ConcurrentHashMap<>();
    private final Map<String, Rarity> memory = new ConcurrentHashMap<>();
    private volatile RarityClassifier classifier = RarityClassifier.from(null, new ArrayList<>());
    private ConfigurationSection prices;
    private long imported;
    private long failures;

    /** What a save did. {@code error} is null when it worked. */
    public record SaveResult(int saved, int skipped, int changed, String error) {
    }

    public ItemManager(BlackMarketPlugin plugin) {
        this.plugin = plugin;
        catalogues.put("shop", new ShopCatalogue(plugin));
        catalogues.put("auction", new AuctionCatalogue(plugin));
    }

    /** Startup: unfinished drafts and remembered rarities (blocking, once). */
    public void load() {
        try {
            for (Draft d : plugin.database().sync(DraftStore::all)) {
                drafts.put(key(d.owner(), d.catalogue()), d);
            }
            memory.putAll(plugin.database().sync(DraftStore::memory));
        } catch (RuntimeException e) {
            plugin.getLogger().log(Level.WARNING, "Item manager drafts could not be read; staff start with empty drafts", e);
        }
    }

    public void configure(ConfigurationSection rarityYml, List<String> problems) {
        classifier = RarityClassifier.from(rarityYml, problems);
        prices = rarityYml == null ? null : rarityYml.getConfigurationSection("default-prices");
    }

    public RarityClassifier classifier() {
        return classifier;
    }

    public Catalogue catalogue(String id) {
        return catalogues.get(id);
    }

    public int remembered() {
        return memory.size();
    }

    // ---------------------------------------------------------------- drafts

    private static String key(UUID owner, String catalogue) {
        return owner + "|" + catalogue;
    }

    /** The staff member's unfinished draft for a catalogue, or null. */
    public Draft draft(UUID owner, String catalogue) {
        return drafts.get(key(owner, catalogue));
    }

    /** The unfinished draft, or a new one in this mode (an unfinished draft of another mode is kept and returned). */
    public Draft open(UUID owner, String catalogue, Draft.Mode mode) {
        return drafts.computeIfAbsent(key(owner, catalogue), k -> new Draft(owner, catalogue, mode));
    }

    /** Writes the draft (after every change; on the database thread, in order). */
    public void persist(Draft d) {
        if (d.isEmpty() && d.step() == Draft.Step.ADD) {
            discard(d);
            return;
        }
        drafts.put(key(d.owner(), d.catalogue()), d);
        long now = plugin.time().now();
        plugin.database().submit(c -> {
            DraftStore.save(c, d, now);
            return null;
        }).exceptionally(e -> {
            plugin.getLogger().log(Level.WARNING, "An item manager draft could not be saved; it stays in memory", e);
            return null;
        });
    }

    /** Throws the draft away (cancel). Saved catalogues are not touched. */
    public void discard(Draft d) {
        drafts.remove(key(d.owner(), d.catalogue()));
        plugin.database().submit(c -> {
            DraftStore.delete(c, d.owner(), d.catalogue());
            return null;
        });
    }

    /**
     * Stages a copy of an item. Returns the entry, or null when exactly this item is already staged (a second
     * click on the same item does not add it twice).
     */
    public Draft.Entry stage(Draft d, ItemStack stack) {
        ItemStack copy = stack.clone();
        byte[] data = plugin.shop().encode(copy);
        String fp = print(copy);
        for (Draft.Entry e : d.entries()) {
            String other = e.fingerprint.isEmpty() ? fingerprintOf(e.data) : e.fingerprint;
            e.fingerprint = other;
            if (other.equals(fp)) {
                return null;
            }
        }
        Draft.Entry e = d.add(data, 0);
        e.fingerprint = fp;
        e.name = displayName(copy);
        if (d.catalogue().equals("shop")) {
            e.stock = Math.max(-1, plugin.configs().shop().getInt("editor.default-stock", 1));
        }
        return e;
    }

    private String fingerprintOf(byte[] data) {
        try {
            return print(plugin.shop().decode(data));
        } catch (RuntimeException e) {
            return ItemFacts.hash(data);
        }
    }

    /** The data of ONE of this item, as the plugin stores items (all data kept, the amount set to one). */
    public byte[] one(ItemStack s) {
        ItemStack one = s.clone();
        one.setAmount(1);
        return plugin.shop().encode(one);
    }

    /** The exact item, whatever the stack size: the key for duplicates and remembered rarities. */
    public String print(ItemStack s) {
        return ItemFacts.hash(one(s));
    }

    private static String displayName(ItemStack s) {
        try {
            return PlainTextComponentSerializer.plainText().serialize(s.effectiveName());
        } catch (RuntimeException | LinkageError e) {
            return s.getType().name().toLowerCase(Locale.ROOT).replace('_', ' ');
        }
    }

    /** RECLASSIFY: a draft of every saved item of the catalogue, each keeping its current rarity until staff choose. */
    public Draft reclassify(UUID owner, String catalogueId) {
        Catalogue cat = catalogue(catalogueId);
        Draft d = new Draft(owner, catalogueId, Draft.Mode.RECLASSIFY);
        for (Catalogue.Saved s : cat.saved()) {
            Draft.Entry e = d.add(s.data(), s.id());
            e.current = s.rarity();
            e.rarity = s.rarity();
        }
        d.step(Draft.Step.REVIEW);
        drafts.put(key(owner, catalogueId), d);
        return d;
    }

    /**
     * Suggests rarities for every entry (off the main thread) and marks items that are already in the catalogue.
     * Choices staff made (manual) are kept. Completes on the main thread.
     */
    public CompletableFuture<Draft> analyse(Draft d) {
        Catalogue cat = catalogue(d.catalogue());
        List<Catalogue.Saved> saved = cat.saved();
        List<Draft.Entry> entries = new ArrayList<>(d.entries());
        RarityClassifier rc = classifier;
        Map<String, Rarity> remembered = Map.copyOf(memory);
        CompletableFuture<Draft> out = new CompletableFuture<>();
        Runnable work = () -> {
            try {
                Map<String, Integer> savedPrints = new HashMap<>();
                if (d.mode() == Draft.Mode.ADD) {
                    for (Catalogue.Saved s : saved) {
                        savedPrints.putIfAbsent(fingerprintOf(s.data()), s.id());
                    }
                }
                Map<Integer, Rarity> current = new HashMap<>();
                for (Catalogue.Saved s : saved) {
                    current.put(s.id(), s.rarity());
                }
                List<Object[]> results = new ArrayList<>();
                for (Draft.Entry e : entries) {
                    ItemStack stack;
                    try {
                        stack = plugin.shop().decode(e.data);
                    } catch (RuntimeException ex) {
                        results.add(new Object[] {e, null, "", 0, "this item can no longer be read on this server"});
                        continue;
                    }
                    ItemFacts facts = ItemFacts.of(stack, one(stack));
                    RarityClassifier.Suggestion s = rc.classify(facts, remembered.get(facts.fingerprint()));
                    results.add(new Object[] {e, s, facts.fingerprint(), savedPrints.getOrDefault(facts.fingerprint(), 0), displayName(stack)});
                }
                plugin.main().execute(() -> {
                    for (Object[] r : results) {
                        Draft.Entry e = (Draft.Entry) r[0];
                        RarityClassifier.Suggestion s = (RarityClassifier.Suggestion) r[1];
                        if (s == null) {
                            e.suggested = e.suggested == null ? Rarity.COMMON : e.suggested;
                            e.review = true;
                            e.reason = (String) r[4];
                            continue;
                        }
                        e.suggested = s.rarity();
                        e.reason = s.summary();
                        e.review = s.review();
                        e.fingerprint = (String) r[2];
                        e.duplicateOf = e.refId == 0 ? (Integer) r[3] : 0;
                        e.name = (String) r[4];
                        if (e.refId > 0) {
                            e.current = current.get(e.refId);
                            if (e.rarity == null) {
                                e.rarity = e.current;
                            }
                        }
                    }
                    if (d.mode() == Draft.Mode.RECLASSIFY) {
                        d.entries().removeIf(e -> e.refId > 0 && e.current == null);
                    }
                    d.step(Draft.Step.REVIEW);
                    persist(d);
                    out.complete(d);
                });
            } catch (RuntimeException | LinkageError ex) {
                plugin.main().execute(() -> out.completeExceptionally(ex));
            }
        };
        if (async() && plugin.isEnabled()) {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, work);
        } else {
            work.run();
        }
        return out;
    }

    private boolean async() {
        return plugin.configs().rarity().getBoolean("analyse-async", true);
    }

    /**
     * A staff choice. Choosing the suggestion again is the same as "reset"; anything else is marked as changed by
     * staff (and remembered for this exact item once the draft is saved).
     */
    public void choose(Draft d, Draft.Entry e, Rarity r) {
        if (d.mode() == Draft.Mode.ADD && r == e.suggested) {
            e.rarity = null;
            e.manual = false;
        } else {
            e.rarity = r;
            e.manual = r != e.suggested;
        }
        persist(d);
    }

    /** RECLASSIFY: every item takes its suggestion (nothing is saved until confirmed). */
    public void acceptSuggestions(Draft d) {
        for (Draft.Entry e : d.entries()) {
            if (e.suggested != null) {
                e.rarity = d.mode() == Draft.Mode.ADD ? null : e.suggested;
                e.manual = false;
            }
        }
        persist(d);
    }

    /** Back to the automatic suggestion. */
    public void reset(Draft d, Draft.Entry e) {
        e.manual = false;
        e.rarity = d.mode() == Draft.Mode.RECLASSIFY ? e.suggested : null;
        persist(d);
    }

    // ---------------------------------------------------------------- prices

    /** The price (shop) or starting bid (auction) an entry is saved with: its own, or the rarity's default. */
    public long price(Catalogue cat, Draft.Entry e) {
        if (e.price >= 0) {
            return e.price;
        }
        return defaultPrice(cat, e.effective());
    }

    public long defaultPrice(Catalogue cat, Rarity r) {
        String path = (cat.auction() ? "auction-start." : "shop.") + r.name().toLowerCase(Locale.ROOT);
        long[] fallback = cat.auction() ? new long[] {100, 300, 800, 2000, 5000, 12000} : new long[] {50, 150, 400, 1000, 2500, 6000};
        long v = prices == null ? fallback[r.ordinal()] : prices.getLong(path, fallback[r.ordinal()]);
        return Math.max(cat.auction() ? 1 : 0, Math.min(v, ShopItem.MAX_PRICE));
    }

    /** The minimum raise of an auction entry: its own, or a percentage of its starting bid. */
    public long increment(Draft.Entry e, long start) {
        if (e.increment > 0) {
            return e.increment;
        }
        int pct = prices == null ? 10 : prices.getInt("auction-raise-percent", 10);
        return Math.max(1, start * Math.max(1, pct) / 100);
    }

    // ---------------------------------------------------------------- saving

    /**
     * Saves the draft: ADD puts every entry (except duplicates staff did not keep) into the catalogue; RECLASSIFY
     * changes the rarities that differ. One transaction with the removal of the draft and the remembered rarities;
     * on failure nothing changes and the draft is kept. Completes on the main thread.
     */
    public CompletableFuture<SaveResult> save(Draft d) {
        Catalogue cat = catalogue(d.catalogue());
        List<Draft.Entry> add = new ArrayList<>();
        Map<Integer, Rarity> changes = new HashMap<>();
        Map<String, Object[]> remember = new HashMap<>();
        int skipped = 0;
        for (Draft.Entry e : d.entries()) {
            if (d.mode() == Draft.Mode.ADD) {
                if (e.skipped()) {
                    skipped++;
                    continue;
                }
                add.add(e);
            } else if (e.current != null && e.effective() != e.current) {
                changes.put(e.refId, e.effective());
            }
            if (e.manual && !e.fingerprint.isEmpty()) {
                remember.put(e.fingerprint, new Object[] {e.effective(), materialOf(e)});
            }
        }
        long now = plugin.time().now();
        int skippedFinal = skipped;
        CompletableFuture<SaveResult> out = new CompletableFuture<>();
        plugin.database().submit(c -> {
            Runnable after = d.mode() == Draft.Mode.ADD ? cat.insert(c, add, this, now) : cat.setRarities(c, changes, now);
            for (Map.Entry<String, Object[]> m : remember.entrySet()) {
                DraftStore.remember(c, m.getKey(), (Rarity) m.getValue()[0], (String) m.getValue()[1], now);
            }
            DraftStore.delete(c, d.owner(), d.catalogue());
            return after;
        }).whenComplete((after, error) -> plugin.main().execute(() -> {
            if (error != null) {
                failures++;
                plugin.getLogger().log(Level.WARNING, "Item manager: saving " + d.size() + " items into " + cat.id() + " failed; nothing was"
                        + " saved and the draft is kept", error);
                out.complete(new SaveResult(0, 0, 0, rootMessage(error)));
                return;
            }
            after.run();
            for (Map.Entry<String, Object[]> m : remember.entrySet()) {
                memory.put(m.getKey(), (Rarity) m.getValue()[0]);
            }
            drafts.remove(key(d.owner(), d.catalogue()));
            imported += add.size();
            plugin.getLogger().info("Item manager: " + (d.mode() == Draft.Mode.ADD ? add.size() + " items added to " : changes.size()
                    + " rarities changed in ") + cat.id() + " by " + nameOf(d.owner()) + (skippedFinal > 0 ? " (" + skippedFinal + " duplicates skipped)" : ""));
            out.complete(new SaveResult(add.size(), skippedFinal, changes.size(), null));
        }));
        return out;
    }

    private String materialOf(Draft.Entry e) {
        return materialOf(e.data);
    }

    private String materialOf(byte[] data) {
        try {
            return plugin.shop().decode(data).getType().name();
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private static String nameOf(UUID id) {
        var p = Bukkit.getOfflinePlayer(id);
        return p.getName() == null ? id.toString() : p.getName();
    }

    private static String rootMessage(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null) {
            c = c.getCause();
        }
        return c.getMessage() == null ? c.getClass().getSimpleName() : c.getMessage();
    }

    /**
     * Changes the rarity of one saved item right away (the quick edit in the saved-item categories). Staff chose it,
     * so it is remembered for this exact item. Completes on the main thread with null or an error.
     */
    public CompletableFuture<String> setSavedRarity(String catalogueId, Catalogue.Saved item, Rarity r) {
        Catalogue cat = catalogue(catalogueId);
        String fp = fingerprintOf(item.data());
        String material = materialOf(item.data());
        long now = plugin.time().now();
        CompletableFuture<String> out = new CompletableFuture<>();
        plugin.database().submit(c -> {
            Runnable after = cat.setRarities(c, Map.of(item.id(), r), now);
            DraftStore.remember(c, fp, r, material, now);
            return after;
        }).whenComplete((after, error) -> plugin.main().execute(() -> {
            if (error != null) {
                plugin.getLogger().log(Level.WARNING, "Item manager: changing the rarity of " + cat.id() + " item #" + item.id() + " failed", error);
                out.complete(rootMessage(error));
                return;
            }
            after.run();
            memory.put(fp, r);
            out.complete(null);
        }));
        return out;
    }

    /** Forgets every remembered rarity (rarity.yml rules and points decide again). */
    public CompletableFuture<Integer> forget() {
        return plugin.database().submit(DraftStore::forget).thenApply(n -> {
            memory.clear();
            return n;
        });
    }

    public String diagnostics() {
        return "Item manager: " + drafts.size() + " unfinished drafts, " + memory.size() + " remembered rarities, " + imported
                + " items imported since start, " + failures + " failed saves; " + classifier.settings().rules().size() + " rules";
    }
}
