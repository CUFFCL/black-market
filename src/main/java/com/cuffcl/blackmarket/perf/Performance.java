package com.cuffcl.blackmarket.perf;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.DoubleSupplier;
import org.bukkit.configuration.ConfigurationSection;

/**
 * Measurements and effect budgets.
 *
 * <p>Timers record how long the plugin's own work takes (count, average, slowest). The budget decides
 * whether OPTIONAL effects may run: when the server is slower than {@code min-tps} or a tick takes longer
 * than {@code max-mspt}, effects are skipped first. Particles share one budget per second. Nothing about
 * money, bids or deliveries ever asks this class for permission. Main thread only.
 */
public final class Performance {

    /** One measured kind of work. */
    public static final class Timer {
        private final String name;
        private long count;
        private long totalNanos;
        private long maxNanos;

        Timer(String name) {
            this.name = name;
        }

        void add(long nanos) {
            count++;
            totalNanos += nanos;
            maxNanos = Math.max(maxNanos, nanos);
        }

        public String name() {
            return name;
        }

        public long count() {
            return count;
        }

        public double averageMillis() {
            return count == 0 ? 0 : totalNanos / 1e6 / count;
        }

        public double maxMillis() {
            return maxNanos / 1e6;
        }
    }

    private final Map<String, Timer> timers = new LinkedHashMap<>();
    private final DoubleSupplier tps;
    private final DoubleSupplier mspt;
    private boolean lowEffects;
    private double minTps = 18.0;
    private double maxMspt = 45;
    private int particleBudget = 200;
    private double effectRange = 48;
    private int particlesThisSecond;
    private long particlesSent;
    private long particlesRefused;
    private long effectsSkipped;
    private boolean healthy = true;
    private double lastTps = 20;
    private double lastMspt;

    public Performance(DoubleSupplier tps, DoubleSupplier mspt) {
        this.tps = tps;
        this.mspt = mspt;
    }

    public void configure(ConfigurationSection c) {
        if (c == null) {
            return;
        }
        lowEffects = c.getBoolean("low-effects", false);
        minTps = Math.max(0, Math.min(20, c.getDouble("min-tps", 18.0)));
        maxMspt = Math.max(1, c.getDouble("max-mspt", 45));
        particleBudget = Math.max(0, Math.min(5000, c.getInt("particle-budget-per-second", 200)));
        effectRange = Math.max(8, Math.min(256, c.getDouble("effect-range", 48)));
    }

    // ---------------------------------------------------------------- timing

    public long start() {
        return System.nanoTime();
    }

    public void stop(String name, long started) {
        timers.computeIfAbsent(name, Timer::new).add(System.nanoTime() - started);
    }

    public void time(String name, Runnable work) {
        long started = start();
        try {
            work.run();
        } finally {
            stop(name, started);
        }
    }

    public List<Timer> timers() {
        return new ArrayList<>(timers.values());
    }

    // ---------------------------------------------------------------- budget

    /** Once a second: reads the server's speed and refills the particle budget. */
    public void second() {
        particlesThisSecond = 0;
        try {
            lastTps = tps.getAsDouble();
            lastMspt = mspt.getAsDouble();
            healthy = lastTps >= minTps && lastMspt <= maxMspt;
        } catch (RuntimeException | LinkageError e) {
            // a test server without these numbers: assume healthy
            healthy = true;
        }
    }

    /** Whether optional effects may run now. */
    public boolean effectsAllowed() {
        if (!healthy) {
            effectsSkipped++;
        }
        return healthy;
    }

    public boolean healthy() {
        return healthy;
    }

    public boolean lowEffects() {
        return lowEffects;
    }

    public double effectRange() {
        return effectRange;
    }

    /** Takes up to {@code wanted} particles from this second's budget; returns how many may be sent. */
    public int particles(int wanted) {
        if (wanted <= 0 || !healthy) {
            return 0;
        }
        int granted = Math.max(0, Math.min(wanted, particleBudget - particlesThisSecond));
        particlesThisSecond += granted;
        particlesSent += granted;
        particlesRefused += wanted - granted;
        return granted;
    }

    public long particlesSent() {
        return particlesSent;
    }

    public long particlesRefused() {
        return particlesRefused;
    }

    public List<String> lines() {
        List<String> out = new ArrayList<>();
        out.add(String.format(Locale.ROOT, "Server: %.1f TPS, %.1f ms per tick; optional effects %s%s", lastTps, lastMspt,
                healthy ? "on" : "SKIPPED (server busy)", lowEffects ? ", low-effects mode" : ""));
        out.add("Particles sent: " + particlesSent + " (budget " + particleBudget + "/s, " + particlesRefused + " over budget, "
                + effectsSkipped + " effects skipped)");
        for (Timer t : timers.values()) {
            out.add(String.format(Locale.ROOT, "%s: %d runs, average %.3f ms, slowest %.3f ms", t.name(), t.count(), t.averageMillis(),
                    t.maxMillis()));
        }
        return out;
    }
}
