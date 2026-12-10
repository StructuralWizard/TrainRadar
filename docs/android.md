# Android app (phase C4)

TrainRadar for Android is the web app (`web/`) inside a [Capacitor](https://capacitorjs.com)
shell (`app/`). The engine, the map and the reference data ship inside the APK, so the
map opens without downloading them; live feeds come from the central bucket
(`live.<domain>`), history from the API (`api.<domain>`).

The timetables cover yesterday + 7 days, so the copy in the APK runs out about a
week after the build (station boards go empty). The app therefore also reads the
site's `data/` (`REMOTE_DATA`, set by `tools/build-app.sh` from `SITE`): when the
app starts it uses whichever manifest is newer, and every 30 minutes, or when it comes
back to the foreground, it reloads what changed (`RefData.refresh`). Offline, it starts on
its own copy. The site serves `data/*` with `Access-Control-Allow-Origin: *`
(`web/_headers`) for this. A browser tab left open does the same refresh.

- **App id:** `com.metranos.trainradar` (permanent once published). Min Android 8.0
  (SDK 26), target SDK 36.
- **Build flag:** `TARGET=android tools/build-web.sh` sets `CONFIG.platform = "android"`
  in the bundle: no "Invítame a un café" link, no service worker, no "get the app"
  banner.
- **Free edition:** everything the web has, train details included (track facts,
  gradient and height profile, the trains ahead and behind, oncoming trains). Plus up to **2 favourites** (trains or stations, ★ in the header),
  sharing a train or station, the Android back button (closes the open panel or popup,
  then leaves the app) and links `trainradar://train/<number>`,
  `trainradar://station/<stop id>`.
- **Location:** only while the app is open, only after "Use my location"; Android asks
  for permission then. It never leaves the phone.
- **Your data:** favourites live in Android's shared preferences, included in Android's
  own backup (Google Drive, `res/xml/data_extraction_rules.xml`); caches and the bundled
  data are left out.

## TrainRadar Pro and tips (phase C5)

- **Billing:** Google Play Billing through `cordova-plugin-purchase` (`web/js/billing.js`),
  with products from `CONFIG.products`: `pro_yearly` (the subscription sold; the first plan, `pro_monthly`, still unlocks
  Pro for whoever has it but is no longer offered) and the tips
  `tip_small`, `tip_medium`, `tip_large` (consumables, unlock nothing). No server, no
  accounts: Play is asked on the phone at start and on resume, and its answer is cached
  for 7 days offline (`web/js/entitlement.js`, which documents how Play's states map:
  grace period = Pro, cancelled = Pro until the paid period ends, on hold or expired =
  not Pro). "Restore purchases" asks Play again (a new phone, a reinstall).
- **Pro unlocks now:** unlimited favourites, delay alerts and the widget, My trips,
  the full history, commutes and Replay. The Pro screen
  lists what's coming as "coming in later versions", not as part of the purchase.
- **My trips (Pro, `web/js/trips.js`):** "🧳 I'm on this train" in a train popup, or
  "Am I on this train?" at high confidence, starts a trip. While the train is live the
  delay at each stop it reaches is kept; it ends at the last stop or 15 min after the
  train leaves the feed. Monthly figures (trips, late 5+ min, average delay); per trip a
  **claim summary** (facts only, with a link to Renfe's punctuality commitment page,
  never a statement about eligibility), an **image card** to share, and a **CSV**
  export. Only the train and its times are stored, never the location. Stored with
  Preferences (backed up by Android, included in the export file) as a versioned JSON
  document with a migration step (`parseTrips`); the plan's SQLite isn't needed at this
  size (a few hundred KB after years).
  If the app was closed when the train arrived, the trip ends with no arrival; the app
  then asks the history API (`/v1/history/train/<n>?days=4&today=1`, today's finished
  runs included, cached 5 min) at start, on resume and when My trips opens, at most
  every 10 min, and fills in the arrival, highest delay and missing stop delays from the
  recorded run (matched by scheduled arrival). It keeps trying for 3 days; a run not
  found a day after the trip is given up. The CSV has Spanish headings and `;` as
  separator in Spanish (what Excel expects there), English headings and `,` in English.
- **Replay (Pro, `web/js/replay.js`):** ⓘ → TrainRadar Pro y ajustes → ⏪ Moviola.
  Pick a day and a time (Madrid), play at ×1/×10/×60/×300, scrub through the day;
  trains move between the recorder's minute frames (`replay/<date>/<hour>.json.gz`,
  written by `backend/src/replay.js`) and are coloured by their delay then; tap one
  for its delay at that moment. Live drawing pauses meanwhile; "Volver al directo" or
  Back returns. Data from the first hour the recorder wrote (`replay/first.json`).
  ⏪ and ⏩ go 5 minutes back and forward. In phone dark mode the replay bar and the
  train's popup are dark too.
- **Notices history (Pro):** Avisos → «Histórico de avisos». Pick a day: the Renfe
  notices active that day (`notices/<date>.json`, written by `backend/src/notices.js`),
  with when each was seen active. «Avisos actuales» returns. Without Pro the button
  opens the Pro screen.
- **Commutes in Favoritos (Pro):** the usual commutes are listed first in Favoritos;
  tapping one opens its next trains. Without Pro, an offer at the end.
- **Pro sticker:** with Pro, a small «PRO» badge sits next to the map chips; it opens
  the Pro screen.
- **Delay alerts (Pro):** ⓘ → TrainRadar Pro y ajustes → 🔔. Android asks for the
  notification permission then. Every 15 min (WorkManager, only with a network) the
  app reads the public `rt/summary.json` and notifies a favourite train once per level
  and day: 5+ min late, 15+ min late, cancelled. While the app is open the same check
  runs every minute from the live engine. The rules exist twice with the same test
  cases: `web/js/alerts.js` (in the app) and `AlertRules.java` (background,
  `./gradlew :app:testDebugUnitTest`). Nothing about the user is sent anywhere.
- **Widget (Pro):** long-press the home screen → Widgets → TrainRadar: up to four
  favourite trains with their delay in the map's colours, refreshed with the alerts and
  when the favourites change. A plain `AppWidgetProvider` with `RemoteViews` (Java),
  not Jetpack Glance as the plan suggested: no Kotlin and Compose toolchain for one
  small widget.
- **List widgets (Pro, 2.10):** Departures, Arrivals (a station's next trains), Train
  (one train: delay, next stop, destination) and Renfe notices. Add as many of each as
  you like: `WidgetConfigActivity` asks which favourite station or train each one shows
  (in the order of Favoritos), and keeps the choice per widget (`WidgetStore`, its own
  preferences file). `ListWidget` draws them from the last data saved; `WidgetsWorker`
  downloads it, each item once however many widgets share it, from the live API
  (`/v1/live/board/:id`, `/v1/live/train/:n`, `/v1/live/notices`, served by the
  recorder's engine: `backend/src/widgets.js`): every 15 minutes while a widget exists,
  or now with ↻ (at most once a minute). Tapping a widget opens its station or train.
  Battery: drawing never downloads, and a periodic job is kept while a widget exists,
  so WorkManager never toggles its components (that loop drained the battery in 2.9.1).
- **My location with the phone's location off:** the app can't switch it on, but
  Android's own dialog can, with the user's OK: `TrainRadarPlugin.ensureLocation` asks
  Google Play services' settings client and shows that dialog (`play-services-location`,
  used for this check only; positions still come from the WebView and stay on the
  device). Declined, "Near you" says the phone's location is off.
- **Get-off alert on a journey ("Start" in the journey sheet):** `TripService`, a
  foreground service of type `location`, started from the app with the journey's rides
  (`web/js/mixed.js tripForAlerts`): an ongoing notification with the stop to get off at
  and "Stop", and a loud one as the phone nears that stop (`TripRules`: within 350 m of a
  bus stop or 1.2 km of a station with a fresh position; with none, two minutes before the
  timetable's arrival). The position is compared on the device and kept nowhere. It needs
  the location permission that "My location" asks for. Google Play asks for a declaration
  of foreground service types (Play Console → App content): type "location", use "the user
  starts a journey and is alerted before the stop to get off at".
- **Bus stop widget (Pro):** a saved bus stop's next buses by the weekly timetable
  (`BusStopWidget`, `BusBoard`), chosen from the stops saved in Buses mode (the app
  mirrors them to its preferences as `bus-stop-favs`). `WidgetsWorker` reads the stop's
  board from the buses' Worker (`busBase` in `widget-config`); tapping it opens the
  stop's card (`trainradar://busstop/uk/<id>@<lon>,<lat>`). Saved stops and routes can
  also be put on the home screen from Saved (kinds `busstop`, `busroute`).
- **Full history:** "See history →" in a train's punctuality box, or 📊 in a
  station's popup: a chart of the share on time per day (line or station) and, for a
  train, its runs day by day, from the history API. 7 days for everyone (the web too);
  30, 90 and 365 days with Pro.
- **Commute (Pro):** in a station popup "I leave from here", in another "I go here".
  The app then opens on the next trains between them (`Engine.commuteJson`: trains
  calling at the origin and later at the destination, with live delays); ⓘ → TrainRadar
  Pro y ajustes → 🏠 opens it any time; swap or delete there. Up to 10 commutes
  (`web/js/commutes.js`), shown as tabs; each new origin → destination adds one, and
  the app opens on the one used last. The single commute of 2.0.x is kept. The
  Delays list and the Notices sheet get "All" / one-commute chips (remembered):
  delayed trains that run from the origin to the destination and haven't reached it
  (`Engine.delayedBetweenJson`), and notices at any station on the way or on a line
  its trains run on (`Engine.betweenStationsJson`).
- **Native code:** `app/android/app/src/main/java/com/metranos/trainradar/`:
  `TrainRadarPlugin` (reached from `web/js/native.js` as `appNative`), `AlertsWorker`,
  `AlertRules`, `Notifier`, `Widget`. They read the app's settings from Capacitor
  Preferences (`CapacitorStorage`).
- **Settings (ⓘ → TrainRadar Pro y ajustes):** the Pro screen, tips, Restore, Manage
  subscription (Play's page), and for everyone: export your data to a JSON file
  (`trainradar-backup-YYYYMMDD.json`, through the share sheet), import it (merged, no
  duplicates, within the favourites limit), delete all your data.
- **Tests:** `web/js/pro.test.mjs` (entitlement states, billing wrapper on a fake
  Play, backup round trip), and `tools/feed-check/app-smoke.mjs`, which runs the app
  bundle with a stand-in for Play to check that Pro unlocks the details and favourites.

### Play Console steps (maintainer)

1. Create the app `com.metranos.trainradar`, Play App Signing on.
2. Upload a release build to the **internal testing** track (billing only works for
   an app that Play knows; `docs/android.md` → Release build).
3. Monetise → Products → **Subscriptions**: `pro_yearly`, a **yearly** auto-renewing base
   plan, €1.99 in Spain (set per product since Oct 2025: enter the Spanish price, let Play convert it for the other countries), no free trial.
4. Monetise → Products → **In-app products**: `tip_small` €1.99, `tip_medium` €4.99,
   `tip_large` €9.99 (managed products; the app consumes them).
5. Settings → **Licence testing**: add your Google account(s), so test purchases are
   free and renew every few minutes.
6. Install from the internal testing link and buy, cancel and restore to check.

## Builds in CI (no secrets)

`.github/workflows/android.yml`, on every pull request and merge:

1. **Test build**: demo data and fixture feeds inside the APK; an emulator runs
   `AppSmokeTest` (the map renders with trains, a train popup opens through the app's
   search, free-edition rows are hidden).
2. **Try-out build**: the deployed site's data and the live feeds (needs the variable
   `LIVE_PUBLIC_URL`). Download the **trainradar-debug-apk** artifact from the run's
   summary page, copy it to your phone and open it (allow "install unknown apps" for
   your file manager). Debug-signed: it can't be updated by a Play Store version later;
   uninstall it first.

The CI web job also runs `tools/feed-check/app-smoke.mjs` on the `TARGET=android`
bundle in a browser (favourites and their limit, links, no coffee link).

## Release build (maintainer, on your computer)

The upload key never goes in the repository. Turn on **Play App Signing** when you
create the app in Play Console, so Google holds the app signing key and your upload
key can be replaced if lost. On Windows, run everything below in **WSL** (Ubuntu): the
build scripts are bash.

### Once: tools

- [ ] **Android Studio** (https://developer.android.com/studio). Open it once and let it
      install the SDK. It also brings Java 21 (`JAVA_HOME` = Android Studio's `jbr`
      folder if `java -version` shows something older).
- [ ] **Node 22** (https://nodejs.org, or `nvm install 22`).
- [ ] **Rust** (https://rustup.rs). `rust-toolchain.toml` picks the right version and
      the WebAssembly target by itself.
- [ ] **wasm-bindgen-cli**, the same version as the engine:
      `cargo install wasm-bindgen-cli --version 0.2.130 --locked`
- [ ] **jq** and **curl** (`brew install jq` / `sudo apt install jq curl`). Optional:
      **binaryen** (`wasm-opt`, a smaller engine).
- [ ] Check: `java -version` (21), `node -v` (22), `wasm-bindgen --version` (0.2.130),
      `echo $ANDROID_HOME` (the SDK folder; Android Studio → Settings → Android SDK shows
      it; add `export ANDROID_HOME=…` to your shell profile).

### Once: the upload key

- [ ] Create it outside the repository and keep the file and both passwords in your
      password manager. If you lose it, Play can reset it (Play App Signing), but it
      takes days.
      ```sh
      mkdir -p ~/keys
      keytool -genkeypair -v -keystore ~/keys/trainradar-upload.jks -alias upload \
        -keyalg RSA -keysize 4096 -validity 10000
      ```
- [ ] Never copy it into the repository (`*.jks` and `*.keystore` are ignored anyway).

### Every release, with the Google Play workflow (from 3.7.0)

Approved by the maintainer on 2026-11-29: GitHub Actions uploads to Play, but only when you
start it, and production only from the promote step.

- [ ] One-time: the repository secrets `ANDROID_UPLOAD_KEYSTORE_BASE64` (the upload keystore,
      `base64 -i ~/keys/trainradar-upload.jks | pbcopy` on a Mac, `base64 -w0 …` on Linux),
      `ANDROID_UPLOAD_KEYSTORE_PASSWORD`, and `ANDROID_UPLOAD_KEY_PASSWORD` only if the key's
      password differs (keystores made with the command above use one password for both). The
      alias is `upload`; a different one goes in the repository variable `ANDROID_UPLOAD_KEY_ALIAS`.
      `GOOGLE_PLAY_SERVICE_ACCOUNT_JSON` is the Play service account, which needs the
      "Release to testing tracks", "Release to production" and "Manage store presence" permissions
      for TrainRadar in Play Console → Users and permissions.
- [ ] Release notes in `docs/releases/vX.Y.Z.md`, merged; then the Release workflow with the tag
      (it builds the bundle).
- [ ] Actions → **Google Play** → Run workflow → `upload-internal`, tag `vX.Y.Z`: signs the
      bundle and puts it on internal testing with the notes in every language.
- [ ] Install it from the internal testing link and check it (list below).
- [ ] Actions → **Google Play** → `promote-production`, tag `vX.Y.Z`, percent `20`; later the
      same with `100`.
- [ ] Listings changed in `docs/play-store.md`? Merge, then `update-listings`. A new language
      in a listing needs no click in Play Console: the workflow adds it.

### Every release, by hand

- [ ] Get the code: `git clone https://github.com/StructuralWizard/TrainRadar.git`
      (first time), then `git checkout main && git pull`.
- [ ] Raise the version in `app/android/app/build.gradle`: `versionCode` +1 (Play
      refuses a number it has seen) and `versionName` (e.g. `0.5.0`). Commit it in a PR,
      or tell Claude to.
- [ ] Build the app with the deployed data and the live feeds:
      ```sh
      LIVE_BASE=https://live.mytrainradar.com API_BASE=https://api.mytrainradar.com tools/build-app.sh
      ```
      It ends with "app/android ready".
- [ ] Build the bundle and sign it with the upload key:
      ```sh
      cd app/android
      ./gradlew bundleRelease
      jarsigner -verbose -sigalg SHA256withRSA -digestalg SHA-256 \
        -keystore ~/keys/trainradar-upload.jks \
        app/build/outputs/bundle/release/app-release.aab upload
      jarsigner -verify app/build/outputs/bundle/release/app-release.aab   # "jar verified."
      ```
- [ ] Play Console → TrainRadar → **Testing → Internal testing** → Create new release →
      upload `app-release.aab` → release notes (ES and EN) → Save → Review → Roll out.
- [ ] On your phone: open the internal testing link (Testers tab), install from Play,
      and check: the map opens, live trains move, favourites, location, and in ⓘ →
      TrainRadar Pro y ajustes the price shows; with a licence-tester account buy,
      restore and cancel Pro and a tip.
- [ ] Tag the release so the store version matches the code:
      `git tag v0.5.0 && git push origin v0.5.0` (or ask Claude to prepare it).

### Updates inside the app

The app checks Google Play each time it opens or comes back to the front
(`InAppUpdates.java`, Play's in-app updates library). A user only sees a
version their track has: testers get a test release first, everyone else
when it reaches production.

- **Flexible** (the default): Play asks once, the new version downloads in
  the background while the app keeps working, then a dialog offers
  "Reiniciar". If the user says no, it asks again after 3 days.
- **Immediate** (mandatory, for critical fixes): Play's full-screen prompt;
  the app can't be used until it's updated. Used when the release's
  *in-app update priority* is 4 or 5. Play Console's web pages can't set
  that priority: it's set when a release is sent through the Play
  Developer API (`inAppUpdatePriority` on the track release). Releases
  uploaded by hand are always flexible.

Nothing shows in debug builds, the emulator or sideloaded APKs: the check
only works for an app installed from Play. To try it, install an older
version from the testing track, publish a newer one there, then open the app
(Play may take a while to notice the new release).

### If something goes wrong

- "SDK location not found": set `ANDROID_HOME` (above) or create
  `app/android/local.properties` with `sdk.dir=/path/to/Android/sdk` (ignored by git).
- "Unsupported class file major version": Java isn't 21; point `JAVA_HOME` at Android
  Studio's `jbr`.
- `wasm-bindgen` version mismatch: install exactly 0.2.130 (above).
- Play says "version code already used": raise `versionCode` again.
- Products show no price in the app: the products must be **active** in Play Console and
  the app installed **from Play** (internal testing), not a sideloaded APK.

Later, with the maintainer's approval, the upload key can become a GitHub Actions secret
for a `release-android.yml` that runs on tags only (plan C, phase C6).

## Changing the app

- Web code: as usual in `web/`; then `tools/build-app.sh` (or the test build in
  `android.yml`) copies it into the app.
- Native settings: `app/capacitor.config.json`, `app/android/app/src/main/AndroidManifest.xml`.
- Plugins (`app/package.json`): App (back button, links), Preferences (favourites),
  Share, Status Bar, Splash Screen. Reached from `web/js/native.js` through Capacitor's
  bridge; the web falls back to the browser.
- Icons and splash screens are generated from `web/icons/`.

## Google's map (docs/plan-google-map.md)

With a Maps SDK key in the build and Google Play services on the phone, More offers
**"Google map"** (off by default; switching reloads the app): Google's native map under
the page, every layer of the present map drawn on it. Off, without a key (CI, forks),
without Play services, and always on the website, MapLibre draws as before.

- **One map interface** (`web/js/mapview.js`): `main.js` uses only it (a test checks).
  `MapView` is MapLibre; `GoogleMapView` (`web/js/nativemap.js`) keeps MapLibre hidden as
  the model of what is drawn (`web/js/map.js` defines the layers once) and mirrors it.
- **The mirror:** each layer's MapLibre style is evaluated per feature
  (`web/js/mapstyle.js`) and sent as compact arrays to `NativeMapPlugin`. Points, icons and
  labels are drawn on a canvas over the map (`SceneOverlay`), big line layers and heat maps
  into tile overlays (`SceneTiles`). Taps come back as the drawn features under the
  finger; the camera is shared both ways.
- **The key never goes in the repository.** Put `MAPS_API_KEY=…` in
  `app/android/local.properties` (git-ignored), or pass it as a Gradle property
  (`-PMAPS_API_KEY=…`, which wins; `-PMAPS_API_KEY=` builds without Google's map) or
  an environment variable. Gradle writes it into the manifest
  (`com.google.android.geo.API_KEY`).
- **In Google Cloud:** only the Maps SDK for Android enabled for the key; the key
  restricted to `com.metranos.trainradar` and the debug and Play app-signing
  certificates' SHA-1.
- **No Map ID:** the map is styled from `res/raw/google_map_style.json`, so map loads
  stay free. Nothing from Google but the map's display (no Places, Directions,
  Geocoding or Roads).
- **As the present map:** no rotation (so no compass); tilt and 3D buildings stay.
  Google's logo is kept clear of the page's controls (padding, the camera offset to match).
  Google's labels are in the phone's language (the Maps SDK has no per-map language).
- **Location** stays on the phone: the blue dot is drawn from the page's own fix. The
  privacy policy (`web/legal/privacy.html`, both languages) says what Google receives
  when the map is on: the areas viewed, the IP address and device details.
- **Train and line size** (More, both maps and the website): small (half, the default),
  medium or large (the original); `setTrainSize` in `web/js/map.js` scales the markers'
  and lines' sizes, and the mirror carries the change across.
- **Logcat** (`adb logcat -s TrainRadarMap`): how long each gesture waited for the
  page, camera frames per second, and the overlay's drawing time; with
  `adb shell setprop log.tag.TrainRadarMap DEBUG`, every layer and icon received.

## The native app (docs/plan-native-android.md)

The app is moving to native screens (Kotlin, Jetpack Compose, Google's map), one step at a
time, with the WebView app kept as the default until the native one covers everything.

- **Step N0 (preview):** where Google's map is offered, More has **"Native app
  (preview)"** (off by default). On, **"Open the native map"** opens
  `NativeMapActivity` (`app/android/app/src/main/java/com/metranos/trainradar/nativeapp/`):
  Google's map with Spain's live trains as Renfe's feeds place them (GPS fixes, coloured
  by delay; no engine yet, so they jump every 30 s). Without a Maps key or Play services
  it lists the trains instead. It reads the live bucket (`status.json`, then the feeds
  that changed), or the feeds bundled in a test build; it sends nothing about the user.
- **Kotlin** sits beside the Java: `org.jetbrains.kotlin.android` and the Compose
  compiler plugin (`kotlinVersion` in `app/android/build.gradle`). Compose and
  `maps-compose` are pinned to versions that compile against SDK 36 (AGP 8.13's
  highest): newer ones ask for SDK 37 and a newer Android Gradle plugin.
- **Step N1 (the engine):** the native map follows the country the app shows and draws
  the engine's positions (the browser's engine, `crates/engine-ffi`, through UniFFI), so
  trains move along their track as on the web map; a tap opens the train's card.
- **Step N2 (layers):** the native map draws the rail network, the lines in their
  colours and the stations under the trains, and each train as on the web map (a disc in
  its delay's colour, a heading arrow from zoom 9, its label from 11), through #255's
  renderers (`SceneMapView`), with rings round stopped and selected trains. The Layers
  sheet is the web's layer matrix (lines, stations and trains by kind of service, or the
  UK's networks), the stopped and timetable-only switches and satellite. "My location"
  (the bar's button) asks Android's permission when first tapped, reads the position only
  while the screen shows, and gives it to the engine on the phone only: the blue dot,
  near you (the nearest stations) and "Am I on this train?".
- **Step N3 (search and sheets):** the bar's search finds trains on the map (by number,
  line or trip), stations (accents, word order and small typos forgiven) and, in Spain,
  cities, provinces and communities (`places.js`, ported). A train opens its sheet as on
  the web phone layout: line, delay, where it runs, the stop timeline with each stop's
  expected delay, the trains ahead and behind, more details, where the data comes from,
  Follow and Share. A station (tapped on the map, found, or near you) opens its board:
  departures, with the day's long-distance trains kept, and trains on their way. A stop
  opens its station, a departure its train, and "Back to …" returns. **Plan ahead**
  (`nativeapp/plan/`, as `web/js/planner.js`): a station's Now · Today · Tomorrow ·
  Another day and a time show that day's departures and arrivals by timetable, from a
  second, timetable-only engine that loads the site's `data/plan/` files (63 days) the
  first time a date is chosen; a train number in the search offers its timetable on
  another day.
- **Step N4, More (`nativeapp/more/`):** the bar's menu opens More as a sheet (brand step
  5: Radar Blue header, Radi waving, rows coming in one after another): language,
  settings and backup, left-handed mode, train size, the preview's switch, About, ideas
  and bugs. Settings the WebView keeps in localStorage (language, map, left-handed, train
  size, the switch) are copied, as the same strings, to one key of `CapacitorStorage`
  (`web-settings`, `web/js/sharedsettings.js`); each app writes the copy and the WebView
  takes it when it comes back to the front. Backups are the web's file, byte for byte (a
  shared fixture tests both); delete all clears both apps' data and restarts the
  WebView. The Pro row and card are N5's, through `MorePro.entry`.
- **Step N6, the journey planner (`nativeapp/route/`):** the search's "A → B" tile and
  "Trains to…" on a station open a sheet with From and To (stations; in Spain cities too).
  It lists the ways to get there in the next 6 hours, direct or with up to 3 changes, with
  live delays and the changes at risk, from the engine's `journeysJson`; a date asks the
  plan-ahead engine. Saved journeys come with commutes (N5).
- **Step N7, buses (`nativeapp/buses/`), first part:** in the UK a Trains / Buses switch
  over the native map. Buses mode draws the live buses, their routes' lines and the stops
  from the buses Worker's tiles (the web passes its base as `bus`), every 15 s while the
  screen shows. A bus opens a card (route, operator, heading; "Only route N"), a stop its
  sheet (next departures by timetable, buses on their way).
- **Texts:** the new screens use the web's own texts in all 21 languages: Gradle's
  `webTexts` task (`app/android/i18n/texts.mjs`, Node) copies `web/js/i18n*.js` into the
  build's assets as `texts/<lang>.json`, read by `WebTexts.kt` with the web's `t()`
  fallbacks. Build output, never committed; a JVM test checks every key the native code
  asks for exists.
- **Brand and motion** (`docs/design/brand/PROMPT_BRAND_MOTION.md`, steps in the plan):
  the brand kit's SVGs (`docs/design/brand/svg/`) are VectorDrawables in `res/drawable`
  (`radi_<state>_<blue|light>`, `radi_country_<code>`, `brand_app_icon*`), with each part
  Radi animates kept as a named group. They're written by `node
  app/android/brand/svg2vd.mjs` and committed; `BrandDrawablesTest` fails if one no longer
  matches its SVG. The colours are `ui/theme/Brand.kt`; the motion tokens
  `ui/theme/Motion.kt`, which follow "Remove animations" (fades of 80 ms at most, no loops).
  The type is Nunito 800/900 for display and Inter for UI text (`ui/theme/Type.kt`), both Google
  Fonts' variable files in `res/font` (OFL 1.1, licences in `assets/licenses`), bundled so they
  work offline. `BrandTheme` puts it together; the native map uses it. So far
  (`nativeapp/brand/`): the search's field grows, the map dims and a Radar Blue panel offers
  Trains, Stations and Nearby now with Radi and a hint; results cross-fade; Radi pings when
  loading takes over a second and shows "No signal" when the feeds fail; the selected live
  train's ring pings (`SceneMapView.setPing`).
- **Building it** needs, besides Java, Node and the Android SDK: the NDK 28.2
  (`sdkmanager "ndk;28.2.13676358"`), Rust's Android targets (`rustup target add
  aarch64-linux-android armv7-linux-androideabi x86_64-linux-android`) and `cargo install
  cargo-ndk --version 4.1.2 --locked`. Gradle builds the engine and its Kotlin bindings
  before each build (cached; `-PengineAbis=x86_64` builds the emulator's only).
- **Tests:** `./gradlew :app:testDebugUnitTest` runs the Kotlin tests too
  (`src/test/.../nativeapp/`); `cargo test -p trainradar-engine-ffi` the bindings' side;
  the emulator test `NativeMapTest` runs the engine on the test build's data and feeds.
- **Google's map on a debug build** needs the debug certificate's SHA-1 among the Maps
  key's Android restrictions in Google Cloud; otherwise the map stays blank (the Maps
  SDK logs "Authorization failure") while the trains are still read.

## Country (plan 3)

The network chip's picker starts with **España / Reino Unido**. Choosing one is remembered
(`country` in local storage) and the app reloads with that country's data (`data/uk/`) and
feeds (`uk/rt/`): one country at a time. `?country=uk` in a link opens the UK; a British
English device starts in the UK. In the UK, trains are placed by timetable + the live TRUST
delay ("posición estimada"), times are London's, and Avisos shows National Rail's notices
with the National Rail credit. Not in the UK yet: delay history, the replay and the
notices history (Pro features stay Spain-only for now), Cercanías networks.

In the app (from 3.0; `UK_APP=false tools/build-app.sh` builds one with Spain only) the UK's
timetables aren't bundled: the first time Reino Unido is chosen they come from the site's
`data/uk/`, like Spain's newer data. Each country keeps its own favourites and commutes
(`favourites-uk`, `commute-uk` in Preferences). The widgets and the background delay alerts
stay with Spain in either country: they read Spain's keys and servers (`widget-config` and
`alert-config` always carry Spain's `apiBase` and `liveBase`), and in the UK the More screen
says so. The emulator test switches to the UK through the picker (`tools/demo-uk.sh` data
and feeds in the test APK).

### Every country (next version)

Every country is offered, in the app and on the site (`CONFIG.countries`; Singapore says
"estimated"). Only Spain's data is bundled; any other country's comes from the site's
`data/<code>/` the first time it's opened and is kept on the phone (the Cache API,
`trainradar-data-v1`: content-hashed files are used from the copy without asking the
network, the manifest is asked for first and the copy used only offline, and a newer
manifest drops the files it no longer names). Opening a country for the first time without
a connection says so. The app opens on the last country used; the very first time, on the
phone's time zone's country (else its language's region, else Spain), without sending
anything anywhere. Each country remembers its own map view (`lastView-<code>`; Spain's
stays `lastView`) and its last area (`area-<code>`: a núcleo, region, state…;
`areasOf()` in `web/js/country.js` lists a country's areas from its manifest).

The network picker (the chip at the top) starts with two drop-downs: **País** (every
country: Spain and the UK first, the others A–Z; choosing one reloads with its data) and
**Zona** (the whole country, then its areas; Spain adds its communities and provinces). Other
countries' areas are also listed below, searchable. On the map, the other countries are faintly
outlined (`web/countries.geojson`: Natural Earth, public domain, cut and simplified by
`tools/outlines/build.py`, 27 KB gzipped); tapping one shows "Ir a Francia", and that button
switches. A stray tap near a border doesn't reload anything.

**Daily trips first.** With favourites saved (or, with Pro, a usual commute), the app opens on
Favoritos instead of the map (unless it reopens a train or station left open, or the active
commute's next trains, Pro); the map is one tap away. The website keeps opening on the map.
Favoritos lists the stations first, then the usual commutes, then the trains (storage order
too: `favouritesInOrder()`; the pager and the swipe follow it).

**Home-screen icons (TrainRadar Pro).** Each favourite station, train and commute in Favoritos
has a ⌂ button: it asks the launcher (`ShortcutManagerCompat.requestPinShortcut`) for an icon
that opens `trainradar://<station|train|commute>/<country>/<id>` (a commute by its position in
the list). The icon carries no data and updates nothing in the background. The app icon's
long-press menu shows the current country's first four favourites in the same order
(`setDynamicShortcuts`, refreshed when favourites, commutes or Pro change). A link for another
country reloads the app in that country (`?country=de&station=…`). Without Pro the ⌂ button
opens the Pro offer, and the long-press menu is empty.

### The website's overview of every country

Zoomed out below 3.5 (or "Todos los países" in the country drop-down and "Ir a…"), the website
shows every country outlined, each with its name and how many of its trains have live data
(from its `status.json`, read at most once a minute; timetable-only countries say so). A click
on a country goes there. The app doesn't offer it (its map stops at zoom 4).

## Saved journeys' alerts (plan journeys, J4)

A commute (Trayecto habitual, Pro) can hold a journey's trains (`docs/plan-journeys.md`). The
background check (`AlertsWorker`, every 15 min, with the alerts switch on) runs `JourneyRules` for
the journeys of the day. It reads `GET /v1/live/run/:station/:number` for each train until it leaves,
`rt/summary.json` after that, and `GET /v1/live/notices/all` for the station notices. It notifies
delays and cancellations, a change at risk or missed, the reminder, platform changes and the
notices at the journey's stations, each once a day (state in `journey-alert-state`). Only Spain's
commutes (`commute`), like the other alerts.
