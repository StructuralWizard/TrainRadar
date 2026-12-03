# Plan: UK buses (England first)

Status: **approved by the maintainer on 2026-12-01**, with section 9's proposals as the answers
(the switch in the chips row, coaches from B2, London decided after the probe, nothing
bus-specific in Pro in B1–B3). B0 done (2026-12-01): England's live file has about 28,000 buses
(76 % seen in the last 5 minutes, median age 29 s; 78 % with a trip id, all with a bearing), 3.8 MB,
read in 5 s; BODS refuses it without a box from some networks, so it is always asked for England's
box. London: 8,400 buses, and 95 % of those with a trip id are in London's timetable. B1 in
progress: the buses Worker (`backend-bus/`, off until `BUS_ENABLED`) and the app's Buses mode (the
switch shows only once the build has the Worker's address, i.e. with `BUS_ENABLED`). Travellers' reports for buses
have their own rules in [plan-crowd-reports.md](plan-crowd-reports.md) (section "Buses"); this
plan is the map, the data and the costs they need first.

## 1. What users get

- **Live buses on the map** in England, from about 25,000–30,000 vehicles at peak: each bus with
  its route number, direction and operator. Shown from zoom 12 (a town or part of a city), never
  for the whole country at once.
- **Bus stops** with their next departures: timetable, and where a bus is matched to its trip,
  how late it is ("+4").
- **A bus's card**: route, destination, operator, next stops, delay when known; "Follow" like a
  train.
- **Search** by route number ("38", "X5") or stop name; favourite stops (the same 2 free per
  country, unlimited with Pro).
- A **Trains / Buses** switch (section 5); trains stay the default.
- Later (section 9): travellers' reports for buses, then other countries' buses.

## 2. Data

**Bus Open Data Service (BODS)**, Department for Transport, Open Government Licence v3.0:

| | What | How | How often |
|---|---|---|---|
| Live positions | every operator's vehicles in England | GTFS-Realtime (vehicle positions), the whole country in one file, or SIRI-VM | refreshed by BODS every 10–30 s; we read it every **20 s** by day |
| Timetables | every registered local service | GTFS per region (London, South East, North West…) or TransXChange | weekly, in the Refdata build |
| Stops | NaPTAN (already used for rail stations) | the timetables' stops.txt | weekly |

- **Key:** a free BODS API key. BODS takes it **in the URL** (`api_key=`): an exception in
  AGENTS.md (approved 2026-12-01, like Trafiklab's), the key in a Worker secret
  (`UK_BODS_API_KEY`), never in logs or errors (the error text names the path, never the URL).
- **Entry in `docs/data-sources-uk.md`** (done) with the licence text and attribution
  ("Contains Bus Open Data Service data, Department for Transport, OGL v3.0").
- **To check before building** (BODS's current documentation): the bulk GTFS-RT download's exact
  address and size, its rate expectations, whether London's buses (TfL's iBus) are in BODS or need
  TfL's own feed, and how trip ids match the GTFS timetables.
- **Scope:** England (BODS). Scotland and Wales publish through Traveline and their own portals:
  a later phase.

## 3. How it works: a Worker, not R2

Trains write each country's file to R2 on every change; for buses that would be about 40 area
files every 15–30 s, **2.5–6 million R2 writes a month ($10–25)**. Instead the bus positions
stay **in memory** and are served by a Worker, cached at Cloudflare's edge:

```
BODS (every 20 s) ──> BusLive Durable Object (memory: every bus, by tile)
                                   │  asked only on a cache miss
phone ──> bus.mytrainradar.com/v1/tile/<z>/<x>/<y> ──> Worker ──> edge cache (15 s)
```

- **`backend-bus`** (a new Worker, like `backend-eu`): one Durable Object `BusLive` polls BODS
  every 20 s (every 60 s between 01:00 and 05:00 UK time, and whenever nothing changed, as the
  live countries now do), parses the GTFS-Realtime positions, keeps only buses seen in the last
  5 minutes, and indexes them by **tile** (web-mercator zoom 11: about 20 × 20 km; England is
  about 400 tiles, roughly 250 with buses).
- **Tiles:** the app asks for the tiles covering what's on screen (at zoom 12 and closer: 1–4
  tiles), each a small protobuf (about 2–20 KB): bus id, route, direction, position, bearing,
  time, trip id. `Cache-Control: public, max-age=15`.
- **Edge cache:** the Worker answers from Cloudflare's Cache API, keyed by tile and 15-second
  slot; only a miss asks the Durable Object. Many phones looking at London share one answer per
  15 s per data centre.
- **No R2 writes for positions.** A restarted Durable Object is simply empty until its next poll
  (20 s). R2 only holds the weekly timetables (section 4).
- **Status:** the Worker's `/v1/status` (polls, buses, last BODS change, failures) for the ops
  dashboard and the app's "live data isn't arriving" line (3.8.4), the same shape as trains'.
- **Limits:** a call cap per day like the other live countries, back-off on errors, no retries in a
  loop.

## 4. Timetables and stops

- **Refdata** (weekly): BODS's regional GTFS → per **area** (about 40: London, Greater
  Manchester, West Midlands, each county…) stops, routes (with shapes) and trips, in the app's
  format, built like Japan's regions.
- **Size:** England's bus GTFS is hundreds of MB; per area after cutting (no fares, shapes
  simplified, only the next 9 weeks) we expect 1–10 MB. Too much for the site's
  data/ on Pages (20,000 files, 25 MB per file) in one piece, so: **per-area files in R2**
  (`data.mytrainradar.com/bus/<area>/…`), written once a week (≈ 200 writes a week; storage a
  few GB, inside the free 10 GB), read through Cloudflare's cache.
- The app loads an area's stops when the map first shows it, and its trips when a stop board or a
  bus card needs them.

### Bus lines (built ahead of B2, 2026-12-01)

The maintainer asked for the routes' lines before the rest of B2:

- **Weekly, on Sunday night** (`.github/workflows/bus-lines.yml`, 02:23 UTC, and on demand):
  `tools/uk/bus-lines.py` reads BODS's all-England GTFS; per route and direction, the three
  most-run shapes (or, without a shape, the longest of a few trips' stops in order), simplified
  to about 8 m and cut into the buses' zoom-11 tiles.
- **Along the roads** (2026-12-02): a route without a shape used to be drawn straight from
  stop to stop. The workflow now builds OSRM (car profile, MLD) on OpenStreetMap's roads in
  England (Geofabrik's extract, roads only) and `bus-lines.py --osrm` joins each pair of
  consecutive stops along them. A pair stays straight when a stop is more than 150 m from a
  road or the road path is longer than 3 × the straight line + 1 km (a bus gate or busway the
  car profile won't take). If the roads or OSRM fail, the build goes on with straight lines.
  OSM is already credited in the UK's attribution (ODbL).
- **Stops** (2026-12-02, the first part of B2): the same weekly file carries every stop a
  bus calls at (`"s"` in each tile: id, name, position, the routes that call there, from two
  trips of every route, direction and shape). The app shows them from zoom 15 (names from 17);
  a stop's card lists its routes (each a switch: the route on the map, in its colour) and the
  live buses of those routes heading to it within 5 km, nearest first. No times yet: those
  need the timetables (rest of B2) and trip matching (B3).
- **Chosen routes** (2026-12-02): "Only route 38" draws only that route's line and stops,
  bolder and in its colour; up to four routes, each in its own colour with its own chip; other
  routes' buses stay faint, to tap and add.
- **One file and its index** in the live bucket (`bus/lines/lines-<hash>.json`,
  `bus/lines/index.json`): two R2 writes a week. The buses Worker serves
  `/v1/lines/11/<x>/<y>` by byte range from it, cached at the edge for a day.
- **The app** asks for a tile's lines once per visit, with the buses' tiles, and draws them
  thin and blue under the buses from zoom 12, route numbers along them from zoom 15; "Only
  route 38" fades the other lines like the other buses.

### Times (2026-12-02)

- **Weekly, after the lines**, from the same timetable zip: `tools/uk/bus-times.py` writes every
  stop's departures and every trip's stops for the next 16 days into one file of gzip members
  (`bus/times/times-<hash>-<n>.bin`, about 1.8 GB in files of at most 256 MiB, the most Cloudflare's upload tool takes) and its index (stops by zoom-11 tile; trips in 512 shards by
  FNV-1a of the trip id). A failed times build leaves last week's file and still publishes the lines.
- **The Worker**: `/v1/stop/11/<x>/<y>/<stop id>` reads the tile's stop index and then the stop
  (two byte-range reads), and answers the next 3 hours (at most 30) in London's service days,
  times past 24:00 from yesterday's; cached at the edge for a minute. `/v1/trip/<id>` gives a
  trip's stops and times (for the bus card's next stops and live delays, next).
- **The app**: the stop card lists the next departures (time, route, headsign, "in 5 min"),
  asked again each minute while open. Timetabled times only: live delays come with trip matching.

## 5. The app: without crowding it

Buses multiply what could be on screen (30,000 vehicles and 250,000 stops against a few thousand
trains), so the rule is **one mode at a time, and only what the place and zoom call for**.

- **A Trains / Buses switch, not both at once.** A small two-way switch in the chips row (where
  "N trains" is), shown only in countries with buses (the UK). It changes what the map, the
  delays sheet, Nearby and search are about; the tab bar stays the same five tabs. Trains
  remains the default; the choice is remembered. (Mixing both on one map was considered: at
  city zoom bus markers would bury the trains.)
- **Zoom decides what appears.** In Buses mode: below zoom 12, no individual buses, only
  a hint "Zoom in to see buses"; zoom 12–14, buses as small dots with no
  labels; zoom 15 and closer, the route number on each bus and the stops (small, grey) appear.
  Only the tiles on screen are fetched.
- **Buses only.** In Buses mode the railway lines, stations and rail notices are hidden
  (the maintainer's choice, 2026-12-01, instead of keeping them faded); one tap on the switch
  brings the trains back.
- **Fewer, shorter labels.** A bus marker is a rounded square with its route number ("38"); the
  destination and operator are on its card, not on the map. Delay colour only when the bus is
  matched to its trip (B3); otherwise a neutral grey, so the map doesn't look alarming.
- **Filter by route.** Tapping a bus or searching "38" can **show only that route** (a chip
  "Route 38 ✕" in the chips row), dimming every other bus: the way to follow one line in a busy
  city.
- **Each tab keeps its job, per mode:**
  - *Nearby:* stations in Trains mode; the nearest bus stops (with their next buses) in Buses
    mode.
  - *Notices:* National Rail notices stay; bus disruptions from BODS only for routes the person
    saved (no national bus feed of notices crowding the list).
  - *Saved:* stations, trains and commutes as now, with a separate "Bus stops" group, only when
    there's one.
  - *Search:* results grouped "Stations · Trains · Bus routes · Bus stops", buses only in the UK.
- **Delays sheet:** in Buses mode it counts the buses on screen (late, on time, no data), not the
  whole country.
- **First time:** buses are off until the person turns the switch on; a one-line tip under the
  chips the first time they open the UK ("New: buses — tap Buses"), shown once.
- **Android:** the same web interface, so the same rules; no bus widgets or alerts in B1–B3.
- **All 21 languages**, as everything else.

## 6. Costs (estimates, at Cloudflare's list prices)

| Item | How much | Cost a month |
|---|---|---|
| BODS calls | 4,320 a day by day + fewer at night: ≈ 110,000 a month | free |
| Durable Object | 1 object: ≈ 110,000 alarms + cache misses ≈ 0.5 M requests; ≈ 3 GB-s a day | inside Workers Paid's 1 M requests and 400,000 GB-s |
| Worker requests (phones) | each viewer: 1–4 tiles every 15 s. 1,000 viewer-hours a day ≈ 0.6–1 M requests a day ≈ 20–30 M a month | first 10 M included, then $0.30 per million: **≈ $3–6** (≈ $0 at today's audience) |
| Worker CPU | ≈ 1–2 ms per request; the 20-s parse ≈ 50–100 ms | inside the 30 M CPU-ms included |
| R2 | timetables: ≈ 200 writes and ≈ 2–4 GB | **≈ $0** |
| Pages / Refdata | longer weekly build | free |

So **about $0–6 a month**, growing only with how many people watch buses, against $10–25+ with
R2 files. The costs panel on the ops dashboard shows `trainradar-bus` like the other Workers.

## 7. Privacy

- The app asks for **tiles**, not its location: a tile request shows roughly which 20 km area is
  on screen, like any map tile. The Worker keeps no log of requests (Workers don't store them by
  default; nothing is written).
- No new data about users; the privacy policy gets one line ("bus positions are fetched by map
  area; those requests aren't stored").

## 8. Phases

| Phase | What | Needs |
|---|---|---|
| **B0** | Approval of this plan; BODS API key (secret `UK_BODS_API_KEY`); the AGENTS.md exception for the key in the URL; `data-sources-uk.md` entry; a probe in Refdata (size, buses, trip matching) | maintainer |
| **B1** | `backend-bus` Worker + Durable Object, tiles, status; app: Buses layer, live markers, bus card (no timetable yet) | B0 |
| **B2** | Timetables per area in R2; stops and stop boards; search; favourite stops | B1 |
| **B3** | Trip matching: delays, "+4" on boards and markers, next stops on the card | B2 |
| **B4** | Travellers' reports for buses (plan-crowd-reports.md "Buses"), with BODS GPS as the official check | B3, the reports' legal review |
| **B5** | Scotland and Wales; other countries' buses where their feeds allow | later |

Each phase is a pull request with tests, released like the rest (web first, then the Android
app).

## 9. Open questions

- The Trains / Buses switch: in the chips row (proposed) or in the layers sheet? Default stays Trains.
- Coaches (National Express, Megabus) are in BODS as well: include them? (Proposed: yes, as
  "coach", from B2.)
- London: BODS or TfL's own bus arrivals (already a TfL key)? Decided after the B0 probe.
- Pro: is anything bus-specific Pro (alerts for a favourite stop, like Spain's trains)? Proposed:
  later, not in B1–B3.
