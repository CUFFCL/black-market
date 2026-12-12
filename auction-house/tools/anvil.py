"""
Reads block states straight from a Minecraft world (Anvil region files), from a world folder or from a
world ZIP, without a server. Used to check a world against an arena file.
"""
import io
import os
import struct
import zipfile
import zlib
import gzip

END, BYTE, SHORT, INT, LONG, FLOAT, DOUBLE, BYTE_ARRAY, STRING, LIST, COMPOUND, INT_ARRAY, LONG_ARRAY = range(13)


def parse_nbt(data):
    pos = [0]

    def u(fmt):
        v = struct.unpack_from(fmt, data, pos[0])
        pos[0] += struct.calcsize(fmt)
        return v[0]

    def string():
        n = u(">H")
        s = data[pos[0]:pos[0] + n].decode("utf-8", "replace")
        pos[0] += n
        return s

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
            return string()
        if k == BYTE_ARRAY:
            n = u(">i")
            b = data[pos[0]:pos[0] + n]
            pos[0] += n
            return b
        if k == INT_ARRAY:
            n = u(">i")
            v = struct.unpack_from(">%di" % n, data, pos[0])
            pos[0] += 4 * n
            return list(v)
        if k == LONG_ARRAY:
            n = u(">i")
            v = struct.unpack_from(">%dq" % n, data, pos[0])
            pos[0] += 8 * n
            return list(v)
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
                name = string()
                d[name] = payload(kk)
        raise ValueError("unknown tag %d" % k)

    k = u(">b")
    string()
    return payload(k)


def state_string(entry):
    name = entry["Name"]
    props = entry.get("Properties")
    if props:
        name += "[" + ",".join(f"{k}={v}" for k, v in sorted(props.items())) + "]"
    return name


class World:
    """Block states of a world folder or a world ZIP (the first directory that holds region/)."""

    def __init__(self, path):
        self.path = path
        self.zip = None
        self.prefix = ""
        if zipfile.is_zipfile(path):
            self.zip = zipfile.ZipFile(path)
            for n in self.zip.namelist():
                if "/region/" in n and n.endswith(".mca"):
                    self.prefix = n[: n.index("region/")]
                    break
        self.regions = {}
        self.chunks = {}

    def _region(self, rx, rz):
        key = (rx, rz)
        if key not in self.regions:
            name = f"region/r.{rx}.{rz}.mca"
            data = None
            if self.zip:
                try:
                    data = self.zip.read(self.prefix + name)
                except KeyError:
                    data = None
            else:
                p = os.path.join(self.path, name)
                data = open(p, "rb").read() if os.path.exists(p) else None
            self.regions[key] = data
        return self.regions[key]

    def _chunk(self, cx, cz):
        key = (cx, cz)
        if key in self.chunks:
            return self.chunks[key]
        data = self._region(cx >> 5, cz >> 5)
        sections = None
        if data:
            i = 4 * ((cx & 31) + (cz & 31) * 32)
            loc = struct.unpack_from(">I", data, i)[0]
            off, count = loc >> 8, loc & 0xFF
            if off and count:
                length, comp = struct.unpack_from(">IB", data, off * 4096)
                raw = data[off * 4096 + 5: off * 4096 + 4 + length]
                nbt = parse_nbt(zlib.decompress(raw) if comp == 2 else gzip.decompress(raw) if comp == 1 else raw)
                sections = {}
                for s in nbt.get("sections", []):
                    bs = s.get("block_states")
                    if bs:
                        sections[s["Y"]] = bs
        self.chunks[key] = sections
        return sections

    def block(self, x, y, z):
        """The block state at x y z ('minecraft:name[props]', properties sorted), or None if the chunk is missing."""
        sections = self._chunk(x >> 4, z >> 4)
        if sections is None:
            return None
        bs = sections.get(y >> 4)
        if bs is None:
            return "minecraft:air"
        palette = bs["palette"]
        if len(palette) == 1 or "data" not in bs:
            return state_string(palette[0])
        bits = max(4, (len(palette) - 1).bit_length())
        per = 64 // bits
        idx = ((y & 15) * 16 + (z & 15)) * 16 + (x & 15)
        word = bs["data"][idx // per] & 0xFFFFFFFFFFFFFFFF
        v = (word >> ((idx % per) * bits)) & ((1 << bits) - 1)
        return state_string(palette[v])


def normalize(state):
    """'minecraft:name[props]' with the properties sorted, for comparisons."""
    s = state if state.startswith("minecraft:") else "minecraft:" + state
    if "[" not in s:
        return s
    name, props = s[:-1].split("[", 1)
    return name + "[" + ",".join(sorted(p for p in props.split(",") if p)) + "]"
