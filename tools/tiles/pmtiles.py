#!/usr/bin/env python3
"""PMTiles (version 3) archives: read one, and cut regions out of it.

For TrainRadar's own map tiles (docs/uk-multimodal/PLAN.md, M6): Planetiler
writes Great Britain as one archive of a few GB; this cuts it into regions
(tools/tiles/regions.json) small enough to publish one object each and to
download to a phone, plus an overview of the whole at low zooms.

  pmtiles.py info ARCHIVE
  pmtiles.py extract ARCHIVE OUT --bbox W,S,E,N [--minzoom Z] [--maxzoom Z]
  pmtiles.py regions ARCHIVE OUTDIR REGIONS.json
  pmtiles.py --self-test

Only the standard library. The format: github.com/protomaps/PMTiles, spec v3.
"""
import gzip
import hashlib
import json
import math
import struct
import sys

HEADER = 127
GZIP = 2
# The root directory must fit in the first 16 kB with the header.
ROOT_MAX = 16_384 - HEADER
LEAF_ENTRIES = 4096


def rotate(n, xy, rx, ry):
    if ry == 0:
        if rx == 1:
            xy[0] = n - 1 - xy[0]
            xy[1] = n - 1 - xy[1]
        xy[0], xy[1] = xy[1], xy[0]


def zxy_to_id(z, x, y):
    """A tile's id: the tiles of the zooms below, then its place on the
    zoom's Hilbert curve."""
    acc = ((1 << (2 * z)) - 1) // 3
    xy = [x, y]
    d = 0
    s = (1 << z) // 2
    while s > 0:
        rx = 1 if xy[0] & s else 0
        ry = 1 if xy[1] & s else 0
        d += s * s * ((3 * rx) ^ ry)
        rotate(s, xy, rx, ry)
        s //= 2
    return acc + d


def id_to_zxy(tile_id):
    z = 0
    acc = 0
    while acc + (1 << (2 * z)) <= tile_id:
        acc += 1 << (2 * z)
        z += 1
    t = tile_id - acc
    n = 1 << z
    xy = [0, 0]
    s = 1
    while s < n:
        rx = 1 & (t // 2)
        ry = 1 & (t ^ rx)
        rotate(s, xy, rx, ry)
        xy[0] += s * rx
        xy[1] += s * ry
        t //= 4
        s *= 2
    return z, xy[0], xy[1]


def read_varint(buf, pos):
    out = 0
    shift = 0
    while True:
        b = buf[pos]
        pos += 1
        out |= (b & 0x7F) << shift
        if not b & 0x80:
            return out, pos
        shift += 7


def write_varint(out, v):
    while v >= 0x80:
        out.append((v & 0x7F) | 0x80)
        v >>= 7
    out.append(v)


def parse_directory(raw):
    """→ [(tile id, run length, offset, length)]; run length 0: a leaf
    directory at (offset, length)."""
    n, pos = read_varint(raw, 0)
    ids, runs, lengths, offsets = [], [], [], []
    last = 0
    for _ in range(n):
        v, pos = read_varint(raw, pos)
        last += v
        ids.append(last)
    for _ in range(n):
        v, pos = read_varint(raw, pos)
        runs.append(v)
    for _ in range(n):
        v, pos = read_varint(raw, pos)
        lengths.append(v)
    for i in range(n):
        v, pos = read_varint(raw, pos)
        offsets.append(offsets[i - 1] + lengths[i - 1] if v == 0 and i > 0 else v - 1)
    return list(zip(ids, runs, offsets, lengths))


def build_directory(entries):
    out = bytearray()
    write_varint(out, len(entries))
    last = 0
    for e in entries:
        write_varint(out, e[0] - last)
        last = e[0]
    for e in entries:
        write_varint(out, e[1])
    for e in entries:
        write_varint(out, e[3])
    for i, e in enumerate(entries):
        follows = i > 0 and e[2] == entries[i - 1][2] + entries[i - 1][3]
        write_varint(out, 0 if follows else e[2] + 1)
    return gzip.compress(bytes(out), mtime=0)


HEADER_FMT = "<7sB11Q6B4iB2i"


def parse_header(b):
    f = struct.unpack(HEADER_FMT, b[:HEADER])
    if f[0] != b"PMTiles" or f[1] != 3:
        raise ValueError("not a PMTiles v3 archive")
    keys = ["root_offset", "root_length", "meta_offset", "meta_length", "leaf_offset", "leaf_length", "data_offset", "data_length",
            "addressed", "entries", "contents", "clustered", "internal_compression", "tile_compression", "tile_type", "min_zoom", "max_zoom",
            "min_lon_e7", "min_lat_e7", "max_lon_e7", "max_lat_e7", "center_zoom", "center_lon_e7", "center_lat_e7"]
    return dict(zip(keys, f[2:]))


def build_header(h):
    return struct.pack(HEADER_FMT, b"PMTiles", 3, h["root_offset"], h["root_length"], h["meta_offset"], h["meta_length"], h["leaf_offset"], h["leaf_length"],
                       h["data_offset"], h["data_length"], h["addressed"], h["entries"], h["contents"], h["clustered"], h["internal_compression"],
                       h["tile_compression"], h["tile_type"], h["min_zoom"], h["max_zoom"], h["min_lon_e7"], h["min_lat_e7"], h["max_lon_e7"], h["max_lat_e7"],
                       h["center_zoom"], h["center_lon_e7"], h["center_lat_e7"])


class Archive:
    def __init__(self, path):
        self.f = open(path, "rb")
        self.h = parse_header(self.f.read(HEADER))
        if self.h["internal_compression"] != GZIP:
            raise ValueError("directories not gzip-compressed")

    def _dir(self, offset, length):
        self.f.seek(offset)
        return parse_directory(gzip.decompress(self.f.read(length)))

    def entries(self):
        """Every tile entry, in tile id order: (id, run, offset, length)."""
        for e in self._dir(self.h["root_offset"], self.h["root_length"]):
            if e[1] == 0:
                yield from self._dir(self.h["leaf_offset"] + e[2], e[3])
            else:
                yield e

    def metadata(self):
        self.f.seek(self.h["meta_offset"])
        return json.loads(gzip.decompress(self.f.read(self.h["meta_length"])) or b"{}")

    def tile(self, offset, length):
        self.f.seek(self.h["data_offset"] + offset)
        return self.f.read(length)

    def get(self, z, x, y):
        want = zxy_to_id(z, x, y)
        for tid, run, off, length in self.entries():
            if tid <= want < tid + run:
                return self.tile(off, length)
            if tid > want:
                break
        return None


def tile_range(z, w, s, e, n):
    """The tiles of zoom z that touch a box of degrees: (x0, y0, x1, y1)."""
    def xy(lon, lat):
        k = 1 << z
        x = (lon + 180.0) / 360.0 * k
        lat = max(-85.0511, min(85.0511, lat))
        y = (1.0 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2.0 * k
        return min(k - 1, max(0, int(x))), min(k - 1, max(0, int(y)))
    x0, y1 = xy(w, s)
    x1, y0 = xy(e, n)
    return x0, y0, x1, y1


def write_archive(src, out_path, picked, bbox, min_zoom, max_zoom, meta_extra=None):
    """`picked`: [(tile id, offset, length)] in id order, offsets in `src`.
    Tile contents are written once each, in the order first met; runs of
    tiles with the same content become one entry."""
    place = {}
    entries = []
    with open(out_path + ".data", "wb") as data:
        at = 0
        for tid, off, length in picked:
            key = (off, length)
            if key not in place:
                data.write(src.tile(off, length))
                place[key] = at
                at += length
            o = place[key]
            if entries and entries[-1][0] + entries[-1][1] == tid and entries[-1][2] == o and entries[-1][3] == length:
                entries[-1][1] += 1
            else:
                entries.append([tid, 1, o, length])
        data_length = at
    root = build_directory(entries)
    leaves = b""
    if len(root) > ROOT_MAX:
        size = LEAF_ENTRIES
        while True:
            pointers = []
            leaves = b""
            for i in range(0, len(entries), size):
                leaf = build_directory(entries[i:i + size])
                pointers.append([entries[i][0], 0, len(leaves), len(leaf)])
                leaves += leaf
            root = build_directory(pointers)
            if len(root) <= ROOT_MAX:
                break
            size *= 2
    meta = dict(src.metadata())
    meta.update(meta_extra or {})
    meta_raw = gzip.compress(json.dumps(meta, separators=(",", ":")).encode(), mtime=0)
    w, s, e, n = bbox
    h = dict(src.h)
    h.update(root_offset=HEADER, root_length=len(root), meta_offset=HEADER + len(root), meta_length=len(meta_raw),
             leaf_offset=HEADER + len(root) + len(meta_raw), leaf_length=len(leaves),
             data_offset=HEADER + len(root) + len(meta_raw) + len(leaves), data_length=data_length,
             addressed=len(picked), entries=len(entries), contents=len(place), clustered=1,
             min_zoom=min_zoom, max_zoom=max_zoom,
             min_lon_e7=round(w * 1e7), min_lat_e7=round(s * 1e7), max_lon_e7=round(e * 1e7), max_lat_e7=round(n * 1e7),
             center_zoom=min(max_zoom, max(min_zoom, 10)), center_lon_e7=round((w + e) / 2 * 1e7), center_lat_e7=round((s + n) / 2 * 1e7))
    with open(out_path, "wb") as out, open(out_path + ".data", "rb") as data:
        out.write(build_header(h))
        out.write(root)
        out.write(meta_raw)
        out.write(leaves)
        while True:
            chunk = data.read(1 << 22)
            if not chunk:
                break
            out.write(chunk)
    import os
    os.remove(out_path + ".data")
    return {"tiles": len(picked), "contents": len(place), "bytes": h["data_offset"] + data_length}


def pick(all_entries, bbox, min_zoom, max_zoom):
    """The tiles within a box and zooms, from the whole list."""
    boxes = {z: tile_range(z, *bbox) for z in range(min_zoom, max_zoom + 1)}
    out = []
    for tid, run, off, length in all_entries:
        for i in range(run):
            z, x, y = id_to_zxy(tid + i)
            b = boxes.get(z)
            if b and b[0] <= x <= b[2] and b[1] <= y <= b[3]:
                out.append((tid + i, off, length))
    return out


def extract(src, out_path, bbox, min_zoom=None, max_zoom=None, all_entries=None, name=None):
    lo = src.h["min_zoom"] if min_zoom is None else max(min_zoom, src.h["min_zoom"])
    hi = src.h["max_zoom"] if max_zoom is None else min(max_zoom, src.h["max_zoom"])
    picked = pick(all_entries if all_entries is not None else list(src.entries()), bbox, lo, hi)
    return write_archive(src, out_path, picked, bbox, lo, hi, {"name": name} if name else None)


def sha10(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 22), b""):
            h.update(chunk)
    return h.hexdigest()[:10]


def regions(archive, outdir, regions_path):
    """Cut every region of REGIONS.json (and the overview): files named by
    their content, and index.json listing them."""
    import os
    spec = json.load(open(regions_path))
    src = Archive(archive)
    everything = list(src.entries())
    os.makedirs(outdir, exist_ok=True)
    index = {"format": 1, "max_zoom": src.h["max_zoom"], "overview": None, "regions": []}
    jobs = [("overview", spec["overview"]["bbox"], 0, spec["overview"]["max_zoom"], "Overview")]
    jobs += [(r["id"], r["bbox"], spec["overview"]["max_zoom"] + 1, None, r["name"]) for r in spec["regions"]]
    for rid, bbox, lo, hi, name in jobs:
        tmp = os.path.join(outdir, f"{rid}.tmp")
        got = extract(src, tmp, bbox, lo, hi, everything, name)
        file = f"{rid}-{sha10(tmp)}.pmtiles"
        os.replace(tmp, os.path.join(outdir, file))
        row = {"id": rid, "name": name, "file": file, "bytes": got["bytes"], "tiles": got["tiles"], "bbox": bbox, "min_zoom": lo, "max_zoom": src.h["max_zoom"] if hi is None else hi}
        if rid == "overview":
            index["overview"] = row
        else:
            index["regions"].append(row)
        print(f"{rid}: {got['tiles']} tiles, {got['bytes'] / 1e6:.1f} MB")
    json.dump(index, open(os.path.join(outdir, "index.json"), "w"), separators=(",", ":"))
    return index


def self_test():
    import os
    import tempfile
    for z, x, y in [(0, 0, 0), (1, 1, 0), (5, 17, 9), (14, 8185, 5447)]:
        assert id_to_zxy(zxy_to_id(z, x, y)) == (z, x, y), (z, x, y)
    # The spec's own examples.
    assert [zxy_to_id(0, 0, 0), zxy_to_id(1, 0, 0), zxy_to_id(1, 0, 1), zxy_to_id(1, 1, 1), zxy_to_id(1, 1, 0), zxy_to_id(2, 0, 0)] == [0, 1, 2, 3, 4, 5]
    e = [(1, 1, 0, 10), (2, 3, 10, 5), (9, 1, 0, 10)]
    assert parse_directory(gzip.decompress(build_directory(e))) == e
    with tempfile.TemporaryDirectory() as d:
        # A source archive: every tile of zooms 0 to 6, the sea all alike.
        class Mem:
            def __init__(self):
                self.blobs = bytearray()
                self.h = dict(root_offset=0, root_length=0, meta_offset=0, meta_length=0, leaf_offset=0, leaf_length=0, data_offset=0, data_length=0,
                              addressed=0, entries=0, contents=0, clustered=1, internal_compression=GZIP, tile_compression=GZIP, tile_type=1, min_zoom=0, max_zoom=6,
                              min_lon_e7=0, min_lat_e7=0, max_lon_e7=0, max_lat_e7=0, center_zoom=0, center_lon_e7=0, center_lat_e7=0)
            def metadata(self):
                return {"vector_layers": []}
            def tile(self, off, length):
                return bytes(self.blobs[off:off + length])
        mem = Mem()
        sea = b"sea"
        mem.blobs += sea
        picked = []
        for z in range(0, 7):
            for tid in range(zxy_to_id(z, 0, 0), zxy_to_id(z + 1, 0, 0)):
                _, x, y = id_to_zxy(tid)
                if x % 3 == 0:
                    picked.append((tid, 0, len(sea)))
                else:
                    blob = f"{z}/{x}/{y}".encode()
                    picked.append((tid, len(mem.blobs), len(blob)))
                    mem.blobs += blob
        whole = os.path.join(d, "whole.pmtiles")
        # (A small root, so this one needs leaf directories.)
        global ROOT_MAX
        keep, ROOT_MAX = ROOT_MAX, 1000
        got = write_archive(mem, whole, picked, (-180, -85, 180, 85), 0, 6)
        ROOT_MAX = keep
        assert got["tiles"] == sum(4 ** z for z in range(7)), got
        a = Archive(whole)
        assert a.h["addressed"] == got["tiles"] and a.h["leaf_length"] > 0, a.h
        assert a.get(6, 31, 20) == b"6/31/20" and a.get(6, 30, 20) == b"sea" and a.get(0, 0, 0) == b"sea"
        # Cut Great Britain out of it, zooms 3 to 6.
        part = os.path.join(d, "gb.pmtiles")
        got = extract(a, part, (-8.7, 49.8, 1.9, 60.9), 3, 6, name="Great Britain")
        b = Archive(part)
        assert (b.h["min_zoom"], b.h["max_zoom"]) == (3, 6) and b.metadata()["name"] == "Great Britain"
        assert b.get(6, 31, 20) == b"6/31/20", "London's tile"
        assert b.get(6, 40, 20) is None and b.get(2, 1, 1) is None
        x0, y0, x1, y1 = tile_range(6, -8.7, 49.8, 1.9, 60.9)
        assert got["tiles"] == sum((r[2] - r[0] + 1) * (r[3] - r[1] + 1) for r in (tile_range(z, -8.7, 49.8, 1.9, 60.9) for z in range(3, 7))), got
        # Regions and their index.
        spec = os.path.join(d, "regions.json")
        json.dump({"overview": {"bbox": [-8.7, 49.8, 1.9, 60.9], "max_zoom": 4}, "regions": [{"id": "london", "name": "London", "bbox": [-0.6, 51.2, 0.4, 51.8]}]}, open(spec, "w"))
        idx = regions(whole, os.path.join(d, "out"), spec)
        assert idx["overview"]["max_zoom"] == 4 and idx["regions"][0]["min_zoom"] == 5
        lon = Archive(os.path.join(d, "out", idx["regions"][0]["file"]))
        assert lon.get(6, 31, 21) == b"6/31/21" and lon.get(4, 7, 5) is None
    print("pmtiles self-test: ok")


def main(argv):
    if argv[:1] == ["--self-test"]:
        return self_test()
    if len(argv) >= 2 and argv[0] == "info":
        a = Archive(argv[1])
        print(json.dumps({k: a.h[k] for k in ("addressed", "entries", "contents", "min_zoom", "max_zoom", "data_length", "tile_compression", "tile_type")}))
        print("layers:", [l.get("id") for l in a.metadata().get("vector_layers", [])])
        return
    if len(argv) >= 5 and argv[0] == "extract" and argv[3] == "--bbox":
        bbox = tuple(float(v) for v in argv[4].split(","))
        opt = dict(zip(argv[5::2], argv[6::2]))
        print(extract(Archive(argv[1]), argv[2], bbox, int(opt["--minzoom"]) if "--minzoom" in opt else None, int(opt["--maxzoom"]) if "--maxzoom" in opt else None))
        return
    if len(argv) == 4 and argv[0] == "regions":
        regions(argv[1], argv[2], argv[3])
        return
    sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
