import com.cuffcl.blackmarket.cinematic.CameraPlan;
import com.cuffcl.blackmarket.cinematic.Pose;
import com.cuffcl.blackmarket.cinematic.Timeline;
import java.io.FileReader;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.yaml.snakeyaml.Yaml;

/** Design helper: camera poses of an arena file's timeline, per tick, for some seats (CSV). */
public class PathDump {
    static double[] pt(String s) {
        String[] p = s.trim().split("\\s+");
        double[] d = new double[5];
        for (int i = 0; i < 5 && i < p.length; i++) {
            d[i] = Double.parseDouble(p[i]);
        }
        return d;
    }

    @SuppressWarnings("unchecked")
    public static void main(String[] args) throws Exception {
        Map<String, Object> root = new Yaml().load(new FileReader(args[0], java.nio.charset.StandardCharsets.UTF_8));
        Map<String, Object> arena = (Map<String, Object>) root.get("arena");
        List<String> cams = (List<String>) arena.get("cameras");
        List<String> aud = (List<String>) arena.get("audience");
        double[] display = pt((String) arena.get("display"));
        double[] auct = pt((String) arena.get("auctioneer"));
        List<String> phot = (List<String>) arena.get("photographers");
        List<Map<?, ?>> raw = (List<Map<?, ?>>) ((Map<String, Object>) root.get("cinematic")).get("timeline");
        List<String> problems = new ArrayList<>();
        Timeline t = Timeline.parse(raw, problems);
        CameraPlan.Anchors anchors = new CameraPlan.Anchors() {
            public Pose camera(String n) {
                String[] lit = n.trim().split("\s+");
                if (lit.length == 5) { double[] c = pt(n); return Pose.of(c[0], c[1], c[2], c[3], c[4]); }
                try {
                    int i = Integer.parseInt(n.trim()) - 1;
                    double[] c = pt(cams.get(i));
                    return Pose.of(c[0], c[1], c[2], c[3], c[4]);
                } catch (RuntimeException e) {
                    return null;
                }
            }

            public double[] focus(String n) {
                switch (n.trim().toLowerCase()) {
                    case "display": return new double[] {display[0], display[1] + 1.0, display[2]};
                    case "auctioneer": return new double[] {auct[0], auct[1] + 1.6, auct[2]};
                    case "stage": return new double[] {display[0], display[1] + 1.5, display[2] - 2.0};
                    case "audience": {
                        double x = 0, y = 0, z = 0;
                        for (String a : aud) { double[] p = pt(a); x += p[0]; y += p[1]; z += p[2]; }
                        int k = aud.size();
                        return new double[] {x / k, y / k + 1.4, z / k};
                    }
                    default:
                        if (n.trim().startsWith("photographer-")) {
                            double[] q = pt(phot.get(Integer.parseInt(n.trim().substring(13)) - 1));
                            return new double[] {q[0], q[1] + 1.4, q[2]};
                        }
                        Pose c = camera(n);
                        if (c != null) return new double[] {c.x(), c.y(), c.z()};
                        String[] s = n.trim().split("\\s+");
                        if (s.length == 3) return new double[] {Double.parseDouble(s[0]), Double.parseDouble(s[1]), Double.parseDouble(s[2])};
                        return null;
                }
            }
        };
        CameraPlan plan = CameraPlan.of(t, anchors, problems);
        problems.addAll(t.timing());
        for (String p : problems) System.err.println("PROBLEM " + p);
        try (PrintWriter out = new PrintWriter(args[1])) {
            out.println("seat,tick,x,y,z,yaw,pitch,move,fx,fy,fz");
            for (String s : args[2].split(",")) {
                int si = Integer.parseInt(s);
                double[] a = pt(aud.get(si));
                Pose seat = plan.seatPose(a[0], a[1] + 0.475 + 1.02, a[2], 180, 0);
                double[] via = plan.seatVia(seat, (x, y, z) -> false);
                CameraPlan.Track tr = plan.track(seat, via);
                for (double k = 0; k <= t.length(); k += 1) {
                    Pose p = tr.at(k);
                    CameraPlan.Move cur = null;
                    for (CameraPlan.Move m : plan.moves()) if (m.start() <= k) cur = m;
                    double[] f = cur == null || cur.look() == null ? new double[] {Double.NaN, Double.NaN, Double.NaN} : cur.look();
                    out.printf(java.util.Locale.ROOT, "%d,%.1f,%.4f,%.4f,%.4f,%.3f,%.3f,%d,%.3f,%.3f,%.3f%n", si, k, p.x(), p.y(), p.z(), p.yaw(), p.pitch(),
                            cur == null ? -1 : cur.index(), f[0], f[1], f[2]);
                }
            }
        }
        System.err.println("length " + t.length() + " ticks, moves " + plan.moves().size());
    }
}
