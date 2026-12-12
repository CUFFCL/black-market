package com.cuffcl.blackmarket.zone;

/** A circle on the map plane (x, z). */
public record Circle(double x, double z, double radius) {

    public double distanceTo(double px, double pz) {
        return Math.hypot(px - x, pz - z);
    }

    public boolean contains(double px, double pz) {
        return distanceTo(px, pz) <= radius;
    }

    /** True when {@code inner} lies entirely inside this circle: distance(C1, C2) + R2 <= R1. */
    public boolean containsCircle(Circle inner) {
        return distanceTo(inner.x, inner.z) + inner.radius <= radius;
    }
}
