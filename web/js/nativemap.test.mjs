import { test } from "node:test";
import assert from "node:assert/strict";
import { busesPayload, floatsToBase64, linesPayload, metresBetween, nativeMapAvailable, onMapArea } from "./nativemap.js";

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
});

test("native map: buses as ids, routes and four numbers each", () => {
  const palette = ["#dc2626", "#1d4ed8", "#0f766e"];
  const pt = (lon, lat, properties) => ({ type: "Feature", geometry: { type: "Point", coordinates: [lon, lat] }, properties });
  const p = busesPayload(
    {
      type: "FeatureCollection",
      features: [
        pt(-0.1, 51.5, { id: "a1", r: "9", b: 90 }),
        pt(-0.2, 51.4, { id: "b2", r: "N9", c: "#0f766e" }),
        pt(-0.3, 51.3, { id: "c3", r: "", dim: 1 }),
        pt(Number.NaN, 51.3, { id: "bad", r: "1" }),
      ],
    },
    palette,
  );
  assert.equal(p.ids, "a1\nb2\nc3");
  assert.equal(p.routes, "9\nN9\n");
  assert.deepEqual(p.palette, palette);
  const f = floats(p.data);
  assert.equal(f.length, 12, "the bus without a position is left out");
  assert.equal(f[2], 90);
  assert.equal(f[3], 0, "no route chosen: the buses' red");
  assert.ok(Number.isNaN(f[6]), "no bearing");
  assert.equal(f[7], 2, "a chosen route's colour");
  assert.equal(f[11], 100, "faint");
  assert.equal(busesPayload({ features: [] }, palette).data, "");
});

test("native map: only chosen routes' lines go native", () => {
  const line = (c) => ({ type: "Feature", geometry: { type: "LineString", coordinates: [[-0.1, 51.5], [-0.2, 51.6]] }, properties: c ? { r: "9", c } : { r: "9" } });
  const out = linesPayload({ features: [line("#1d4ed8"), line(null)] });
  assert.equal(out.length, 1);
  assert.equal(out[0].color, "#1d4ed8");
  assert.equal(floats(out[0].data).length, 4);
});

test("native map: accuracy radius in metres", () => {
  const m = metresBetween([-0.1278, 51.5074], [-0.1278, 51.5084]);
  assert.ok(Math.abs(m - 111.2) < 0.5, String(m));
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
