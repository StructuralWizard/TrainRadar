# Plan: UK multimodal journeys (rail, Underground, bus, on foot), on the device

Status: **agreed 2026-12-06**; M1 built and the first parts of M2 and M3 (see "Progress"). It revises a draft written outside the
repository (a "Citymapper-parity" plan) to fit what TrainRadar is and already has.

## The maintainer's decisions

1. **No Google Maps.** The map stays MapLibre GL JS on OpenStreetMap data, the same on the web
   and in the Android app. No second renderer, no Google tiles.
2. **No planning server.** Journeys are planned on the device. **The user's location, and the
   places they plan between, never leave the phone** (AGENTS.md, unchanged). So no MOTIS and
   no geocoding server (Photon). Places can still be searched by address: what is typed is
   looked up in an index of names we publish ourselves (below); the position is not sent.
3. **No Google-free build flavour.** The app stays one build on Google Play (billing, Play
   Integrity, in-app updates need it).
4. **No Firebase.** Disruption alerts come by the background check the app already runs
   (WorkManager), reading small public files; no push service, no per-user state on a server.
5. **Offline maps are a TrainRadar Pro feature.**

Unchanged rules (AGENTS.md): only sources free for commercial use, each new one approved by the
maintainer and added to `docs/data-sources-uk.md` and the credits; credits stay open on the map;
feed text with `textContent`; the CSP stays; no secrets in the repository.

## What the draft assumed, and what is true

| The draft | The repository |
|---|---|
| A native Android app (MapLibre Native, Rust through the NDK) | The Android app is the web app in Capacitor. One map (MapLibre GL JS, `web/js/map.js`), one Rust engine compiled to WASM (`crates/engine`), shared. That already is "one Rust core". |
| `gms` / `foss` flavours | One build. |
| A VPS for a poller, MOTIS, Photon | Cloudflare Workers, Durable Objects, R2 and Pages only (`backend*`, `worker`). |
| National Rail from Darwin | Network Rail's TRUST movements and SCHEDULE (`backend-uk`, `crates/engine/src/networkrail.rs`), incidents from the Rail Data Marketplace. |
| `sources_curated.csv`, `REGISTRATIONS.md`, `.env.example` | Sources and licences are in `docs/data-sources-uk.md` and `docs/licenses`. |
| TfL, BODS, NaPTAN, bus disruptions as new work | Built: see below. |

## What is already there (December 2026, v3.8.20)

- **Rail**: Great Britain's trains by timetable with TRUST's delays; journeys with up to three
  changes in the engine (`crates/engine/src/journeys.rs`, `Engine.journeysJson`; the route sheet
  in `web/main.js`, `web/js/route.js`, `web/js/planner.js` for another day).
- **London (TfL)**: Underground, DLR, trams, Overground and the Elizabeth line as region
  `uk-tfl` (`tools/uk/tfl-gtfs.py`), their delays from TfL's arrivals (`backend-uk/src/tfl.js`).
- **Buses (England, BODS)**: live positions, routes along the roads, stops with their letters,
  departures, trips (`backend-bus`, `tools/uk/bus-lines.py`, `bus-times.py`); search of stops
  and routes; saved stops and routes, shortcuts, a widget; a bus's trip guessed when the feed
  doesn't name it; journeys from stop to stop with up to three changes
  (`web/js/busjourney.js`), planned on the device from the Worker's stop boards and trips.
- **Notices**: London's (TfL) and the rest of England's (BODS SIRI-SX) on buses and stops;
  National Rail incidents on the map.
- **Also**: travellers' reports (`backend-reports`, `docs/plan-crowd-reports.md`), "I'm on this
  train" and My trips (`web/js/trips.js`), a shared train's link, delay alerts by a background
  check (`AlertsWorker.java`, `web/js/alerts.js`), widgets, a service worker that keeps the
  last reference data (`web/sw.js`).

The base map is OpenFreeMap's vector tiles (OpenStreetMap), not ours.

## Two constraints that shape the plan

- **Bus timetables are too big for a phone.** England's, as built, are about 1.8 GB. The bus
  planner therefore asks the bus Worker for a stop's board and a trip's stops as it goes, a
  few dozen small cached answers per journey. Those requests name stops, not the user: they
  are the same a stop's card makes. Rail and TfL timetables are small and already on the
  device.
- **Address search without a geocoding server.** Searching for an address sends the words
  typed, not where the phone is. So it can be done the way bus stops are searched today
  (`backend-bus/src/search.js`): an index of names built weekly, kept as lists in R2 and read
  by the Worker one list at a time. In it: postcodes (Ordnance Survey's Code-Point Open, OGL),
  and street, place and point-of-interest names with their town (OpenStreetMap). No house
  numbers: OpenStreetMap has few in Britain; a postcode gets within a street. The answer is a
  point; the journey from it (the walk to the stops around, the rest) is worked out on the
  device. The words typed are not stored, and the search is not tied to the user.

## Phases

Each phase is one or a few pull requests, with tests, the 21 languages, and the sources and
credits updated. A phase starts when the one before is merged. What is Pro is the maintainer's
call; the suggestions are marked.

### M1. One planner: rail, Underground and bus together, with walks

The two planners become one search, on the device.

- **Engine** (`crates/engine/src/journeys.rs`): the round-based search takes, besides the
  loaded timetables, rides handed in from outside (a bus trip's stops and times). A new
  `Engine.journeysMixedJson` or a callback-free two-step: the app gathers the bus rides around
  the stations and stops in play (as `web/js/busjourney.js` does now, by the routes that can
  still reach the destination), hands them to the engine, and the engine searches rail, TfL
  and those rides together.
- **Walks**: between any stop and station within 400 m (straight line × 1.3 at the walking
  speed, plus a margin), from the line tiles' stops and the engine's stations. From a point
  (the map, a saved place, "my location" used only on the device): the stops within 600 m.
- **Places** (`tools/uk/places.py`, new; the bus Worker's `/v1/search` or one beside it): the
  index of postcodes, streets, places and points of interest described above, built in CI.
  New sources to approve: Code-Point Open (OGL v3.0; credit "Contains OS data © Crown
  copyright and database right"; Royal Mail's and ONS's notices as its licence asks), and
  OpenStreetMap names (ODbL: the index is a derived database, so it is published as it is
  built, which serving it does).
- **The sheet**: one "Journey" sheet in both modes (today `#route` for trains and `#busj` for
  buses), ends chosen among stations, stops, addresses and postcodes, saved places and a
  point on the map; each
  journey with its rides in their colours, walks, times, changes; "Show on the map".
- **Options**, ranked on the device from the journeys found: fastest, fewest changes, least
  walking, bus only, rail only. (Step-free comes with M2; cheapest needs a fares source and
  is not planned.)
- **Tests**: the engine's unit tests with a small town of rail and bus; fixtures of real
  London journeys compared by hand with TfL's planner; the bus and UK smoke tests.
- Done when: Trafalgar Square (a bus stop) to Leeds (a station) gives bus or walk, Underground,
  rail, in under two seconds on a mid-range phone with a warm cache.

### M2. London's extras from TfL

- **Bike docks** (Santander Cycles): TfL's `/BikePoint` polled by the UK Worker into one small
  file (`uk/rt/bikepoints.json`, every few minutes); a layer and a row in the layers matrix;
  bikes and spaces on a dock's card. Licence: TfL's, as the rest ("Powered by TfL Open Data").
- **Step-free**: TfL's "access via lift" flag as it is (the maintainer's decision of
  7 December 2026), with every DLR and tram stop counted step-free, on the station sheet and
  as a "step-free" option in M1's ranking; travellers' reports ("step-free here: yes / no",
  through `backend-reports`) to correct it where enough agree.
- **River bus and cable car**: in `tools/uk/tfl-gtfs.py` if TfL's timetables hold them.
- New sources to approve first: none beyond TfL endpoints not yet used; each recorded in
  `docs/data-sources-uk.md`.

### M3. On the way: "GO", and the stop to get off at

On top of "I'm on this train" (`web/js/trips.js`) and the journey chosen in M1.

- A journey can be started: the sheet shows the step in hand (walk to, board, ride to, change),
  the next time that matters and the live delay of its vehicles.
- **Get-off alert**: a notification a stop before the one to get off at, from the position on
  the device and the timetable. Android: a foreground service with an ongoing notification
  (new native code in `app/android`, tested on the maintainer's phone: the emulator in CI can't
  ride a train). The web: in the page only, while it is open.
- The position stays on the device, as "I'm on this train" already works.
- Suggested: free.

### M4. Disruption alerts for saved lines and stops

- The alerts' background check (`AlertsWorker.java`, every 15 minutes while alerts are on)
  also reads the notices the app already has: National Rail incidents, TfL's line status, the
  buses' `/v1/notices`. It notifies when a saved line, station, stop or route gets a notice
  it didn't have, and stays quiet otherwise. What is saved stays on the device.
- A smaller answer for it than today's full notices (about 118 kB): the bus Worker serves
  notices by tile or by a list of routes, cached.
- Suggested: Pro, like today's delay alerts.

### M5. Offline: timetables and stops

- A **Downloads** screen (in "More"): what is kept on the device, its size and date, delete,
  "only on Wi-Fi", a warning when a timetable is past its dates.
- **Packs**: Great Britain's rail and TfL timetables and the stations (already files the app
  loads: `data/uk*`, kept by the service worker; this makes it explicit and complete), a
  search index of bus stops per region (from `bus-lines.py`'s index). No bus timetables.
- Offline, the planner answers with rail and TfL by timetable, marked "offline: timetable
  times"; live layers are greyed.
- Suggested: one region free, more with Pro.

### M6. Our own map tiles; offline maps (Pro)

- Vector tiles of Great Britain from OpenStreetMap (Geofabrik's extract, Planetiler) as
  PMTiles on R2, built in CI on a schedule (Geofabrik isn't reachable from the agents'
  environment), read by MapLibre with the `pmtiles` protocol. Styles from the same tiles:
  the standard one, a dark one, and a rail one (tracks, platforms, stations brought out).
- **Offline maps, Pro**: a region's tiles downloaded to the device (the app: the file system;
  the web: OPFS within the browser's limits), listed in M5's Downloads screen with their size
  before downloading.
- OpenFreeMap stays the default until ours are proven; credits as now, "© OpenStreetMap
  contributors".
- The CSP gains the tiles' host only.

### M7. Bikes and scooters in journeys; taxis by link

- **GBFS** of the operators whose terms allow commercial use, each approved by the maintainer
  first (Santander through TfL in M2; Lime, Voi, Beryl, Forest, Dott: off until their terms
  are read and recorded). A leg by bike in M1's search where docks or vehicles are near both
  ends.
- **Taxis**: links to Uber, Bolt, FREENOW and Gett (the maintainer's choice, 7 December
  2026). No prices, no data from them. Uber's and Gett's documented links carry the two
  points, handed to that operator when the user taps; Bolt and FREENOW publish no such link,
  so theirs only open the app or site. The sheet says so.

### M8. Best carriage, best exit: scrapped

Scrapped by the maintainer on 7 December 2026.

## Progress

| Phase | State (7 December 2026, v3.8.21) |
|---|---|
| M1 planner | **Built.** `web/js/mixed.js` joins the engine's journeys between stations and the bus search between stops: a walk at each end, a bus to and from the railway where no station is near, a bus all the way, or the walk. Options: fastest, fewest changes, least walking, step-free, bus only, rail only. **A bus between two trains** (the engine change): `journeys::bridges` proposes up to three pairs of stations 1 to 8 km apart where a bus might beat the trains alone, the app asks the bus planner for those, and the engine searches again with those rides as `Link`s (`journeysLinksJson`). About 0.2 s more on a laptop for Britain. |
| M1 places | **Built.** `tools/uk/places.py`, workflow "Places", `/v1/places`: 1.75 million postcodes and 974,000 names (101 MB of lists; the biggest list 614 kB). Saved places on the device. |
| M2 bike docks | **Built** (`backend-uk/src/bikes.js`, a layer and a switch). |
| M2 lifts | **Built** as notices on stations (`backend-uk/src/lifts.js`). |
| M2 step-free | **Built from TfL's flag**: `backend-uk/src/stepfree.js` (daily, `uk/rt/stepfree.json`), a badge on the station sheet, a "Step-free" option in journeys (a station TfL lists without lifts leaves the journey out; an unknown one doesn't). Travellers' answers correct it (`backend-reports/src/access.js`: three phones ahead, kept six months), asked on the station sheet in the Android app while reports are on. |
| M2 river bus, cable car | Not started. |
| M3 on the way | "Start" shows the step in hand by the clock; on Android a foreground service (`TripService`) says "get off" before each stop by the phone's own position. **To be tried on a phone** (v3.8.22, closed testing). |
| M7 taxis | **Built**: links to Uber, Bolt, FREENOW and Gett under a journey's results (`taxiLinks` in `web/js/mixed.js`). Bikes in journeys: not started. |
| M5 downloads | **Built, first part**: "Downloads" in More (`web/js/downloads.js`): a country's timetables, stations and track kept whole on the device, its size and last day, delete, "only on Wi-Fi", renewed when the site has new timetables, a warning when past its dates; journeys say "offline: timetable times". One country without Pro in the Android app, any number with Pro; the website isn't limited. *Not yet:* the bus stops' search index per region, greyed live layers. |
| M4, M6 | M6 approved on 7 December 2026, not started. M4 is native Android. M6 needs a tile build in CI and storage for a few GB of tiles. |
| M8 | Scrapped. |

## Not planned

- Google Maps on the website (the Android app is to show Google's native map: the maintainer's decision of 7 December 2026, `docs/plan-google-map.md`); a planning or geocoding server; house-number addresses; Firebase; a
  Google-free build; fares and "cheapest"; best carriage and exit (M8); an automatic weather trigger; a copy of TfL's Tube
  map (a diagram of our own could come with M6's rail style).

## What needs the maintainer

- Approving each new source before it is used (GBFS operators one by one; TfL endpoints not
  yet used are within the key and licence already recorded).
- What is free and what is Pro in M3, M4 and M5 (offline maps are Pro: decided).
- A phone for M3's get-off alert and for anything native.
- Approving Code-Point Open and the OpenStreetMap names index for M1's place search (the
  index is a dataset derived from OpenStreetMap: ODbL's share-alike applies to it).
