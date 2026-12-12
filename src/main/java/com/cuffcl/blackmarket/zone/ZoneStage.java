package com.cuffcl.blackmarket.zone;

import java.util.ArrayList;
import java.util.List;

/** One step of the shrinking search zone: from {@code startSeconds} into the event, show this radius. */
public record ZoneStage(int startSeconds, double radius) {

    public static final double MIN_RADIUS = 16;
    public static final double MAX_RADIUS = 100_000;

    public static List<ZoneStage> defaults() {
        return List.of(new ZoneStage(0, 2000), new ZoneStage(600, 1000), new ZoneStage(1200, 450), new ZoneStage(1500, 200));
    }

    /** Returns the problems that make a stage list unusable; empty when it is valid. */
    public static List<String> validate(List<ZoneStage> stages) {
        List<String> problems = new ArrayList<>();
        if (stages == null || stages.isEmpty()) {
            problems.add("at least one stage is required");
            return problems;
        }
        if (stages.get(0).startSeconds() != 0) {
            problems.add("the first stage must start at minute 0");
        }
        for (int i = 0; i < stages.size(); i++) {
            ZoneStage s = stages.get(i);
            if (!(s.radius() >= MIN_RADIUS) || s.radius() > MAX_RADIUS) {
                problems.add("stage " + (i + 1) + ": radius must be between " + (int) MIN_RADIUS + " and " + (int) MAX_RADIUS);
            }
            if (i > 0) {
                ZoneStage prev = stages.get(i - 1);
                if (s.startSeconds() <= prev.startSeconds()) {
                    problems.add("stage " + (i + 1) + ": must start later than stage " + i);
                }
                if (!(s.radius() < prev.radius())) {
                    problems.add("stage " + (i + 1) + ": radius must be smaller than stage " + i);
                }
            }
        }
        return problems;
    }
}
