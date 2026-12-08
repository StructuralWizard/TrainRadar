# A native Android app

The maintainer's decision of 8 December 2026: the Android app becomes a
native app (Kotlin, Jetpack Compose, Google's map), with every feature it
has today, migrated screen by screen. This replaces the conclusion of
`docs/plan-google-map.md` ("a fully native app is not the plan"): the
Google map trial (#255) showed the map itself is smooth natively, and the
rest of the app is now to follow it.

The website stays as it is: `web/` keeps MapLibre, the wasm engine and
every feature. Only the Android app changes.

**Status:** step N0 (this document and a first native screen behind an
off-by-default switch). The maintainer reads this plan before the later
steps are built.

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
- **The map is the base of every screen:** the Google Maps SDK through
  `maps-compose`, with the bottom sheets (train, station, journey, buses) as
  Compose sheets over it, as the web app's peek / half / full sheets.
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
bindings over JNI) rather than hand-written JNI:

- A new crate `crates/engine-ffi` wraps the engine's public modules
  (`Network`, `Live`, the `SourceAdapter`s, `journeys`, `onboard`) in a
  UniFFI object with the same methods as the wasm `Engine` and the **same
  JSON strings out**, so the web's parsing and its `*.test.mjs` cases carry
  over as the specification of the Kotlin side.
- `lib.rs`'s wasm facade can't be reused as it is: its fields are private,
  and its errors are `JsError`, which panics outside wasm (and the release
  profile aborts on panic). Either the facade's internals move to a plain
  Rust `Engine` that both `lib.rs` (wasm) and `engine-ffi` (UniFFI) wrap,
  or `lib.rs` gets `cfg_attr(target_arch = "wasm32", wasm_bindgen)` and a
  native error type. The first is cleaner and keeps the wasm build
  byte-for-byte the same; it is the plan.
- Built with `cargo-ndk` for `arm64-v8a`, `armeabi-v7a` and `x86_64` (the
  emulator), into `app/android/app/src/main/jniLibs/` at build time (never
  committed); about 1–2 MB per ABI with the release profile's `opt-level =
  "s"` and LTO; the Play bundle ships each phone only its own ABI.
- `rust-toolchain.toml` gains the Android targets; CI installs the NDK
  (preinstalled on GitHub's runners) and `cargo-ndk`.
- The engine needs threads only in Kotlin: it is called from one
  single-threaded dispatcher (it isn't `Sync`), off the main thread.

Until N1 lands, the native screen draws the feed's own GPS fixes (step N0
below), which needs no engine.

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
  each). A small generator (Node, run by Gradle before `preBuild`) turns
  them into `res/values-<lang>/strings.xml`, converting `{name}`
  placeholders to `%1$s` and dropping the few HTML-bearing keys (the
  attributions get their own native text). The generated files are build
  output, not committed. The generator lives beside the app
  (`app/android/i18n/`), so `tools/` is untouched.
- The language chosen in the app becomes Android's per-app language
  (`AppCompatDelegate.setApplicationLocales`), so the widgets, notifications
  and system dialogs follow it. `Tr`/`TrTable` stay for the Java parts until
  those read the generated resources too.
- Step N0's handful of texts use `Tr.pick` (Spanish, English, Portuguese,
  Japanese; English for the others), like the notifications.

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
  while the two coexist, and the widgets and workers don't change. Settings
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

## Step N0 (this PR)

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
