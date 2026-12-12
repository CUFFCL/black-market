package com.cuffcl.blackmarket.cinematic;

import java.util.Locale;

/**
 * How a camera move speeds up and slows down. {@link #SMOOTH} starts and ends at rest (the default for
 * every move); {@link #IN} starts at rest and arrives at speed, {@link #OUT} leaves at speed and comes to
 * rest, so an IN move followed by an OUT move flows through the joint without stopping.
 */
public enum Ease {
    LINEAR, IN, OUT, SMOOTH;

    /** Progress 0..1 for time 0..1. */
    public double apply(double t) {
        double x = Math.max(0, Math.min(1, t));
        return switch (this) {
            case LINEAR -> x;
            case IN -> 1 - Math.cos(x * Math.PI / 2);
            case OUT -> Math.sin(x * Math.PI / 2);
            case SMOOTH -> 0.5 - 0.5 * Math.cos(x * Math.PI);
        };
    }

    /** The highest speed relative to a linear move of the same length and time. */
    public double peak() {
        return this == LINEAR ? 1 : Math.PI / 2;
    }

    /** "smooth", "in", "out", "linear" (also "in-out", "ease"); unknown words are SMOOTH. */
    public static Ease parse(String raw) {
        if (raw == null) {
            return SMOOTH;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT).replace('_', '-')) {
            case "linear", "none", "constant" -> LINEAR;
            case "in", "ease-in", "accelerate" -> IN;
            case "out", "ease-out", "decelerate" -> OUT;
            default -> SMOOTH;
        };
    }
}
