import { test } from "node:test";
import assert from "node:assert/strict";
import { CONFIRM, problems, step } from "../src/rules.js";
import { body, compose, send } from "../src/notify.js";
import { accessToken, latestByCountry, parseCsv } from "../src/play.js";
import { accessUser } from "../src/access.js";
import { cloudflare } from "../src/cf.js";
import { allocate, breakdown, costs, estimate, parseFixed, r2Class, storageDaily } from "../src/costs.js";
import { OpsState, readStatuses } from "../src/index.js";

const NOW = Date.UTC(2026, 10, 28, 12, 0, 0);

/** A Durable Object's storage, in memory: get, put (one or many), list, delete. */
function fakeStorage(store = new Map()) {
  return {
    get: async (k) => store.get(k),
    put: async (k, v) => (typeof k === "object" ? Object.entries(k).forEach(([a, b]) => store.set(a, b)) : store.set(k, v)),
    list: async ({ prefix = "" } = {}) => new Map([...store].filter(([k]) => k.startsWith(prefix))),
    delete: async (k) => [].concat(k).forEach((x) => store.delete(x)),
  };
}
const iso = (minsAgo) => new Date(NOW - minsAgo * 60_000).toISOString();

test("rules: a stopped ingest, a failing feed, an old feed, a quota, the UK's login and TfL, old data", () => {
  const statuses = {
    es: { generatedAt: iso(1), feeds: { vp: { ok: true, fetchedAt: iso(1) } } }, // fine
    fr: { updatedAt: iso(20), ok: true }, // ingest stopped
    ie: { updatedAt: iso(1), ok: false, failingSince: iso(45), error: "HTTP 503", feeds: {} },
    nl: { updatedAt: iso(1), ok: true, feeds: { "trip_updates.pb": { ok: true, fetchedAt: iso(40) } } },
    se: { updatedAt: iso(1), ok: true, callsToday: 950, dailyCap: 1000 },
    uk: { updatedAt: iso(1), ok: false, failures: 4, error: "AMQ339009", tfl: { ok: false, error: "HTTP 429" } },
    pl: { updatedAt: iso(60 * 24 * 10), ok: false }, // off for 10 days: no alert
    de: null,
  };
  const ids = problems({ statuses, manifests: { es: NOW / 1000 - 3600, ie: NOW / 1000 - 48 * 3600, lu: null }, now: NOW }).map((p) => p.id).sort();
  assert.deepEqual(ids, ["fr:stale", "ie:data", "ie:failing", "nl:feed:trip_updates.pb", "se:quota", "uk:login", "uk:tfl"]);
});

test("alert state: a mail only after two checks in a row, and on recovery after two clear ones", () => {
  const state = {};
  const p = [{ id: "ie:failing", country: "ie", text: "failing" }];
  assert.equal(CONFIRM, 2);
  assert.deepEqual(step(state, p, NOW).raised, []);
  assert.equal(step(state, p, NOW + 300_000).raised.length, 1);
  assert.equal(step(state, p, NOW + 600_000).raised.length, 0, "not again while open");
  assert.deepEqual(step(state, [], NOW + 900_000).cleared, []);
  const c = step(state, [], NOW + 1_200_000).cleared;
  assert.equal(c.length, 1);
  assert.equal(c[0].lasted, 900_000);
  // A blip (one check) never mails.
  step(state, p, NOW + 1_500_000);
  assert.deepEqual(step(state, [], NOW + 1_800_000).raised, []);
  assert.deepEqual(state.open, {});
});

test("Telegram: title, new / cleared / still open; the token never in an error", async () => {
  const n = compose({
    raised: [{ country: "ie", text: "live feed failing for 45 min" }],
    cleared: [{ country: "fr", text: "stopped", lasted: 30 * 60_000 }],
    open: { a: { country: "uk", text: "TfL failing" } },
    site: "https://ops.example.test",
  });
  assert.equal(n.title, "⚠️ TrainRadar: 1 new problem (IE)");
  assert.match(n.text, /New · IE: live feed failing for 45 min/);
  assert.match(n.text, /Cleared · FR: stopped \(lasted 30 min\)/);
  assert.match(n.text, /Still open · UK: TfL failing/);
  assert.equal(n.silent, false);
  assert.equal(compose({ raised: [], cleared: [{ country: "fr", text: "x", lasted: 0 }], open: {}, site: "x" }).silent, true, "a recovery is silent");
  assert.equal(compose({ raised: [], cleared: [], open: {}, site: "x" }), null);
  const env = { ALERTS_TELEGRAM_BOT_TOKEN: "123:s3cret", ALERTS_TELEGRAM_CHAT_ID: "42" };
  const calls = [];
  await send(env, n, async (url, init) => (calls.push([url, init]), new Response("{}")));
  assert.equal(calls[0][0], "https://api.telegram.org/bot123:s3cret/sendMessage");
  const b = JSON.parse(calls[0][1].body);
  assert.deepEqual(b, body("42", n));
  assert.equal(b.chat_id, "42");
  assert.ok(!calls[0][1].body.includes("s3cret"), "the token not in the body");
  // Errors never carry the token (the URL).
  const failures = [
    async () => new Response(JSON.stringify({ description: "Unauthorized" }), { status: 401 }),
    async () => {
      throw new TypeError("fetch failed https://api.telegram.org/bot123:s3cret/sendMessage");
    },
  ];
  for (const f of failures) await assert.rejects(send(env, n, f), (e) => !String(e.message).includes("s3cret") && /Telegram/.test(e.message));
  await assert.rejects(send({}, n, async () => new Response("{}")), /not set/);
});

test("Play: UTF-16 reports, the latest day by country", () => {
  const csv = "Date,Package Name,Country,Daily Device Installs,Active Device Installs\n2026-11-26,p,ES,3,100\n2026-11-27,p,ES,5,104\n2026-11-27,p,GB,2,40\n";
  const u16 = new Uint8Array([0xff, 0xfe, ...Array.from(csv).flatMap((c) => [c.charCodeAt(0), 0])]);
  const r = latestByCountry(parseCsv(u16.buffer));
  assert.deepEqual(r, { date: "2026-11-27", countries: { ES: { "Daily Device Installs": 5, "Active Device Installs": 104 }, GB: { "Daily Device Installs": 2, "Active Device Installs": 40 } } });
});

test("Play: the service account's token is a signed JWT with read-only scopes", async () => {
  const kp = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
  const pkcs8 = Buffer.from(await crypto.subtle.exportKey("pkcs8", kp.privateKey)).toString("base64");
  const sa = JSON.stringify({ client_email: "ops@example.iam.gserviceaccount.com", private_key: `-----BEGIN PRIVATE KEY-----\n${pkcs8}\n-----END PRIVATE KEY-----\n` });
  let seen;
  const token = await accessToken(sa, async (url, init) => {
    seen = new URLSearchParams(init.body).get("assertion");
    return new Response(JSON.stringify({ access_token: "t0k" }));
  }, NOW);
  assert.equal(token, "t0k");
  const [h, p, s] = seen.split(".");
  const dec = (x) => JSON.parse(Buffer.from(x, "base64url").toString());
  assert.equal(dec(h).alg, "RS256");
  assert.match(dec(p).scope, /androidpublisher/);
  assert.ok(!/\bandroidpublisher\.write|\bcloud-platform\b/.test(dec(p).scope));
  assert.ok(await crypto.subtle.verify("RSASSA-PKCS1-v1_5", kp.publicKey, Buffer.from(s, "base64url"), new TextEncoder().encode(`${h}.${p}`)));
});

test("Access: only a valid token for this application gets in", async () => {
  const kp = await crypto.subtle.generateKey({ name: "RSASSA-PKCS1-v1_5", modulusLength: 2048, publicExponent: new Uint8Array([1, 0, 1]), hash: "SHA-256" }, true, ["sign", "verify"]);
  const jwk = { ...(await crypto.subtle.exportKey("jwk", kp.publicKey)), kid: "k1" };
  const team = "team.cloudflareaccess.com";
  const sign = async (claims, kid = "k1") => {
    const enc = (o) => Buffer.from(JSON.stringify(o)).toString("base64url");
    const u = `${enc({ alg: "RS256", kid })}.${enc(claims)}`;
    const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", kp.privateKey, new TextEncoder().encode(u));
    return `${u}.${Buffer.from(sig).toString("base64url")}`;
  };
  const env = { ACCESS_TEAM_DOMAIN: team, ACCESS_AUD: "aud1" };
  const fetchFn = async (url) => (url === `https://${team}/cdn-cgi/access/certs` ? new Response(JSON.stringify({ keys: [jwk] })) : new Response("", { status: 404 }));
  const req = (t) => new Request("https://ops.example.test/", { headers: t ? { "Cf-Access-Jwt-Assertion": t } : {} });
  const good = { aud: ["aud1"], iss: `https://${team}`, exp: NOW / 1000 + 600, email: "me@example.test" };
  assert.equal(await accessUser(req(await sign(good)), env, fetchFn, NOW), "me@example.test");
  assert.equal(await accessUser(req(), env, fetchFn, NOW), null, "no token");
  assert.equal(await accessUser(req(await sign({ ...good, aud: ["other"] })), env, fetchFn, NOW), null, "another app");
  assert.equal(await accessUser(req(await sign({ ...good, exp: NOW / 1000 - 1 })), env, fetchFn, NOW), null, "expired");
  assert.equal(await accessUser(req(await sign({ ...good, iss: "https://evil.example" })), env, fetchFn, NOW), null, "issuer");
  assert.equal(await accessUser(req(await sign(good, "k2")), env, fetchFn, NOW), null, "unknown key");
  assert.equal(await accessUser(req(await sign(good)), {}, fetchFn, NOW), null, "Access not configured: nothing served");
});

test("Cloudflare: each query on its own; an error shows, the rest still come", async () => {
  const fetchFn = async (url, init) => {
    if (url.includes("/zones?")) return new Response(JSON.stringify({ result: [{ id: "z1" }] }));
    const q = JSON.parse(init.body).query;
    if (q.includes("workersInvocationsAdaptive")) return new Response(JSON.stringify({ data: { viewer: { accounts: [{ workersInvocationsAdaptive: [{ sum: { requests: 10, errors: 1, subrequests: 4 }, dimensions: { scriptName: "trainradar-uk" } }] }] } } }));
    if (q.includes("r2StorageAdaptiveGroups")) return new Response(JSON.stringify({ errors: [{ message: "field renamed" }] }));
    return new Response(JSON.stringify({ data: { viewer: { accounts: [{}], zones: [{ httpRequests1dGroups: [] }] } } }));
  };
  const out = await cloudflare({ CLOUDFLARE_ANALYTICS_TOKEN: "t", CLOUDFLARE_ACCOUNT_ID: "a" }, fetchFn, NOW);
  assert.deepEqual(out.workers, [{ script: "trainradar-uk", requests: 10, errors: 1, subrequests: 4 }]);
  assert.match(out.r2.error, /field renamed/);
  assert.deepEqual(out.site, { days: [], countries: [] });
  assert.match((await cloudflare({}, fetchFn, NOW)).error, /not set/);
});

test("the check: statuses from the bucket, a confirmed problem mailed once", async () => {
  const bucket = { "ie/rt/status.json": JSON.stringify({ updatedAt: iso(1), ok: false, failingSince: iso(60), error: "HTTP 503" }) };
  const sent = [];
  const env = {
    LIVE: { get: async (k) => (bucket[k] ? { text: async () => bucket[k] } : null) },
    ALERTS_TELEGRAM_BOT_TOKEN: "1:t",
    ALERTS_TELEGRAM_CHAT_ID: "42",
  };
  const store = new Map();
  const ctx = { storage: fakeStorage(store) };
  const ops = new OpsState(ctx, env);
  const fetchFn = async (url, init) => (url.startsWith("https://api.telegram.org/") ? (sent.push(JSON.parse(init.body)), new Response("{}")) : new Response("", { status: 404 }));
  const statuses = await readStatuses(env);
  assert.equal(statuses.ie.error, "HTTP 503");
  assert.equal(statuses.fr, null);
  const r1 = await ops.check(NOW, fetchFn);
  assert.deepEqual(r1, { found: 1, raised: 0, cleared: 0 });
  // The second check confirms it: one push, and not again on the third.
  const r2 = await ops.check(NOW + 300_000, fetchFn);
  assert.equal(r2.raised, 1);
  assert.equal(sent.length, 1);
  assert.equal(sent[0].chat_id, "42");
  assert.match(sent[0].text, /IE: live feed failing/);
  await ops.check(NOW + 600_000, fetchFn);
  assert.equal(sent.length, 1);
  assert.ok(store.get("alerts").open["ie:failing"]);
});

import { composeDigest, due, localClock, remember } from "../src/digest.js";

test("digest: due once a day from 21:00 UK time, summer time too", () => {
  const winter = Date.UTC(2026, 10, 28, 21, 2); // 21:02 GMT
  assert.deepEqual(localClock(winter, "Europe/London"), { date: "2026-11-28", hour: 21 });
  const st = {};
  assert.equal(due(st, Date.UTC(2026, 10, 28, 20, 58)), null, "not before 21:00");
  assert.equal(due(st, winter), "2026-11-28");
  st.digestDay = "2026-11-28";
  assert.equal(due(st, Date.UTC(2026, 10, 28, 23, 0)), null, "once a day");
  assert.equal(due(st, Date.UTC(2026, 10, 29, 21, 0)), "2026-11-29");
  // July: BST, so 21:00 in London is 20:00 UTC.
  assert.equal(due({}, Date.UTC(2026, 6, 1, 20, 0)), "2026-07-01");
  assert.equal(due({}, Date.UTC(2026, 6, 1, 19, 55)), null);
});

test("digest: everything in one message; quiet days say all fine", () => {
  const now = Date.UTC(2026, 10, 28, 21, 0);
  const st = {};
  remember(st, [], [{ id: "old", country: "de", text: "yesterday's", lasted: 1 }], now - 30 * 3600_000);
  remember(st, [{ id: "fr:stale", country: "fr", text: "ingest stopped" }], [], now - 5 * 3600_000);
  remember(st, [], [{ id: "fr:stale", country: "fr", text: "ingest stopped", lasted: 40 * 60_000 }], now - 4 * 3600_000);
  assert.equal(st.log.length, 2, "only the last day kept");
  const feeds = [{ country: "es", ok: true }, { country: "ie", ok: false }, { country: "pl", off: true }];
  const d = composeDigest({ open: { a: { country: "ie", text: "live feed failing", since: now - 90 * 60_000 } }, log: st.log, feeds, now, site: "https://ops.example.test" });
  assert.equal(d.title, "📋 TrainRadar daily: 1 open, 1 recovered");
  assert.match(d.text, /Broken now \(1\):\n• IE: live feed failing \(for 1\.5 h\)/);
  assert.match(d.text, /Broke and recovered today \(1\):\n• FR: ingest stopped \(lasted 40 min\)/);
  assert.match(d.text, /Live feeds: 1 ok · 1 failing \(IE\) · 1 off \(PL\)/);
  assert.equal(d.silent, true);
  const quiet = composeDigest({ open: {}, log: [], feeds: [{ country: "es", ok: true }], now, site: "x" });
  assert.equal(quiet.title, "✅ TrainRadar daily: all fine");
  assert.match(quiet.text, /Nothing broken now\.\n\nLive feeds: 1 ok$/);
});

test("the check sends the digest once at 21:00, beside the immediate alerts", async () => {
  const sent = [];
  const env = {
    LIVE: { get: async (k) => (k === "rt/status.json" ? { text: async () => JSON.stringify({ generatedAt: new Date(Date.UTC(2026, 10, 28, 21, 0)).toISOString(), feeds: {} }) } : null) },
    ALERTS_TELEGRAM_BOT_TOKEN: "1:t",
    ALERTS_TELEGRAM_CHAT_ID: "42",
  };
  const store = new Map();
  const ctx = { storage: fakeStorage(store) };
  const ops = new OpsState(ctx, env);
  const fetchFn = async (url, init) => (url.startsWith("https://api.telegram.org/") ? (sent.push(JSON.parse(init.body)), new Response("{}")) : new Response("", { status: 404 }));
  await ops.check(Date.UTC(2026, 10, 28, 20, 55), fetchFn);
  assert.equal(sent.length, 0);
  await ops.check(Date.UTC(2026, 10, 28, 21, 0), fetchFn);
  assert.equal(sent.length, 1);
  assert.match(sent[0].text, /^✅ TrainRadar daily: all fine/);
  await ops.check(Date.UTC(2026, 10, 28, 21, 5), fetchFn);
  assert.equal(sent.length, 1, "once a day");
});

test("costs: included amounts first, then each day pays for its own use", () => {
  const p = { included: 10, per: 1, usd: 2 };
  assert.deepEqual(allocate([["d1", 6], ["d2", 6], ["d3", 6]], p), [["d1", 0], ["d2", 4], ["d3", 12]]);
  assert.deepEqual(storageDaily([["d1", 12]], { included: 10, usd: 3 }, 30), [["d1", 0.2]]);
  assert.equal(r2Class("PutObject"), "A");
  assert.equal(r2Class("ListObjects"), "A");
  assert.equal(r2Class("GetObject"), "B");
  assert.equal(r2Class("HeadObject"), "B");
  assert.equal(r2Class("DeleteObject"), "free");
  assert.deepEqual(parseFixed("Domain mytrainradar.com: 12/year; Other: 3 / month; junk"), [
    { name: "Domain mytrainradar.com", monthly: 1 },
    { name: "Other", monthly: 3 },
  ]);
});

test("costs: a month priced by day, service, Worker and store, and projected", () => {
  const now = Date.UTC(2026, 10, 10, 12);
  const d = (i) => `2026-11-${String(i).padStart(2, "0")}`;
  const u = { workers: [], doRequests: [], r2Ops: [], r2Storage: [], d1: [] };
  for (let i = 1; i <= 10; i++) {
    u.workers.push({ date: d(i), script: "trainradar-live", requests: 2e6, cpuTimeUs: 5e9 }, { date: d(i), script: "trainradar-ops", requests: 1e4, cpuTimeUs: 1e8 });
    u.doRequests.push({ date: d(i), script: "trainradar-live", requests: 2e5 });
    u.r2Ops.push({ date: d(i), bucket: "trainradar-live", action: "PutObject", requests: 3e4 }, { date: d(i), bucket: "trainradar-live", action: "GetObject", requests: 5e5 });
    u.r2Storage.push({ date: d(i), bucket: "trainradar-live", bytes: 2e9 });
    u.d1.push({ date: d(i), database: "db", rowsRead: 1e6, rowsWritten: 2e6 });
  }
  const e = estimate(u, { now, fixed: parseFixed("Domain: 12/year") });
  // Workers: 20.1M requests (10.1M over: $3.03) and 51M CPU-ms (21M over: $0.42).
  const w = e.services.find((s) => s.name === "Workers");
  assert.ok(Math.abs(w.usd - 3.45) < 1e-9, w.usd);
  // Durable Objects: 2M requests, 1M over: $0.15. R2 and D1 inside what's included.
  assert.ok(Math.abs(e.services.find((s) => s.name === "Durable Objects").usd - 0.15) < 1e-9);
  assert.equal(e.services.find((s) => s.name === "R2").usd, 0);
  // Fixed: $5 plan + $1 domain a month, a third of it in 10 of 30 days.
  assert.ok(Math.abs(e.monthToDate - (2 + 3.45 + 0.15)) < 1e-9, e.monthToDate);
  assert.equal(e.days.length, 10);
  assert.equal(e.days[0].date, "2026-11-10", "newest first");
  // Projected: 60.3M requests ($15.09) + 153M CPU-ms ($2.46) + DO 6M ($0.75) + R2 Class B 15M ($1.80) + D1 60M rows written ($10) + $6.
  assert.ok(Math.abs(e.projected - (15.09 + 2.46 + 0.75 + 1.8 + 10 + 6)) < 1e-9, e.projected);
  const b = breakdown(u, e);
  assert.equal(b.perWorker[0].script, "trainradar-live");
  assert.ok(Math.abs(b.perWorker.reduce((a, x) => a + x.usd, 0) - (w.usd + 0.15)) < 1e-9, "Workers and DO charges shared out in full");
  assert.deepEqual(b.storage.map((x) => x.name).sort(), ["db", "trainradar-live"]);
  // The free plan charges nothing.
  assert.equal(estimate(u, { now, plan: "free" }).monthToDate, 0);
});

test("costs: Cloudflare's rows by query; a failing query shows its error, the rest still count", async () => {
  const fetchFn = async (url, init) => {
    const q = JSON.parse(init.body).query;
    if (q.includes("durableObjectsPeriodicGroups")) return new Response(JSON.stringify({ errors: [{ message: "unknown field activeTime" }] }));
    const rows = q.includes("workersInvocationsAdaptive")
      ? [{ sum: { requests: 12e6, cpuTimeUs: 0 }, dimensions: { date: "2026-11-01", scriptName: "trainradar-live" } }]
      : [];
    return new Response(JSON.stringify({ data: { viewer: { accounts: [{ rows }] } } }));
  };
  const out = await costs({ CLOUDFLARE_ANALYTICS_TOKEN: "t", CLOUDFLARE_ACCOUNT_ID: "a", FIXED_COSTS: "" }, fetchFn, Date.UTC(2026, 10, 1, 12));
  assert.match(out.errors.doDuration, /activeTime/);
  assert.ok(Math.abs(out.services.find((s) => s.name === "Workers").usd - 0.6) < 1e-9);
  assert.equal(out.perWorker[0].script, "trainradar-live");
  assert.match((await costs({}, fetchFn)).error, /not set/);
});

import { GAP_MS, KEEP_MS, downtime, health, record, segments, timeline } from "../src/uptime.js";

test("uptime: each country's and feed's state now, back-dated to when it really started", () => {
  const h = health(
    {
      es: { generatedAt: iso(1), feeds: { "vp.pb": { ok: true, fetchedAt: iso(1) }, "alerts.pb": { ok: true, fetchedAt: iso(40) } } },
      de: { updatedAt: iso(1), ok: false, error: "OpenBoards: HTTP 400", failingSince: iso(300), feeds: { "trip_updates.pb": { ok: false, fetchedAt: iso(301) } } },
      fr: { updatedAt: iso(20), ok: true, feeds: { "tu.pb": { ok: true, fetchedAt: iso(20) } } },
      uk: { updatedAt: iso(1), ok: true, tfl: { ok: false, error: "HTTP 404" }, feeds: { "trip_updates.pb": { ok: true, fetchedAt: iso(1) }, "tfl_updates.pb": { ok: false, fetchedAt: null } } },
      pl: { updatedAt: iso(60 * 24 * 10), ok: false },
      se: null,
    },
    NOW,
  );
  // Only the notices feed is late: the trains are fine, so "partial".
  assert.deepEqual(h.es, { s: "partial", why: "alerts.pb failing" });
  assert.equal(h["es/vp.pb"].s, "ok");
  assert.deepEqual(h["es/alerts.pb"], { s: "fail", why: "not fetched for 40 min", since: NOW - 40 * 60_000 });
  assert.deepEqual(h.de, { s: "fail", why: "OpenBoards: HTTP 400", since: NOW - 300 * 60_000 });
  assert.equal(h["de/trip_updates.pb"].since, NOW - 301 * 60_000, "from its last good fetch");
  assert.equal(h.fr.s, "stale");
  assert.equal(h.fr.since, NOW - 20 * 60_000);
  assert.equal(h["fr/tu.pb"], undefined, "no feed states while the whole country is stale");
  // London's TfL down: National Rail still fine.
  assert.equal(h.uk.s, "partial");
  assert.match(h.uk.why, /TfL: HTTP 404/);
  assert.equal(h["uk/tfl_updates.pb"].s, "refused", "never fetched: refused from the start");
  assert.deepEqual([h.pl, h.se], [{ s: "off" }, { s: "off" }]);
});

test("uptime: a blip isn't an outage; a refusal is told apart; one region of several is partial", () => {
  const h = health(
    {
      // One failed fetch 2 minutes ago, the country failing for 3: a blip.
      au: { updatedAt: iso(1), ok: false, error: "HTTP 502", failingSince: iso(3), feeds: { "vp_a.pb": { ok: true, fetchedAt: iso(1) }, "tu_a.pb": { ok: false, fetchedAt: iso(2) } } },
      // Refused for hours (a key or a quota).
      be: { updatedAt: iso(1), ok: false, error: "trip-update?format=protobuf: HTTP 403", failingSince: iso(600), feeds: { "trip_updates.pb": { ok: false, fetchedAt: iso(601) }, "alerts.pb": { ok: false, fetchedAt: iso(632) } } },
      // One region of two failing for 20 minutes; the other fine.
      se: { updatedAt: iso(1), ok: true, feeds: { "tu_a.pb": { ok: false, fetchedAt: iso(20) }, "tu_b.pb": { ok: true, fetchedAt: iso(1) } } },
      // Its notices never fetched (a refused key): trains fine.
      ch: { updatedAt: iso(1), ok: true, feeds: { "trip_updates.pb": { ok: true, fetchedAt: iso(1) }, "alerts_planned.pb": { ok: false, fetchedAt: null } } },
    },
    NOW,
  );
  assert.deepEqual([h.au, h["au/tu_a.pb"]], [{ s: "ok" }, { s: "ok" }]);
  assert.deepEqual(h.be, { s: "refused", why: "trip-update?format=protobuf: HTTP 403", since: NOW - 600 * 60_000 });
  assert.equal(h["be/alerts.pb"].s, "fail", "not fetched for over 30 minutes");
  assert.equal(h.se.s, "partial");
  assert.equal(h["se/tu_a.pb"].s, "fail");
  assert.equal(h.ch.s, "partial");
  assert.equal(h["ch/alerts_planned.pb"].s, "refused");
});

test("uptime: only changes are kept; a gap in the checks is unknown; old changes go", () => {
  const M = 60_000;
  const hist = record(null, { es: { s: "ok" }, pl: { s: "off" } }, NOW);
  assert.deepEqual(hist.keys, { es: [[NOW, "ok", ""]] }, "a country never on isn't kept");
  record(hist, { es: { s: "ok" } }, NOW + 5 * M);
  assert.equal(hist.keys.es.length, 1, "no change, nothing new");
  // Failing since 3 minutes before the check: the change is back-dated.
  record(hist, { es: { s: "fail", why: "HTTP 503", since: NOW + 7 * M } }, NOW + 10 * M);
  record(hist, { es: { s: "ok" } }, NOW + 15 * M);
  assert.deepEqual(hist.keys.es, [[NOW, "ok", ""], [NOW + 7 * M, "fail", "HTTP 503"], [NOW + 15 * M, "ok", ""]]);
  // Ops stopped for an hour: unknown from 5 min after its last check.
  record(hist, { es: { s: "ok" } }, NOW + 75 * M);
  assert.ok(75 * M - 15 * M > GAP_MS);
  assert.deepEqual(hist.keys.es.slice(-2), [[NOW + 20 * M, "unknown", "ops wasn't checking"], [NOW + 75 * M, "ok", ""]]);
  // A since before the previous change can't reorder the history.
  record(hist, { es: { s: "stale", why: "x", since: NOW } }, NOW + 80 * M);
  assert.equal(hist.keys.es.at(-1)[0], NOW + 75 * M + 1);
  // Two weeks with no checks: unknown since then (the change in force at
  // the cut stays), the older changes go.
  const later = NOW + KEEP_MS + 100 * M;
  record(hist, { es: { s: "ok" } }, later);
  assert.deepEqual(hist.keys.es.map((c) => c[1]), ["unknown", "ok"]);
});

test("uptime: segments, downtime and the dashboard's timeline", () => {
  const M = 60_000;
  const list = [[NOW, "ok", ""], [NOW + 10 * M, "fail", "HTTP 503"], [NOW + 20 * M, "stale", "x"], [NOW + 50 * M, "ok", ""], [NOW + 60 * M, "unknown", ""], [NOW + 70 * M, "fail", "y"]];
  const segs = segments(list, NOW + 5 * M, NOW + 80 * M);
  assert.deepEqual(segs.map((g) => [g.s, (g.to - g.from) / M]), [["ok", 5], ["fail", 10], ["stale", 30], ["ok", 10], ["unknown", 10], ["fail", 10]]);
  assert.deepEqual(downtime(segs), { down: 50 * M, unknown: 10 * M, partial: 0, outages: 2, longest: 40 * M });
  const t = timeline({ started: NOW, keys: { es: list, "es/vp.pb": [[NOW, "ok", ""]], "de/tu.pb": [[NOW, "fail", "z"]], de: [[NOW, "fail", "z"]], pl: [[NOW, "off", ""]] } }, NOW + 80 * M, 7);
  assert.deepEqual(t.rows.map((r) => r.key), ["de", "de/tu.pb", "es", "es/vp.pb"], "countries first, then their feeds; off ones left out");
  assert.equal(t.rows[0].down, 80 * M);
  assert.equal(t.since, NOW);
});

test("the check keeps the uptime history in the Durable Object, a key per feed", async () => {
  let st = { updatedAt: new Date(NOW).toISOString(), ok: true, feeds: { "tu.pb": { ok: true, fetchedAt: new Date(NOW).toISOString() } } };
  const env = { LIVE: { get: async (k) => (k === "ie/rt/status.json" ? { text: async () => JSON.stringify(st) } : null) } };
  const store = new Map();
  const ops = new OpsState({ storage: fakeStorage(store) }, env);
  await ops.check(NOW, async () => new Response("", { status: 404 }));
  // Failing for 100 s: a blip, nothing recorded.
  st = { ...st, updatedAt: new Date(NOW + 300_000).toISOString(), ok: false, error: "HTTP 503", failingSince: new Date(NOW + 200_000).toISOString() };
  await ops.check(NOW + 300_000, async () => new Response("", { status: 404 }));
  assert.deepEqual(store.get("up:ie"), [[NOW, "ok", ""]]);
  // Still failing 10 minutes later: an outage, from when it started.
  st = { ...st, updatedAt: new Date(NOW + 900_000).toISOString() };
  await ops.check(NOW + 900_000, async () => new Response("", { status: 404 }));
  assert.deepEqual(store.get("up:ie"), [[NOW, "ok", ""], [NOW + 200_000, "fail", "HTTP 503"]]);
  assert.deepEqual(store.get("up:ie/tu.pb"), [[NOW, "ok", ""]]);
  assert.deepEqual(store.get("uptime"), { at: NOW + 900_000, started: NOW });
  const t = timeline(await ops.loadUptime(), NOW + 1_200_000);
  assert.equal(t.rows.find((r) => r.key === "ie").down, 1_000_000);
});

test("a country polled every 15 minutes is slow, not stopped, until it misses two turns", () => {
  const Q = 15 * 60_000;
  const be = (at, trips, alerts) => ({
    be: { updatedAt: iso(at), ok: true, everyMs: Q, callsToday: 90, dailyCap: 120, feeds: { "trip_updates.pb": { ok: true, fetchedAt: iso(trips), everyMs: Q }, "alerts.pb": { ok: true, fetchedAt: iso(alerts), everyMs: 12 * Q } } },
  });
  const ids = (statuses) => problems({ statuses, now: NOW }).map((p) => p.id).sort();
  // Just before its next turn, an alerts turn having taken the last one.
  assert.deepEqual(ids(be(16, 31, 181)), []);
  assert.equal(health(be(16, 31, 181), NOW).be.s, "ok");
  // Really stopped, or a feed really missing: still told.
  assert.deepEqual(ids(be(40, 40, 40)), ["be:stale"]);
  assert.equal(health(be(40, 40, 40), NOW).be.s, "stale");
  assert.deepEqual(ids(be(1, 60, 300)), ["be:feed:alerts.pb", "be:feed:trip_updates.pb"]);
});
