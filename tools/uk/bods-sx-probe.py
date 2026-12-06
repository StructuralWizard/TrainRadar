#!/usr/bin/env python3
"""A look at the Bus Open Data Service's disruptions feed (SIRI-SX) before
anything is built on it: how big it is, how many situations, who publishes
them, and what they say about lines and stops.

    UK_BODS_API_KEY=… python3 -I tools/uk/bods-sx-probe.py [--out report.md]
    python3 -I tools/uk/bods-sx-probe.py --self-test

The key goes in the URL's api_key (as BODS asks; AGENTS.md allows it there)
and is never printed: errors show the status only. The report holds open
data only (OGL v3.0): counts and a few situations' texts.
"""

import collections
import datetime
import io
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

HOST = "https://data.bus-data.dft.gov.uk"
PATH = "/api/v1/siri-sx/"
SAMPLES = 6


def local(tag):
    return tag.rsplit("}", 1)[-1]


def child(el, name):
    for c in el:
        if local(c.tag) == name:
            return c
    return None


def text(el, *path):
    for name in path:
        el = child(el, name) if el is not None else None
    return (el.text or "").strip() if el is not None else ""


def every(el, name):
    return [x for x in el.iter() if local(x.tag) == name]


def when(s):
    try:
        return datetime.datetime.fromisoformat(s.replace("Z", "+00:00"))
    except ValueError:
        return None


def situation(el, now):
    """One PtSituationElement → what the report counts."""
    periods = [(when(text(p, "StartTime")), when(text(p, "EndTime"))) for p in every(el, "ValidityPeriod")]
    lines = every(el, "AffectedLine")
    stops = every(el, "AffectedStopPoint")
    reason = next((f"{local(c.tag)}={c.text.strip()}" for c in el if local(c.tag).endswith("Reason") and c.text), "")
    return {
        "participant": text(el, "ParticipantRef"),
        "progress": text(el, "Progress"),
        "planned": text(el, "Planned"),
        "reason": reason,
        "summary": text(el, "Summary"),
        "description": text(el, "Description"),
        "links": len(every(el, "InfoLink")),
        "open": any((a is None or a <= now) and (b is None or b >= now) for a, b in periods) if periods else None,
        "no_end": any(b is None for _, b in periods),
        "start": min((a for a, _ in periods if a), default=None),
        "lines": [(text(l, "LineRef"), text(l, "PublishedLineName"), text(l, "AffectedOperator", "OperatorRef")) for l in lines],
        "operators": sorted({x.text.strip() for x in every(el, "OperatorRef") if x.text}),
        "stops": len(stops),
        "stops_with_place": sum(1 for s in stops if text(s, "Location", "Longitude") and text(s, "Location", "Latitude")),
        "conditions": [x.text.strip() for x in every(el, "Condition") if x.text],
        "severities": [x.text.strip() for x in every(el, "Severity") if x.text],
        "networks": len(every(el, "AffectedNetwork")),
    }


def parse(stream, now):
    """→ (response timestamp, [situation…]); the tree is dropped as it goes."""
    stamp = ""
    out = []
    for _, el in ET.iterparse(stream, events=("end",)):
        name = local(el.tag)
        if name == "ResponseTimestamp" and not stamp:
            stamp = (el.text or "").strip()
        elif name == "PtSituationElement":
            out.append(situation(el, now))
            el.clear()
    return stamp, out


def report(stamp, sits, size, secs, parse_secs, now):
    n = len(sits)
    c = collections.Counter
    pct = lambda k: f"{k} ({100 * k // n if n else 0} %)"
    top = lambda counter, k=12: ", ".join(f"{a or '(none)'}: {b}" for a, b in counter.most_common(k)) or "none"
    with_lines = [s for s in sits if s["lines"]]
    line_names = c(name or ref for s in sits for ref, name, _ in s["lines"])
    out = [
        "# BODS disruptions feed (SIRI-SX): a first look",
        "",
        f"- Asked at {now.isoformat(timespec='seconds')}; the feed's own time: {stamp or 'none'}",
        f"- **Size**: {size / 1e6:.2f} MB, downloaded in {secs:.1f} s, parsed in {parse_secs:.2f} s (Python, on the runner)",
        f"- **Situations**: {n}",
        f"- Open now: {pct(sum(1 for s in sits if s['open']))}; with no validity period: {sum(1 for s in sits if s['open'] is None)}; with no end: {pct(sum(1 for s in sits if s['no_end']))}",
        f"- Started more than 30 days ago: {pct(sum(1 for s in sits if s['start'] and (now - s['start']).days > 30))}",
        f"- Progress: {top(c(s['progress'] for s in sits))}",
        f"- Planned: {top(c(s['planned'] for s in sits))}",
        f"- Publishers (ParticipantRef): {top(c(s['participant'] for s in sits))}",
        f"- Reasons: {top(c(s['reason'] for s in sits))}",
        "",
        "## What they are about",
        "",
        f"- With lines named: {pct(len(with_lines))}; lines per situation (of those): {sum(len(s['lines']) for s in with_lines) / max(1, len(with_lines)):.1f}; distinct lines: {len(line_names)}",
        f"- Lines with a published name: {pct(sum(1 for s in with_lines if all(name for _, name, _ in s['lines'])))} of those with lines",
        f"- With operators named: {pct(sum(1 for s in sits if s['operators']))}; operators: {top(c(o for s in sits for o in s['operators']), 15)}",
        f"- With stops named: {pct(sum(1 for s in sits if s['stops']))}; stops in all: {sum(s['stops'] for s in sits)}, of which with coordinates: {sum(s['stops_with_place'] for s in sits)}",
        f"- With neither lines nor stops: {pct(sum(1 for s in sits if not s['lines'] and not s['stops']))}",
        f"- Conditions: {top(c(x for s in sits for x in s['conditions']))}",
        f"- Severities: {top(c(x for s in sits for x in s['severities']))}",
        f"- Summary: {sum(len(s['summary']) for s in sits) // max(1, n)} characters on average; description: {sum(len(s['description']) for s in sits) // max(1, n)}; with a link: {pct(sum(1 for s in sits if s['links']))}",
        "",
        "## A few situations",
        "",
    ]
    step = max(1, n // SAMPLES)
    for s in sits[::step][:SAMPLES]:
        names = ", ".join((name or ref) for ref, name, _ in s["lines"][:8]) or "no lines"
        out.append(f"- **{s['summary'][:140] or '(no summary)'}** ({s['participant']}; {s['progress']}; {s['reason'] or 'no reason'}; lines: {names}; stops: {s['stops']})  ")
        out.append(f"  {s['description'][:300]}")
    return "\n".join(out) + "\n"


def fetch(key):
    """→ (bytes, seconds). Errors say the status only: the URL holds the key."""
    url = HOST + PATH + "?api_key=" + urllib.parse.quote(key, safe="")
    t0 = time.time()
    try:
        with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "TrainRadar probe"}), timeout=120) as r:
            body = r.read()
    except urllib.error.HTTPError as e:
        sys.exit(f"bods-sx-probe: HTTP {e.code} from {HOST}{PATH}")
    except OSError as e:
        sys.exit(f"bods-sx-probe: {type(e).__name__} reaching {HOST}{PATH}")
    return body, time.time() - t0


SAMPLE = b"""<?xml version="1.0"?>
<Siri xmlns="http://www.siri.org.uk/siri" version="2.0"><ServiceDelivery>
<ResponseTimestamp>2026-12-06T10:00:00+00:00</ResponseTimestamp>
<SituationExchangeDelivery><Situations>
<PtSituationElement><ParticipantRef>TfL</ParticipantRef><Progress>open</Progress>
<ValidityPeriod><StartTime>2026-12-01T00:00:00Z</StartTime><EndTime>2026-12-20T00:00:00Z</EndTime></ValidityPeriod>
<MiscellaneousReason>roadworks</MiscellaneousReason><Planned>true</Planned>
<Summary>Route 132 diverted</Summary><Description>Via Blackfen Road.</Description>
<InfoLinks><InfoLink><Uri>https://example.org/a</Uri></InfoLink></InfoLinks>
<Consequences><Consequence><Condition>diverted</Condition><Severity>normal</Severity><Affects>
<Networks><AffectedNetwork><AffectedLine><AffectedOperator><OperatorRef>GAHL</OperatorRef></AffectedOperator><LineRef>l132</LineRef><PublishedLineName>132</PublishedLineName></AffectedLine></AffectedNetwork></Networks>
<StopPoints><AffectedStopPoint><StopPointRef>490003564B</StopPointRef><Location><Longitude>0.1</Longitude><Latitude>51.4</Latitude></Location></AffectedStopPoint>
<AffectedStopPoint><StopPointRef>490003564N</StopPointRef></AffectedStopPoint></StopPoints>
</Affects></Consequence></Consequences></PtSituationElement>
<PtSituationElement><ParticipantRef>Op</ParticipantRef><Progress>closed</Progress>
<ValidityPeriod><StartTime>2026-10-01T00:00:00Z</StartTime></ValidityPeriod>
<Summary>Old notice</Summary></PtSituationElement>
</Situations></SituationExchangeDelivery></ServiceDelivery></Siri>"""


def self_test():
    now = datetime.datetime(2026, 12, 6, 10, tzinfo=datetime.timezone.utc)
    stamp, sits = parse(io.BytesIO(SAMPLE), now)
    assert stamp.startswith("2026-12-06T10:00"), stamp
    assert len(sits) == 2, sits
    a, b = sits
    assert a["participant"] == "TfL" and a["progress"] == "open" and a["open"] is True and not a["no_end"]
    assert a["lines"] == [("l132", "132", "GAHL")] and a["operators"] == ["GAHL"], a
    assert a["stops"] == 2 and a["stops_with_place"] == 1 and a["links"] == 1
    assert a["reason"] == "MiscellaneousReason=roadworks" and a["conditions"] == ["diverted"] and a["severities"] == ["normal"]
    assert b["open"] is True and b["no_end"] and not b["lines"] and b["stops"] == 0
    text_ = report(stamp, sits, len(SAMPLE), 0.1, 0.01, now)
    assert "**Situations**: 2" in text_ and "Route 132 diverted" in text_ and "distinct lines: 1" in text_, text_
    assert "api_key" not in text_
    print("bods sx probe: self-test ok")


def main():
    if "--self-test" in sys.argv:
        return self_test()
    key = os.environ.get("UK_BODS_API_KEY", "").strip()
    if not key:
        sys.exit("bods-sx-probe: UK_BODS_API_KEY is not set")
    out = sys.argv[sys.argv.index("--out") + 1] if "--out" in sys.argv else None
    now = datetime.datetime.now(datetime.timezone.utc)
    body, secs = fetch(key)
    t0 = time.time()
    try:
        stamp, sits = parse(io.BytesIO(body), now)
    except ET.ParseError as e:
        sys.exit(f"bods-sx-probe: not XML ({len(body)} bytes; {e})")
    text_ = report(stamp, sits, len(body), secs, time.time() - t0, now)
    if out:
        with open(out, "w", encoding="utf-8") as f:
            f.write(text_)
    print(text_)


if __name__ == "__main__":
    main()
