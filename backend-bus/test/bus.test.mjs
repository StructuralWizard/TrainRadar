import { test } from "node:test";
import assert from "node:assert/strict";
import { ENGLAND, fetchFeed, parseFeed } from "../src/bods.js";
import { inEngland, index, tileBody, tileOf } from "../src/tiles.js";
import { DAILY_CAP, EVERY_MS, MAX_BACKOFF_MS, SLOW_MS, emptyState, nextDelayMs, poll, status } from "../src/live.js";
import worker, { BusLive, LINES_INDEX, coverageWeight, resetLines } from "../src/index.js";

// A tiny protobuf writer for test feeds.
const enc = new TextEncoder();
const varint = (n) => {
  const out = [];
  do {
    let b = n & 0x7f;
    n = Math.floor(n / 128);
    if (n) b |= 0x80;
    out.push(b);
  } while (n);
  return out;
};
const bytes = (field, b) => [...varint((field << 3) | 2), ...varint(b.length), ...b];
const string = (field, s) => bytes(field, [...enc.encode(s)]);
const int = (field, n) => [...varint(field << 3), ...varint(n)];
const f32 = (field, v) => {
  const b = new Uint8Array(4);
  new DataView(b.buffer).setFloat32(0, v, true);
  return [...varint((field << 3) | 5), ...b];
};
const bus = ({ id = "e1", vehicle = "V1", trip = "VJ1", route = "R38", lat = 51.508, lon = -0.1281, bearing = 90, ts }) =>
  bytes(2, [
    ...string(1, id),
    ...bytes(4, [
      ...bytes(1, [...string(1, trip), ...string(5, route), ...int(6, 1)]),
      ...bytes(2, [...f32(1, lat), ...f32(2, lon), ...f32(3, bearing)]),
      ...int(5, ts),
      ...bytes(8, [...string(1, vehicle)]),
    ]),
  ]);
const feed = (at, ...buses) => Uint8Array.from([...bytes(1, [...string(1, "2.0"), ...int(3, at)]), ...buses.flat()]);

// Monday 30 November 2026, 08:14:00 in London (GMT in winter).
const NOW = Date.UTC(2026, 10, 30, 8, 14, 0);
const NOW_S = NOW / 1000;

test("a GTFS-Realtime feed's buses: id, trip, route, direction, position, bearing, time", () => {
  const { at, buses } = parseFeed(feed(NOW_S - 2, bus({ ts: NOW_S - 10 }), bytes(2, [...string(1, "no-vehicle")])));
  assert.equal(at, NOW_S - 2);
  assert.equal(buses.length, 1);
  const b = buses[0];
  assert.deepEqual([b.id, b.trip, b.route, b.dir, b.ts, Math.round(b.bearing)], ["V1", "VJ1", "R38", 1, NOW_S - 10, 90]);
  assert.ok(Math.abs(b.lat - 51.508) < 1e-4 && Math.abs(b.lon + 0.1281) < 1e-4);
});

test("tiles: zoom 11, England's range; buses seen in the last 5 minutes, with route numbers", () => {
  // Trafalgar Square: zoom-11 tile 1023/681.
  assert.deepEqual(tileOf(-0.1281, 51.508), [1023, 681]);
  assert.ok(inEngland(1023, 681));
  assert.ok(!inEngland(0, 0));
  const { buses } = parseFeed(feed(NOW_S, bus({ ts: NOW_S - 30 }), bus({ id: "e2", vehicle: "V2", ts: NOW_S - 600 }), bus({ id: "e3", vehicle: "V3", route: "R?", lat: 53.48, lon: -2.24, ts: NOW_S })));
  const tiles = index(buses, NOW_S, { R38: ["38", "Arriva London"] });
  assert.equal(tiles.size, 2, "London and Manchester; the stale bus dropped");
  const rows = tiles.get("1023/681");
  assert.equal(rows.length, 1);
  assert.deepEqual([rows[0][0], rows[0][1], rows[0][4], rows[0][6], rows[0][7], rows[0][8]], ["V1", "38", 90, "VJ1", "R38", "Arriva London"]);
  const manchester = [...tiles.entries()].find(([k]) => k !== "1023/681")[1][0];
  assert.deepEqual([manchester[1], manchester[8]], ["", ""], "an unknown route: no number");
  assert.deepEqual(JSON.parse(tileBody(NOW_S, 1023, 681, rows)).b.length, 1);
});

test("the key: only in the URL's api_key, never in an error; England's box always asked", async () => {
  const asked = [];
  const env = { UK_BODS_API_KEY: " s3cr3t/key \n" };
  await fetchFeed(env, async (url) => (asked.push(url), new Response(feed(NOW_S))));
  assert.match(asked[0], /boundingBox=-6\.5,49\.8,2,55\.9&api_key=s3cr3t%2Fkey$/);
  assert.equal(ENGLAND.length, 4);
  for (const answer of [() => new Response("forbidden s3cr3t/key", { status: 403 }), () => Promise.reject(new TypeError("fetch failed s3cr3t"))]) {
    const e = await fetchFeed(env, answer).catch((x) => x);
    assert.ok(!e.message.includes("s3cr3t"), e.message);
    assert.match(e.message, /^\/api\/v1\/gtfsrtdatafeed\/: (HTTP 403|network error)$/);
  }
  await assert.rejects(fetchFeed({}, async () => new Response("")), /no UK_BODS_API_KEY/);
});

test("polling: 20 s by day, 60 s at night or while unchanged, backing off on errors, a daily cap", async () => {
  const env = { UK_BODS_API_KEY: "k" };
  const state = emptyState();
  let answer = () => new Response(feed(NOW_S, bus({ ts: NOW_S })));
  const fetchFn = async () => answer();
  assert.ok(await poll({ state, env, now: NOW, fetchFn }));
  assert.equal(nextDelayMs(state, NOW), EVERY_MS);
  assert.equal(state.buses, 1);
  // The same feed again: nothing changed, so slower.
  await poll({ state, env, now: NOW + EVERY_MS, fetchFn });
  assert.equal(state.unchanged, true);
  assert.equal(nextDelayMs(state, NOW + EVERY_MS), SLOW_MS);
  // 02:00 in London: night.
  const night = Date.UTC(2026, 10, 30, 2, 0, 0);
  assert.equal(nextDelayMs({ ...emptyState() }, night), SLOW_MS);
  // Failures: 20, 40, 80 s… up to 15 minutes; one success resets it.
  answer = () => new Response("", { status: 503 });
  const delays = [];
  for (let i = 0; i < 8; i++) {
    assert.equal(await poll({ state, env, now: NOW + i * 1000, fetchFn }), null);
    delays.push(nextDelayMs(state, NOW));
  }
  assert.deepEqual(delays.slice(0, 3), [20_000, 40_000, 80_000]);
  assert.equal(delays.at(-1), MAX_BACKOFF_MS);
  const st = status(state, NOW, 0);
  assert.equal(st.ok, false);
  assert.match(st.error, /HTTP 503/);
  assert.equal(st.failingSince, new Date(NOW).toISOString());
  assert.equal(st.feeds["vehicles.pb"].ok, false);
  answer = () => new Response(feed(NOW_S + 60, bus({ ts: NOW_S + 60 })));
  await poll({ state, env, now: NOW + 60_000, fetchFn });
  assert.equal(status(state, NOW + 60_000).ok, true);
  assert.equal(state.failures, 0);
  // The cap: no call once reached, until London's next day.
  state.callsToday = DAILY_CAP;
  let called = false;
  assert.equal(await poll({ state, env, now: NOW + 70_000, fetchFn: async () => ((called = true), answer()) }), null);
  assert.equal(called, false);
  assert.equal(nextDelayMs(state, NOW + 70_000), MAX_BACKOFF_MS);
  await poll({ state, env, now: NOW + 24 * 3600_000, fetchFn: async () => ((called = true), answer()) });
  assert.equal(called, true);
  assert.equal(state.callsToday, 1);
});

// The Worker and its object, with stand-ins for Cloudflare's bindings.
function fakeCloudflare(env) {
  const stored = new Map();
  let alarm = null;
  const ctx = {
    storage: {
      get: async (k) => stored.get(k),
      put: async (k, v) => stored.set(k, structuredClone(v)),
      getAlarm: async () => alarm,
      setAlarm: async (t) => (alarm = t),
    },
  };
  const object = new BusLive(ctx, env);
  env.BUS_LIVE = { idFromName: (n) => n, get: () => ({ fetch: (u) => object.fetch(new Request(u)) }) };
  const cache = new Map();
  globalThis.caches = { default: { match: async (r) => cache.get(r.url)?.clone(), put: async (r, res) => cache.set(r.url, res) } };
  return { object, cache, alarm: () => alarm };
}

test("the Worker: off by default; tiles from the object through the edge cache; status", async () => {
  const puts = {};
  const env = { BUS_ENABLED: "false", UK_BODS_API_KEY: "k", LIVE: { put: async (k, v) => (puts[k] = v) } };
  const { object, cache, alarm } = fakeCloudflare(env);
  const waits = [];
  const ctx = { waitUntil: (p) => waits.push(p) };
  const get = (path) => worker.fetch(new Request(`https://bus.mytrainradar.com${path}`), env, ctx);
  assert.equal((await get("/v1/tile/11/1023/681")).status, 503, "off: no tiles");
  assert.equal((await get("/v1/status")).status, 200);
  env.BUS_ENABLED = "true";
  await worker.scheduled({}, env);
  assert.ok(alarm(), "the cron arms the alarm");
  // One poll, with a stand-in for BODS and the site's route numbers.
  const realFetch = globalThis.fetch;
  globalThis.fetch = async (url) =>
    String(url).includes("bus-routes.json") ? new Response(JSON.stringify({ routes: { R38: ["38"] } })) : new Response(feed(Math.round(Date.now() / 1000), bus({ ts: Math.round(Date.now() / 1000) })));
  try {
    await object.alarm();
  } finally {
    globalThis.fetch = realFetch;
  }
  assert.ok(puts["bus/rt/status.json"], "status for ops");
  const res = await get("/v1/tile/11/1023/681");
  assert.equal(res.headers.get("Cache-Control"), "public, max-age=15");
  assert.equal(res.headers.get("Access-Control-Allow-Origin"), "*");
  const tile = await res.json();
  assert.equal(tile.b.length, 1);
  assert.equal(tile.b[0][1], "38");
  await Promise.all(waits);
  assert.equal(cache.size, 1, "cached for the next phones");
  assert.equal((await (await get("/v1/tile/11/1023/681")).json()).b.length, 1);
  assert.equal((await (await get("/v1/tile/11/0/0")).json()).b.length, 0, "outside England: empty");
  assert.equal((await get("/v1/tile/12/1/1")).status, 400);
  const st = await (await get("/v1/status")).json();
  assert.equal(st.ok, true);
  assert.equal(st.buses, 1);
  assert.equal(st.routes, 1);
});

test("route numbers: tried again every 15 minutes until they load, then daily", async () => {
  const env = { BUS_ENABLED: "true", UK_BODS_API_KEY: "k", SITE_URL: "https://site.test/" };
  const { object } = fakeCloudflare(env);
  const realFetch = globalThis.fetch;
  let routesThere = false;
  let asked = 0;
  globalThis.fetch = async () => (asked++, routesThere ? new Response(JSON.stringify({ routes: { R38: ["38", "Arriva London"] } })) : new Response("", { status: 404 }));
  try {
    const t0 = Date.now();
    await object.loadRoutes(t0);
    assert.equal(object.routesCount, 0);
    await object.loadRoutes(t0 + 10 * 60_000);
    assert.equal(asked, 1, "not again within 15 minutes");
    routesThere = true;
    await object.loadRoutes(t0 + 16 * 60_000);
    assert.equal(object.routesCount, 1, "loaded on the retry");
    await object.loadRoutes(t0 + 60 * 60_000);
    assert.equal(asked, 2, "then once a day");
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("bus lines: one tile by byte range from the weekly file, cached for a day", async () => {
  resetLines();
  const env = { BUS_ENABLED: "true", UK_BODS_API_KEY: "k" };
  const { cache } = fakeCloudflare(env);
  const a = JSON.stringify({ z: 11, x: 1023, y: 681, r: [["38", "Arriva London"]], l: [[0, -12780, 5150810, 10, 5]] });
  const b = JSON.stringify({ z: 11, x: 1024, y: 681, r: [], l: [] });
  const file = a + b;
  const objects = new Map();
  const ranges = [];
  env.LIVE = {
    get: async (k, opts) => {
      if (!objects.has(k)) return null;
      const v = objects.get(k);
      const r = opts?.range;
      if (r) ranges.push(r);
      return { text: async () => (r ? v.slice(r.offset, r.offset + r.length) : v) };
    },
  };
  const waits = [];
  const ctx = { waitUntil: (p) => waits.push(p) };
  const get = (path) => worker.fetch(new Request(`https://bus.mytrainradar.com${path}`), env, ctx);
  assert.equal((await get("/v1/lines/11/1023/681")).status, 404, "no index yet");
  resetLines();
  objects.set(LINES_INDEX, JSON.stringify({ file: "lines-abc.json", tiles: { "1023/681": [0, a.length], "1024/681": [a.length, b.length] } }));
  objects.set("bus/lines/lines-abc.json", file);
  const res = await get("/v1/lines/11/1023/681");
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("Cache-Control"), "public, max-age=86400");
  assert.deepEqual(await res.json(), JSON.parse(a));
  assert.deepEqual(ranges, [{ offset: 0, length: a.length }]);
  await Promise.all(waits);
  assert.equal(cache.size, 1);
  await get("/v1/lines/11/1023/681");
  assert.equal(ranges.length, 1, "the second phone from the edge cache");
  assert.deepEqual((await (await get("/v1/lines/11/1030/690")).json()).l, [], "a tile without lines: empty");
  assert.deepEqual((await (await get("/v1/lines/11/0/0")).json()).l, [], "outside England: empty");
  // Where the routes are, for the map zoomed out: each tile and its weight.
  const cov = await get("/v1/coverage");
  assert.equal(cov.headers.get("Cache-Control"), "public, max-age=86400");
  const doc = await cov.json();
  assert.equal(doc.z, 11);
  assert.deepEqual(doc.t.split(" ").map((x) => x.split(":")[0]), ["1023/681", "1024/681"]);
  assert.ok(doc.t.split(" ").every((x) => /^\d+\/\d+:[1-9]$/.test(x)), doc.t);
  env.BUS_ENABLED = "false";
  assert.equal((await get("/v1/lines/11/1023/681")).status, 503, "off");
  assert.equal((await get("/v1/coverage")).status, 503, "off");
});

test("coverage weights: 1 for a hamlet's tile, 9 for the busiest, in between by a log scale", () => {
  assert.equal(coverageWeight(137, 454142), 1);
  assert.equal(coverageWeight(454142, 454142), 9);
  const mid = coverageWeight(13768, 454142);
  assert.ok(mid >= 3 && mid <= 5, String(mid));
  assert.ok(coverageWeight(72906, 454142) > mid);
  assert.equal(coverageWeight(0, 0), 1);
});
