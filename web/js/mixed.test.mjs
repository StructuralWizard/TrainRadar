// Run with: node --test web/js/mixed.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { bestOf, bridgeLinks, isStepFree, taxiLinks, journeyOf, journeyStep, metres, planMixed, railLegs, rankJourneys, tripForAlerts, walkSecs } from "./mixed.js";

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

test("on the way: the step in hand by the clock", () => {
  const A = { name: "Home" }, B = { name: "Stop B" }, C = { name: "West" }, D = { name: "East" }, E = { name: "Office" };
  const legs = [
    { walk: true, from: A, to: B, secs: 300 },
    { mode: "bus", route: "7", from: B, to: C, dep: 1000, arr: 1600 },
    { walk: true, from: C, to: C, secs: 120 },
    { mode: "rail", route: "NT", from: C, to: D, dep: 2000, arr: 3200 },
    { walk: true, from: D, to: E, secs: 240 },
  ];
  const j = journeyOf(legs, 0);
  const at = (t) => { const s = journeyStep(j, t); return [s.phase, s.i, s.at]; };
  assert.deepEqual(at(650), ["walk", 0, 1000], "before the first walk: it ends when the bus leaves");
  assert.deepEqual(at(800), ["walk", 0, 1000]);
  assert.deepEqual(at(1200), ["ride", 1, 1600]);
  assert.deepEqual(at(1650), ["walk", 2, 1720], "the walk between: from the bus's arrival");
  assert.deepEqual(at(1800), ["wait", 3, 2000]);
  assert.deepEqual(at(2500), ["ride", 3, 3200]);
  assert.deepEqual(at(3300), ["walk", 4, 3440]);
  assert.deepEqual(at(3500)[0], "done");
  assert.equal(journeyStep({ legs: [] }, 5).phase, "done");
});

test("step-free: no station known to have no lift; something known, or no train at all", () => {
  const flags = { GPK: 1, FPK: 0, KSX: 1 };
  const sf = (id) => flags[id];
  const rail = (from, to) => ({ mode: "rail", from: { id: from }, to: { id: to }, dep: 0, arr: 1 });
  const j = (...legs) => ({ arr: 1, legs });
  assert.equal(isStepFree(j(rail("GPK", "KSX")), sf), true);
  assert.equal(isStepFree(j(rail("GPK", "FPK")), sf), false, "Finsbury Park has no lift");
  assert.equal(isStepFree(j(rail("GPK", "LEEDS")), sf), true, "a station not known doesn't count against it");
  assert.equal(isStepFree(j(rail("YORK", "LEEDS")), sf), false, "nothing known of it at all");
  assert.equal(isStepFree(j({ mode: "bus", from: {}, to: {} }, { walk: true }), sf), true, "buses and walks only");
  const list = [j(rail("GPK", "FPK")), j(rail("GPK", "KSX")), j({ walk: true, secs: 60 })];
  assert.deepEqual(rankJourneys(list, "stepfree", { stepFree: sf }).map((x) => x.legs[0].to?.id), ["KSX"]);
});

test("taxis: links that open the operator's app or site; Uber's and Gett's carry the two places", () => {
  const from = { name: "Trafalgar Square (Stop S)", lon: -0.129, lat: 51.5076 };
  const to = { name: "SW1E 5", lon: -0.136, lat: 51.5035 };
  const web = taxiLinks(from, to);
  assert.deepEqual(web.map((l) => [l.name, l.places]), [["Uber", true], ["Bolt", false], ["FREENOW", false], ["Gett", false]]);
  const uber = new URL(web[0].href);
  assert.equal(uber.origin + uber.pathname, "https://m.uber.com/ul/");
  assert.deepEqual([uber.searchParams.get("action"), uber.searchParams.get("pickup[latitude]"), uber.searchParams.get("dropoff[longitude]"), uber.searchParams.get("dropoff[nickname]")], ["setPickup", "51.507600", "-0.136000", "SW1E 5"]);
  assert.ok(web.every((l) => l.href.startsWith("https://")), "on the web, https links only");
  const app = taxiLinks(from, to, { app: true });
  assert.equal(app[3].href, "gett://order?pickup_latitude=51.507600&pickup_longitude=-0.129000&dropoff_latitude=51.503500&dropoff_longitude=-0.136000");
  assert.deepEqual(taxiLinks(from, { name: "x" }), []);
});

test("a bus between two trains: the engine's pair, the bus planner's ride, and the search again", async () => {
  // West and East aren't joined by rail; Mid One (on West's line) and Mid
  // Two (on East's) are 3 km apart, with a bus between their stops.
  const stations = [
    { id: "W", name: "West", lon: -1.0, lat: 53.0 },
    { id: "M1", name: "Mid One", lon: -0.85, lat: 53.0 },
    { id: "M2", name: "Mid Two", lon: -0.85, lat: 53.027 },
    { id: "E", name: "East", lon: -0.7, lat: 53.027 },
  ];
  const stops = [
    { id: "s1", key: "k", name: "Mid One Station", lon: -0.8505, lat: 53.0003 },
    { id: "s2", key: "k", name: "Mid Two Station", lon: -0.8505, lat: 53.0273 },
  ];
  const ride = (from, to, dep, arr, trip) => ({ kind: "ride", trip_id: trip, route: "NT", number: trip, headsign: to, from, from_name: from, to, to_name: to, expected_dep: dep, expected_arr: arr, delay: null });
  const asked = [];
  const io = {
    stations,
    stopsNear: async (p, m) => stops.map((x) => ({ ...x, m: metres(p, x) })).filter((x) => x.m <= m).sort((a, b) => a.m - b.m),
    bridges: (fromIds, toIds, departS) => (asked.push(["bridges", fromIds, toIds]), [{ from: "M1", to: "M2", ready: departS + 900 }]),
    bus: async (a, b, departS) => (a.id === "s1" && b.id === "s2" ? [0, 600].map((w) => busJourney(a, b, departS + 120 + w, 12)) : []),
    rail: (fromIds, toIds, departS, links = "") => {
      asked.push(["rail", links]);
      if (!links) return [];
      const [from, to, dep, arr] = links.split("\n")[0].split("\t");
      return [{ dep: departS + 300, arr: Number(arr) + 1200, changes: 2, steps: [ride("W", "M1", departS + 300, departS + 900, "1A"), { kind: "link", index: 0, from, to, dep: Number(dep), arr: Number(arr) }, ride("M2", "E", Number(arr) + 300, Number(arr) + 1200, "2B")] }];
    },
  };
  const from = { kind: "station", ...stations[0] };
  const to = { kind: "station", ...stations[3] };
  const js = await planMixed({ from, to, nowS: NOW, io });
  assert.equal(js.length, 1);
  assert.deepEqual(js[0].legs.filter((l) => !l.walk).map((l) => l.mode), ["rail", "bus", "rail"]);
  assert.deepEqual(js[0].legs.map((l) => (l.walk ? `walk ${l.to.name}` : `${l.from.name} → ${l.to.name}`)), ["West → Mid One", "walk Mid One Station", "Mid One Station → Mid Two Station", "walk Mid Two", "Mid Two → East"]);
  assert.equal(js[0].changes, 2);
  // The link handed to the engine: station to station, the walks and the
  // time to and from the platforms inside.
  const stationById = new Map(stations.map((x) => [x.id, x]));
  const links = await bridgeLinks({ io, stationById, fromIds: ["W"], toIds: ["E"], depart: NOW });
  assert.equal(links.length, 2);
  const walk1 = walkSecs(metres(stations[1], stops[0]));
  assert.equal(links[0].dep, NOW + 900 + walk1 + 120 + 120 - walk1 - 120);
  assert.ok(links[0].arr > links[0].dep + 12 * 60);
  assert.deepEqual([links[0].from, links[0].to], ["M1", "M2"]);
  // Short journeys don't ask for bridges at all.
  asked.length = 0;
  await planMixed({ from, to: { kind: "station", ...stations[1], lon: -0.96 }, nowS: NOW, io: { ...io, stations: [stations[0], { ...stations[1], lon: -0.96 }] } });
  assert.ok(!asked.some((a) => a[0] === "bridges"));
});

test("a journey for the app's get-off alerts: a leg per ride, where and when to say it", () => {
  const legs = [
    { walk: true, from: {}, to: { name: "Stop B", lon: -1, lat: 53 }, secs: 300 },
    { mode: "bus", route: "7", head: "West", from: { name: "Stop B" }, to: { name: "West Station", lon: -1.0005, lat: 53.0005 }, dep: 1000, arr: 1600.4 },
    { mode: "rail", route: "NT", from: { name: "West" }, to: { name: "East", lon: -0.7, lat: 53 }, dep: 2000, arr: 3200 },
    { mode: "bus", route: "9", from: { name: "East" }, to: { name: "Nowhere" }, dep: 3300, arr: 3900 },
  ];
  const trip = tripForAlerts({ legs }, "On the way", (l) => ({ title: `Get off at ${l.to.name}`, text: `${l.route}` }));
  assert.equal(trip.ongoing, "On the way");
  assert.deepEqual(trip.legs.map((l) => [l.name, l.arr, l.near, l.title, l.text]), [["West Station", 1600, 350, "Get off at West Station", "7"], ["East", 3200, 1200, "Get off at East", "NT"]], "a ride whose stop has no place is left out");
  assert.equal(tripForAlerts({ legs: [legs[0]] }, "x", () => ({})), null);
});
