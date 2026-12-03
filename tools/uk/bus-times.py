#!/usr/bin/env python3
"""UK buses: every bus stop's departures and every bus trip's stops, for
the next DAYS days, for the buses Worker (docs/plan-buses.md, "Times").

    python3 -I tools/uk/bus-times.py OUT_DIR --gtfs ZIP [--previous FILE,FILE…] [--today YYYY-MM-DD]
    python3 -I tools/uk/bus-times.py --self-test

Reads BODS's GTFS timetable for England (the zip tools/uk/bus-lines.py
downloaded, --keep-gtfs). Only bus, coach and trolleybus routes
(bus-lines.py is_bus), only trips that run on one of the DAYS days from
--today (England's date; calendar.txt and calendar_dates.txt).

Writes to OUT_DIR:
- times-<hash>-<n>.bin: gzip members, one after another, each one JSON
  document, in files of at most PART_MAX bytes:
  - a stop's departures: {"r": [[number, operator]…], "h": [headsign…],
    "d": [[seconds after its service day's midnight, route index,
    headsign index, days, trip id]…]} by time; "days": bit i set when the
    trip runs on day i (0 = "base");
  - a trip: {"id", "r": [number, operator], "h", "m": days,
    "s": [[stop id, seconds, lon, lat]…]} (positions in 1e-5 degrees);
  - per zoom-11 tile, its stops: {stop id: [file, offset, length]};
  - per trip shard (shard_of(trip id)), its trips: {trip id: [file, offset, length]};
- index.json: {"generated", "base", "days", "files", "previous", "stops",
  "trips", "departures", "tiles": {"x/y": [file, offset, length]},
  "shards": [[file, offset, length]…]} ("file": an index into "files";
  "previous": last week's files, to delete once this index is up), read by the
  buses Worker to answer one stop or one trip with two byte-range reads.
"""

import datetime
import gzip
import hashlib
import importlib.util
import io
import json
import os
import sys
import tempfile
import zipfile
from array import array
from collections import defaultdict

DAYS = 16
SHARDS = 512
# Cloudflare's upload tool (wrangler r2 object put) takes files of 300 MiB at most.
PART_MAX = 256 << 20


def _lines():
    here = os.path.dirname(os.path.abspath(__file__))
    spec = importlib.util.spec_from_file_location("bus_lines", os.path.join(here, "bus-lines.py"))
    m = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(m)
    return m


BL = _lines()


def shard_of(trip_id):
    """FNV-1a (32 bits) of the trip id's UTF-8 bytes, modulo SHARDS: the same in backend-bus/src/times.js."""
    h = 0x811C9DC5
    for b in trip_id.encode():
        h = ((h ^ b) * 0x01000193) & 0xFFFFFFFF
    return h % SHARDS


def seconds(hms):
    """"25:10:00" → 90600 (GTFS times run past midnight), or None."""
    try:
        h, m, s = (hms or "").strip().split(":")
        return int(h) * 3600 + int(m) * 60 + int(s)
    except ValueError:
        return None


def service_days(z, base):
    """{service id: bits of the DAYS days from base it runs on}."""
    names = set(z.namelist())
    days = [base + datetime.timedelta(days=i) for i in range(DAYS)]
    mask = defaultdict(int)
    if "calendar.txt" in names:
        wd = ["monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"]
        for c in BL.rows(z, "calendar.txt"):
            try:
                start = datetime.datetime.strptime(c["start_date"].strip(), "%Y%m%d").date()
                end = datetime.datetime.strptime(c["end_date"].strip(), "%Y%m%d").date()
            except (KeyError, ValueError):
                continue
            m = 0
            for i, d in enumerate(days):
                if start <= d <= end and (c.get(wd[d.weekday()]) or "0").strip() == "1":
                    m |= 1 << i
            mask[c["service_id"]] |= m
    if "calendar_dates.txt" in names:
        index = {d: i for i, d in enumerate(days)}
        for c in BL.rows(z, "calendar_dates.txt"):
            try:
                d = datetime.datetime.strptime(c["date"].strip(), "%Y%m%d").date()
            except (KeyError, ValueError):
                continue
            if d not in index:
                continue
            bit = 1 << index[d]
            if (c.get("exception_type") or "").strip() == "1":
                mask[c["service_id"]] |= bit
            elif (c.get("exception_type") or "").strip() == "2":
                mask[c["service_id"]] &= ~bit
    return mask


def build(z, base):
    """The timetable → (stops {id: (name, lon, lat)}, routes [(number, operator)],
    trips [(trip id, route index, headsign, days)], rows: arrays (trip, stop, sequence, seconds))."""
    agencies = {a["agency_id"]: (a.get("agency_name") or "").strip() for a in BL.rows(z, "agency.txt")}
    route_index, routes = {}, []
    for r in BL.rows(z, "routes.txt"):
        rid = (r.get("route_id") or "").strip()
        if not rid or not BL.is_bus(r.get("route_type")):
            continue
        number = (r.get("route_short_name") or "").strip() or (r.get("route_long_name") or "").strip()[:12]
        route_index[rid] = len(routes)
        routes.append((number, agencies.get(r.get("agency_id", ""), "")))
    days = service_days(z, base)
    trip_index, trips = {}, []
    for t in BL.rows(z, "trips.txt"):
        ri = route_index.get((t.get("route_id") or "").strip())
        m = days.get(t.get("service_id"), 0)
        if ri is None or not m:
            continue
        trip_index[t["trip_id"]] = len(trips)
        trips.append([t["trip_id"], ri, (t.get("trip_headsign") or "").strip(), m])
    stops = {}
    for s in BL.rows(z, "stops.txt"):
        try:
            stops[s["stop_id"]] = ((s.get("stop_name") or "").strip(), float(s["stop_lon"]), float(s["stop_lat"]))
        except (KeyError, ValueError):
            pass
    stop_ids = list(stops)
    stop_ix = {sid: i for i, sid in enumerate(stop_ids)}
    tr, st, sq, tm = array("i"), array("i"), array("i"), array("i")
    for row in BL.rows(z, "stop_times.txt"):
        ti = trip_index.get(row.get("trip_id"))
        si = stop_ix.get(row.get("stop_id"))
        if ti is None or si is None:
            continue
        t = seconds(row.get("departure_time"))
        if t is None:  # only an arrival time (a trip's last stop, often)
            t = seconds(row.get("arrival_time"))
        if t is None:
            continue
        try:
            q = int(row.get("stop_sequence") or 0)
        except ValueError:
            q = 0
        tr.append(ti)
        st.append(si)
        sq.append(q)
        tm.append(t)
    return stops, stop_ids, routes, trips, (tr, st, sq, tm)


def documents(stops, stop_ids, routes, trips, rows):
    """→ (trip docs, stop docs): two generators of (id, dict), made one at a
    time so that England's millions of stop times never sit in memory twice."""
    tr, st, sq, tm = rows
    by_trip = defaultdict(list)
    for i in range(len(tr)):
        by_trip[tr[i]].append(i)
    for idx in by_trip.values():
        idx.sort(key=lambda i: sq[i])
    for ti, idx in by_trip.items():
        if not trips[ti][2]:  # no headsign: the last stop's name
            trips[ti][2] = stops[stop_ids[st[idx[-1]]]][0]

    def trip_docs():
        for ti in sorted(by_trip, key=lambda ti: trips[ti][0]):
            idx = by_trip[ti]
            tid, ri, head, m = trips[ti]
            yield tid, {
                "id": tid,
                "r": list(routes[ri]),
                "h": head,
                "m": m,
                "s": [[stop_ids[st[i]], tm[i], round(stops[stop_ids[st[i]]][1] * 1e5), round(stops[stop_ids[st[i]]][2] * 1e5)] for i in idx],
            }

    def stop_docs():
        by_stop = defaultdict(list)
        for idx in by_trip.values():
            for i in idx[:-1]:  # a trip's last stop: no departure from it
                by_stop[st[i]].append(i)
        for si in sorted(by_stop, key=lambda si: stop_ids[si]):
            idx = sorted(by_stop[si], key=lambda i: tm[i])
            rl, rloc, hl, hloc, d = [], {}, [], {}, []
            for i in idx:
                tid, ri, head, m = trips[tr[i]]
                if ri not in rloc:
                    rloc[ri] = len(rl)
                    rl.append(list(routes[ri]))
                if head not in hloc:
                    hloc[head] = len(hl)
                    hl.append(head)
                d.append([tm[i], rloc[ri], hloc[head], m, tid])
            yield stop_ids[si], {"r": rl, "h": hl, "d": d}

    return trip_docs(), stop_docs()


def write(out_dir, base, stops, trip_docs, stop_docs, previous=None, part_max=PART_MAX):
    """The documents into files of at most part_max bytes (Cloudflare's
    upload tool takes 300 MiB at most); each pointer is [file, offset, length]."""
    os.makedirs(out_dir, exist_ok=True)
    digest = hashlib.sha256()
    parts = []  # temporary paths
    out = None
    pos = 0
    total = 0

    def put(doc):
        nonlocal out, pos, total
        body = gzip.compress(json.dumps(doc, ensure_ascii=False, separators=(",", ":")).encode(), mtime=0)
        if out is None or (pos and pos + len(body) > part_max):
            if out:
                out.close()
            parts.append(os.path.join(out_dir, f"times.partial{len(parts)}"))
            out = open(parts[-1], "wb")
            pos = 0
        out.write(body)
        digest.update(body)
        at = [len(parts) - 1, pos, len(body)]
        pos += len(body)
        total += len(body)
        return at

    per_tile = defaultdict(dict)
    deps = 0
    for sid, doc in stop_docs:
        _, lon, lat = stops[sid]
        if BL.in_england(lon, lat):
            per_tile[BL.tile_of(lon, lat)][sid] = put(doc)
            deps += len(doc["d"])
    per_shard = defaultdict(dict)
    n_trips = 0
    for tid, doc in trip_docs:
        per_shard[shard_of(tid)][tid] = put(doc)
        n_trips += 1
    tiles = {f"{x}/{y}": put(v) for (x, y), v in sorted(per_tile.items())}
    shards = [put(per_shard.get(i, {})) for i in range(SHARDS)]
    out.close()
    h = digest.hexdigest()[:10]
    files = [f"times-{h}-{i}.bin" for i in range(len(parts))]
    for tmp, name in zip(parts, files):
        os.replace(tmp, os.path.join(out_dir, name))
    previous = [f for f in (previous or []) if f not in files]
    n_stops = sum(len(v) for v in per_tile.values())
    meta = {
        "generated": datetime.date.today().isoformat(),
        "base": base.isoformat(),
        "days": DAYS,
        "files": files,
        "previous": previous,
        "stops": n_stops,
        "trips": n_trips,
        "departures": deps,
        "tiles": tiles,
        "shards": shards,
    }
    with open(os.path.join(out_dir, "index.json"), "w", encoding="utf-8") as f:
        json.dump(meta, f, separators=(",", ":"))
    biggest = max((v[2] for v in tiles.values()), default=0)
    return f"bus times: {n_stops} stops, {n_trips} trips, {deps} departures over {DAYS} days from {base}, {total / 1e6:.1f} MB in {len(files)} files (times-{h}-*.bin; biggest tile index {biggest / 1e3:.0f} kB)"


def london_today():
    """England's date now (UTC + 1 h from the last Sunday of March to the last Sunday of October)."""
    now = datetime.datetime.now(datetime.timezone.utc)

    def last_sunday(month):
        d = datetime.date(now.year, month, 31)
        return d - datetime.timedelta(days=(d.weekday() + 1) % 7)

    start = datetime.datetime.combine(last_sunday(3), datetime.time(1), datetime.timezone.utc)
    end = datetime.datetime.combine(last_sunday(10), datetime.time(1), datetime.timezone.utc)
    return (now + datetime.timedelta(hours=1 if start <= now < end else 0)).date()


def self_test():
    def table(head, data):
        import csv

        b = io.StringIO()
        w = csv.writer(b, lineterminator="\n")
        w.writerow(head)
        w.writerows(data)
        return b.getvalue()

    base = datetime.date(2026, 12, 14)  # a Monday; Christmas Day (a Friday) in its 16 days
    mem = io.BytesIO()
    with zipfile.ZipFile(mem, "w") as z:
        z.writestr("agency.txt", table(["agency_id", "agency_name"], [["A", "Arriva London"]]))
        z.writestr("routes.txt", table(["route_id", "agency_id", "route_short_name", "route_type"],
                                       [["R38", "A", "38", "3"], ["RB", "A", "Bakerloo", "1"]]))
        # WK: weekdays; SU: Sundays, plus Christmas Day (a Friday) as an extra;
        # OLD: ended before base; WK loses Christmas Day.
        z.writestr("calendar.txt", table(["service_id", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday", "start_date", "end_date"],
                                         [["WK", 1, 1, 1, 1, 1, 0, 0, "20260101", "20271231"],
                                          ["SU", 0, 0, 0, 0, 0, 0, 1, "20260101", "20271231"],
                                          ["OLD", 1, 1, 1, 1, 1, 1, 1, "20250101", "20251231"]]))
        z.writestr("calendar_dates.txt", table(["service_id", "date", "exception_type"],
                                               [["WK", "20261225", 2], ["SU", "20261225", 1]]))
        z.writestr("trips.txt", table(["route_id", "service_id", "trip_id", "trip_headsign"],
                                      [["R38", "WK", "T1", "Victoria"], ["R38", "SU", "T2", ""],
                                       ["R38", "OLD", "T3", "Old"], ["RB", "WK", "T4", "Elephant"]]))
        z.writestr("stops.txt", table(["stop_id", "stop_name", "stop_lat", "stop_lon"],
                                      [["a", "Angel", 51.53, -0.1], ["b", "Bloomsbury", 51.52, -0.12], ["v", "Victoria", 51.495, -0.144]]))
        z.writestr("stop_times.txt", table(["trip_id", "stop_id", "stop_sequence", "arrival_time", "departure_time"],
                                           [["T1", "b", 2, "08:10:00", "08:10:30"], ["T1", "a", 1, "08:00:00", "08:00:00"], ["T1", "v", 3, "08:25:00", "08:25:00"],
                                            ["T2", "a", 1, "24:30:00", "24:30:00"], ["T2", "b", 2, "24:40:00", ""],
                                            ["T3", "a", 1, "09:00:00", "09:00:00"], ["T3", "b", 2, "09:10:00", "09:10:00"],
                                            ["T4", "a", 1, "07:00:00", "07:00:00"], ["T4", "b", 2, "07:10:00", "07:10:00"]]))
    z = zipfile.ZipFile(mem)
    days = service_days(z, base)
    weekdays = sum(1 << i for i in range(DAYS) if (base + datetime.timedelta(days=i)).weekday() < 5)
    xmas = 1 << (datetime.date(2026, 12, 25) - base).days
    sundays = sum(1 << i for i in range(DAYS) if (base + datetime.timedelta(days=i)).weekday() == 6)
    assert days["WK"] == weekdays & ~xmas, bin(days["WK"])
    assert days["SU"] == sundays | xmas and not days["OLD"], (bin(days["SU"]), days["OLD"])
    stops, stop_ids, routes, trips, rows = build(z, base)
    assert routes == [("38", "Arriva London")] and [t[0] for t in trips] == ["T1", "T2"], (routes, trips)
    trip_gen, stop_gen = documents(stops, stop_ids, routes, trips, rows)
    trip_docs, stop_docs = dict(trip_gen), dict(stop_gen)
    a = stop_docs["a"]
    assert a["r"] == [["38", "Arriva London"]] and a["h"] == ["Victoria", "Bloomsbury"], a
    assert a["d"] == [[28800, 0, 0, weekdays & ~xmas, "T1"], [88200, 0, 1, sundays | xmas, "T2"]], a["d"]
    assert "v" not in stop_docs, "the last stop: no departures"
    assert [s[:2] for s in trip_docs["T1"]["s"]] == [["a", 28800], ["b", 29430], ["v", 30300]], trip_docs["T1"]
    assert trip_docs["T2"]["h"] == "Bloomsbury" and trip_docs["T2"]["s"][1][1] == 88800, trip_docs["T2"]
    with tempfile.TemporaryDirectory() as tmp:
        # Tiny parts: every document in a file of its own.
        print(write(tmp, base, stops, iter(trip_docs.items()), iter(stop_docs.items()), previous=["times-old-0.bin"], part_max=1))
        meta = json.load(open(os.path.join(tmp, "index.json")))
        bodies = [open(os.path.join(tmp, f), "rb").read() for f in meta["files"]]
        assert len(bodies) > 3 and meta["files"][0].endswith("-0.bin"), meta["files"][:2]
        part = lambda at: json.loads(gzip.decompress(bodies[at[0]][at[1]:at[1] + at[2]]))
        x, y = BL.tile_of(-0.1, 51.53)
        tile = part(meta["tiles"][f"{x}/{y}"])
        assert part(tile["a"]) == a, tile
        shard = part(meta["shards"][shard_of("T1")])
        assert part(shard["T1"]) == trip_docs["T1"]
        assert meta["base"] == "2026-12-14" and meta["days"] == DAYS and meta["trips"] == 2 and meta["previous"] == ["times-old-0.bin"], meta
    with tempfile.TemporaryDirectory() as tmp:
        write(tmp, base, stops, iter(trip_docs.items()), iter(stop_docs.items()))
        assert len(json.load(open(os.path.join(tmp, "index.json")))["files"]) == 1, "small: one file"
    assert [shard_of(s) for s in ("T1", "VJ_1234", "")] == [shard_of("T1"), shard_of("VJ_1234"), 0x811C9DC5 % SHARDS]
    print("bus times: self-test ok")


def main():
    args = sys.argv[1:]
    if args == ["--self-test"]:
        return self_test()
    if not args or "--gtfs" not in args:
        sys.exit(__doc__)
    out_dir = args[0]
    opts = dict(zip(args[1::2], args[2::2]))
    base = datetime.date.fromisoformat(opts["--today"]) if "--today" in opts else london_today()
    z = zipfile.ZipFile(opts["--gtfs"])
    stops, stop_ids, routes, trips, rows = build(z, base)
    print(f"bus times: {len(trips)} trips run in the {DAYS} days from {base}; {len(rows[0])} stop times", file=sys.stderr)
    if not trips:
        sys.exit("bus times: no trips in the timetable for these days")
    trip_docs, stop_docs = documents(stops, stop_ids, routes, trips, rows)
    previous = [f for f in opts.get("--previous", "").split(",") if f]
    print(write(out_dir, base, stops, trip_docs, stop_docs, previous))


if __name__ == "__main__":
    main()
