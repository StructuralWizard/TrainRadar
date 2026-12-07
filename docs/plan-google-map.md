# Google's native map in the Android app

The maintainer's decision of 7 December 2026: the Android app should show
Google's native map (its look, tilt and 3D buildings) in place of the
OpenStreetMap-based one. This reverses "no Google Maps in any form" in
`docs/uk-multimodal/PLAN.md` for the Android app only. The website keeps
its present map.

This is work for a session on the maintainer's own computer, with Android
Studio and a phone connected: it is all visual, and the cloud sessions
cannot run an emulator or see a screen.

## What is and isn't being rewritten

The app is the web app (`web/`) in a Capacitor shell (`app/`, Capacitor 8).
Google's native map (Maps SDK for Android) is free to display but cannot
live inside a web page, so:

- **Kept as they are:** every screen (search, cards, journey planner,
  settings, Pro), the Rust engine (`crates/engine`, WebAssembly), the data
  and the servers, the texts (21 languages), the native parts already there
  (`app/android/app/src/main/java/com/metranos/trainradar/`: widgets,
  `TripService`, billing, `TrainRadarPlugin`).
- **Rebuilt:** the map layer. A native `GoogleMap` sits under a transparent
  WebView; what `web/js/map.js` draws with MapLibre (about 1,100 lines, 63
  layers and sources) is drawn through Google's map by a bridge. `web/main.js`
  talks to the map in about 170 places (camera, events, sources, filters).
- **Fallback:** phones without Google Play services keep the present map.
  The website always does. So `web/js/map.js` stays, behind one interface
  that both maps implement.

A fully native app (every screen in Kotlin) is **not** the plan: it would be
several weeks and a second app to maintain beside the website. It becomes
the plan only if the trial below shows the two-layer approach can't be made
smooth.

## Step 1: a one-day trial, on the phone

Before anything else, find out whether it is smooth and looks right:

1. Google's map under the present app (a native `MapView` behind the
   WebView, the page's map area transparent, touches on the map passed down
   to it), camera kept in step with the page.
2. On it, only: the UK's live buses (thousands of moving markers, from the
   bus tiles), one chosen route's line, and the user's position.
3. Judge on the maintainer's phone: panning and zooming with the buses
   moving; a card sliding over the map; tilt and 3D buildings.

Report to the maintainer with a screen recording, and stop for their
decision: go on (step 2), or fully native, or drop it.

## Step 2: the rest, if the trial is good

- One map interface in the web code (camera, layers by name, tap events,
  visibility, selection) with two implementations: MapLibre (as now) and the
  bridge to Google's map. `main.js` uses only the interface.
- Every layer, in this order: trains and their labels, selection rings;
  rail lines and stations; bus lines, stops, labels and coverage; bike
  docks; journey lines; countries and the overview; "my location".
  Markers in number (trains, buses) drawn natively from compact arrays, not
  one bridge call each.
- The basemap switch (standard, satellite, dark) mapped to Google's map
  types and styles.
- The emulator smoke test (`app/android/app/src/androidTest/`) kept passing.

## What changes for users and for the project

- **No offline maps on Android** with Google's map: the Pro feature planned
  in `docs/uk-multimodal/PLAN.md` (M6) would apply to the fallback map only.
  The maintainer has been told and has chosen Google's map.
- **Privacy:** Google receives the map areas each phone views (not the
  user's position, which stays on the device). `web/legal/privacy.html`
  (Spanish and English) and Play's data-safety form need a paragraph before
  release. The maintainer reads the text before it merges.
- **Lines may sit a few metres off Google's roads**: ours are fitted to
  OpenStreetMap (and, in London, TfL's paths).
- **Credits:** Google's own on its map; ours for the data stay.

## Rules that still apply (AGENTS.md)

- The Google Maps key is not a secret to commit: it comes from a Gradle
  property or environment variable at build time (as the signing keys do),
  restricted in Google Cloud to the app's package and signing certificates.
  CI needs it as a repository secret for release builds; debug builds
  without it fall back to the present map.
- Location never leaves the phone: the blue dot is drawn from the phone's
  own fix; nothing is sent to our servers.
- Feed text only through `textContent`; the CSP stays (the native map adds
  no web origin).
- No new data sources. Google's map is a display, not a source of data for
  us: nothing from Google (places, routes, geocoding) is used.
- Conventional commits, the PR template, no model names in commits.

## Building and running locally

See `docs/android.md`. In short: `TARGET=android tools/build-web.sh`, then
`tools/build-app.sh`, open `app/android` in Android Studio, run on the
phone. Unit tests: `./gradlew :app:testDebugUnitTest`; web tests:
`cd web && npm test`.
