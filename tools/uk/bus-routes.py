#!/usr/bin/env python3
"""UK buses (docs/plan-buses.md, B1): the route number ("38") and operator of
each of BODS's route ids, for the buses Worker's tiles.

    UK_BODS_API_KEY=… python3 -I tools/uk/bus-routes.py OUT.json [REGION]

Reads routes.txt and agency.txt from BODS's GTFS timetable for England
(REGION, default "all"). The zip is large, so when the server takes byte
ranges only its directory and those two files are read; otherwise the whole
file is downloaded once. Without the key first; with it (in the URL, the only
way BODS takes it: an exception in AGENTS.md) if refused. Errors name the
path and the HTTP status only, never the URL.

Writes {"generated": "YYYY-MM-DD", "routes": {route_id: [number, operator]}}.
"""

import csv
import datetime
import io
import json
import os
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request
import zipfile

HOST = os.environ.get("BODS_BASE", "https://data.bus-data.dft.gov.uk")
UA = "Metranos-TrainRadar bus-routes (+https://mytrainradar.com)"
TIMEOUT = 300


class Refused(Exception):
    pass


def request(url, path, headers=None, method="GET"):
    req = urllib.request.Request(url, headers={"User-Agent": UA, **(headers or {})}, method=method)
    try:
        return urllib.request.urlopen(req, timeout=TIMEOUT)
    except urllib.error.HTTPError as e:
        raise Refused(f"{path}: HTTP {e.code}") from None
    except (urllib.error.URLError, TimeoutError, OSError):
        raise Refused(f"{path}: network error") from None


class RangeFile(io.RawIOBase):
    """A remote file read with HTTP ranges, for zipfile."""

    def __init__(self, url, path, size):
        self.url, self.path, self.size, self.pos, self.fetched = url, path, size, 0, 0

    def readable(self):
        return True

    def seekable(self):
        return True

    def tell(self):
        return self.pos

    def seek(self, off, whence=0):
        self.pos = off if whence == 0 else self.pos + off if whence == 1 else self.size + off
        return self.pos

    def readinto(self, b):
        n = min(len(b), self.size - self.pos)
        if n <= 0:
            return 0
        with request(self.url, self.path, {"Range": f"bytes={self.pos}-{self.pos + n - 1}"}) as r:
            if r.status != 206:
                raise Refused(f"{self.path}: ranges not honoured")
            data = r.read()
        b[: len(data)] = data
        self.pos += len(data)
        self.fetched += len(data)
        return len(data)


def open_zip(url, path, tmp):
    """The timetable as a ZipFile: by ranges if possible, else downloaded."""
    with request(url, path, {"Range": "bytes=0-0"}) as r:
        final = r.geturl()
        total = r.headers.get("Content-Range", "").rpartition("/")[2]
        ranged = r.status == 206 and total.isdigit()
    if ranged:
        f = RangeFile(final, path, int(total))
        return zipfile.ZipFile(io.BufferedReader(f, buffer_size=1 << 20)), f
    with request(url, path) as r, open(tmp, "wb") as out:
        while chunk := r.read(1 << 20):
            out.write(chunk)
    return zipfile.ZipFile(tmp), None


def rows(z, name):
    with z.open(name) as f:
        yield from csv.DictReader(io.TextIOWrapper(f, encoding="utf-8-sig", newline=""))


def main():
    out = sys.argv[1]
    region = sys.argv[2] if len(sys.argv) > 2 else "all"
    key = os.environ.get("UK_BODS_API_KEY", "").strip()
    path = f"/timetable/download/gtfs-file/{region}/"
    with tempfile.TemporaryDirectory() as tmp:
        z = f = None
        errors = []
        for with_key in (False, True):
            if with_key and not key:
                break
            url = HOST + path + (f"?api_key={urllib.parse.quote(key, safe='')}" if with_key else "")
            try:
                z, f = open_zip(url, path, os.path.join(tmp, "gtfs.zip"))
                break
            except (Refused, zipfile.BadZipFile) as e:
                errors.append(f"{'with' if with_key else 'without'} the key: {e if isinstance(e, Refused) else 'not a zip'}")
        if z is None:
            sys.exit("bus routes: " + "; ".join(errors))
        agencies = {a["agency_id"]: a.get("agency_name", "").strip() for a in rows(z, "agency.txt")}
        routes = {}
        for r in rows(z, "routes.txt"):
            rid = r.get("route_id", "").strip()
            number = (r.get("route_short_name") or "").strip() or (r.get("route_long_name") or "").strip()[:12]
            if rid and number:
                routes[rid] = [number, agencies.get(r.get("agency_id", ""), "")]
        how = f"{f.fetched / 1e6:.1f} MB read by ranges of {f.size / 1e6:.0f} MB" if f else "downloaded whole"
    if not routes:
        sys.exit("bus routes: routes.txt had no routes")
    with open(out, "w", encoding="utf-8") as o:
        json.dump({"generated": datetime.date.today().isoformat(), "routes": routes}, o, ensure_ascii=False, separators=(",", ":"))
    print(f"bus routes: {len(routes)} routes, {len(set(agencies.values()))} operators ({region}; {how}); {os.path.getsize(out) / 1e6:.1f} MB")


if __name__ == "__main__":
    main()
