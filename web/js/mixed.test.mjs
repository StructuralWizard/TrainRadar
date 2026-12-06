// Run with: node --test web/js/mixed.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { bestOf, journeyOf, metres, planMixed, railLegs, rankJourneys, walkSecs } from "./mixed.js";

const NOW = 1_800_000_000;
// A town with a railway: stations West and East 20 km apart; a village 5 km
// north of West with a bus to it; a suburb 300 m from East.
const STATIONS = [
  { id: "W", name: "West", lon: -1.0, lat: 53.0 },
  { id: "E", name: "East", lon: -0.7, lat: 53.0 },
];
const STOPS = {
  village: { id: "sv", key: "k", name: "Village Green", lon: -1.0, lat: 53.045 },
  west: { id: "sw", key: "k", name: "West Station (Stop A)", lon: -1.0005, lat: 53.0005 },
  east: { id: "se", key: "k", name: "East Station", lon: -0.7005, lat: 53.0005 },
  far: { id: "sf", key: "k", name: "Far Estate", lon: -0.7, lat: 53.05 },
};
const railJourney = (dep, mins = 20) => ({
  dep,
  arr: dep + mins * 60,
  changes: 0,
  steps: [{ kind: "ride", trip_id: `T${dep}`, route: "NT", number: "2A01", headsign: "East", from: "W", from_name: "West", to: "E", to_name: "East", expected_dep: dep, expected_arr: dep + mins * 60, delay: 60 }],
});
const busJourney = (from, to, dep, mins, route = "7") => ({ dep, arr: dep + mins * 60, changes: 0, legs: [{ route, operator: "Town Buses", head: to.name, trip: `B${route}${dep}`, from, to, dep, arr: dep + mins * 60 }] });

function world({ trains = [NOW + 600, NOW + 2400, NOW + 4200] } = {}) {
  const asked = { rail: [], bus: [] };
  const io = {
    stations: STATIONS,
    stopsNear: async (p, m) =>
      Object.values(STOPS)
        .map((s) => ({ ...s, m: metres(p, s) }))
        .filter((s) => s.m <= m)
        .sort((a, b) => a.m - b.m),
    rail: (fromIds, toIds, departS) => {
      asked.rail.push([fromIds, toIds, departS]);
      return fromIds.includes("W") && toIds.includes("E") ? trains.filter((t) => t >= departS).map((t) => railJourney(t)) : [];
    },
    bus: async (a, b, departS) => {
      asked.bus.push([a.id, b.id]);
      // A bus every 15 minutes: village → West in 12 minutes, East → the far estate in 10.
      const next = Math.ceil((departS - NOW) / 900) * 900 + NOW;
      if (a.id === "sv" && b.id === "sw") return [busJourney(a, b, next, 12)];
      if (a.id === "se" && b.id === "sf") return [busJourney(a, b, next, 10, "9")];
      return [];
    },
  };
  return { io, asked };
}

test("walks and the engine's journeys as legs", () => {
  assert.equal(walkSecs(1200), 1300);
  const legs = railLegs(railJourney(NOW + 600), new Map(STATIONS.map((s) => [s.id, s])));
  assert.deepEqual(legs.map((l) => [l.mode, l.route, l.from.id, l.to.id, l.from.lon]), [["rail", "NT", "W", "E", -1.0]]);
  const j = journeyOf([{ walk: true, secs: 300, from: {}, to: {} }, ...legs, { walk: true, secs: 120, from: {}, to: {} }], NOW);
  assert.deepEqual([j.dep, j.arr, j.changes, j.walkS, j.modes], [NOW + 300, NOW + 600 + 1200 + 120, 0, 420, ["rail"]]);
});

test("station to station: the engine's journeys, as they are", async () => {
  const { io, asked } = world();
  const got = await planMixed({ from: { kind: "station", id: "W", ...STATIONS[0] }, to: { kind: "station", id: "E", ...STATIONS[1] }, nowS: NOW, io });
  assert.equal(got.length, 3);
  assert.deepEqual(got[0].legs.map((l) => l.mode || "walk"), ["rail"]);
  assert.deepEqual(asked.rail[0], [["W"], ["E"], NOW]);
});

test("a place a short walk from a station: the walk, then a train that can be caught", async () => {
  const { io } = world();
  // 600 m south of West: 650 s on foot and 2 minutes to the platform.
  const got = await planMixed({ from: { name: "Home", lon: -1.0, lat: 52.9946 }, to: { kind: "station", id: "E", ...STATIONS[1] }, nowS: NOW, io });
  assert.ok(got.length >= 2);
  assert.deepEqual(got[0].legs.map((l) => l.mode || "walk"), ["walk", "rail"]);
  assert.equal(got[0].legs[1].dep, NOW + 2400, "the 10-minute train can't be caught");
  assert.equal(got[0].dep, NOW + 2400 - got[0].legs[0].secs);
});

test("no station near: a bus to the railway, the train, and a bus on from it", async () => {
  const { io, asked } = world();
  const got = await planMixed({ from: { name: "Village", lon: -1.0, lat: 53.0452 }, to: { name: "Far Estate", lon: -0.7, lat: 53.0502 }, nowS: NOW, io });
  assert.ok(got.length >= 1, "a journey is found");
  const j = got[0];
  assert.deepEqual(j.legs.filter((l) => !l.walk).map((l) => `${l.mode}:${l.route}`), ["bus:7", "rail:NT", "bus:9"]);
  assert.equal(j.changes, 2);
  assert.deepEqual(j.modes, ["bus", "rail"]);
  // The bus leaves at +15 min (a 22 m walk first), 12 minutes; the 40-minute train; then the next 9.
  assert.equal(j.legs.find((l) => l.mode === "rail").dep, NOW + 2400);
  assert.ok(j.arr > NOW + 3600 && j.arr < NOW + 3600 + 1800);
  assert.ok(asked.bus.some(([a, b]) => a === "sv" && b === "sw") && asked.bus.some(([a, b]) => a === "se" && b === "sf"));
});

test("near ends are walked; a bus all the way is offered beside the railway", async () => {
  const { io } = world();
  const near = await planMixed({ from: { name: "A", lon: -1.0, lat: 53.0 }, to: { name: "B", lon: -1.0, lat: 53.005 }, nowS: NOW, io });
  assert.deepEqual(near[0].legs.map((l) => !!l.walk), [true]);
  // Village to West station: the bus (the village has no station within a walk).
  const bus = await planMixed({ from: { kind: "stop", ...STOPS.village }, to: { kind: "stop", ...STOPS.west }, nowS: NOW, io });
  assert.deepEqual(bus[0].legs.map((l) => l.mode || "walk"), ["bus"]);
});

test("the best of several, and the ways of ordering them", () => {
  const mk = (dep, arr, changes, walkS, modes, trip) => ({ dep, arr, changes, walkS, modes, legs: [{ mode: modes[0], trip, route: "x", dep, arr }] });
  const a = mk(100, 1000, 0, 600, ["rail"], "a");
  const b = mk(100, 900, 2, 60, ["bus"], "b");
  const worse = mk(90, 1100, 1, 700, ["rail"], "c");
  const list = bestOf([a, b, worse, { ...a }]);
  assert.deepEqual(list.map((j) => j.legs[0].trip), ["b", "a"], "the same rides once; one worse in every way dropped");
  assert.deepEqual(rankJourneys(list, "fewest").map((j) => j.legs[0].trip), ["a", "b"]);
  assert.deepEqual(rankJourneys(list, "walkless").map((j) => j.legs[0].trip), ["b", "a"]);
  assert.deepEqual(rankJourneys(list, "rail").map((j) => j.legs[0].trip), ["a"]);
  assert.deepEqual(rankJourneys(list, "bus").map((j) => j.legs[0].trip), ["b"]);
});
