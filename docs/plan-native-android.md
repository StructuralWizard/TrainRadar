# A native Android app

The maintainer's decision of 8 December 2026: the Android app becomes a
native app (Kotlin, Jetpack Compose, Google's map), with every feature it
has today, migrated screen by screen. This replaces the conclusion of
`docs/plan-google-map.md` ("a fully native app is not the plan"): the
Google map trial (#255) showed the map itself is smooth natively, and the
rest of the app is now to follow it.

The website stays as it is: `web/` keeps MapLibre, the wasm engine and
every feature. Only the Android app changes.

**Status:** steps N0 (this document and a first native screen behind an
off-by-default switch), N1 (the engine on Android, every country's
trains) and N2 (the map's layers, my location) built and in closed
testing; N3's search, train sheet and station boards built (plan ahead
next). The maintainer reads this plan before the later steps are
built; on 9 December 2026 they approved N1's changes outside `app/`,
`web/` and `docs/` (the engine crates, CI's NDK step).

## Where we start

The Android app today is the web app (`web/main.js`, about 6,400 lines, and
about 60 modules in `web/js/`) inside a Capacitor 8 shell (`app/`):

- **The engine** (`crates/engine`, about 9,700 lines of Rust) runs as
  WebAssembly in the page. It decodes the live feeds (GTFS-RT, Network
  Rail, Digitraffic…), matches them to the timetables, places every train
  on its track between fixes and answers the boards, searches and journeys
  as JSON. It is pure Rust apart from `lib.rs`'s wasm-bindgen facade: no
  threads, no files, no clock (the time is always passed in), no
  `getrandom`; `examples/live_check.rs` already runs it natively.
- **The data:** reference data (`data/<cc>/manifest.json` and hashed,
  gzipped postcard `.bin` files: stations, timetables per region, track
  geometry) bundled in the APK and refreshed from the site; live feeds from
  the live bucket (`live.<domain>/[<cc>/]rt/`: `status.json` every 10 s,
  then each feed whose `renfeLastModified` changed); the history, widgets
  and boards API (`api.<domain>/v1/…`); the buses Worker
  (`bus.<domain>/v1/…`); travellers' reports (`reports.<domain>/v1/…`).
- **Already native** (`app/android/app/src/main/java/com/metranos/trainradar/`,
  Java, about 5,500 lines): the six widgets and their worker, delay alerts
  (`AlertsWorker`, `AlertRules`, `JourneyRules`), the get-off alert
  (`TripService`, `TripRules`), in-app updates, Play Integrity, the
  location-settings dialog, the native texts (`Tr`, `TrTable`) and, from
  #255, Google's map under the page (`NativeMapPlugin`, `Scene*`,
  `MapMath`).
- **Bridged through Capacitor:** Preferences (favourites, commutes, trips,
  alert settings: Android's shared preferences file `CapacitorStorage`,
  which the widgets and alerts already read), Share, Filesystem, Haptics,
  the status bar, the back button, app links, and Google Play Billing
  through `cordova-plugin-purchase`.

## Architecture of the native app

### UI

- **Kotlin and Jetpack Compose** (Material 3), one activity in the end
  (`NativeActivity`), screens as Compose destinations. Compose is chosen over
  Views because every screen is new anyway, the brand-and-motion work
  (`docs/design/brand/PROMPT_BRAND_MOTION.md`) assumes it, and it has the
  test tooling (`ui-test-junit4`) the emulator tests need. The existing Java
  (widgets, workers, services) stays Java until there is a reason to touch
  it; Kotlin calls it directly.
- **The map is the base of every screen:** the Google Maps SDK's `MapView`
  with #255's renderers over it (`SceneMapView`, step N2; `maps-compose`
  was tried in N0 and dropped, as a Compose view over the map takes its
  touches), with the sheets (train, station, journey, buses) as Compose
  panels over it, as the web app's phone sheets.
- **Drawing:** a few hundred trains as map markers (step N0 does this); the
  thousands of buses and the line networks as in #255, ported rather than
  rewritten: `MapMath`'s homography for points drawn on one canvas above the
  map, `SceneTiles` for lines drawn into tiles. What the web sends through
  the bridge today (`web/js/nativemap.js`) comes from the engine and the
  bus Worker directly.
- **No WebView for screens.** The legal pages and "About" can stay as
  bundled HTML opened in a Custom Tab or a WebView dialog; nothing else
  needs one.

### The engine natively

The engine is reached through **UniFFI** (Mozilla's generator of Kotlin
bindings, over JNA) rather than hand-written JNI. As built in N1:

- `crates/engine/src/lib.rs`'s wasm facade **is** the native engine: the
  `#[wasm_bindgen]` attributes are inert outside wasm, and its errors are
  now a plain `EngineError` (wasm-bindgen's `JsError` panics outside wasm;
  in the browser `EngineError` is still thrown as the same JavaScript
  `Error`, for 179 more bytes of wasm). This replaced the larger split into a
  shared plain-Rust `Engine` the plan first proposed: same result, far
  smaller change.
- `crates/engine-ffi` wraps it in a UniFFI object (`NativeEngine`) with the
  browser's method names and the **same JSON strings out**, so the web's
  parsing and its `*.test.mjs` cases carry over as the specification of the
  Kotlin side. It exposes what N1 needs (loading, feeds, positions, stats,
  a train, search, delays, notices, stations); later steps add methods as
  they need them. It opts out of the workspace's `forbid(unsafe_code)`:
  UniFFI's generated scaffolding is FFI code; the crate's own code has none.
- Gradle (`app/android/app/build.gradle`, `buildRustEngine` and
  `engineBindings`) builds it with `cargo-ndk` for `arm64-v8a`,
  `armeabi-v7a` and `x86_64` (the emulator), about 1.2 MB each, and
  generates the Kotlin bindings with the crate's own `uniffi-bindgen`;
  both under `app/build/`, never committed. NDK 28.2 (`ndkVersion`).
- Rust's Android targets are installed by CI's Android workflows (and by
  hand locally: `rustup target add aarch64-linux-android
  armv7-linux-androideabi x86_64-linux-android`), not listed in
  `rust-toolchain.toml`, so the other Rust jobs don't download them.
- The engine is called from one single-threaded dispatcher, off the main
  thread; its lock never waits in practice.

### Data and live feeds

- **Reference data:** the same manifest and `.bin` files. The APK keeps its
  bundled copy (as `tools/build-app.sh` does today); a `RefData` class in
  Kotlin mirrors `web/js/data.js` (newer of bundled and remote by
  `window_start` then `generated_at`, lazy regions by bounding box, refresh
  every 30 minutes and on resume) and keeps files in the app's own storage
  instead of the Cache API. The downloads screen becomes a WorkManager job.
- **Live feeds:** a Kotlin `LiveFeeds` mirrors `web/js/feeds.js`:
  `status.json` every 10 s while a screen is visible, each changed feed
  fetched with `?v=<renfeLastModified>`, `fixes.tsv` once a minute, back-off
  after failures, nothing while the app is in the background (the alerts
  and widgets keep their own workers). Step N0 has the first part of this.
- **HTTP:** `HttpURLConnection` (no OkHttp needed for GETs and a few
  POSTs), with the same base URLs the web bundle gets from
  `tools/build-web.sh` (`LIVE_BASE`, `API_BASE`, `BUS_BASE`, `REPORTS_BASE`,
  `REMOTE_DATA`), passed to the native build as `BuildConfig` fields from the
  same variables.
- **The CSP** stays on the website and in the WebView build. The native
  app has no CSP; its equivalent is that it only ever talks to the hosts
  above, fixed at build time, and renders feed text as plain text (Compose
  `Text` never interprets markup).

### Languages

- The 21 languages stay written once, in `web/js/i18n*.js` (about 900 keys
  each). A small generator (Node, run by Gradle before `preBuild`,
  `app/android/i18n/texts.mjs`) copies them into the build's assets as one
  JSON file per language, read by `WebTexts.kt` with the web's own `t()`
  rules (its fallbacks, its `{name}` placeholders), so the texts and their
  translations are the web's, unchanged. Build output, not committed; it
  lives beside the app, so `tools/` is untouched. (Built in N3, rather
  than the `strings.xml` resources first planned: the same rules as the
  web, and the language is the app's choice, not the phone's.)
- The language chosen in the app becomes Android's per-app language
  (`AppCompatDelegate.setApplicationLocales`), so the widgets, notifications
  and system dialogs follow it. `Tr`/`TrTable` stay for the Java parts until
  those read the generated resources too.
- Steps N0–N2's handful of texts use `Tr.pick` (Spanish, English,
  Portuguese, Japanese; English for the others), like the notifications;
  they move to the web's texts as their screens are reworked.

### Pro, billing, storage

- **Billing:** the Google Play Billing Library (`billing-ktx`) directly, with
  the same products (`pro_yearly`, `pro_monthly`, `pro_lifetime`,
  `tip_small`, `tip_medium`, `tip_large`) and the same rules as
  `web/js/entitlement.js` (Play is asked at start and on resume; its answer
  kept 7 days offline, 30 for lifetime). Purchases are Play's, not the
  WebView's, so nothing needs migrating: the native app asks Play and gets
  the same answer.
- **Storage:** the native app reads and writes the same `CapacitorStorage`
  shared preferences keys (`favourites`, `commute`, `trips`,
  `alert-config`, `pro-entitlement`, `widget-config`, `bus-stop-favs`…), in
  the same JSON, so favourites, trips and widgets carry over both ways
  while the two coexist, and the widgets and workers don't change. The
  notices read (`trainradar.noticesSeen.<country>`, in the WebView's
  `localStorage`) are mirrored there by the WebView app on Android
  (`web/js/seen.js`, N4), so both apps agree on the unread badge. Settings
  that live only in the WebView's `localStorage` today (language, last
  view, lefty mode, train size) are read once through the bridge when the
  native app first opens.
- **Widgets, delay alerts, the get-off alert, in-app updates, Play
  Integrity:** kept as they are.
- **Location:** the fused location provider, only while a screen that
  needs it is open, only after "Use my location"; compared on the phone,
  never sent anywhere (AGENTS.md).

## Coexistence during the migration

As #255 did with Google's map:

1. **A switch, off by default:** More → "Native app (preview)". It is
   offered only where the native screens can run (a Maps key in the build
   and Google Play services on the phone). With it on, More shows "Open the
   native map". The WebView app stays the app.
2. As screens arrive, the native app grows its own navigation, and the
   WebView is reached from it for what isn't native yet (opening
   `MainActivity` with a deep link: `trainradar://train/<n>` etc. already
   exist). Shared preferences keep both sides in step.
3. When the native app covers everything for a country, the switch turns
   the launcher to it (an activity-alias enabled from the switch); testers
   (closed testing) get it on by default.
4. When it covers everything, it becomes the default for everyone, the
   switch turns into "the old app" for a release or two, then the WebView,
   Capacitor and `cordova-plugin-purchase` leave the APK. Phones without
   Google Play services: see risks.

## Inventory and order

Sizes: S under a day, M a few days, L about a week, XL more. "Engine" means
it needs N1. File references are to the web app.

| Step | Feature | Web today | Native | Size |
|---|---|---|---|---|
| **N0** | Kotlin and Compose in the build; a native screen with Google's map and Spain's live trains from the feed's GPS fixes, coloured by delay; the switch | `map.js`, `feeds.js` | new | M |
| **N1** | The engine through UniFFI; trains placed on track and moving between fixes, all 26 networks' trains, the delay key, stats | `main.js` loop, `feeds.js`, `data.js`, `source.js` | engine | L |
| N1 | Reference data: bundled + remote manifest, lazy regions, refresh | `data.js` (294) | | M |
| **N2** | Map layers: lines, stations, labels, heading arrows, stopped rings, train size, the layer matrix, satellite | `map.js` (1,146), `layermatrix.js`, `mapstyle.js` | port `Scene*` | L |
| N2 | My location and "near you"; "Am I on this train?" | `location.js`, `main.js` 722–870 | engine | M |
| **N3** | Search (trains, stations, places) | `main.js` renderSearch, `places.js` (333) | engine | M |
| N3 | Train popup and sheet: stops, profile, trains ahead and behind, follow, share | `sheetui.js` (1,428), `ui.js` | engine | L |
| N3 | Station boards: departures, arrivals, approaching, date and time, step-free (UK) | `main.js` 2771–2966 | engine | L |
| N3 | Plan ahead (future dates, second timetable-only engine) | `planner.js` | engine | M |
| **N4** | Favourites, pager, home-screen shortcuts | `favourites.js`, `main.js` 3423–3661 | prefs | M |
| N4 | Notices and incidents, unread badge, sharing a notice | `main.js` 978–1300, `notice.js` | engine | L |
| N4 | Delays-now list | `main.js` renderDelayedList | engine | S |
| N4 | Networks: country switch, areas, overview map | `country.js`, `main.js` 245–366, 4674–4919 | | M |
| N4 | Settings, language, More, About, backup export and import, delete all | `main.js` renderSettings, renderMore, `backup.js` | | M |
| N4 | Deep links and app links, back button, last view | `native.js` parseLink, `lastview.js` | | S |
| **N5** | Pro and Play billing, entitlement, Pro gates (about 33) | `billing.js`, `entitlement.js` | billing-ktx | M |
| N5 | Commutes (Pro) | `commutes.js` (221) | engine | M |
| N5 | Delay alerts settings (the worker is native already) | `alerts.js` | kept | S |
| N5 | My trips and claims, CSV, image card (Pro) | `trips.js`, `card.js` | | M |
| N5 | Delay history (Spain) | `history.js` | API | M |
| N5 | Replay (Pro, Spain) | `replay.js`, `main.js` 5580–5795 | | L |
| N5 | Notices history (Pro) | `main.js` 1150–1208 | API | S |
| **N6** | Rail journey planner, saved journeys | `route.js`, `main.js` 5061–5231 | engine | L |
| **N7** | UK buses and bikes: tiles, stops, routes, arrivals | `buses.js` (681), `main.js` 1349–2092 | port `Scene*` | XL |
| N7 | Mixed journeys, "Go" mode with the get-off alert | `mixed.js`, `busjourney.js` | `TripService` kept | XL |
| N7 | Travellers' reports (UK): consent, send with Play Integrity, undo, dispute | `reports.js`, `main.js` 2240–2485 | | L |
| **N8** | Downloads and offline | `downloads.js` | WorkManager | M |
| N8 | Cab-ride videos | `cabrides.js` | | S |
| N8 | Widgets, alerts, get-off alert, in-app updates: moved from the bridge to direct calls | `native.js` appNative | kept | S |
| N8 | Parity pass with the web, accessibility (TalkBack, font scale), brand and motion | | | L |

The order follows what users see first (the map, then a train, then a
station), then what Pro users pay for, then the UK's buses (the largest
and most separate block), then the long tail. Spain is the reference
network throughout; each step is done for every country the engine
already handles, since the engine does the per-country work.

## Step N0 (the first screen)

- **Build:** Kotlin 2.2 and the Compose compiler plugin in
  `app/android/build.gradle`; Compose (BOM), `activity-compose`,
  `lifecycle-runtime-compose`, `maps-compose` and coroutines in
  `app/build.gradle`. The Java and the WebView app are unchanged.
- **Code:** `com.metranos.trainradar.nativeapp`:
  - `live/`: a small protocol-buffers reader and the four GTFS-RT messages
    used (`Proto.kt`, `GtfsRt.kt`), Renfe's label parsing and the delay
    classes as the engine has them (`Renfe.kt`, matching
    `crates/engine/src/renfe.rs` and `crates/proto`), the join of positions
    and delays into trains (`LiveTrains.kt`), `status.json` (`FeedStatus.kt`)
    and the polling (`LiveFeed.kt`): the bucket over HTTPS, or the files
    bundled in the APK for the test build.
  - `ui/`: `NativeMapActivity` (not exported: only the app opens it), its
    view model and the Compose screen: Google's map with a marker per
    train in the map's delay colours, a bar with the count and the last
    update, a tap shows the train's number, line and delay. Without a Maps
    key or Play services the screen shows the same trains as a list.
- **The switch:** More → "Native app (preview)", off by default, offered
  where Google's map is (`googleMapOffered`); on, "Open the native map"
  calls `TrainRadar.openNativeMap({ live, lang })`.
- **Tests:** JVM unit tests for the protobuf reader, the GTFS-RT decoding,
  the labels, the delay classes, the join and `status.json`
  (`./gradlew :app:testDebugUnitTest`); an emulator test that opens the
  native screen on the test build's bundled feeds and waits for trains;
  the existing smoke test unchanged.
- **Not yet:** trains jump every 30 s (no engine), no destinations or
  route names (no timetable), Spain only.

## Step N1 (the engine)

- **Engine:** as above.
- **Data:** `nativeapp/engine/RefData.kt` ports `web/js/data.js`: the
  manifest, the newer of the bundled copy (assets/public/`data/…`) and the
  site's (`remoteDataBase`), then stations, the national regions, the
  timetable-only ones and every other region (small ones first, in the
  background; the browser waits for the map to come near a núcleo), each
  with its time zone and track. The site's pre-gzipped files are
  ungzipped; the manifest's file names can't be paths.
- **Feeds:** `EngineFeeds.kt` ports `web/js/feeds.js`: `status.json` every
  10 s, each changed feed at its own URL, `fixes.tsv` once a minute; without
  `status.json`, each feed at its own interval (30 s at least). Only while the
  screen is visible.
- **Screen:** follows the country the app shows (the web app passes its
  bases, centre and zoom; the screen accepts only https bases and bundled
  directories). The engine's positions every second, so trains move along
  their track between fixes; a tap opens a card from `trainJson`. Where the
  engine's library can't load (an ABI not built), Spain's GPS fixes as in N0.
- **Tests:** JVM tests of the manifest, the load order, the newer-copy
  choice, the feeds' polling, the arguments, positions and the card;
  `cargo test` of `engine-ffi`; the emulator test now runs the engine on the
  test build's demo data.
- **Not yet:** lines, stations and labels (N2); a WebView-side "open this
  train natively"; positions as a byte array rather than a list (fine at
  a few thousand trains a second).

## Step N2 (the map's layers)

- **Drawing:** Google's `MapView` with #255's renderers over it
  (`SceneMapView`): lines into tiles (`SceneTiles`), points on a canvas
  (`SceneOverlay`), in one `FrameLayout` so the canvas passes touches to the
  map. `maps-compose` is gone: a Compose view over the map would have taken
  its touches.
- **Layers** (`NativeScene`, styled as `web/js/map.js`): the rail network by
  kind of track with casings (out-of-use track faded), Cercanías lines in
  their colours (dashed orange under a notice), stations by service (long
  distance from zoom 6, all from 9, names from 8 or 11), and the trains as
  the web draws them: a disc in the delay's colour with a white rim, a white
  heading arrow from zoom 9, a dark label chip ("C5 · +3") from 11. Trains
  glide between updates (by the engine's keys). Icons are exact
  signed-distance fields (`NativeIcons`). "Train and line size" comes from
  the web app.
- **Layers menu:** track, lines, stations, satellite (Google's imagery with
  labels), kept on the phone.
- **Engine:** `replay_frame_json` (each train's key, label parts, position,
  heading), `lines_geojson`, `track_geojson` exported; the rail network file
  is now loaded (the track is drawn from it).
- **Rings:** a red ring round a train stopped between stations (thinner
  when only likely), a blue one round the selected train.
- **The layer matrix** (`LayerMatrix`, a port of `web/js/layermatrix.js` with
  its tests): a row per kind of service (the UK: National Rail, Overground,
  Elizabeth line, Underground, DLR, Trams), a box each for its lines,
  stations and trains, applied as `main.js` applies it; the stopped and
  timetable-only trains' switches; satellite. Kept on the phone in the web's
  format.
- **My location** (the button in the bar): Android's permission asked when
  first tapped; the fused provider read only while the screen is visible
  and the button on; a blue dot in a circle of its accuracy. The fixes go
  to the engine on the phone only (nothing is sent or stored), for **near
  you** (the 3 nearest stations within 30 km; a tap moves the map there) and
  **"Am I on this train?"** (the engine's onboard match, the web's
  sentences; a match opens the train).
- **Not done:** rail lines have no labels on the web map either, so none
  here.

## Step N2: the app's own map (OpenStreetMap)

The maintainer's decision of 10 December 2026: the native app has two
maps, Google's by default and the app's own, and that is the one choice
of map it offers.

- **`OsmMapView`**: OpenStreetMap's data drawn by MapLibre Native
  (`org.maplibre.gl:android-sdk-opengl`), with the style the website uses
  (OpenFreeMap's Positron: free vector tiles, no key). It shows:
  - where Google's map can't be shown (no Google Play services, as on
    some phones sold in Asia, or a build with no Maps key);
  - when the phone is offline as the screen opens (Google's map can't be
    counted on without a connection);
  - when chosen in Layers ("OpenStreetMap map"; kept in the native
    preferences as `osm`).
- **The same layers on both.** `SceneMap` is what the screens ask of a
  map; `SceneMapView` (Google's) and `OsmMapView` are the two under it.
  The canvas (`SceneOverlay`) asks a `SceneCamera` for the zoom and where
  a screen point is, which either map gives. The lines' tiles are the
  ones `SceneTiles` draws (`SceneTiles.render`): Google's map takes them
  as tile overlays; over MapLibre, which has no such overlays,
  `SceneTileView` keeps them and lays them where the projection puts
  their corners.
- **Offline.** The app's own lines, stations and trains need no
  connection (bundled or downloaded data). The background comes from what
  MapLibre kept of earlier visits; with nothing kept, a plain background.
  A country's background is not downloaded ahead yet.
- **Cost.** MapLibre's library is about 13 MB per ABI unpacked
  (`libmaplibre.so`), so a phone's download grows by several megabytes.
- **Privacy.** MapLibre sends only the requests for the style and its
  tiles (to OpenFreeMap); no telemetry, no location layer. The manifest
  gains `ACCESS_NETWORK_STATE` (to know the phone is offline).
- **Not yet:** satellite imagery on this map; a country's background
  downloaded for offline use; changing map while the screen is open when
  the connection comes or goes (it is chosen as the screen opens).

## Step N3 (search, sheets, boards)

- **Search** (the bar's magnifier; `web/main.js` renderSearch): trains on
  the map by number, line or trip (the engine's `search_json`), then
  places: stations everywhere and, in Spain, cities, provinces and
  communities (`search/Places.kt`, a port of `web/js/places.js` with its
  tests and a check that its lists stay the web's). A train flies the map
  to it and opens its sheet; a station opens its board; a city or a
  province fits the map to it.
- **The train sheet** (`sheetui.js` trainSheet): line badge in its
  colour, number and destination, the delay pill, where it runs (its
  Cercanías network, or its ends and times), platform, how fresh the
  position is; cancelled, timetable-only and stopped notes; the stop
  timeline (the last stop passed, "Now: between …", the next five, each
  with its expected delay; all on request); the trains ahead and behind
  (a tap opens them); more details (delay and its source, speed, the
  track); where the data comes from with the operator's live page;
  Follow (the map keeps the train in the middle) and Share (Android's
  share sheet with the site's link).
- **The station board** (`sheetui.js` stationSheet, `board.js`): the
  lines calling, the Cercanías network and the distance from the user
  (when My location is on); departures for the next 3 hours (the first
  12, then the day's long-distance trains, as the web keeps them) and
  trains on their way (90 minutes). A departure opens its train while it
  is on the map; stations on the map are tappable; a stop in a train's
  timeline opens its station; "Back to …" returns, as on the web.
- **Engine:** `trip_json`, `profile_json`, `station_board_json`,
  `station_arrivals_json` and `approaching_json` exported.
- **Texts:** the web's, all 21 languages (see Languages).
- **Next in N3:** plan ahead (a date and time on a board, a train on
  another day: the web's second, timetable-only engine). Left for later
  steps: favourites and commutes on the sheets (N4, N5), the delay
  history (N5), travellers' reports and step-free stations (the UK, N7),
  the height profile (it needs the Copernicus notice beside it).

## Step N4: networks (country switch, areas, overview)

- **Country picker** (`nativeapp/country/`; brand step 6): the bar's
  country button opens it, full-screen Radar Blue with LIST / MAP. LIST:
  a row per country with its Radi (`radi_country_<code>`), the current one
  first, the others A–Z in the app's language (`main.js` countryChoices);
  the current one opens its areas: "All of …", the manifest's regions
  (`country.js` areasOf), where those are fewer than two the regions of
  `areas.json` that have stations (withPlaces), and Spain's communities
  and provinces, with a search over eight. MAP: Google's map with every
  country; a tap shows its figures from `data/world.json` (trains running
  by timetable, lines, stations) and "Go to …".
- **Switching** stores the country under the web's key (`country`) in
  Capacitor Preferences' file and opens the native map again with that
  country's arguments, `country.js` applyCountry ported
  (`CountryRoots.argsFor`) on the bases the web app sends before applying
  its own (`roots`). The WebView app reads Preferences' country when it
  starts and when it comes back to the front, and writes it when it
  switches, so both apps show the same country. An area is remembered per
  country (`area-<code>`) and the map starts there next time.
- **Not yet:** Radi with the globe in the header (Radi waving meanwhile);
  the overview's live counts (`world/live.json`); the WebView reading the
  native app's area.

## Step N4: favourites

- **Favourites** (`nativeapp/favs/`; `web/js/favourites.js` ported, with
  the parsing `more/Backup.kt` already had): a star on a train's and a
  station's sheet ("☆ Save" / "★ Saved"), which pops and gives a haptic
  tick when saved (brand step 8). The list is the WebView app's own, in
  the same place and format (Capacitor Preferences: `favourites` for
  Spain, `favourites-<country>` elsewhere), so both apps and the widgets
  agree; the widgets are refreshed after a change, and the list is read
  again on coming back to the screen. Free: two; Pro lifts the limit.
  The empty search lists them under its tiles, stations first: a station
  opens its sheet, a train is searched for.
- **Saved bus stops** (the UK): a star on a stop's sheet; the saved stops
  are listed under the empty bus search. They are kept where the WebView
  app keeps its copy for the bus stop widget (Capacitor Preferences,
  `bus-stop-favs`, the web's fields), and the widgets are refreshed. The
  native app marks the copy as its own (`bus-stop-favs-by`: "native"),
  and the WebView app then takes it at start and on resume
  (`syncBusStopFavs`) and marks it "web", as it does on its own saves; a
  copy the WebView app wrote itself is never read back.
- **Not yet:** reordering, the favourites pager, home-screen shortcuts,
  saved bus routes, Radi's "yay" on the first favourite.

## Step N4: deep links

- **Links** (`NativeMapArgs.open`, `EngineMapViewModel.openLink`): with
  the native preview on, a train's or a station's link
  (`trainradar://train/…`, `trainradar://station/…`, the site's `?train=`
  and `?station=`, the widgets' and shortcuts' links) opens on the native
  map. The WebView app still receives the link and parses it
  (`native.js` parseLink, unchanged); its `openLink` then opens the
  native map with the target as `open` ("train:03020", "station:18000"),
  since only it knows the data addresses the native map needs. The
  native map opens the station's sheet, or the train's once the trains
  are in (looked for every half second for 20 s, as the web waits). With
  the preview off nothing changes.
- **Not yet:** the last view restored natively; the native app's own
  launcher entry, icon and splash (brand steps 2 and 3), which need the
  native map to start without the WebView.

## Step N5: commutes

- **Commutes** (`nativeapp/commute/`, Pro): `web/js/commutes.js` ported
  (`Commutes`: parse, serialise, origin, destination, select, swap,
  remove), the same text in the same place (Capacitor Preferences,
  `commute` for Spain, `commute-<country>` elsewhere), byte for byte, so
  both apps, the shortcuts and the alerts agree. A journey saved with a
  commute by the WebView app (its exact trains, days and alerts) is kept
  as it was read; the native app doesn't change it yet.
- **On a station's sheet:** "I leave from here" and "I go here" (✓ Origin
  / ✓ Destination for the commute in use), and what there is to say
  (the origin chosen, the list full, Pro needed).
- **Under the search:** the saved commutes; a tap opens the planner
  between a commute's ends (its next trains, with live delays). Swap and
  Delete for the one in use.
- The stored text is read again before each change here. The WebView app
  now reads its commutes again when it comes back (`loadCommutes` on
  resume), as it does its favourites, so a commute saved natively isn't
  missed and then written over.
- **Not yet:** the app opening on the commute in use's next trains; a
  journey's exact trains saved or edited natively ("Save to my
  commutes"); the Commute row in More; "only my commutes" in Delays and
  Notices.
## Step N5: delay alerts' switch

- **`NativeAlerts`**: what `main.js` setAlerts does through the plugin.
  The setting is the WebView app's (`alert-config` in Capacitor
  Preferences: `enabled`, `lang`, `liveBase`, `minor`, `major`, the same
  text), and the 15-minute check is the same unique work
  (`AlertsWorker`, native since C5c).
- **More's "Delay alerts" row** (`alerts-btn`, after Pro): a switch with
  Pro, "Pro" without (it opens the Pro screen). Turning it on asks for
  the notification permission first on Android 13 and later; refused, it
  stays off and says so. Offered where the build has a live bucket.
- The WebView app reads the switch again when it comes back
  (`loadAlertsOn` on resume).
- **Not yet:** the alerts while the app is open (the WebView app checks
  the live engine every minute; natively only the background check runs).
## Step N4: the native app's own start

- **`NativeStart`** (`nativeapp/start/`): the native map's arguments
  without the web page. Until now only the page knew the build's
  addresses and handed them over. They are read from the same file the
  page reads, `public/js/config.js` in the bundle (the values
  `tools/build-web.sh` writes: `liveBase`, `rtBase`, `dataBase`,
  `remoteDataBase`, `busBase`, `reportsBase`, `siteUrl`, `countries`,
  `hiddenCountries`), then pointed at the country as `CountryRoots.argsFor`
  does for the picker. The country, language and train size are the ones
  both apps share (Capacitor Preferences: `country`, `web-settings`);
  with no country yet, the phone's if offered, else Spain.
- **Opening on the native map.** With "Native app (preview)" on,
  `MainActivity` starts the native map as it is created, when the app was
  started from its icon (not from a link or a widget, and not when the
  screen is rebuilt). The page still loads underneath: Back returns to
  it, and the widgets, links and the features not yet native keep
  working. With the preview off (the default) nothing changes.
- **Not yet:** a start with no WebView at all (the native app's own
  launcher entry, icon and splash, brand steps 2 and 3); the last view
  restored.

## Native all the time (no switch)

The maintainer's decision of 10 December 2026: "I don't want to have a
toggle. I only want the app to be native." From this step the Android app
**is** the native one:

- **It opens on the native map**, always (`MainActivity.openNativeFirst`
  no longer asks the preview's switch). There the bar has no arrow back,
  its title is "TrainRadar", and Back leaves the app.
- **The switch is gone** from both More sheets ("Native app (preview)").
  The stored `native-preview` value is no longer read.
- **The WebView app is the "classic app"**: the native More sheet's
  "Classic app" row (`more-classic`, text `moreClassic` in every
  language) brings it to the front, for what isn't native yet (below).
  Its own More keeps "Open the native map". The page still loads under
  the native map at start: the widgets, the shortcuts and the links go
  through it, and a train's or a station's link then opens natively.
- **Tests** of the WebView app start it with the `classic` extra.

Still only in the classic app when this was written: logging a trip
("I'm on this train"), a journey's exact trains saved with a commute,
saved bus routes, the delay history, the replay and the notices history
(Spain), sending a traveller's report's "Delete my reports", the image
card, and Google's map in the WebView.

## Step N6: the rail journey planner

- **Origin → destination** (`nativeapp/route/`; `web/js/route.js`,
  `main.js` renderRoute and `sheetui.js` journeyResults ported): a sheet
  with From and To (a station anywhere; in Spain a city too, which stands
  for its main stations, long-distance ones first, at most 10), a swap
  button and suggestions from two letters. Both chosen, the engine's
  `journeysJson` (exported by `crates/engine-ffi`) answers with up to 10
  journeys in the next 6 hours, direct or with up to 3 changes, with the
  live delays; each opens into its trains, changes (with the minutes left;
  under 5 is "at risk") and walks. A train on the map opens its sheet.
  The search runs again each minute while the sheet is open, and the
  journey the user opened stays open.
- **Dates:** the same date field as the station sheet; a date asks the
  plan-ahead engine (by timetable) with the plan loaded for both ends.
- **Ways in:** the search panel's "A → B" tile, and "Trains to…" on a
  station sheet (from that station).
- **Not yet:** saving a journey (it is a commute: N5), bus links between
  stations and mixed journeys (the UK, N7).

## Step N7: UK buses

Built in parts; the first is the map's Buses mode.

- **Buses mode** (`nativeapp/buses/`; `web/js/buses.js` and `main.js`
  loadBuses ported): in the UK, where the web app has a buses Worker (it
  passes `CONFIG.busBase` as the argument `bus`), a Trains / Buses switch
  over the map. In Buses mode the trains give way to the live buses of the
  zoom-11 tiles under the view (asked again every 15 s while the screen is
  visible), their routes' lines and, from zoom 15, the stops (the weekly
  lines tiles, once each). Below zoom 12 it says "Zoom in to see buses".
  The choice is remembered (`map-mode`).
- **A bus's card:** route, operator, heading and the age of its position;
  "Only route N" / "Also route N" picks up to four routes, each in its own
  colour, with the others faint, shown from zoom 10; a chip takes one off.
- **A stop's sheet:** its routes, the next departures by the weekly
  timetable (the Worker's stop board) and the live buses of its routes on
  their way, nearest first.
- Only tile coordinates and stop ids are sent to the Worker, as on the web;
  nothing about the user.
- **A bus's trip:** the card finds the trip the bus names, or (most of
  London's name none the timetable knows) the trip of its route leaving
  the stops near it about now that best fits where it is, said as a guess.
  It shows how late the bus is and its next stops with estimated times
  (`buses.js` tripProgress, guessTrip).
- **London's stops:** TfL's predicted arrivals, marked live, with the
  timetable where TfL says nothing (`withArrivals`).
- **Bus search:** in Buses mode the bar's search asks the Worker for stops
  by name and routes by number; the map's centre goes to a tenth of a
  degree only. A stop opens its sheet; a route is chosen.
- **Bus journeys** (`BusJourneys.kt`; `web/js/busjourney.js` ported):
  "From here" and "To here" on a stop; the journeys between the two, with
  up to three changes in the next three hours, are worked out on the phone
  from the line tiles and the Worker's stop boards and trips.
- **Bus notices:** a bus's card and a stop's sheet list the diversions,
  closures and notices of their routes there (TfL's inside London, the
  Bus Open Data Service's elsewhere, each within its own distance), read
  from the Worker every five minutes in Buses mode (`routeNotices`).
- **Mixed journeys** (`nativeapp/mixed/`; `web/js/mixed.js` ported): in
  the UK, where there are buses, the journey planner's From and To also
  take a bus stop or a place by name (the Worker's search and places), and
  one search puts together the engine's journeys between stations
  (`journeysLinksJson`, `bridgesJson`, exported by `crates/engine-ffi`)
  and the bus planner's between stops: a walk at each end, a bus to or
  from the railway where no station is within a walk, a bus between two
  trains where the engine proposes one. Chips order the answers: fastest,
  fewest changes, least walking, bus only, rail only. Dates stay with the
  rail-only search.
- **Bike docks:** in the UK a "Bikes" chip beside Trains / Buses draws
  London's cycle hire docks from zoom 12 (green with bikes to take, grey
  without; the number from zoom 14.5), read from the live bucket's
  `bikes.json` every two minutes while on. A dock opens a card with its
  bikes, electric ones and free spaces, and TfL's credit.
- **Travellers' reports** (`nativeapp/reports/`; `web/js/reports.js` and
  `main.js` reportAction ported; docs/plan-crowd-reports.md), the UK:
  a train's sheet shows the counts once enough phones agree ("4 travellers
  report a delay"), with the trust line and "Not right?", read from the
  live bucket's `reports.json` every 30 s while the sheet is open. Where
  the web app has a reports backend (it passes `CONFIG.reportsBase` as
  `reports`), "Tell other travellers" sends one: the consent screen first
  (Google Play's prominent disclosure, nothing pre-chosen), then one
  location fix checked ON THE PHONE (on the train's track, or at one of
  its stations around its time) and dropped there. What is sent is the
  train, the kind, "train" or "station", two rough bands, the time, a
  random token that changes each month and a Play Integrity token whose
  nonce is the hash the backend rebuilds: byte for byte what the web
  sends (the tests' expected values were computed with the web's code).
  "Undo" for a minute. The consent and the token live in Capacitor
  Preferences, and the WebView app keeps its own in step with them
  (`reports.js` reconcileReports), so a phone has one consent and never
  counts twice. Not yet: the step-free question on London's stations,
  "Delete my reports" (still in the WebView app's settings).
- **"Go" mode** (`Mixed.journeyStep`, `tripForAlerts`; `NativeTrips`):
  "Start" on a mixed journey follows it by the clock ("Walk to…", "Board
  the 24 at…", "Get off at…", with the time and the minutes left, redrawn
  every 15 s) and starts the phone's get-off alerts: the same TripService
  the WebView app starts, called directly with the same journey
  description. Where "My location" isn't allowed yet it offers to turn it
  on and tries again. "Stop" ends both. The position stays on the phone.
- **Step-free** (`reports/StepFree.kt`; main.js loadStepFree, reports.js
  stepFreeState), London: a station's sheet says "Step-free access (lift
  or ramp), per TfL", "TfL lists no lift at this station", or what
  travellers agree, from the live bucket's `stepfree.json` and
  `stepfree-reports.json`; nothing where it isn't known (National Rail).
  The mixed search gains the "Step-free" chip: journeys whose stations
  aren't known to lack a lift and of which at least one is known to have
  one; buses and walks don't count against it. Read-only: the question
  "Street to platform without steps here?" (an answer sent to the reports
  backend) isn't built.
- **Not yet:** saved stops and routes (with favourites, N4), the step-free option (it needs the stations' access data), the coverage shade when zoomed out; mixed rail-and-bus journeys
  and "Go" mode; travellers' reports.

## Step N7: saved bus routes

- **The star on a bus's card** saves or forgets its route (with where the
  bus is, which is where the map goes for it), as the WebView app's
  `toggleBusRouteFav`. The saved routes show under the bus search while
  nothing is typed; a tap goes to one, only that route shown.
- **Shared the way the saved stops are.** The WebView app kept the routes
  in its own storage only. It now publishes them in Capacitor Preferences
  (`bus-route-favs`) at start and on each save, marked `web`
  (`bus-route-favs-by`); the native app marks what it writes `native`,
  and the WebView app then takes that list at start and on resume
  (`syncBusRouteFavs`, `buses.js` reconcileBusRouteFavs). **The native
  app offers the star only once that mark is there**, so its first save
  can't stand in for a list it never saw.

## Step N8: the long tail

- **Cab-ride videos** (`nativeapp/cab/`; `web/js/cabrides.js` ported): a
  station's sheet lists the videos filmed from the cab that pass it (three,
  then "N more"), each opening on YouTube at that station's moment; a
  train's sheet offers "Watch from the cab", a video of the stretch it is
  on, opened at about where it is (≈: an estimate). The country's
  `cabrides.json` is read the first time a sheet opens, the site's copy,
  else the bundled one. Nothing is asked of YouTube until a video is
  tapped. The layers sheet's "Videos from the cab" switch draws the
  stretches filmed on the map (`CabRides.stretches`: between consecutive
  filmed stations the app has, never a gap over 40 km).
- **Offline, first part** (`engine/CachedDataSource.kt`; `web/js/downloads.js`
  "opening a country keeps what was looked at"): the site's data is kept
  in the app's own storage as the native map reads it. The manifest is
  asked of the network each time and its last copy used when that fails;
  the other files are named by their content's hash, so a kept one is
  never asked for again, and a newer build drops the files it no longer
  names. Without a connection the map opens from what was kept, by
  timetable.
- **Downloads** (`nativeapp/downloads/`; `web/js/downloads.js` ported):
  More → Downloads lists the countries kept on the phone and the others.
  "Download" fetches all of a country's files (stations, network, each
  region's timetable and track) into the folder the map reads, the
  manifest last, so a download cut short leaves the old one working; a
  newer build fetches only what changed. Each kept country shows its size
  and the last day its timetables cover, or that they ran out. "Download
  on Wi-Fi only" (on by default) refuses on a metered connection. Without
  Pro one country is kept; with Pro any number. "Delete" removes its
  files. Plain downloads: nothing is sent anywhere.

## Brand and motion, step by step

The maintainer's decision of 9 December 2026: the native app takes the
brand and motion of `docs/design/brand/PROMPT_BRAND_MOTION.md` (its brand
rules, motion tokens and acceptance criteria), with the design canvas
"TrainRadar UI review & redesign", page Brand, as the visual reference.
Each brand step is built with the native screen it belongs to, not as a
pass afterwards. Everything stays behind "Native app (preview)": the
WebView app, the default, keeps its look, and so do its launcher icon and
splash.

| Brand step (prompt) | Goes with | What, in short |
|---|---|---|
| 0 Brand kit | its own PR, after N3 | `docs/design/brand/svg/*.svg` as VectorDrawables (`radi_<state>_<blue\|light>`, `radi_country_<code>`), the group ids kept as `<group android:name>` for animation; a converter beside the app and a test that the drawables match the SVGs |
| 1 Theme | the same PR | colours, Nunito (display) and Inter (UI, tabular figures), `ui/theme/Motion.kt` with the tokens and "Remove animations" (≤ 80 ms fades, no loops); no screen changes |
| 4 Search | N3's last PR (plan ahead) | the field grows, the map dims, the Radar Blue mode tiles (Trains, Stations, Nearby now; Notices with N4, A → B with N6, Buses with N7), Recent rows, Radi with the magnifier on the empty query, results cross-faded |
| 7 Radi states, the map's | N3's last PR | loading over 1 s → pinging; offline or feed down → offline |
| 8 Ping on the selected train | N3's last PR | the selected live train's ring pings |
| 2 App icon, system splash | N4 (the native app's own entry) | the adaptive and themed icon and the SplashScreen API on the native app's launcher entry (an activity-alias behind the switch), not the WebView app's |
| 3 First-open continuation | N4 | the blue screen while data loads, revealing the map; a 220 ms fade on later launches; startup measured with Macrobenchmark before and after |
| 5 More sheet | N4 (More, settings) | the sheet, the blue header with Radi waving, the rows with stagger; the Pro card's shine and "Your year on the rails" come with N5 (Pro, My trips) |
| 6 Country picker | N4 (networks, country switch) | full-screen Radar Blue, Radi with the globe, LIST / MAP, a row per country with its Radi (all 26 have one: its flag and a landmark; `radi_hello_blue` for any country added later) |
| 7 Radi states, the rest | with their screens | on time: N4's delays-now list; yay: first favourite (N4), Pro unlocked and a trip on time (N5); late: My trips' late month (N5), the delay alert's large icon (N8) |
| 8 Micro-interactions, the rest | with their screens | favourite star pop, burst and haptic tick (N4); pull to refresh as a radar sweep (N4's lists); Trains/Buses toggle (N7) |
| 9 Play Store screenshots | after N8 | only once the native app replaces the WebView one |

Brand steps 4, 7 (the map's) and 8 (the ping) are built with plan ahead. Two parts wait:
the search's Recent rows come with favourites (N4, which stores them), and Radi's
magnifier with its drawing, which the brand kit doesn't have yet (the empty search shows
`radi_hello_blue` meanwhile).

Each step's PR also carries the acceptance checks that apply to it: no
loops and transitions ≤ 80 ms with "Remove animations"; no jank frames
(JankStats) in its transitions; TalkBack (illustrations decorative unless
they are a state's only content); light and dark (blue screens stay Radar
Blue; white-ground states use the `_light` drawings on `#0F172A` cards with
white ink); screenshot tests for Search, More, the country picker and each
Radi state as they arrive (the screenshot test setup comes with the first,
Search).

## Testing

- **Pure logic in Kotlin** (feeds, rules, view-model state) is kept free of
  Android classes and tested on the JVM, as `MapMath` and `Scene` are. The
  web's `*.test.mjs` files (about 35: alerts, commutes, trips, entitlement,
  reports, buses, journeys, replay…) are the specification: each ported
  module ports its cases.
- **The engine:** `cargo test` as now; plus a JVM test of `engine-ffi` on
  the host (UniFFI builds for the host too) and an emulator test that
  loads the demo data and checks `positions()`.
- **Screens:** Compose UI tests on the emulator against the test build's
  demo data and fixture feeds (`.github/workflows/android.yml` already
  builds them), one per step; the WebView smoke test stays until the
  WebView goes.
- **Screenshots:** the store captures are taken from the native app once
  it is the default.

## Risks

- **Two apps to keep in step.** The website keeps getting features; each
  one now has to be built twice. Mitigation: the engine and its JSON stay
  shared, logic is ported with its tests, and a feature added to the web
  during the migration goes on the inventory above.
- **Phones without Google Play services** (Huawei, some de-Googled phones)
  can't show Google's map. Today they keep the MapLibre WebView app. Either
  the WebView build stays for them (two Android apps to maintain), or the
  native app gets MapLibre Native as its second map. To be decided before
  N8; until then the WebView stays in the APK.
- **APK size:** Compose and maps-compose add about 2–3 MB after R8, the
  engine 1–2 MB per ABI (one ABI per phone from the Play bundle); the
  WebView app's `www/` (about 5 MB) leaves at the end.
- **The build:** Rust for Android in CI (the NDK, three targets) adds
  minutes; cached like the wasm build.
- **Offline maps:** none with Google's map (as decided in
  `docs/plan-google-map.md`).
- **Privacy:** unchanged from #255: Google receives the map areas viewed,
  not the position. The native screens send nothing new anywhere.
- **Effort:** the inventory adds up to several months of steps; the switch
  means each step ships to testers on its own, and the WebView app stays
  complete until the end.

## Rules that still apply (AGENTS.md)

No secrets in the repository (the Maps key stays in `local.properties` or
the build's environment); location never leaves the phone; Google's map
display only (no Places, Directions, Geocoding or Roads); the website keeps
its CSP and `textContent`; conventional commits and the PR template; no
merge or release without the maintainer.

## Step N5: My trips, shown

- **`MyTrips`** (`nativeapp/trips/`): the parts of `web/js/trips.js` that
  show a trip: the delay counted (at arrival, else the last seen), the
  months (trips, late, average), a claim's text and the CSV, with their
  tests. The log is the WebView app's (`trips`, read with `Trips.parse`).
- **More's "My trips" row** (`trips-btn`, after Pro; "Pro" without it):
  the months, the trips newest first, "Claim" (the facts to share, and
  Renfe's page), "Delete trip" and "Export CSV" (through Android's share
  sheet). A delete reads the stored log again first.
- **Not yet:** logging a trip natively ("I'm on this train", and by
  itself when "Am I on this train?" is sure), the arrival filled in from
  the history server, the image card, "Delete all".

## Native only: where it stands (11 December 2026)

The maintainer's decision of 10 and 11 December 2026: the Android app is
the native one for everybody, with no switch and no "Classic app" row. The
sections above were written step by step and their "Not yet" lists are
older than this one; this section is the current state.

**Merged since those sections** (each PR's body has the detail):

- The app opens on the native map from its icon, from the icon tapped
  again, and from any start that carries no link; no screen opens the
  WebView page (#310).
- A train's, a station's and a bus stop's links open the native map
  directly, in the link's country (#308). A commute's and a saved bus
  route's shortcuts too (#316, open when this was written).
- The app's own map draws with MapLibre's OpenGL ES build, and is not
  created on a phone without OpenGL ES 3.0 (#294, #310).
- Trips: "I'm on this train", "Delete all", arrivals missed while the app
  was closed (from the history server, Pro), the image card (#310, #311,
  #312).
- Commutes: a journey saved with one from either planner, and its days,
  reminder and alerts edited; "Remove these trains" (#310, #312).
- Saved bus routes, shared with the WebView app's list (#310).
- The delay history (Spain), and the line's 7-day box on a train (#310,
  #316).
- The notices history and the replay (Spain, Pro), from the recorder's
  files next to the live feeds (#313).
- Travellers' reports in the settings: on or off, and "Delete my reports"
  (#311).
- More's Widget row (#310).

**Still the WebView app's, or missing:**

- The page still loads under the native map at start (the activity is
  Capacitor's): it polls the feeds unseen. A start with no WebView at all
  needs the native activity as the launcher entry, with the app's icon and
  splash (brand steps 2 and 3), and the widgets' and alerts' intents
  pointed at it.
- Today's live state of a saved journey's trains (delays, a change at
  risk) in the commute's block.
- A trip logged by itself when "Am I on this train?" is sure.
- "Only my commutes" in Delays and Notices; the app opening on the
  commute's next trains.
- The alerts while the app is open (the background check runs natively).
- A train found by number that isn't on the map (its history, from the
  search).
- The train and station widgets list Spain's favourites only, as before.
- Satellite on the app's own map, and an offline basemap.
- The parity and accessibility pass (step N8), the Play listing's
  screenshots, and then removing the WebView app's code.

**Testing as it is now:** the JVM tests; the device tests on CI's
emulator (Pixel 6, API 34), again at 360 dp, with large text and on a
tablet (their own step since #314), and on Android 8; one real phone
(Galaxy S21, Android 15). Not yet on a real phone without Google's
services, nor on a fresh install.

## A start with no WebView page (plan, 11 December 2026)

Until now `MainActivity` was Capacitor's `BridgeActivity`: every start
loaded the whole web page under the native map, which then polled the
feeds unseen. This step keeps the page out of a normal start.

**The shape**

- `MainActivity` keeps its name, its launcher entry and its link filters
  (so the home-screen icon, the pinned shortcuts, the widgets' and the
  alerts' intents all still resolve), but becomes a small plain activity:
  it works out what was asked for, starts the native map and finishes.
  Tapped again while the app is open, it leaves the app as it is.
- The native map has its own task (`taskAffinity`): the entry starts it
  there. For the icon, Android brings that task forward untouched when it
  exists; for a link, the entry clears it and the map opens on the link's
  target, also when the same link is tapped twice. (With one shared task
  Android only brought the app forward for a repeated link.)
- The page moves to `ClassicActivity` (the same `BridgeActivity`, not
  exported, no filters). It opens only when the native map can't (no
  build config in the bundle, an error) and in the WebView app's tests.

**What the page did at every start, and who does it now**

| The page | Now |
|---|---|
| Wrote `widget-config` (language, history and bus addresses) for the widgets and the background check | `NativeStartup`, at the native map's start |
| Kept `alert-config`'s language current | `NativeStartup`, when the alerts are on |
| Asked Play for the Pro entitlement (the web's billing plugin) | The native billing (`Pro.billing`), on every resume of the map |
| Checked Play for an app update | `InAppUpdates`, now owned by the native map |
| Published its saved bus stops and routes for the native app | Nothing: see the risk below |
| Handed links to the native map | `MainActivity` itself (`NativeStart.link`, since #308 and #316) |

**Risks, and what was decided**

- **Saved bus routes from before v3.10.0.** The WebView app kept them in
  its own storage and has published them to the shared preferences at
  each start since v3.10.0. Someone who updates straight from an older
  version to this one, without ever opening v3.10.0, will not see their
  saved bus routes in the native app: they are not deleted, but nothing
  reads them any more. Saved bus *stops* were always in the shared
  preferences and are unaffected. Accepted, with v3.10.0 released first.
- **The launcher entry.** Unchanged on purpose: same component, same
  filters. Nothing on a home screen should move.
- **The splash.** The launcher activity keeps the launch theme; it
  finishes at once, so the splash shows until the native map draws.

**Then:** the WebView app's code, its assets and Capacitor can go once
nobody needs the fallback; the widgets' and alerts' intents can point at
the native map directly; the Play listing's screenshots.

## Removing the WebView app's code (plan, 11 December 2026)

Since "A start with no WebView page" nothing opens the page in normal
use. This is what removing it takes, in the order that keeps every step
shippable. Nothing here is started.

**What the native app still takes from the web bundle and Capacitor**

- `assets/public/js/config.js`: the build's addresses (`NativeStart`).
- `assets/public/data/…`: Spain's reference data bundled in the APK
  (`DataSources`), `public/areas.json` (the country picker) and, in test
  builds, `public/rt/` (the bundled feeds).
- `assets/texts/<lang>.json`: made from `web/js/i18n*.js` by Gradle
  (`i18n/texts.mjs`). The web's texts stay the one source.
- The preferences file is named `CapacitorStorage`. It is a plain
  `SharedPreferences` file: the name must stay, or every user's
  favourites, commutes, trips and Pro state are lost.
- Java the widgets and the native screens call that lives beside the
  plugin: `TrainRadarPlugin.shortcut` / `ourLink` / `WORK`, `Notifier`,
  `AlertsWorker`, `WidgetStore`, `InAppUpdates`.
- Capacitor's manifest declares the `FileProvider` the trip card uses.

**Steps**

1. **Stand-alone assets.** A Gradle task copies `config.js`, `data/`,
   `areas.json` (and the test feeds) into the native app's own assets
   folder from `web/`, so the APK no longer needs `npx cap sync` to
   have them. The native readers change one path constant each.
2. **Cut the plugin's helpers loose.** Move `shortcut`, `ourLink` and
   `WORK` out of `TrainRadarPlugin` into a plain class; declare the
   `FileProvider` in the app's own manifest.
3. **Remove the fallback.** Delete `ClassicActivity`, `MainActivity`'s
   `classic` branch, `TrainRadarPlugin`, `NativeMapPlugin`,
   `AppSmokeTest` and the page's emulator smoke test in CI. When the
   native map can't open, a plain screen says so instead of the page.
   This is the step with no way back: it should follow a release of the
   start with no page that testers have used for a while.
4. **Remove Capacitor and Cordova.** The `capacitor-android` and
   `capacitor-cordova-android-plugins` projects, `app/package.json`'s
   plugins (Preferences, Filesystem, Share, Splash, Status bar, the
   purchase plugin), `capacitor.config`, the web bundle in
   `assets/public` (the whole site: the APK shrinks by its size), and
   `tools/build-app.sh`'s sync. The splash becomes the launch theme's
   own (`core-splashscreen`), with the brand's icon (brand steps 2, 3).
5. **Point the intents at the native map.** The widgets', the alerts'
   and the shortcuts' intents can keep going through `MainActivity`
   (it is small); nothing forces this step.

**What must not change:** the application id, the launcher component's
name, the preferences file's name and keys, the Play products, the
widgets' classes (a renamed widget provider disappears from home
screens).

**Each step is its own PR**, with the release build installed on a phone
before it merges: steps 3 and 4 change what the store bundle contains.
