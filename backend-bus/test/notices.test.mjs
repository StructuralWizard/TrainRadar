import { test } from "node:test";
import assert from "node:assert/strict";
import { noticeKind, noticesOf } from "../src/notices.js";

test("what a notice is about, from its words", () => {
  assert.equal(noticeKind("ROUTE 1 is on diversion towards Canada Water due to works."), "diversion");
  assert.equal(noticeKind("Buses will divert via Crowndale Road."), "diversion");
  assert.equal(noticeKind("Blackwall Tunnel: The tunnel will be closed southbound."), "closure");
  assert.equal(noticeKind("Stop K is not served."), "closure");
  assert.equal(noticeKind("Route 38: delays of up to 20 minutes."), "notice");
});

test("TfL's status → notices by route: good service, repeats and past ones left out", () => {
  const now = Date.parse("2026-12-04T09:00:00Z") / 1000;
  const lines = [
    { id: "1", name: "1", lineStatuses: [
      { statusSeverity: 0, reason: "ROUTE 1 is on  diversion\n via Euston Road.", validityPeriods: [{ toDate: "2026-12-30T18:00:00Z" }] },
      { statusSeverity: 0, reason: "ROUTE 1 is on diversion via Euston Road.", validityPeriods: [{ toDate: "2026-12-30T18:00:00Z" }] },
      { statusSeverity: 0, reason: "Over already.", validityPeriods: [{ toDate: "2026-12-01T18:00:00Z" }] },
    ] },
    { id: "38", name: "38", lineStatuses: [{ statusSeverity: 10, statusSeverityDescription: "Good Service" }] },
    { id: "n9", name: "N9", lineStatuses: [{ statusSeverity: 0, disruption: { description: "Stop closed at Aldwych." }, validityPeriods: [] }] },
  ];
  assert.deepEqual(noticesOf(lines, now), {
    1: [["diversion", "ROUTE 1 is on diversion via Euston Road.", Date.parse("2026-12-30T18:00:00Z") / 1000]],
    N9: [["closure", "Stop closed at Aldwych.", 0]],
  });
  assert.deepEqual(noticesOf(null, now), {});
});

test("/v1/notices: TfL asked with the key in a header only; a failure says TfL's status", async () => {
  const { notices } = await import("../src/notices.js");
  const store = new Map();
  globalThis.caches = { default: { match: async (k) => store.get(k.url), put: async (k, v) => store.set(k.url, v) } };
  const ctx = { waitUntil: (p) => p };
  let asked;
  const ok = async (url, init) => {
    asked = { url, headers: init.headers };
    return new Response(JSON.stringify([{ name: "1", lineStatuses: [{ statusSeverity: 0, reason: "On diversion.", validityPeriods: [] }] }]));
  };
  const res = await notices({ UK_TFL_APP_KEY: " k1 " }, ctx, 1_000_000, ok);
  assert.equal(res.status, 200);
  assert.deepEqual((await res.json()).r, { 1: [["diversion", "On diversion.", 0]] });
  assert.equal(asked.headers.app_key, "k1");
  assert.ok(!asked.url.includes("k1") && asked.headers["User-Agent"]);
  const bad = await notices({}, ctx, 9_000_000, async () => new Response("no", { status: 429 }));
  assert.equal(bad.status, 503);
  assert.equal((await bad.json()).why, "TfL 429");
});
