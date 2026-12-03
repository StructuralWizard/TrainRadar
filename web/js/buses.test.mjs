import { test } from "node:test";
import assert from "node:assert/strict";
import { BUS_ZOOM, MAX_TILES, ROUTE_COLORS, busMode, busesComing, departures, findStop, stopUrl, stopsGeoJson, busesGeoJson, busesOffered, compass, findBus, linesGeoJson, linesUrl, tileUrl, tilesFor } from "./buses.js";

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
  assert.deepEqual(fc.features[0].properties, { r: "38" }, "none chosen: no colour (blue)");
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
