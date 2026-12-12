"""
Minimal NBT writer/reader and a Sponge schematic v2 writer (the format WorldEdit and FAWE load with
//schem load). Written by hand so the build has no third-party Python dependencies.
"""
import gzip
import struct

END, BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, BYTE_ARRAY, STRING, LIST, COMPOUND, INT_ARRAY = range(12)


class Tag:
    def __init__(self, kind, value, item_kind=None):
        self.kind, self.value, self.item_kind = kind, value, item_kind


def _payload(out, t):
    k, v = t.kind, t.value
    if k == BYTE:
        out += struct.pack(">b", v)
    elif k == SHORT:
        out += struct.pack(">h", v)
    elif k == INT:
        out += struct.pack(">i", v)
    elif k == STRING:
        b = v.encode("utf-8")
        out += struct.pack(">H", len(b)) + b
    elif k == BYTE_ARRAY:
        out += struct.pack(">i", len(v)) + bytes(v)
    elif k == INT_ARRAY:
        out += struct.pack(">i", len(v)) + b"".join(struct.pack(">i", i) for i in v)
    elif k == LIST:
        out += struct.pack(">bi", t.item_kind if v else END, len(v))
        for item in v:
            _payload(out, item)
    elif k == COMPOUND:
        for name, item in v.items():
            out += struct.pack(">b", item.kind)
            nb = name.encode("utf-8")
            out += struct.pack(">H", len(nb)) + nb
            _payload(out, item)
        out += b"\x00"
    else:
        raise ValueError(k)


def write_nbt(path, root_name, compound):
    out = bytearray()
    out += struct.pack(">b", COMPOUND)
    nb = root_name.encode("utf-8")
    out += struct.pack(">H", len(nb)) + nb
    _payload(out, compound)
    with open(path, "wb") as raw:
        with gzip.GzipFile(fileobj=raw, mode="wb", mtime=0) as f:
            f.write(bytes(out))


def read_nbt(path):
    data = gzip.open(path, "rb").read()
    pos = [0]

    def u(fmt):
        size = struct.calcsize(fmt)
        v = struct.unpack_from(fmt, data, pos[0])
        pos[0] += size
        return v[0]

    def payload(k):
        if k == BYTE:
            return u(">b")
        if k == SHORT:
            return u(">h")
        if k == INT:
            return u(">i")
        if k == LONG:
            return u(">q")
        if k == FLOAT:
            return u(">f")
        if k == DOUBLE:
            return u(">d")
        if k == STRING:
            n = u(">H")
            s = data[pos[0]:pos[0] + n].decode("utf-8")
            pos[0] += n
            return s
        if k == BYTE_ARRAY:
            n = u(">i")
            b = data[pos[0]:pos[0] + n]
            pos[0] += n
            return b
        if k == INT_ARRAY:
            n = u(">i")
            return [u(">i") for _ in range(n)]
        if k == LIST:
            ik = u(">b")
            n = u(">i")
            return [payload(ik) for _ in range(n)]
        if k == COMPOUND:
            d = {}
            while True:
                kk = u(">b")
                if kk == END:
                    return d
                n = u(">H")
                name = data[pos[0]:pos[0] + n].decode("utf-8")
                pos[0] += n
                d[name] = payload(kk)
        raise ValueError(k)

    k = u(">b")
    n = u(">H")
    name = data[pos[0]:pos[0] + n].decode()
    pos[0] += n
    return name, payload(k)


def varints(values):
    out = bytearray()
    for v in values:
        while True:
            b = v & 0x7F
            v >>= 7
            if v:
                out.append(b | 0x80)
            else:
                out.append(b)
                break
    return out


def decode_varints(data, count):
    out, i = [], 0
    for _ in range(count):
        v, shift = 0, 0
        while True:
            b = data[i]
            i += 1
            v |= (b & 0x7F) << shift
            shift += 7
            if not b & 0x80:
                break
        out.append(v)
    return out


def write_schematic(path, blocks, block_entities, data_version, origin, name, author):
    """blocks: {(x,y,z): state}; everything inside the bounding box that is missing is air.
    origin: world position the schematic is relative to (paste there with //paste, or //paste -o)."""
    xs = [p[0] for p in blocks]
    ys = [p[1] for p in blocks]
    zs = [p[2] for p in blocks]
    mn = (min(xs), min(ys), min(zs))
    mx = (max(xs), max(ys), max(zs))
    w, h, l = mx[0] - mn[0] + 1, mx[1] - mn[1] + 1, mx[2] - mn[2] + 1
    palette = {"minecraft:air": 0}
    for s in sorted(set(blocks.values())):
        if s not in palette:
            palette[s] = len(palette)
    idx = []
    for y in range(h):
        for z in range(l):
            for x in range(w):
                idx.append(palette[blocks.get((x + mn[0], y + mn[1], z + mn[2]), "minecraft:air")])
    bes = []
    for (x, y, z), data in sorted(block_entities.items()):
        c = {"Pos": Tag(INT_ARRAY, [x - mn[0], y - mn[1], z - mn[2]]), "Id": Tag(STRING, data["id"])}
        if "patterns" in data:
            c["patterns"] = Tag(LIST, [Tag(COMPOUND, {"pattern": Tag(STRING, p["pattern"]), "color": Tag(STRING, p["color"])})
                                       for p in data["patterns"]], COMPOUND)
        bes.append(Tag(COMPOUND, c))
    root = Tag(COMPOUND, {
        "Version": Tag(INT, 2),
        "DataVersion": Tag(INT, data_version),
        "Metadata": Tag(COMPOUND, {
            "Name": Tag(STRING, name),
            "Author": Tag(STRING, author),
            "WEOffsetX": Tag(INT, mn[0] - origin[0]),
            "WEOffsetY": Tag(INT, mn[1] - origin[1]),
            "WEOffsetZ": Tag(INT, mn[2] - origin[2]),
        }),
        "Width": Tag(SHORT, w),
        "Height": Tag(SHORT, h),
        "Length": Tag(SHORT, l),
        "Offset": Tag(INT_ARRAY, list(mn)),
        "PaletteMax": Tag(INT, len(palette)),
        "Palette": Tag(COMPOUND, {s: Tag(INT, i) for s, i in palette.items()}),
        "BlockData": Tag(BYTE_ARRAY, varints(idx)),
        "BlockEntities": Tag(LIST, bes, COMPOUND),
    })
    write_nbt(path, "Schematic", root)
    return {"min": mn, "max": mx, "size": (w, h, l), "palette": len(palette), "block_entities": len(bes)}


def read_schematic(path):
    name, s = read_nbt(path)
    w, h, l = s["Width"] & 0xFFFF, s["Height"] & 0xFFFF, s["Length"] & 0xFFFF
    inv = {v: k for k, v in s["Palette"].items()}
    vals = decode_varints(s["BlockData"], w * h * l)
    mn = s["Offset"]
    blocks = {}
    i = 0
    for y in range(h):
        for z in range(l):
            for x in range(w):
                blocks[(x + mn[0], y + mn[1], z + mn[2])] = inv[vals[i]]
                i += 1
    return s, blocks
