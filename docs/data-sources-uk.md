# UK data sources (Network Rail open data)

Status: **measured on 2026-11-12** by the "UK feed check" workflow
(`.github/workflows/uk-feed-check.yml`, run 1, from GitHub's runners) with the maintainer's
Network Rail open data account. Re-run it any time; the plan is [plan-uk.md](plan-uk.md).

## Live topics (STOMP)

`publicdatafeeds.networkrail.co.uk:61618`, plain STOMP over TCP; TCP connect 157 ms.
The broker is **ActiveMQ Artemis 2.44** (STOMP 1.2), not classic ActiveMQ: durable
subscriptions use `client-id` on CONNECT and `durable-subscription-name` on SUBSCRIBE
(the check sends both that and the classic `activemq.subscriptionName`).

Two minutes on a Thursday at 17:22 UK time (evening peak):

| Topic | Messages/min | Bytes/min | Frames/min | Types seen |
|---|---:|---:|---:|---|
| `TRAIN_MVT_ALL_TOC` (TRUST) | 424 | 308 KB | 17 | 0003 movement ×816, 0001 activation ×29, 0002 cancellation ×2 |
| `VSTP_ALL` | 0 | 0 | 0 | none in 2 min (short-notice changes are occasional) |
| `TD_ALL_SIG_AREA` | 4,112 | 400 KB | 129 | SF ×5766, CA ×1976, CC ×212, CB ×139, CT ×120, SG ×10, SH ×1 |

First message 0.9 s after subscribing. Each frame is a JSON array of messages.

- **TRUST is small**: about 300 KB a minute at peak. Draining a minute's worth at once is
  easy for the UK ingest Worker (plan decision 1).
- **TD** is ten times the messages but similar bytes; it's for 3.1.

TRUST movement (0003) fields: `train_id`, `actual_timestamp`, `loc_stanox`,
`gbtt_timestamp`, `planned_timestamp`, `planned_event_type`, `event_type`, `event_source`,
`correction_ind`, `offroute_ind`, `direction_ind`, `platform`, `route`,
`train_service_code`, `division_code`, `toc_id`, `timetable_variation`,
`variation_status`, `next_report_stanox`, `next_report_run_time`, `train_terminated`,
`delay_monitoring_point`, `reporting_stanox`, `auto_expected`.

The delay is `timetable_variation` (minutes) with `variation_status` (EARLY, ON TIME, LATE,
OFF ROUTE); the place is `loc_stanox` (CORPUS gives its TIPLOC and name). Movements are
linked to a timetable by the activation (0001), which carries the schedule's UID and date.

## Files (HTTPS, basic auth, redirect to a signed download)

| File | Download (gzip) | Uncompressed | Records |
|---|---:|---:|---|
| SCHEDULE daily update (`CIF_ALL_UPDATE_DAILY`, `toc-update-<day>`) | 1.5 MB | 37.5 MB | 9,961 schedules, 2,320 associations |
| SCHEDULE full (`CIF_ALL_FULL_DAILY`, `toc-full`) | 135.8 MB | 3.57 GB | 724,656 schedules, 81,435 associations, 12,114 TIPLOCs; read in 19 s |
| CORPUS | 789 KB | 7.3 MB | 55,997 locations (TIPLOC, STANOX, CRS, NLC, names) |
| SMART | 365 KB | 7.1 MB | 34,298 berth steps |

- The full SCHEDULE is big but streams fast: one JSON object per line. The reference-data
  build reads it once a day on GitHub's runner and keeps only passenger trains running in
  the app's window (yesterday to +6 days), as for Renfe.
- The schedule's 724,656 entries include long-running permanent schedules and short-term
  (STP) overlays, new schedules and cancellations. For each train and day the one with the
  highest STP priority wins (C, N, O, P).

## Second run (2026-11-12, 17:48): formats, durable subscription, NaPTAN

**Durable subscriptions work.** Subscribed with `client-id` + `durable-subscription-name`,
disconnected for 30 s, reconnected: 18 frames arrived in the first 1.5 s, the movements
queued while away. So the UK Worker can connect once a minute and miss nothing (plan
decision 1). The check removes its subscription afterwards (`UNSUBSCRIBE` with the same
name), so the broker doesn't keep queueing for it.

**TRUST** (all fields strings; times are milliseconds since 1970):

- Activation `0001`: `train_id` (10 characters, e.g. `512J06MX12`), `train_uid` (the
  schedule's `CIF_train_uid`), `schedule_start_date`, `schedule_end_date`,
  `schedule_type` (the STP indicator), `tp_origin_timestamp` (the service date),
  `origin_dep_timestamp`, `sched_origin_stanox`, `toc_id`.
- Movement `0003`: `train_id`, `loc_stanox`, `event_type` (ARRIVAL/DEPARTURE),
  `planned_timestamp`, `gbtt_timestamp` (public time, empty at non-stops),
  `actual_timestamp`, `timetable_variation` (minutes) + `variation_status`, `platform`,
  `next_report_stanox`, `next_report_run_time` (minutes), `train_terminated`, `offroute_ind`.
- Cancellation `0002`: `train_id`, `loc_stanox`, `canx_type` (AT ORIGIN, EN ROUTE, …),
  `canx_reason_code`.
- To check in summer: whether TRUST's millisecond times are true UTC or UK local time
  written as UTC (a known quirk of the feed). In November they're the same.

**SCHEDULE** records (one JSON object per line):

- `JsonScheduleV1`: `CIF_train_uid`, `CIF_stp_indicator` (P permanent, O overlay,
  N new, C cancellation), `schedule_start_date`/`schedule_end_date`, `schedule_days_runs`
  (`"0000001"`, Monday first), `train_status` (P/1 passenger, 5 bus, F/2 freight, T/3 trip),
  `atoc_code` (operator, e.g. SR = ScotRail, TP = TransPennine), `transaction_type`
  (`Create`/`Delete` in the daily updates), and `schedule_segment`: `signalling_id`
  (headcode, e.g. `2H09`), `CIF_train_category`, `CIF_power_type`, `CIF_speed`, and
  `schedule_location[]`: `location_type` LO (origin), LI (intermediate), LT (terminus),
  `tiploc_code`, `arrival`/`departure`/`pass` (working times, `H` = half minute),
  `public_arrival`/`public_departure` (HHMM; null where the train doesn't stop for
  passengers), `platform`, `line`, `path`.
- Statuses in a daily update: P/O 2575, N 2240 (no status: deletes), 1/N 1582, 5/N 492
  (buses), C 429, 2/N 397, F/O 202, …
- `JsonAssociationV1`: joins and splits (`main_train_uid`, `assoc_train_uid`, `location`).
- `TiplocV1` (full file only): 12,114 timing points.
- **VSTP** (`VSTPCIFMsgV1`) is the same schedule in a different shape: times as `HHMMSS`
  (`scheduled_departure_time`, `public_departure_time`), `location.tiploc.tiploc_id`.

**CORPUS** (`TIPLOCDATA`): `TIPLOC`, `STANOX`, `3ALPHA` (CRS, the 3-letter station code),
`NLC`, `NLCDESC` (upper-case name). Empty values are a single space. This links TRUST's
STANOX to the schedule's TIPLOC.

**SMART** (`BERTHDATA`): `TD` area, `FROMBERTH`/`TOBERTH`, `STANOX`, `EVENT`, `PLATFORM`,
`BERTHOFFSET` (seconds): for TD in 3.1.

**NaPTAN** (public, `naptan.api.dft.gov.uk/v1/access-nodes?dataFormat=csv`, 101.6 MB,
435,812 rows): **2,716 rail stations** (`StopType` RLY) with `Latitude`/`Longitude`. Their
`ATCOCode` is `9100` + the TIPLOC (`9100ABDARE` → `ABDARE`), so stations join the schedule
directly. `CommonName` ends in " Rail Station" for many (to strip). Heritage lines appear
too (e.g. Corfe Castle); they have no Network Rail schedules, so they drop out.

## National Rail incidents (Rail Data Marketplace)

`https://api1.raildata.org.uk/1010-knowlegebase-incidents-xml-feed1_0/incidents.xml`, header
`x-apikey` (secret `NATIONAL_RAIL_KB_KEY`); product "Knowledgebase Incidents"
(P-cf16832d-d971-46e7-8883-4fca2101d3fa), checked on 2026-11-12. NRE incident schema v5:
`<Incidents xmlns="http://nationalrail.co.uk/xml/incident" xmlns:com="…/common">`, one
`<PtIncident>` per incident with `IncidentNumber`, `Version`, `CreationTime`,
`ChangeHistory/com:LastChangedDate`, `ValidityPeriod/com:StartTime|com:EndTime` (with
offsets, e.g. `+01:00`), `Planned`, `Summary` and `Description` (CDATA; the description is
HTML), `InfoLinks/InfoLink/Uri` (the National Rail page), `Affects/Operators/AffectedOperator/
OperatorRef|OperatorName` (ATOC codes, e.g. NT Northern), `Affects/RoutesAffected` (CDATA
HTML) and `IncidentPriority`. Long-running engineering works are listed too (planned).

Licence (docs/licenses/): free ("Open"); the raw data may be made freely available or
distributed to third parties; credit the publisher without implying endorsement (3.3.1);
pass on an accuracy notice (3.3.2); territory "UK".

Asked the Rail Data Marketplace by email (2026-11-12) about app users outside the UK.
Their answer (2026-11-21), which they note is not legal advice:

- The territory applies to the consumer's registered address (London): no other licence
  is needed.
- The licence is being opened to "Global" within about two weeks, with a special
  condition: the data may not be resold "as is" or substantially unmodified; commercial
  use only where it is materially augmented, integrated with other data or otherwise
  enhanced. TrainRadar shows it reduced to text, filtered and alongside the timetable,
  live positions and the Network Rail feeds.
- The attribution should be "National Rail" (`KB_SOURCE` in `backend-uk/src/kb.js`).

## London Underground, DLR and Trams (TfL Unified API, added 2026-11-27)

`tools/uk/tfl-gtfs.py` builds a GTFS of the 11 Underground lines, the DLR and London Trams from
TfL's Unified API (`api.tfl.gov.uk`), region `uk-tfl` in the UK's data, by timetable:

- `/Line/{id}/Route/Sequence/all`: each line's stations (positions, names) and branches.
- `/Line/{id}/Timetable/{terminus}`: from each branch's first station, every departure per day
  type ("Monday - Thursday", "Friday", "Saturday (also Good Friday)", "Sunday"…) and the minutes
  to each station after it. One trip per departure; trips that start mid-line (from a depot)
  aren't in TfL's timetables. Night Tube runs are in the Friday and Saturday schedules.
- About 60 calls a run (2026-11-27: 28,701 trips a week, 351 stations, 242 KB compressed). The key
  `UK_TFL_APP_KEY` (free, api-portal.tfl.gov.uk, 500 requests a minute) goes only in the `app_key`
  header: TfL reads it there as well as in the query string (a wrong key in the header is
  refused just like one in the URL). Without a key the anonymous limit applies; the script then
  spaces its calls.
- TfL's TransXChange download (`tfl.gov.uk/tfl/syndication/feeds/journey-planner-timetables.zip`)
  sits behind a browser check that automated downloads can't pass: not used.
- No shapes yet: straight lines between stations (`lineStrings` in the route sequence could give
  them). Elizabeth line, Overground and Merseyrail are already in Network Rail's timetable.
- **Live (added 2026-11-27):** the UK ingest Worker (`backend-uk/src/tfl.js`), every minute:
  `/Mode/{tube|dlr|tram}/Arrivals?count=-1` (one mode per call, so 3 calls, ~4,300 a day). TfL has
  no positions for these trains and DLR predictions carry no vehicle ids, so each prediction (line,
  station, destination, expected time) is matched to the timetabled trip due there nearest that
  time (within 15 minutes), from `data/uk/tfl-index.json` (`tfl-gtfs.py --index`, the same
  timetable compactly, 601 KB); a trip's delay is the median of its predictions'. Published as
  `uk/rt/tfl_updates.pb` (TripUpdates, trip ids `tfl:…`), read by the engine as `tu_tfl` beside
  Network Rail's `tu_uk`: trains placed by timetable shifted by the delay. 2026-11-27, Friday
  23:30: 3,433 predictions, 88 % matched (the rest mostly without a destination), 306 trains;
  delays p10 −2.4 min, median +35 s, p90 +3.6 min. `tools/feed-check/tfl-match.mjs` checks it.
- **Licence:** TfL open data (transport data service terms): "Powered by TfL Open Data";
  contains OS data © Crown copyright and database rights.

## Buses: Bus Open Data Service (BODS, added 2026-12-01, phase B0)

The Department for Transport's Bus Open Data Service (`data.bus-data.dft.gov.uk`), for England's
local buses and coaches ([plan-buses.md](plan-buses.md)). Account Metranos Ltd, created
2026-12-01. Nothing in the app yet: phase B0 is a probe in the Refdata workflow
(`tools/feed-check/bods-probe.mjs`) that measures the live feed and the trip matching.

- **Live positions:** `/api/v1/gtfsrtdatafeed/`, GTFS-Realtime vehicle positions for all of
  England in one file (SIRI-VM at `/api/v1/datafeed/` holds the same).
- **Timetables:** GTFS per region (`/timetable/download/gtfs-file/<region>/`, e.g. `london`) or
  TransXChange; the dataset API (`/api/v1/dataset/`) lists them with filters (`adminArea`, `noc`,
  `modifiedDate`…). Fares (NeTEx) aren't used.
- **Key:** `UK_BODS_API_KEY` (free, per account). BODS takes it **only in the query string**
  (`api_key=`), so it goes in the URL: an exception in AGENTS.md (approved by the maintainer on
  2026-12-01), like Trafiklab's. HTTPS only; never printed, logged or in an error message (the
  probe's errors name the path and status only).
- **Calls:** the probe makes 2–3 a run. The buses Worker (`backend-bus/`, phase B1) reads the
  live file for England's box every 20 s by day, 60 s at night (at most 6,000 a day, about
  110,000 a month); the deploy reads the route numbers from the all-England GTFS once a week
  (`tools/uk/bus-routes.py`, by byte ranges when the server allows).
  The routes' lines come from the same GTFS, once a week on Sunday night
  (`tools/uk/bus-lines.py`, the Bus lines workflow).
- **Licence:** Open Government Licence v3.0 (the service's footer: "all content available under
  the Open Government Licence v3.0, except where otherwise stated"). Attribution: "Contains Bus
  Open Data Service data, Department for Transport, OGL v3.0".

## London's cycle hire docks (TfL /BikePoint, added 2026-12-06, plan M2)

`backend-uk/src/bikes.js` asks TfL's Unified API `/BikePoint` every three minutes with the
same key and writes `uk/rt/bikes.json` (each dock's bikes, e-bikes and free spaces). A layer
switched on in the layers sheet. Licence: TfL's open data terms, as the rest ("Powered by TfL
Open Data"); only the docks' counts are used.

## Lifts out of service at London's stations (TfL /Disruptions/Lifts, added 2026-12-06, plan M2)

`backend-uk/src/lifts.js` asks TfL's `/Disruptions/Lifts/v2/` every five minutes and writes
`uk/rt/lifts.json` (TfL's message by station id); the station's sheet shows it, in TfL's
words. Same key and licence as the rest of TfL's data.

## Step-free stations in London (TfL /Line/<line>/StopPoints, added 2026-12-07, plan M2)

`backend-uk/src/stepfree.js` asks TfL's `/Line/<line>/StopPoints` once a day for each
Underground line, the DLR and the Trams and writes `uk/rt/stepfree.json` (1 or 0 by station
id) from the "AccessViaLift" property, as it is (the maintainer's decision of 7 December
2026); every DLR and tram stop counts as step-free. The flag knows lifts only, so a station
step-free by ramp may read "no": travellers' reports are to correct that. The station's sheet
shows it and the journeys' "Step-free" option uses it. Same key and licence.

Travellers' answers on top (`backend-reports/src/access.js`, behind the same switch as the
other reports, Android app only): "street to platform without steps here? yes / no", after a
check on the phone that it is at the station (the location is not sent). A station's answer
is published in `uk/rt/stepfree-reports.json` once one answer leads the other by 3 phones; a
phone's answer is kept six months, hashed code only; ten stations a day per phone.

## Taxi links (added 2026-12-07, plan M7)

Not a data source: under a journey's results, links to Uber, Bolt, FREENOW and Gett. Nothing
is fetched from them and nothing is sent until the user taps one. Uber's link
(`https://m.uber.com/ul/?action=setPickup…`) and, in the Android app, Gett's (`gett://order?…`)
carry the journey's two points, as each documents; Bolt's and FREENOW's only open their site.
The sheet says so.

## Places by name: postcodes and OpenStreetMap's names (added 2026-12-06, plan M1)

For the journey planner's "from" and "to" (docs/uk-multimodal/PLAN.md). Approved by the
maintainer on 2026-12-06. Built weekly by `tools/uk/places.py` (workflow "Places") into lists
in the live bucket (`bus/places/`), read by the buses Worker's `/v1/places`. A search sends the
words typed; nothing is stored and the position is never sent.

- **Code-Point Open** (Ordnance Survey, `api.os.uk/downloads`, OGL v3.0, no key): every
  postcode unit's place on the National Grid, turned to WGS84 in the build. Credit: "Contains
  OS data © Crown copyright and database right; contains Royal Mail data © Royal Mail copyright
  and database right; contains National Statistics data © Crown copyright and database right."
- **OpenStreetMap** (Geofabrik's Great Britain extract, ODbL): named settlements, streets and
  points of interest, each with the town it is in. The index is a database derived from
  OpenStreetMap: it is published as it is built (the bucket's files), under ODbL.
- No house numbers (OpenStreetMap has few in Britain): a postcode gets within a street.

## Licence

Network Rail open data: Open Government Licence v3.0. Attribution: "Contains information of
Network Rail Infrastructure Limited licensed under the Open Government Licence v3.0".
NaPTAN (DfT): Open Government Licence v3.0.

## Temporary speed restrictions (TSR): a capture, December 2026

Network Rail publishes the temporary speed restrictions on the topic
`TSR_ALL_ROUTE` of the same STOMP broker as TRUST: one batch a week (Fridays,
about 06:00 UTC), each restriction placed by its route code and mileages,
without coordinates. To see what really comes before building on it, the UK
ingest Worker keeps a second durable subscription (`trainradar-uk-tsr`,
`backend-uk/src/tsr.js`): every six hours, after a good TRUST drain, it logs in
with that client-id, reads what the broker queued and keeps it as it came in
the live bucket under `uk/tsr/capture-<time>.json`. `uk/rt/status.json` says
when it last looked and what it got (`tsr`). The capture ends by itself on
20 December 2026 (two Fridays), removing its subscription; the variable
`UK_TSR_CAPTURE` turns it off sooner. The account needs the TSR feed chosen on
Network Rail's portal ("My feeds"); otherwise the status shows the broker's
refusal.

## Bus disruptions (BODS SIRI-SX): a probe

`tools/uk/bods-sx-probe.py` (the manual workflow "BODS disruptions probe")
asks the Bus Open Data Service's disruptions feed once and reports its size,
how many situations it holds, who publishes them and what they say about lines
and stops.

**In the app since December 2026** (`backend-bus/src/disruptions.js`): the bus
Worker's `/v1/notices` adds these situations (`e`) to London's (TfL, `r`). Each is
placed at the middle of the stops it names and holds within a few kilometres of
there, for the lines it names and for those stops; situations that are over,
more than a day ahead, left open for over 60 days with no end, or that name no
stop are left out. On 6 December 2026 the feed held 385 situations from 12
authorities (Greater Manchester, West of England, West and South Yorkshire,
Merseyside, Devon, Cornwall, Hampshire and four more); London is not in it.
Licence: OGL v3.0, as the rest of BODS.

## London's bus routes as drawn (TfL /Line/<id>/Route/Sequence, added 2026-12-07)

The weekly bus lines (`tools/uk/bus-lines.py`) take the path of London's routes from TfL's
Unified API where the national timetable gives only the stops: `tools/uk/tfl-bus-paths.py`
reads `/Line/Mode/bus` and each route's `/Route/Sequence/<direction>` (about 1,400 calls a
week, the key in the `app_key` header only). A path is used when the timetable's stops lie
along it, in its order; otherwise the line is fitted to the roads a bus may take
(`tools/uk/bus.lua`). Same licence and credit as London's other data: Powered by TfL Open Data.
