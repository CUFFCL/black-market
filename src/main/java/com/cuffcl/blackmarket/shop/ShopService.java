package com.cuffcl.blackmarket.shop;

import com.cuffcl.blackmarket.economy.DirtyMoneyService;
import com.cuffcl.blackmarket.economy.TxType;
import com.cuffcl.blackmarket.shop.PurchaseStore.Outcome;
import com.cuffcl.blackmarket.shop.PurchaseStore.Pending;
import com.cuffcl.blackmarket.shop.PurchaseStore.Status;
import com.cuffcl.blackmarket.storage.Database;
import com.cuffcl.blackmarket.tier.MarketTier;
import com.cuffcl.blackmarket.util.Futures;
import com.cuffcl.blackmarket.util.TimeSource;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.persistence.PersistentDataType;

/**
 * Shop catalogue, the stock of the running event, and purchases. Main thread only; database work is
 * handed to the database thread and the results come back on the main thread.
 */
public final class ShopService {

    /** Result of a purchase attempt as the player sees it. */
    public enum Result {
        BOUGHT, BOUGHT_PENDING, BUSY, CLOSED, CHANGED, SOLD_OUT, LIMIT, INSUFFICIENT, INVENTORY_FULL, ERROR
    }

    public record Selection(String rotationName, List<ShopItem> items) {
    }

    /** Called after a purchase was charged and recorded. */
    public interface PurchaseListener {
        void purchased(Player player, ShopItem item, String purchaseId, long price);
    }

    private final Logger log;
    private final Database database;
    private final Executor main;
    private final TimeSource time;
    private final ItemCodec codec;
    private final DirtyMoneyService money;
    private final Supplier<YamlConfiguration> config;
    private final NamespacedKey deliveredKey;
    private final Map<Integer, ShopItem> catalogue = new LinkedHashMap<>();
    private final Map<Integer, ItemStack> decoded = new HashMap<>();
    private final Set<UUID> busy = new HashSet<>();
    private String eventId;
    private List<Integer> rotation = List.of();
    private Map<Integer, Integer> remaining = new HashMap<>();
    private Map<UUID, Map<Integer, Integer>> bought = new HashMap<>();
    private Runnable changeListener = () -> { };
    private PurchaseListener purchaseListener = (p, i, id, price) -> { };
    private Predicate<Player> deliveryGate = p -> true;
    private int rotationCounter;
    private long purchases;
    private long refused;

    public ShopService(Logger log, Database database, Executor main, TimeSource time, ItemCodec codec, DirtyMoneyService money,
                       Supplier<YamlConfiguration> config, NamespacedKey deliveredKey) {
        this.log = log;
        this.database = database;
        this.main = main;
        this.time = time;
        this.codec = codec;
        this.money = money;
        this.config = config;
        this.deliveredKey = deliveredKey;
    }

    public void onChange(Runnable listener) {
        this.changeListener = listener;
    }

    public void onPurchase(PurchaseListener listener) {
        this.purchaseListener = listener;
    }

    // ---------------------------------------------------------------- catalogue

    /** Blocking; startup only. */
    public void loadCatalogue() {
        catalogue.clear();
        decoded.clear();
        for (ShopItem item : database.sync(ShopStore::all)) {
            catalogue.put(item.id(), item);
        }
    }

    public List<ShopItem> catalogue() {
        List<ShopItem> list = new ArrayList<>(catalogue.values());
        list.sort(Comparator.comparingInt(ShopItem::position).thenComparingInt(ShopItem::id));
        return list;
    }

    /**
     * Takes items that were saved elsewhere in one transaction (the item manager) into the catalogue. The running
     * event's stock is not changed.
     */
    public void adopt(List<ShopItem> saved) {
        for (ShopItem item : saved) {
            ShopItem old = catalogue.put(item.id(), item);
            if (old == null || !Arrays.equals(old.data(), item.data())) {
                decoded.remove(item.id());
            }
        }
        if (!saved.isEmpty()) {
            changeListener.run();
        }
    }

    public ShopItem item(int id) {
        return catalogue.get(id);
    }

    /** A fresh copy of the real item, exactly as staff added it. Null when the stored data cannot be read. */
    public ItemStack stack(ShopItem item) {
        ItemStack cached = decoded.get(item.id());
        if (cached == null) {
            try {
                cached = codec.decode(item.data());
            } catch (RuntimeException e) {
                log.log(Level.WARNING, "Shop item " + item.id() + " could not be read and is skipped", e);
                return null;
            }
            decoded.put(item.id(), cached);
        }
        return cached.clone();
    }

    /** Adds an exact copy of the item to the catalogue. Saved immediately. */
    public CompletableFuture<ShopItem> add(ItemStack stack, long price) {
        byte[] data = codec.encode(stack.clone());
        int position = catalogue.values().stream().mapToInt(ShopItem::position).max().orElse(0) + 1;
        ShopItem draft = new ShopItem(0, data, price, 1, -1, ShopItem.Rarity.COMMON, "general", true, false, 10, Set.of(), position);
        long now = time.now();
        return Futures.on(main, database.submit(c -> ShopStore.insert(c, draft, now))).thenApply(saved -> {
            catalogue.put(saved.id(), saved);
            changeListener.run();
            return saved;
        });
    }

    /** Saves a changed item immediately. The running event's remaining stock is not changed. */
    public CompletableFuture<ShopItem> update(ShopItem item) {
        long now = time.now();
        return Futures.on(main, database.submit(c -> {
            ShopStore.update(c, item, now);
            return item;
        })).thenApply(saved -> {
            ShopItem old = catalogue.put(saved.id(), saved);
            if (old == null || !Arrays.equals(old.data(), saved.data())) {
                decoded.remove(saved.id());
            }
            changeListener.run();
            return saved;
        });
    }

    public CompletableFuture<Void> delete(int id) {
        return Futures.on(main, database.submit(c -> {
            ShopStore.delete(c, id);
            return (Void) null;
        })).thenApply(v -> {
            catalogue.remove(id);
            decoded.remove(id);
            List<Integer> updated = new ArrayList<>(rotation);
            updated.remove(Integer.valueOf(id));
            rotation = updated;
            changeListener.run();
            return v;
        });
    }

    public byte[] encode(ItemStack stack) {
        return codec.encode(stack);
    }

    public ItemStack decode(byte[] data) {
        return codec.decode(data);
    }

    /**
     * Where items may be handed over. Items wait (they stay PENDING) while the gate says no, for example
     * while a player is in the auction world, whose inventory may belong to another inventory group.
     */
    public void deliveryGate(Predicate<Player> gate) {
        this.deliveryGate = gate;
    }

    // ---------------------------------------------------------------- rotations

    public List<String> rotationNames() {
        List<String> names = config.get().getStringList("rotation.names");
        return names.isEmpty() ? List.of("default") : names;
    }

    /** Picks the rotation and the items for a new event. */
    public Selection select(Random random) {
        return select(random, null);
    }

    /** The rotation a tier would use next, without moving the cycle. */
    public String rotationFor(MarketTier tier) {
        if (tier != null && !tier.rotation().isEmpty()) {
            return tier.rotation();
        }
        List<String> names = rotationNames();
        return names.get(Math.floorMod(rotationCounter, names.size()));
    }

    /** Whether the catalogue can keep a tier's promise (its guaranteed item exists in its rotation). */
    public boolean canOffer(MarketTier tier) {
        if (tier.required() == null) {
            return true;
        }
        if (!tier.rotation().isEmpty() || !"RANDOM".equalsIgnoreCase(config.get().getString("rotation.order", "SEQUENTIAL"))) {
            return RotationSelector.canGuarantee(catalogue(), rotationFor(tier), tier.minRarity(), tier.required());
        }
        // a random rotation: only offer the tier when every rotation could keep the promise
        for (String name : rotationNames()) {
            if (!RotationSelector.canGuarantee(catalogue(), name, tier.minRarity(), tier.required())) {
                return false;
            }
        }
        return true;
    }

    /** Picks the rotation and the items for a new event of a tier (null = no tier rules). */
    public Selection select(Random random, MarketTier tier) {
        YamlConfiguration c = config.get();
        List<String> names = rotationNames();
        String name;
        if (tier != null && !tier.rotation().isEmpty()) {
            name = tier.rotation();
        } else {
            name = "RANDOM".equalsIgnoreCase(c.getString("rotation.order", "SEQUENTIAL"))
                    ? names.get(random.nextInt(names.size())) : names.get(Math.floorMod(rotationCounter++, names.size()));
        }
        int slots = Math.max(1, Math.min(c.getInt("rotation.slots", 14), 28 * 5));
        List<ShopItem> items = tier == null
                ? RotationSelector.select(catalogue(), name, slots, c.getInt("rotation.featured-slots", 3), random)
                : RotationSelector.select(catalogue(), name, slots, c.getInt("rotation.featured-slots", 3), tier.minRarity(), tier.required(),
                        random);
        return new Selection(name, items);
    }

    /** Continue the named-rotation cycle where it stopped before a restart. */
    public void rotationCounter(int value) {
        this.rotationCounter = value;
    }

    public int rotationCounter() {
        return rotationCounter;
    }

    // ---------------------------------------------------------------- event stock

    /** Opens the shop for a new event whose stock rows were just created. */
    public void open(String eventId, List<ShopItem> items) {
        this.eventId = eventId;
        this.rotation = new ArrayList<>(items.stream().map(ShopItem::id).toList());
        this.remaining = new HashMap<>();
        for (ShopItem item : items) {
            remaining.put(item.id(), item.stock());
        }
        this.bought = new HashMap<>();
        changeListener.run();
    }

    /** Reopens the shop of an event that survived a restart. Blocking; startup only. */
    public void restore(String eventId, List<Integer> rotation) {
        this.eventId = eventId;
        this.rotation = new ArrayList<>(rotation);
        this.remaining = new HashMap<>(database.sync(c -> ShopStore.stock(c, eventId)));
        this.bought = new HashMap<>(database.sync(c -> ShopStore.bought(c, eventId)));
    }

    public void close() {
        this.eventId = null;
        this.rotation = List.of();
        this.remaining = new HashMap<>();
        this.bought = new HashMap<>();
        changeListener.run();
    }

    public boolean isOpen() {
        return eventId != null;
    }

    /** Items on sale right now, in display order. */
    public List<ShopItem> onSale() {
        List<ShopItem> list = new ArrayList<>();
        for (Integer id : rotation) {
            ShopItem item = catalogue.get(id);
            if (item != null && item.enabled()) {
                list.add(item);
            }
        }
        return list;
    }

    /** Remaining units in this event: -1 unlimited, 0 sold out. */
    public int remaining(int itemId) {
        return remaining.getOrDefault(itemId, 0);
    }

    public int boughtBy(UUID player, int itemId) {
        Map<Integer, Integer> map = bought.get(player);
        return map == null ? 0 : map.getOrDefault(itemId, 0);
    }

    public long purchases() {
        return purchases;
    }

    public long refused() {
        return refused;
    }

    // ---------------------------------------------------------------- purchases

    /**
     * Buys one unit for the player. The price the player saw must still be the current price. Only one
     * purchase per player runs at a time, so clicking fast can never buy twice.
     */
    public CompletableFuture<Result> purchase(Player player, int itemId, long expectedPrice) {
        UUID uuid = player.getUniqueId();
        String event = eventId;
        ShopItem item = catalogue.get(itemId);
        if (event == null || item == null || !item.enabled() || !rotation.contains(itemId)) {
            return done(Result.CLOSED);
        }
        if (busy.contains(uuid)) {
            return done(Result.BUSY);
        }
        if (item.price() != expectedPrice) {
            return done(Result.CHANGED);
        }
        ItemStack stack = stack(item);
        if (stack == null) {
            return done(Result.ERROR);
        }
        // early answers from the display cache; the database decides for real below
        if (remaining(itemId) == 0) {
            return done(Result.SOLD_OUT);
        }
        if (item.playerLimit() > 0 && boughtBy(uuid, itemId) >= item.playerLimit()) {
            return done(Result.LIMIT);
        }
        if (!fits(player.getInventory(), stack)) {
            return done(Result.INVENTORY_FULL);
        }
        busy.add(uuid);
        String purchaseId = UUID.randomUUID().toString();
        long now = time.now();
        CompletableFuture<Result> out = new CompletableFuture<>();
        database.submit(c -> PurchaseStore.commit(c, purchaseId, event, itemId, uuid, expectedPrice, now))
                .whenComplete((outcome, error) -> main.execute(() -> {
                    busy.remove(uuid);
                    if (error != null) {
                        log.log(Level.SEVERE, "Purchase failed for " + player.getName() + "; nothing was charged", error);
                        out.complete(Result.ERROR);
                        return;
                    }
                    out.complete(afterCommit(player, item, purchaseId, event, outcome));
                }));
        return out;
    }

    private Result afterCommit(Player player, ShopItem item, String purchaseId, String event, Outcome outcome) {
        if (!outcome.ok()) {
            refused++;
            if (outcome.status() == Status.SOLD_OUT && event.equals(eventId)) {
                remaining.put(item.id(), 0);
                changeListener.run();
            }
            return switch (outcome.status()) {
                case SOLD_OUT -> Result.SOLD_OUT;
                case LIMIT -> Result.LIMIT;
                case INSUFFICIENT -> Result.INSUFFICIENT;
                case CHANGED -> Result.CHANGED;
                case CLOSED -> Result.CLOSED;
                default -> Result.ERROR;
            };
        }
        purchases++;
        if (event.equals(eventId)) {
            remaining.put(item.id(), outcome.remaining());
            bought.computeIfAbsent(player.getUniqueId(), k -> new HashMap<>()).put(item.id(), outcome.bought());
        }
        money.applied(player.getUniqueId(), outcome.money(), TxType.PURCHASE, "shop");
        boolean delivered = player.isOnline() && deliveryGate.test(player) && deliver(player, new Pending(purchaseId, event, item.id(), player.getUniqueId(),
                item.price(), item.data(), time.now()));
        try {
            purchaseListener.purchased(player, item, purchaseId, item.price());
        } catch (RuntimeException e) {
            log.log(Level.WARNING, "Purchase listener failed", e);
        }
        changeListener.run();
        return delivered ? Result.BOUGHT : Result.BOUGHT_PENDING;
    }

    /**
     * Hands over a paid item exactly once. The purchase id is written into the player's own saved data
     * together with the item, so after a crash the server can tell whether the item already arrived.
     */
    private boolean deliver(Player player, Pending purchase) {
        if (hasMarker(player, purchase.id())) {
            markDelivered(purchase.id());
            return true;
        }
        ItemStack stack;
        try {
            stack = codec.decode(purchase.item());
        } catch (RuntimeException e) {
            log.log(Level.SEVERE, "Purchase " + purchase.id() + " holds an unreadable item; it stays pending", e);
            return false;
        }
        if (!fits(player.getInventory(), stack)) {
            return false;
        }
        Map<Integer, ItemStack> left = player.getInventory().addItem(stack);
        if (!left.isEmpty()) {
            // cannot happen after fits(); never lose a paid item
            for (ItemStack rest : left.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), rest);
            }
        }
        addMarker(player, purchase.id());
        markDelivered(purchase.id());
        return true;
    }

    private void markDelivered(String purchaseId) {
        long now = time.now();
        database.submit(c -> PurchaseStore.delivered(c, purchaseId, now)).exceptionally(e -> {
            log.log(Level.WARNING, "Could not mark purchase " + purchaseId + " as delivered; it will be reconciled on next join", e);
            return false;
        });
    }

    /** Delivers purchases that are still waiting (after a restart, or when the inventory was full). */
    public CompletableFuture<int[]> deliverPending(Player player) {
        UUID uuid = player.getUniqueId();
        CompletableFuture<int[]> out = new CompletableFuture<>();
        database.submit(c -> PurchaseStore.pending(c, uuid)).whenComplete((list, error) -> main.execute(() -> {
            if (error != null || !player.isOnline()) {
                out.complete(new int[] {0, 0});
                return;
            }
            if (!deliveryGate.test(player)) {
                out.complete(new int[] {0, list.size()});
                return;
            }
            int delivered = 0;
            int waiting = 0;
            for (Pending pending : list) {
                if (deliver(player, pending)) {
                    delivered++;
                } else {
                    waiting++;
                }
            }
            out.complete(new int[] {delivered, waiting});
        }));
        return out;
    }

    private boolean hasMarker(Player player, String purchaseId) {
        String value = player.getPersistentDataContainer().get(deliveredKey, PersistentDataType.STRING);
        return value != null && Arrays.asList(value.split(",")).contains(purchaseId);
    }

    private void addMarker(Player player, String purchaseId) {
        String value = player.getPersistentDataContainer().get(deliveredKey, PersistentDataType.STRING);
        List<String> ids = new ArrayList<>();
        if (value != null && !value.isEmpty()) {
            ids.addAll(Arrays.asList(value.split(",")));
        }
        ids.add(purchaseId);
        while (ids.size() > 24) {
            ids.remove(0);
        }
        player.getPersistentDataContainer().set(deliveredKey, PersistentDataType.STRING, String.join(",", ids));
    }

    /** Whether the whole stack fits into the player's main inventory. */
    public static boolean fits(PlayerInventory inventory, ItemStack stack) {
        int need = stack.getAmount();
        int max = stack.getMaxStackSize();
        for (ItemStack slot : inventory.getStorageContents()) {
            if (slot == null || slot.getType().isAir()) {
                need -= max;
            } else if (slot.isSimilar(stack)) {
                need -= Math.max(0, max - slot.getAmount());
            }
            if (need <= 0) {
                return true;
            }
        }
        return need <= 0;
    }

    private static CompletableFuture<Result> done(Result result) {
        return CompletableFuture.completedFuture(result);
    }

}
