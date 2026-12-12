package com.cuffcl.blackmarket.map;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Test double for the live map. */
public final class MapServiceFake {
    private MapServiceFake() {
    }

    /** An in-memory map: layer key -> world -> markers. */
    public static final class Hook implements MapHook {
        public final Map<String, Map<String, List<MarkerSpec>>> layers = new HashMap<>();
        public final List<String> log = new ArrayList<>();
        public boolean fail;
        public boolean worldOnMap = true;
        /** Players left out of the public player list (by anybody). */
        public final Set<UUID> hiddenPlayers = new HashSet<>();

        @Override
        public boolean hidePlayer(UUID player) {
            return hiddenPlayers.add(player);
        }

        @Override
        public void showPlayer(UUID player) {
            hiddenPlayers.remove(player);
        }

        @Override
        public String describe() {
            return "fake map";
        }

        @Override
        public boolean worldEnabled(String world) {
            return worldOnMap;
        }

        @Override
        public void publish(String world, LayerSpec layer, List<MarkerSpec> markers) {
            if (fail) {
                throw new IllegalStateException("map plugin exploded");
            }
            log.add("publish " + layer.key() + " " + markers.size());
            Map<String, List<MarkerSpec>> worlds = new HashMap<>();
            worlds.put(world, List.copyOf(markers));
            layers.put(layer.key(), worlds);
        }

        @Override
        public void remove(String layerKey) {
            if (fail) {
                throw new IllegalStateException("map plugin exploded");
            }
            log.add("remove " + layerKey);
            layers.remove(layerKey);
        }

        @Override
        public List<MarkerSpec> registered(String layerKey) {
            List<MarkerSpec> all = new ArrayList<>();
            layers.getOrDefault(layerKey, Map.of()).values().forEach(all::addAll);
            return all;
        }
    }
}
