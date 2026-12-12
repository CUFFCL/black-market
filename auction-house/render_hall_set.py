"""
Renders the preview set of the Secret Exchange hall into auction-house/previews (JPEG).

  python render_hall_set.py <client.jar>

Camera shots show the room as viewers see it during the introduction (20 guests seated). Seated guests
are box figures in the riding pose; NPCs, the item, the light beam and particles are entities and are not
drawn by this renderer.
"""
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "tools"))
sys.path.insert(0, HERE)

import build_hall as V  # noqa: E402
import mcrender as R  # noqa: E402
from render_hall import views, scene  # noqa: E402


def main():
    jar = sys.argv[1]
    out = os.path.join(HERE, "previews")
    os.makedirs(out, exist_ok=True)
    V.build()
    assets = R.Assets(jar)
    v = views()
    v["seat_front"] = (-2.5, 65.5, -3.5, 180, 2, 75)
    v["seat_back"] = (3.5, 71.5, 6.5, 180, 8, 75)
    v["seat_side"] = (7.5, 68.5, 0.5, 168, 6, 75)
    v["seat_vip"] = (-5.5, 77.5, 13.5, 178, 12, 75)
    shots = [
        ("01-camera1-the-hall", "camera1", 20, 20),
        ("02-camera2-the-vault", "camera2", 20, 20),
        ("03-camera3-the-audience", "camera3", 20, 20),
        ("04-camera4-the-auctioneer", "camera4", 20, 20),
        ("05-camera5-the-photographers", "camera5", 20, 20),
        ("06-camera6-the-lot", "camera6", 20, 20),
        ("07-camera7-bidding-opens", "camera7", 20, 20),
        ("08-camera8-the-stage", "camera8", 20, 20),
        ("10-full-house-100-from-the-stage", "camera3", 100, 100),
        ("11-five-guests-from-the-stage", "camera3", 5, 5),
        ("12-forty-guests-from-the-stage", "camera3", 40, 40),
        ("13-view-from-a-front-row-seat", "seat_front", 20, 0),
        ("14-view-from-a-back-row-seat", "seat_back", 80, 0),
        ("15-view-from-a-side-seat", "seat_side", 40, 0),
        ("16-view-from-the-vip-balcony", "seat_vip", 100, 0),
        ("17-centre-aisle", "centre_aisle", 40, 20),
        ("18-the-ceiling", "ceiling", 20, 20),
        ("19-hall-from-the-balcony-80", "hall", 80, 80),
    ]
    cache = {}
    for name, view, chairs, players in shots:
        key = (chairs, players)
        if key not in cache:
            cache.clear()
            cache[key] = scene(assets, chairs, players)
        x, y, z, yaw, pitch, fov = v[view]
        cache[key].render(x, y, z, yaw, pitch, W=1280, H=720, fov=fov).save(os.path.join(out, name + ".jpg"), quality=88)
        print(name)
    sc = scene(assets, 100, 0)
    x, y, z, _, _, _ = v["plan"]
    sc.render(x, y, z, 180, 90, W=820, H=1240, ortho=52, fullbright=True, clip_y=79).save(os.path.join(out, "20-plan-cut-at-y79.jpg"), quality=90)
    print("plan")


if __name__ == "__main__":
    main()
