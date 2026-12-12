"""
Block bookkeeping for the generator: a sparse world (position -> block state string), block entities,
fill helpers, connection states for fences/walls/panes/bars (the game would compute these on
placement, but schematics are pasted without neighbour updates, so they are computed here).
"""
import math

SOLID_EXCLUDE = ("air", "glass", "stairs", "slab", "fence", "_wall", "pane", "bars", "trapdoor", "door", "carpet",
                 "lantern", "chain", "candle", "torch", "button", "banner", "leaves", "rod", "ladder", "pot",
                 "sign", "lectern", "anvil", "chest", "head", "skull", "bell", "pressure_plate", "lichen", "vine", "rail",
                 "cake", "campfire", "scaffolding", "dripstone", "cluster", "bed", "barrier", "shelf", "frame", "grate",
                 "hopper", "cauldron", "flower", "bush", "sapling", "stand", "table" + "_x")


def norm(s):
    return s if s.startswith("minecraft:") else "minecraft:" + s


def name_of(s):
    n = s.split("[", 1)[0].split("{", 1)[0]
    return n.split(":", 1)[1] if ":" in n else n


def props_of(s):
    if "[" not in s:
        return {}
    out = {}
    for kv in s.split("[", 1)[1].split("]", 1)[0].split(","):
        if "=" in kv:
            k, v = kv.split("=", 1)
            out[k] = v
    return out


def with_props(s, **kw):
    n = s.split("[", 1)[0]
    p = props_of(s)
    p.update({k: str(v).lower() for k, v in kw.items()})
    return n + ("[" + ",".join(f"{k}={v}" for k, v in p.items()) + "]" if p else "")


FULL_EXCEPTIONS = ("sea_lantern",)


def is_full_solid(s):
    if s is None:
        return False
    n = name_of(s)
    if n in ("air", "light", "cave_air", "glow_lichen"):
        return False
    if n in FULL_EXCEPTIONS:
        return True
    return not any(w in n for w in SOLID_EXCLUDE)


class World:
    def __init__(self):
        self.b = {}
        self.be = {}  # (x,y,z) -> dict (block entity NBT-ish, JSON friendly)

    def set(self, x, y, z, s):
        s = norm(s)
        self.b[(x, y, z)] = s
        if (x, y, z) in self.be and "banner" not in s:
            del self.be[(x, y, z)]

    def get(self, x, y, z):
        return self.b.get((x, y, z))

    def fill(self, x0, y0, z0, x1, y1, z1, s):
        for x in range(min(x0, x1), max(x0, x1) + 1):
            for y in range(min(y0, y1), max(y0, y1) + 1):
                for z in range(min(z0, z1), max(z0, z1) + 1):
                    v = s(x, y, z) if callable(s) else s
                    if v is not None:
                        self.set(x, y, z, v)

    def air(self, x0, y0, z0, x1, y1, z1):
        self.fill(x0, y0, z0, x1, y1, z1, "air")

    def banner(self, x, y, z, color, facing, patterns, wall=True):
        """patterns: list of (pattern, color)."""
        if wall:
            self.set(x, y, z, f"{color}_wall_banner[facing={facing}]")
        else:
            self.set(x, y, z, f"{color}_banner[rotation={facing}]")
        self.be[(x, y, z)] = {"id": "minecraft:banner", "patterns": [{"pattern": "minecraft:" + p, "color": c} for p, c in patterns]}

    # -------------------------------------------------------------- connection states

    def connect(self):
        dirs = {"north": (0, 0, -1), "south": (0, 0, 1), "west": (-1, 0, 0), "east": (1, 0, 0)}
        changes = {}
        for (x, y, z), s in self.b.items():
            n = name_of(s)
            fam = None
            if n.endswith("_fence"):
                fam = "fence"
            elif n.endswith("_wall") and "banner" not in n and "sign" not in n and "torch" not in n:
                fam = "wall"
            elif n.endswith("_pane") or n.endswith("bars"):
                fam = "pane"
            if fam is None:
                continue
            p = {}
            count = 0
            conn = {}
            for d, (dx, dy, dz) in dirs.items():
                o = self.b.get((x + dx, y, z + dz))
                on = name_of(o) if o else "air"
                ok = is_full_solid(o)
                if fam == "fence":
                    ok = ok or on.endswith("_fence") or on.endswith("fence_gate")
                elif fam == "wall":
                    ok = ok or (on.endswith("_wall") and "banner" not in on) or on.endswith("fence_gate") or on.endswith("_pane") or on.endswith("bars")
                else:
                    ok = ok or on.endswith("_pane") or on.endswith("bars") or (on.endswith("_wall") and "banner" not in on)
                conn[d] = ok
                count += ok
            if fam == "wall":
                above = self.b.get((x, y + 1, z))
                tall = above is not None and (is_full_solid(above) or name_of(above).endswith("_wall"))
                for d in dirs:
                    p[d] = ("tall" if tall else "low") if conn[d] else "none"
                straight = (conn["north"] and conn["south"] and not conn["east"] and not conn["west"]) or \
                           (conn["east"] and conn["west"] and not conn["north"] and not conn["south"])
                empty_above = above is None or name_of(above) in ("air", "light")
                p["up"] = "false" if straight and empty_above else "true"
                p["waterlogged"] = "false"
            else:
                for d in dirs:
                    p[d] = "true" if conn[d] else "false"
                p["waterlogged"] = "false"
            changes[(x, y, z)] = s.split("[", 1)[0] + "[" + ",".join(f"{k}={v}" for k, v in p.items()) + "]"
        self.b.update(changes)

    def bounds(self):
        xs = [p[0] for p in self.b]
        ys = [p[1] for p in self.b]
        zs = [p[2] for p in self.b]
        return (min(xs), min(ys), min(zs)), (max(xs), max(ys), max(zs))

    def render_blocks(self):
        """Block map for the preview renderer: banners carry their patterns in the state string."""
        import json
        out = {}
        for k, s in self.b.items():
            if k in self.be and "banner" in s:
                pats = json.dumps(self.be[k]["patterns"])[1:-1]
                out[k] = s + "{" + pats + "}"
            elif not s.endswith(":air"):
                out[k] = s
        return out


def yaw_to(fx, fz, tx, tz):
    """Minecraft yaw for looking from (fx, fz) toward (tx, tz)."""
    return round(math.degrees(math.atan2(-(tx - fx), tz - fz)), 1)


def pitch_to(fx, fy, fz, tx, ty, tz):
    d = math.hypot(tx - fx, tz - fz)
    return round(-math.degrees(math.atan2(ty - fy, d)), 1)


class Noise:
    def __init__(self, seed=7):
        self.seed = seed

    def h(self, x, y, z):
        n = (x * 374761393 + y * 668265263 + z * 2147483647 + self.seed * 144665) & 0xFFFFFFFF
        n = ((n ^ (n >> 13)) * 1274126177) & 0xFFFFFFFF
        return ((n ^ (n >> 16)) & 0xFFFF) / 65535.0

    def smooth(self, x, y, z, s=4.0):
        fx, fy, fz = x / s, y / s, z / s
        ix, iy, iz = math.floor(fx), math.floor(fy), math.floor(fz)
        tx, ty, tz = fx - ix, fy - iy, fz - iz
        tx, ty, tz = tx * tx * (3 - 2 * tx), ty * ty * (3 - 2 * ty), tz * tz * (3 - 2 * tz)
        v = 0.0
        for dx in (0, 1):
            for dy in (0, 1):
                for dz in (0, 1):
                    w = (tx if dx else 1 - tx) * (ty if dy else 1 - ty) * (tz if dz else 1 - tz)
                    v += w * self.h(ix + dx, iy + dy, iz + dz)
        return v
