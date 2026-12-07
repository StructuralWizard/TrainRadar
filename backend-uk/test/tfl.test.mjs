import { test } from "node:test";
import assert from "node:assert/strict";
import { buildLookup, londonClock, matchPredictions, refreshTfl, resetIndex } from "../src/tfl.js";
import { decode, encodeTripUpdates } from "../src/gtfsrt.js";

// A Victoria line group: Brixton → Walthamstow Central, Monday to Thursday,
// three departures; Stockwell 2 minutes in, Oxford Circus 15.
const INDEX = {
  v: 1,
  generated: "2026-11-30",
  groups: [
    {
      p: "tfl:victoria:940GZZLUBXN:0:1",
      l: "victoria",
      d: [0, 1, 2, 3],
      iv: { 0: [["940GZZLUBXN", 0], ["940GZZLUSKW", 120], ["940GZZLUOXC", 900], ["940GZZLUWWL", 1920]] },
      j: [[8 * 3600, 0], null, [8 * 3600 + 300, 0], [8 * 3600 + 600, 0]],
    },
  ],
};
// Monday 30 November 2026, 08:14:00 in London (GMT in winter).
const NOW = Date.UTC(2026, 10, 30, 8, 14, 0);
const pred = (stop, inSecs, dest = "940GZZLUWWL") => ({
  lineId: "victoria",
  naptanId: stop,
  destinationNaptanId: dest,
  expectedArrival: new Date(NOW + inSecs * 1000).toISOString(),
});

test("London's clock: date, weekday and seconds, summer time too", () => {
  assert.deepEqual(londonClock(NOW), { date: "20261130", weekday: 0, secs: 8 * 3600 + 14 * 60 });
  // 1 July: BST, an hour ahead of UTC.
  assert.equal(londonClock(Date.UTC(2026, 6, 1, 7, 0, 0)).secs, 8 * 3600);
});

test("a prediction matches the nearest timetabled call; the trip gets the median delay", () => {
  const lookup = buildLookup(INDEX);
  // The 08:05 from Brixton is due at Oxford Circus at 08:20; predicted at
  // 08:22 (+120 s). Its Stockwell call is long past: only Oxford Circus.
  const r = matchPredictions(lookup, [pred("940GZZLUOXC", 8 * 60)], NOW);
  assert.equal(r.matched, 1);
  assert.deepEqual(
    r.updates.map((u) => [u.tripId, u.delay, u.startDate]),
    [["tfl:victoria:940GZZLUBXN:0:1:2", 120, "20261130"]],
  );
  // Two predictions for the 08:10 (due Stockwell 08:12, Oxford Circus 08:25):
  // 60 and 180 s late → its median.
  const two = matchPredictions(lookup, [pred("940GZZLUSKW", 0 - 60), pred("940GZZLUOXC", 11 * 60 + 60), pred("940GZZLUOXC", 11 * 60 + 180)], NOW);
  const t3 = two.updates.find((u) => u.tripId.endsWith(":3"));
  assert.ok(t3, JSON.stringify(two.updates));
});

test("no match: another destination, another line, a weekend, or too far off", () => {
  const lookup = buildLookup(INDEX);
  assert.equal(matchPredictions(lookup, [pred("940GZZLUOXC", 8 * 60, "940GZZLUBXN")], NOW).matched, 0);
  assert.equal(matchPredictions(lookup, [{ ...pred("940GZZLUOXC", 8 * 60), lineId: "central" }], NOW).matched, 0);
  const saturday = Date.UTC(2026, 10, 28, 8, 14, 0);
  assert.equal(matchPredictions(lookup, [{ ...pred("940GZZLUOXC", 0), expectedArrival: new Date(saturday + 8 * 60_000).toISOString() }], saturday).matched, 0);
  assert.equal(matchPredictions(lookup, [pred("940GZZLUOXC", 3 * 3600)], NOW).matched, 0);
  assert.equal(matchPredictions(lookup, [{ ...pred("940GZZLUOXC", 60), destinationNaptanId: "" }], NOW).matched, 0);
});

test("the minute's work: the key only in a header, the feed written, status counts", async () => {
  resetIndex();
  const asked = [];
  const put = {};
  const env = {
    UK_TFL_APP_KEY: "k3y",
    SITE_URL: "https://example.test/",
    LIVE: { put: async (k, v) => (put[k] = v) },
  };
  const fetchFn = async (url, opts) => {
    asked.push([url, opts?.headers?.app_key || null]);
    if (url.endsWith("data/uk/tfl-index.json")) return new Response(JSON.stringify(INDEX));
    const mode = url.match(/Mode\/(\w+)\//)[1];
    return new Response(JSON.stringify(mode === "tube" ? [pred("940GZZLUOXC", 8 * 60)] : []));
  };
  const s = await refreshTfl({ env, fetchFn, now: NOW, encode: encodeTripUpdates });
  assert.equal(s.ok, true, s.error);
  assert.deepEqual([s.predictions, s.matched, s.trips], [1, 1, 1]);
  assert.ok(asked.every(([u]) => !u.includes("k3y")), "the key never in a URL");
  assert.deepEqual(asked.filter(([u]) => u.includes("api.tfl.gov.uk")).map(([, k]) => k), ["k3y", "k3y", "k3y"]);
  const feed = decode(put["uk/rt/tfl_updates.pb"]);
  assert.ok(feed[2]?.length === 1, "one trip update");
  // TfL down: reported, nothing thrown, the old feed left as it was.
  const down = await refreshTfl({ env, fetchFn: async (u) => (u.includes("tfl-index") ? new Response(JSON.stringify(INDEX)) : new Response("", { status: 503 })), now: NOW + 60_000, encode: encodeTripUpdates });
  assert.equal(down.ok, false);
  assert.match(down.error, /HTTP 503/);
});

test("London's cycle hire docks: small rows, closed ones left out; asked every three minutes", async () => {
  const { bikeRows, refreshBikes, BIKES_EVERY_MS, BIKES_KEY } = await import("../src/bikes.js");
  const point = (id, name, lat, lon, props) => ({ id, commonName: name, lat, lon, additionalProperties: Object.entries(props).map(([key, value]) => ({ key, value: String(value) })) });
  const points = [
    point("BikePoints_1", "River Street , Clerkenwell", 51.529163, -0.10997, { Installed: true, Locked: false, NbBikes: 3, NbEBikes: 1, NbEmptyDocks: 12, NbDocks: 19 }),
    point("BikePoints_2", "Locked Dock", 51.5, -0.1, { Installed: true, Locked: true, NbBikes: 5, NbEBikes: 0, NbEmptyDocks: 5 }),
    point("BikePoints_3", "Not There", 51.5, -0.1, { Installed: false, Locked: false, NbBikes: 0, NbEmptyDocks: 0 }),
    point("BikePoints_4", "Abbey Orchard Street, Westminster", 51.49812, -0.13233, { Installed: true, Locked: false, NbBikes: "x", NbEmptyDocks: 20 }),
    { id: "BikePoints_5", commonName: "No place", lat: 0, lon: 0, additionalProperties: [] },
  ];
  assert.deepEqual(bikeRows(points), [
    ["4", "Abbey Orchard Street, Westminster", -13233, 5149812, 0, 0, 20],
    ["1", "River Street, Clerkenwell", -10997, 5152916, 3, 1, 12],
  ]);
  assert.deepEqual(bikeRows(null), []);
  const objects = new Map();
  const env = { LIVE: { put: async (k, v, o) => objects.set(k, { v, o }) }, UK_TFL_APP_KEY: "k1" };
  const state = {};
  const asked = [];
  const fetchFn = async (url, init) => (asked.push([url, init.headers.app_key]), new Response(JSON.stringify(points)));
  const t0 = Date.parse("2026-12-06T10:00:00Z");
  const b = await refreshBikes({ state, env, fetchFn, now: t0 });
  assert.deepEqual([b.ok, b.docks], [true, 2]);
  assert.deepEqual(asked, [["https://api.tfl.gov.uk/BikePoint", "k1"]], "the key in the header, never the URL");
  const doc = JSON.parse(objects.get(BIKES_KEY).v);
  assert.equal(doc.d.length, 2);
  assert.equal(doc.at, t0 / 1000);
  await refreshBikes({ state, env, fetchFn, now: t0 + 60_000 });
  assert.equal(asked.length, 1, "not again within three minutes");
  const bad = await refreshBikes({ state, env, fetchFn: async () => new Response("no", { status: 500 }), now: t0 + BIKES_EVERY_MS });
  assert.equal(bad.ok, false);
  assert.match(bad.error, /HTTP 500/);
});

test("lifts out of service: TfL's message by station; asked every five minutes", async () => {
  const { liftNotices, refreshLifts, LIFTS_KEY, LIFTS_EVERY_MS } = await import("../src/lifts.js");
  const list = [
    { stationUniqueId: "940GZZLUKBN", disruptedLiftUniqueIds: ["940GZZLUKBN-Lift-1"], message: "Kilburn: No Step Free Access -  Step free access is not available due to a faulty lift." },
    { stationUniqueId: "940GZZLUKBN", message: "Kilburn: lift 2 is also out of service." },
    { stationUniqueId: "HUBCYP", message: "Crystal Palace: no step free access to platforms 5 and 6." },
    { stationUniqueId: "bad id!", message: "x" },
    { stationUniqueId: "940GZZLUXXX", message: "" },
  ];
  const s = liftNotices(list);
  assert.deepEqual(Object.keys(s), ["940GZZLUKBN", "HUBCYP"]);
  assert.equal(s["940GZZLUKBN"], "Kilburn: No Step Free Access - Step free access is not available due to a faulty lift. Kilburn: lift 2 is also out of service.");
  const objects = new Map();
  const env = { LIVE: { put: async (k, v) => objects.set(k, v) }, UK_TFL_APP_KEY: "k1" };
  const state = {};
  let asked = 0;
  const fetchFn = async (url) => ((asked += 1), assert.equal(url, "https://api.tfl.gov.uk/Disruptions/Lifts/v2/"), new Response(JSON.stringify(list)));
  const t0 = Date.parse("2026-12-06T10:00:00Z");
  const l = await refreshLifts({ state, env, fetchFn, now: t0 });
  assert.deepEqual([l.ok, l.stations], [true, 2]);
  assert.deepEqual(Object.keys(JSON.parse(objects.get(LIFTS_KEY)).s), ["940GZZLUKBN", "HUBCYP"]);
  await refreshLifts({ state, env, fetchFn, now: t0 + 60_000 });
  assert.equal(asked, 1);
  // None out of service is an answer too (an empty file, not an error).
  const none = await refreshLifts({ state, env, fetchFn: async () => new Response("[]"), now: t0 + LIFTS_EVERY_MS });
  assert.deepEqual([none.ok, none.stations], [true, 0]);
});

test("step-free stations: TfL's lift flag as it is; the DLR and trams whole; no flag, not known", async () => {
  const { stepFreeOf, refreshStepFree, STEPFREE_KEY } = await import("../src/stepfree.js");
  const sp = (id, lift, station) => ({ id, stationNaptan: station, additionalProperties: lift === undefined ? [] : [{ category: "Accessibility", key: "AccessViaLift", value: lift }] });
  const tube = [sp("940GZZLUGPK", "Yes"), sp("940GZZLUFPK", "No"), sp("940GZZLUEUS"), sp("9400ZZLUKSX1", "Yes", "940GZZLUKSX"), sp("bad id!", "Yes")];
  assert.deepEqual(stepFreeOf(tube), { "940GZZLUGPK": 1, "940GZZLUFPK": 0, "940GZZLUKSX": 1 });
  assert.deepEqual(stepFreeOf([sp("940GZZDLABR", "No"), sp("940GZZDLBNK")], true), { "940GZZDLABR": 1, "940GZZDLBNK": 1 }, "every DLR stop");
  const objects = new Map();
  const env = { LIVE: { put: async (k, v) => objects.set(k, v) }, UK_TFL_APP_KEY: "k1" };
  const state = {};
  const asked = [];
  const many = (prefix, lift) => Array.from({ length: 5 }, (_, i) => sp(`${prefix}${i}`, lift));
  const fetchFn = async (url) => {
    asked.push(url.replace("https://api.tfl.gov.uk", ""));
    const line = url.split("/")[4];
    const tag = line.replace(/[^a-z]/g, "").slice(0, 6).toUpperCase();
    return new Response(JSON.stringify(line === "victoria" ? [...many("940GZZLUV", "Yes"), sp("940GZZLUFPK", "No")] : many(`940GZZ${tag}`, line === "dlr" ? "No" : "Yes")));
  };
  const t0 = Date.parse("2026-12-07T04:00:00Z");
  const sf = await refreshStepFree({ state, env, fetchFn, now: t0 });
  assert.equal(sf.ok, true, sf.error);
  assert.equal(asked.length, 13, "eleven Underground lines, the DLR and the trams");
  const doc = JSON.parse(objects.get(STEPFREE_KEY));
  assert.equal(doc.s["940GZZLUFPK"], 0);
  assert.equal(doc.s["940GZZDLR0"], 1, "a DLR stop is step-free whatever its flag");
  await refreshStepFree({ state, env, fetchFn, now: t0 + 3600_000 });
  assert.equal(asked.length, 13, "once a day");
  const bad = await refreshStepFree({ state, env, fetchFn: async () => new Response("no", { status: 500 }), now: t0 + 24 * 3600_000 });
  assert.equal(bad.ok, false);
  assert.ok(objects.has(STEPFREE_KEY), "yesterday's file stays");
});
