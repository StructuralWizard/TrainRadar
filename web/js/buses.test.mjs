import { test } from "node:test";
import assert from "node:assert/strict";
import { BUS_ZOOM, MAX_TILES, busMode, busesGeoJson, busesOffered, compass, findBus, tileUrl, tilesFor } from "./buses.js";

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

test("markers and the card's bus, a route chosen dims the others; the same bus once", () => {
  const row = (id, r, lon, b) => [id, r, lon, 51.5, b, 1795309671, "VJ1", "R" + r, "Arriva London"];
  const tiles = new Map([
    ["1023/681", { b: [row("V1", "38", -0.12, 90), row("V2", "73", -0.13, null)] }],
    ["1023/680", { b: [row("V1", "38", -0.12, 90)] }],
  ]);
  const all = busesGeoJson(tiles);
  assert.equal(all.features.length, 2);
  assert.deepEqual(all.features[0].properties, { id: "V1", r: "38", dim: 0, b: 90 });
  assert.equal("b" in all.features[1].properties, false);
  assert.deepEqual(busesGeoJson(tiles, "38").features.map((f) => f.properties.dim), [0, 1]);
  assert.deepEqual(findBus(tiles, "V2"), { id: "V2", route: "73", lon: -0.13, lat: 51.5, bearing: null, seen: 1795309671, trip: "VJ1", routeId: "R73", operator: "Arriva London" });
  assert.equal(findBus(tiles, "nope"), null);
  assert.deepEqual([compass(0), compass(90), compass(359), compass(-90), compass(null)], [0, 2, 0, 6, null]);
});
