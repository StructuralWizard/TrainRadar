// Run with: node --test backend-reports/test/*.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { ACCESS_DAILY, ACCESS_KEEP_MS, accessNonce, forgetAccess, pruneAccess, publishAccess, validateAccess, vote } from "../src/access.js";
import { handle } from "../src/index.js";

const NOW = Date.UTC(2026, 11, 7, 8, 0);
const TOKEN = "abcdefghijklmnopqrstuvwx";
const body = (o = {}) => ({ country: "uk", station: "940GZZDLBNK", v: 1, at: NOW, token: TOKEN, integrity: "x.y.z", ...o });
const opts = { countries: ["uk"], now: NOW };

test("a step-free answer is checked field by field; nothing else is kept", () => {
  assert.deepEqual(validateAccess(body({ lat: 51.5, note: "no" }), opts).access, { station: "940GZZDLBNK", v: 1, at: NOW });
  assert.equal(validateAccess(body({ country: "es" }), opts).error, "country");
  assert.equal(validateAccess(body({ station: "<b>" }), opts).error, "station");
  assert.equal(validateAccess(body({ v: "1" }), opts).error, "answer");
  assert.equal(validateAccess(body({ at: NOW - 10 * 60_000 }), opts).error, "time");
  assert.equal(validateAccess(body({ token: "short" }), opts).error, "token");
  assert.equal(validateAccess(body({ integrity: "" }), opts).error, "integrity");
  assert.equal(accessNonce(body({ v: 0 })), `access|uk|940GZZDLBNK|0|${NOW}|${TOKEN}`);
});

test("an answer shows once three more phones say it than the other; a phone's latest answer counts", () => {
  const votes = {};
  for (const h of ["a", "b"]) assert.equal(vote(votes, h, { station: "S1", v: 1 }, NOW), null);
  assert.deepEqual(publishAccess(votes, NOW).s, {});
  vote(votes, "c", { station: "S1", v: 1 }, NOW);
  assert.deepEqual(publishAccess(votes, NOW).s, { S1: 1 });
  // One phone disagrees: three no longer lead.
  vote(votes, "d", { station: "S1", v: 0 }, NOW);
  assert.deepEqual(publishAccess(votes, NOW).s, {});
  // "a" answering again doesn't count twice; changing its mind does.
  vote(votes, "a", { station: "S1", v: 1 }, NOW);
  assert.deepEqual(publishAccess(votes, NOW).s, {});
  for (const h of ["a", "b", "c", "e", "f"]) vote(votes, h, { station: "S1", v: 0 }, NOW);
  assert.deepEqual(publishAccess(votes, NOW).s, { S1: 0 });
  const doc = publishAccess(votes, NOW);
  assert.deepEqual(Object.keys(doc).sort(), ["at", "on", "s"]);
});

test("ten stations a day per phone; answers go after six months; a phone's can be deleted", () => {
  const votes = {};
  for (let i = 0; i < ACCESS_DAILY; i++) assert.equal(vote(votes, "a", { station: `S${i}`, v: 1 }, NOW), null);
  assert.equal(vote(votes, "a", { station: "S99", v: 1 }, NOW), "daily");
  assert.equal(vote(votes, "a", { station: "S0", v: 0 }, NOW), null, "changing an answer is allowed");
  assert.equal(vote(votes, "a", { station: "S99", v: 1 }, NOW + 25 * 3600_000), null);
  assert.equal(forgetAccess(votes, "a"), ACCESS_DAILY + 1);
  assert.deepEqual(votes, {});
  for (const h of ["a", "b", "c"]) vote(votes, h, { station: "S1", v: 1 }, NOW);
  assert.deepEqual(publishAccess(votes, NOW + ACCESS_KEEP_MS).s, {});
  assert.deepEqual(pruneAccess(votes, NOW + ACCESS_KEEP_MS), {});
});

test("the Worker refuses step-free answers while off, and checks the body before Google is asked", async () => {
  const post = (b, env) => handle(new Request("https://reports.example/v1/reports/access", { method: "POST", body: JSON.stringify(b) }), env, () => assert.fail("no request expected"));
  assert.equal((await post(body({ at: Date.now() }), { REPORTS_ENABLED: "false", REPORT_COUNTRIES: "uk" })).status, 503);
  const on = { REPORTS_ENABLED: "true", PLAY_INTEGRITY_CREDENTIALS: "{}", REPORT_COUNTRIES: "uk" };
  const r = await post(body({ at: Date.now(), v: 2 }), on);
  assert.equal(r.status, 400);
  assert.equal((await r.json()).error, "answer");
});
