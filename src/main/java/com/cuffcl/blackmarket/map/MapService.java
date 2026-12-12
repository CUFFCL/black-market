package com.cuffcl.blackmarket.map;

import com.cuffcl.blackmarket.map.MapHook.LayerSpec;
import com.cuffcl.blackmarket.map.MapHook.MarkerSpec;
import com.cuffcl.blackmarket.zone.Circle;
import com.cuffcl.blackmarket.zone.ZonePlan;
import com.cuffcl.blackmarket.zone.ZonePlanner;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Publishes the search zone to the live map.
 *
 * <p>The map is only touched when something changes: a new event, a new phase, the end of the event,
 * or (rarely) a tooltip refresh. Each publish replaces the layer's content, so there is always exactly
 * one public search circle. Any failure of the map plugin is caught here and never reaches the market.
 */
public final class MapService {
    public static final String HUNT_LAYER = "blackmarket_hunt";
    public static final String PREVIEW_LAYER = "blackmarket_preview";

    /** What the map needs to know about the running event. It does not contain the merchant position. */
    public record ZoneView(String world, ZonePlan plan, int phase, long startedAt, long endsAt, String title, int fillRgb) {
        public ZoneView(String world, ZonePlan plan, int phase, long startedAt, long endsAt) {
            this(world, plan, phase, startedAt, endsAt, null, -1);
        }
    }

    private final Logger log;
    private MapHook hook;
    private MapSettings settings;
    private ZoneView shown;
    private double[] exact;
    private long lastPublish;
    private long lastVerify;
    private long previewUntil;
    private long publishes;
    private String lastError;

    public MapService(Logger log, MapSettings settings) {
        this.log = log;
        this.settings = settings;
    }

    /** Connects the map plugin. A zone that is already being shown is drawn at once. */
    public void attach(MapHook hook, long now) {
        this.hook = hook;
        if (shown != null) {
            publish(now);
        }
    }

    public void detach() {
        this.hook = null;
    }

    public boolean hooked() {
        return hook != null;
    }

    public boolean active() {
        return hook != null && settings.enabled();
    }

    public MapSettings settings() {
        return settings;
    }

    public long publishes() {
        return publishes;
    }

    public String lastError() {
        return lastError;
    }

    public ZoneView shown() {
        return shown;
    }

    public String describe() {
        return hook == null ? "not installed" : safe(hook::describe, "unknown");
    }

    /** Applies new settings; a visible zone is redrawn in the new style, or removed when the map was disabled. */
    public void settings(MapSettings updated, long now) {
        this.settings = updated;
        if (shown != null) {
            if (updated.enabled()) {
                publish(now);
            } else {
                removeLayer(HUNT_LAYER);
            }
        }
    }

    /** Shows the zone of this phase and nothing else. */
    public void show(ZoneView view, long now) {
        this.shown = view;
        publish(now);
    }

    /** Draws the real position. Refused unless the reveal policy allows it right now. */
    public boolean revealExact(double x, double z, boolean discovered, long now) {
        if (shown == null || !settings.reveal().allows(now, shown.endsAt(), settings.revealFinalSeconds(), discovered)) {
            return false;
        }
        if (exact == null) {
            exact = new double[] {x, z};
            publish(now);
        }
        return true;
    }

    /**
     * Whether the live map shows this world to the public (squaremap: the world is enabled). Null when no
     * map plugin is connected or it could not be asked. Read only: the map's configuration is never changed.
     */
    public Boolean publiclyShown(String world) {
        MapHook h = hook;
        if (h == null || world == null || world.isBlank()) {
            return null;
        }
        try {
            return h.worldEnabled(world);
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** Hides a player from the public player list of the map (auction participants). True when this call hid them. */
    public boolean hidePlayer(UUID player) {
        MapHook h = hook;
        if (h == null) {
            return false;
        }
        try {
            return h.hidePlayer(player);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** Lists a player hidden by {@link #hidePlayer} again. */
    public void showPlayer(UUID player) {
        MapHook h = hook;
        if (h == null) {
            return;
        }
        try {
            h.showPlayer(player);
        } catch (RuntimeException | LinkageError e) {
            // the map plugin is gone: nothing is listed anyway
        }
    }

    /** Removes the public zone (event over, plugin disabled). */
    public void clear() {
        shown = null;
        exact = null;
        removeLayer(HUNT_LAYER);
    }

    /** Once a second from the market loop. Cheap: publishes only when a refresh or a repair is due. */
    public void tick(long now) {
        if (previewUntil > 0 && now >= previewUntil) {
            clearPreview();
        }
        if (shown == null || !active()) {
            return;
        }
        int refresh = settings.tooltipRefreshSeconds();
        if (refresh > 0 && now - lastPublish >= refresh * 1000L) {
            publish(now);
            return;
        }
        if (now - lastVerify >= 30_000L) {
            lastVerify = now;
            // repairs the layer if the map plugin dropped it (for example after its own reload)
            int expected = exact == null ? 1 : 2;
            int found = safe(() -> hook.registered(HUNT_LAYER).size(), expected);
            if (found != expected) {
                publish(now);
            }
        }
    }

    /**
     * Draws all stages as outlines around a sample point (the staff member's own position) on a separate
     * layer. It never uses the running event, so it cannot reveal a market.
     */
    public boolean preview(String world, double x, double z, ZonePlanner.Bounds bounds, Random random, long now) {
        if (hook == null) {
            return false;
        }
        try {
            if (!hook.worldEnabled(world)) {
                return false;
            }
            ZonePlan sample = ZonePlanner.plan(x, z, settings.stages(), bounds, settings.plannerOptions(), random);
            List<MarkerSpec> markers = new ArrayList<>();
            for (int i = 0; i < sample.size(); i++) {
                Circle c = sample.zone(i).circle();
                markers.add(ZoneMarkers.preview(c, i, settings, sample.zone(i).startSeconds()));
            }
            hook.publish(world, new LayerSpec(PREVIEW_LAYER, settings.layerLabel() + " (staff preview)", true, false,
                    settings.layerPriority() + 1, settings.zIndex() + 1), markers);
            previewUntil = now + settings.previewSeconds() * 1000L;
            return true;
        } catch (Throwable t) {
            fail("preview", t);
            return false;
        }
    }

    public void clearPreview() {
        previewUntil = 0;
        removeLayer(PREVIEW_LAYER);
    }

    /** Removes everything this plugin ever put on the map. */
    public void shutdown() {
        clear();
        clearPreview();
    }

    /** Markers currently registered for the public layer (empty without a map). */
    public List<MarkerSpec> registered() {
        if (hook == null) {
            return List.of();
        }
        return safe(() -> hook.registered(HUNT_LAYER), List.of());
    }

    private void publish(long now) {
        lastPublish = now;
        lastVerify = now;
        if (!active() || shown == null) {
            return;
        }
        try {
            if (!hook.worldEnabled(shown.world())) {
                lastError = "world '" + shown.world() + "' is not enabled in the map plugin";
                return;
            }
            List<MarkerSpec> markers = new ArrayList<>(2);
            markers.add(ZoneMarkers.zone(shown.plan(), shown.phase(), settings, shown.startedAt(), shown.endsAt(), now, shown.title(),
                    shown.fillRgb()));
            if (exact != null) {
                markers.add(ZoneMarkers.exact(exact[0], exact[1], settings));
            }
            hook.publish(shown.world(), new LayerSpec(HUNT_LAYER, settings.layerLabel(), settings.showControls(),
                    settings.defaultHidden(), settings.layerPriority(), settings.zIndex()), markers);
            publishes++;
            lastError = null;
        } catch (Throwable t) {
            fail("publish", t);
        }
    }

    private void removeLayer(String key) {
        if (hook == null) {
            return;
        }
        try {
            hook.remove(key);
        } catch (Throwable t) {
            fail("remove", t);
        }
    }

    private void fail(String action, Throwable t) {
        lastError = action + ": " + t;
        log.log(Level.WARNING, "Map integration problem (" + action + "); the market itself is not affected", t);
    }

    private interface Call<T> {
        T get() throws Exception;
    }

    private <T> T safe(Call<T> call, T fallback) {
        try {
            return call.get();
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            return fallback;
        }
    }
}
