import { test } from "node:test";
import assert from "node:assert/strict";
import { BUS_ZOOM, londonHour, runsAt, coverageGeoJson, coverageUrl, tileBounds, MAX_TILES, ROUTES_ZOOM, ROUTE_COLORS, busMode, busesComing, departures, findBusByTrip, findStop, serviceMidnightS, stopName, stopUrl, tileKeyOf, tripProgress, tripUrl, stopsGeoJson, busesGeoJson, busesOffered, compass, findBus, linesGeoJson, linesUrl, tileUrl, tilesFor , isLondonStop, arrivalsUrl, parseArrivals, withArrivals } from "./buses.js";

test("buses: only in the UK, only with the Worker configured; trains unless chosen", () => {
  assert.equal(busesOffered("uk", "https://bus.example/"), true);
  assert.equal(busesOffered("es", "https://bus.example/"), false);
  assert.equal(busesOffered("uk", ""), false);
  assert.equal(busMode("buses", true), true);
  assert.equal(busMode(null, true), false);
  assert.equal(busMode("buses", false), false, "outside the UK, trains");
});

test("the tiles for a view: zoom 11 ones, from zoom 12, nearest the centre first, a few at most", () => {
  // Central London at zoom 13: one or two tiles, Trafalgar Square's (1023/681) among them.
  const london = [[-0.16, 51.49], [-0.1, 51.52]];
  const tiles = tilesFor(london, 13);
  assert.ok(tiles.includes("1023/681"), tiles.join(" "));
  assert.ok(tiles.length <= 4);
  assert.deepEqual(tilesFor(london, BUS_ZOOM - 0.5), [], "zoomed out: none");
  assert.ok(tilesFor(london, 10.5, ROUTES_ZOOM).length > 0, "with routes chosen: from further out");
  assert.deepEqual(tilesFor(london, 9.5, ROUTES_ZOOM), []);
  assert.equal(tilesFor([[-3, 50], [1, 54]], 12).length, MAX_TILES);
  assert.equal(tileUrl("https://bus.example/", "1023/681"), "https://bus.example/v1/tile/11/1023/681");
});

test("markers and the card's bus, routes chosen in their colours and the others faint; the same bus once", () => {
  const row = (id, r, lon, b) => [id, r, lon, 51.5, b, 1795309671, "VJ1", "R" + r, "Arriva London"];
  const tiles = new Map([
    ["1023/681", { b: [row("V1", "38", -0.12, 90), row("V2", "73", -0.13, null)] }],
    ["1023/680", { b: [row("V1", "38", -0.12, 90)] }],
  ]);
  const all = busesGeoJson(tiles);
  assert.equal(all.features.length, 2);
  assert.deepEqual(all.features[0].properties, { id: "V1", r: "38", b: 90 });
  assert.equal("b" in all.features[1].properties, false);
  const props = (routes) => busesGeoJson(tiles, routes).features.map((f) => [f.properties.r, f.properties.c, f.properties.dim]);
  assert.deepEqual(props(["38"]), [["38", ROUTE_COLORS[0], undefined], ["73", undefined, 1]], "another route's bus faint, to tap");
  assert.deepEqual(props(["73", "38"]), [["38", ROUTE_COLORS[1], undefined], ["73", ROUTE_COLORS[0], undefined]]);
  assert.deepEqual(findBus(tiles, "V2"), { id: "V2", route: "73", lon: -0.13, lat: 51.5, bearing: null, seen: 1795309671, trip: "VJ1", routeId: "R73", operator: "Arriva London" });
  assert.equal(findBus(tiles, "nope"), null);
  assert.deepEqual([compass(0), compass(90), compass(359), compass(-90), compass(null)], [0, 2, 0, 6, null]);
});

test("bus lines: the tile's delta-coded runs as lines, with route numbers; only the chosen routes', in their colours", () => {
  const tiles = new Map([
    ["1023/681", { r: [["38", "Arriva London"], ["73", "Arriva London"]], l: [[0, -12780, 5150810, 10, 5, -20, 0], [1, -12000, 5150000, 100, 0], [1, 1, 2]] }],
  ]);
  const fc = linesGeoJson(tiles);
  assert.equal(fc.features.length, 2, "a run of one point is skipped");
  assert.deepEqual(fc.features[0].geometry.coordinates, [[-0.1278, 51.5081], [-0.1277, 51.50815], [-0.1279, 51.50815]]);
  assert.deepEqual(fc.features.map((f) => f.properties.r), ["38", "73"]);
  assert.deepEqual(fc.features[0].properties, { r: "38" }, "none chosen: no colour (the buses' red)");
  assert.deepEqual(linesGeoJson(tiles, ["38"]).features.map((f) => f.properties), [{ r: "38", c: ROUTE_COLORS[0] }]);
  assert.deepEqual(linesGeoJson(tiles, ["73", "38"]).features.map((f) => f.properties.c), [ROUTE_COLORS[1], ROUTE_COLORS[0]]);
  assert.equal(linesUrl("https://bus.test/", "1023/681"), "https://bus.test/v1/lines/11/1023/681");
});

test("bus stops: from the line tiles, with their routes; only the chosen routes' stops; the buses on their way", () => {
  const lines = new Map([
    ["1023/680", { r: [["38", "Arriva London"], ["73", "Stagecoach"]], l: [], s: [["A1", "Angel", -10000, 5153000, 0, 1], ["B1", "Barnsbury", -10000, 5154000, 1]] }],
    ["1023/681", { r: [["38", "Arriva London"]], l: [], s: [["A1", "Angel", -10000, 5153000, 0]] }],
  ]);
  const fc = stopsGeoJson(lines);
  assert.deepEqual(fc.features.map((f) => [f.properties.id, f.properties.n, f.geometry.coordinates]), [["A1", "Angel", [-0.1, 51.53]], ["B1", "Barnsbury", [-0.1, 51.54]]], "a stop once");
  assert.deepEqual(stopsGeoJson(lines, ["38"]).features.map((f) => f.properties.id), ["A1"], "the 38 doesn't call at Barnsbury");
  const angel = findStop(lines, "A1");
  assert.deepEqual(angel, { id: "A1", key: "1023/680", name: "Angel", lon: -0.1, lat: 51.53, routes: [["38", "Arriva London"], ["73", "Stagecoach"]] });
  assert.equal(findStop(lines, "nope"), null);
  const row = (id, r, lat, b) => [id, r, -0.1, lat, b, 1795309671, "VJ", "R" + r, "Op"];
  const live = new Map([
    ["1023/680", {
      b: [
        row("S", "38", 51.52, 0), // 1.1 km south, heading north: coming
        row("N", "73", 51.535, 180), // 553 m north, heading south: coming, nearest
        row("AWAY", "38", 51.52, 180), // south, heading south: going away
        row("FAR", "73", 51.6, 180), // 7.7 km
        row("OTHER", "12", 51.531, 180), // not a route of the stop
        row("NOHEAD", "38", 51.525, null), // 553 m south, no heading: counted
      ],
    }],
  ]);
  const coming = busesComing(live, angel);
  assert.deepEqual(coming.map((x) => x.bus.id), ["N", "NOHEAD", "S"], "nearest first; not the one going away, too far or of another route");
  assert.ok(Math.abs(coming[2].m - 1110) < 10, coming[2].m);
});

test("a stop's departures: its tile in the URL; from a minute ago on, with route and headsign", () => {
  const tiles = new Map([["1023/681", { r: [["38", "Arriva"]], s: [["490 G", "Trafalgar Sq", -12800, 5150800, 0]] }]]);
  const stop = findStop(tiles, "490 G");
  assert.equal(stop.key, "1023/681");
  assert.equal(stopUrl("https://bus.test/", stop), "https://bus.test/v1/stop/11/1023/681/490%20G");
  const board = { r: [["38", "Arriva"]], h: ["Victoria"], d: [[900, 0, 0, "T0"], [1000, 0, 0, "T1"], [1600, 0, 9, "T2"]] };
  assert.deepEqual(departures(board, 1000), [
    { t: 1000, route: "38", operator: "Arriva", head: "Victoria", trip: "T1" },
    { t: 1600, route: "38", operator: "Arriva", head: "", trip: "T2" },
  ]);
  assert.deepEqual(departures(null, 0), []);
  assert.equal(departures(board, 0, 1).length, 1);
});

test("a live bus against its trip: its delay where it is, and its next stops", () => {
  // Tuesday 1 December 2026 (GMT): a trip from 08:00, a stop every 5 minutes
  // going east along 51.5°N, about 700 m apart.
  const mid = serviceMidnightS("2026-12-01");
  assert.equal(mid, Date.UTC(2026, 11, 1) / 1000);
  assert.equal(serviceMidnightS("2026-07-01"), Date.UTC(2026, 6, 1) / 1000 - 3600, "BST");
  const stops = [0, 1, 2, 3].map((k) => [`S${k}`, 8 * 3600 + k * 300, Math.round((-0.13 + k * 0.01) * 1e5), 5150000]);
  const trip = { id: "T", r: ["38", "Arriva"], h: "Victoria", m: 0b1, base: "2026-12-01", s: stops };
  // Halfway between S1 and S2 at 08:11:30: timetabled there at 08:07:30, so 4 minutes late.
  const seen = mid + 8 * 3600 + 11 * 60 + 30;
  const p = tripProgress(trip, { lon: -0.115, lat: 51.5001, seen }, seen + 20);
  assert.equal(p.at, 1);
  assert.ok(Math.abs(p.delayS - 240) <= 2, String(p.delayS));
  assert.deepEqual(p.next.map((x) => x.id), ["S2", "S3"]);
  assert.equal(p.next[0].sched, mid + 8 * 3600 + 600);
  assert.ok(Math.abs(p.next[0].eta - (mid + 8 * 3600 + 600 + 240)) <= 2);
  // Early: the next stop is never before the fix.
  const early = tripProgress(trip, { lon: -0.1101, lat: 51.5, seen: mid + 8 * 3600 + 400 }, 0);
  assert.ok(early.delayS < 0 && early.next[0].eta >= mid + 8 * 3600 + 400);
  // Not this trip: off the route, a day it doesn't run, hours away.
  assert.equal(tripProgress(trip, { lon: -0.115, lat: 51.51, seen }, seen), null, "1 km off the route");
  assert.equal(tripProgress({ ...trip, m: 0b10 }, { lon: -0.115, lat: 51.5, seen }, seen), null, "runs tomorrow only");
  assert.equal(tripProgress(trip, { lon: -0.115, lat: 51.5, seen: seen + 5 * 3600 }, seen), null, "five hours late: another run");
  assert.equal(tripProgress(null, { lon: 0, lat: 0 }, seen), null);
  // After midnight: yesterday's service day (a 24:10 departure).
  const night = { ...trip, s: stops.map(([id, t, x, y]) => [id, t + 16 * 3600 + 600, x, y]) };
  const at = mid + 24 * 3600 + 600 + 450; // 00:17:30 on the 2nd
  assert.ok(Math.abs(tripProgress(night, { lon: -0.115, lat: 51.5, seen: at }, at).delayS) <= 2);
  assert.equal(tripUrl("https://bus.test/", "VJ 1/2"), "https://bus.test/v1/trip/VJ%201%2F2");
});

test("a bus by its trip, a stop's name, and a place's tile", () => {
  const busTiles = new Map([["1023/681", { b: [["v1", "38", -0.12, 51.5, 90, 100, "T1", "R", "Arriva"], ["v2", "73", -0.12, 51.5, 90, 100, "", "R", "X"]] }]]);
  assert.equal(findBusByTrip(busTiles, "T1").id, "v1");
  assert.equal(findBusByTrip(busTiles, "T9"), null);
  assert.equal(findBusByTrip(busTiles, ""), null, "buses without a trip aren't matched to departures without one");
  const lineTiles = new Map([["1023/681", { s: [["490S1", "Trafalgar Square", -12800, 5150800, 0]] }]]);
  assert.equal(stopName(lineTiles, "490S1"), "Trafalgar Square");
  assert.equal(stopName(lineTiles, "nope"), null);
  assert.equal(tileKeyOf(-0.1281, 51.508), "1023/681");
});

test("where the buses are, zoomed out: a square per tile with its weight", () => {
  assert.equal(coverageUrl("https://bus.test/"), "https://bus.test/v1/coverage");
  const [w, s, e, n] = tileBounds(1023, 681);
  assert.ok(w < -0.1281 && e > -0.1281 && s < 51.508 && n > 51.508, "Trafalgar Square is in its tile");
  assert.ok(Math.abs(e - w - 360 / 2048) < 1e-9);
  const fc = coverageGeoJson({ z: 11, t: "1023/681:9 1024/681:3 junk 5/5:x" });
  assert.equal(fc.features.length, 2);
  assert.deepEqual(fc.features.map((f) => f.properties.w), [9, 3]);
  assert.equal(fc.features[0].geometry.coordinates[0].length, 5);
  assert.deepEqual(coverageGeoJson(null).features, []);
});

test("only the routes that run at this hour are drawn; a chosen one always", () => {
  const day = (1 << 7) | (1 << 8);
  const night = (1 << 23) | (1 << 0) | (1 << 1);
  const tiles = new Map([["1023/681", { r: [["73", "Arriva", day], ["N73", "Arriva", night], ["X5", "Stagecoach", 0], ["38", "Arriva"]], l: [[0, -12900, 5150800, 200, 0], [1, -12900, 5150700, 200, 0], [2, -12900, 5150600, 200, 0], [3, -12900, 5150500, 200, 0]] }]]);
  const drawn = (routes, hour) => linesGeoJson(tiles, routes, hour).features.map((f) => f.properties.r);
  assert.deepEqual(drawn([], 8), ["73", "X5", "38"], "by day: no night bus; routes without hours stay");
  assert.deepEqual(drawn([], 1), ["N73", "X5", "38"], "at 1 am: the night bus, not the day's");
  assert.deepEqual(drawn([], null), ["73", "N73", "X5", "38"], "no hour asked: every route");
  assert.deepEqual(drawn(["73"], 1), ["73"], "a chosen route is drawn at any hour");
  assert.ok(runsAt(["N73", "Arriva", night], 23) && !runsAt(["N73", "Arriva", night], 12));
  assert.equal(londonHour(Date.UTC(2026, 11, 4, 1, 30)), 1, "GMT");
  assert.equal(londonHour(Date.UTC(2026, 6, 4, 23, 30)), 0, "BST");
});

test("a tile and its eight neighbours", async () => {
  const { tilesAround } = await import("./buses.js");
  const a = tilesAround("1023/681");
  assert.equal(a.length, 9);
  assert.ok(a.includes("1023/681") && a.includes("1022/680") && a.includes("1024/682"));
});

test("London's notices for routes at a place: diversions first, none outside London", async () => {
  const { routeNotices, inLondon } = await import("./buses.js");
  const doc = { at: 1, r: { 1: [["notice", "Delays.", 0], ["diversion", "On diversion.", 99]], N9: [["closure", "Stop closed.", 0]] } };
  assert.ok(inLondon(-0.12, 51.5) && !inLondon(-2.24, 53.48));
  assert.deepEqual(routeNotices(doc, ["1", "n9", "1", "38"], -0.12, 51.5), [
    { route: "1", kind: "diversion", text: "On diversion.", until: 99, src: "tfl" },
    { route: "n9", kind: "closure", text: "Stop closed.", until: 0, src: "tfl" },
    { route: "1", kind: "notice", text: "Delays.", until: 0, src: "tfl" },
  ]);
  assert.deepEqual(routeNotices(doc, ["1"], -2.24, 53.48), [], "Manchester's route 1 isn't TfL's");
  assert.deepEqual(routeNotices(null, ["1"], -0.12, 51.5), []);
});

test("night routes: any of 01:00 to 04:59", async () => {
  const { runsAt, NIGHT } = await import("./buses.js");
  const at = (...hours) => hours.reduce((m, h) => m | (1 << h), 0);
  assert.ok(runsAt(["N9", "x", at(0, 1, 2, 3, 4)], NIGHT));
  assert.ok(runsAt(["25", "x", at(4, 5, 6, 23)], NIGHT), "starts at 4");
  assert.ok(!runsAt(["73", "x", at(0, 5, 6, 12, 23)], NIGHT), "a day route, to midnight and from 5");
  assert.ok(runsAt(["1", "x"], NIGHT), "hours not known: drawn");
});

test("a stop's letter from its name", async () => {
  const { stopLetter } = await import("./buses.js");
  assert.equal(stopLetter("Trafalgar Square (Stop S)"), "S");
  assert.equal(stopLetter("Victoria Bus Station Stand b"), "B");
  assert.equal(stopLetter("High Street (Stop 12)"), "12");
  assert.equal(stopLetter("Balham Station"), "");
  assert.equal(stopLetter("Bus Stop Lane"), "");
  assert.equal(stopLetter(""), "");
});

test("the coverage as points at the tiles' centres, for a soft shade", async () => {
  const { coveragePoints, tileBounds } = await import("./buses.js");
  const fc = coveragePoints({ z: 11, t: "1023/681:9 junk" });
  const [w, s, e, n] = tileBounds(1023, 681, 11);
  assert.equal(fc.features.length, 1);
  assert.deepEqual(fc.features[0].geometry.coordinates, [(w + e) / 2, (s + n) / 2]);
  assert.equal(fc.features[0].properties.w, 9);
});

test("the buses inside the view, each once", async () => {
  const { busesInView } = await import("./buses.js");
  const row = (id, lon, lat) => [id, "38", lon, lat, 0, 0, "", "", ""];
  const tiles = new Map([
    ["a", { b: [row("V1", -0.128, 51.508), row("V2", -0.2, 51.6), row("V3", NaN, 51.5)] }],
    ["b", { b: [row("V1", -0.128, 51.508), row("V4", -0.12, 51.51)] }],
  ]);
  const view = [-0.14, 51.5, -0.11, 51.52];
  assert.deepEqual(busesInView(tiles, view).map((b) => b.id), ["V1", "V4"]);
  assert.deepEqual(busesInView(tiles, null).map((b) => b.id), ["V1", "V2", "V4"], "no view: every bus");
});

test("the routes of some buses in order, and the stops nearest a place", async () => {
  const { routesOf, nearestStops } = await import("./buses.js");
  assert.deepEqual(routesOf([{ route: "73" }, { route: "N9" }, { route: "9" }, { route: "" }, { route: "73" }, { route: "X5" }, { route: "10" }]), ["9", "10", "73", "N9", "X5"]);
  const tiles = new Map([
    ["1023/681", { s: [["a", "Near", -12810, 5150800], ["b", "Far", -10000, 5150000], ["c", "Nearer", -12800, 5150810]] }],
    ["1023/680", { s: [["a", "Near", -12810, 5150800]] }],
  ]);
  const near = nearestStops(tiles, -0.128, 51.5081, 3, 500);
  assert.deepEqual(near.map((s) => s.id), ["c", "a"], "nearest first, each once, none past the limit");
  assert.equal(near[0].key, "1023/681");
  assert.ok(near[0].m < 5 && near[1].m > 5);
});

test("the search: what is asked, and its answer", async () => {
  const { searchUrl, searchable, parseBusSearch, parseBusStopFavs, parseBusRouteFavs } = await import("./buses.js");
  assert.equal(searchUrl("https://b/", " Trafalgar Sq ", [-0.1281, 51.508]), "https://b/v1/search?q=Trafalgar%20Sq&near=-0.1,51.5");
  assert.equal(searchUrl("https://b/", "38"), "https://b/v1/search?q=38");
  assert.deepEqual(["38", "n2", "tra", "st pauls", "a", "ab cd", "5"].map(searchable), [true, true, true, true, false, false, true]);
  const got = parseBusSearch({ s: [["490S", "Trafalgar Square (Stop S)", -0.1281, 51.508], ["bad"], [1, "x", 0, 0]], r: [["38", "Arriva", -0.1, 51.53], ["", "x", 0, 0]] });
  assert.deepEqual(got.stops, [{ id: "490S", key: "1023/681", name: "Trafalgar Square (Stop S)", lon: -0.1281, lat: 51.508 }]);
  assert.deepEqual(got.routes, [{ route: "38", operator: "Arriva", lon: -0.1, lat: 51.53 }]);
  assert.deepEqual(parseBusSearch(null), { stops: [], routes: [] });
  assert.equal(parseBusStopFavs('[{"id":"a","name":"A","lon":-0.1281,"lat":51.508},{"id":"<b>","lon":0,"lat":0},{"id":"c"}]').length, 1);
  assert.deepEqual(parseBusRouteFavs('[{"route":"38","operator":"Arriva","lon":-0.1,"lat":51.5},{"route":"","lon":0,"lat":0}]'), [{ route: "38", operator: "Arriva", lon: -0.1, lat: 51.5 }]);
  assert.deepEqual(parseBusRouteFavs("nope"), []);
});

test("a bus whose trip isn't known: the trip of its route that fits where it is", async () => {
  const { guessTrip, routeStopsNear, tripsAboutNow } = await import("./buses.js");
  const today = new Date().toLocaleDateString("en-CA", { timeZone: "Europe/London" });
  const noon = Date.parse(`${today}T12:00:00Z`);
  const offset = (Date.parse(new Date(noon).toLocaleString("sv-SE", { timeZone: "Europe/London" }).replace(" ", "T") + "Z") - noon) / 1000;
  const midnight = noon / 1000 - offset - 12 * 3600;
  const now = Math.round(Date.now() / 1000);
  const t0 = now - midnight;
  // Eastbound along 51.5: A (-0.13) → B (-0.12) → C (-0.11), 2 minutes apart.
  const east = (start) => ({ base: today, m: 1, h: "East", s: [["A", start, -13000, 5150000], ["B", start + 120, -12000, 5150000], ["C", start + 240, -11000, 5150000]] });
  const west = (start) => ({ base: today, m: 1, h: "West", s: [["C2", start, -11000, 5150000], ["B2", start + 120, -12000, 5150000], ["A2", start + 240, -13000, 5150000]] });
  // The bus is halfway between A and B, heading east.
  const bus = { id: "V", route: "132", lon: -0.125, lat: 51.5, bearing: 90, seen: now };
  const trips = [
    { id: "late", doc: east(t0 - 60 - 600) }, // would be 10 minutes late
    { id: "fits", doc: east(t0 - 60 - 120) }, // 2 minutes late
    { id: "back", doc: west(t0 - 180) }, // on time, but the other way
    { id: "far", doc: east(t0 - 60 - 3 * 3600) }, // hours ago
  ];
  assert.equal(guessTrip(bus, trips, now).id, "fits");
  assert.equal(guessTrip({ ...bus, bearing: 270 }, trips, now).id, "back", "heading west: the trip back");
  assert.equal(guessTrip({ ...bus, bearing: 0 }, trips, now).id, "back", "no heading (0): the nearest its timetable");
  assert.equal(guessTrip({ ...bus, lat: 51.52 }, trips, now), null, "off the line");
  assert.equal(guessTrip(bus, [trips[3]], now), null, "none about now");
  // Its route's stops: the two nearest and the two after them from 400 m on.
  const stop = (id, lon, ...r) => [id, `Stop ${id}`, lon, 5150000, ...r];
  const tiles = new Map([["1023/681", { r: [["132", "Go Ahead London"], ["9", "X"]], s: [stop("A", -12700, 0), stop("B", -12400, 0, 1), stop("N", -12500, 1), stop("C", -11500, 0), stop("D", -11000, 0), stop("E", -10800, 0), stop("Z", -2000, 0)] }]]);
  assert.deepEqual(routeStopsNear(tiles, bus).map((s) => s.id), ["B", "A", "C", "D"], "none of another route, none far");
  const board = { r: [["132", "G"], ["9", "X"]], d: [[now - 3000, 0, 0, "old"], [now - 600, 0, 0, "t1"], [now + 60, 0, 0, "t2"], [now + 120, 1, 0, "other"], [now + 3000, 0, 0, "later"]] };
  assert.deepEqual(tripsAboutNow(board, "132", now), ["t2", "t1"]);
});

test("England's notices hold near where they are, for the routes and the stop they name", async () => {
  const { routeNotices } = await import("./buses.js");
  const doc = {
    r: { 1: [["diversion", "London's route 1 is diverted.", 0]] },
    e: [
      ["closure", "Meadow Street closed.", 1800000000, -1.485, 53.395, 4, ["31", "31A"], ["370010101"]],
      ["diversion", "Route 1 diverted in Sheffield.", 0, -1.47, 53.38, 5, ["1"], []],
      ["bogus", "An odd kind.", 0, -1.47, 53.38, 5, ["1"], []],
      ["notice", "Malformed"],
    ],
  };
  // In Sheffield: its own route 1 (not London's), the diversion first.
  const sheff = routeNotices(doc, ["1", "31a"], -1.48, 53.39);
  assert.deepEqual(sheff.map((n) => [n.route, n.kind, n.src]), [["1", "diversion", "bods"], ["31a", "closure", "bods"], ["1", "notice", "bods"]]);
  assert.equal(sheff[1].until, 1800000000);
  // In London: TfL's route 1 only; Sheffield's is far away.
  assert.deepEqual(routeNotices(doc, ["1"], -0.12, 51.5).map((n) => [n.text, n.src]), [["London's route 1 is diverted.", "tfl"]]);
  // A stop the notice names, whatever its routes; no route to show then.
  assert.deepEqual(routeNotices(doc, ["99"], -1.49, 53.39, "370010101").map((n) => [n.route, n.kind]), [["", "closure"]]);
  assert.deepEqual(routeNotices(doc, ["99"], -1.49, 53.39, "other"), []);
  // Too far from the notice: nothing, even for the same number.
  assert.deepEqual(routeNotices(doc, ["31"], -2.24, 53.48), []);
  assert.deepEqual(routeNotices(null, ["1"], -1.48, 53.39), []);
});

test("London's cycle hire docks as points", async () => {
  const { bikesGeoJson, BIKES_ZOOM } = await import("./buses.js");
  assert.equal(BIKES_ZOOM, BUS_ZOOM, "the docks show from the zoom the buses do");
  const fc = bikesGeoJson({ at: 1, d: [["1", "River Street, Clerkenwell", -10997, 5152916, 3, 1, 12], ["bad"], ["2", "Empty", -10000, 5150000, 0, 0, 20]] });
  assert.equal(fc.features.length, 2);
  assert.deepEqual(fc.features[0].properties, { id: "1", name: "River Street, Clerkenwell", bikes: 3, ebikes: 1, spaces: 12, n: "3" });
  assert.deepEqual(fc.features[0].geometry.coordinates, [-0.10997, 51.52916]);
  assert.deepEqual(bikesGeoJson(null).features, []);
});

test("the places saved for journeys", async () => {
  const { parseJourneyPlaces } = await import("./buses.js");
  const got = parseJourneyPlaces('[{"kind":"place","name":"SW1A 1AA","lon":-0.14159,"lat":51.50101},{"kind":"stop","id":"490S1","key":"1023/681","name":"Trafalgar Square","lon":-0.129,"lat":51.5076},{"kind":"odd","name":"Work","lon":-2.2,"lat":53.5,"key":"../x"},{"name":"","lon":0,"lat":0},{"name":"No place"}]');
  assert.deepEqual(got.map((p) => [p.kind, p.id, p.key, p.name]), [["place", null, null, "SW1A 1AA"], ["stop", "490S1", "1023/681", "Trafalgar Square"], ["place", null, null, "Work"]]);
  assert.deepEqual(parseJourneyPlaces("nope"), []);
});

test("London stops: TfL's predicted arrivals come first-hand; the timetable only where TfL says nothing", () => {
  assert.ok(isLondonStop("490010374D") && !isLondonStop("0100BRP90310"));
  assert.equal(arrivalsUrl("https://bus.example/", "490010374D"), "https://bus.example/v1/arrivals/490010374D");
  const now = 1_796_673_400;
  const arrivals = parseArrivals({ a: [["132", "Bexleyheath, Town Centre", now + 180, "LG71DZY"], ["132", "Bexleyheath, Town Centre", now + 960], ["335", "Kidbrooke", now + 600, "X"], "bad", [1, 2, 3]] });
  assert.equal(arrivals.length, 3);
  // The timetable: a 132 in 16 min (the same bus as TfL's), one in 28 and
  // one in 45; a 335 in 2 min that TfL doesn't predict (gone, or not
  // running); a 486 TfL says nothing about.
  const row = (route, min) => ({ t: now + min * 60, route, operator: "", head: "x", trip: `${route}-${min}` });
  const list = [row("335", 2), row("486", 5), row("132", 16), row("132", 28), row("132", 45)];
  const out = withArrivals(list, arrivals, now);
  assert.deepEqual(out.map((d) => [d.route, Math.round((d.t - now) / 60), !!d.live?.tfl]), [
    ["132", 3, true],
    ["486", 5, false],
    ["335", 10, true],
    ["132", 16, true],
    ["132", 28, false],
    ["132", 45, false],
  ]);
  assert.equal(out[0].live.eta, now + 180);
  // Nothing from TfL: the timetable as it is.
  assert.deepEqual(withArrivals(list, [], now), list);
});

test("the WebView app takes only the saved stops the native app wrote", async () => {
  const { reconcileBusStopFavs, parseBusStopFavs } = await import("./buses.js");
  const stop = (id, name) => ({ id, name, lon: -0.1276, lat: 51.5074 });
  const local = parseBusStopFavs(JSON.stringify([stop("490S", "Trafalgar Square")]));
  const native = JSON.stringify([stop("490X", "Whitehall"), stop("490S", "Trafalgar Square")]);
  const none = { adopt: null, write: null, mark: null };

  // The native app saved a stop: its list is taken, and the copy marked as read.
  const taken = reconcileBusStopFavs({ by: "native", shared: native, local, first: true });
  assert.deepEqual(taken.adopt.map((s) => s.id), ["490X", "490S"]);
  assert.equal(taken.mark, "web");
  // …and nothing is written over it first: the old startup write would have lost "490X".
  assert.equal(taken.write, null);
  // The same on coming back to the app.
  assert.deepEqual(reconcileBusStopFavs({ by: "native", shared: native, local }).adopt.map((s) => s.id), ["490X", "490S"]);
  // The native app forgot every stop: an empty list is a list, and is taken.
  assert.deepEqual(reconcileBusStopFavs({ by: "native", shared: "[]", local }).adopt, []);

  // The copy is this app's own, or nobody's yet: never read back, even when it differs (a stale copy undoes nothing).
  assert.deepEqual(reconcileBusStopFavs({ by: "web", shared: native, local }), none);
  assert.deepEqual(reconcileBusStopFavs({ by: null, shared: native, local }), none);
  // At start it is written from here, as before (stops saved before the widget existed)…
  assert.deepEqual(reconcileBusStopFavs({ by: "web", shared: null, local, first: true }), { ...none, write: JSON.stringify(local) });
  assert.deepEqual(reconcileBusStopFavs({ by: null, shared: null, local, first: true }), { ...none, write: JSON.stringify(local) });
  // …unless there is nothing to write.
  assert.deepEqual(reconcileBusStopFavs({ by: null, shared: null, local: [], first: true }), none);

  // Marked native but the copy is missing: nothing happens, and nothing is written over it.
  assert.deepEqual(reconcileBusStopFavs({ by: "native", shared: null, local, first: true }), none);
  // Rubbish in a native-marked copy is left alone: never taken as "no stops".
  assert.deepEqual(reconcileBusStopFavs({ by: "native", shared: "{not json", local }), none);
  assert.deepEqual(reconcileBusStopFavs({ by: "native", shared: '{"id":"490X"}', local }), none);
});

test("the saved bus routes are published at start, and taken only when the native app wrote them", async () => {
  const { reconcileBusRouteFavs, parseBusRouteFavs } = await import("./buses.js");
  const local = parseBusRouteFavs(JSON.stringify([{ route: "38", operator: "Arriva London", lon: -0.12, lat: 51.5 }]));
  const native = JSON.stringify([{ route: "73", operator: "Arriva London", lon: -0.1, lat: 51.53 }, { route: "38", operator: "Arriva London", lon: -0.12, lat: 51.5 }]);
  const none = { adopt: null, write: null, mark: null };
  // At start the list is published and marked, an empty one too: the native app saves only once the mark is there.
  assert.deepEqual(reconcileBusRouteFavs({ by: null, shared: null, local, first: true }), { adopt: null, write: JSON.stringify(local), mark: "web" });
  assert.deepEqual(reconcileBusRouteFavs({ by: null, shared: null, local: [], first: true }), { adopt: null, write: "[]", mark: "web" });
  assert.deepEqual(reconcileBusRouteFavs({ by: "web", shared: null, local, first: true }), { adopt: null, write: JSON.stringify(local), mark: "web" });
  // On coming back, with nothing from the native app: nothing happens.
  assert.deepEqual(reconcileBusRouteFavs({ by: "web", shared: native, local }), none);
  // The native app saved a route: its list is taken, at start too, and never written over first.
  const taken = reconcileBusRouteFavs({ by: "native", shared: native, local, first: true });
  assert.deepEqual(taken.adopt.map((r) => r.route), ["73", "38"]);
  assert.equal(taken.write, null);
  assert.equal(taken.mark, "web");
  // A copy that doesn't read as a list is left alone.
  assert.deepEqual(reconcileBusRouteFavs({ by: "native", shared: "{oops", local }), none);
});

test("the area London's docks cover, to shade zoomed out: every dock inside, none far from one", async () => {
  const { bikesAreaGeoJson, bikesGeoJson } = await import("./buses.js");
  // A lopsided town: a block of docks and an arm to the east.
  const d = [];
  for (let x = 0; x < 8; x++) for (let y = 0; y < 5; y++) d.push([`${x}/${y}`, "", -14000 + x * 400, 5150000 + y * 300, 1, 0, 1]);
  for (let x = 1; x < 6; x++) d.push([`arm${x}`, "", -10800 + x * 900, 5150600, 1, 0, 1]);
  const docks = bikesGeoJson({ d });
  const { features } = bikesAreaGeoJson(docks);
  assert.equal(features.length, 1);
  const ring = features[0].geometry.coordinates[0];
  assert.equal(ring.length, 37);
  assert.deepEqual(ring[0], ring[36], "closed");
  const inside = ([x, y]) => ring.slice(1).reduce((c, [x2, y2], i) => {
    const [x1, y1] = ring[i];
    return y1 > y !== y2 > y && x < ((x2 - x1) * (y - y1)) / (y2 - y1) + x1 ? !c : c;
  }, false);
  for (const f of docks.features) assert.ok(inside(f.geometry.coordinates), f.properties.id);
  assert.ok(!inside([-0.07, 51.53]), "north of the arm: no docks, no shade");
  // Too few docks for an area, or no file.
  assert.deepEqual(bikesAreaGeoJson(bikesGeoJson({ d: d.slice(0, 2) })).features, []);
  assert.deepEqual(bikesAreaGeoJson(bikesGeoJson(null)).features, []);
});
