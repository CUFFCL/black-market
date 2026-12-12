package com.cuffcl.blackmarket;

import com.cuffcl.blackmarket.market.EventStore;
import com.cuffcl.blackmarket.market.MarketEvent;
import com.cuffcl.blackmarket.shop.ShopItem;
import com.cuffcl.blackmarket.shop.ShopStore;
import com.cuffcl.blackmarket.storage.Database;
import com.cuffcl.blackmarket.zone.ZonePlan;
import com.cuffcl.blackmarket.zone.ZonePlanner;
import com.cuffcl.blackmarket.zone.ZoneStage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Random;
import java.util.Set;

/** A real SQLite database in a temporary folder, plus small builders for test data. */
public final class TestDb implements AutoCloseable {
    public final Path file;
    public Database db;

    public TestDb() {
        try {
            this.file = Files.createTempDirectory("blackmarket-test").resolve("test.db");
            this.db = Database.open(file);
        } catch (IOException | SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Closes and opens the same file again, like a server restart. */
    public void reopen() {
        db.close();
        try {
            db = Database.open(file);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void close() {
        db.close();
    }

    public static ShopItem item(long price, int stock, int limit) {
        return new ShopItem(0, new byte[] {1, 2, 3, 4}, price, stock, limit, ShopItem.Rarity.COMMON, "general", true, false, 10,
                Set.of(), 0);
    }

    public ShopItem insert(ShopItem item) {
        return db.sync(c -> ShopStore.insert(c, item, 1));
    }

    public static MarketEvent event(String id, List<Integer> rotation) {
        ZonePlan plan = ZonePlanner.plan(100.5, 200.5, ZoneStage.defaults(), ZonePlanner.Bounds.NONE, ZonePlanner.Options.DEFAULT,
                new Random(1));
        return new MarketEvent(id, "world", 100, 70, 200, 1000, 1000 + 1_800_000, plan, 0, rotation, "default", List.of("BIOME=plains"), null);
    }

    /** Stores an active event with stock for these items. */
    public MarketEvent openEvent(String id, ShopItem... items) {
        MarketEvent event = event(id, List.of(items).stream().map(ShopItem::id).toList());
        db.sync(c -> {
            EventStore.insert(c, event);
            ShopStore.initStock(c, id, List.of(items));
            return null;
        });
        return event;
    }
}
