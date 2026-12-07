#!/usr/bin/env python3
"""UK buses: every bus route's line in England, by map tile, for the app's
Buses mode (docs/plan-buses.md, "Bus lines").

    UK_BODS_API_KEY=… python3 -I tools/uk/bus-lines.py OUT_DIR [--gtfs ZIP] [--previous FILE] [--osrm URL] [--keep-gtfs PATH] [--naptan CSV] [--paths FILE]
    python3 -I tools/uk/bus-lines.py --self-test

Reads BODS's GTFS timetable for England (as tools/uk/bus-routes.py does,
downloaded once; or a local ZIP). Each route's line comes from shapes.txt,
or, where a trip has no shape, from its stops in order (stop_times.txt).
With --osrm (an OSRM server on OpenStreetMap's roads, .github/workflows/
bus-lines.yml), the stops are joined along the roads, one pair of
consecutive stops at a time; a pair the router can't join sensibly (no
road near a stop, or a detour far longer than the straight line) stays
straight, as every pair is without --osrm.
Per route and direction, the three most-run lines are kept; each is
simplified (Douglas-Peucker, about 8 m) and cut into web-mercator zoom-11
tiles, the buses' tiles (backend-bus/src/tiles.js).

Writes to OUT_DIR:
- lines-<hash>.json: every tile's document, one after another, each
  {"z": 11, "x": …, "y": …, "r": [[route number, operator, hours], …],
   "l": [[route index, lon0, lat0, dlon, dlat, …], …],
   "s": [[stop id, name, lon, lat, route index, …], …]}
  (coordinates in 1e-5 degrees; a line's, each after the first as a
  difference). "hours": the hours of the day the route runs in, on any day
  of the timetable: bit h set when a bus of it is timetabled at a stop
  between h:00 and h:59 (times past 24:00 as the next day's small hours);
  0 when its times couldn't be read. "s": the bus stops in the tile with the routes that call
  there (any of a route's stop patterns, two trips of each read);
- index.json: {"generated", "z", "file", "previous", "routes", "lines", "stops",
  "tiles": {"x/y": [offset, length]}} (bytes into the file), read by the
  buses Worker to serve one tile at a time. "previous" is the file before
  this one (--previous), which stays readable until the Worker reloads.
"""

import csv
import datetime
import hashlib
import importlib.util
import io
import json
import math
import os
import re
import sys
import shutil
import tempfile
import zipfile
from array import array
from collections import Counter, defaultdict

Z = 11
KEEP_PER_DIRECTION = 3
TOLERANCE_M = 8.0
# Road routing (--osrm): a stop further than this from any road, or a road
# path longer than DETOUR × the straight line + DETOUR_M, keeps the straight line.
SNAP_M = 150.0
DETOUR, DETOUR_M = 3.0, 1000.0
ROUTE_WORKERS = 16
# England's box (backend-bus/src/bods.js ENGLAND): lines outside are dropped.
ENGLAND = (-6.5, 49.8, 2.0, 55.9)


def tile_of(lon, lat):
    n = 2 ** Z
    x = int((lon + 180) / 360 * n)
    r = math.radians(max(-85.0, min(85.0, lat)))
    y = int((1 - math.log(math.tan(r) + 1 / math.cos(r)) / math.pi) / 2 * n)
    return min(n - 1, max(0, x)), min(n - 1, max(0, y))


def simplify(pts, tol_m=TOLERANCE_M):
    """Douglas-Peucker on [(lon, lat)], in metres around the line's latitude."""
    if len(pts) < 3:
        return list(pts)
    kx = 111_320 * math.cos(math.radians(pts[0][1]))
    ky = 110_540
    xy = [(p[0] * kx, p[1] * ky) for p in pts]
    keep = [False] * len(pts)
    keep[0] = keep[-1] = True
    stack = [(0, len(pts) - 1)]
    tol2 = tol_m * tol_m
    while stack:
        a, b = stack.pop()
        ax, ay = xy[a]
        bx, by = xy[b]
        dx, dy = bx - ax, by - ay
        L2 = dx * dx + dy * dy
        worst, wi = -1.0, -1
        for i in range(a + 1, b):
            px, py = xy[i]
            if L2 == 0:
                d2 = (px - ax) ** 2 + (py - ay) ** 2
            else:
                t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / L2))
                d2 = (px - ax - t * dx) ** 2 + (py - ay - t * dy) ** 2
            if d2 > worst:
                worst, wi = d2, i
        if worst > tol2:
            keep[wi] = True
            stack.append((a, wi))
            stack.append((wi, b))
    return [p for p, k in zip(pts, keep) if k]


def cut(pts):
    """A line → {(x, y): [runs of points]}: each segment goes to every tile
    of its box (a segment is short next to a ~12-km tile), and consecutive
    segments in one tile join into one run."""
    out = defaultdict(list)
    last = {}
    for i in range(len(pts) - 1):
        (x0, y0), (x1, y1) = tile_of(*pts[i]), tile_of(*pts[i + 1])
        for x in range(min(x0, x1), max(x0, x1) + 1):
            for y in range(min(y0, y1), max(y0, y1) + 1):
                k = (x, y)
                if last.get(k) == i - 1:
                    out[k][-1].append(pts[i + 1])
                else:
                    out[k].append([pts[i], pts[i + 1]])
                last[k] = i
    return out


def encode(run):
    q = [(round(lon * 1e5), round(lat * 1e5)) for lon, lat in run]
    flat = [q[0][0], q[0][1]]
    for (a, b), (c, d) in zip(q, q[1:]):
        flat += [c - a, d - b]
    return flat


def metres(a, b):
    kx = 111_320 * math.cos(math.radians((a[1] + b[1]) / 2))
    return math.hypot((b[0] - a[0]) * kx, (b[1] - a[1]) * 110_540)


def osrm_router(base):
    """An OSRM server's base URL → route(pairs): {(stop, stop): [(lon, lat)] or None}.
    None: no road near a stop, a detour, or no answer; the pair stays straight."""
    import urllib.request
    from concurrent.futures import ThreadPoolExecutor

    base = base.rstrip("/")

    def one(pair):
        (x0, y0), (x1, y1) = pair
        url = f"{base}/route/v1/driving/{x0:.6f},{y0:.6f};{x1:.6f},{y1:.6f}?overview=full&geometries=geojson"
        try:
            with urllib.request.urlopen(url, timeout=30) as r:
                doc = json.load(r)
        except Exception:
            return pair, None, "error"
        if doc.get("code") != "Ok" or not doc.get("routes"):
            return pair, None, "no route"
        if any((w.get("distance") or 0) > SNAP_M for w in doc.get("waypoints", [])):
            return pair, None, "no road near a stop"
        rt = doc["routes"][0]
        if rt.get("distance", 0) > DETOUR * metres(*pair) + DETOUR_M:
            return pair, None, "detour"
        pts = [tuple(c) for c in rt.get("geometry", {}).get("coordinates", [])]
        if len(pts) < 2:
            return pair, None, "no route"
        # Each stop's own position at the ends: the road path between them.
        return pair, simplify([pair[0]] + pts + [pair[1]]), "road"

    def route(pairs):
        out, why = {}, Counter()
        with ThreadPoolExecutor(ROUTE_WORKERS) as ex:
            for i, (pair, pts, w) in enumerate(ex.map(one, pairs, chunksize=64), 1):
                out[pair] = pts
                why[w] += 1
                if i % 50_000 == 0:
                    print(f"bus lines: {i} of {len(pairs)} stop pairs routed", file=sys.stderr)
        print("bus lines: stop pairs " + ", ".join(f"{k} {v}" for k, v in why.most_common()), file=sys.stderr)
        if pairs and why["error"] == len(pairs):
            print("bus lines: the router never answered: stops joined straight", file=sys.stderr)
        return out

    return route


# An operator's own drawn path (--paths: London's, from TfL) is a route's
# line when the stops lie along it: nearly all within this distance of it,
# and met in order.
PATH_NEAR_M = 70.0
PATH_SHARE = 0.9


def along_path(stops, path):
    """Where each stop falls along a path → (share of stops within PATH_NEAR_M,
    [(metres along, distance from it)] per stop). The path's own length is
    measured segment by segment."""
    kx = 111_320 * math.cos(math.radians(path[0][1]))
    ky = 110_540
    xs = [(p[0] * kx, p[1] * ky) for p in path]
    cum = [0.0]
    for a, b in zip(xs, xs[1:]):
        cum.append(cum[-1] + math.hypot(b[0] - a[0], b[1] - a[1]))
    out = []
    for s in stops:
        sx, sy = s[0] * kx, s[1] * ky
        best = (float("inf"), 0.0)
        for i in range(len(xs) - 1):
            ax, ay = xs[i]
            dx, dy = xs[i + 1][0] - ax, xs[i + 1][1] - ay
            ln = dx * dx + dy * dy
            t = max(0.0, min(1.0, ((sx - ax) * dx + (sy - ay) * dy) / ln)) if ln else 0.0
            d = math.hypot(ax + t * dx - sx, ay + t * dy - sy)
            if d < best[0]:
                best = (d, cum[i] + t * math.sqrt(ln))
        out.append((best[1], best[0]))
    near = sum(1 for _, d in out if d <= PATH_NEAR_M)
    return near / len(stops), out, cum


def drawn_path(stops, paths):
    """The stretch of one of `paths` (each [(lon, lat)]) a line of stops runs
    along, from its first stop to its last, or None when none fits: the
    stops near it (PATH_SHARE of them within PATH_NEAR_M) and in its order.
    A path the other way round, or another town's route of the same number,
    doesn't fit."""
    best = None
    for path in paths:
        if len(path) < 2 or len(stops) < 2:
            continue
        share, at, cum = along_path(stops, path)
        if share < PATH_SHARE:
            continue
        along = [a for a, d in at if d <= PATH_NEAR_M]
        # In the path's order (a stop a little behind the one before: the
        # two sides of a road, a few metres).
        if any(b < a - 40 for a, b in zip(along, along[1:])) or along[-1] - along[0] < 100:
            continue
        mean = sum(d for _, d in at) / len(at)
        if best is None or mean < best[0]:
            best = (mean, path, along[0], along[-1], cum)
    if not best:
        return None
    _, path, start, end, cum = best
    out = [stops[0]]
    for i, p in enumerate(path):
        if start < cum[i] < end:
            out.append(tuple(p))
    out.append(stops[-1])
    return out


def read_paths(file):
    """--paths FILE ({"lines": {route number: [[[lon, lat], …], …]}}, written by
    tools/uk/tfl-bus-paths.py) → {number: [[(lon, lat)]]}. Unreadable: none."""
    try:
        doc = json.load(open(file, encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    out = {}
    for number, lines in (doc.get("lines") or {}).items():
        good = []
        for line in lines if isinstance(lines, list) else []:
            pts = [(float(p[0]), float(p[1])) for p in line if isinstance(p, list) and len(p) >= 2]
            if len(pts) >= 2:
                good.append(pts)
        if good:
            out[str(number).strip().upper()] = good
    return out


def along_roads(stops, legs):
    """A line of stops → the same line along the roads, leg by leg (straight where a leg has none)."""
    out = [stops[0]]
    for a, b in zip(stops, stops[1:]):
        leg = legs.get((a, b))
        out.extend(leg[1:] if leg else [b])
    return out


def rows(z, name):
    with z.open(name) as f:
        yield from csv.DictReader(io.TextIOWrapper(f, encoding="utf-8-sig", newline=""))


def in_england(lon, lat):
    return ENGLAND[0] <= lon <= ENGLAND[2] and ENGLAND[1] <= lat <= ENGLAND[3]


def is_bus(route_type):
    """GTFS route types of buses: bus (3), trolleybus (11), and the extended
    coach (200–299), bus (700–799) and trolleybus (800) ones. BODS's
    timetable also has the Underground, the DLR and trams: not drawn as bus
    routes. No type: kept."""
    try:
        n = int(route_type)
    except (TypeError, ValueError):
        return True
    return n in (3, 11, 800) or 200 <= n <= 299 or 700 <= n <= 799


# A stop's letter, from NaPTAN's Indicator ("Stop S", "Stand B", "Bay 12",
# or just "K"): what is on the stop's flag. Others ("opp", "adj", "o/s",
# "nr", "E-bound") say where the stop is, not what it is called: no letter.
LETTER = re.compile(r"^(?:(?:stop|stand|bay|stance|gate)\s+)?([A-Za-z]{1,2}\d?|\d{1,2}[A-Za-z]?)$", re.IGNORECASE)
NOT_LETTERS = {"OPP", "ADJ", "NR", "OS", "AT", "ON", "BY", "NO", "IN", "E", "W", "N", "S", "NE", "NW", "SE", "SW", "EB", "WB", "NB", "SB"}


def stop_letter(indicator):
    """NaPTAN's Indicator → the stop's letter ("S", "KK", "12"), or ""."""
    text = (indicator or "").strip()
    m = LETTER.match(text)
    if not m:
        return ""
    letter = m.group(1).upper()
    # A bare word that is a direction or a preposition isn't a letter;
    # "Stop E" is.
    if letter in NOT_LETTERS and len(text) == len(m.group(1)):
        return ""
    return letter


def naptan_letters(path):
    """NaPTAN's access-nodes CSV → {ATCO code: letter}, for the stops that have one."""
    out = {}
    with open(path, newline="", encoding="utf-8-sig", errors="replace") as f:
        for row in csv.DictReader(f):
            letter = stop_letter(row.get("Indicator"))
            if letter and row.get("ATCOCode"):
                out[row["ATCOCode"]] = letter
    return out


def with_letter(name, letter):
    """The stop's name with its letter, as the app reads it: "Balham Station (Stop A)"."""
    return f"{name} (Stop {letter})" if letter and name and not re.search(r"\((?:Stop|Stand|Bay)\s", name) else name


def build(z, route=None, letters=None, paths=None):
    """The timetable (a ZipFile) → (routes [(number, operator)], lines [(route index, [(lon, lat)])],
    stops [(stop id, name, (lon, lat), [route index…])]).
    route: osrm_router's function, to join the stops of lines without a shape along the roads."""
    names = set(z.namelist())
    agencies = {a["agency_id"]: (a.get("agency_name") or "").strip() for a in rows(z, "agency.txt")}
    route_info = {}
    not_bus = Counter()
    for r in rows(z, "routes.txt"):
        rid = (r.get("route_id") or "").strip()
        if not is_bus(r.get("route_type")):
            not_bus[(r.get("route_type") or "").strip()] += 1
            continue
        number = (r.get("route_short_name") or "").strip() or (r.get("route_long_name") or "").strip()[:12]
        if rid:
            route_info[rid] = (number, agencies.get(r.get("agency_id", ""), ""))
    if not_bus:
        print("bus lines: not buses, left out: " + ", ".join(f"type {k} ×{v}" for k, v in sorted(not_bus.items())), file=sys.stderr)
    # Trips per (route, direction, shape or trip).
    runs = Counter()
    by_shape = {}
    sample_trip = {}
    # The stops' routes: two trips of each route, direction and shape (or
    # none) are read, enough to find every stop of every pattern.
    pattern_trips = defaultdict(int)
    serving = {}  # trip id → route id
    trip_route = {}  # every bus trip → route id, for the hours each route runs in
    hours = defaultdict(int)  # route id → bits, one per hour of the day
    for t in rows(z, "trips.txt"):
        rid = (t.get("route_id") or "").strip()
        if rid not in route_info:
            continue
        d = (t.get("direction_id") or "").strip()
        sid = (t.get("shape_id") or "").strip() if "shapes.txt" in names else ""
        trip_route[t["trip_id"]] = rid
        pk = (rid, d, sid)
        if pattern_trips[pk] < 2:
            pattern_trips[pk] += 1
            serving[t["trip_id"]] = rid
        key = (rid, d, ("s", sid) if sid else None)
        if sid:
            runs[key] += 1
            by_shape.setdefault(sid, key)
        else:
            # No shape: one trip stands for the route and direction until its
            # stops are read (the most common stop pattern is chosen later).
            k = (rid, d, "t")
            runs[k] += 1
            if len(sample_trip.setdefault(k, [])) < 5:
                sample_trip[k].append(t["trip_id"])
    # The most-run shapes per route and direction.
    best = defaultdict(list)
    for key, n in runs.items():
        best[key[:2]].append((n, key))
    wanted_shapes = set()
    wanted_trips = {}
    for _, lst in best.items():
        lst.sort(key=lambda nk: -nk[0])  # most-run first (keys mix shapes and trips)
        shaped = [k for _, k in lst if k[2] and k[2] != "t"][:KEEP_PER_DIRECTION]
        for k in shaped:
            wanted_shapes.add(k[2][1])
        if not shaped:
            for k in [k for _, k in lst if k[2] == "t"]:
                for tid in sample_trip.get(k, []):
                    wanted_trips[tid] = k
    lines = []  # (route id, [(lon, lat)])
    if wanted_shapes:
        pts = defaultdict(lambda: (array("d"), array("d"), array("d")))
        for s in rows(z, "shapes.txt"):
            sid = s.get("shape_id", "")
            if sid not in wanted_shapes:
                continue
            seq, lat, lon = pts[sid]
            try:
                seq.append(float(s.get("shape_pt_sequence") or len(seq)))
                lat.append(float(s["shape_pt_lat"]))
                lon.append(float(s["shape_pt_lon"]))
            except (KeyError, ValueError):
                continue
        for sid, (seq, lat, lon) in pts.items():
            order = sorted(range(len(seq)), key=seq.__getitem__)
            lines.append((by_shape[sid][0], [(lon[i], lat[i]) for i in order]))
    # How many lines came with their path drawn (the operators' own, in
    # the timetable's shapes.txt); the rest are made from their stops below.
    print(f"bus lines: {len(lines)} lines with the timetable's own drawn path; {len(set(k[:2] for k in wanted_trips.values()))} routes and directions with stops only", file=sys.stderr)
    stops, stop_names = {}, {}
    for st in rows(z, "stops.txt"):
        try:
            stops[st["stop_id"]] = (float(st["stop_lon"]), float(st["stop_lat"]))
            stop_names[st["stop_id"]] = with_letter((st.get("stop_name") or "").strip(), (letters or {}).get(st["stop_id"], ""))
        except (KeyError, ValueError):
            pass
    seqs = defaultdict(list)
    stop_routes = defaultdict(set)
    for st in rows(z, "stop_times.txt"):
        tid = st.get("trip_id")
        sid = st.get("stop_id")
        rid = trip_route.get(tid)
        if rid is not None:
            hm = st.get("departure_time") or st.get("arrival_time") or ""
            try:
                hours[rid] |= 1 << (int(hm[: hm.index(":")]) % 24)
            except ValueError:
                pass
        if tid in serving and sid in stops:
            stop_routes[sid].add(serving[tid])
        if tid in wanted_trips:
            p = stops.get(sid)
            if p:
                seqs[tid].append((int(st.get("stop_sequence") or 0), p))
    if wanted_trips:
        # Per route and direction, the longest of its sample trips.
        chosen = {}
        for tid, s in seqs.items():
            k = wanted_trips[tid]
            if len(s) > len(chosen.get(k, [])):
                chosen[k] = s
        stop_lines = []
        for k, s in chosen.items():
            pts = [p for _, p in sorted(s)]
            # The same stop twice in a row (a timing point): once.
            stop_lines.append((k[0], [p for i, p in enumerate(pts) if i == 0 or p != pts[i - 1]]))
        # The operator's own drawn path where there is one and the stops lie
        # along it (London's routes, from TfL); the roads for the rest.
        drawn = {}
        for i, (rid, pts) in enumerate(stop_lines):
            own = (paths or {}).get(route_info[rid][0].upper())
            got = drawn_path(pts, own) if own else None
            if got:
                drawn[i] = got
        if paths:
            print(f"bus lines: {len(drawn)} lines along their operator's own path (of {sum(1 for rid, _ in stop_lines if route_info[rid][0].upper() in paths)} with one)", file=sys.stderr)
        legs = {}
        if route:
            pairs = sorted({(a, b) for i, (_, pts) in enumerate(stop_lines) if i not in drawn for a, b in zip(pts, pts[1:])
                            if in_england(*a) and in_england(*b)})
            legs = route(pairs)
        for i, (rid, pts) in enumerate(stop_lines):
            lines.append((rid, drawn[i] if i in drawn else along_roads(pts, legs) if len(pts) > 1 else pts))
    # Routes used, in order of first use; lines simplified and deduplicated.
    rindex, routes, out, seen = {}, [], [], set()

    def ri(rid):
        if rid not in rindex:
            rindex[rid] = len(routes)
            routes.append([*route_info[rid], hours.get(rid, 0)])
        return rindex[rid]

    for rid, pts in lines:
        pts = [p for p in pts if in_england(*p)]
        if len(pts) < 2:
            continue
        pts = simplify(pts)
        sig = (rid, tuple(pts))
        if sig in seen:
            continue
        seen.add(sig)
        out.append((ri(rid), pts))
    # The stops a bus calls at, in England, with their routes (by number).
    out_stops = []
    for sid, rids in sorted(stop_routes.items()):
        p = stops[sid]
        if in_england(*p):
            idx = sorted({ri(r) for r in rids}, key=lambda i: (routes[i][0].zfill(6), routes[i][1]))
            out_stops.append((sid, stop_names.get(sid, ""), p, idx))
    return routes, out, out_stops


def tiles_of(routes, lines, stops=()):
    """→ {"x/y": document (bytes)}."""
    per = defaultdict(list)
    for ri, pts in lines:
        for k, runs in cut(pts).items():
            for run in runs:
                per[k].append((ri, run))
    per_stops = defaultdict(list)
    for st in stops:
        per_stops[tile_of(*st[2])].append(st)
    docs = {}
    for x, y in sorted(set(per) | set(per_stops)):
        local, rl, ls, ss = {}, [], [], []

        def li(ri):
            if ri not in local:
                local[ri] = len(rl)
                rl.append(routes[ri])
            return local[ri]

        for ri, run in per.get((x, y), []):
            ls.append([li(ri)] + encode(run))
        for sid, name, (lon, lat), idx in per_stops.get((x, y), []):
            ss.append([sid, name, round(lon * 1e5), round(lat * 1e5)] + [li(i) for i in idx])
        doc = {"z": Z, "x": x, "y": y, "r": rl, "l": ls, "s": ss}
        docs[f"{x}/{y}"] = json.dumps(doc, ensure_ascii=False, separators=(",", ":")).encode()
    return docs


def search_words(name):
    """A name's words for the stop search: lower case, letters and digits
    only. The Worker (backend-bus/src/search.js) splits a query the same way."""
    return re.findall(r"[a-z0-9]+", (name or "").lower())


def search_shards(stops):
    """The stops by the first three characters of each word of their name
    (a word of two by its two): {"tra": [[stop id, name, lon, lat]…]}, in
    1e-5 degrees, each list by name then id. The search reads one list."""
    shards = defaultdict(list)
    for sid, name, (lon, lat), _ in stops:
        row = [sid, name, round(lon * 1e5), round(lat * 1e5)]
        for key in {w[:3] for w in search_words(name) if len(w) >= 2}:
            shards[key].append(row)
    for rows in shards.values():
        rows.sort(key=lambda r: (r[1].lower(), r[0]))
    return shards


def route_shards(routes, lines):
    """The routes by the first two characters of their number, for the
    search: {"38": [[number, operator, lon, lat]…]} in 1e-5 degrees, the
    point the middle of the route's first line (where the map goes)."""
    mid = {}
    for ri, pts in lines:
        mid.setdefault(ri, pts[len(pts) // 2])
    shards = defaultdict(list)
    for ri, (lon, lat) in sorted(mid.items()):
        number, operator = routes[ri][0], routes[ri][1]
        key = "".join(search_words(number))[:2]
        if key:
            shards[key].append([number, operator, round(lon * 1e5), round(lat * 1e5)])
    for rows in shards.values():
        rows.sort(key=lambda r: (r[0].zfill(6), r[1], r[2], r[3]))
    return shards


def write(out_dir, routes, lines, previous=None, stops=()):
    docs = tiles_of(routes, lines, stops)
    blob = io.BytesIO()
    index = {}
    for k, body in docs.items():
        index[k] = [blob.tell(), len(body)]
        blob.write(body)
    # After the tiles, in the same file: the stops by name, for the search.
    search = {}
    for key, rows in sorted(search_shards(stops).items()):
        body = json.dumps(rows, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
        search[key] = [blob.tell(), len(body)]
        blob.write(body)
    route_search = {}
    for key, rows in sorted(route_shards(routes, lines).items()):
        body = json.dumps(rows, separators=(",", ":"), ensure_ascii=False).encode("utf-8")
        route_search[key] = [blob.tell(), len(body)]
        blob.write(body)
    data = blob.getvalue()
    name = f"lines-{hashlib.sha256(data).hexdigest()[:10]}.json"
    os.makedirs(out_dir, exist_ok=True)
    with open(os.path.join(out_dir, name), "wb") as f:
        f.write(data)
    meta = {
        "generated": datetime.date.today().isoformat(),
        "z": Z,
        "file": name,
        "previous": previous if previous and previous != name else None,
        "routes": len(routes),
        "lines": len(lines),
        "stops": len(stops),
        "tiles": index,
        "search": search,
        "route_search": route_search,
    }
    with open(os.path.join(out_dir, "index.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, separators=(",", ":"))
    biggest = max((v[1] for v in index.values()), default=0)
    return f"bus lines: {len(routes)} routes, {len(lines)} lines, {len(stops)} stops, {len(index)} tiles, {len(data) / 1e6:.1f} MB ({name}; biggest tile {biggest / 1e3:.0f} kB)"


def what_came(dest, e, ctype, length):
    """What came instead of the zip, never the URL: the error, size, type and first bytes."""
    size = os.path.getsize(dest) if os.path.exists(dest) else 0
    head = b""
    if size:
        with open(dest, "rb") as f:
            head = f.read(24)
    shown = "".join(chr(b) if 32 <= b < 127 else "." for b in head)
    of = f" of {int(length) / 1e6:.1f} MB" if length and str(length).isdigit() else ""
    return f"{type(e).__name__}; {size / 1e6:.1f} MB{of}; {ctype}; starts {shown!r}"


def open_bods():
    """BODS's timetable for England, as tools/uk/bus-routes.py opens it."""
    here = os.path.dirname(os.path.abspath(__file__))
    spec = importlib.util.spec_from_file_location("bus_routes", os.path.join(here, "bus-routes.py"))
    br = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(br)
    import urllib.parse

    key = os.environ.get("UK_BODS_API_KEY", "").strip()
    path = "/timetable/download/gtfs-file/all/"
    tmp = tempfile.mkdtemp()
    errors = []
    dest = os.path.join(tmp, "gtfs.zip")
    for with_key in (False, True):
        if with_key and not key:
            break
        url = br.HOST + path + (f"?api_key={urllib.parse.quote(key, safe='')}" if with_key else "")
        who = "with" if with_key else "without"
        for attempt in (1, 2, 3):
            ctype, length = "?", None
            try:
                # Whole: shapes and stop times are most of the file.
                with br.request(url, path) as r, open(dest, "wb") as out:
                    ctype = r.headers.get("Content-Type", "?")
                    length = r.headers.get("Content-Length")
                    while chunk := r.read(1 << 20):
                        out.write(chunk)
                return zipfile.ZipFile(dest)
            except br.Refused as e:
                errors.append(f"{who} the key: {e}")
                break
            except Exception as e:  # a cut download or something else than a zip
                errors.append(f"{who} the key, try {attempt}: not a zip ({what_came(dest, e, ctype, length)})")
                print(errors[-1], file=sys.stderr)
    sys.exit("bus lines: " + "; ".join(errors))


def self_test():
    def table(head, data):
        b = io.StringIO()
        w = csv.writer(b, lineterminator="\n")
        w.writerow(head)
        w.writerows(data)
        return b.getvalue()

    mem = io.BytesIO()
    with zipfile.ZipFile(mem, "w") as z:
        z.writestr("agency.txt", table(["agency_id", "agency_name"], [["A", "Go-Ahead London"]]))
        # The Bakerloo (type 1, the Underground) is in BODS's timetable too: left out.
        z.writestr("routes.txt", table(["route_id", "agency_id", "route_short_name", "route_long_name", "route_type"],
                                       [["R38", "A", "38", "", "3"], ["R73", "A", "73", "", "3"], ["RX", "A", "X5", "", "200"],
                                        ["RB", "A", "Bakerloo", "", "1"]]))
        # 38: two shapes one way (one run more), one the other; 73: no shape.
        z.writestr("trips.txt", table(["route_id", "trip_id", "direction_id", "shape_id"],
                                      [["R38", "t1", "0", "s1"], ["R38", "t2", "0", "s1"], ["R38", "t3", "0", "s2"],
                                       ["R38", "t4", "1", "s3"], ["R73", "t5", "0", ""], ["R73", "t6", "0", ""],
                                       # X5 one way: one trip with a shape, one without, as often run.
                                       ["RX", "t7", "0", "s4"], ["RX", "t8", "0", ""], ["RB", "t9", "0", ""]]))
        # s1 crosses from one zoom-11 tile into the next (x 1023 → 1024 at lon 0).
        z.writestr("shapes.txt", table(["shape_id", "shape_pt_lat", "shape_pt_lon", "shape_pt_sequence"],
                                       [["s1", 51.5, -0.02, 1], ["s1", 51.5, -0.01, 2], ["s1", 51.50001, -0.005, 3],
                                        ["s1", 51.5, 0.01, 4], ["s2", 51.51, -0.02, 1], ["s2", 51.51, -0.03, 2],
                                        ["s3", 51.52, -0.02, 2], ["s3", 51.52, -0.03, 1],
                                        ["s4", 51.56, -0.2, 1], ["s4", 51.57, -0.2, 2]]))
        z.writestr("stops.txt", table(["stop_id", "stop_name", "stop_lat", "stop_lon"],
                                      [["a", "Angel", 51.53, -0.1], ["b", "Barnsbury", 51.54, -0.1], ["c", "Canonbury", 51.55, -0.1],
                                       ["z", "No bus", 51.56, -0.1]]))
        # The 38 (t1) calls at a too; z has no bus.
        # The 73 runs by day (07:10 to 08:05); the 38 at night (23:50 to
        # 25:10, that is 01:10); the X5's times aren't given.
        z.writestr("stop_times.txt", table(["trip_id", "stop_id", "stop_sequence", "departure_time"],
                                           [["t5", "b", 2, "07:20:00"], ["t5", "a", 1, "07:10:00"], ["t6", "a", 1, "07:40:00"],
                                            ["t6", "b", 2, "07:50:00"], ["t6", "c", 3, "08:05:00"],
                                            ["t1", "a", 1, "23:50:00"], ["t2", "a", 1, "25:10:00"], ["t9", "a", 1, "09:00:00"],
                                            ["t9", "z", 2, "09:10:00"]]))
    # Stop letters from NaPTAN's Indicator: what is on the flag, not where it is.
    for indicator, letter in [("Stop S", "S"), ("Stand b", "B"), ("KK", "KK"), ("Bay 12", "12"), ("Stop E", "E"), ("E1", "E1"),
                              ("opp", ""), ("adj", ""), ("o/s", ""), ("E", ""), ("NW", ""), ("E-bound", ""), ("near", ""), ("", ""), (None, "")]:
        assert stop_letter(indicator) == letter, (indicator, stop_letter(indicator))
    assert with_letter("Balham Station", "A") == "Balham Station (Stop A)"
    assert with_letter("Balham Station", "") == "Balham Station" and with_letter("Angel (Stop K)", "K") == "Angel (Stop K)"
    with tempfile.TemporaryDirectory() as tmp:
        path = os.path.join(tmp, "naptan.csv")
        with open(path, "w", encoding="utf-8") as f:
            f.write("ATCOCode,CommonName,Indicator,StopType\na,Angel,Stop K,BCT\nb,Barnsbury,opp,BCT\nz,Zoo,Stand 2,BCS\n")
        assert naptan_letters(path) == {"a": "K", "z": "2"}
    lettered = {sid: name for sid, name, _, _ in build(zipfile.ZipFile(mem), None, {"a": "K"})[2]}
    assert lettered == {"a": "Angel (Stop K)", "b": "Barnsbury", "c": "Canonbury"}, lettered
    routes, lines, stops = build(zipfile.ZipFile(mem))
    assert sorted(r[0] for r in routes) == ["38", "73", "X5"], routes
    by_number = {r[0]: r[2] for r in routes}
    assert by_number == {"73": 1 << 7 | 1 << 8, "38": 1 << 23 | 1 << 1, "X5": 0}, by_number  # the hours each runs in
    assert len(lines) == 5, lines  # s1, s2, s3, 73's stops and X5's shape
    s1 = next(p for _, p in lines if p[0] == (-0.02, 51.5))
    assert (-0.01, 51.5) not in s1 and len(s1) == 2, s1  # straight: simplified to its ends
    s3 = next(p for _, p in lines if p[0][1] == 51.52)
    assert s3[0] == (-0.03, 51.52), s3  # shape points in sequence order
    l73 = next(p for ri, p in lines if routes[ri][0] == "73")
    assert l73 == [(-0.1, 51.53), (-0.1, 51.55)], l73  # the longer trip (t6), in stop order, simplified
    named = {sid: (name, sorted(routes[i][0] for i in idx)) for sid, name, _, idx in stops}
    assert named == {"a": ("Angel", ["38", "73"]), "b": ("Barnsbury", ["73"]), "c": ("Canonbury", ["73"])}, named
    docs = tiles_of(routes, lines, stops)
    ss = json.loads(docs["1023/680"])  # the stops north of 51.51
    a = next(x for x in ss["s"] if x[0] == "a")
    assert a[1:4] == ["Angel", -10000, 5153000] and sorted(ss["r"][i][0] for i in a[4:]) == ["38", "73"], (a, ss["r"])
    assert "1023/681" in docs and "1024/681" in docs, docs.keys()
    d = json.loads(docs["1024/681"])
    assert d["r"] == [["38", "Go-Ahead London", 1 << 23 | 1 << 1]] and d["l"][0][1:3] == [-2000, 5150000], d
    assert d["l"][0][3:5] == [3000, 0], d  # the second point as a difference
    with tempfile.TemporaryDirectory() as tmp:
        print(write(tmp, routes, lines, previous="lines-old.json", stops=stops))
        meta = json.load(open(os.path.join(tmp, "index.json")))
        body = open(os.path.join(tmp, meta["file"]), "rb").read()
        off, n = meta["tiles"]["1024/681"]
        assert json.loads(body[off:off + n]) == d
        assert meta["previous"] == "lines-old.json" and meta["routes"] == 3 and meta["stops"] == 3
        # The stops by name, after the tiles: "ang" finds Angel, by a range read.
        assert sorted(meta["search"]) == ["ang", "bar", "can"], meta["search"]
        off, n = meta["search"]["ang"]
        assert json.loads(body[off:off + n]) == [["a", "Angel", -10000, 5153000]], body[off:off + n]
        assert sorted(meta["route_search"]) == ["38", "73", "x5"], meta["route_search"]
        off, n = meta["route_search"]["x5"]
        x5 = json.loads(body[off:off + n])
        assert len(x5) == 1 and x5[0][0] == "X5" and len(x5[0]) == 4, x5
        assert search_words("St. Paul's (Stop SK)") == ["st", "paul", "s", "stop", "sk"]
        shards = search_shards([("x", "St Paul's Road (Stop K)", (-0.1, 51.5), [])])
        assert sorted(shards) == ["pau", "roa", "st", "sto"], sorted(shards)
    road_test(zipfile.ZipFile(mem))
    print("bus lines: self-test ok")


def road_test(z):
    """--osrm against a stand-in OSRM server: a's and b's road bends east;
    b→c answers with a detour, so it stays straight."""
    import threading
    import urllib.parse
    from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

    asked = []

    class Fake(BaseHTTPRequestHandler):
        def do_GET(self):
            u = urllib.parse.urlsplit(self.path)
            (x0, y0), (x1, y1) = [tuple(map(float, c.split(","))) for c in u.path.rsplit("/", 1)[1].split(";")]
            asked.append(((x0, y0), (x1, y1)))
            q = urllib.parse.parse_qs(u.query)
            assert q["overview"] == ["full"] and q["geometries"] == ["geojson"], q
            if y1 == 51.54:  # a → b: by the road 600 m east
                coords, dist = [[x0, y0], [x0 + 0.009, (y0 + y1) / 2], [x1, y1]], 1600
            else:  # b → c: 9 km round for 1.1 km
                coords, dist = [[x0, y0], [x0 + 0.05, y0], [x1, y1]], 9000
            body = json.dumps({"code": "Ok", "routes": [{"distance": dist, "geometry": {"coordinates": coords}}],
                               "waypoints": [{"distance": 3}, {"distance": 4}]}).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, *a):
            pass

    srv = ThreadingHTTPServer(("127.0.0.1", 0), Fake)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    try:
        routes, lines, _ = build(z, osrm_router(f"http://127.0.0.1:{srv.server_address[1]}/"))
    finally:
        srv.shutdown()
    assert sorted(asked) == [((-0.1, 51.53), (-0.1, 51.54)), ((-0.1, 51.54), (-0.1, 51.55))], asked
    l73 = next(p for ri, p in lines if routes[ri][0] == "73")
    l73 = [(round(x, 6), round(y, 6)) for x, y in l73]
    assert l73 == [(-0.1, 51.53), (-0.091, 51.535), (-0.1, 51.54), (-0.1, 51.55)], l73  # b→c straight
    assert len(lines) == 5, lines  # the shapes untouched
    # No server: every pair straight, as without --osrm.
    route = osrm_router("http://127.0.0.1:9/")
    assert route([((-0.1, 51.53), (-0.1, 51.54))]) == {((-0.1, 51.53), (-0.1, 51.54)): None}
    # An operator's own path: a road that bends east between the stops, and
    # goes on past them at both ends.
    path = [(-0.100, 51.520), (-0.100, 51.530), (-0.095, 51.535), (-0.100, 51.540), (-0.100, 51.550)]
    stops3 = [(-0.1001, 51.5301), (-0.0951, 51.5350), (-0.1001, 51.5399)]
    got = drawn_path(stops3, [path])
    assert got == [stops3[0], (-0.095, 51.535), stops3[2]], got
    # The other way round, another town's route of that number, a path that
    # misses a third of the stops: none fits.
    assert drawn_path(stops3[::-1], [path]) is None
    assert drawn_path([(-1.5, 53.8), (-1.49, 53.81)], [path]) is None
    assert drawn_path(stops3 + [(-0.110, 51.541), (-0.112, 51.542)], [path]) is None
    # Two paths: the one the stops lie nearer to.
    assert drawn_path(stops3, [[(a + 0.0005, b) for a, b in path], path]) == got


def main():
    args = sys.argv[1:]
    if args == ["--self-test"]:
        return self_test()
    if not args:
        sys.exit(__doc__)
    out_dir = args[0]
    opts = dict(zip(args[1::2], args[2::2]))
    z = zipfile.ZipFile(opts["--gtfs"]) if "--gtfs" in opts else open_bods()
    if opts.get("--keep-gtfs") and "--gtfs" not in opts:
        # For tools/uk/bus-times.py: the timetable downloaded once a week.
        shutil.copyfile(z.filename, opts["--keep-gtfs"])
    letters = {}
    if opts.get("--naptan"):
        try:
            letters = naptan_letters(opts["--naptan"])
            print(f"stop letters from NaPTAN: {len(letters)}")
        except OSError as e:
            print(f"warning: no stop letters (NaPTAN not read: {e})")
    paths = read_paths(opts["--paths"]) if opts.get("--paths") else None
    if opts.get("--paths"):
        print(f"operators' own paths: {len(paths)} route numbers")
    routes, lines, stops = build(z, osrm_router(opts["--osrm"]) if opts.get("--osrm") else None, letters, paths)
    if not lines:
        sys.exit("bus lines: no lines in the timetable")
    print(write(out_dir, routes, lines, opts.get("--previous"), stops))


if __name__ == "__main__":
    main()
