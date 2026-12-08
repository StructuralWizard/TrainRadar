import { test } from "node:test";
import assert from "node:assert/strict";
import { MIRRORED, TILE_VERTICES, featuresOf, floatsToBase64, isMirrored, modeOf, nativeMapAvailable, onMapArea, vertexCount } from "./nativemap.js";

const floats = (b64) => {
  const bytes = Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
  return new Float32Array(bytes.buffer);
};

test("native map: float32s cross the bridge as little-endian base64", () => {
  const f = new Float32Array([-0.1278, 51.5074, Number.NaN, 3]);
  const back = floats(floatsToBase64(f));
  assert.equal(back.length, 4);
  assert.ok(Math.abs(back[0] + 0.1278) < 1e-6);
  assert.ok(Math.abs(back[1] - 51.5074) < 1e-5);
  assert.ok(Number.isNaN(back[2]));
  assert.equal(back[3], 3);
  assert.equal(floatsToBase64(new Float32Array(0)), "");
  assert.equal(floats(floatsToBase64(new Float32Array([1, 2, 3]).subarray(1))).length, 2, "a view of a bigger array");
});

test("native map: GeoJSON of any shape as features", () => {
  const pt = { type: "Point", coordinates: [1, 2] };
  assert.equal(featuresOf({ type: "FeatureCollection", features: [{ type: "Feature", geometry: pt }] }).length, 1);
  assert.equal(featuresOf({ type: "Feature", geometry: pt })[0].geometry, pt);
  assert.equal(featuresOf(pt)[0].geometry, pt);
  assert.deepEqual(featuresOf(null), []);
});

test("native map: big line layers go to tiles, the rest on the canvas", () => {
  assert.equal(modeOf({ kind: "points" }), "canvas");
  assert.equal(modeOf({ kind: "lines", vertices: 10 }), "canvas");
  assert.equal(modeOf({ kind: "lines", vertices: TILE_VERTICES + 1 }), "tile");
  assert.equal(modeOf({ kind: "heat", vertices: 1 }), "tile");
  assert.equal(modeOf({ kind: "lineLabels" }), "tile");
  // A small layer of a big source goes to tiles with the rest of its source.
  assert.equal(modeOf({ kind: "lines", vertices: 10 }, TILE_VERTICES + 1), "tile");
  const line = { geometry: { type: "LineString", coordinates: [[0, 0], [1, 1], [2, 2]] } };
  const poly = { geometry: { type: "MultiPolygon", coordinates: [[[[0, 0], [1, 0], [0, 1], [0, 0]]]] } };
  assert.equal(vertexCount([line, poly, { geometry: { type: "Point", coordinates: [0, 0] } }]), 7);
});

test("native map: which layers are drawn natively", () => {
  assert.ok(isMirrored("trains") && isMirrored("buses"));
  assert.ok(!isMirrored("satellite"), "the satellite imagery is Google's own map type");
  assert.ok(isMirrored("track-av-casing", ["track-*"]));
  assert.ok(MIRRORED.length > 0);
});

test("native map: a gesture is the map's only on the map's own area", () => {
  const ctrl = { closest: (sel) => (sel.includes(".maplibregl-ctrl") ? ctrl : null) };
  const canvas = { closest: () => null };
  const button = { closest: () => null };
  const mapEl = { contains: (el) => el === canvas || el === ctrl };
  assert.equal(onMapArea(mapEl, mapEl), true);
  assert.equal(onMapArea(canvas, mapEl), true);
  assert.equal(onMapArea(ctrl, mapEl), false, "MapLibre's own buttons and credits are the page's");
  assert.equal(onMapArea(button, mapEl), false, "a card or chip over the map");
  assert.equal(onMapArea(null, mapEl), false);
});

test("native map: never on the website", async () => {
  assert.equal(await nativeMapAvailable(), false);
});
