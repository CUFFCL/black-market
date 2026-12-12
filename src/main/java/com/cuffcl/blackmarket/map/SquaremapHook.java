package com.cuffcl.blackmarket.map;

import java.awt.Color;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;
import xyz.jpenilla.squaremap.api.BukkitAdapter;
import xyz.jpenilla.squaremap.api.Key;
import xyz.jpenilla.squaremap.api.LayerProvider;
import xyz.jpenilla.squaremap.api.MapWorld;
import xyz.jpenilla.squaremap.api.PlayerManager;
import xyz.jpenilla.squaremap.api.Point;
import xyz.jpenilla.squaremap.api.SimpleLayerProvider;
import xyz.jpenilla.squaremap.api.Squaremap;
import xyz.jpenilla.squaremap.api.SquaremapProvider;
import xyz.jpenilla.squaremap.api.marker.Circle;
import xyz.jpenilla.squaremap.api.marker.Marker;
import xyz.jpenilla.squaremap.api.marker.MarkerOptions;

/**
 * squaremap implementation, using only its public API (layers and markers). The web frontend and the
 * player markers are not touched. This class is only loaded when squaremap is installed.
 */
public final class SquaremapHook implements MapHook {

    private Squaremap api() {
        return SquaremapProvider.get();
    }

    @Override
    public String describe() {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("squaremap");
        return "squaremap " + (plugin == null ? "?" : plugin.getPluginMeta().getVersion());
    }

    private MapWorld mapWorld(String world) {
        World w = Bukkit.getWorld(world);
        if (w == null) {
            return null;
        }
        return api().getWorldIfEnabled(BukkitAdapter.worldIdentifier(w)).orElse(null);
    }

    @Override
    public boolean hidePlayer(UUID player) {
        PlayerManager players = api().playerManager();
        if (players.hidden(player)) {
            return false;
        }
        players.hide(player, false);
        return true;
    }

    @Override
    public void showPlayer(UUID player) {
        api().playerManager().show(player, false);
    }

    @Override
    public boolean worldEnabled(String world) {
        return mapWorld(world) != null;
    }

    @Override
    public void publish(String world, LayerSpec spec, List<MarkerSpec> markers) {
        Key layerKey = Key.of(spec.key());
        MapWorld target = mapWorld(world);
        for (MapWorld other : api().mapWorlds()) {
            if (target == null || !other.identifier().equals(target.identifier())) {
                if (other.layerRegistry().hasEntry(layerKey)) {
                    other.layerRegistry().unregister(layerKey);
                }
            }
        }
        if (target == null) {
            return;
        }
        SimpleLayerProvider layer = null;
        if (target.layerRegistry().hasEntry(layerKey)) {
            LayerProvider existing = target.layerRegistry().get(layerKey);
            if (existing instanceof SimpleLayerProvider simple && simple.getLabel().equals(spec.label())
                    && simple.showControls() == spec.showControls() && simple.defaultHidden() == spec.defaultHidden()
                    && simple.layerPriority() == spec.priority() && simple.zIndex() == spec.zIndex()) {
                layer = simple;
            } else {
                target.layerRegistry().unregister(layerKey);
            }
        }
        if (layer == null) {
            layer = SimpleLayerProvider.builder(spec.label()).showControls(spec.showControls())
                    .defaultHidden(spec.defaultHidden()).layerPriority(spec.priority()).zIndex(spec.zIndex()).build();
            target.layerRegistry().register(layerKey, layer);
        }
        layer.clearMarkers();
        for (MarkerSpec m : markers) {
            Circle circle = Marker.circle(Point.of(m.x(), m.z()), m.radius());
            MarkerOptions.Builder options = MarkerOptions.builder()
                    .stroke(m.strokeWeight() > 0).strokeColor(new Color(m.strokeRgb())).strokeWeight(Math.max(1, m.strokeWeight()))
                    .strokeOpacity(m.strokeOpacity())
                    .fill(m.fill()).fillColor(new Color(m.fillRgb())).fillOpacity(m.fillOpacity());
            if (m.hoverHtml() != null) {
                options.hoverTooltip(m.hoverHtml());
            }
            if (m.clickHtml() != null) {
                options.clickTooltip(m.clickHtml());
            }
            circle.markerOptions(options);
            layer.addMarker(Key.of(m.key()), circle);
        }
    }

    @Override
    public void remove(String key) {
        Key layerKey = Key.of(key);
        for (MapWorld world : api().mapWorlds()) {
            if (world.layerRegistry().hasEntry(layerKey)) {
                LayerProvider existing = world.layerRegistry().get(layerKey);
                if (existing instanceof SimpleLayerProvider simple) {
                    simple.clearMarkers();
                }
                world.layerRegistry().unregister(layerKey);
            }
        }
    }

    @Override
    public List<MarkerSpec> registered(String key) {
        Key layerKey = Key.of(key);
        List<MarkerSpec> out = new ArrayList<>();
        for (MapWorld world : api().mapWorlds()) {
            if (!world.layerRegistry().hasEntry(layerKey)) {
                continue;
            }
            LayerProvider provider = world.layerRegistry().get(layerKey);
            if (provider instanceof SimpleLayerProvider simple) {
                simple.registeredMarkers().forEach((k, marker) -> {
                    if (marker instanceof Circle c) {
                        MarkerOptions o = c.markerOptions();
                        out.add(new MarkerSpec(k.getKey(), c.center().x(), c.center().z(), c.radius(), o.fill(),
                                o.fillColor() == null ? 0 : o.fillColor().getRGB() & 0xFFFFFF, o.fillOpacity(),
                                o.strokeColor() == null ? 0 : o.strokeColor().getRGB() & 0xFFFFFF, o.strokeOpacity(),
                                o.strokeWeight(), o.hoverTooltip(), o.clickTooltip()));
                    }
                });
            }
        }
        return out;
    }
}
