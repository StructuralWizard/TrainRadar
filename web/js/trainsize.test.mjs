import { test } from "node:test";
import assert from "node:assert/strict";
import { scaleExpr, setTrainSize, TRAIN_SIZES, DEFAULT_TRAIN_SIZE } from "./map.js";

test("train size: zoom curves scale their outputs, not their stops", () => {
  assert.deepEqual(scaleExpr(["interpolate", ["linear"], ["zoom"], 4, 0.55, 6, 0.75], 0.5), ["interpolate", ["linear"], ["zoom"], 4, 0.275, 6, 0.375]);
  assert.deepEqual(scaleExpr(["step", ["zoom"], 2, 10, 4], 0.5), ["step", ["zoom"], 1, 10, 2]);
  assert.deepEqual(scaleExpr(["interpolate", ["linear"], ["zoom"], 6, ["case", ["get", "big"], 3, 2.5], 8, 4], 0.5), ["interpolate", ["linear"], ["zoom"], 6, ["case", ["get", "big"], 1.5, 1.25], 8, 2]);
  assert.deepEqual(scaleExpr(["match", ["get", "k"], "a", 2, 4], 0.5), ["match", ["get", "k"], "a", 1, 2]);
  assert.deepEqual(scaleExpr(["get", "w"], 0.5), ["*", ["get", "w"], 0.5]);
  assert.equal(scaleExpr(7, 0.75), 5.25);
});

test("train size: applied from the original sizes, every time", () => {
  const layers = {
    trains: { layout: { "icon-size": ["interpolate", ["linear"], ["zoom"], 4, 0.6, 12, 1.6] }, paint: {} },
    lines: { layout: {}, paint: { "line-width": 4 } },
    "train-labels": { layout: { "text-offset": [2.3, 0] }, paint: {} },
  };
  const map = {
    getLayer: (id) => layers[id],
    getLayoutProperty: (id, p) => layers[id].layout[p],
    getPaintProperty: (id, p) => layers[id].paint[p],
    setLayoutProperty: (id, p, v) => (layers[id].layout[p] = v),
    setPaintProperty: (id, p, v) => (layers[id].paint[p] = v),
  };
  setTrainSize(map, "small");
  assert.equal(layers.lines.paint["line-width"], 2);
  assert.deepEqual(layers.trains.layout["icon-size"].slice(3), [4, 0.3, 12, 0.8]);
  assert.ok(layers["train-labels"].layout["text-offset"][0] < 2.3);
  // Not halved again: each size is worked out from the original.
  setTrainSize(map, "small");
  assert.equal(layers.lines.paint["line-width"], 2);
  setTrainSize(map, "large");
  assert.equal(layers.lines.paint["line-width"], 4);
  assert.deepEqual(layers["train-labels"].layout["text-offset"], [2.3, 0]);
  setTrainSize(map, "nonsense");
  assert.equal(layers.lines.paint["line-width"], 4 * TRAIN_SIZES[DEFAULT_TRAIN_SIZE]);
});

test("overview: the trains start at the overview zoom, the arrows and labels later", async () => {
  const { addOverview, OVERVIEW_ZOOM, ARROW_ZOOM } = await import("./map.js");
  const layers = { trains: { minzoom: 0 }, "trains-ring": { minzoom: ARROW_ZOOM }, "train-labels": { minzoom: 11 } };
  const map = {
    getLayer: (id) => layers[id],
    addSource() {},
    getSource: () => null,
    addLayer(spec) {
      layers[spec.id] = { minzoom: spec.minzoom, maxzoom: spec.maxzoom };
    },
    setLayerZoomRange: (id, min, max) => Object.assign(layers[id], { minzoom: min, maxzoom: max }),
  };
  addOverview(map);
  assert.equal(layers.trains.minzoom, OVERVIEW_ZOOM);
  assert.equal(layers["trains-ring"].minzoom, ARROW_ZOOM);
  assert.equal(layers["train-labels"].minzoom, 11);
});
