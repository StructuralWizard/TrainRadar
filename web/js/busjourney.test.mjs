import { test } from "node:test";
import assert from "node:assert/strict";
import { busGraph, journeyTiles, planBusJourneys, routeHops } from "./busjourney.js";

// A small town. Stops ~500 m apart along each route (0.007° of longitude
// at 51.5° N), a bus every 10 minutes each way, 2 minutes between stops.
//   route 1: A1 A2 A3 A4          (west → east along the top)
//   route 2: A4 B2 B3             (shares A4 with route 1; south)
//   route 3: C1 C2 C3             (C1 is 100 m from B3: a walk)
//   route 4: D1 D2                (far away: meets nothing)
const P = {
  A1: [-0.2, 51.5], A2: [-0.193, 51.5], A3: [-0.186, 51.5], A4: [-0.179, 51.5],
  B2: [-0.179, 51.495], B3: [-0.179, 51.49],
  C1: [-0.1776, 51.49], C2: [-0.17, 51.49], C3: [-0.163, 51.49],
  D1: [-0.1, 51.6], D2: [-0.093, 51.6],
};
const ROUTES = { 1: ["A1", "A2", "A3", "A4"], 2: ["A4", "B2", "B3"], 3: ["C1", "C2", "C3"], 4: ["D1", "D2"] };
const NOW = 1_800_000_000;

function town() {
  const r = Object.keys(ROUTES).map((n) => [n, "Town Buses"]);
  const s = Object.keys(P).map((id) => [id, `Stop ${id}`, Math.round(P[id][0] * 1e5), Math.round(P[id][1] * 1e5), ...Object.keys(ROUTES).flatMap((n, i) => (ROUTES[n].includes(id) ? [i] : []))]);
  const tiles = new Map([["1023/681", { r, l: [], s }]]);
  // Trips: "<route>-<f|b>-<n>", leaving the first stop at NOW + n × 600.
  const trips = new Map();
  const boards = new Map(Object.keys(P).map((id) => [id, { r, h: ["out", "back"], d: [] }]));
  for (const [n, seq] of Object.entries(ROUTES)) {
    for (const [dir, stops] of [["f", seq], ["b", [...seq].reverse()]]) {
      for (let k = 0; k < 12; k++) {
        const id = `${n}-${dir}-${k}`;
        const t0 = NOW + k * 600 + (dir === "b" ? 300 : 0);
        trips.set(id, { s: stops.map((st, i) => [st, 40_000 + i * 120, Math.round(P[st][0] * 1e5), Math.round(P[st][1] * 1e5)]) });
        stops.slice(0, -1).forEach((st, i) => boards.get(st).d.push([t0 + i * 120, Number(n) - 1, dir === "f" ? 0 : 1, id]));
      }
    }
  }
  for (const b of boards.values()) b.d.sort((a, c) => a[0] - c[0]);
  const asked = { board: 0, trip: 0 };
  const io = {
    board: async (stop) => (asked.board++, boards.get(stop.id) || null),
    trip: async (id) => (asked.trip++, trips.get(id) || null),
  };
  return { graph: busGraph(tiles), io, asked };
}

test("the graph: stops, their routes, and the stops near a place", () => {
  const { graph } = town();
  assert.equal(graph.stops.size, 11);
  assert.deepEqual([...graph.stops.get("A4").routes].sort(), ["1|Town Buses", "2|Town Buses"]);
  assert.deepEqual([...graph.routes.get("3|Town Buses")].sort(), ["C1", "C2", "C3"]);
  assert.deepEqual(graph.near(P.B3[0], P.B3[1], 150).map((x) => x.stop.id), ["B3", "C1"]);
});

test("how many buses each route is from the destination", () => {
  const { graph } = town();
  const hops = routeHops(graph, ["C3"], 3);
  assert.equal(hops.get("3|Town Buses"), 0);
  assert.equal(hops.get("2|Town Buses"), 1, "a short walk from B3 to C1");
  assert.equal(hops.get("1|Town Buses"), 2, "shares A4 with route 2");
  assert.ok(!hops.has("4|Town Buses"), "meets nothing");
});

test("a direct journey", async () => {
  const { graph, io } = town();
  const [j] = await planBusJourneys({ graph, from: "A1", to: "A3", nowS: NOW, io });
  assert.equal(j.changes, 0);
  assert.deepEqual(j.legs.map((l) => [l.route, l.from.id, l.to.id]), [["1", "A1", "A3"]]);
  assert.equal(j.dep, NOW);
  assert.equal(j.arr, NOW + 240);
});

test("two changes, one of them on foot; only the routes that can get there are asked", async () => {
  const { graph, io, asked } = town();
  const out = await planBusJourneys({ graph, from: "A1", to: "C3", nowS: NOW, io });
  assert.ok(out.length >= 1);
  const j = out[0];
  assert.equal(j.changes, 2);
  assert.deepEqual(
    j.legs.map((l) => (l.walk ? `walk ${l.from.id}>${l.to.id}` : `${l.route} ${l.from.id}>${l.to.id}`)),
    ["1 A1>A4", "2 A4>B3", "walk B3>C1", "3 C1>C3"],
  );
  // Each ride leaves after the one before arrives (and the walk).
  const rides = j.legs.filter((l) => !l.walk);
  assert.ok(rides[1].dep >= rides[0].arr + 60 && rides[2].dep >= rides[1].arr + 60);
  assert.equal(j.arr, rides[2].arr);
  assert.ok(asked.board <= 12 && asked.trip <= 40, `a modest number of answers asked for: ${JSON.stringify(asked)}`);
});

test("the wrong direction isn't taken; across the road is", async () => {
  const { graph, io } = town();
  // From A3 to A1: only the trips going back call at A3 then A1.
  const [j] = await planBusJourneys({ graph, from: "A3", to: "A1", nowS: NOW, io });
  assert.equal(j.legs[0].head, "back");
  assert.ok(j.legs[0].trip.startsWith("1-b-"));
});

test("no way: too many changes, or nothing meets", async () => {
  const { graph, io } = town();
  assert.deepEqual(await planBusJourneys({ graph, from: "A1", to: "C3", nowS: NOW, io, maxChanges: 1 }), []);
  assert.deepEqual(await planBusJourneys({ graph, from: "A1", to: "D2", nowS: NOW, io }), []);
  assert.deepEqual(await planBusJourneys({ graph, from: "A1", to: "A1", nowS: NOW, io }), []);
});

test("the tiles a journey may need, or too far", () => {
  assert.equal(journeyTiles("1023/681", "1023/681").length, 9);
  assert.equal(journeyTiles("1023/681", "1024/682").length, 16);
  assert.equal(journeyTiles("1023/681", "1040/690"), null);
});

test("across the road from each other: on foot, nothing asked", async () => {
  const { graph, io, asked } = town();
  // B3 and C1 are 100 m apart.
  const got = await planBusJourneys({ graph, from: "B3", to: "C1", nowS: NOW, io });
  assert.equal(got.length, 1);
  assert.equal(got[0].legs.length, 1);
  assert.ok(got[0].legs[0].walk && got[0].legs[0].to.id === "C1");
  assert.equal(got[0].dep, NOW);
  assert.ok(got[0].arr > NOW && got[0].arr < NOW + 180);
  assert.deepEqual(asked, { board: 0, trip: 0 });
});
