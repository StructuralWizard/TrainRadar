#!/usr/bin/env python3
"""Great Britain's places by name, for the journey planner's "from" and "to"
(docs/uk-multimodal/PLAN.md, M1): postcodes and the names of towns, streets
and points of interest, as lists the buses Worker reads one at a time
(backend-bus/src/places.js, /v1/places). Searching sends the words typed,
never where the phone is.

Sources (both approved by the maintainer, 2026-12-06):
- Code-Point Open, Ordnance Survey (OGL v3.0): every postcode unit with its
  place on the National Grid. "Contains OS data © Crown copyright and
  database right; contains Royal Mail data © Royal Mail copyright and
  database right; contains National Statistics data © Crown copyright and
  database right."
- OpenStreetMap (ODbL): named places, streets and points of interest, as
  `osmium export -f geojsonseq` writes them. The index is a database derived
  from OpenStreetMap, published as it is built.

    places.py OUT --codepoint codepo_gb.zip --osm names.geojsonseq
    places.py --self-test

Writes OUT/places-<hash>.json (every list, one after another) and
OUT/index.json: {"generated", "file", "postcodes": {"SW1A": [offset, length]},
"names": {"hig": [offset, length]}, counts}.
- a postcode list (by outward code): [[inward, lon, lat]…], in 1e-5 degrees,
  the first row ["", lon, lat] the middle of them all;
- a name list (by the first three letters of a word of the name):
  [[name, kind, town, lon, lat]…]; kind 0 a city or town, 1 a smaller place,
  2 a point of interest, 3 a street.
"""

import csv
import hashlib
import io
import json
import math
import os
import re
import sys
import zipfile
from collections import defaultdict
from datetime import datetime, timezone

# ── National Grid → WGS84 ────────────────────────────────────────────────
# Ordnance Survey's "A guide to coordinate systems in Great Britain": the
# transverse Mercator projection undone on the Airy 1830 ellipsoid, then the
# Helmert shift to WGS84 (good to about 5 m: plenty for a postcode).
_A, _B = 6377563.396, 6356256.909
_F0, _LAT0, _LON0, _N0, _E0 = 0.9996012717, math.radians(49), math.radians(-2), -100000.0, 400000.0


def _grid_to_osgb36(e, n):
    e2 = 1 - (_B * _B) / (_A * _A)
    nn = (_A - _B) / (_A + _B)
    lat = _LAT0
    m = 0.0
    for _ in range(20):
        lat = (n - _N0 - m) / (_A * _F0) + lat
        ma = (1 + nn + 1.25 * nn**2 + 1.25 * nn**3) * (lat - _LAT0)
        mb = (3 * nn + 3 * nn**2 + 21 / 8 * nn**3) * math.sin(lat - _LAT0) * math.cos(lat + _LAT0)
        mc = (15 / 8 * nn**2 + 15 / 8 * nn**3) * math.sin(2 * (lat - _LAT0)) * math.cos(2 * (lat + _LAT0))
        md = 35 / 24 * nn**3 * math.sin(3 * (lat - _LAT0)) * math.cos(3 * (lat + _LAT0))
        m = _B * _F0 * (ma - mb + mc - md)
        if abs(n - _N0 - m) < 1e-5:
            break
    s, c, t = math.sin(lat), math.cos(lat), math.tan(lat)
    nu = _A * _F0 / math.sqrt(1 - e2 * s * s)
    rho = _A * _F0 * (1 - e2) / (1 - e2 * s * s) ** 1.5
    eta2 = nu / rho - 1
    de = e - _E0
    vii = t / (2 * rho * nu)
    viii = t / (24 * rho * nu**3) * (5 + 3 * t * t + eta2 - 9 * t * t * eta2)
    ix = t / (720 * rho * nu**5) * (61 + 90 * t * t + 45 * t**4)
    x = 1 / (c * nu)
    xi = 1 / (c * 6 * nu**3) * (nu / rho + 2 * t * t)
    xii = 1 / (c * 120 * nu**5) * (5 + 28 * t * t + 24 * t**4)
    xiia = 1 / (c * 5040 * nu**7) * (61 + 662 * t * t + 1320 * t**4 + 720 * t**6)
    return (lat - vii * de**2 + viii * de**4 - ix * de**6, _LON0 + x * de - xi * de**3 + xii * de**5 - xiia * de**7)


def grid_to_wgs84(e, n):
    """Eastings and northings (metres) → (lon, lat) in WGS84 degrees."""
    lat, lon = _grid_to_osgb36(e, n)
    e2 = 1 - (_B * _B) / (_A * _A)
    s, c = math.sin(lat), math.cos(lat)
    nu = _A / math.sqrt(1 - e2 * s * s)
    x, y, z = nu * c * math.cos(lon), nu * c * math.sin(lon), nu * (1 - e2) * s
    # The Helmert shift OSGB36 → WGS84.
    tx, ty, tz = 446.448, -125.157, 542.060
    sc = -20.4894e-6
    rx, ry, rz = (math.radians(v / 3600) for v in (0.1502, 0.2470, 0.8421))
    x2 = tx + (1 + sc) * x - rz * y + ry * z
    y2 = ty + rz * x + (1 + sc) * y - rx * z
    z2 = tz - ry * x + rx * y + (1 + sc) * z
    a, b = 6378137.0, 6356752.3141
    e2w = 1 - (b * b) / (a * a)
    p = math.hypot(x2, y2)
    lat2 = math.atan2(z2, p * (1 - e2w))
    for _ in range(10):
        nu2 = a / math.sqrt(1 - e2w * math.sin(lat2) ** 2)
        lat2 = math.atan2(z2 + e2w * nu2 * math.sin(lat2), p)
    return math.degrees(math.atan2(y2, x2)), math.degrees(lat2)


# ── Postcodes ────────────────────────────────────────────────────────────
POSTCODE = re.compile(r"^([A-Z]{1,2}\d[A-Z\d]?)(\d[A-Z]{2})$")


def postcodes(z):
    """Code-Point Open's zip → {outward: [[inward, lon, lat]…]}; units with no
    place (quality 90: eastings and northings 0) are left out."""
    out = defaultdict(list)
    for name in sorted(z.namelist()):
        if not re.search(r"(^|/)Data/CSV/[a-z]{1,2}\.csv$", name, re.I):
            continue
        with z.open(name) as f:
            for row in csv.reader(io.TextIOWrapper(f, "utf-8-sig", newline="")):
                if len(row) < 4:
                    continue
                m = POSTCODE.match(row[0].replace(" ", "").upper())
                try:
                    e, n = float(row[2]), float(row[3])
                except ValueError:
                    continue
                if not m or e <= 0 or n <= 0:
                    continue
                lon, lat = grid_to_wgs84(e, n)
                out[m.group(1)].append([m.group(2), round(lon * 1e5), round(lat * 1e5)])
    for rows in out.values():
        rows.sort()
        rows.insert(0, ["", round(sum(r[1] for r in rows) / len(rows)), round(sum(r[2] for r in rows) / len(rows))])
    return out


# ── Names ────────────────────────────────────────────────────────────────
BIG = {"city", "town"}
SMALL = {"village", "suburb", "hamlet", "neighbourhood", "quarter", "borough", "island"}
ROADS = {"residential", "unclassified", "tertiary", "secondary", "primary", "trunk", "living_street", "pedestrian", "road"}
POI = {
    "amenity": {"hospital", "university", "college", "theatre", "library", "townhall", "courthouse", "ferry_terminal"},
    "tourism": {"attraction", "museum", "gallery", "zoo", "theme_park"},
    "leisure": {"stadium", "park", "sports_centre", "nature_reserve"},
    "aeroway": {"aerodrome", "terminal"},
    "shop": {"mall"},
    "historic": {"castle", "monument"},
}
# Words too common to find a name by: a name is listed under its other words.
COMMON = {"road", "street", "lane", "avenue", "close", "drive", "way", "the", "and", "of", "court", "place", "gardens", "crescent", "terrace", "grove", "park", "saint", "hill", "view", "walk", "rise", "green", "square"}
CELL = 0.05  # degrees: the grid the towns are looked up by


def words(text):
    """A name's words as the Worker splits a query (backend-bus/src/places.js)."""
    return re.findall(r"[a-z0-9]+", (text or "").lower().replace("'", ""))


def keys_of(name):
    """The lists a name is in: the first three letters of each word of three
    or more that isn't a common one; a name of common words only (The
    Avenue), under its longest."""
    ws = [w for w in words(name) if len(w) >= 3]
    good = {w[:3] for w in ws if w not in COMMON}
    return good or ({max(ws, key=len)[:3]} if ws else set())


def middle(geometry):
    """A feature's point: a node's own, the middle vertex of a way, the
    first ring's first for an area."""
    t, c = geometry.get("type"), geometry.get("coordinates")
    try:
        if t == "Point":
            return c[0], c[1]
        if t == "LineString":
            return tuple(c[len(c) // 2][:2])
        if t == "Polygon":
            ring = c[0]
            return sum(p[0] for p in ring) / len(ring), sum(p[1] for p in ring) / len(ring)
        if t in ("MultiPolygon", "MultiLineString"):
            return middle({"type": t[5:], "coordinates": c[0]})
    except (IndexError, TypeError, ZeroDivisionError):
        pass
    return None


def metres(a, b):
    kx = 111_320 * math.cos(math.radians((a[1] + b[1]) / 2))
    return math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 110_540)


class Towns:
    """The named settlements, to say which one a street is in: the nearest
    within 6 km, a town or city counting as nearer than a hamlet."""

    def __init__(self):
        self.grid = defaultdict(list)

    def add(self, name, kind, p):
        self.grid[(math.floor(p[0] / CELL), math.floor(p[1] / CELL))].append((name, kind, p))

    def of(self, p, big_only=False):
        """The nearest settlement within 6 km (a town counting as nearer than
        a hamlet); `big_only`: the nearest town or city within 12 km."""
        cx, cy = math.floor(p[0] / CELL), math.floor(p[1] / CELL)
        reach = 4 if big_only else 2
        limit = 12000 if big_only else 6000
        best = None
        for x in range(cx - reach, cx + reach + 1):
            for y in range(cy - reach, cy + reach + 1):
                for name, kind, q in self.grid.get((x, y), ()):
                    if big_only and kind != 0:
                        continue
                    d = metres(p, q) * (0.5 if kind == 0 and not big_only else 1)
                    if d <= limit and (best is None or d < best[0]):
                        best = (d, name)
        return best[1] if best else ""

    def where(self, p):
        """Where a street or a point of interest is, as people say it: its
        suburb or village and the town it belongs to ("Upperthorpe,
        Sheffield"), or the one of them there is."""
        near, big = self.of(p), self.of(p, big_only=True)
        return near if not big or big == near else f"{near}, {big}" if near else big


def names(lines):
    """`osmium export`'s features (an iterable of JSON lines) →
    [[name, kind, town, lon, lat]…], each street once per town."""
    towns = Towns()
    places, streets, pois = [], {}, {}
    for line in lines:
        line = line.strip().lstrip("\x1e")
        if not line:
            continue
        try:
            f = json.loads(line)
        except ValueError:
            continue
        tags = f.get("properties") or {}
        name = " ".join(str(tags.get("name") or "").split())[:80]
        p = middle(f.get("geometry") or {})
        if not name or not p or not words(name):
            continue
        place = tags.get("place")
        if place in BIG or place in SMALL:
            if (f.get("geometry") or {}).get("type") != "Point":
                continue
            kind = 0 if place in BIG else 1
            towns.add(name, kind, p)
            places.append([name, kind, "", p])
        elif tags.get("highway") in ROADS:
            streets.setdefault((name, round(p[0] / 0.02), round(p[1] / 0.02)), p)
        else:
            for key, values in POI.items():
                if tags.get(key) in values:
                    pois.setdefault((name, round(p[0] / 0.01), round(p[1] / 0.01)), p)
                    break
    out = []
    for name, kind, _, p in places:
        # A suburb or village says which town it is by.
        near = towns.of(p, big_only=True) if kind == 1 else ""
        out.append([name, kind, "" if near == name else near, p])
    seen = set()
    for (name, _, _), p in streets.items():
        town = towns.where(p)
        if (name, town) in seen and town:
            continue
        seen.add((name, town))
        out.append([name, 3, town, p])
    for (name, _, _), p in pois.items():
        out.append([name, 2, towns.where(p), p])
    return [[n, k, t, round(p[0] * 1e5), round(p[1] * 1e5)] for n, k, t, p in out]


def name_lists(rows):
    lists = defaultdict(list)
    for row in rows:
        for key in keys_of(row[0]):
            lists[key].append(row)
    for lst in lists.values():
        lst.sort(key=lambda r: (r[1], r[0].lower(), r[2], r[3], r[4]))
    return lists


def write(out_dir, pc, rows):
    blob = io.BytesIO()
    index = {"postcodes": {}, "names": {}}

    def put(section, key, value):
        body = json.dumps(value, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
        index[section][key] = [blob.tell(), len(body)]
        blob.write(body)
        return len(body)

    for outward in sorted(pc):
        put("postcodes", outward, pc[outward])
    biggest = ("", 0)
    for key, lst in sorted(name_lists(rows).items()):
        size = put("names", key, lst)
        if size > biggest[1]:
            biggest = (key, size)
    data = blob.getvalue()
    name = f"places-{hashlib.sha256(data).hexdigest()[:10]}.json"
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, name), "wb") as f:
        f.write(data)
    meta = {
        "generated": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "file": name,
        "units": sum(len(v) - 1 for v in pc.values()),
        "named": len(rows),
        **index,
    }
    with open(os.path.join(out_dir, "index.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, separators=(",", ":"))
    kinds = defaultdict(int)
    for r in rows:
        kinds[r[1]] += 1
    return (
        f"places: {meta['units']} postcodes in {len(pc)} outward codes; {len(rows)} names "
        f"({kinds[0]} towns, {kinds[1]} smaller places, {kinds[2]} points of interest, {kinds[3]} streets) in {len(index['names'])} lists; "
        f"{len(data) / 1e6:.1f} MB ({name}; index {os.path.getsize(os.path.join(out_dir, 'index.json')) / 1e3:.0f} kB; biggest list '{biggest[0]}' {biggest[1] / 1e3:.0f} kB)"
    )


def self_test():
    import tempfile

    # Buckingham Palace, SW1A 1AA: 529090 E, 179645 N.
    lon, lat = grid_to_wgs84(529090, 179645)
    assert abs(lat - 51.50101) < 0.0004 and abs(lon + 0.14159) < 0.0004, (lon, lat)
    # Ordnance Survey's worked example (Caister water tower): 651409.903 E, 313177.270 N.
    lon, lat = grid_to_wgs84(651409.903, 313177.270)
    assert abs(lat - 52.65798) < 0.0005 and abs(lon - 1.71605) < 0.0005, (lon, lat)
    mem = io.BytesIO()
    with zipfile.ZipFile(mem, "w") as z:
        z.writestr("Data/CSV/sw.csv", 'SW1A 1AA,10,529090,179645,E92000001,,,,,\n"SW1A2AA",10,530047,179951,E92000001\nSW1A 9ZZ,90,0,0,E92000001\nbad,10,1,1\n')
        z.writestr("Data/CSV/ab.csv", "AB101AB,10,394235,806529,S92000003\n")
        z.writestr("Doc/Code-Point_Open_Column_Headers.csv", "x\n")
    pc = postcodes(zipfile.ZipFile(mem))
    assert sorted(pc) == ["AB10", "SW1A"], sorted(pc)
    assert [r[0] for r in pc["SW1A"]] == ["", "1AA", "2AA"], pc["SW1A"]
    assert abs(pc["SW1A"][1][2] / 1e5 - 51.501) < 0.001
    assert abs(pc["AB10"][1][2] / 1e5 - 57.149) < 0.01 and abs(pc["AB10"][1][1] / 1e5 + 2.097) < 0.01, pc["AB10"]

    def feat(tags, geom):
        return json.dumps({"type": "Feature", "properties": tags, "geometry": geom})

    pt = lambda lon, lat: {"type": "Point", "coordinates": [lon, lat]}
    line = lambda *c: {"type": "LineString", "coordinates": [list(p) for p in c]}
    lines = [
        feat({"place": "city", "name": "Sheffield"}, pt(-1.4702, 53.3807)),
        feat({"place": "suburb", "name": "Upperthorpe"}, pt(-1.489, 53.39)),
        feat({"place": "village", "name": "Far Village"}, pt(-3.0, 55.0)),
        feat({"highway": "residential", "name": "Meadow  Street"}, line((-1.48, 53.386), (-1.479, 53.387), (-1.478, 53.388))),
        feat({"highway": "residential", "name": "Meadow Street"}, line((-1.477, 53.389), (-1.476, 53.39))),
        feat({"highway": "residential", "name": "Daniel Hill"}, line((-1.4895, 53.3905), (-1.4893, 53.3907))),
        feat({"highway": "footway", "name": "A Path"}, line((-1.47, 53.38), (-1.471, 53.381))),
        feat({"highway": "residential", "name": "The Avenue"}, line((-3.0, 55.001), (-3.001, 55.002))),
        feat({"highway": "residential"}, line((-1.47, 53.38), (-1.471, 53.381))),
        feat({"amenity": "hospital", "name": "Royal Hallamshire Hospital"}, {"type": "Polygon", "coordinates": [[[-1.494, 53.378], [-1.492, 53.378], [-1.492, 53.379], [-1.494, 53.378]]]}),
        "\x1e" + feat({"amenity": "bench", "name": "A bench"}, pt(-1.47, 53.38)),
        "not json",
    ]
    rows = names(lines)
    by = {r[0]: r for r in rows}
    assert sorted(by) == ["Daniel Hill", "Far Village", "Meadow Street", "Royal Hallamshire Hospital", "Sheffield", "The Avenue", "Upperthorpe"], sorted(by)
    assert len(rows) == 7, rows
    assert by["Sheffield"][1:3] == [0, ""] and by["Upperthorpe"][1:3] == [1, "Sheffield"], rows
    assert by["Meadow Street"][1:3] == [3, "Sheffield"] and by["The Avenue"][2] == "Far Village", by["Meadow Street"]
    assert by["Royal Hallamshire Hospital"][1:3] == [2, "Sheffield"], by["Royal Hallamshire Hospital"]
    # A street in a suburb: the suburb and the city it belongs to.
    assert by["Daniel Hill"][1:3] == [3, "Upperthorpe, Sheffield"], by["Daniel Hill"]
    assert keys_of("Meadow Street") == {"mea"} and keys_of("The Avenue") == {"ave"} and keys_of("St John's Road") == {"joh"}, keys_of("St John's Road")
    assert keys_of("Royal Hallamshire Hospital") == {"roy", "hal", "hos"}
    with tempfile.TemporaryDirectory() as tmp:
        print(write(tmp, pc, rows))
        meta = json.load(open(os.path.join(tmp, "index.json")))
        body = open(os.path.join(tmp, meta["file"]), "rb").read()
        off, n = meta["postcodes"]["SW1A"]
        assert json.loads(body[off : off + n])[1][0] == "1AA"
        off, n = meta["names"]["mea"]
        assert json.loads(body[off : off + n]) == [["Meadow Street", 3, "Sheffield", by["Meadow Street"][3], by["Meadow Street"][4]]]
        assert meta["units"] == 3 and meta["named"] == 7
    print("places: self-test ok")


def main():
    if "--self-test" in sys.argv:
        return self_test()
    args = sys.argv[1:]
    opts = {a: args[i + 1] for i, a in enumerate(args) if a.startswith("--") and i + 1 < len(args)}
    out_dir = next((a for i, a in enumerate(args) if not a.startswith("--") and (i == 0 or not args[i - 1].startswith("--"))), None)
    if not out_dir or "--codepoint" not in opts or "--osm" not in opts:
        sys.exit(__doc__)
    pc = postcodes(zipfile.ZipFile(opts["--codepoint"]))
    with open(opts["--osm"], encoding="utf-8") as f:
        rows = names(f)
    if len(pc) < 2000 or len(rows) < 200_000:
        sys.exit(f"places: too little to publish ({len(pc)} outward codes, {len(rows)} names)")
    print(write(out_dir, pc, rows))


if __name__ == "__main__":
    main()
