"""
Storyboard and composition check of the Secret Exchange cinematic (1.0.10).

  python render_cinematic.py <client.jar> <path.csv> <out dir> <seat> [--players N] [--reveal TICK] [ticks ...]

<path.csv> comes from tools/PathDump.java (the plugin's own camera plan, per tick, with the point each move keeps
in frame). Unlike render_hall_set.py this draws the people the shots are about: the auctioneer, the three
photographers with their camera props, the extras, the seated guests, and the lot on the pedestal from the
reveal on (box figures; the renderer has no skins, particles or text). For every keyframe it measures:

  subject  share of the subject's sample points the camera can see (blocks in the way count, people do not)
  size     the subject's height as a share of the picture height
  at       where the subject sits in the picture (x, y from -1 to 1; 0, 0 is the centre)
  near     share of the picture filled by blocks closer than 3 blocks (a pillar or wall in the face)

and prints a line per keyframe, writes metrics.json, single frames and a captioned contact sheet.
"""
import csv
import json
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "tools"))
sys.path.insert(0, HERE)

import build_hall as V  # noqa: E402
import mcrender as R  # noqa: E402
from PIL import Image, ImageDraw  # noqa: E402

COATS = [(0.55, 0.12, 0.12), (0.12, 0.2, 0.45), (0.2, 0.2, 0.22), (0.45, 0.35, 0.12), (0.15, 0.35, 0.2), (0.4, 0.4, 0.42),
         (0.35, 0.15, 0.45)]
NEAR = 3.0
ITEM_SIZE = 1.6   # cinematic.display-scale


def args():
    a = sys.argv[1:]
    opts = {"--players": 40, "--reveal": None}
    for k in list(opts):
        if k in a:
            i = a.index(k)
            opts[k] = int(a[i + 1])
            a = a[:i] + a[i + 2:]
    return a[0], a[1], a[2], int(a[3]), opts, [float(t) for t in a[4:]]


def facing(yaw):
    r = math.radians(yaw)
    return -math.sin(r), math.cos(r)


def figures():
    """Standing NPCs from the generator's positions: (name, x, y, z, yaw, coat)."""
    p = V.positions()
    out = [("auctioneer",) + tuple(p["auctioneer"][:4]) + ((0.45, 0.08, 0.08),)]
    for i, ph in enumerate(p["photographers"], start=1):
        out.append((f"photographer-{i}",) + tuple(ph[:4]) + ((0.3, 0.3, 0.33),))
    for i, (role, e) in enumerate(p["extras"], start=1):
        out.append((f"{role}-{i}",) + tuple(e[:4]) + ((0.25, 0.22, 0.3),))
    return out


def scene(assets, players, item):
    V.place_chairs(V.groups_for(players))
    sc = R.Scene(V.W.render_blocks(), assets)
    for i, s in enumerate(V.SEATS[:players]):
        sc.add_player(s["x"], s["y"], s["z"], coat=COATS[i % len(COATS)], sit=True)
    for name, x, y, z, yaw, coat in figures():
        sc.add_player(x, y, z, coat=coat)
        if name.startswith("photographer"):
            fx, fz = facing(yaw)
            cx, cz = x + fx * 0.42, z + fz * 0.42
            sc.add_entity(cx - 0.12, y + 1.42, cz - 0.12, cx + 0.12, y + 1.66, cz + 0.12, (0.05, 0.05, 0.06))   # the camera prop at the eye
    if item:
        dx, dy, dz = V.DISPLAY
        c = dy + 0.6 * ITEM_SIZE
        h = ITEM_SIZE * 0.5
        sc.add_entity(dx - h, c - h, dz - h, dx + h, c + h, dz + h, (0.62, 0.3, 0.95))
    return sc


def subject_points(name):
    """Sample points of a subject: a figure's head and body, the lot, or a bare point."""
    if name is None:
        return []
    if isinstance(name, tuple):
        return [name]
    for n, x, y, z, yaw, coat in figures():
        if n == name:
            return [(x + dx, y + h, z + dz) for h in (0.4, 0.9, 1.3, 1.7) for dx in (-0.2, 0.2) for dz in (-0.1, 0.1)]
    if name == "lot":
        dx, dy, dz = V.DISPLAY
        c = dy + 0.6 * ITEM_SIZE
        return [(dx + ox, c + oy, dz + oz) for ox in (-0.5, 0, 0.5) for oy in (-0.5, 0, 0.5) for oz in (-0.3, 0.3)]
    return []


SHAPES = None


def solid(x, y, z):
    """True when the point is inside a block's real shape (a lectern, a slab or a chain is not a full cube)."""
    bx, by, bz = math.floor(x), math.floor(y), math.floor(z)
    st = V.W.b.get((bx, by, bz))
    if st is None or st.endswith(":air") or ":light[" in st or st.endswith(":light"):
        return False
    if SHAPES is None:
        return True
    sc = SHAPES
    ox, oy, oz = sc.origin
    i, j, k = bx - ox, by - oy, bz - oz
    if not (0 <= i < sc.grid.shape[0] and 0 <= j < sc.grid.shape[1] and 0 <= k < sc.grid.shape[2]):
        return True
    sid = sc.grid[i, j, k]
    fx, fy, fz = x - bx, y - by, z - bz
    for b in range(sc.nbox[sid]):
        x0, y0, z0, x1, y1, z1 = sc.boxes[sid, b]
        if x0 <= fx <= x1 and y0 <= fy <= y1 and z0 <= fz <= z1:
            return True
    return False


def first_hit(o, d, limit):
    t = 0.05
    while t < limit:
        if solid(o[0] + d[0] * t, o[1] + d[1] * t, o[2] + d[2] * t):
            return t
        t += 0.04
    return None


def basis(yaw, pitch):
    ry, rp = math.radians(yaw), math.radians(pitch)
    f = (-math.sin(ry) * math.cos(rp), -math.sin(rp), math.cos(ry) * math.cos(rp))
    r = (-math.cos(ry), 0.0, -math.sin(ry))
    u = (r[1] * f[2] - r[2] * f[1], r[2] * f[0] - r[0] * f[2], r[0] * f[1] - r[1] * f[0])
    if u[1] < 0:
        u = (-u[0], -u[1], -u[2])
    return f, r, u


def project(cam, p, fov=70, aspect=16 / 9):
    x, y, z, yaw, pitch = cam
    f, r, u = basis(yaw, pitch)
    v = (p[0] - x, p[1] - y, p[2] - z)
    depth = sum(a * b for a, b in zip(v, f))
    if depth <= 0.05:
        return None
    th = math.tan(math.radians(fov) / 2)
    sx = sum(a * b for a, b in zip(v, r)) / (depth * th * aspect)
    sy = sum(a * b for a, b in zip(v, u)) / (depth * th)
    return sx, sy, depth


def metrics(cam, subject):
    x, y, z, yaw, pitch = cam
    pts = subject_points(subject)
    seen = 0
    proj = []
    for p in pts:
        d = (p[0] - x, p[1] - y, p[2] - z)
        L = math.sqrt(sum(c * c for c in d))
        if first_hit((x, y, z), tuple(c / L for c in d), L - 0.3) is None:
            seen += 1
        q = project(cam, p)
        if q:
            proj.append(q)
    f, r, u = basis(yaw, pitch)
    th = math.tan(math.radians(35))
    near = 0
    n = 0
    for j in range(18):
        for i in range(32):
            a = (2 * (i + 0.5) / 32 - 1) * th * 16 / 9
            b = (1 - 2 * (j + 0.5) / 18) * th
            d = tuple(f[k] - a * r[k] + b * u[k] for k in range(3))
            L = math.sqrt(sum(c * c for c in d))
            if first_hit((x, y, z), tuple(c / L for c in d), NEAR) is not None:
                near += 1
            n += 1
    out = {"near": round(near / n, 3)}
    if pts:
        out["subject"] = round(seen / len(pts), 2)
        if proj:
            ys = [q[1] for q in proj]
            out["size"] = round((max(ys) - min(ys)) / 2, 3)
            out["at"] = [round(sum(q[0] for q in proj) / len(proj), 2), round(sum(q[1] for q in proj) / len(proj), 2)]
            out["in_frame"] = round(sum(1 for q in proj if abs(q[0]) <= 1 and abs(q[1]) <= 1) / len(pts), 2)
        else:
            out["size"] = 0
            out["in_frame"] = 0
    return out


def subject_for(row, shots):
    """The subject of a frame: the shot list's name for its move, else the point the move looks at."""
    m = int(row["move"])
    if m in shots:
        return shots[m]
    if row["fx"] != "NaN":
        return (float(row["fx"]), float(row["fy"]), float(row["fz"]))
    return None


def main():
    jar, path, out, seat, opts, want = args()
    os.makedirs(out, exist_ok=True)
    rows = {float(r["tick"]): r for r in csv.DictReader(open(path)) if int(r["seat"]) == seat}
    shots = json.loads(os.environ.get("SHOTS", "{}"))
    shots = {int(k): v for k, v in shots.items()}
    V.build()
    assets = R.Assets(jar)
    reveal = opts["--reveal"]
    scenes = {}
    frames = []
    report = []
    for t in want:
        r = rows[min(rows, key=lambda k: abs(k - t))]
        cam = tuple(float(r[k]) for k in ("x", "y", "z", "yaw", "pitch"))
        subject = subject_for(r, shots)
        has_item = reveal is not None and t >= reveal + 30
        if has_item not in scenes:
            scenes[has_item] = scene(assets, opts["--players"], has_item)
        global SHAPES
        SHAPES = scenes[has_item]
        m = metrics(cam, subject)
        img = scenes[has_item].render(*cam, W=480, H=270, fov=70)
        d = ImageDraw.Draw(img)
        label = subject if isinstance(subject, str) else ("point" if subject else "-")
        line1 = "t=%d (%.1fs) move %s" % (t, t / 20, r["move"])
        line2 = "%s seen %s%% size %s%% near %s%%" % (label, int(m.get("subject", 0) * 100), int(m.get("size", 0) * 100), int(m["near"] * 100))
        d.rectangle((0, 0, 250, 28), fill=(0, 0, 0))
        d.text((4, 2), line1, fill=(255, 220, 120))
        d.text((4, 15), line2, fill=(200, 255, 200) if m.get("subject", 1) >= 0.7 and m["near"] <= 0.3 else (255, 120, 120))
        frames.append(img)
        img.save(os.path.join(out, "f%04d.jpg" % t), quality=85)
        report.append({"tick": t, "move": int(r["move"]), "who": label, "camera": [round(c, 2) for c in cam], **m})
        print(json.dumps(report[-1]))
    cols = 4
    sheet = Image.new("RGB", (480 * cols, 270 * ((len(frames) + cols - 1) // cols)), (0, 0, 0))
    for i, f in enumerate(frames):
        sheet.paste(f, ((i % cols) * 480, (i // cols) * 270))
    sheet.save(os.path.join(out, "sheet.jpg"), quality=85)
    with open(os.path.join(out, "metrics.json"), "w") as f:
        json.dump(report, f, indent=1)


if __name__ == "__main__":
    main()
