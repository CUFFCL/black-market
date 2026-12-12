package com.cuffcl.blackmarket.auction;

import com.cuffcl.blackmarket.BlackMarketPlugin;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.util.Futures;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.bukkit.inventory.ItemStack;

/**
 * The items staff put up for auction. The database is the source; {@link #cached()} is a copy kept current by every
 * change made through the plugin, for the scheduler and the menus on the server thread.
 */
public final class AuctionItems {

    private final BlackMarketPlugin plugin;
    private List<AuctionStore.Item> cached = List.of();

    AuctionItems(BlackMarketPlugin plugin) {
        this.plugin = plugin;
    }

    public List<AuctionStore.Item> cached() {
        return cached;
    }

    long enabledCount() {
        return cached.stream().filter(AuctionStore.Item::enabled).count();
    }

    /** Reads the items again; completes on the server thread. */
    public CompletableFuture<List<AuctionStore.Item>> refresh() {
        return Futures.on(plugin.main(), plugin.database().submit(AuctionStore::items)).thenApply(list -> {
            cached = List.copyOf(list);
            return list;
        });
    }

    public CompletableFuture<AuctionStore.Item> add(ItemStack stack, ShopItem.Rarity rarity, long start, long increment) {
        byte[] data = plugin.shop().encode(stack.clone());
        long now = plugin.time().now();
        return Futures.on(plugin.main(), plugin.database().submit(c -> AuctionStore.addItem(c, data, rarity, start, increment, now)))
                .thenCompose(item -> refresh().thenApply(list -> item));
    }

    public CompletableFuture<Void> update(AuctionStore.Item item) {
        long now = plugin.time().now();
        return Futures.on(plugin.main(), plugin.database().submit(c -> {
            AuctionStore.updateItem(c, item, now);
            return (Void) null;
        })).thenCompose(v -> refresh().thenApply(list -> (Void) null));
    }

    public CompletableFuture<Boolean> delete(int id) {
        return Futures.on(plugin.main(), plugin.database().submit(c -> AuctionStore.deleteItem(c, id)))
                .thenCompose(ok -> refresh().thenApply(list -> ok));
    }
}
