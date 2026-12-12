import { test } from "node:test";
import assert from "node:assert/strict";
import { BE } from "../src/belgium.js";
import { feedFor } from "../src/ireland.js";
import { runCycle, emptyState, nextDelayMs } from "../src/cycle.js";
import { staleMs } from "../src/world.js";

test("Belgium: trip updates every cycle, alerts every twelfth", () => {
  assert.deepEqual([0, 1, 11, 12].map((n) => feedFor(n, BE).name), ["alerts.pb", "trip_updates.pb", "trip_updates.pb", "alerts.pb"]);
});

test("Belgium: the key in its header only, never in the URL or an error", async () => {
  const seen = [];
  const fetchFn = async (url, init) => {
    seen.push({ url, init });
    return new Response("no", { status: 401 });
  };
  const env = { BE_ENABLED: "true", BE_SNCB_KEY: "secret-k", LIVE: { put: async () => {}, get: async () => null } };
  assert.equal(BE.enabled(env), true);
  assert.equal(BE.enabled({ BE_ENABLED: "true" }), false);
  const c = await runCycle({ state: { ...emptyState(), minute: 1 }, env, fetchFn, now: 0, country: BE });
  assert.equal(seen[0].url, "https://api-management-opendata-production.azure-api.net/api/gtfs/feed/nmbssncb/rt/trip-update?format=protobuf");
  assert.equal(seen[0].init.headers["Ocp-Apim-Subscription-Key"], "secret-k");
  assert.ok(!c.error.includes("secret-k"));
});

test("Belgium: a day's calls fit the gateway's 100, spread over the whole day", async () => {
  const fetchFn = async () => new Response(new Uint8Array([10, 5, 10, 3, 50, 46, 48]));
  const env = { BE_ENABLED: "true", BE_SNCB_KEY: "k", LIVE: { put: async () => {}, get: async () => null } };
  const state = emptyState();
  const day = Date.UTC(2026, 11, 13);
  let calls = 0;
  let status;
  for (let now = day; now < day + 86_400_000; now += nextDelayMs(state, BE)) {
    status = await runCycle({ state, env, now, country: BE, fetchFn: (...a) => (calls++, fetchFn(...a)) });
    assert.equal(status.skipped, false);
  }
  assert.equal(calls, 96);
  assert.ok(status.callsToday < 0.9 * status.dailyCap, "no quota alert on a normal day");
  // The pace is in the status, for the checks that tell slow from stopped.
  assert.equal(status.everyMs, 15 * 60_000);
  assert.equal(status.feeds["trip_updates.pb"].everyMs, 15 * 60_000);
  assert.equal(status.feeds["alerts.pb"].everyMs, 3 * 3_600_000);
});

test("world view: Belgium between two calls is live, a country without a pace isn't after 15 minutes", () => {
  assert.equal(staleMs({}), 15 * 60_000);
  assert.ok(staleMs({ everyMs: BE.cycleMs }) > 30 * 60_000);
});
