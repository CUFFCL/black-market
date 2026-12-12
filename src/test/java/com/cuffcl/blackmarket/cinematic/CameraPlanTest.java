package com.cuffcl.blackmarket.cinematic;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.IntFunction;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 1.0.9: the camera path. Moves ease in and out, never jump (except the cuts the timeline asks for), turn
 * the short way, keep their subject in frame, never pass through the room, and end in every viewer's seat.
 */
class CameraPlanTest {
    /** Camera 1 looks north from the south, camera 2 east of it, the stand in the north. */
    static final CameraPlan.Anchors ANCHORS = new CameraPlan.Anchors() {
        @Override
        public Pose camera(String name) {
            return switch (name) {
                case "1" -> Pose.of(0, 70, 20, 180, 10);
                case "2" -> Pose.of(10, 70, 20, 180, 10);
                case "3" -> Pose.of(0, 70, 0, 170, 0);
                case "4" -> Pose.of(0, 70, 0, -170, 0);
                default -> null;
            };
        }

        @Override
        public double[] focus(String name) {
            return switch (name) {
                case "display" -> new double[] {0, 70, -10};
                case "auctioneer" -> new double[] {5, 71, -12};
                default -> null;
            };
        }
    };

    private static Map<String, Object> step(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return m;
    }

    private static Timeline timeline(Map<?, ?>... steps) {
        List<String> problems = new ArrayList<>();
        return Timeline.parse(List.of(steps), problems);
    }

    private static CameraPlan plan(Timeline t) {
        List<String> problems = new ArrayList<>();
        CameraPlan p = CameraPlan.of(t, ANCHORS, problems);
        assertTrue(problems.isEmpty(), problems.toString());
        return p;
    }

    @Test
    void aMoveEasesInAndOutAndACutIsACut() {
        Timeline t = timeline(step("at", 0, "type", "CAMERA", "camera", 1, "move", 0),
                step("at", 20, "type", "CAMERA", "camera", 2, "move", 100), step("at", 200, "type", "END"));
        CameraPlan.Track track = plan(t).track(null, null);
        assertEquals(0, track.at(0).x(), 1e-9, "the first shot is a cut to camera 1");
        assertEquals(0, track.at(20).x(), 1e-9, "the move starts where the camera is");
        assertEquals(5, track.at(70).x(), 1e-9, "half-way at half time");
        assertEquals(10, track.at(120).x(), 1e-9, "arrived");
        assertEquals(10, track.at(180).x(), 1e-9, "and stays");
        double first = track.at(21).x() - track.at(20).x();
        double middle = track.at(71).x() - track.at(70).x();
        double last = track.at(120).x() - track.at(119).x();
        assertTrue(first < middle / 10 && last < middle / 10, "slow at both ends, fastest in the middle: " + first + " " + middle + " " + last);
        assertTrue(middle < 10.0 / 100 * Math.PI / 2 + 1e-9, "never faster than the eased peak");
    }

    @Test
    void theYawTurnsTheShortWay() {
        Timeline t = timeline(step("at", 0, "type", "CAMERA", "camera", 3, "move", 0),
                step("at", 0, "type", "CAMERA", "camera", 4, "move", 40), step("at", 100, "type", "END"));
        CameraPlan.Track track = plan(t).track(null, null);
        double total = 0;
        Pose prev = track.at(0);
        for (int i = 1; i <= 40; i++) {
            Pose p = track.at(i);
            total += prev.angleTo(p);
            prev = p;
        }
        assertEquals(20, total, 0.01, "170 to -170 is a 20 degree turn, not 340");
    }

    @Test
    void aMoveThatStartsEarlyContinuesFromWhereTheCameraIsAndIsReported() {
        Timeline t = timeline(step("at", 0, "type", "CAMERA", "camera", 1, "move", 0),
                step("at", 0, "type", "CAMERA", "camera", 2, "move", 100),
                step("at", 50, "type", "CAMERA", "camera", 1, "move", 50), step("at", 200, "type", "END"));
        CameraPlan.Track track = plan(t).track(null, null);
        Pose before = track.at(49.9);
        Pose after = track.at(50.1);
        assertTrue(before.distance(after) < 0.05, "no jump when the next move starts early: " + before + " / " + after);
        assertEquals(0, track.at(100).x(), 1e-9, "and it still arrives");
        assertFalse(t.timing().isEmpty(), "the overlap is reported");
        assertTrue(t.timing().get(0).contains("tick 50"), t.timing().toString());
    }

    @Test
    void lookKeepsTheSubjectInTheMiddleOfThePictureAtTheEnd() {
        Timeline t = timeline(step("at", 0, "type", "CAMERA", "camera", 1, "move", 0),
                step("at", 0, "type", "CAMERA", "camera", 2, "move", 60, "look", "display"), step("at", 100, "type", "END"));
        CameraPlan.Track track = plan(t).track(null, null);
        Pose end = track.at(60);
        Pose aimed = Pose.looking(end.x(), end.y(), end.z(), 0, 70, -10);
        assertTrue(end.angleTo(aimed) < 0.01, "looking straight at the stand");
    }

    @Test
    void anOrbitCirclesTheSubjectAtTheSameDistance() {
        Timeline t = timeline(step("at", 0, "type", "CAMERA", "camera", 3, "move", 0),
                step("at", 10, "type", "CAMERA", "camera", 3, "move", 80, "orbit", 40, "look", "display"), step("at", 120, "type", "END"));
        CameraPlan.Track track = plan(t).track(null, null);
        for (int i = 10; i <= 90; i += 5) {
            Pose p = track.at(i);
            assertEquals(10, Math.hypot(p.x() - 0, p.z() + 10), 1e-6, "radius at tick " + i);
        }
        Pose end = track.at(90);
        assertTrue(end.x() > 0, "positive orbit moves the camera to its right (east when looking north): " + end);
        double bearing = Math.toDegrees(Math.atan2(end.z() + 10, end.x()));
        assertEquals(90 - 40, bearing, 1e-6, "40 degrees around");
    }

    @Test
    void theLastMoveBringsEveryViewerIntoTheirOwnSeatFromAbove() {
        Timeline t = timeline(step("at", 0, "type", "CAMERA", "camera", 1, "move", 0),
                step("at", 20, "type", "CAMERA", "camera", "seat", "move", 60), step("at", 90, "type", "END"));
        CameraPlan plan = plan(t);
        assertTrue(plan.endsAtSeat());
        Pose seat = plan.seatPose(3.5, 65.5, 4.5, 180, 0);
        Pose aimed = Pose.looking(3.5, 65.5, 4.5, 0, 70, -10);
        assertTrue(seat.angleTo(aimed) < 1e-6, "a seated viewer looks at the stand");
        double[] via = plan.seatVia(seat, (x, y, z) -> false);
        assertNotNull(via);
        assertEquals(65.5 + 4.5, via[1], 1e-9, "the highest way down when nothing is in the way");
        CameraPlan.Track track = plan.track(seat, via);
        Pose end = track.at(80);
        assertEquals(0, end.distance(seat), 1e-9, "exactly at the viewer's eyes");
        assertTrue(end.angleTo(seat) < 1e-6, "looking where their own view will look");
        Pose almost = track.at(78);
        assertTrue(almost.y() > seat.y(), "the last part comes down from above: " + almost);
        assertTrue(Math.abs(almost.x() - seat.x()) < 0.05 && Math.abs(almost.z() - seat.z()) < 0.05, "straight down over the chair");
    }

    @Test
    void aSeatWithoutAClearWayDownGetsACutAtTheEnd() {
        Timeline t = timeline(step("at", 0, "type", "CAMERA", "camera", 1, "move", 0),
                step("at", 20, "type", "CAMERA", "camera", "seat", "move", 60), step("at", 90, "type", "END"));
        CameraPlan plan = plan(t);
        Pose seat = plan.seatPose(3.5, 65.5, 4.5, 180, 0);
        // a ceiling right above the seat
        CameraPlan.Blocked ceiling = (x, y, z) -> y > 66.5 && Math.abs(x - 3.5) < 3 && Math.abs(z - 4.5) < 3;
        assertNull(plan.seatVia(seat, ceiling));
        CameraPlan.Track track = plan.track(seat, null);
        assertTrue(track.seatCut());
        assertEquals(0, track.at(50).distance(ANCHORS.camera("1")), 1e-9, "holds the shot");
        assertEquals(0, track.at(80).distance(seat), 1e-9, "then cuts into the seat");
    }

    @Test
    void theCheckFindsBlocksInTheWayAndRushedTurns() {
        Timeline t = timeline(step("at", 0, "type", "CAMERA", "camera", 1, "move", 0),
                step("at", 10, "type", "CAMERA", "camera", 2, "move", 40),
                step("at", 60, "type", "CAMERA", "camera", 3, "move", 4), step("at", 100, "type", "END"));
        CameraPlan plan = plan(t);
        CameraPlan.Blocked pillar = (x, y, z) -> x > 4.5 && x < 5.5;
        List<String> found = plan.check(plan.track(null, null), t.length(), 75, 10, pillar);
        assertTrue(found.stream().anyMatch(s -> s.contains("passes through something")), found.toString());
        assertTrue(found.stream().anyMatch(s -> s.contains("degrees a second") || s.contains("blocks a second")), found.toString());
    }

    @Test
    void cutsTooCloseAndACutRightAfterTheRevealAreReported() {
        Timeline t = timeline(step("at", 0, "type", "CAMERA", "camera", 1, "move", 0),
                step("at", 20, "type", "CAMERA", "camera", 2, "move", 0),
                step("at", 100, "type", "REVEAL"),
                step("at", 130, "type", "CAMERA", "camera", 3, "move", 0), step("at", 200, "type", "END"));
        assertTrue(t.timing().stream().anyMatch(s -> s.contains("two camera cuts within 20 ticks")), t.timing().toString());
        assertTrue(t.timing().stream().anyMatch(s -> s.contains("30 ticks after the REVEAL")), t.timing().toString());
        Timeline fine = timeline(step("at", 0, "type", "CAMERA", "camera", 1, "move", 0),
                step("at", 0, "type", "CAMERA", "camera", 2, "move", 40),
                step("at", 60, "type", "CAMERA", "camera", 3, "move", 0), step("at", 80, "type", "REVEAL"),
                step("at", 200, "type", "CAMERA", "camera", 4, "move", 0), step("at", 260, "type", "END"));
        assertTrue(fine.timing().isEmpty(), "a cut followed by a glide in the same tick is one cut: " + fine.timing());
    }

    @Test
    void theRevealWaitsForACameraThatIsStillTravelling() {
        Timeline t = timeline(step("at", 0, "type", "CAMERA", "camera", 1, "move", 0),
                step("at", 10, "type", "CAMERA", "camera", 2, "move", 60), step("at", 200, "type", "END"));
        CameraPlan plan = plan(t);
        assertEquals(70, plan.arrival(40), "still travelling: the reveal waits until tick 70");
        assertEquals(80, plan.arrival(80), "standing still: at once");
        assertEquals(5, plan.arrival(5), "after a cut: at once");
    }

    @Test
    void theCompositionCheckFindsAWallInTheFaceAndAHiddenSubject() {
        Timeline t = timeline(step("at", 0, "type", "CAMERA", "camera", 1, "move", 0, "look", "display"), step("at", 100, "type", "END"));
        CameraPlan plan = plan(t);
        // camera 1 at z 20 looks north at the stand (z -10): a wall at z 18..19 fills the picture and hides the stand
        CameraPlan.Blocked wall = (x, y, z) -> z > 18 && z < 19;
        List<String> found = plan.composition(plan.track(null, null), wall);
        assertTrue(found.stream().anyMatch(s -> s.contains("in the face")), found.toString());
        assertTrue(found.stream().anyMatch(s -> s.contains("sees only 0%")), found.toString());
        assertTrue(plan.composition(plan.track(null, null), (x, y, z) -> false).isEmpty(), "an open room is fine");
    }

    @Test
    void theSecretExchangeShotsAreAboutTheirSubjects() throws Exception {
        YamlConfiguration arena = YamlConfiguration.loadConfiguration(new InputStreamReader(
                CameraPlanTest.class.getResourceAsStream("/arenas/obsidian_exchange_v2.yml"), StandardCharsets.UTF_8));
        Timeline t = Timeline.parse(arena.getMapList("cinematic.timeline"), new ArrayList<>());
        int reveal = t.steps().stream().filter(s -> s.type() == Timeline.Type.REVEAL).findFirst().orElseThrow().at();
        int bow = t.steps().stream().filter(s -> "BOW".equals(s.action())).findFirst().orElseThrow().at();
        int photo = t.steps().stream().filter(s -> "PHOTO".equals(s.action())).findFirst().orElseThrow().at();
        List<Timeline.Step> cams = t.cameraSteps();
        // the camera that films each moment
        IntFunction<Timeline.Step> filming = tick -> {
            Timeline.Step last = null;
            for (Timeline.Step c : cams) {
                if (c.at() <= tick) {
                    last = c;
                }
            }
            return last;
        };
        assertEquals("auctioneer", filming.apply(bow).shot().look(), "the bow is filmed by the shot that keeps the auctioneer in frame");
        assertEquals("auctioneer", filming.apply(bow + 18).shot().look(), "and the camera stays on him until he stands again");
        assertEquals("photographer-2", filming.apply(photo).shot().look(), "the right-hand photographer takes his pictures in his own shot");
        assertEquals("photographer-2", filming.apply(photo + 48).shot().look(), "both of them, before the next cut");
        assertTrue(t.steps().stream().filter(s -> "PHOTO".equals(s.action())).findFirst().orElseThrow().npc().equals("photographer-2"));
        Timeline.Step revealShot = filming.apply(reveal);
        assertEquals(0, revealShot.move(), "the reveal is filmed by a camera that is already standing still");
        assertTrue(reveal - revealShot.at() >= 15, "the empty pedestal is seen first (" + (reveal - revealShot.at()) + " ticks)");
        assertTrue(cams.stream().noneMatch(c -> c.at() > reveal - 20 && c.at() < reveal + 50), "the camera does not move while the lot rises");
        int item = t.steps().stream().filter(s -> s.type() == Timeline.Type.TITLE && s.subtitle().contains("<item>")).findFirst().orElseThrow().at();
        assertTrue(item >= reveal + 40, "the name appears once the lot has risen");
        int present = t.steps().stream().filter(s -> "PRESENT".equals(s.action())).findFirst().orElseThrow().at();
        int bidding = t.steps().stream().filter(s -> s.type() == Timeline.Type.CHAT && s.text().contains("<price>")).findFirst().orElseThrow().at();
        assertTrue(present < bidding, "the auctioneer presents the lot before he opens the bidding");
        int seat = cams.stream().filter(c -> c.camera().equals("seat")).findFirst().orElseThrow().at();
        assertTrue(present < seat && bidding < seat, "both while the camera still shows him and the lot");
        assertTrue(cams.stream().noneMatch(c -> c.move() == 0 && c.at() > reveal && c.at() < item + 60),
                "no cut while the lot rises and its name is shown");
        // the reveal camera looks below the lot, so the lot sits in the upper third, above the subtitle
        String[] r = revealShot.camera().trim().split("\s+");
        double dy = 70.0 - Double.parseDouble(r[1]);
        double dist = Math.hypot(0.5 - Double.parseDouble(r[0]), -11.5 - Double.parseDouble(r[2]));
        double pitchToLot = -Math.toDegrees(Math.atan2(dy, dist));
        assertTrue(Double.parseDouble(r[4]) - pitchToLot >= 8, "the lot is above the middle of the picture, clear of the subtitle");
    }

    @Test
    void theTimelineReadsLongMovesCameraOptionsAndPacing() {
        Timeline t = Timeline.parse(List.of(step("at", 10, "type", "CAMERA", "camera", "2", "move", 300, "ease", "in", "look", "display",
                "via", "1", "forward", 1.5, "orbit", 20), step("at", 400, "type", "LIGHTS", "name", "house", "state", false, "fade", 40)),
                new ArrayList<>(), 1.5);
        Timeline.Step cam = t.steps().get(0);
        assertEquals(15, cam.at(), "pacing stretches the time");
        assertEquals(450, cam.move(), "and the move (no 59-tick limit any more)");
        assertEquals(Ease.IN, cam.shot().ease());
        assertEquals("display", cam.shot().look());
        assertEquals(1.5, cam.shot().forward(), 1e-9);
        Timeline.Step lights = t.steps().get(1);
        assertEquals("off", lights.state(), "a bare YAML false is off");
        assertEquals(60, lights.fade());
    }

    @Test
    void theFingerprintIgnoresHowTheYamlWasWritten() {
        Timeline a = Timeline.parse(List.of(step("at", 0, "type", "CAMERA", "camera", 1, "move", 0),
                step("at", 5, "type", "LIGHTS", "name", "stage", "state", "off"), step("at", 9, "type", "SOUND", "sound", "x", "volume", 0.5)),
                new ArrayList<>());
        Timeline b = Timeline.parse(List.of(step("type", "camera", "at", "0", "camera", "1", "move", "0"),
                step("at", 5, "type", "LIGHTS", "name", "Stage", "state", false), step("at", 9, "type", "SOUND", "sound", "x", "volume", 0.5d)),
                new ArrayList<>());
        assertEquals(a.fingerprint(), b.fingerprint());
        Timeline c = Timeline.parse(List.of(step("at", 0, "type", "CAMERA", "camera", 1, "move", 1)), new ArrayList<>());
        assertFalse(a.fingerprint().equals(c.fingerprint()));
    }

    @Test
    void theSecretExchangeCinematicIsSmoothForEverySeat() throws Exception {
        YamlConfiguration arena = YamlConfiguration.loadConfiguration(new InputStreamReader(
                CameraPlanTest.class.getResourceAsStream("/arenas/obsidian_exchange_v2.yml"), StandardCharsets.UTF_8));
        List<String> problems = new ArrayList<>();
        Timeline t = Timeline.parse(arena.getMapList("cinematic.timeline"), problems);
        assertTrue(problems.isEmpty(), problems.toString());
        assertTrue(t.timing().isEmpty(), "no overlapping move, no move cut short, no reveal while moving: " + t.timing());
        assertTrue(t.length() >= 20 * 25 && t.length() <= 20 * 30, "25 to 30 seconds, never more: " + t.length());
        List<Pose> cams = new ArrayList<>();
        for (String c : arena.getStringList("arena.cameras")) {
            String[] p = c.trim().split("\\s+");
            cams.add(Pose.of(Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]), Double.parseDouble(p[3]),
                    Double.parseDouble(p[4])));
        }
        String[] d = arena.getString("arena.display").split("\\s+");
        String[] au = arena.getString("arena.auctioneer").split("\\s+");
        double[] display = {Double.parseDouble(d[0]), Double.parseDouble(d[1]) + 1, Double.parseDouble(d[2])};
        double[] auctioneer = {Double.parseDouble(au[0]), Double.parseDouble(au[1]) + 1.6, Double.parseDouble(au[2])};
        List<String> photographers = arena.getStringList("arena.photographers");
        CameraPlan.Anchors anchors = new CameraPlan.Anchors() {
            @Override
            public Pose camera(String name) {
                String[] lit = name.trim().split("\\s+");
                if (lit.length == 5) {
                    return Pose.of(Double.parseDouble(lit[0]), Double.parseDouble(lit[1]), Double.parseDouble(lit[2]), Double.parseDouble(lit[3]),
                            Double.parseDouble(lit[4]));
                }
                try {
                    return cams.get(Integer.parseInt(name.trim()) - 1);
                } catch (RuntimeException e) {
                    return null;
                }
            }

            @Override
            public double[] focus(String name) {
                if (name.equals("display")) {
                    return display;
                }
                if (name.equals("auctioneer")) {
                    return auctioneer;
                }
                if (name.startsWith("photographer-")) {
                    String[] q = photographers.get(Integer.parseInt(name.substring(13)) - 1).trim().split("\\s+");
                    return new double[] {Double.parseDouble(q[0]), Double.parseDouble(q[1]) + 1.4, Double.parseDouble(q[2])};
                }
                String[] p = name.trim().split("\\s+");
                return p.length == 3 ? new double[] {Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2])} : null;
            }
        };
        CameraPlan plan = CameraPlan.of(t, anchors, problems);
        assertTrue(problems.isEmpty(), problems.toString());
        assertTrue(plan.endsAtSeat(), "everybody is brought back to their own seat");
        Set<Integer> cuts = new HashSet<>();
        for (CameraPlan.Move m : plan.moves()) {
            if (m.cut()) {
                cuts.add(m.start());
            }
        }
        assertEquals(Set.of(0, 80, 200, 280, 440), cuts, "five shots, four cuts, all between scenes: the hall, the auctioneer, the"
                + " photographer, the pedestal, the auctioneer with the lot");
        List<Integer> sorted = new ArrayList<>(new TreeSet<>(cuts));
        for (int i = 1; i < sorted.size(); i++) {
            assertTrue(sorted.get(i) - sorted.get(i - 1) >= 80, "cuts are at least four seconds apart: " + sorted);
        }
        List<String> seats = arena.getStringList("arena.audience");
        for (int i = 0; i < seats.size(); i += 7) {
            String[] s = seats.get(i).split("\\s+");
            Pose seat = plan.seatPose(Double.parseDouble(s[0]), Double.parseDouble(s[1]) + 0.475 + 1.02, Double.parseDouble(s[2]), 180, 0);
            CameraPlan.Track track = plan.track(seat, plan.seatVia(seat, (x, y, z) -> false));
            assertTrue(plan.check(track, t.length(), 60, 10, null).isEmpty(), "the staff check finds nothing (cuts are not counted as moves): "
                    + plan.check(track, t.length(), 60, 10, null));
            Pose prev = track.at(0);
            double worstTurn = 0;
            double worstMove = 0;
            for (double tick = 0.25; tick <= t.length(); tick += 0.25) {
                Pose p = track.at(tick);
                boolean cut = false;
                for (int c : cuts) {
                    cut |= c > tick - 0.25 && c <= tick;
                }
                if (!cut) {
                    worstTurn = Math.max(worstTurn, prev.angleTo(p) * 80);
                    worstMove = Math.max(worstMove, prev.distance(p) * 80);
                }
                prev = p;
            }
            assertTrue(worstTurn < 30, "seat " + i + ": never turns faster than 30 degrees a second: " + worstTurn);
            assertTrue(worstMove < 10, "seat " + i + ": never travels faster than 10 blocks a second: " + worstMove);
            assertEquals(0, track.at(t.length()).distance(seat), 1e-9, "seat " + i + " ends in their seat");
        }
    }
}
