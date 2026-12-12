package com.cuffcl.blackmarket.zone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.cuffcl.blackmarket.zone.ZonePlanner.Bounds;
import com.cuffcl.blackmarket.zone.ZonePlanner.Options;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ZonePlannerTest {

    private static void assertValid(ZonePlan plan, double mx, double mz, Options opt, String label) {
        for (int i = 0; i < plan.size(); i++) {
            Circle c = plan.zone(i).circle();
            double toMerchant = c.distanceTo(mx, mz);
            assertTrue(toMerchant <= c.radius(), label + ": zone " + i + " does not contain the merchant");
            assertTrue(toMerchant <= opt.maxOffset() * c.radius() + 1e-6,
                    label + ": merchant is closer to the edge of zone " + i + " than allowed");
            if (i > 0) {
                Circle prev = plan.zone(i - 1).circle();
                assertTrue(prev.distanceTo(c.x(), c.z()) + c.radius() <= prev.radius(),
                        label + ": zone " + i + " is not inside zone " + (i - 1) + " (distance(C1,C2) + R2 > R1)");
            }
        }
        assertTrue(plan.validFor(mx, mz), label);
    }

    @Test
    void defaultStagesAlwaysContainTheMerchantAndNest() {
        Random random = new Random(1);
        for (int i = 0; i < 20_000; i++) {
            double mx = random.nextInt(60_000) - 30_000 + 0.5;
            double mz = random.nextInt(30_000) - 15_000 + 0.5;
            ZonePlan plan = ZonePlanner.plan(mx, mz, ZoneStage.defaults(), Bounds.NONE, Options.DEFAULT, random);
            assertEquals(4, plan.size());
            assertValid(plan, mx, mz, Options.DEFAULT, "seeded run " + i);
            for (int z = 0; z < plan.size(); z++) {
                Circle c = plan.zone(z).circle();
                // squaremap publishes whole-block centres: the plan must already be in whole blocks,
                // so what is checked here is exactly what the map shows
                assertEquals(Math.rint(c.x()), c.x(), "centre x of zone " + z);
                assertEquals(Math.rint(c.z()), c.z(), "centre z of zone " + z);
            }
        }
    }

    @Test
    void randomStageListsAndOptionsStayValid() {
        Random random = new Random(7);
        for (int run = 0; run < 5_000; run++) {
            List<ZoneStage> stages = new ArrayList<>();
            double radius = 500 + random.nextInt(6000);
            int time = 0;
            int count = 1 + random.nextInt(7);
            for (int s = 0; s < count && radius >= ZoneStage.MIN_RADIUS; s++) {
                stages.add(new ZoneStage(time, radius));
                time += 30 + random.nextInt(600);
                // shrink by anything between 1% and 90%
                radius = Math.floor(radius * (0.10 + random.nextDouble() * 0.89));
            }
            double max = 0.2 + random.nextDouble() * 0.78;
            Options opt = new Options(random.nextDouble() * max, max, 60);
            double mx = random.nextDouble() * 20_000 - 10_000;
            double mz = random.nextDouble() * 20_000 - 10_000;
            ZonePlan plan = ZonePlanner.plan(mx, mz, stages, Bounds.NONE, opt, random);
            assertEquals(stages.size(), plan.size());
            assertValid(plan, mx, mz, opt, "random run " + run + " stages " + stages);
        }
    }

    @Test
    void barelyShrinkingStagesUseTheFallbackAndStayValid() {
        // 1000 -> 999 -> 998: almost no room to move the centre; random sampling mostly fails
        List<ZoneStage> stages = List.of(new ZoneStage(0, 1000), new ZoneStage(60, 999), new ZoneStage(120, 998),
                new ZoneStage(180, 997.5));
        Random random = new Random(3);
        Options opt = new Options(0.5, 0.95, 20);
        for (int i = 0; i < 3_000; i++) {
            double mx = random.nextDouble() * 1000;
            double mz = random.nextDouble() * 1000;
            assertValid(ZonePlanner.plan(mx, mz, stages, Bounds.NONE, opt, random), mx, mz, opt, "tight run " + i);
        }
    }

    @Test
    void centreIsNeverTheMerchantWithNormalSettings() {
        Random random = new Random(11);
        for (int i = 0; i < 5_000; i++) {
            double mx = random.nextInt(10_000) + 0.5;
            double mz = random.nextInt(10_000) + 0.5;
            ZonePlan plan = ZonePlanner.plan(mx, mz, ZoneStage.defaults(), Bounds.NONE, Options.DEFAULT, random);
            for (int z = 0; z < plan.size(); z++) {
                Circle c = plan.zone(z).circle();
                assertTrue(c.distanceTo(mx, mz) >= Options.DEFAULT.minOffset() * c.radius() - 1e-6,
                        "zone " + z + " centre is too close to the merchant: " + c.distanceTo(mx, mz));
            }
        }
    }

    @Test
    void centresAreSpreadInAllDirections() {
        // if centres were biased, the centre itself would give the position away
        Random random = new Random(5);
        double sumX = 0;
        double sumZ = 0;
        int n = 20_000;
        int[] quadrants = new int[4];
        for (int i = 0; i < n; i++) {
            Circle c = ZonePlanner.plan(0, 0, ZoneStage.defaults(), Bounds.NONE, Options.DEFAULT, random).zone(0).circle();
            sumX += c.x();
            sumZ += c.z();
            quadrants[(c.x() >= 0 ? 1 : 0) + (c.z() >= 0 ? 2 : 0)]++;
        }
        assertTrue(Math.abs(sumX / n) < 40, "mean x offset " + sumX / n);
        assertTrue(Math.abs(sumZ / n) < 40, "mean z offset " + sumZ / n);
        for (int q : quadrants) {
            assertTrue(q > n / 4 * 0.9 && q < n / 4 * 1.1, "quadrant count " + q);
        }
    }

    @Test
    void centresPreferTheAllowedMapArea() {
        Random random = new Random(9);
        Bounds bounds = new Bounds(-5000, -5000, 5000, 5000);
        int outside = 0;
        int n = 5_000;
        for (int i = 0; i < n; i++) {
            // merchant near the corner of the map
            double mx = 4200 + random.nextDouble() * 700;
            double mz = 4200 + random.nextDouble() * 700;
            ZonePlan plan = ZonePlanner.plan(mx, mz, ZoneStage.defaults(), bounds, Options.DEFAULT, random);
            assertValid(plan, mx, mz, Options.DEFAULT, "bounded run " + i);
            Circle first = plan.zone(0).circle();
            if (!bounds.contains(first.x(), first.z())) {
                outside++;
            }
        }
        assertEquals(0, outside, "first-zone centres outside the map although a place inside was available");
    }

    @Test
    void invalidStagesAreRejected() {
        assertFalse(ZoneStage.validate(List.of()).isEmpty());
        assertFalse(ZoneStage.validate(List.of(new ZoneStage(10, 500))).isEmpty(), "first stage must start at 0");
        assertFalse(ZoneStage.validate(List.of(new ZoneStage(0, 500), new ZoneStage(60, 500))).isEmpty(), "radius must shrink");
        assertFalse(ZoneStage.validate(List.of(new ZoneStage(0, 500), new ZoneStage(60, 600))).isEmpty(), "radius must not grow");
        assertFalse(ZoneStage.validate(List.of(new ZoneStage(0, 500), new ZoneStage(0, 400))).isEmpty(), "time must increase");
        assertFalse(ZoneStage.validate(List.of(new ZoneStage(0, 5))).isEmpty(), "radius too small");
        assertFalse(ZoneStage.validate(List.of(new ZoneStage(0, Double.NaN))).isEmpty(), "NaN radius");
        assertTrue(ZoneStage.validate(ZoneStage.defaults()).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> ZonePlanner.plan(0, 0, List.of(new ZoneStage(0, 100), new ZoneStage(5, 200)),
                Bounds.NONE, Options.DEFAULT, new Random()));
    }

    @Test
    void defaultProgressionMatchesTheSpecification() {
        List<ZoneStage> d = ZoneStage.defaults();
        assertEquals(List.of(new ZoneStage(0, 2000), new ZoneStage(600, 1000), new ZoneStage(1200, 450), new ZoneStage(1500, 200)), d);
        ZonePlan plan = ZonePlanner.plan(100, 100, d, Bounds.NONE, Options.DEFAULT, new Random(2));
        assertEquals(0, plan.phaseAt(0));
        assertEquals(0, plan.phaseAt(599));
        assertEquals(1, plan.phaseAt(600));
        assertEquals(1, plan.phaseAt(1199));
        assertEquals(2, plan.phaseAt(1200));
        assertEquals(3, plan.phaseAt(1500));
        assertEquals(3, plan.phaseAt(1799));
        assertEquals(3, plan.phaseAt(999_999));
        assertEquals(600, plan.nextStart(0));
        assertEquals(-1, plan.nextStart(3));
    }

    @Test
    void aStoredPlanIsRestoredExactly() {
        Random random = new Random(21);
        for (int i = 0; i < 500; i++) {
            double mx = random.nextDouble() * 9000 - 4500;
            double mz = random.nextDouble() * 9000 - 4500;
            ZonePlan plan = ZonePlanner.plan(mx, mz, ZoneStage.defaults(), Bounds.NONE, Options.DEFAULT, random);
            ZonePlan restored = ZonePlan.parse(plan.serialize());
            assertEquals(plan, restored, "a restart must show exactly the same circles");
            assertTrue(restored.validFor(mx, mz));
        }
        assertThrows(IllegalArgumentException.class, () -> ZonePlan.parse("1;2;3"));
    }

    @Test
    void circleContainmentRule() {
        Circle outer = new Circle(0, 0, 1000);
        assertTrue(outer.containsCircle(new Circle(500, 0, 500)));
        assertFalse(outer.containsCircle(new Circle(500.01, 0, 500)));
        assertTrue(outer.containsCircle(new Circle(0, -300, 700)));
        assertFalse(outer.containsCircle(new Circle(0, -300, 701)));
    }
}
