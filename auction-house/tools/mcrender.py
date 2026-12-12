"""
Preview renderer for the auction hall builds (the Secret Exchange).

A small textured voxel ray caster: it reads block models and textures straight from a local Minecraft
client jar (they are NOT copied into the repository), computes block light the way the game spreads
it (15 at the source, minus one per block, stopped by opaque blocks) and renders a view from any
position with yaw/pitch exactly as Minecraft defines them. It exists so that the build can be
reviewed from every seat and camera position before it goes onto a server.

Approximations (good enough for layout, proportion, material and lighting review, not a replica of
the game renderer): element rotations (chains, flowers) are ignored, textures are mapped by position
(like uvlock), entity-rendered blocks (banners, chests) are simple shapes, no fog/sky, smooth
lighting is a trilinear blend instead of the game's per-vertex rule.
"""
import io
import json
import math
import zipfile

import numpy as np
from numba import njit, prange
from PIL import Image

FACES = ["down", "up", "north", "south", "west", "east"]
# face index -> normal
NORMALS = np.array([[0, -1, 0], [0, 1, 0], [0, 0, -1], [0, 0, 1], [-1, 0, 0], [1, 0, 0]], dtype=np.float64)

LIGHT = {
    "lantern": 15, "soul_lantern": 10, "torch": 14, "wall_torch": 14, "soul_torch": 10, "soul_wall_torch": 10,
    "sea_lantern": 15, "glowstone": 15, "shroomlight": 15, "ochre_froglight": 15, "verdant_froglight": 15,
    "pearlescent_froglight": 15, "end_rod": 14, "jack_o_lantern": 15, "beacon": 15, "crying_obsidian": 10,
    "glow_lichen": 7, "magma_block": 3, "amethyst_cluster": 5, "copper_lantern": 15, "redstone_lamp": 0,
    "campfire": 15, "soul_campfire": 10, "copper_torch": 14, "copper_wall_torch": 14,
}

TRANSPARENT_WORDS = ("glass", "stairs", "slab", "fence", "_wall", "pane", "bars", "trapdoor", "door", "carpet",
                     "lantern", "chain", "candle", "torch", "button", "banner", "leaves", "air", "light", "rod",
                     "ladder", "pot", "sign", "lectern", "anvil", "chest", "head", "skull", "bell", "grindstone",
                     "pressure_plate", "lichen", "vine", "rail", "flower", "bush", "sapling", "cauldron", "hopper",
                     "brewing", "enchanting", "cake", "campfire", "composter", "stonecutter", "scaffolding", "dripstone",
                     "moss_carpet", "amethyst_cluster", "bed", "barrier", "structure_void", "frame", "shelf")

WALL_SLOTS = {"north": 2, "south": 3, "west": 4, "east": 5}


def parse_state(s):
    """'minecraft:oak_stairs[facing=north]' -> ('oak_stairs', {'facing': 'north'})"""
    s = s.split("{", 1)[0]
    name, props = s, {}
    if "[" in s:
        name, rest = s.split("[", 1)
        for kv in rest.rstrip("]").split(","):
            if "=" in kv:
                k, v = kv.split("=", 1)
                props[k.strip()] = v.strip()
    if ":" in name:
        name = name.split(":", 1)[1]
    return name, props


class Assets:
    def __init__(self, jar):
        self.zip = zipfile.ZipFile(jar)
        self.models = {}
        self.tex_index = {}
        self.textures = []  # list of 16x16x4 float arrays
        self.tex_avg = []
        self._json = {}
        self.texture("minecraft:block/stone")  # index 0 placeholder

    def read_json(self, path):
        if path not in self._json:
            try:
                self._json[path] = json.loads(self.zip.read(path))
            except KeyError:
                self._json[path] = None
        return self._json[path]

    def texture(self, name, image=None):
        if name in self.tex_index:
            return self.tex_index[name]
        if image is None:
            n = name.split(":", 1)[-1]
            try:
                img = Image.open(io.BytesIO(self.zip.read("assets/minecraft/textures/" + n + ".png"))).convert("RGBA")
            except KeyError:
                img = Image.new("RGBA", (16, 16), (255, 0, 255, 255))
            w = img.width
            img = img.crop((0, 0, w, w)).resize((16, 16), Image.NEAREST)
        else:
            img = image.convert("RGBA").resize((16, 16), Image.NEAREST)
        a = np.asarray(img, dtype=np.float64) / 255.0
        self.tex_index[name] = len(self.textures)
        self.textures.append(a)
        m = a[:, :, 3] > 0.5
        self.tex_avg.append(a[m][:, :3].mean(axis=0) if m.any() else np.array([1, 0, 1]))
        return self.tex_index[name]

    def model(self, name):
        name = name.split(":", 1)[-1]
        if name in self.models:
            return self.models[name]
        j = self.read_json("assets/minecraft/models/" + name + ".json") or {}
        textures, elements = {}, None
        if "parent" in j:
            p = self.model(j["parent"])
            textures.update(p["textures"])
            elements = p["elements"]
        textures.update(j.get("textures", {}))
        if "elements" in j:
            elements = j["elements"]
        m = {"textures": textures, "elements": elements or []}
        self.models[name] = m
        return m

    def resolve(self, textures, ref, depth=0):
        while ref.startswith("#") and depth < 10:
            ref = textures.get(ref[1:], "minecraft:block/stone")
            depth += 1
        return ref

    def state_models(self, name, props):
        bs = self.read_json("assets/minecraft/blockstates/" + name + ".json")
        if bs is None:
            return []
        out = []
        if "variants" in bs:
            best = None
            for key, val in bs["variants"].items():
                ok = True
                if key:
                    for kv in key.split(","):
                        k, v = kv.split("=")
                        if props.get(k) != v:
                            ok = False
                            break
                if ok:
                    best = val
                    break
            if best is None:
                best = next(iter(bs["variants"].values()))
            if isinstance(best, list):
                best = best[0]
            out.append(best)
        else:
            for part in bs.get("multipart", []):
                when = part.get("when")
                if when is None or self._when(when, props):
                    a = part["apply"]
                    out.append(a[0] if isinstance(a, list) else a)
        return out

    def _when(self, when, props):
        if "OR" in when:
            return any(self._when(w, props) for w in when["OR"])
        if "AND" in when:
            return all(self._when(w, props) for w in when["AND"])
        for k, v in when.items():
            if props.get(k, "false" if v in ("true", "false") else "none") not in str(v).split("|"):
                return False
        return True


def _rot_y(box, faces, times):
    for _ in range(times % 4):
        x0, y0, z0, x1, y1, z1 = box
        # north -> east: (x, z) -> (16 - z, x)
        box = (16 - z1, y0, x0, 16 - z0, y1, x1)
        faces = {"down": faces["down"], "up": faces["up"], "east": faces["north"], "south": faces["east"],
                 "west": faces["south"], "north": faces["west"]}
    return box, faces


def _rot_x(box, faces, times):
    for _ in range(times % 4):
        x0, y0, z0, x1, y1, z1 = box
        # up -> south: (y, z) -> (16 - z, y)
        box = (x0, 16 - z1, y0, x1, 16 - z0, y1)
        faces = {"west": faces["west"], "east": faces["east"], "south": faces["up"], "down": faces["south"],
                 "north": faces["down"], "up": faces["north"]}
    return box, faces


class StateTable:
    """Turns block state strings into boxes with per-face texture indices."""
    MAXB = 12

    def __init__(self, assets):
        self.a = assets
        self.ids = {"minecraft:air": 0}
        self.boxes = [[]]
        self.emit = [0]
        self.opaque = [False]
        self.extra = {}  # banner images etc. keyed by state

    def id(self, state):
        if state in self.ids:
            return self.ids[state]
        name, props = parse_state(state)
        boxes = self._boxes(name, props, state)
        i = len(self.boxes)
        self.ids[state] = i
        self.boxes.append(boxes)
        lvl = LIGHT.get(name, 0)
        if name == "light":
            lvl = int(props.get("level", 15))
        if name.endswith("candle") or name.endswith("candles"):
            lvl = 3 * int(props.get("candles", 1)) if props.get("lit") == "true" else 0
        if name == "redstone_lamp" and props.get("lit") == "true":
            lvl = 15
        if name.endswith("copper_bulb") and props.get("lit") == "true":
            lvl = 15
        self.emit.append(lvl)
        full = len(boxes) == 1 and boxes[0][0] == (0, 0, 0, 16, 16, 16)
        self.opaque.append(full and not any(w in name for w in TRANSPARENT_WORDS) and name not in ("glowstone", "sea_lantern", "beacon", "ice", "slime_block", "honey_block"))
        return i

    def _boxes(self, name, props, state):
        a = self.a
        if name in ("air", "cave_air", "void_air", "light", "barrier", "structure_void"):
            return []
        if name.endswith("_banner"):
            return self._banner(name, props, state)
        if name in ("chest", "trapped_chest", "ender_chest"):
            t = a.texture("chest_" + name, Image.new("RGBA", (16, 16), (120, 84, 40, 255)) if name != "ender_chest" else Image.new("RGBA", (16, 16), (30, 50, 50, 255)))
            return [((1, 0, 1, 15, 14, 15), [t] * 6, [None] * 6)]
        out = []
        for v in a.state_models(name, props):
            m = a.model(v["model"])
            for el in m["elements"]:
                box = tuple(el["from"]) + tuple(el["to"])
                box = (min(box[0], box[3]), min(box[1], box[4]), min(box[2], box[5]), max(box[0], box[3]), max(box[1], box[4]), max(box[2], box[5]))
                faces = {}
                for f in FACES:
                    fd = el.get("faces", {}).get(f)
                    faces[f] = None if fd is None else (a.resolve(m["textures"], fd["texture"]), fd.get("tintindex", -1), tuple(fd["uv"]) if "uv" in fd else None)
                box, faces = _rot_x(box, faces, int(v.get("x", 0)) // 90)
                box, faces = _rot_y(box, faces, int(v.get("y", 0)) // 90)
                tex = []
                uvs = []
                for f in FACES:
                    if faces[f] is None:
                        tex.append(-1)
                        uvs.append(None)
                    else:
                        tname, tint, uv = faces[f]
                        uvs.append(uv)
                        if tint >= 0:
                            tex.append(self._tinted(tname, name))
                        else:
                            tex.append(a.texture(tname))
                # flat boxes (zero thickness) get a little thickness so rays can hit them
                bx = list(box)
                for k in range(3):
                    if bx[k + 3] - bx[k] < 0.25:
                        c = (bx[k] + bx[k + 3]) / 2
                        bx[k], bx[k + 3] = c - 0.125, c + 0.125
                out.append((tuple(bx), tex, uvs))
        if not out:
            t = a.texture("minecraft:block/" + name)
            out = [((0, 0, 0, 16, 16, 16), [t] * 6, [None] * 6)]
        return [o if len(o) == 3 else (o[0], o[1], [None] * 6) for o in out[: self.MAXB]]

    def _tinted(self, tname, block):
        key = tname + "#tint"
        if key in self.a.tex_index:
            return self.a.tex_index[key]
        i = self.a.texture(tname)
        img = self.a.textures[i].copy()
        col = np.array([0.36, 0.62, 0.22]) if "leaves" in block or "grass" in block or "vine" in block or "fern" in block else np.array([0.55, 0.75, 0.4])
        img[:, :, :3] *= col
        pil = Image.fromarray((img * 255).astype(np.uint8), "RGBA")
        return self.a.texture(key, pil)

    BANNER_COLORS = {"white": (249, 255, 254), "orange": (249, 128, 29), "magenta": (199, 78, 189), "light_blue": (58, 179, 218),
                     "yellow": (254, 216, 61), "lime": (128, 199, 31), "pink": (243, 139, 170), "gray": (71, 79, 82),
                     "light_gray": (157, 157, 151), "cyan": (22, 156, 156), "purple": (137, 50, 184), "blue": (60, 68, 170),
                     "brown": (131, 84, 50), "green": (94, 124, 22), "red": (176, 46, 38), "black": (29, 29, 33)}

    def _banner(self, name, props, state):
        a = self.a
        base = name.replace("_wall_banner", "").replace("_banner", "")
        patterns = []
        if "{" in state:
            try:
                patterns = json.loads(state.split("{", 1)[1].rsplit("}", 1)[0].join(["[", "]"]))
            except Exception:
                patterns = []
        key = "banner:" + state
        if key + ":upper" not in a.tex_index:
            img = np.zeros((40, 20, 4))
            img[:, :, :3] = np.array(self.BANNER_COLORS.get(base, (200, 0, 200))) / 255.0
            img[:, :, 3] = 1
            for p in patterns:
                pname = p["pattern"].split(":")[-1]
                col = np.array(self.BANNER_COLORS.get(p["color"], (255, 0, 255))) / 255.0
                try:
                    pi = Image.open(io.BytesIO(a.zip.read("assets/minecraft/textures/entity/banner/" + pname + ".png"))).convert("RGBA")
                except KeyError:
                    continue
                arr = np.asarray(pi, dtype=np.float64) / 255.0
                sc = arr.shape[1] / 64.0
                region = arr[int(1 * sc): int(41 * sc), int(1 * sc): int(21 * sc)]
                region = np.asarray(Image.fromarray((region * 255).astype(np.uint8), "RGBA").resize((20, 40), Image.NEAREST), dtype=np.float64) / 255.0
                alpha = region[:, :, 3:4] * region[:, :, 0:1]
                img[:, :, :3] = img[:, :, :3] * (1 - alpha) + col * alpha
            pil = Image.fromarray((img * 255).astype(np.uint8), "RGBA")
            a.texture(key + ":upper", pil.crop((0, 0, 20, 20)))
            a.texture(key + ":lower", pil.crop((0, 20, 20, 40)))
        up, lo = a.tex_index[key + ":upper"], a.tex_index[key + ":lower"]
        edge = a.texture("minecraft:block/dark_oak_planks")
        if "wall" in name:
            f = props.get("facing", "north")
            # the cloth hangs on the wall behind it (opposite of facing), 1/16 thick, upper half in this cell
            box = (1, 0, 14, 15, 16, 16)  # facing north: against the south wall of the cell
            faces = {k: edge for k in FACES}
            faces["north"] = up
            boxd, fd = box, {k: (faces[k], -1) for k in FACES}
            rot = {"north": 0, "east": 1, "south": 2, "west": 3}[f]
            boxd, fd = _rot_y(boxd, fd, rot)
            return [(boxd, [fd[k][0] for k in FACES], [(0, 0, 16, 16)] * 6)]
        return [((7, 0, 7, 9, 16, 9), [edge] * 6, [None] * 6), ((1, 4, 7, 15, 16, 8.5), [up] * 6, [(0, 0, 16, 16)] * 6)]


def lower_banner_state(state):
    return state.replace("_banner[", "_banner_lower[") if "[" in state else state + "_lower"


def compute_light(grid, emit, opaque):
    """Block light: BFS-equivalent max propagation (level - 1 per step, stopped by opaque blocks)."""
    em = emit[grid].astype(np.int16)
    op = opaque[grid]
    L = em.copy()
    for _ in range(15):
        n = np.zeros_like(L)
        n[1:] = np.maximum(n[1:], L[:-1])
        n[:-1] = np.maximum(n[:-1], L[1:])
        n[:, 1:] = np.maximum(n[:, 1:], L[:, :-1])
        n[:, :-1] = np.maximum(n[:, :-1], L[:, 1:])
        n[:, :, 1:] = np.maximum(n[:, :, 1:], L[:, :, :-1])
        n[:, :, :-1] = np.maximum(n[:, :, :-1], L[:, :, 1:])
        n = np.maximum(n - 1, 0)
        n[op] = 0
        newL = np.maximum(L, n)
        newL = np.maximum(newL, em)
        if np.array_equal(newL, L):
            break
        L = newL
    return L.astype(np.uint8)


@njit(cache=True)
def _lightmap(l):
    f = l / 15.0
    v = f / (4.0 - 3.0 * f)
    # brightness slider 50% ("moody" -> "bright" halfway), small ambient so 0 is not pitch black
    g = 1.0 - (1.0 - v) ** 4
    v = v + (g - v) * 0.5
    return 0.035 + 0.965 * v


@njit(cache=True)
def _sample_light(L, opq, grid, px, py, pz):
    # trilinear over cell centres, ignoring opaque cells
    sx, sy, sz = L.shape
    fx, fy, fz = px - 0.5, py - 0.5, pz - 0.5
    ix, iy, iz = int(math.floor(fx)), int(math.floor(fy)), int(math.floor(fz))
    tx, ty, tz = fx - ix, fy - iy, fz - iz
    tot = 0.0
    wsum = 0.0
    for dx in range(2):
        for dy in range(2):
            for dz in range(2):
                x, y, z = ix + dx, iy + dy, iz + dz
                if x < 0 or y < 0 or z < 0 or x >= sx or y >= sy or z >= sz:
                    continue
                if opq[grid[x, y, z]]:
                    continue
                w = (tx if dx else 1 - tx) * (ty if dy else 1 - ty) * (tz if dz else 1 - tz)
                tot += w * L[x, y, z]
                wsum += w
    if wsum < 1e-6:
        return 0.0
    return tot / wsum


@njit(cache=True)
def _box_hit(ox, oy, oz, dx, dy, dz, x0, y0, z0, x1, y1, z1):
    tmin = -1e30
    tmax = 1e30
    face = -1
    o = (ox, oy, oz)
    d = (dx, dy, dz)
    lo = (x0, y0, z0)
    hi = (x1, y1, z1)
    for k in range(3):
        if abs(d[k]) < 1e-12:
            if o[k] < lo[k] or o[k] > hi[k]:
                return 1e30, -1
        else:
            t1 = (lo[k] - o[k]) / d[k]
            t2 = (hi[k] - o[k]) / d[k]
            fa = k
            if t1 > t2:
                t1, t2 = t2, t1
            if t1 > tmin:
                tmin = t1
                # entering face: if moving +, we enter the low face
                if k == 0:
                    face = 4 if d[k] > 0 else 5
                elif k == 1:
                    face = 0 if d[k] > 0 else 1
                else:
                    face = 2 if d[k] > 0 else 3
            if t2 < tmax:
                tmax = t2
    if tmax < tmin or tmax < 0:
        return 1e30, -1
    return tmin, face


@njit(parallel=True, cache=True)
def _render(grid, boxes, nbox, btex, buv, texs, L, opq, emitter, ent_boxes, ent_cols, cam, W, H, fov, clip_y, ortho, fullbright):
    img = np.zeros((H, W, 3))
    sx, sy, sz = grid.shape
    cx, cy, cz, yaw, pitch = cam[0], cam[1], cam[2], cam[3], cam[4]
    # Minecraft: yaw 0 = +z (south), 90 = -x (west); pitch + = down
    ry = math.radians(yaw)
    rp = math.radians(pitch)
    fx = -math.sin(ry) * math.cos(rp)
    fy = -math.sin(rp)
    fz = math.cos(ry) * math.cos(rp)
    # right vector (horizontal)
    rx_, rz_ = -math.cos(ry), -math.sin(ry)
    # up = right x forward
    ux = -(rz_ * fy)
    uy = rz_ * fx - rx_ * fz
    uz = rx_ * fy
    # normalise up
    ul = math.sqrt(ux * ux + uy * uy + uz * uz)
    ux, uy, uz = ux / ul, uy / ul, uz / ul
    # flip so up has positive y when looking level
    if uy < 0:
        ux, uy, uz = -ux, -uy, -uz
    th = math.tan(math.radians(fov) / 2)
    aspect = W / H
    shade = np.array([0.5, 1.0, 0.8, 0.8, 0.62, 0.62])
    for j in prange(H):
        for i in range(W):
            u = (2 * (i + 0.5) / W - 1)
            v = (1 - 2 * (j + 0.5) / H)
            if ortho > 0:
                ox = cx + u * aspect * ortho * rx_ + v * ortho * ux
                oy = cy + v * ortho * uy
                oz = cz + u * aspect * ortho * rz_ + v * ortho * uz
                dx, dy, dz = fx, fy, fz
            else:
                ox, oy, oz = cx, cy, cz
                dx = fx + u * th * aspect * rx_ + v * th * ux
                dy = fy + v * th * uy
                dz = fz + u * th * aspect * rz_ + v * th * uz
                dl = math.sqrt(dx * dx + dy * dy + dz * dz)
                dx, dy, dz = dx / dl, dy / dl, dz / dl
            # entities
            tent = 1e30
            ecol = -1
            efc = -1
            for e in range(ent_boxes.shape[0]):
                t, fc = _box_hit(ox, oy, oz, dx, dy, dz, ent_boxes[e, 0], ent_boxes[e, 1], ent_boxes[e, 2], ent_boxes[e, 3], ent_boxes[e, 4], ent_boxes[e, 5])
                if t < tent and t > 0:
                    tent = t
                    ecol = e
                    efc = fc
            # DDA
            x = int(math.floor(ox))
            y = int(math.floor(oy))
            z = int(math.floor(oz))
            stx = 1 if dx > 0 else -1
            sty = 1 if dy > 0 else -1
            stz = 1 if dz > 0 else -1
            tdx = abs(1.0 / dx) if abs(dx) > 1e-12 else 1e30
            tdy = abs(1.0 / dy) if abs(dy) > 1e-12 else 1e30
            tdz = abs(1.0 / dz) if abs(dz) > 1e-12 else 1e30
            tmx = ((x + 1 - ox) if dx > 0 else (ox - x)) * tdx if abs(dx) > 1e-12 else 1e30
            tmy = ((y + 1 - oy) if dy > 0 else (oy - y)) * tdy if abs(dy) > 1e-12 else 1e30
            tmz = ((z + 1 - oz) if dz > 0 else (oz - z)) * tdz if abs(dz) > 1e-12 else 1e30
            hit = False
            col0 = 0.0
            col1 = 0.0
            col2 = 0.0
            tcell = 0.0
            for step in range(700):
                if tcell > tent:
                    break
                inside = x >= 0 and y >= 0 and z >= 0 and x < sx and y < sy and z < sz
                if inside and y <= clip_y:
                    s = grid[x, y, z]
                    if s != 0:
                        # test boxes, nearest first, skipping transparent texels
                        lastt = -1.0
                        for attempt in range(nbox[s]):
                            best = 1e30
                            bf = -1
                            bb = -1
                            for b in range(nbox[s]):
                                t, fc = _box_hit(ox, oy, oz, dx, dy, dz, x + boxes[s, b, 0], y + boxes[s, b, 1], z + boxes[s, b, 2],
                                                 x + boxes[s, b, 3], y + boxes[s, b, 4], z + boxes[s, b, 5])
                                if t > lastt + 1e-7 and t < best and fc >= 0:
                                    best = t
                                    bf = fc
                                    bb = b
                            if bb < 0 or best > tent:
                                break
                            ti = btex[s, bb, bf]
                            if ti < 0:
                                lastt = best
                                continue
                            hx = ox + dx * best
                            hy = oy + dy * best
                            hz = oz + dz * best
                            if buv[s, bb, bf, 0] >= 0:
                                lx0 = x + boxes[s, bb, 0]
                                ly0 = y + boxes[s, bb, 1]
                                lz0 = z + boxes[s, bb, 2]
                                ex = max(1e-6, boxes[s, bb, 3] - boxes[s, bb, 0])
                                ey = max(1e-6, boxes[s, bb, 4] - boxes[s, bb, 1])
                                ez = max(1e-6, boxes[s, bb, 5] - boxes[s, bb, 2])
                                if bf <= 1:
                                    fs, ft = (hx - lx0) / ex, (hz - lz0) / ez
                                elif bf <= 3:
                                    fs, ft = (hx - lx0) / ex, 1 - (hy - ly0) / ey
                                else:
                                    fs, ft = (hz - lz0) / ez, 1 - (hy - ly0) / ey
                                fs = min(0.999, max(0.0, fs))
                                ft = min(0.999, max(0.0, ft))
                                uu = buv[s, bb, bf, 0] + fs * (buv[s, bb, bf, 2] - buv[s, bb, bf, 0])
                                vv = buv[s, bb, bf, 1] + ft * (buv[s, bb, bf, 3] - buv[s, bb, bf, 1])
                            elif bf <= 1:
                                uu, vv = hx - math.floor(hx), hz - math.floor(hz)
                            elif bf <= 3:
                                uu, vv = hx - math.floor(hx), 1 - (hy - math.floor(hy))
                            else:
                                uu, vv = hz - math.floor(hz), 1 - (hy - math.floor(hy))
                            if buv[s, bb, bf, 0] < 0 and hy - y >= 0.9999 and bf >= 2:
                                vv = 0.0
                            px = min(15, max(0, int(uu * 16)))
                            py = min(15, max(0, int(vv * 16)))
                            a = texs[ti, py, px, 3]
                            if a < 0.5:
                                lastt = best
                                continue
                            nx, ny, nz = 0.0, 0.0, 0.0
                            if bf == 0:
                                ny = -1.0
                            elif bf == 1:
                                ny = 1.0
                            elif bf == 2:
                                nz = -1.0
                            elif bf == 3:
                                nz = 1.0
                            elif bf == 4:
                                nx = -1.0
                            else:
                                nx = 1.0
                            lv = _sample_light(L, opq, grid, hx + nx * 0.5, hy + ny * 0.5, hz + nz * 0.5)
                            if emitter[s] > 0 or fullbright:
                                lv = 15.0
                            br = _lightmap(lv) * shade[bf]
                            warm = lv / 15.0
                            col0 = texs[ti, py, px, 0] * br * (1.0 + 0.0 * warm)
                            col1 = texs[ti, py, px, 1] * br * (1.0 - 0.06 * warm)
                            col2 = texs[ti, py, px, 2] * br * (1.0 - 0.18 * warm)
                            hit = True
                            break
                        if hit:
                            break
                # advance
                if tmx < tmy and tmx < tmz:
                    tcell = tmx
                    x += stx
                    tmx += tdx
                elif tmy < tmz:
                    tcell = tmy
                    y += sty
                    tmy += tdy
                else:
                    tcell = tmz
                    z += stz
                    tmz += tdz
                if (x < -2 and stx < 0) or (y < -2 and sty < 0) or (z < -2 and stz < 0) or (x > sx + 1 and stx > 0) or (y > sy + 1 and sty > 0) or (z > sz + 1 and stz > 0):
                    break
            if not hit and ecol >= 0:
                hx = ox + dx * tent
                hy = oy + dy * tent
                hz = oz + dz * tent
                nx, ny, nz = NORMALS_J[efc, 0], NORMALS_J[efc, 1], NORMALS_J[efc, 2]
                lv = _sample_light(L, opq, grid, hx + nx * 0.5, hy + ny * 0.5, hz + nz * 0.5)
                br = _lightmap(lv) * shade[efc]
                col0 = ent_cols[ecol, 0] * br
                col1 = ent_cols[ecol, 1] * br
                col2 = ent_cols[ecol, 2] * br
                hit = True
            if hit:
                img[j, i, 0] = col0
                img[j, i, 1] = col1
                img[j, i, 2] = col2
            else:
                img[j, i, 0] = 0.01
                img[j, i, 1] = 0.01
                img[j, i, 2] = 0.015
    return img


NORMALS_J = NORMALS


class Scene:
    def __init__(self, blocks, assets, entity_data=None):
        """blocks: {(x, y, z): state string} in world coordinates."""
        self.table = StateTable(assets)
        xs = [p[0] for p in blocks]
        ys = [p[1] for p in blocks]
        zs = [p[2] for p in blocks]
        self.origin = (min(xs) - 1, min(ys) - 1, min(zs) - 1)
        size = (max(xs) - min(xs) + 3, max(ys) - min(ys) + 4, max(zs) - min(zs) + 3)
        self.grid = np.zeros(size, dtype=np.int32)
        ox, oy, oz = self.origin
        extra = {}
        for (x, y, z), s in blocks.items():
            self.grid[x - ox, y - oy, z - oz] = self.table.id(s)
            if "wall_banner" in s:
                below = (x, y - 1, z)
                if below not in blocks or blocks[below].endswith(":air"):
                    extra[below] = s
        for (x, y, z), s in extra.items():
            name, props = parse_state(s)
            sid = self.table.id(s)
            key = "lower:" + s
            if key not in self.table.ids:
                upper = self.table.boxes[sid][0]
                tex = list(upper[1])
                lo = assets.tex_index["banner:" + s + ":lower"]
                tex = [lo if t == assets.tex_index["banner:" + s + ":upper"] else t for t in tex]
                i = len(self.table.boxes)
                self.table.ids[key] = i
                self.table.boxes.append([(upper[0], tex, upper[2])])
                self.table.emit.append(0)
                self.table.opaque.append(False)
            self.grid[x - ox, y - oy, z - oz] = self.table.ids[key]
        n = len(self.table.boxes)
        mb = StateTable.MAXB
        self.boxes = np.zeros((n, mb, 6))
        self.nbox = np.zeros(n, dtype=np.int32)
        self.btex = -np.ones((n, mb, 6), dtype=np.int32)
        self.buv = -np.ones((n, mb, 6, 4))
        for i, bl in enumerate(self.table.boxes):
            self.nbox[i] = len(bl)
            for b, (box, tex, uvs) in enumerate(bl):
                self.boxes[i, b] = np.array(box) / 16.0
                self.btex[i, b] = tex
                for f in range(6):
                    if uvs[f] is not None:
                        self.buv[i, b, f] = np.array(uvs[f]) / 16.0
        self.texs = np.stack(assets.textures)
        self.emit = np.array(self.table.emit, dtype=np.int16)
        self.opq = np.array(self.table.opaque, dtype=np.bool_)
        self.L = compute_light(self.grid, self.emit, self.opq)
        self.ents = []

    def light_at(self, x, y, z):
        ox, oy, oz = self.origin
        return int(self.L[x - ox, y - oy, z - oz])

    def add_entity(self, x0, y0, z0, x1, y1, z1, rgb):
        self.ents.append((x0, y0, z0, x1, y1, z1, rgb))

    def add_player(self, x, y, z, coat=(0.2, 0.2, 0.35), sit=False):
        """A player box model. With sit=True, (x, y, z) is the chair (block centre, chair block y) and the
        player faces north (-z) in the vanilla riding pose: feet 0.125 below the chair block, the legs
        straight forward at hip height (feet + 0.75), as the client draws a passenger."""
        if sit:
            f = y - 0.125
            self.add_entity(x - 0.25, f + 0.5, z - 0.85, x + 0.25, f + 0.75, z + 0.1, (0.18, 0.18, 0.28))   # thighs forward
            self.add_entity(x - 0.25, f + 0.75, z - 0.15, x + 0.25, f + 1.5, z + 0.15, coat)
            self.add_entity(x - 0.25, f + 1.5, z - 0.25, x + 0.25, f + 2.0, z + 0.25, (0.85, 0.66, 0.52))
            return
        self.add_entity(x - 0.25, y, z - 0.15, x + 0.25, y + 0.75, z + 0.15, (0.18, 0.18, 0.28))  # legs
        self.add_entity(x - 0.25, y + 0.75, z - 0.15, x + 0.25, y + 1.45, z + 0.15, coat)
        self.add_entity(x - 0.25, y + 1.45, z - 0.25, x + 0.25, y + 1.95, z + 0.25, (0.85, 0.66, 0.52))

    def render(self, x, y, z, yaw, pitch, W=960, H=540, fov=70, clip_y=10 ** 6, ortho=0.0, path=None, fullbright=False):
        ox, oy, oz = self.origin
        cam = np.array([x - ox, y - oy, z - oz, yaw, pitch], dtype=np.float64)
        if self.ents:
            eb = np.array([[e[0] - ox, e[1] - oy, e[2] - oz, e[3] - ox, e[4] - oy, e[5] - oz] for e in self.ents], dtype=np.float64)
            ec = np.array([e[6] for e in self.ents], dtype=np.float64)
        else:
            eb = np.zeros((0, 6))
            ec = np.zeros((0, 3))
        ss = 2
        img = _render(self.grid, self.boxes, self.nbox, self.btex, self.buv, self.texs, self.L, self.opq, self.emit, eb, ec, cam,
                      W * ss, H * ss, fov, clip_y - oy if clip_y < 10 ** 6 else 10 ** 6, ortho, fullbright)
        img = np.clip(img, 0, 1) ** (1 / 1.0)
        pil = Image.fromarray((img * 255).astype(np.uint8), "RGB").resize((W, H), Image.LANCZOS)
        if path:
            pil.save(path)
        return pil
