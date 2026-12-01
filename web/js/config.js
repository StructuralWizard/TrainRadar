// Deployment settings. tools/build-web.sh rewrites the URLs for production;
// locally the dev server answers /rt/ (including a status.json like the
// central poller's).
export const CONFIG = {
  // Central poller's bucket (rt/status.json + rt/<feed>.pb, CDN-cached).
  // "" = not available: use the pass-through only.
  liveBase: "/rt/",
  // CORS pass-through for Renfe's GTFS-RT feeds: the fallback when the live
  // bucket fails 3 times in a row (and the only source without one).
  rtBase: "/rt/",
  // Public delay-history API origin (backend/src/api.js), with a trailing
  // slash; "" hides the history teaser. Locally the dev server answers.
  apiBase: "/",
  // Reference data built by refdata-build.
  dataBase: "data/",
  // Countries offered, in the app too (tools/build-web.sh: UK_APP=false
  // builds one with Spain only): Spain and the UK first, the others A–Z by
  // name where they're listed.
  countries: ["es", "uk", "ie", "fr", "lu", "fi", "no", "nl", "sk", "ee", "ch", "se", "pl", "at", "cz", "it", "dk", "hu", "de", "be", "au", "nz", "sg", "pt", "jp", "tw"],
  // Countries still being built (docs/europe/): not offered, but a link with
  // ?country=xx opens them, for testing. The Android app has none
  // (tools/build-web.sh).
  hiddenCountries: [],
  // Android app: the site's data/ (absolute URL), newer than the copy in the
  // app once the app is a few days old; "" = only dataBase.
  remoteDataBase: "",
  // Travellers' reports (backend-reports, the Android app only), with a
  // trailing slash; "" hides the report button. Reading the counts needs
  // nothing: they're in the live bucket (<cc>/rt/reports.json).
  reportsBase: "",
  // UK buses (backend-bus, docs/plan-buses.md B1), with a trailing slash;
  // "" hides the Trains / Buses switch. tools/build-web.sh sets it from
  // BUS_BASE when the buses are on.
  busBase: "",
  // Free vector tiles, no API key (https://openfreemap.org).
  style: "https://tiles.openfreemap.org/styles/positron",
  // Initial view: mainland Spain.
  center: [-3.7, 40.2],
  zoom: 5.2,
  // Load a Cercanías núcleo's timetable once this zoomed in over it.
  regionZoom: 8,
  // App version shown in About (set by tools/build-web.sh from APP_VERSION).
  appVersion: "dev",
  // Where the replay's hour files are (TrainRadar Pro); "" = next to the
  // live feeds (liveBase without "rt/"). Test builds set it.
  replayBase: "",
  // First day of TrainRadar's delay history (the recorder started then):
  // the history screen says so, so a short history isn't taken for a fault.
  historySince: "2026-11-04",
  // The public site, for shared links (…?train=03020).
  siteUrl: "https://mytrainradar.com/",
  // "web" or "android" (tools/build-web.sh --target android, phase C4).
  platform: "web",
  // TrainRadar Pro unlocked: set at run time from Google Play (Android app,
  // phase C5, js/entitlement.js). Always false on the web.
  pro: false,
  // Google Play products (Play Console ids). Pro is sold as a yearly
  // subscription or once, for life; `sell: false` products still unlock Pro
  // for whoever has them but aren't offered (the first, monthly plan).
  products: [
    { id: "pro_yearly", kind: "subscription", pro: true },
    { id: "pro_monthly", kind: "subscription", pro: true, sell: false },
    // "Pro for life": a one-time purchase (Play Console → One-time products).
    { id: "pro_lifetime", kind: "lifetime", pro: true },
    { id: "tip_small", kind: "tip" },
    { id: "tip_medium", kind: "tip" },
    { id: "tip_large", kind: "tip" },
  ],
  // Google Play listing of the Android app; "" hides every app link. Never
  // shown on iPhones and iPads (js/visits.js).
  playUrl: "https://play.google.com/store/apps/details?id=com.metranos.trainradar",
  // Where people report bugs and suggest changes (the repository's issue
  // templates: bug, data problem, idea).
  issuesUrl: "https://github.com/StructuralWizard/TrainRadar/issues/new/choose",
  // "Invítame a un café" page (web only, never in the Android app); "" hides it.
  coffeeUrl: "",
};
