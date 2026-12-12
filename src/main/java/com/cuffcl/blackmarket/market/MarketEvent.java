package com.cuffcl.blackmarket.market;

import com.cuffcl.blackmarket.zone.ZonePlan;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** One Black Market event. The position is the merchant's real place and is never published. */
public final class MarketEvent {
    private final String id;
    private final String world;
    private final int x;
    private final int y;
    private final int z;
    private final long startedAt;
    private final long endsAt;
    private final ZonePlan plan;
    private int phase;
    private List<Integer> rotation;
    private String rotationName;
    private List<String> clues;
    private UUID discoveredBy;
    private String tier = "normal";
    private boolean staffPlaced;

    public MarketEvent(String id, String world, int x, int y, int z, long startedAt, long endsAt, ZonePlan plan, int phase,
                       List<Integer> rotation, String rotationName, List<String> clues, UUID discoveredBy) {
        this.id = id;
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.startedAt = startedAt;
        this.endsAt = endsAt;
        this.plan = plan;
        this.phase = phase;
        this.rotation = new ArrayList<>(rotation);
        this.rotationName = rotationName;
        this.clues = List.copyOf(clues);
        this.discoveredBy = discoveredBy;
    }

    public String id() {
        return id;
    }

    public String world() {
        return world;
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public int z() {
        return z;
    }

    public long startedAt() {
        return startedAt;
    }

    public long endsAt() {
        return endsAt;
    }

    public ZonePlan plan() {
        return plan;
    }

    public int phase() {
        return phase;
    }

    public void phase(int phase) {
        this.phase = phase;
    }

    public List<Integer> rotation() {
        return rotation;
    }

    public void rotation(List<Integer> rotation) {
        this.rotation = new ArrayList<>(rotation);
    }

    public String rotationName() {
        return rotationName;
    }

    public List<String> clues() {
        return clues;
    }

    public UUID discoveredBy() {
        return discoveredBy;
    }

    public void discoveredBy(UUID discoveredBy) {
        this.discoveredBy = discoveredBy;
    }

    /** The market tier (since 1.0.3); "normal" for older markets. */
    public String tier() {
        return tier;
    }

    public MarketEvent tier(String tier) {
        this.tier = tier == null || tier.isBlank() ? "normal" : tier;
        return this;
    }

    /** Opened by staff at a chosen spot: staff know where it is. */
    public boolean staffPlaced() {
        return staffPlaced;
    }

    public MarketEvent staffPlaced(boolean staffPlaced) {
        this.staffPlaced = staffPlaced;
        return this;
    }

    public long elapsedSeconds(long now) {
        return Math.max(0, (now - startedAt) / 1000);
    }

    public long remainingSeconds(long now) {
        return Math.max(0, (endsAt - now + 999) / 1000);
    }

    public double distanceSquared(String otherWorld, double px, double pz) {
        if (!world.equals(otherWorld)) {
            return Double.MAX_VALUE;
        }
        double dx = px - (x + 0.5);
        double dz = pz - (z + 0.5);
        return dx * dx + dz * dz;
    }
}
