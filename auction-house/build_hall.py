"""
THE SECRET EXCHANGE - generator of the Underground Auction hall (BlackMarket 1.0.5+; called the
Obsidian Exchange II up to 1.0.6). The world and file names stay obsidian_exchange_v2 for compatibility.

One grand chamber and nothing else: players appear in their seats. Everything is written here block by
block, in world coordinates of the void world 'obsidian_exchange_v2'. Running it writes

  out/obsidian_exchange_v2.schem       Sponge schematic v2 (WorldEdit / FAWE), paste origin 0 64 0
  out/obsidian_exchange_v2-arena.yml   arena + sitting seats + dynamic chairs + lighting cues + timeline
                                       for /blackmarket setup import obsidian_exchange_v2
  out/venue_v2.json                    every position (seats, NPCs, cameras, lights) for docs and QA

Directions: north = -z (the stage), south = +z (the VIP balcony). The pit in front of the stage has its
floor at y 63 (feet 64). Chairs are the seats: an audience position is the chair block itself.
"""
import json
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.join(HERE, "tools"))

from blocks import World, yaw_to, pitch_to, name_of, props_of, is_full_solid  # noqa: E402

W = World()

WORLD = "obsidian_exchange_v2"   # internal name of the world and the arena file (kept for compatibility)
BRAND = "The Secret Exchange"     # the name players see
BRAND_TITLE = "THE SECRET EXCHANGE"
DATA_VERSION = 4671          # Minecraft 1.21.11
ORIGIN = (0, 64, 0)

# ------------------------------------------------------------------ dimensions
XI = 15                      # interior x -15..15 (wall plane at +-16, shell to +-18)
Z_N = -32                    # interior north end (stage backdrop at -33)
Z_S = 17                     # interior south end (rear wall at 18)
Y_TOP = 103                  # top of the shell
CORNICE = 86
STAGE_TOP = 66               # stage floor block; feet 67
PIT_TOP = 63                 # pit floor block; feet 64
ARCH_Z = (-14, -13)          # the great arch wall
ARCH_HALF = 12               # opening x -12..12
ARCH_APEX = 88
ROWS = 7                     # stalls rows; row k: chair z -4+2k, chair y 64+k
LEFT = [-2, -3, -4, -5, -6, -7]     # seat x, inner to outer
RIGHT = [2, 3, 4, 5, 6, 7]
PROM_TOP = 70                # rear promenade floor block (feet 71), z 9..12
BALC_TOP = 75                # balcony floor block (feet 76), z 11..17
VIP_ROWS = [(13, 76, 12), (15, 77, 14)]            # (chair z, chair y, legroom z)
VIP_X = [-10, -9, -6, -5, 5, 6, 9, 10]
BAYS = [-8, -2, 4, 10]       # pilaster lines along the side walls
RIBS_Z = [-31, -25, -19, -13, -8, -2, 4, 10, 16]
RIBS_X = [-12, -6, 0, 6, 12]
DISPLAY = (0.5, 69.0, -11.5)  # on top of the pedestal column (0, 67..68, -12)
CHAIR = "crimson_stairs[facing=south,half=bottom,shape=straight,waterlogged=false]"


def stairs(mat, facing, half="bottom", shape="straight"):
    return f"{mat}_stairs[facing={facing},half={half},shape={shape},waterlogged=false]"


def slab(mat, t="bottom"):
    return f"{mat}_slab[type={t},waterlogged=false]"


def lantern(hanging=False, kind="lantern"):
    return f"{kind}[hanging={'true' if hanging else 'false'},waterlogged=false]"


def chain(axis="y"):
    return f"iron_chain[axis={axis},waterlogged=false]"


def light(level):
    return f"light[level={level},waterlogged=false]"


def candles(n=3, color=""):
    return f"{color + '_' if color else ''}candle[candles={n},lit=true,waterlogged=false]"


def vault_h(x):
    """Lowest solid block of the vault above interior column x (its surface)."""
    return 87 + int(math.floor(13 * math.sqrt(max(0.0, 1 - (x / 15.5) ** 2))))


def row_top(z):
    """Floor block height of the stalls at z (outside the stage and the promenade)."""
    if z <= -6:
        return PIT_TOP
    k = (z + 5) // 2
    if k <= 0:
        return PIT_TOP
    if k < ROWS:
        return PIT_TOP + k
    return PROM_TOP


# the four-pointed star of the Black Market (the chat mark), 9 x 9: '#' outline, '*' fill, 'O' heart
STAR = [
    "....#....",
    "....#....",
    "...#*#...",
    "..#***#..",
    "##**O**##",
    "..#***#..",
    "...#*#...",
    "....#....",
    "....#....",
]

BIG_STAR = [
    ".......#.......",
    ".......#.......",
    "......###......",
    "......#*#......",
    ".....#***#.....",
    "....#*****#....",
    "..##*******##..",
    "###****O****###",
    "..##*******##..",
    "....#*****#....",
    ".....#***#.....",
    "......#*#......",
    "......###......",
    ".......#.......",
    ".......#.......",
]

RED_DRAPE = [("stripe_center", "black"), ("border", "yellow"), ("triangles_bottom", "yellow")]
PURPLE_DRAPE = [("border", "yellow"), ("stripe_bottom", "black"), ("triangles_bottom", "yellow")]
VALANCE = [("border", "yellow"), ("triangles_bottom", "yellow"), ("stripe_top", "black")]
EMBLEM_BANNER = [("rhombus", "yellow"), ("circle", "purple"), ("border", "black"), ("triangles_bottom", "black")]


# ================================================================== shell, floors, stalls

def shell():
    W.fill(-18, 59, Z_N - 3, 18, Y_TOP, Z_S + 4, "deepslate_bricks")
    for x in range(-XI, XI + 1):
        top = vault_h(x)
        W.air(x, 64, Z_N, x, top - 1, Z_S)
    # the stalls, the stage and the promenade are carved out of a solid base below y 64
    W.fill(-XI, 59, Z_N, XI, 63, Z_S, "deepslate_bricks")


def floors():
    for x in range(-XI, XI + 1):
        for z in range(-12, 9):
            top = row_top(z)
            if top > PIT_TOP:
                W.fill(x, 64, z, x, top, z, "deepslate_bricks")
    # the pit: a chequer of polished blackstone and deepslate, a gilded line down the middle
    for x in range(-XI, XI + 1):
        for z in range(-12, -5):
            st = "polished_blackstone" if (x + z) % 2 == 0 else "polished_deepslate"
            if abs(x) >= 14 or z == -6:
                st = "polished_blackstone_bricks"
            if x == 0:
                st = "gilded_blackstone" if z % 2 == 0 else "chiseled_polished_blackstone"
            W.set(x, PIT_TOP, z, st)
    # stalls treads: dark oak with red carpet; risers of polished blackstone
    for k in range(ROWS):
        top = PIT_TOP + k
        for z in (-5 + 2 * k, -4 + 2 * k):
            for x in range(-XI, XI + 1):
                W.set(x, top, z, "dark_oak_planks")
                if k > 0 and z == -5 + 2 * k:
                    W.set(x, top - 1, z, "polished_blackstone")
    # aisles: centre (x -1..1) and sides (x +-8..+-10): a step and a carpet on every row
    for k in range(ROWS + 1):
        top = PIT_TOP + k if k < ROWS else PROM_TOP
        zs = -5 + 2 * k
        for x in list(range(-1, 2)) + [-10, -9, -8, 8, 9, 10]:
            if k > 0:
                W.set(x, top, zs, stairs("polished_blackstone", "south"))
            if zs + 1 <= 8:
                W.set(x, top, zs + 1, "polished_blackstone")
                W.set(x, top + 1, zs + 1, "red_carpet")
    # the seat rows get a carpet in front of each chair (the legroom)
    for k in range(ROWS):
        top = PIT_TOP + k
        for x in LEFT + RIGHT:
            W.set(x, top + 1, -5 + 2 * k, "red_carpet")
    # side terraces: polished deepslate, a standing lamp on every second row near the wall
    for k in range(ROWS):
        top = PIT_TOP + k
        for z in (-5 + 2 * k, -4 + 2 * k):
            for x in list(range(-15, -10)) + list(range(11, 16)):
                W.set(x, top, z, "dark_oak_planks" if z == -4 + 2 * k else "polished_blackstone")
        if k % 2 == 1:
            for sx in (-13, 13):
                z = -4 + 2 * k
                W.set(sx, top + 1, z, "dark_oak_fence")
                W.set(sx, top + 2, z, "dark_oak_fence")
                W.set(sx, top + 3, z, lantern(False))
    # promenade behind the last row
    for x in range(-XI, XI + 1):
        for z in range(9, 13):
            W.fill(x, 64, z, x, PROM_TOP, z, "deepslate_bricks")
            st = "polished_blackstone" if (x + z) % 2 == 0 else "polished_deepslate"
            if x == 0:
                st = "gilded_blackstone"
            W.set(x, PROM_TOP, z, st)
        for z in range(13, Z_S + 1):
            W.fill(x, 64, z, x, BALC_TOP - 2, z, "deepslate_bricks")


SEATS = []
GROUPS = []


def seat_groups():
    """Rows front to back, each row a left and a right group of 6 (inner seats first); then the VIP rows."""
    SEATS.clear()
    GROUPS.clear()
    for k in range(ROWS):
        cz = -4 + 2 * k
        cy = 64 + k
        for side, xs in (("left", LEFT), ("right", RIGHT)):
            gi = len(GROUPS)
            GROUPS.append({"name": f"Row {k + 1} {side}", "seats": len(xs), "always": gi == 0})
            for x in xs:
                SEATS.append({"x": x + 0.5, "y": float(cy), "z": cz + 0.5, "yaw": 180.0, "pitch": 0.0, "group": gi,
                              "chair": (x, cy, cz, CHAIR)})
    for r, (cz, cy, _) in enumerate(VIP_ROWS):
        gi = len(GROUPS)
        GROUPS.append({"name": f"VIP balcony row {'AB'[r]}", "seats": len(VIP_X), "always": False})
        order = sorted(VIP_X, key=lambda v: (abs(v), v))
        for x in order:
            SEATS.append({"x": x + 0.5, "y": float(cy), "z": cz + 0.5, "yaw": 180.0, "pitch": 0.0, "group": gi,
                          "chair": (x, cy, cz, CHAIR)})


def place_chairs(shown_groups):
    for s in SEATS:
        x, y, z, st = s["chair"]
        W.set(x, y, z, st if s["group"] in shown_groups else "air")


def groups_for(n):
    shown, total = set(), 0
    for gi, g in enumerate(GROUPS):
        if g["always"] or total < n:
            shown.add(gi)
            total += g["seats"]
    return shown


# ================================================================== walls

def side_walls():
    for sgn in (-1, 1):
        wx = 16 * sgn      # wall plane
        px = 15 * sgn      # pilasters and cornice project into this column
        rx = 17 * sgn      # arcade depth
        # bays: lower panelling, opera boxes, clerestory windows
        bay_edges = [-13] + BAYS + [17]
        for bi in range(len(bay_edges) - 1):
            z0, z1 = bay_edges[bi] + 1, bay_edges[bi + 1] - 1
            if z1 - z0 < 2:
                continue
            for z in range(z0, z1 + 1):
                base = row_top(min(z, 12)) + 1 if z <= 12 else BALC_TOP + 1
                # wainscot to y 72: a frame of stripped dark oak around a arcadeed dark oak panel
                for y in range(base, 73):
                    edge = z in (z0, z1) or y in (base, 72)
                    W.set(wx, y, z, "stripped_dark_oak_wood" if edge else "air")
                    if not edge:
                        W.set(rx, y, z, "dark_oak_planks")
                W.set(px, base, z, stairs("polished_blackstone", "west" if sgn < 0 else "east"))
            # a sconce in the middle of each bay
            zc = (z0 + z1) // 2
            sy = 71
            if row_top(min(zc, 12)) + 1 <= sy - 2:
                W.set(px, sy, zc, "polished_blackstone_wall")
                W.set(px, sy - 1, zc, lantern(True))
            # opera boxes in the three hall bays
            if bay_edges[bi] in (-8, -2, 4):
                opera_box(sgn, z0, z1)
            # clerestory: an arched window of purple glass, lit from behind
            if z1 - z0 >= 3:
                zc0, zc1 = z0 + 1, z1 - 1
                for z in range(zc0, zc1 + 1):
                    for y in range(80, 85):
                        if y == 84 and z not in range(zc0 + 1, zc1):
                            W.set(wx, y, z, "chiseled_deepslate")
                            continue
                        W.set(wx, y, z, "purple_stained_glass" if (y + z) % 3 else "magenta_stained_glass")
                        W.set(rx, y, z, "crying_obsidian")
                    W.set(wx, 79, z, "polished_deepslate_slab[type=top,waterlogged=false]".replace("polished_deepslate_slab", "polished_deepslate_slab"))
                for y in range(79, 86):
                    W.set(wx, y, zc0 - 1, "chiseled_deepslate")
                    W.set(wx, y, zc1 + 1, "chiseled_deepslate")
        # pilasters: giant order from the floor to the cornice
        for b in BAYS:
            base = row_top(min(b, 12))
            for y in range(base + 1, CORNICE):
                st = "polished_deepslate"
                if y in (base + 1, base + 2):
                    st = "polished_blackstone_bricks"
                elif (y - base) % 7 == 0:
                    st = "gilded_blackstone"
                elif y >= CORNICE - 2:
                    st = "chiseled_polished_blackstone"
                W.set(px, y, b, st)
                W.set(wx, y, b, "polished_blackstone_bricks")
            # capital flare
            W.set(px, CORNICE - 1, b - 1, stairs("polished_blackstone", "south", "top"))
            W.set(px, CORNICE - 1, b + 1, stairs("polished_blackstone", "north", "top"))
            W.set(14 * sgn, CORNICE - 1, b, stairs("polished_blackstone", "west" if sgn < 0 else "east", "top"))
        # cornice along the whole wall, hall and stage house
        for z in range(Z_N, Z_S + 1):
            if ARCH_Z[0] <= z <= ARCH_Z[1]:
                continue
            W.set(px, CORNICE, z, "polished_blackstone")
            W.set(px, CORNICE + 1, z, stairs("deepslate_tile", "west" if sgn < 0 else "east", "top"))
            W.set(14 * sgn, CORNICE + 1, z, stairs("polished_blackstone", "west" if sgn < 0 else "east", "top") if z % 3 else "gilded_blackstone")
            if W.get(14 * sgn, CORNICE + 1, z) == "minecraft:gilded_blackstone":
                W.set(14 * sgn, CORNICE + 1, z, stairs("polished_blackstone", "west" if sgn < 0 else "east", "top"))


def opera_box(sgn, z0, z1):
    """A decorative box on the wall: projecting floor on corbels, balustrade, pillars, canopy, drapes."""
    wx, rx = 16 * sgn, 17 * sgn
    fx = 14 * sgn          # front line
    inward = "east" if sgn < 0 else "west"
    outward = "west" if sgn < 0 else "east"
    zs = range(z0, z1 + 1)
    for z in zs:
        for x in range(min(fx, rx), max(fx, rx) + 1):
            W.set(x, 73, z, "dark_oak_planks")
            for y in range(74, 79):
                W.set(x, y, z, "air")
            W.set(x, 74, z, "red_carpet") if abs(x) in (15, 16) else None
        W.set(fx, 72, z, stairs("polished_blackstone", outward, "top"))
        W.set(15 * sgn, 72, z, "polished_blackstone")
        W.set(rx, 74, z, "purple_wool")
        for y in range(75, 79):
            W.set(rx, y, z, "purple_wool" if (z + y) % 4 else "purple_terracotta")
        W.set(fx, 74, z, "polished_blackstone_wall")
        # canopy
        for x in range(min(fx, rx), max(fx, rx) + 1):
            W.set(x, 79, z, "crimson_planks")
        W.set(fx, 79, z, stairs("crimson", outward, "top"))
        W.set(fx, 80, z, slab("crimson"))
    for z in (z0, z1):
        for y in range(74, 79):
            W.set(fx, y, z, "stripped_dark_oak_wood")
        W.banner(fx - sgn, 79, z, "purple", inward, PURPLE_DRAPE)
    zc = (z0 + z1) // 2
    W.set(15 * sgn, 78, zc, lantern(True))
    for z in (zc - 1, zc + 1):
        if z0 < z < z1:
            W.set(16 * sgn, 75, z, stairs("crimson", "south"))
    W.set(fx, 75, zc, "air")


def rear():
    """Promenade wall, the VIP balcony, and the rear wall with the rose window."""
    # promenade back wall (under the balcony): panelling and two portrait frames
    for x in range(-XI, XI + 1):
        for y in range(PROM_TOP + 1, BALC_TOP - 1):
            edge = y in (PROM_TOP + 1, BALC_TOP - 2) or x % 6 == 0
            W.set(x, y, 13, "stripped_dark_oak_wood" if edge else "dark_oak_planks")
        W.set(x, BALC_TOP - 1, 11, "polished_blackstone")
        W.set(x, BALC_TOP - 1, 12, "dark_oak_planks")
        W.set(x, BALC_TOP - 2, 12, light(11) if x % 5 == 0 else "air")
    # balcony: floor, raised second row, parapet with a gilded dentil line
    for x in range(-XI, XI + 1):
        for z in range(11, Z_S + 1):
            W.set(x, BALC_TOP, z, "dark_oak_planks")
        for z in range(14, Z_S + 1):
            W.set(x, BALC_TOP + 1, z, "dark_oak_planks")
        W.set(x, BALC_TOP, 11, "polished_blackstone_bricks")
        W.set(x, BALC_TOP - 1, 11, "gilded_blackstone" if x % 3 == 0 else "polished_blackstone")
        W.set(x, BALC_TOP + 1, 11, slab("polished_blackstone"))
        W.set(x, BALC_TOP - 1, 10, stairs("polished_blackstone", "south", "top"))
    for x in range(-XI, XI + 1):
        W.set(x, BALC_TOP + 1, 12, "red_carpet")
        W.set(x, BALC_TOP + 1, 13, "red_carpet") if x not in VIP_X else None
        W.set(x, BALC_TOP + 2, 14, "red_carpet")
        if x not in VIP_X:
            W.set(x, BALC_TOP + 2, 15, "red_carpet")
        W.set(x, BALC_TOP + 2, 16, "red_carpet")
    # the balcony front is draped: red and purple banners under the parapet
    for x in range(-14, 15, 3):
        red = (x // 3) % 2 == 0
        W.banner(x, BALC_TOP - 1, 10, "red" if red else "purple", "north", RED_DRAPE if red else PURPLE_DRAPE)
    # columns under the balcony front
    for sx in (-12, -4, 4, 12):
        for y in range(PROM_TOP + 1, BALC_TOP - 1):
            W.set(sx, y, 11, "stripped_dark_oak_wood")
        W.set(sx, BALC_TOP - 2, 10, stairs("polished_blackstone", "south", "top"))
    # VIP tables between the pairs, with candles
    for (cz, cy, _lz) in VIP_ROWS:
        for tx in (-7, 7):
            W.set(tx, cy, cz, slab("polished_blackstone", "top"))
            W.set(tx, cy + 1, cz, candles(3, "purple"))
        W.set(0, cy, cz, slab("polished_blackstone", "top"))
        W.set(0, cy + 1, cz, candles(4, "yellow"))
    # rear wall above the balcony: panelling, drapes, then the rose window
    for x in range(-XI, XI + 1):
        for y in range(BALC_TOP + 2, 84):
            edge = y in (BALC_TOP + 2, 83) or x % 5 == 0
            W.set(x, y, 18, "stripped_dark_oak_wood" if edge else "dark_oak_planks")
    for x in (-14, -8, 8, 14):
        W.banner(x, 83, 17, "red", "north", RED_DRAPE)
    cx, cy, r = 0, 90, 5.5
    for x in range(-7, 8):
        for y in range(83, 98):
            d = math.hypot(x, y - cy)
            if d <= r + 1.2 and y >= 84:
                if d > r:
                    W.set(x, y, 18, "chiseled_polished_blackstone" if (x + y) % 2 else "gilded_blackstone")
                    continue
                ang = math.degrees(math.atan2(y - cy, x)) % 360
                spoke = min(ang % 45, 45 - ang % 45) < 6 and d > 1.6
                if d <= 1.6:
                    st = "yellow_stained_glass"
                elif spoke:
                    st = "black_stained_glass"
                elif d > r - 1.3:
                    st = "magenta_stained_glass"
                else:
                    st = "purple_stained_glass"
                W.set(x, y, 18, st)
                W.set(x, y, 19, "pearlescent_froglight" if d > 1.6 else "ochre_froglight")
    # VIP walkway lights
    for x in (-12, -3, 3, 12):
        W.set(x, 80, 16, light(12))


# ================================================================== the great arch and the stage

def great_arch():
    z0, z1 = ARCH_Z
    for x in range(-XI, XI + 1):
        for y in range(64, vault_h(x)):
            inside = abs(x) <= ARCH_HALF and y < arch_curve(x)
            for z in (z0, z1):
                if not inside:
                    W.set(x, y, z, "deepslate_tiles" if z == z1 else "deepslate_bricks")
    # the archivolt: a ring of voussoirs, a gilded joint every third, the keystone with the star
    for x in range(-ARCH_HALF - 1, ARCH_HALF + 2):
        top = arch_curve(x)
        for y in (top, top + 1):
            if y < vault_h(x) and abs(x) <= ARCH_HALF + 1:
                W.set(x, y, z1, "chiseled_polished_blackstone" if x % 3 == 0 else "polished_blackstone_bricks")
        if abs(x) <= ARCH_HALF:
            W.set(x, top, z1 + 1, stairs("polished_blackstone", "north", "top"))
    # piers: polished blackstone with gilded bands, bases and capitals
    for sx in (-1, 1):
        for x in (13 * sx, 14 * sx):
            for y in range(64, arch_curve(12) + 1):
                st = "polished_blackstone_bricks"
                if y in (64, 65):
                    st = "polished_blackstone"
                elif y % 6 == 0:
                    st = "gilded_blackstone"
                W.set(x, y, z1 + 1, st)
        W.set(13 * sx, 66, z1 + 1, "chiseled_polished_blackstone")
    # tympanum above the arch: deepslate tiles with the Black Market star on a dark roundel
    cy = 94
    for x in range(-7, 8):
        for y in range(cy - 6, cy + 7):
            d = math.hypot(x, y - cy)
            if y >= vault_h(x):
                continue
            if d <= 5.7:
                W.set(x, y, z1, "polished_blackstone")
            elif d <= 6.6:
                W.set(x, y, z1, "chiseled_polished_blackstone")
    for r, line in enumerate(STAR):
        for c, ch in enumerate(line):
            x, y = c - 4, cy + 4 - r
            if ch == "#":
                W.set(x, y, z1 + 1, "gold_block")
            elif ch == "*":
                W.set(x, y, z1 + 1, "gilded_blackstone")
            elif ch == "O":
                W.set(x, y, z1 + 1, "amethyst_block")
    # banners of the house on the piers
    for sx in (-1, 1):
        W.banner(13 * sx, 78, z1 + 2, "black", "south", EMBLEM_BANNER)
        W.banner(14 * sx, 75, z1 + 2, "purple", "south", PURPLE_DRAPE)


def arch_curve(x):
    """Inner height of the great arch at column x: a tall semi-ellipse from the piers (y 74) to y 88."""
    if abs(x) > ARCH_HALF:
        return 64
    return 74 + int(math.floor(14 * math.sqrt(max(0.0, 1 - (x / (ARCH_HALF + 0.6)) ** 2))))


def stage():
    # the stage floor, its front and the curved apron
    for x in range(-XI, XI + 1):
        for z in range(Z_N, -12):
            W.fill(x, 64, z, x, STAGE_TOP, z, "deepslate_bricks")
            edge = abs(x) >= 14 or z in (Z_N, -13)
            W.set(x, STAGE_TOP, z, "polished_blackstone" if edge else ("dark_oak_planks" if (x + 100) % 4 else "stripped_dark_oak_wood"))
    for x in range(-5, 6):
        for z in range(-12, -8):
            if x * x + (z + 13) ** 2 <= 20:
                W.fill(x, 64, z, x, STAGE_TOP, z, "deepslate_bricks")
                rim = (abs(x) + 1) ** 2 + (z + 12) ** 2 > 20 or (x * x + (z + 12) ** 2 > 20)
                W.set(x, STAGE_TOP, z, "polished_blackstone" if rim else "dark_oak_planks")
                W.set(x, 65, z, "polished_blackstone_bricks")
                W.set(x, 64, z, "polished_blackstone")
    # stage front face (outside the apron): polished blackstone bricks, a gilded joint every 4
    for x in range(-XI, XI + 1):
        if W.get(x, STAGE_TOP, -12) not in (None, "minecraft:air") and abs(x) <= 5:
            continue
        for y in (64, 65):
            W.set(x, y, -13, "gilded_blackstone" if x % 4 == 0 and y == 65 else "polished_blackstone_bricks")
    # steps up to the stage at both sides
    for sx in (-1, 1):
        for x in (9 * sx, 10 * sx):
            W.set(x, 64, -12, stairs("polished_blackstone", "north"))
            W.set(x, 65, -12, "air")
            W.set(x, 65, -13, stairs("polished_blackstone", "north"))
            W.set(x, 64, -13, "polished_blackstone")
    # the pedestal: chiseled heart, stepped base, a gold cap ring
    W.set(0, 67, -12, "polished_blackstone_bricks")
    W.set(0, 68, -12, "chiseled_polished_blackstone")
    W.set(-1, 67, -12, stairs("polished_blackstone", "east"))
    W.set(1, 67, -12, stairs("polished_blackstone", "west"))
    W.set(0, 67, -11, stairs("polished_blackstone", "north"))
    W.set(0, 67, -13, stairs("polished_blackstone", "south"))
    for dx, dz in ((-1, -1), (1, -1), (-1, 1), (1, 1)):
        W.set(dx, 67, -12 + dz, "gilded_blackstone")
        W.set(dx, 68, -12 + dz, candles(3, "purple") if dx < 0 else candles(3, "yellow"))
    # the auctioneer's podium: a raised platform with a lectern and a gilded front
    for x in range(5, 9):
        for z in range(-17, -13):
            W.set(x, 67, z, "dark_oak_planks" if 5 < x < 8 and -17 < z < -14 else "polished_blackstone")
    W.set(6, 68, -14, "lectern[facing=north,has_book=false,powered=false]")
    W.set(7, 68, -14, slab("dark_oak", "top"))
    W.set(7, 69, -14, candles(2, "yellow"))
    W.set(5, 68, -14, slab("dark_oak", "top"))
    W.set(5, 69, -14, candles(2, "purple"))
    for x in (5, 6, 7, 8):
        W.set(x, 67, -13, stairs("dark_oak", "north"))
    W.set(6, 67, -13, "gilded_blackstone")
    # proscenium curtains behind the arch (open), red with folds; a valance of banners
    for sx in (-1, 1):
        for x in (10 * sx, 11 * sx, 12 * sx):
            for y in range(67, arch_curve(x) + 1):
                fold = (y + abs(x)) % 3
                W.set(x, y, -15, "red_wool" if fold else "red_terracotta")
        for y in range(67, arch_curve(9) - 2):
            W.set(9 * sx, y, -15, "red_wool" if y % 2 else "red_terracotta") if y > 72 else None
    for x in range(-ARCH_HALF, ARCH_HALF + 1):
        top = arch_curve(x)
        W.set(x, top - 1, -15, "red_wool")
        W.set(x, top - 2, -15, "red_wool")
        if abs(x) <= 8 and x % 2 == 0:
            W.banner(x, top - 2, -14, "red", "south", VALANCE)
    # the backdrop: a tall arched niche of purple velvet with the great star, flanked by columns
    bz = Z_N
    for x in range(-XI, XI + 1):
        for y in range(STAGE_TOP + 1, 90):
            W.set(x, y, bz - 1, "deepslate_tiles")
    for x in range(-6, 7):
        top = 76 + int(math.floor(8 * math.sqrt(max(0.0, 1 - (x / 6.6) ** 2))))
        for y in range(STAGE_TOP + 1, top + 1):
            W.set(x, y, bz - 1, "purple_wool")
        W.set(x, top + 1, bz - 1, "chiseled_polished_blackstone")
        W.set(x, top + 2, bz - 1, "polished_blackstone_bricks")
    for r, line in enumerate(BIG_STAR):
        for c, ch in enumerate(line):
            if ch == ".":
                continue
            st = {"#": "gold_block", "*": "gilded_blackstone", "O": "amethyst_block"}[ch]
            W.set(c - 7, 69 + (14 - r), bz, st)
    for sx in (-1, 1):
        for x in (8 * sx,):
            for y in range(STAGE_TOP + 1, 86):
                st = "polished_blackstone_bricks"
                if y in (67, 68):
                    st = "polished_blackstone"
                elif y % 5 == 0:
                    st = "gilded_blackstone"
                elif y >= 84:
                    st = "chiseled_polished_blackstone"
                W.set(x, y, bz, st)
        for x in (10 * sx, 11 * sx, 12 * sx, 13 * sx):
            for y in range(STAGE_TOP + 1, 86):
                W.set(x, y, bz, "red_wool" if (y + abs(x)) % 3 else "red_terracotta")
        W.banner(8 * sx, 82, bz + 1, "black", "south", EMBLEM_BANNER)
    # stage lighting truss across the stage house, with chains to the vault and lanterns below
    tz = -22
    for x in range(-11, 12):
        W.set(x, 84, tz, "polished_blackstone_wall")
        if x % 4 == 0:
            W.set(x, 83, tz, lantern(True))
    for x in (-11, 11):
        for y in range(85, vault_h(x)):
            W.set(x, y, tz, chain("y"))
    # stage side walls: tall drapes
    for sx in (-1, 1):
        for z in range(Z_N, -15):
            for y in range(STAGE_TOP + 1, 86):
                if z % 6 == 0:
                    W.set(15 * sx, y, z, "polished_blackstone_bricks")
                elif y > 70:
                    W.set(16 * sx, y, z, "red_wool" if (z + y) % 3 else "red_terracotta")
    # press platforms for the photographers at the stage corners
    for sx in (-1, 1):
        for x in (11 * sx, 12 * sx, 13 * sx):
            for z in range(-11, -8):
                W.set(x, 64, z, "polished_blackstone_bricks")
        for x in (11 * sx, 13 * sx):
            W.set(x, 65, -11, "polished_blackstone_wall")
        W.set(14 * sx, 65, -10, "polished_blackstone_wall")


# ================================================================== the vault and the chandeliers

def vault():
    for x in range(-XI, XI + 1):
        h = vault_h(x)
        for z in range(Z_N, Z_S + 1):
            if ARCH_Z[0] <= z <= ARCH_Z[1]:
                continue
            rib_z = z in RIBS_Z
            rib_x = x in RIBS_X or abs(x) == XI
            if rib_z:
                W.set(x, h, z, "polished_blackstone")
                W.set(x, h - 1, z, "polished_blackstone_bricks" if x % 4 else "chiseled_polished_blackstone")
            elif rib_x:
                W.set(x, h, z, "polished_deepslate")
            else:
                # a coffer: arcadeed one block, dark oak, a lit rosette in the middle of the central coffers
                W.set(x, h, z, "air")
                W.set(x, h + 1, z, "dark_oak_planks")
                zi = min(abs(z - rz) for rz in RIBS_Z)
                xi = min(abs(x - rx) for rx in RIBS_X)
                if zi >= 2 and xi >= 2 and (x - 3) % 6 == 0 and (z - 1) % 3 == 0:
                    W.set(x, h + 1, z, "ochre_froglight" if abs(x) <= 3 else "gilded_blackstone")
    # the spine: a gilded boss where every rib crosses it
    for z in RIBS_Z:
        if not (ARCH_Z[0] <= z <= ARCH_Z[1]):
            W.set(0, vault_h(0) - 1, z, "gilded_blackstone")


def chandelier(cx, cz, body):
    """A two-tier chandelier on a chain from the apex: a ring of candles and lanterns, a smaller lower ring."""
    apex = vault_h(cx) - 1
    if W.get(cx, apex, cz) == "minecraft:gilded_blackstone":
        apex -= 1
    for y in range(body + 1, apex + 1):
        W.set(cx, y, cz, chain("y"))
    W.set(cx, body, cz, "chiseled_polished_blackstone")
    ring = [(dx, dz) for dx in range(-3, 4) for dz in range(-3, 4) if 2.5 <= math.hypot(dx, dz) <= 3.3]
    for dx, dz in ring:
        W.set(cx + dx, body - 1, cz + dz, "dark_oak_fence")
        if (dx + dz) % 2 == 0:
            W.set(cx + dx, body, cz + dz, candles(4, "yellow"))
        else:
            W.set(cx + dx, body - 2, cz + dz, lantern(True))
    for d in (1, 2):
        for dx, dz in ((d, 0), (-d, 0), (0, d), (0, -d)):
            W.set(cx + dx, body - 1, cz + dz, chain("x" if dx else "z"))
    W.set(cx, body - 1, cz, "gilded_blackstone")
    for y in (body - 2, body - 3):
        W.set(cx, y, cz, chain("y"))
    W.set(cx, body - 4, cz, "chiseled_polished_blackstone")
    for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1), (1, 1), (-1, 1), (1, -1), (-1, -1)):
        W.set(cx + dx, body - 4, cz + dz, "dark_oak_fence")
        if dx and dz:
            W.set(cx + dx, body - 3, cz + dz, candles(3, "purple"))
        else:
            W.set(cx + dx, body - 5, cz + dz, lantern(True))
    W.set(cx, body - 5, cz, chain("y"))
    W.set(cx, body - 6, cz, lantern(True))


LIGHTS = {"house": [], "stage": []}


def lighting():
    chandelier(0, -4, 86)
    chandelier(0, 6, 88)
    chandelier(0, -24, 88)
    # house lights (dimmed during the presentation): invisible light blocks over the stalls
    for x in (-12, -6, 0, 6, 12):
        for z in (-9, -4, 1, 6):
            y = row_top(z) + 4
            if W.get(x, y, z) not in (None, "minecraft:air"):
                y += 1
            W.set(x, y, z, light(15))
            LIGHTS["house"].append((x, y, z, 15, 7))
    for x in (-9, 9):
        for z in (-6, 0, 6):
            W.set(x, 80, z, light(15))
    for x in (-14, 14):
        for z in range(-11, 10, 4):
            y = row_top(z) + 3
            if W.get(x, y, z) in (None, "minecraft:air"):
                W.set(x, y, z, light(13))
    # a few more over the side terraces and the promenade, always on
    for x in (-13, 13):
        for z in (-10, 0, 8):
            W.set(x, row_top(z) + 4, z, light(11))
    for x in (-8, 0, 8):
        W.set(x, PROM_TOP + 3, 10, light(12))
    # the stage: a soft wash at rest, a bright spot on the pedestal and the podium on cue
    for (x, y, z) in ((-2, 71, -11), (2, 71, -11), (0, 72, -9), (0, 71, -14), (6, 71, -12), (4, 71, -17), (-5, 71, -17), (0, 73, -20)):
        W.set(x, y, z, light(11))
        LIGHTS["stage"].append((x, y, z, 15, 11))
    for x in (-12, -6, 0, 6, 12):
        for z in (-29, -24, -18):
            W.set(x, 72, z, light(14))
    for x in (-12, -4, 4, 12):
        W.set(x, 67, -8, light(13))
    # the vault: light for the coffers without lamps hanging into view
    for x in (-9, -3, 3, 9):
        for z in range(-29, 17, 5):
            y = vault_h(x) - 2
            if W.get(x, y, z) in (None, "minecraft:air") and W.get(x, y + 1, z) in (None, "minecraft:air"):
                W.set(x, y, z, light(15))
    # uplights at the foot of every pilaster
    for sx in (-14, 14):
        for b in BAYS:
            y = row_top(min(b, 12)) + 2
            if W.get(sx, y, b) in (None, "minecraft:air"):
                W.set(sx, y, b, light(14))


# ================================================================== support audit (as in build_venue.py)

FACING_BACK = {"north": (0, 0, 1), "south": (0, 0, -1), "west": (1, 0, 0), "east": (-1, 0, 0)}


def centre_support(o, face):
    if o is None:
        return False
    n = name_of(o)
    pr = props_of(o)
    if is_full_solid(o):
        return True
    if n.endswith("_slab"):
        return pr.get("type") == "double" or pr.get("type") == ("top" if face == "up" else "bottom")
    if n.endswith("_stairs"):
        return pr.get("half") == ("top" if face == "up" else "bottom")
    if n.endswith("_wall") or n.endswith("_fence"):
        return True
    if n == "iron_chain" and face == "down":
        return True
    if n == "lectern" and face == "up":
        return False
    return False


def support_audit():
    bad = []
    for (x, y, z), st in W.b.items():
        n = name_of(st)
        pr = props_of(st)
        below = W.get(x, y - 1, z)
        above = W.get(x, y + 1, z)
        need = None
        if n.endswith("_wall_banner"):
            dx, dy, dz = FACING_BACK[pr["facing"]]
            o = W.get(x + dx, y, z + dz)
            if not (o and (is_full_solid(o) or name_of(o).endswith("_stairs") or name_of(o).endswith("_slab") or name_of(o).endswith("_wall"))):
                need = "a block behind it"
        elif n in ("lantern", "soul_lantern") or n.endswith("candle"):
            hanging = pr.get("hanging") == "true"
            o = above if hanging else below
            if not centre_support(o, "down" if hanging else "up"):
                need = "centre support " + ("above" if hanging else "below")
        elif n.endswith("_carpet"):
            if not below or name_of(below) in ("air", "light") or name_of(below).endswith("_carpet"):
                need = "a block below"
        elif n == "lectern":
            if not below or not is_full_solid(below):
                need = "a block below"
        if need:
            bad.append(f"{x} {y} {z} {n} needs {need}")
    return bad


def build():
    W.b.clear()
    W.be.clear()
    for v in LIGHTS.values():
        v.clear()
    shell()
    floors()
    seat_groups()
    stage()
    great_arch()
    side_walls()
    rear()
    vault()
    lighting()
    cameras()
    W.b = {k: v for k, v in W.b.items()}
    W.connect()
    problems = support_audit()
    if problems:
        raise SystemExit("unsupported blocks: " + "; ".join(problems[:40]))


# ================================================================== cameras, positions, arena file

CAMERAS = []


def cam(name, x, y, z, tx, ty, tz, why):
    CAMERAS.append({"name": name, "x": x, "y": y, "z": z, "yaw": yaw_to(x, z, tx, tz), "pitch": pitch_to(x, y, z, tx, ty, tz),
                    "why": why})


def cameras():
    CAMERAS.clear()
    item = (DISPLAY[0], DISPLAY[1] + 1.0, DISPLAY[2])
    cam("The hall", -9.5, 87.5, 15.5, 2.0, 71, -16, "High from beside the rose window across the whole hall to the stage")
    cam("The vault", 6.5, 78.0, 12.5, 0.0, 96, -12, "Looking up along the coffered vault and the chandeliers to the great arch")
    cam("The audience", 0.5, 75.0, -17.5, 0.5, 67.5, 4, "From the stage over the pedestal to the seated audience")
    cam("The auctioneer", 3.2, 69.6, -10.8, 6.5, 69.4, -15.5, "Three-quarter view of the auctioneer at the podium")
    cam("The photographers", -13.0, 67.4, -7.6, *item, "Over a photographer's shoulder to the pedestal")
    cam("The lot", 1.9, 69.3, -9.2, *item, "Close-up of the lot on the pedestal")
    cam("Bidding opens", 8.5, 72.8, -18.5, 0.5, 67.5, 3, "From behind the podium out over the audience")
    cam("The stage", 0.5, 66.4, -2.6, 0.5, 76, -20, "Low from the centre aisle up to the stage and the great arch")


def pt(x, y, z, yaw=0.0, pitch=0.0):
    return f"{x:.2f} {y:.2f} {z:.2f} {yaw:.1f} {pitch:.1f}"


def positions():
    item = (DISPLAY[0], DISPLAY[1] + 1.0, DISPLAY[2])
    return {
        "centre": (0.5, 68.0, -2.5, 180.0, 0.0),
        "auctioneer": (6.5, 68.0, -15.5, yaw_to(6.5, -15.5, 0.5, 2.0), 0.0),
        "display": (DISPLAY[0], DISPLAY[1], DISPLAY[2], 0.0, 0.0),
        "spectator": (0.5, 71.0, 10.5, 180.0, 5.0),
        "photographers": [
            (-11.5, 65.0, -9.5, yaw_to(-11.5, -9.5, item[0], item[2]), pitch_to(-11.5, 66.6, -9.5, *item)),
            (12.5, 65.0, -9.5, yaw_to(12.5, -9.5, item[0], item[2]), pitch_to(12.5, 66.6, -9.5, *item)),
            (-8.5, 67.0, -18.5, yaw_to(-8.5, -18.5, item[0], item[2]), 0.0),
        ],
        "extras": [
            ("assistant", (-3.5, 67.0, -15.5, yaw_to(-3.5, -15.5, 0.5, 2.0), 0.0)),
            ("guard", (-13.5, 71.0, 10.5, 180.0, 0.0)),
            ("guard", (14.5, 71.0, 10.5, 180.0, 0.0)),
        ],
    }


def shot(x, y, z, tx, ty, tz):
    """A camera position for the timeline that is not one of the eight anchors: "x y z yaw pitch" looking at a point."""
    return pt(x, y, z, yaw_to(x, z, tx, tz), pitch_to(x, y, z, tx, ty, tz))


SAY = "<#f2c14e>✦ <auctioneer></#f2c14e> <dark_gray>·</dark_gray> <white>"
# 1.0.11: the Secret Exchange cinematic, 29.5 seconds (590 ticks), five shots with the 1.0.7 feel (the high corner of
# the hall, wider frames) and the 1.0.9/1.0.10 camera (per viewer, eased). Chosen with render_cinematic.py, which
# draws the people and the lot and measures what each frame shows (see README). Four cuts, all between scenes and
# at least four seconds apart; every move tracks its subject; the reveal is filmed from a camera that stands still
# and keeps the lot in the upper third, above the subtitle; the last move brings every viewer back into their seat.
LOOK_AUCT = (6.5, 69.4, -15.5)
OPEN_A = shot(-6.5, 85.5, 13.0, 1.5, 71.0, -15.5)       # the 1.0.7 opening: high in the corner by the rose window
OPEN_B = shot(-4.5, 84.0, 12.5, 1.5, 71.0, -15.5)       # a slow push of 2.5 blocks towards the stage
AUCT_A = shot(3.94, 70.5, -11.73, *LOOK_AUCT)           # the auctioneer from the front (his right), 4.6 blocks: whole figure, lectern, stage
AUCT_B = shot(3.82, 70.4, -12.61, *LOOK_AUCT)           # 3.9 blocks: closer while he speaks; the camera stays on him
PHOTO_A = shot(11.2, 66.0, -5.2, 12.3, 66.5, -9.6)      # the right-hand photographer, low, from the south, 4.5 blocks: the stage behind him
PHOTO_B = shot(11.35, 66.05, -5.5, 12.3, 66.5, -9.6)
REVEAL = shot(0.5, 70.3, -6.0, 0.5, 68.8, -11.5)        # straight at the pedestal, 5.5 blocks; the lot sits in the upper third
TWO = shot(5.2, 71.0, -8.5, 3.0, 69.7, -13.4)           # the auctioneer and the lot together, the stage behind them
TWO_B = shot(5.0, 71.0, -8.1, 3.0, 69.7, -13.4)
TIMELINE = [
    # 1. The Secret Exchange (0-4 s): the whole hall from the high corner, a slow push towards the stage
    (0, "CAMERA", {"camera": OPEN_A, "move": 0}),
    (0, "CAMERA", {"camera": OPEN_B, "move": 80}),
    (0, "LIGHTS", {"name": "stage", "state": "off"}),
    (0, "SOUND", {"sound": "minecraft:ambient.basalt_deltas.mood", "volume": 0.45, "pitch": 0.7}),
    (4, "TITLE", {"title": "<gradient:#f2c14e:#ffdd8a><bold>" + BRAND_TITLE, "subtitle": "<gray>The Underground Auction",
                  "fade-in": 10, "stay": 50, "fade-out": 12}),
    # 2. The auctioneer (4-10 s): turned to the room before the cut; he bows in the frame, then speaks; the camera stays on him
    (70, "NPC", {"npc": "auctioneer", "action": "LOOK_AUDIENCE"}),
    (80, "CAMERA", {"camera": AUCT_A, "move": 0}),
    (80, "CAMERA", {"camera": AUCT_B, "move": 120, "look": "auctioneer"}),
    (88, "NPC", {"npc": "auctioneer", "action": "BOW"}),
    (112, "CHAT", {"text": SAY + "Good evening, and welcome to the " + BRAND[4:] + "."}),
    (156, "CHAT", {"text": SAY + "Tonight's lot has not been seen above ground in a long time."}),
    # 3. The photographer (10-14 s): the right-hand photographer, low and from a distance: he raises his camera, two
    #    flashes at the lens, the shutter; the stage lights come up behind the cut
    (190, "NPC", {"npc": "photographers", "action": "LOOK_DISPLAY"}),
    (200, "CAMERA", {"camera": PHOTO_A, "move": 0}),
    (200, "CAMERA", {"camera": PHOTO_B, "move": 80, "look": "photographer-2"}),
    (206, "LIGHTS", {"name": "stage", "state": "on", "fade": 24}),
    (212, "NPC", {"npc": "photographer-2", "action": "PHOTO"}),
    (304, "NPC", {"npc": "photographer-3", "action": "PHOTO"}),
    (268, "LIGHTS", {"name": "house", "state": "off", "fade": 30}),
    # 4. The reveal (14-22 s): the pedestal in the light, the lot rises; the camera stands still, then a slow arc
    (280, "CAMERA", {"camera": REVEAL, "move": 0}),
    (282, "BEAM", {"state": "on"}),
    (282, "SOUND", {"sound": "minecraft:block.beacon.power_select", "volume": 0.4, "pitch": 0.7}),
    (292, "PARTICLES", {"name": "sparkle"}),
    (300, "REVEAL", {}),
    (302, "SOUND", {"sound": "minecraft:block.beacon.activate", "volume": 0.6, "pitch": 1.2}),
    (340, "TITLE", {"title": "", "subtitle": "<item> <dark_gray>·</dark_gray> <rarity> <dark_gray>·</dark_gray> <gray>starting at <#f2c14e><price>",
                    "fade-in": 10, "stay": 80, "fade-out": 12}),
    # the arc keeps a point on the same line of sight just in front of the pedestal in frame (the lot stays above it)
    (350, "CAMERA", {"camera": REVEAL, "move": 90, "orbit": 30, "look": "0.5 69.15 -10.4"}),
    # 5. The lot is presented (22-29.5 s): the auctioneer and the lot in one frame, he presents it and opens the bidding;
    #    the lights return and the camera comes down into every viewer's own seat
    (440, "CAMERA", {"camera": TWO, "move": 0}),
    (440, "CAMERA", {"camera": TWO_B, "move": 25}),
    (446, "NPC", {"npc": "auctioneer", "action": "PRESENT"}),
    (452, "CHAT", {"text": SAY + "We open the bidding at <#f2c14e><price></#f2c14e>."}),
    (465, "LIGHTS", {"name": "house", "state": "on", "fade": 30}),
    (465, "CAMERA", {"camera": "seat", "move": 125}),
    (500, "BEAM", {"state": "off"}),
    (590, "END", {}),
]


def _yaml_str(v):
    return '"' + str(v).replace("\\", "\\\\").replace('"', '\\"') + '"'


def write_arena(path):
    p = positions()
    lines = [
        f"# {BRAND} - arena file for BlackMarket 1.0.10+ (the timeline needs 1.0.10; the rest works from 1.0.5)",
        "# Put this file in plugins/BlackMarket/arenas/ (it is also bundled in the jar) and run:",
        f"#   /blackmarket setup import {WORLD}",
        "# then /blackmarket setup safereturn (outside this world), validate, preview, test, enable.",
        "# Generated by auction-house/build_hall.py - do not edit by hand, re-run the generator.",
        f"name: {WORLD}",
        "arena:",
        f"  world: {WORLD}",
        f"  centre: {_yaml_str(pt(*p['centre']))}",
        "  radius: 40",
        "  protect: true",
        "  # the seats ARE the chairs (x.5, chair block y, z.5, facing the stage); the plugin fills the lowest free seat",
        "  audience:",
    ]
    for s in SEATS:
        lines.append(f"    - {_yaml_str(pt(s['x'], s['y'], s['z'], s['yaw'], s['pitch']))}")
    lines.append(f"  auctioneer: {_yaml_str(pt(*p['auctioneer']))}")
    lines.append("  photographers:")
    for ph in p["photographers"]:
        lines.append(f"    - {_yaml_str(pt(*ph))}")
    lines.append("  extras:")
    for role, e in p["extras"]:
        lines.append(f"    - {_yaml_str(role + ' ' + pt(*e))}")
    lines.append(f"  display: {_yaml_str(pt(*p['display']))}")
    lines.append("  cameras:")
    for c in CAMERAS:
        lines.append(f"    - {_yaml_str(pt(c['x'], c['y'], c['z'], c['yaw'], c['pitch']))}   # {c['name']}")
    lines.append("  # standing room when every seat is taken, and a place for staff to watch from")
    lines.append(f"  spectator: {_yaml_str(pt(*p['spectator']))}")
    lines += [
        "seating:",
        "  enabled: true",
        "  # players sit on their chair (a mount per occupied chair); 0.475 puts them on a bottom-half stair",
        "  sit: true",
        "  sit-height: 0.475",
        "  # hidden chairs are air; a group is shown before its first seat is given out and hidden again",
        "  # after the auction, never while someone is in the way",
        "  groups:",
    ]
    for gi, g in enumerate(GROUPS):
        lines.append(f"    - name: {_yaml_str(g['name'])}")
        lines.append(f"      seats: {g['seats']}")
        lines.append(f"      always: {'true' if g['always'] else 'false'}")
        lines.append("      blocks:")
        for s in SEATS:
            if s["group"] == gi:
                x, y, z, st = s["chair"]
                lines.append(f"        - {_yaml_str(f'{x} {y} {z} minecraft:{st} | minecraft:air')}")
    lines += [
        "# lighting cues: invisible light blocks; 'on' | 'off' level, back to 'rest' after every presentation",
        "lights:",
    ]
    for name, rest in (("house", "on"), ("stage", "off")):
        lines.append(f"  {name}:")
        lines.append(f"    rest: \"{rest}\"")
        lines.append("    blocks:")
        for (x, y, z, on, off) in LIGHTS[name]:
            lines.append(f"      - {_yaml_str(f'{x} {y} {z} minecraft:light[level={on},waterlogged=false] | minecraft:light[level={off},waterlogged=false]')}")
    lines += ["cinematic:", "  timeline:"]
    for at, kind, args in TIMELINE:
        parts = [f"at: {at}", f"type: {kind}"] + [f"{k}: {_yaml_str(v) if isinstance(v, str) else v}" for k, v in args.items()]
        lines.append("    - {" + ", ".join(parts) + "}")
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(lines) + "\n")


def chunks():
    xs = {x >> 4 for (x, _, _) in W.b}
    zs = {z >> 4 for (_, _, z) in W.b}
    return len({(x >> 4, z >> 4) for (x, _, z) in W.b}), (min(xs), max(xs)), (min(zs), max(zs))


def main():
    import schem
    build()
    out = os.path.join(HERE, "out")
    os.makedirs(out, exist_ok=True)
    place_chairs({gi for gi, g in enumerate(GROUPS) if g["always"]})
    blocks = dict(W.b)
    info = schem.write_schematic(os.path.join(out, WORLD + ".schem"), blocks, W.be, DATA_VERSION, ORIGIN,
                                 BRAND, "BlackMarket")
    write_arena(os.path.join(out, WORLD + "-arena.yml"))
    n, cx, cz = chunks()
    venue = {"world": WORLD, "origin": ORIGIN, "schematic": info, "positions": positions(), "cameras": CAMERAS, "groups": GROUPS,
             "seats": SEATS, "lights": LIGHTS, "data_version": DATA_VERSION, "chunks": {"count": n, "x": cx, "z": cz},
             "spawn": [0, 71, 10], "sit_height": 0.475}
    with open(os.path.join(out, "venue_v2.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(venue, f, indent=1)
    solid = sum(1 for v in W.b.values() if not v.endswith(":air"))
    print(len(W.b), "positions,", solid, "non-air;", len(SEATS), "seats,", len(GROUPS), "groups,", n, "chunks", cx, cz, info)


if __name__ == "__main__":
    import build_hall
    build_hall.main()
