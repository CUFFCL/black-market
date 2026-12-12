package com.cuffcl.blackmarket.map;

import java.util.List;
import java.util.UUID;

/**
 * The only door to the live map. The squaremap implementation lives in its own class, so the rest of
 * the plugin never loads squaremap classes and keeps working without it.
 */
public interface MapHook {

    record LayerSpec(String key, String label, boolean showControls, boolean defaultHidden, int priority, int zIndex) {
    }

    /** A circle to draw. Everything in here ends up in the public map data. */
    record MarkerSpec(String key, double x, double z, double radius, boolean fill, int fillRgb, double fillOpacity,
                      int strokeRgb, double strokeOpacity, int strokeWeight, String hoverHtml, String clickHtml) {
    }

    /** Name and version of the map plugin. */
    String describe();

    boolean worldEnabled(String world);

    /** Makes the layer contain exactly these markers in that world, and removes it from all other worlds. */
    void publish(String world, LayerSpec layer, List<MarkerSpec> markers);

    /** Removes the layer and all its markers from every world. */
    void remove(String layerKey);

    /** What is registered on the map right now for this layer, across all worlds (for checks and diagnostics). */
    List<MarkerSpec> registered(String layerKey);

    /**
     * Leaves a player out of the public player list until {@link #showPlayer} (not stored: a restart forgets it).
     * False when the player is already hidden by somebody else (then they are left exactly as they are).
     */
    default boolean hidePlayer(UUID player) {
        return false;
    }

    /** Lists a player hidden by {@link #hidePlayer} again. */
    default void showPlayer(UUID player) {
    }
}
