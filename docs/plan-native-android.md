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
off-by-default switch) and N1 (the engine on Android, every country's
trains) built. The maintainer reads this plan before the later steps are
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
