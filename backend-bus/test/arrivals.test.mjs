// Run with: node --test backend-bus/test/*.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { arrivals, arrivalsOf, isLondonStop } from "../src/arrivals.js";

const NOW = Date.UTC(2026, 11, 7, 19, 57);
const iso = (min) => new Date(NOW + min * 60_000).toISOString();
const TFL = [
  { lineName: "132", destinationName: "Bexleyheath, Town Centre", expectedArrival: iso(10), vehicleId: "LG71DZY" },
  { lineName: "335", destinationName: "Kidbrooke", expectedArrival: iso(3), vehicleId: "LJ62BXD" },
  { lineName: "132", destinationName: "<b>Bexleyheath</b>", expectedArrival: iso(22) },
  { lineName: "132", destinationName: "Gone", expectedArrival: iso(-5) },
  { lineName: "", destinationName: "No line", expectedArrival: iso(4) },
  { lineName: "N1", destinationName: "Tomorrow", expectedArrival: iso(600) },
  { lineName: "132", expectedArrival: "nonsense" },
];

test("TfL's predictions become rows, soonest first, as plain text", () => {
  const nowS = NOW / 1000;
  assert.deepEqual(arrivalsOf(TFL, nowS), [
    ["335", "Kidbrooke", nowS + 180, "LJ62BXD"],
    ["132", "Bexleyheath, Town Centre", nowS + 600, "LG71DZY"],
    ["132", "bBexleyheath/b", nowS + 1320, ""],
  ]);
  assert.deepEqual(arrivalsOf({ message: "error" }, nowS), []);
  assert.ok(isLondonStop("490010374D") && !isLondonStop("0100BRP90310") && !isLondonStop("490/../x"));
});

test("the Worker asks TfL with the key in a header only, answers once per 20 s, and only for London's stops", async () => {
  const store = new Map();
  globalThis.caches = { default: { match: async (k) => store.get(k.url)?.clone(), put: async (k, r) => void store.set(k.url, r) } };
  const asked = [];
  const fetcher = async (url, init) => (asked.push([url, init.headers]), new Response(JSON.stringify(TFL), { status: 200 }));
  const waits = [];
  const ctx = { waitUntil: (p) => waits.push(p) };
  const env = { UK_TFL_APP_KEY: " k123\n" };
  const r = await arrivals(env, ctx, "490010374D", NOW, fetcher);
  await Promise.all(waits);
  const doc = await r.json();
  assert.equal(doc.a.length, 3);
  assert.equal(asked[0][0], "https://api.tfl.gov.uk/StopPoint/490010374D/Arrivals");
  assert.ok(!asked[0][0].includes("k123"));
  assert.equal(asked[0][1].app_key, "k123");
  await arrivals(env, ctx, "490010374D", NOW + 5000, fetcher);
  assert.equal(asked.length, 1, "the same 20 seconds: from the cache");
  assert.equal((await arrivals(env, ctx, "0100BRP90310", NOW, fetcher)).status, 404);
  assert.equal(asked.length, 1);
  const down = await arrivals(env, ctx, "490000001A", NOW, async () => new Response("", { status: 500 }));
  assert.equal(down.status, 503);
  assert.ok(!JSON.stringify(await down.json()).includes("k123"));
  const unknown = await arrivals(env, ctx, "490000002B", NOW, async () => new Response("", { status: 404 }));
  assert.deepEqual((await unknown.json()).a, []);
});
