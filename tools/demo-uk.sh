#!/usr/bin/env bash
# Synthetic UK data for the browser tests (plans 3 and 4): a London Euston –
# Watford Junction – Milton Keynes Central line every 10 minutes all day, in
# Network Rail's SCHEDULE shape, built into demo/data/uk/ with refdata-build;
# and the UK ingest's files in demo/rt/uk/ (trip updates with delays and a
# cancellation, status.json, National Rail notices), written with the
# Worker's own encoder. Needs cargo and node. No downloads.
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
cat > "$tmp/naptan.csv" <<'CSV'
ATCOCode,CommonName,StopType,Longitude,Latitude,Status
9100EUSTON,London Euston Rail Station,RLY,-0.1337,51.5282,active
9100WATFDJ,Watford Junction Rail Station,RLY,-0.3967,51.6636,active
9100MKNSCEN,Milton Keynes Central Rail Station,RLY,-0.7741,52.0344,active
CSV
python3 -I - "$tmp" <<'PY'
import gzip, json, sys
tmp = sys.argv[1]
hm = lambda m: f"{m // 60 % 24:02d}{m % 60:02d}"
with gzip.open(f"{tmp}/schedule.json.gz", "wt") as f:
    for i in range(144):
        m = i * 10
        f.write(json.dumps({"JsonScheduleV1": {
            "CIF_stp_indicator": "P", "CIF_train_uid": f"A{i:05d}", "atoc_code": "LM",
            "schedule_days_runs": "1111111", "schedule_start_date": "2026-01-01",
            "schedule_end_date": "2030-12-31", "train_status": "P", "transaction_type": "Create",
            "schedule_segment": {"signalling_id": f"2K{i % 100:02d}", "schedule_location": [
                {"location_type": "LO", "tiploc_code": "EUSTON", "public_departure": hm(m)},
                {"location_type": "LI", "tiploc_code": "WATFDJ", "public_arrival": hm(m + 18), "public_departure": hm(m + 19)},
                {"location_type": "LT", "tiploc_code": "MKNSCEN", "public_arrival": hm(m + 45)}]}}}) + "\n")
PY
# Northern Ireland (plan 4): Belfast Lanyon Place – Lisburn every 10 minutes
# (always one running: the run takes 18),
# in Translink's TransXChange shape (two platforms at Lanyon Place).
python3 -I - "$tmp" <<'PY'
import sys
tmp = sys.argv[1]
vjs = "".join(
    f"<VehicleJourney><PrivateCode>rai-90-2-_-r13-1-{i + 1}-TA</PrivateCode><ServiceRef>NI1</ServiceRef>"
    f"<LineRef>NI1</LineRef><JourneyPatternRef>JP1</JourneyPatternRef>"
    f"<DepartureTime>{i * 10 // 60:02d}:{i * 10 % 60:02d}:00</DepartureTime></VehicleJourney>"
    for i in range(144))
stop = lambda atco, name, lon, lat: (f"<StopPoint><AtcoCode>{atco}</AtcoCode><Descriptor><CommonName>{name}</CommonName></Descriptor>"
    f"<Place><Location><Longitude>{lon}</Longitude><Latitude>{lat}</Latitude></Location></Place></StopPoint>")
xml = f"""<?xml version="1.0" encoding="windows-1252"?>
<TransXChange xmlns="http://www.transxchange.org.uk/" SchemaVersion="2.4">
<StopPoints>{stop("9000LP1", "Lanyon Place Train Station", -5.9171, 54.5947)}{stop("9000LP2", "Lanyon Place Train Station", -5.9169, 54.5949)}
{stop("9000LB1", "Lisburn Train Station", -6.0436, 54.5141)}</StopPoints>
<JourneyPatternSections><JourneyPatternSection id="JPS1"><JourneyPatternTimingLink id="L1">
<From><StopPointRef>9000LP1</StopPointRef></From><To><StopPointRef>9000LB1</StopPointRef></To><RunTime>PT18M</RunTime>
</JourneyPatternTimingLink></JourneyPatternSection></JourneyPatternSections>
<Services><Service><ServiceCode>NI1</ServiceCode><Lines><Line id="NI1"><LineName>Portadown Line</LineName></Line></Lines>
<OperatingPeriod><StartDate>2026-01-01</StartDate><EndDate>2030-12-31</EndDate></OperatingPeriod>
<OperatingProfile><RegularDayType><DaysOfWeek><MondayToSunday /></DaysOfWeek></RegularDayType></OperatingProfile>
<StandardService><JourneyPattern id="JP1"><JourneyPatternSectionRefs>JPS1</JourneyPatternSectionRefs></JourneyPattern></StandardService>
</Service></Services><VehicleJourneys>{vjs}</VehicleJourneys></TransXChange>"""
open(f"{tmp}/ni-txc.xml", "w", encoding="cp1252").write(xml)
PY
# London (TfL): a Victoria line, Brixton – King's Cross St. Pancras every
# 5 minutes all day, in tools/uk/tfl-gtfs.py's shape (trip ids tfl:…), for
# the "London Underground" layer switch.
python3 -I - "$tmp" <<'PY'
import csv, io, sys, zipfile
tmp = sys.argv[1]
def table(head, rows):
    b = io.StringIO()
    w = csv.writer(b, lineterminator="\n")
    w.writerow(head)
    w.writerows(rows)
    return b.getvalue()
stops = [("940GZZLUBXN", "Brixton Underground Station", 51.4627, -0.1145, 0),
         ("940GZZLUVIC", "Victoria Underground Station", 51.4965, -0.1447, 8),
         ("940GZZLUOXC", "Oxford Circus Underground Station", 51.5152, -0.1415, 12),
         ("940GZZLUKSX", "King's Cross St. Pancras Underground Station", 51.5304, -0.1238, 16)]
hms = lambda m: f"{m // 60:02d}:{m % 60:02d}:00"
trips, times = [], []
for i in range(288):
    trip = f"tfl:victoria:940GZZLUBXN:0:0:{i}"
    trips.append(["tfl:victoria", "all", trip, "King's Cross St. Pancras"])
    for k, (sid, _, _, _, m) in enumerate(stops, start=1):
        times.append([trip, hms(i * 5 + m), hms(i * 5 + m), sid, k])
with zipfile.ZipFile(f"{tmp}/tfl.zip", "w") as z:
    z.writestr("agency.txt", table(["agency_id", "agency_name", "agency_url", "agency_timezone"],
                                   [["tfl", "Transport for London", "https://tfl.gov.uk/", "Europe/London"]]))
    z.writestr("routes.txt", table(["route_id", "agency_id", "route_short_name", "route_long_name", "route_type", "route_color", "route_text_color"],
                                   [["tfl:victoria", "tfl", "Victoria", "Victoria line", 1, "0098D4", "FFFFFF"]]))
    z.writestr("stops.txt", table(["stop_id", "stop_name", "stop_lat", "stop_lon"], [s[:4] for s in stops]))
    z.writestr("trips.txt", table(["route_id", "service_id", "trip_id", "trip_headsign"], trips))
    z.writestr("stop_times.txt", table(["trip_id", "arrival_time", "departure_time", "stop_id", "stop_sequence"], times))
    z.writestr("calendar.txt", table(["service_id", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
                                      "start_date", "end_date"], [["all", 1, 1, 1, 1, 1, 1, 1, "20260101", "20301231"]]))
PY
cargo run -q --release -p trainradar-refdata-build -- build --out demo/data/uk \
  --uk-schedule "$tmp/schedule.json.gz" --naptan "$tmp/naptan.csv" --ni-txc "$tmp/ni-txc.xml" \
  --uk-tfl-gtfs "$tmp/tfl.zip" > /dev/null
mkdir -p demo/rt/uk
node --input-type=module - <<'JS'
import { encodeTripUpdates } from "./backend-uk/src/gtfsrt.js";
import { incidentsDoc, parseIncidents } from "./backend-uk/src/kb.js";
import { readFileSync, writeFileSync } from "node:fs";
const now = Date.now();
const day = new Intl.DateTimeFormat("en-CA", { timeZone: "Europe/London" }).format(now).replaceAll("-", "");
const id = (i) => `A${String(i).padStart(5, "0")}:2026-01-01:P`;
// Even trains late (7 min every fourth, else 1 min); every train ending in 3 cancelled.
const ups = [];
for (let i = 0; i < 144; i++) {
  if (i % 10 === 3) ups.push({ id: `c${i}`, tripId: id(i), startDate: day, canceled: true, timestamp: Math.round(now / 1000) });
  else if (i % 2 === 0) ups.push({ id: `t${i}`, tripId: id(i), startDate: day, delay: i % 4 === 0 ? 420 : 60, timestamp: Math.round(now / 1000) });
}
writeFileSync("demo/rt/uk/trip_updates.pb", encodeTripUpdates(ups, Math.round(now / 1000)));
// TfL's arrivals matched to the timetable: every Victoria line train 6 minutes late.
const tfl = Array.from({ length: 288 }, (_, i) => ({ id: `v${i}`, tripId: `tfl:victoria:940GZZLUBXN:0:0:${i}`, startDate: day, delay: 360, timestamp: Math.round(now / 1000) }));
writeFileSync("demo/rt/uk/tfl_updates.pb", encodeTripUpdates(tfl, Math.round(now / 1000)));
const at = new Date(now).toISOString();
writeFileSync("demo/rt/uk/status.json", JSON.stringify({ updatedAt: at, ok: true, feeds: { "trip_updates.pb": { ok: true, fetchedAt: at, renfeLastModified: new Date(now).toUTCString() }, "tfl_updates.pb": { ok: true, fetchedAt: at, kept: tfl.length } } }));
const xml = readFileSync("backend-uk/test/kb.test.mjs", "utf8").match(/const XML = `([\s\S]*?)`;/)[1];
writeFileSync("demo/rt/uk/incidents.json", JSON.stringify(incidentsDoc(parseIncidents(xml), now)));
JS
echo "UK demo: demo/data/uk, demo/rt/uk"
