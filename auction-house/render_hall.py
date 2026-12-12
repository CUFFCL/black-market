"""
Renders review images of the Secret Exchange hall with tools/mcrender.py (block light as in the game).

  python render_hall.py <client.jar> <out dir> [view ...] [--players N] [--chairs N]

The client jar (any recent Minecraft Java client) is only read for block models and textures.
Seated players are drawn as box figures in the riding pose.
"""
import os
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "tools"))
sys.path.insert(0, HERE)

import build_hall as V  # noqa: E402
import mcrender as R  # noqa: E402

COATS = [(0.55, 0.12, 0.12), (0.12, 0.2, 0.45), (0.2, 0.2, 0.22), (0.45, 0.35, 0.12), (0.15, 0.35, 0.2), (0.4, 0.4, 0.42),
         (0.35, 0.15, 0.45)]


def views():
    v = {
        "hall": (0.5, 80.0, 16.5, 180, 14, 80),
        "stage": (0.5, 70.5, 4.5, 180, 6, 75),
        "ceiling": (0.5, 70.0, 6.5, 180, -38, 90),
        "centre_aisle": (0.5, 66.6, -0.5, 180, 4, 75),
        "front_row": (-3.5, 65.5, -3.5, 175, 2, 75),
        "back_row": (5.5, 71.5, 8.5, 185, 6, 75),
        "side": (12.5, 72.0, 7.5, 150, 10, 80),
        "balcony": (5.5, 77.6, 13.5, 182, 12, 75),
        "photographers": (-13.0, 67.4, -7.6, 125, 2, 75),
        "display": (1.9, 69.3, -9.2, 145, 8, 70),
        "podium": (3.2, 69.6, -10.8, -146, 0, 75),
        "from_stage": (0.5, 75.0, -17.5, 0, 14, 80),
        "plan": (0.5, 120, -7.5, 180, 90, 0),
    }
    for i, c in enumerate(V.CAMERAS, start=1):
        v[f"camera{i}"] = (c["x"], c["y"], c["z"], c["yaw"], c["pitch"], 70)
    return v


def scene(assets, chairs, players):
    V.place_chairs(V.groups_for(chairs))
    sc = R.Scene(V.W.render_blocks(), assets)
    for i, s in enumerate(V.SEATS[:players]):
        sc.add_player(s["x"], s["y"], s["z"], coat=COATS[i % len(COATS)], sit=True)
    return sc


def main():
    jar, out = sys.argv[1], sys.argv[2]
    rest = sys.argv[3:]
    opts = {"--players": 0, "--chairs": None}
    for k in list(opts):
        if k in rest:
            i = rest.index(k)
            opts[k] = int(rest[i + 1])
            rest = rest[:i] + rest[i + 2:]
    players = opts["--players"]
    chairs = opts["--chairs"] if opts["--chairs"] is not None else max(players, 1)
    os.makedirs(out, exist_ok=True)
    V.build()
    t = time.time()
    assets = R.Assets(jar)
    sc = scene(assets, chairs, players)
    print(f"scene {time.time() - t:.1f}s")
    all_views = views()
    for n in rest or list(all_views):
        x, y, z, yaw, pitch, fov = all_views[n]
        t = time.time()
        name = os.path.join(out, f"{n}{'-' + str(players) + 'p' if players else ''}.jpg")
        if n == "plan":
            sc.render(x, y, z, 180, 90, W=820, H=1240, ortho=52, fullbright=True, clip_y=int(os.environ.get("CLIP", 79))).save(name, quality=88)
        else:
            sc.render(x, y, z, yaw, pitch, W=1280, H=720, fov=fov).save(name, quality=88)
        print(n, f"{time.time() - t:.1f}s")


if __name__ == "__main__":
    main()
