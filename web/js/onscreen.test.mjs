import { test } from "node:test";
import assert from "node:assert/strict";
import { countInView, delayedInView, inBounds } from "./onscreen.js";

const LONDON = [-0.5, 51.3, 0.3, 51.7];

test("a point inside the view, also across the antimeridian", () => {
  assert.ok(inBounds(-0.12, 51.5, LONDON));
  assert.ok(!inBounds(-2.24, 53.48, LONDON), "Manchester");
  assert.ok(!inBounds(-0.12, 52, LONDON));
  const fiji = [170, -20, -170, -10];
  assert.ok(inBounds(178, -17, fiji) && inBounds(-178, -17, fiji) && !inBounds(0, -17, fiji));
});

test("the trains in view by delay class; timetable-only ones apart", () => {
  // lon, lat, class, bearing, age, flags
  const pos = [
    -0.12, 51.5, 0, 0, 0, 0, // London, on time
    -0.1, 51.52, 2, 0, 0, 0, // London, 15+ min
    -0.11, 51.51, 3, 0, 0, 4, // London, by timetable only
    -2.24, 53.48, 1, 0, 0, 0, // Manchester, 5–14 min
  ];
  assert.deepEqual(countInView(pos, LONDON), { c: [1, 0, 1, 0], live: 2, scheduled: 1 });
  assert.deepEqual(countInView(pos, null), { c: [1, 1, 1, 0], live: 3, scheduled: 1 }, "no view: every train");
  assert.deepEqual(countInView([], LONDON), { c: [0, 0, 0, 0], live: 0, scheduled: 0 });
});

test("the delayed list keeps its order, only the trains in view", () => {
  const list = [
    { number: "1B84", lon: -0.03, lat: 53.56, delay: 2760 }, // Cleethorpes
    { number: "2C66", lon: -0.16, lat: 51.52, delay: 600 },
    { number: "9S46", lon: -0.12, lat: 51.53, delay: 300 },
  ];
  assert.deepEqual(delayedInView(list, LONDON).map((t) => t.number), ["2C66", "9S46"]);
  assert.equal(delayedInView(list, LONDON, 1).length, 1);
  assert.equal(delayedInView(list, null).length, 3);
});
