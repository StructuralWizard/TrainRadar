import { test } from "node:test";
import assert from "node:assert/strict";
import { providerSaid } from "../src/said.js";
import { FI } from "../src/nordic.js";
import { BE } from "../src/belgium.js";
import { emptyState, runCycle } from "../src/cycle.js";

test("a failed request says what the provider said, without keys", async () => {
  assert.equal(await providerSaid(new Response('{ "statusCode": 403, "message": "Out of call volume quota. Quota will be replenished in 05:12:00." }', { status: 403 })), ' ({ "statusCode": 403, "message": "Out of call volume quota. Quota will be replenished in 05:12:00." })');
  assert.equal(await providerSaid(new Response("<html><body><h1>Bad request</h1> see ?api_key=abc123&x=1</body></html>")), " (Bad request see ?api_key=***&x=1)");
  assert.equal(await providerSaid(new Response("")), "");
});

test("Finland asks for application/protobuf (x-protobuf falls through to /trains/{date}, HTTP 400)", () => {
  const h = FI.headers({});
  assert.equal(h.accept, "application/protobuf");
  assert.equal(h["Digitraffic-User"], "Metranos-TrainRadar");
});

test("Belgium refused: the status says why, the key masked, per feed too", async () => {
  const puts = {};
  const env = { BE_ENABLED: "true", BE_SNCB_KEY: "s3cr3tk3y", LIVE: { put: async (k, v) => (puts[k] = v), get: async () => null } };
  const fetchFn = async () => new Response('{"statusCode":403,"message":"Out of call volume quota for key s3cr3tk3y"}', { status: 403 });
  const state = emptyState();
  await runCycle({ state, env, now: Date.UTC(2026, 11, 1, 3, 10), country: BE, fetchFn });
  const st = JSON.parse(puts["be/rt/status.json"]);
  assert.match(st.error, /HTTP 403 \(.*Out of call volume quota/);
  assert.ok(!st.error.includes("s3cr3tk3y"), st.error);
  const f = Object.values(st.feeds).find((x) => x.ok === false);
  assert.ok(f?.error && !f.error.includes("s3cr3tk3y"), JSON.stringify(st.feeds));
});

test("Belgium's spent quota: no calls until it's replenished", async () => {
  const env = { BE_ENABLED: "true", BE_SNCB_KEY: "k", LIVE: { put: async () => {}, get: async () => null } };
  const now = Date.UTC(2026, 11, 1, 19, 30, 53);
  const fetchFn = async () => new Response('{ "statusCode": 403, "message": "Out of call volume quota. Quota will be replenished in 04:31:37." }', { status: 403 });
  const state = emptyState();
  await runCycle({ state, env, now, country: BE, fetchFn });
  assert.equal(state.nextAt, now + ((4 * 60 + 31) * 60 + 37) * 1000);
});
