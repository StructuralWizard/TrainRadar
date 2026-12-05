import { test } from "node:test";
import assert from "node:assert/strict";
import { gzipSync } from "node:zlib";
import { londonDate, nextDepartures, resetTimes, serviceMidnightS, shardOf, TIMES_INDEX } from "../src/times.js";
import worker from "../src/index.js";

test("trip shards: FNV-1a modulo 512, as bus-times.py computes them", () => {
  // Same values as tools/uk/bus-times.py's self-test.
  assert.equal(shardOf(""), 0x811c9dc5 % 512);
  assert.equal(shardOf("a"), 0xe40c292c % 512);
  assert.equal(shardOf("VJ_1"), shardOf("VJ_1"));
  assert.ok(shardOf("é") >= 0 && shardOf("é") < 512);
});

test("London's service days: midnight in GMT and in BST, and on the days the clocks change", () => {
  assert.equal(serviceMidnightS("2026-12-01"), Date.UTC(2026, 11, 1) / 1000);
  assert.equal(serviceMidnightS("2026-07-01"), Date.UTC(2026, 6, 1) / 1000 - 3600);
  // 29 March 2026 (clocks forward at 01:00): noon BST less 12 h = 23:00 UTC the day before.
  assert.equal(serviceMidnightS("2026-03-29"), Date.UTC(2026, 2, 28, 23) / 1000);
  assert.equal(londonDate(Date.UTC(2026, 6, 1, 23, 30)), "2026-07-02");
  assert.equal(londonDate(Date.UTC(2026, 11, 1, 23, 30)), "2026-12-01");
});

test("a stop's next departures: today's days only, times past 24:00 from yesterday's services", () => {
  const doc = {
    r: [["38", "Arriva"]],
    h: ["Victoria"],
    d: [
      [8 * 3600 + 20 * 60, 0, 0, 0b01, "today-only-day0"],
      [8 * 3600 + 25 * 60, 0, 0, 0b10, "day1-only"],
      [7 * 3600, 0, 0, 0b01, "gone"],
      [12 * 3600, 0, 0, 0b01, "too-far"],
      [24 * 3600 + 30 * 60, 0, 0, 0b01, "night"],
    ],
  };
  // Tuesday 1 December 2026 08:14 GMT; base = that day.
  const now = Date.UTC(2026, 11, 1, 8, 14) / 1000;
  const b = nextDepartures(doc, "2026-12-01", 16, now);
  assert.deepEqual(b.d.map((x) => x[3]), ["today-only-day0"]);
  assert.equal(b.d[0][0], now + 6 * 60);
  // With the last half hour too (?past=1): nothing more here (07:00 is 74 minutes ago)…
  assert.deepEqual(nextDepartures(doc, "2026-12-01", 16, now, 30 * 60).d.map((x) => x[3]), ["today-only-day0"]);
  // …and at 07:20, the 07:00 that has gone.
  assert.deepEqual(nextDepartures(doc, "2026-12-01", 16, now - 54 * 60, 30 * 60).d.map((x) => x[3]), ["gone", "today-only-day0"]);
  // 00:40 on the 2nd: yesterday's 24:30 has gone, so only today's (day 1) trips.
  const late = Date.UTC(2026, 11, 2, 0, 20) / 1000;
  assert.deepEqual(nextDepartures(doc, "2026-12-01", 16, late).d.map((x) => x[3]), ["night"]);
});

test("the Worker: a stop's board and a trip by byte range from the weekly file", async () => {
  resetTimes();
  const now = Date.now();
  const nowS = Math.floor(now / 1000);
  const today = londonDate(now);
  const secs = nowS + 600 - serviceMidnightS(today);
  // Two files: the stop and the trip in the first, the indexes in the second.
  const files = [[], []];
  const pos = [0, 0];
  let f = 0;
  const put = (doc) => {
    const b = gzipSync(Buffer.from(JSON.stringify(doc)));
    files[f].push(b);
    const at = [f, pos[f], b.length];
    pos[f] += b.length;
    return at;
  };
  const stopAt = put({ r: [["38", "Arriva"]], h: ["Victoria"], d: [[secs, 0, 0, 1, "T1"]] });
  const tripAt = put({ id: "T1", r: ["38", "Arriva"], h: "Victoria", m: 1, s: [["S1", secs, -12800, 5150800]] });
  f = 1;
  const tileAt = put({ S1: stopAt });
  const shards = Array.from({ length: 512 }, () => put({}));
  shards[shardOf("T1")] = put({ T1: tripAt });
  const objects = new Map([
    [TIMES_INDEX, JSON.stringify({ files: ["times-x-0.bin", "times-x-1.bin"], base: today, days: 16, tiles: { "1023/681": tileAt }, shards })],
    ["bus/times/times-x-0.bin", Buffer.concat(files[0])],
    ["bus/times/times-x-1.bin", Buffer.concat(files[1])],
  ]);
  const reads = [];
  const env = {
    BUS_ENABLED: "true",
    UK_BODS_API_KEY: "k",
    LIVE: {
      get: async (k, o) => {
        if (!objects.has(k)) return null;
        const v = objects.get(k);
        const r = o?.range;
        if (r) reads.push(r);
        const b = r ? v.subarray(r.offset, r.offset + r.length) : v;
        return { text: async () => String(b), arrayBuffer: async () => new Uint8Array(b).buffer };
      },
    },
  };
  const cache = new Map();
  globalThis.caches = { default: { match: async (r) => cache.get(r.url)?.clone(), put: async (r, res) => cache.set(r.url, res) } };
  const waits = [];
  const ctx = { waitUntil: (p) => waits.push(p) };
  const get = (p) => worker.fetch(new Request(`https://bus.mytrainradar.com${p}`), env, ctx);
  const res = await get("/v1/stop/11/1023/681/S1");
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("Cache-Control"), "public, max-age=60");
  const board = await res.json();
  assert.deepEqual(board.d, [[nowS + 600, 0, 0, "T1"]]);
  assert.deepEqual(board.r, [["38", "Arriva"]]);
  assert.equal(reads.length, 2, "the tile's stops, then the stop");
  await Promise.all(waits);
  await get("/v1/stop/11/1023/681/S1");
  assert.equal(reads.length, 2, "the second phone from the edge cache");
  assert.deepEqual((await (await get("/v1/stop/11/1023/681/NOPE")).json()).d, [], "an unknown stop: no departures");
  const trip = await (await get("/v1/trip/T1")).json();
  assert.equal(trip.h, "Victoria");
  assert.equal(trip.base, today);
  assert.equal((await get("/v1/trip/T9")).status, 404);
  assert.equal((await get("/v1/stop/12/1/1/S1")).status, 400);
  env.BUS_ENABLED = "false";
  assert.equal((await get("/v1/stop/11/1023/681/S1")).status, 503, "off");
});
