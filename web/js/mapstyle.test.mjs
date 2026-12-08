import { test } from "node:test";
import assert from "node:assert/strict";
import { LAYOUT, ZOOMS, argb, compile, parseColor, translate } from "./mapstyle.js";

const ev = (e, p = {}, z = 10, g = "Point") => compile(e).fn({ p, z, g, id: null });

test("map styles: colours as ARGB", () => {
  assert.deepEqual(parseColor("#15803d"), [21, 128, 61, 1]);
  assert.deepEqual(parseColor("#fff"), [255, 255, 255, 1]);
  assert.deepEqual(parseColor("rgba(29, 78, 216, 0.18)"), [29, 78, 216, 0.18]);
  assert.equal(argb("#ff0000") >>> 0, 0xffff0000);
  assert.equal(argb("#ff0000", 0.5) >>> 0, 0x80ff0000);
  assert.equal(argb("rgba(0,0,0,0)"), 0);
});

test("map styles: the expressions js/map.js uses", () => {
  assert.equal(ev(["get", "c"], { c: 2 }), 2);
  assert.equal(ev(["get", "x"], {}), null);
  assert.equal(ev(["has", "b"], { b: 0 }), true);
  assert.equal(ev(["==", ["get", "s"], 1], { s: 1 }), true);
  assert.equal(ev(["!", ["has", "dim"]], {}), true);
  assert.equal(ev(["case", ["==", ["get", "disused"], true], 0.4, 0.95], { disused: true }), 0.4);
  assert.equal(ev(["match", ["get", "kind"], "strike", "#7c3aed", ["works", "x"], "#f59e0b", "#64748b"], { kind: "x" }), "#f59e0b");
  assert.equal(ev(["coalesce", ["get", "c"], "#dc2626"], {}), "#dc2626");
  assert.equal(ev(["concat", ["get", "a"], "-", ["get", "b"]], { a: "C5", b: 3 }), "C5-3");
  assert.equal(ev(["interpolate", ["linear"], ["zoom"], 5, 2.5, 7, 4]), 4);
  assert.equal(ev(["interpolate", ["linear"], ["zoom"], 5, 2.5, 7, 4], {}, 6), 3.25);
  assert.equal(ev(["step", ["zoom"], "", 15.5, "L"], {}, 16), "L");
  assert.equal(ev(["step", ["zoom"], "", 15.5, "L"], {}, 15), "");
  assert.equal(ev(["all", ["has", "c"], ["any", ["==", ["geometry-type"], "Point"], false]], { c: 1 }), true);
  assert.equal(ev(["==", "s", 1], { s: 1 }), true, "legacy filter");
  assert.equal(ev(["in", "k", "a", "b"], { k: "b" }), true, "legacy in");
  assert.equal(ev(["interpolate", ["exponential", 2], ["zoom"], 4, 3, 6, 10], {}, 5).toFixed(3), (3 + 7 / 3).toFixed(3));
});

const layer = (type, props, extra = {}) => ({ type, minzoom: 0, maxzoom: 24, ...extra, get: (n) => props[n] });
const pt = (lon, lat, properties, id) => ({ type: "Feature", id, geometry: { type: "Point", coordinates: [lon, lat] }, properties });

test("map styles: circles grouped by what their style reads", () => {
  const l = layer("circle", { "circle-color": ["match", ["get", "c"], 0, "#15803d", 1, "#b45309", "#64748b"], "circle-radius": ["interpolate", ["linear"], ["zoom"], 4, 3, 15, 10] }, { filter: ["!=", ["get", "c"], 9] });
  const r = translate(l, [pt(1, 2, { c: 0 }), pt(3, 4, { c: 1 }), pt(5, 6, { c: 0 }), pt(7, 8, { c: 9 })], 10);
  assert.equal(r.payload.kind, "points");
  assert.equal(r.payload.styles.length, 2, "two colours, two styles");
  assert.equal(r.payload.styles[0].r.length, ZOOMS, "radius for every zoom");
  assert.equal(r.payload.styles[0].r[15], 10);
  assert.deepEqual(r.index, [0, 1, 2], "the filtered feature left out");
  assert.deepEqual([...r.payload.data.slice(0, 5)].map((v) => (Number.isNaN(v) ? "NaN" : v)), [1, 2, 0, "NaN", 0]);
  assert.equal(r.payload.data[7], 1, "second feature, second style");
});

test("map styles: symbols carry text, rotation and sort key per feature", () => {
  const l = layer("symbol", { "icon-image": "tr-arrow", "icon-rotate": ["get", "b"], "text-field": ["get", "lb"], "symbol-sort-key": ["get", "k"], "icon-color": ["get", "col"] });
  const r = translate(l, [pt(1, 2, { b: 90, lb: "C5 +3", k: 2, col: "#ff0000" }, "t1")], 10);
  assert.equal(r.payload.texts, "C5 +3");
  assert.equal(r.payload.keys, "t1");
  assert.equal(r.payload.data[3], 90);
  assert.equal(r.payload.data[4], 2);
  assert.equal(r.payload.styles[0].icon, "tr-arrow");
  assert.equal(r.payload.styles[0].icol >>> 0, 0xffff0000);
});

test("map styles: lines and fills flatten their geometry", () => {
  const ln = layer("line", { "line-color": "#0f766e", "line-width": 3 });
  const r = translate(ln, [{ type: "Feature", properties: {}, geometry: { type: "MultiLineString", coordinates: [[[0, 0], [1, 1]], [[2, 2], [3, 3], [4, 4]]] } }], 10);
  assert.deepEqual([...r.payload.data], [0, 2, 2, 0, 0, 1, 1, 3, 2, 2, 3, 3, 4, 4]);
  assert.equal(r.payload.vertices, 5);
  const fl = layer("fill", { "fill-color": "#2563eb", "fill-opacity": 0.12 });
  const f = translate(fl, [{ type: "Feature", properties: {}, geometry: { type: "Polygon", coordinates: [[[0, 0], [1, 0], [1, 1], [0, 0]]] } }], 10);
  assert.equal(f.payload.kind, "fills");
  assert.equal(f.payload.styles[0].col >>> 24, Math.round(0.12 * 255));
});

test("map styles: line labels and heatmaps", () => {
  const ll = layer("symbol", { "symbol-placement": "line", "text-field": ["get", "r"], "text-size": 12 });
  const r = translate(ll, [{ type: "Feature", properties: { r: "12" }, geometry: { type: "LineString", coordinates: [[0, 0], [1, 1]] } }], 15);
  assert.equal(r.payload.kind, "lineLabels");
  assert.equal(r.payload.texts, "12");
  const hm = layer("heatmap", { "heatmap-weight": ["get", "w"], "heatmap-color": ["interpolate", ["linear"], ["heatmap-density"], 0, "rgba(29,78,216,0)", 1, "rgba(29,78,216,0.36)"] });
  const h = translate(hm, [pt(1, 1, { w: 3 })], 8);
  assert.equal(h.payload.kind, "heat");
  assert.equal(h.payload.styles[0].ramp.length, 17);
  assert.equal(h.payload.styles[0].ramp[0] >>> 24, 0);
  assert.equal(h.payload.data[2], 3);
});

test("map styles: layout properties known", () => {
  assert.ok(LAYOUT.has("icon-image") && LAYOUT.has("text-field") && !LAYOUT.has("circle-color"));
});
