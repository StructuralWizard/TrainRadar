import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { INTERFACE, MapView } from "./mapview.js";

test("map interface: main.js uses the map only through it", () => {
  const src = readFileSync(new URL("../main.js", import.meta.url), "utf8");
  const used = new Set([...src.matchAll(/\bmap\??\.([A-Za-z_$][\w$]*)/g)].map((m) => m[1]));
  // "map.js" and "map.md" in comments and imports are file names.
  for (const f of ["js", "md"]) used.delete(f);
  const outside = [...used].filter((m) => !INTERFACE.includes(m));
  assert.deepEqual(outside, [], `main.js calls the map outside js/mapview.js INTERFACE: ${outside.join(", ")}`);
});

test("map interface: every name in it exists on MapView", () => {
  const v = new MapView({});
  for (const name of INTERFACE) assert.ok(name in v, name);
});

test("map interface: the present map gets the same calls as before", () => {
  const calls = [];
  const ml = new Proxy(
    {},
    {
      get: (_, name) =>
        (...args) => {
          calls.push([name, ...args]);
          return name === "getZoom" ? 7 : name === "once" ? "once-result" : undefined;
        },
    },
  );
  const basemap = [];
  const v = new MapView(ml, { setBasemap: (m, k) => basemap.push([m === ml, k]), setLanguage: (m, l) => basemap.push([m === ml, l]) });
  assert.equal(v.getZoom(), 7);
  assert.equal(v.flyTo({ center: [1, 2], zoom: 9 }), v, "chainable like MapLibre");
  v.fitBounds([[0, 0], [1, 1]], { padding: 60 });
  v.setLayoutProperty("trains", "visibility", "none");
  v.setFilter("buses", ["has", "c"]);
  assert.equal(v.once("load"), "once-result", "once returns MapLibre's promise");
  v.getSource("trains");
  v.queryRenderedFeatures([1, 2], { layers: ["trains"] });
  v.setBasemap("satellite");
  v.setLanguage("en");
  assert.deepEqual(calls, [
    ["getZoom"],
    ["flyTo", { center: [1, 2], zoom: 9 }, undefined],
    ["fitBounds", [[0, 0], [1, 1]], { padding: 60 }, undefined],
    ["setLayoutProperty", "trains", "visibility", "none"],
    ["setFilter", "buses", ["has", "c"]],
    ["once", "load"],
    ["getSource", "trains"],
    ["queryRenderedFeatures", [1, 2], { layers: ["trains"] }],
  ]);
  assert.deepEqual(basemap, [[true, "satellite"], [true, "en"]]);
  assert.equal(v.model, ml);
});
