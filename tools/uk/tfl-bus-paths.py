#!/usr/bin/env python3
"""London's bus routes as TfL draws them, for the weekly bus lines
(tools/uk/bus-lines.py --paths): the path each route really takes, busways
and bus stations included, where the national timetable gives only stops.

    [UK_TFL_APP_KEY=…] python3 -I tools/uk/tfl-bus-paths.py OUT.json

From TfL's Unified API (Powered by TfL Open Data, as London's other data):
/Line/Mode/bus for the routes, then /Line/<id>/Route/Sequence/<direction>
for each way. The key, when set, goes only in the `app_key` request header.
Writes {"generated": "YYYY-MM-DD", "lines": {route number: [[[lon, lat], …], …]}}.
A route that doesn't answer is left out (its line is fitted to the roads).
"""
import datetime
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

API = os.environ.get("TFL_BASE", "https://api.tfl.gov.uk")
UA = "Metranos-TrainRadar bus-lines (+https://mytrainradar.com)"
PAUSE_S = 0.15


def get(path):
    headers = {"User-Agent": UA, "Accept": "application/json"}
    key = (os.environ.get("UK_TFL_APP_KEY") or "").strip()
    if key:
        headers["app_key"] = key
    for attempt in range(4):
        try:
            with urllib.request.urlopen(urllib.request.Request(API + path, headers=headers), timeout=60) as r:
                return json.load(r)
        except urllib.error.HTTPError as e:
            if e.code in (429, 500, 502, 503, 504) and attempt < 3:
                time.sleep(5 * (attempt + 1))
                continue
            raise RuntimeError(f"{path.split('?')[0]}: HTTP {e.code}") from None
        except (urllib.error.URLError, TimeoutError, OSError, ValueError):
            if attempt < 3:
                time.sleep(5 * (attempt + 1))
                continue
            raise RuntimeError(f"{path.split('?')[0]}: no answer") from None


def paths_of(doc):
    """A Route/Sequence answer → [[(lon, lat)]]: its lineStrings, each a
    JSON text of one or more lines of [lon, lat]."""
    out = []
    for text in doc.get("lineStrings") or []:
        try:
            val = json.loads(text)
        except (TypeError, ValueError):
            continue
        for line in val if val and isinstance(val[0], list) and val[0] and isinstance(val[0][0], list) else [val]:
            pts = []
            for p in line:
                if isinstance(p, list) and len(p) >= 2 and all(isinstance(v, (int, float)) for v in p[:2]) and -8 < p[0] < 3 and 49 < p[1] < 61:
                    q = (round(p[0], 5), round(p[1], 5))
                    if not pts or pts[-1] != q:
                        pts.append(q)
            if len(pts) >= 2:
                out.append(pts)
    return out


def self_test():
    doc = {"lineStrings": ["[[[0.00288,51.500274],[0.002957,51.500041],[0.002957,51.500041],[200,1]]]", "[[0.1,51.4],[0.2,51.5]]", "nonsense", "[]"]}
    assert paths_of(doc) == [[(0.00288, 51.50027), (0.00296, 51.50004)], [(0.1, 51.4), (0.2, 51.5)]], paths_of(doc)
    assert paths_of({}) == []
    print("tfl bus paths self-test: ok")


def main():
    if sys.argv[1:] == ["--self-test"]:
        return self_test()
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    lines, failed = {}, 0
    routes = get("/Line/Mode/bus")
    for r in routes:
        lid, name = str(r.get("id") or ""), str(r.get("name") or "").strip().upper()
        if not lid or not name:
            continue
        for direction in ("outbound", "inbound"):
            try:
                doc = get(f"/Line/{urllib.parse.quote(lid)}/Route/Sequence/{direction}?serviceTypes=Regular,Night")
            except RuntimeError:
                failed += 1
                continue
            got = paths_of(doc)
            if got:
                lines.setdefault(name, []).extend([list(map(list, p)) for p in got])
            time.sleep(PAUSE_S)
    if not lines:
        sys.exit("TfL's bus paths: none read")
    with open(sys.argv[1], "w", encoding="utf-8") as f:
        json.dump({"generated": datetime.date.today().isoformat(), "lines": lines}, f, separators=(",", ":"))
    print(f"TfL's bus paths: {len(lines)} routes, {sum(len(v) for v in lines.values())} paths, {failed} calls unanswered")


if __name__ == "__main__":
    main()
