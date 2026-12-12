package com.cuffcl.blackmarket.cinematic;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * A scripted introduction: steps at fixed ticks. Read from {@code auction.yml cinematic.timeline};
 * staff change order, timing, camera positions, NPC actions, titles and sounds there or in the
 * cinematic editor. Pure data, no Bukkit calls.
 *
 * <p>Since 1.0.9 a camera move may take as long as it needs (it was capped at 59 ticks), eases in and
 * out, can curve through another position ({@code via}), keep a subject in frame ({@code look}), travel
 * around it at a steady distance ({@code via: arc}) or circle it ({@code orbit}) and be shifted from a camera position ({@code forward}, {@code up},
 * {@code right}, {@code turn}, {@code tilt}). {@code camera: seat} brings each viewer's view back to
 * their own seat. Older timelines read exactly as before: their moves simply ease now.
 */
public record Timeline(List<Step> steps) {

    public enum Type { CAMERA, TITLE, SOUND, CHAT, NPC, FLASH, REVEAL, LIGHTS, BEAM, PARTICLES, SKIPPABLE, END }

    /** The camera options of a CAMERA step (all optional). */
    public record Shot(Ease ease, String via, String look, double orbit, double forward, double up, double right, double turn, double tilt) {
        public static final Shot PLAIN = new Shot(Ease.SMOOTH, "", "", 0, 0, 0, 0, 0, 0);

        public boolean plain() {
            return ease == Ease.SMOOTH && via.isEmpty() && look.isEmpty() && orbit == 0 && forward == 0 && up == 0 && right == 0 && turn == 0
                    && tilt == 0;
        }
    }

    /** One step. Only the fields of its type are used. */
    public record Step(int at, Type type, String camera, int move, String title, String subtitle, int fadeIn, int stay, int fadeOut,
                       String sound, float volume, float pitch, String text, String npc, String action, String name, String state,
                       int until, Shot shot, int fade) {

        /** The tick this step is over (a camera move: when the camera has arrived). */
        public int end() {
            return type == Type.CAMERA ? at + move : type == Type.TITLE ? at + fadeIn + stay + fadeOut : at;
        }
    }

    public static final int MAX_TICKS = 20 * 180;
    /** Ticks two camera cuts should be apart at least. */
    public static final int MIN_CUT_GAP = 40;
    /** Ticks the lot needs after the REVEAL before the camera may cut away (rise, name, a look at it). */
    public static final int REVEAL_HOLD = 60;

    /**
     * Texts of earlier arena files and defaults that an import copied into auction.yml, with what this
     * version shows instead (the venue is called "The Secret Exchange" since 1.0.7). Only a text that is
     * still exactly the old default is replaced; a text staff wrote is always shown as written. The file
     * itself is never rewritten.
     */
    public static final Map<String, String> UPGRADED_DEFAULTS = Map.of(
            // Obsidian Exchange II arena (1.0.5, 1.0.6)
            "<gradient:#f2c14e:#ffdd8a><bold>THE OBSIDIAN EXCHANGE", "<gradient:#f2c14e:#ffdd8a><bold>THE SECRET EXCHANGE",
            "<#f2c14e>✦ <auctioneer></#f2c14e> <dark_gray>·</dark_gray> <white>Good evening, and welcome to the Obsidian Exchange.",
            "<#f2c14e>✦ <auctioneer></#f2c14e> <dark_gray>·</dark_gray> <white>Good evening, and welcome to the Secret Exchange.",
            // first venue arena (1.0.4)
            "<gray>The Obsidian Exchange", "<gray>The Secret Exchange",
            "<auctioneer><gray>: Ladies and gentlemen... welcome to the Obsidian Exchange.",
            "<auctioneer><gray>: Ladies and gentlemen... welcome to the Secret Exchange.");

    /** The text to show for a configured timeline text (see {@link #UPGRADED_DEFAULTS}). */
    public static String upgrade(String text) {
        return text == null ? null : UPGRADED_DEFAULTS.getOrDefault(text, text);
    }

    /** How many texts of these raw steps are old defaults that are shown upgraded. */
    public static int upgradedTexts(List<Map<?, ?>> raw) {
        int n = 0;
        for (Map<?, ?> row : raw) {
            for (String key : List.of("title", "subtitle", "text")) {
                Object v = row.get(key);
                if (v != null && UPGRADED_DEFAULTS.containsKey(v.toString())) {
                    n++;
                }
            }
        }
        return n;
    }

    /** Ticks until the END step (or the last step). */
    public int length() {
        int end = 0;
        for (Step s : steps) {
            if (s.type() == Type.END) {
                return s.at();
            }
            end = Math.max(end, s.at());
        }
        return end;
    }

    /** The CAMERA steps in order. */
    public List<Step> cameraSteps() {
        List<Step> out = new ArrayList<>();
        for (Step s : steps) {
            if (s.type() == Type.CAMERA) {
                out.add(s);
            }
        }
        return out;
    }

    /**
     * True when the moment {@code tick} lies in a part staff marked as optional ({@code SKIPPABLE ... until}).
     * The reveal and the opening of the bidding are never optional: a SKIPPABLE part ends at the first
     * REVEAL step after it starts.
     */
    public boolean skippable(int tick) {
        int reveal = Integer.MAX_VALUE;
        for (Step s : steps) {
            if (s.type() == Type.REVEAL) {
                reveal = Math.min(reveal, s.at());
            }
        }
        for (Step s : steps) {
            if (s.type() == Type.SKIPPABLE && tick >= s.at() && tick < Math.min(s.until(), s.at() < reveal ? reveal : -1)) {
                return true;
            }
        }
        return false;
    }

    /** The end of the optional part that holds {@code tick} (or {@code tick} when there is none). */
    public int skippableUntil(int tick) {
        int reveal = Integer.MAX_VALUE;
        for (Step s : steps) {
            if (s.type() == Type.REVEAL) {
                reveal = Math.min(reveal, s.at());
            }
        }
        for (Step s : steps) {
            if (s.type() == Type.SKIPPABLE && tick >= s.at() && s.at() < reveal && tick < Math.min(s.until(), reveal)) {
                return Math.min(s.until(), reveal);
            }
        }
        return tick;
    }

    /** The steps due in the tick window (from, to]: from exclusive, to inclusive. */
    public List<Step> due(int from, int to) {
        List<Step> out = new ArrayList<>();
        for (Step s : steps) {
            if (s.at() > from && s.at() <= to) {
                out.add(s);
            }
        }
        return out;
    }

    /**
     * Timing problems a person would see: a camera move still under way when the next one starts (the
     * next one then continues from where the camera is, it never jumps), a move or a title that the END
     * cuts short, and a REVEAL while the camera is still travelling to the stand. Not errors: the
     * introduction plays either way.
     */
    public List<String> timing() {
        List<String> out = new ArrayList<>();
        List<Step> moves = cameraSteps();
        int end = length();
        for (int i = 0; i < moves.size(); i++) {
            Step m = moves.get(i);
            if (i + 1 < moves.size()) {
                Step next = moves.get(i + 1);
                if (m.move() > 0 && next.at() < m.end()) {
                    out.add("the camera move to " + m.camera() + " at tick " + m.at() + " lasts until tick " + m.end() + ", but the next camera step"
                            + " (to " + next.camera() + ") starts at tick " + next.at() + "; it continues from where the camera is then");
                }
            }
            if (m.end() > end) {
                out.add("the camera move to " + m.camera() + " at tick " + m.at() + " lasts until tick " + m.end() + ", after the END at tick " + end);
            }
        }
        // cuts: never two within two seconds, never one within three seconds after the lot appears
        List<Integer> cuts = new ArrayList<>();
        for (Step m : moves) {
            if (m.move() == 0 && (cuts.isEmpty() || cuts.get(cuts.size() - 1) != m.at())) {
                cuts.add(m.at());
            }
        }
        for (int i = 1; i < cuts.size(); i++) {
            if (cuts.get(i) - cuts.get(i - 1) < MIN_CUT_GAP) {
                out.add("two camera cuts within " + (cuts.get(i) - cuts.get(i - 1)) + " ticks (at " + cuts.get(i - 1) + " and " + cuts.get(i)
                        + "): keep at least " + MIN_CUT_GAP + " ticks between cuts");
            }
        }
        for (Step s : steps) {
            if (s.type() == Type.REVEAL) {
                for (int c : cuts) {
                    if (c > s.at() && c - s.at() < REVEAL_HOLD) {
                        out.add("a camera cut at tick " + c + " comes " + (c - s.at()) + " ticks after the REVEAL: the lot needs about "
                                + REVEAL_HOLD + " ticks to rise and be seen");
                    }
                }
            }
        }
        for (Step s : steps) {
            if (s.type() == Type.TITLE && s.at() + s.fadeIn() + s.stay() > end + 40) {
                out.add("the title at tick " + s.at() + " is still showing long after the END at tick " + end);
            }
            if (s.type() == Type.REVEAL) {
                for (Step m : moves) {
                    if (m.move() > 0 && m.at() < s.at() && m.end() > s.at() + 10) {
                        out.add("the REVEAL at tick " + s.at() + " happens while the camera is still moving (to " + m.camera() + ", until tick "
                                + m.end() + ")");
                    }
                }
            }
        }
        return out;
    }

    public static Timeline parse(List<Map<?, ?>> raw, List<String> problems) {
        return parse(raw, problems, 1.0);
    }

    /**
     * Reads the steps. {@code pacing} stretches every time (1.25 = a quarter slower and longer, 0.8 =
     * faster); 1 reads the file as written.
     */
    public static Timeline parse(List<Map<?, ?>> raw, List<String> problems, double pacing) {
        double k = Double.isFinite(pacing) ? Math.max(0.5, Math.min(2.0, pacing)) : 1.0;
        List<Step> steps = new ArrayList<>();
        int index = 0;
        for (Map<?, ?> row : raw) {
            index++;
            Type type;
            try {
                type = Type.valueOf(String.valueOf(row.get("type")).trim().toUpperCase(Locale.ROOT));
            } catch (RuntimeException e) {
                problems.add("auction.yml cinematic.timeline step " + index + ": unknown type '" + row.get("type") + "'");
                continue;
            }
            int at = scale(clamp(integer(row.get("at"), 0), 0, MAX_TICKS), k);
            int move = scale(clamp(integer(row.get("move"), 0), 0, MAX_TICKS), k);
            Shot shot = new Shot(Ease.parse(string(row.get("ease"), "smooth")), string(row.get("via"), "").trim(), string(row.get("look"), "").trim(),
                    decimal(row.get("orbit"), 0), decimal(row.get("forward"), 0), decimal(row.get("up"), 0), decimal(row.get("right"), 0),
                    decimal(row.get("turn"), 0), decimal(row.get("tilt"), 0));
            steps.add(new Step(at, type, string(row.get("camera"), "1").trim(), move, upgrade(string(row.get("title"), "")),
                    upgrade(string(row.get("subtitle"), "")), scale(clamp(integer(row.get("fade-in"), 10), 0, 200), k),
                    scale(clamp(integer(row.get("stay"), 60), 0, 600), k), scale(clamp(integer(row.get("fade-out"), 10), 0, 200), k),
                    string(row.get("sound"), ""), (float) decimal(row.get("volume"), 1.0), (float) decimal(row.get("pitch"), 1.0),
                    upgrade(string(row.get("text"), "")), string(row.get("npc"), "auctioneer").toLowerCase(Locale.ROOT),
                    string(row.get("action"), "SWING").toUpperCase(Locale.ROOT), string(row.get("name"), "").toLowerCase(Locale.ROOT),
                    onOff(row.get("state")), Math.max(at, scale(clamp(integer(row.get("until"), integer(row.get("at"), 0)), 0, MAX_TICKS), k)), shot,
                    scale(clamp(integer(row.get("fade"), 0), 0, 200), k)));
        }
        steps.sort(Comparator.comparingInt(Step::at));
        if (steps.stream().noneMatch(s -> s.type() == Type.END)) {
            int last = 0;
            for (Step s : steps) {
                last = Math.max(last, s.type() == Type.CAMERA ? s.end() : s.at());
            }
            steps.add(new Step(last + 20, Type.END, "1", 0, "", "", 0, 0, 0, "", 1, 1, "", "", "", "", "", last + 20, Shot.PLAIN, 0));
        }
        if (steps.stream().noneMatch(s -> s.type() == Type.REVEAL)) {
            problems.add("auction.yml cinematic.timeline has no REVEAL step: the item appears when the introduction ends");
        }
        return new Timeline(List.copyOf(steps));
    }

    /**
     * A fingerprint of what the timeline does, independent of how the YAML was written (quotes, number
     * types, key order). Used to recognise an unchanged default timeline of an earlier version.
     */
    public String fingerprint() {
        StringBuilder sb = new StringBuilder();
        for (Step s : steps) {
            sb.append(s.at()).append('|').append(s.type()).append('|');
            switch (s.type()) {
                case CAMERA -> sb.append(s.camera()).append('|').append(s.move()).append('|').append(s.shot());
                case TITLE -> sb.append(s.title()).append('|').append(s.subtitle()).append('|').append(s.fadeIn()).append('|').append(s.stay())
                        .append('|').append(s.fadeOut());
                case SOUND -> sb.append(s.sound()).append('|').append(s.volume()).append('|').append(s.pitch());
                case CHAT -> sb.append(s.text());
                case NPC -> sb.append(s.npc()).append('|').append(s.action());
                case LIGHTS -> sb.append(s.name()).append('|').append(s.state()).append('|').append(s.fade());
                case BEAM -> sb.append(s.state());
                case PARTICLES -> sb.append(s.name());
                case SKIPPABLE -> sb.append(s.until());
                default -> { }
            }
            sb.append('\n');
        }
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(sb.toString().hashCode());
        }
    }

    private static int scale(int ticks, double k) {
        return k == 1.0 ? ticks : (int) Math.round(ticks * k);
    }

    /** "on" or "off"; YAML turns a bare on/off into true/false, both are accepted. */
    private static String onOff(Object o) {
        if (o instanceof Boolean b) {
            return b ? "on" : "off";
        }
        String s = o == null ? "on" : o.toString().trim().toLowerCase(Locale.ROOT);
        return s.equals("off") || s.equals("false") || s.equals("no") || s.equals("0") ? "off" : "on";
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static int integer(Object o, int def) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        try {
            return o == null ? def : Integer.parseInt(o.toString().trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double decimal(Object o, double def) {
        if (o instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return o == null ? def : Double.parseDouble(o.toString().trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String string(Object o, String def) {
        return o == null ? def : o.toString();
    }
}
