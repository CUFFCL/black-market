package com.cuffcl.blackmarket.map;

import com.cuffcl.blackmarket.map.MapHook.MarkerSpec;
import com.cuffcl.blackmarket.util.Text;
import com.cuffcl.blackmarket.zone.Circle;
import com.cuffcl.blackmarket.zone.ZonePlan;

/**
 * Builds what is drawn on the public map.
 *
 * <p>{@link #zone} deliberately has no parameter for the merchant position: the public search circle
 * can only be built from the published plan, so the real coordinates cannot leak into the marker, its
 * tooltip or any other field by mistake.
 */
public final class ZoneMarkers {
    public static final String ZONE_KEY = "blackmarket_zone";
    public static final String EXACT_KEY = "blackmarket_merchant";

    private ZoneMarkers() {
    }

    public static MarkerSpec zone(ZonePlan plan, int phase, MapSettings s, long startedAt, long endsAt, long now) {
        return zone(plan, phase, s, startedAt, endsAt, now, null, -1);
    }

    /**
     * The public search circle. {@code tierTitle} (for example "Mythic Black Market") and {@code tierRgb}
     * show a special market's identity; neither carries a position.
     */
    public static MarkerSpec zone(ZonePlan plan, int phase, MapSettings s, long startedAt, long endsAt, long now, String tierTitle,
                                  int tierRgb) {
        Circle circle = plan.zone(phase).circle();
        StringBuilder html = new StringBuilder();
        html.append("<b>").append(Text.html(s.tooltipTitle())).append("</b>");
        if (tierTitle != null && !tierTitle.isBlank()) {
            html.append("<br><i>").append(Text.html(tierTitle)).append("</i>");
        }
        html.append("<br>Search radius: ").append(Text.number(Math.round(circle.radius()))).append(" blocks");
        int next = plan.nextStart(phase);
        if (s.showNextReduction() && next >= 0) {
            long in = Math.max(0, (startedAt + next * 1000L - now) / 1000);
            html.append("<br>Zone shrinks in ").append(approx(in)).append(" (to ")
                    .append(Text.number(Math.round(plan.zone(phase + 1).circle().radius()))).append(" blocks)");
        }
        if (s.showRemaining()) {
            html.append("<br>Market closes in ").append(approx(Math.max(0, (endsAt - now) / 1000)));
        }
        String tooltip = html.toString();
        return new MarkerSpec(ZONE_KEY, circle.x(), circle.z(), circle.radius(), true, tierRgb >= 0 ? tierRgb : s.fillRgb(), s.fillOpacity(), s.strokeRgb(),
                s.strokeOpacity(), s.strokeWeight(), tooltip, tooltip);
    }

    /** Only used when the reveal policy explicitly allows showing the real position. */
    public static MarkerSpec exact(double x, double z, MapSettings s) {
        String tooltip = "<b>" + Text.html(s.tooltipTitle()) + "</b><br>The merchant has been found!";
        return new MarkerSpec(EXACT_KEY, x, z, 6, true, s.strokeRgb(), 0.9, s.strokeRgb(), 1.0, 2, tooltip, tooltip);
    }

    /** An outline for the staff preview. */
    public static MarkerSpec preview(Circle circle, int index, MapSettings s, int startSeconds) {
        String tooltip = "<b>PREVIEW</b> stage " + (index + 1) + "<br>Radius: " + Text.number(Math.round(circle.radius()))
                + " blocks<br>Starts at minute " + (startSeconds / 60.0) + "<br>Sample only, not a real market";
        return new MarkerSpec("blackmarket_preview_" + index, circle.x(), circle.z(), circle.radius(), index == 0, s.fillRgb(),
                Math.min(0.12, s.fillOpacity()), s.strokeRgb(), s.strokeOpacity(), s.strokeWeight(), tooltip, tooltip);
    }

    /** Minutes only: the tooltip is refreshed rarely, so seconds would look wrong. */
    private static String approx(long seconds) {
        if (seconds < 60) {
            return "less than a minute";
        }
        long minutes = Math.round(seconds / 60.0);
        return "about " + minutes + (minutes == 1 ? " minute" : " minutes");
    }
}
