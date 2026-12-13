import { test } from "node:test";
import assert from "node:assert/strict";
import { CANCELED, decode, encodeTripUpdates } from "../src/gtfsrt.js";
import { applyMessage, emptyState, expire, tripUpdates, KEEP_TERMINATED_MS } from "../src/trust.js";
import { FrameReader, encodeFrame } from "../src/stomp.js";
import { HEARTBEAT_MS, OLD_SUBSCRIPTIONS, SUBSCRIPTION, TOPIC, drain } from "../src/drain.js";
import { backoffMs, runCycle } from "../src/cycle.js";
import { resetIndex } from "../src/tfl.js";
import { TSR_EVERY_MS, TSR_SUBSCRIPTION, TSR_TOPIC, captureTsr } from "../src/tsr.js";
import { changedFeeds } from "../../web/js/source.js";

const T0 = Date.parse("2026-11-12T17:47:00Z");
// Messages in TRUST's real shape (docs/data-sources-uk.md).
const activation = (id, uid, start, stp) => ({
  header: { msg_type: "0001" },
  body: { train_id: id, train_uid: uid, schedule_start_date: start, schedule_type: stp, tp_origin_timestamp: "2026-11-12", toc_id: "30" },
});
const movement = (id, lateMin, extra = {}) => ({
  header: { msg_type: "0003" },
  body: {
    train_id: id,
    loc_stanox: "63630",
    planned_timestamp: String(T0),
    actual_timestamp: String(T0 + lateMin * 60_000),
    timetable_variation: String(Math.abs(lateMin)),
    variation_status: lateMin > 0 ? "LATE" : lateMin < 0 ? "EARLY" : "ON TIME",
    event_type: "DEPARTURE",
    train_terminated: "false",
    ...extra,
  },
});

test("gtfs-rt: trip updates encode as GTFS-Realtime", () => {
  const bytes = encodeTripUpdates(
    [
      { id: "a", tripId: "C34353:2026-05-18:O", startDate: "20261112", delay: 240, timestamp: 1794505620 },
      { id: "b", tripId: "X1:2026-01-01:P", startDate: "20261112", delay: -60, canceled: true, timestamp: 1 },
    ],
    1794505700,
  );
  const msg = decode(bytes);
  const header = decode(msg[1][0]);
  assert.equal(new TextDecoder().decode(header[1][0]), "2.0");
  assert.equal(header[3][0], 1794505700);
  assert.equal(msg[2].length, 2);
  const tu = decode(decode(msg[2][0])[3][0]);
  const trip = decode(tu[1][0]);
  assert.equal(new TextDecoder().decode(trip[1][0]), "C34353:2026-05-18:O");
  assert.equal(new TextDecoder().decode(trip[3][0]), "20261112");
  assert.equal(tu[5][0], 240);
  const tu2 = decode(decode(msg[2][1])[3][0]);
  assert.equal(tu2[5][0], -60, "negative delays (early)");
  assert.equal(decode(tu2[1][0])[4][0], CANCELED);
});

test("trust: activation + movements → delay; P/O swap; cancellation; expiry", () => {
  const s = emptyState();
  applyMessage(s, activation("512J06MX12", "C34353", "2026-05-18", "O"), T0);
  assert.deepEqual(tripUpdates(s), [], "no movement yet: nothing to say");
  applyMessage(s, movement("512J06MX12", 4), T0);
  applyMessage(s, movement("512J06MX12", 6), T0 + 120_000);
  let u = tripUpdates(s);
  assert.deepEqual(u.map((x) => x.tripId), ["C34353:2026-05-18:O", "C34353:2026-05-18:P"]);
  assert.equal(u[0].delay, 360);
  assert.equal(u[0].startDate, "20261112");
  // Early runs are negative.
  applyMessage(s, activation("1A01XX12", "N02649", "2026-11-12", "N"), T0);
  applyMessage(s, movement("1A01XX12", -2), T0);
  assert.equal(tripUpdates(s).find((x) => x.tripId.startsWith("N02649")).delay, -120);
  // Cancelled at origin.
  applyMessage(s, activation("156N29CY12", "H1", "2026-11-01", "P"), T0);
  applyMessage(s, { header: { msg_type: "0002" }, body: { train_id: "156N29CY12", canx_type: "AT ORIGIN", loc_stanox: "15425" } }, T0);
  assert.ok(tripUpdates(s).some((x) => x.tripId === "H1:2026-11-01:P" && x.canceled));
  // A movement for a train we never saw activated: kept, not published.
  applyMessage(s, movement("999X99XX12", 3), T0);
  assert.ok(!tripUpdates(s).some((x) => x.id.startsWith("999X")));
  // Terminated trains go after a while.
  applyMessage(s, movement("1A01XX12", 0, { train_terminated: "true" }), T0);
  expire(s, T0 + KEEP_TERMINATED_MS + 1);
  assert.ok(!s.trains["1A01XX12"]);
  assert.ok(s.trains["512J06MX12"]);
  assert.equal(s.counts.movements, 5);
});

/** A fake broker on an in-memory transport: CONNECTED, then queued frames. */
function fakeBroker(frames, { badLogin = false, busy = 0 } = {}) {
  let busyLeft = busy;
  const seen = [];
  // Each open() is a new connection with its own state.
  const open = async () => {
    const r = new FrameReader();
    const queue = [];
    let wake = null;
    let closed = false;
    const push = (b) => {
      queue.push(b);
      wake?.();
    };
    return {
      write: async (bytes) => {
        for (const f of r.push(bytes)) {
          seen.push(f);
          if (f.command === "CONNECT") {
            if (busyLeft > 0) (busyLeft -= 1), push(encodeFrame("ERROR", { message: "AMQ339009 Exception getting session" }));
            else push(badLogin ? encodeFrame("ERROR", { message: "bad login" }) : encodeFrame("CONNECTED", { version: "1.2" }));
          }
          if (f.command === "SUBSCRIBE") {
            for (const body of frames) push(encodeFrame("MESSAGE", { destination: f.headers.destination }, JSON.stringify(body)));
          }
          if (f.command === "DISCONNECT") (closed = true), wake?.();
        }
      },
      read: async () => {
        while (!queue.length && !closed) await new Promise((res) => (wake = res));
        return queue.length ? { value: queue.shift(), done: false } : { done: true };
      },
      close: () => ((closed = true), wake?.()),
    };
  };
  return { seen, open };
}

test("drain: durable subscription, reads until quiet", async () => {
  const b = fakeBroker([[activation("512J06MX12", "C34353", "2026-05-18", "O"), movement("512J06MX12", 4)], [movement("512J06MX12", 5)]]);
  const got = [];
  const r = await drain({ open: b.open, login: "me", passcode: "pw", onMessages: (l) => got.push(...l), idleMs: 300, firstMs: 1000 });
  assert.equal(r.frames, 2);
  assert.equal(r.messages, 3);
  assert.equal(got.length, 3);
  const connect = b.seen.find((f) => f.command === "CONNECT");
  assert.equal(connect.headers["client-id"], SUBSCRIPTION);
  const sub = b.seen.find((f) => f.command === "SUBSCRIBE");
  assert.equal(sub.headers.destination, TOPIC);
  assert.equal(sub.headers["durable-subscription-name"], SUBSCRIPTION);
  assert.ok(b.seen.some((f) => f.command === "DISCONNECT"), "disconnects (the subscription stays)");
  assert.ok(!b.seen.some((f) => f.command === "UNSUBSCRIBE"), "never unsubscribes");
});

function fakeBucket() {
  const objects = new Map();
  return { objects, put: async (k, v, o) => objects.set(k, { v, o }) };
}

test("cycle: writes trip updates and status; a failed login keeps the last feed", async () => {
  const bucket = fakeBucket();
  const env = { LIVE: bucket, NETWORK_RAIL_USERNAME: "me", NETWORK_RAIL_PASSWORD: "pw" };
  const state = emptyState();
  const b = fakeBroker([[activation("512J06MX12", "C34353", "2026-05-18", "O"), movement("512J06MX12", 4)]]);
  const st = await runCycle({ state, env, open: b.open, now: T0 });
  assert.equal(st.ok, true);
  assert.equal(st.published, 2);
  assert.equal(st.lastDrain.messages, 2);
  // Spain's poller status shape, so the app reads it the same way.
  assert.equal(st.feeds["trip_updates.pb"].ok, true);
  assert.equal(st.feeds["trip_updates.pb"].renfeLastModified, new Date(T0).toUTCString());
  const pb = bucket.objects.get("uk/rt/trip_updates.pb");
  assert.equal(pb.o.httpMetadata.cacheControl, "public, max-age=30");
  assert.equal(decode(pb.v)[2].length, 2);
  // Next minute the login fails: status says so, the feed isn't overwritten.
  const before = bucket.objects.get("uk/rt/trip_updates.pb");
  const st2 = await runCycle({ state, env, open: fakeBroker([], { badLogin: true }).open, now: T0 + 60_000 });
  assert.equal(st2.ok, false);
  assert.match(st2.error, /bad login/);
  assert.equal(bucket.objects.get("uk/rt/trip_updates.pb"), before);
  const status = JSON.parse(bucket.objects.get("uk/rt/status.json").v);
  assert.equal(status.ok, false);
  assert.ok(!JSON.stringify(status).includes("pw"), "never the password");
});

test("cycle: after failed logins, backs off 1, 2, 4… minutes up to an hour (a refusal: link.test.mjs); one success resets it", async () => {
  const bucket = fakeBucket();
  const env = { LIVE: bucket, NETWORK_RAIL_USERNAME: "me", NETWORK_RAIL_PASSWORD: "pw" };
  const state = emptyState();
  assert.deepEqual([1, 2, 3, 4, 7, 20].map(backoffMs), [60_000, 120_000, 240_000, 480_000, 3_600_000, 3_600_000]);
  const refused = () => {
    const b = fakeBroker([], { badLogin: true });
    return b;
  };
  // Fails: no immediate retry, next login in a minute.
  let b = refused();
  let st = await runCycle({ state, env, open: b.open, now: T0 });
  assert.equal(st.ok, false);
  assert.equal(b.seen.filter((f) => f.command === "CONNECT").length, 1, "one login, no retry");
  assert.equal(st.failures, 1);
  assert.equal(st.nextLoginAt, new Date(T0 + 60_000).toISOString());
  // Fails again: two minutes.
  st = await runCycle({ state, env, open: refused().open, now: T0 + 60_000 });
  assert.equal(st.nextLoginAt, new Date(T0 + 180_000).toISOString());
  // The next minute: no login at all, the error and the status still there.
  b = refused();
  st = await runCycle({ state, env, open: b.open, now: T0 + 120_000 });
  assert.equal(b.seen.filter((f) => f.command === "CONNECT").length, 0, "waits: no login");
  assert.equal(st.skipped, true);
  assert.match(st.error, /bad login/);
  assert.equal(st.failingSince, new Date(T0).toISOString());
  assert.equal(st.feeds["trip_updates.pb"].fetchedAt, new Date(T0 + 60_000).toISOString(), "last real attempt");
  // Due again and it works: back to every minute.
  st = await runCycle({ state, env, open: fakeBroker([[movement("1", 1)]]).open, now: T0 + 180_000 });
  assert.equal(st.ok, true);
  assert.equal(st.failures, 0);
  assert.equal(st.nextLoginAt, null);
  assert.equal(st.failingSince, null);
});

test("drain: promises heart-beats and sends them, so a lost connection frees the client-id", async () => {
  const b = fakeBroker([[movement("1", 1)]]);
  await drain({ open: b.open, login: "me", passcode: "pw", onMessages: () => {}, idleMs: 300, firstMs: 1000 });
  const connect = b.seen.find((f) => f.command === "CONNECT");
  assert.equal(connect.headers["heart-beat"], `${HEARTBEAT_MS},0`);
  assert.equal(connect.headers["client-id"], SUBSCRIPTION);
});

test("cycle: removes the old durable subscription once, then never again", async () => {
  const bucket = fakeBucket();
  const env = { LIVE: bucket, NETWORK_RAIL_USERNAME: "me", NETWORK_RAIL_PASSWORD: "pw" };
  const state = emptyState();
  const b = fakeBroker([]);
  await runCycle({ state, env, open: b.open, now: T0 });
  const unsub = b.seen.filter((f) => f.command === "UNSUBSCRIBE");
  assert.equal(unsub.length, 1);
  assert.equal(unsub[0].headers["durable-subscription-name"], OLD_SUBSCRIPTIONS[0]);
  const old = b.seen.filter((f) => f.command === "CONNECT" && f.headers["client-id"] === OLD_SUBSCRIPTIONS[0]);
  assert.equal(old.length, 1);
  assert.deepEqual(state.removed, OLD_SUBSCRIPTIONS);
  await runCycle({ state, env, open: b.open, now: T0 + 3_600_000 });
  assert.equal(b.seen.filter((f) => f.command === "UNSUBSCRIBE").length, 1, "only once");
  // Our own subscription is never unsubscribed.
  assert.ok(!b.seen.some((f) => f.command === "UNSUBSCRIBE" && f.headers["durable-subscription-name"] === SUBSCRIPTION));
});

test("cycle: TfL's file is stamped in status, so the app downloads it (and keeps the stamp while TfL is down)", async () => {
  resetIndex();
  const bucket = fakeBucket();
  const env = { LIVE: bucket, NETWORK_RAIL_USERNAME: "me", NETWORK_RAIL_PASSWORD: "pw", UK_TFL_APP_KEY: "k", SITE_URL: "https://example.test/" };
  const state = emptyState();
  let tflUp = true;
  const fetchFn = async (url) => {
    if (url.endsWith("data/uk/tfl-index.json")) return new Response(JSON.stringify({ v: 1, generated: "2026-11-30", groups: [] }));
    if (url.includes("api.tfl.gov.uk")) return tflUp ? new Response("[]") : new Response("", { status: 503 });
    return new Response("", { status: 404 });
  };
  const st = await runCycle({ state, env, open: fakeBroker([]).open, fetchFn, now: T0 });
  const f = st.feeds["tfl_updates.pb"];
  assert.equal(f.ok, true, st.tfl?.error);
  assert.equal(f.renfeLastModified, new Date(T0).toUTCString());
  assert.ok(bucket.objects.has("uk/rt/tfl_updates.pb"));
  // The app's own rule: a feed with a new stamp is downloaded.
  assert.deepEqual(changedFeeds(st, {}).map((c) => c.path).sort(), ["tfl_updates.pb", "trip_updates.pb"]);
  tflUp = false;
  const st2 = await runCycle({ state, env, open: fakeBroker([]).open, fetchFn, now: T0 + 60_000 });
  assert.equal(st2.feeds["tfl_updates.pb"].ok, false);
  assert.equal(st2.feeds["tfl_updates.pb"].renfeLastModified, new Date(T0).toUTCString(), "the last written file's stamp");
});

test("tsr: its own durable subscription, looked at every six hours; what comes is kept as it came", async () => {
  const bucket = fakeBucket();
  const env = { LIVE: bucket, NETWORK_RAIL_USERNAME: "me", NETWORK_RAIL_PASSWORD: "pw", UK_TSR_CAPTURE: "true" };
  const state = emptyState();
  const batch = { TSRBatchMsgV1: { TSRBatchMsg: { routeGroup: "Anglia", tsr: [{ TSRID: 1, RouteCode: "LTN1", FromLocation: "Ilford", MileageFrom: 7 }] } } };
  const b = fakeBroker([batch]);
  const until = T0 + 30 * 86_400_000;
  const quick = { firstMs: 300, idleMs: 200 };
  const t = await captureTsr({ state, env, open: b.open, now: T0, until, ...quick });
  assert.equal(t.ok, true);
  assert.equal(t.messages, 1);
  const connect = b.seen.find((f) => f.command === "CONNECT");
  assert.equal(connect.headers["client-id"], TSR_SUBSCRIPTION);
  const sub = b.seen.find((f) => f.command === "SUBSCRIBE");
  assert.equal(sub.headers.destination, TSR_TOPIC);
  assert.equal(sub.headers["durable-subscription-name"], TSR_SUBSCRIPTION);
  assert.equal(t.files.length, 1);
  assert.match(t.files[0].key, /^uk\/tsr\/capture-2026-11-12T17-47-00-000Z\.json$/);
  const kept = JSON.parse(bucket.objects.get(t.files[0].key).v);
  assert.deepEqual(kept.batches, [[batch]]);
  assert.ok(!JSON.stringify(kept).includes("pw"));
  // Within six hours: no second login. After: again.
  await captureTsr({ state, env, open: b.open, now: T0 + 3_600_000, until, ...quick });
  assert.equal(b.seen.filter((f) => f.command === "CONNECT").length, 1);
  await captureTsr({ state, env, open: b.open, now: T0 + TSR_EVERY_MS, until, ...quick });
  assert.equal(b.seen.filter((f) => f.command === "CONNECT").length, 2);
  assert.equal(state.tsr.total, 2);
  // A refused login is said, and doesn't throw.
  const bad = await captureTsr({ state, env, open: fakeBroker([], { badLogin: true }).open, now: T0 + 2 * TSR_EVERY_MS, until, ...quick });
  assert.equal(bad.ok, false);
  assert.match(bad.error, /bad login/);
  // Its end date passed: the subscription is removed, once, and nothing more is asked.
  const end = fakeBroker([]);
  const over = await captureTsr({ state, env, open: end.open, now: until + TSR_EVERY_MS, until, ...quick });
  assert.ok(over.ended);
  const unsub = end.seen.filter((f) => f.command === "UNSUBSCRIBE");
  assert.equal(unsub.length, 1);
  assert.equal(unsub[0].headers["durable-subscription-name"], TSR_SUBSCRIPTION);
  await captureTsr({ state, env, open: end.open, now: until + 5 * TSR_EVERY_MS, until, ...quick });
  assert.equal(end.seen.filter((f) => f.command === "CONNECT").length, 1, "ended: never again");
});

test("tsr: off without its variable; in the cycle's status when on", async () => {
  const bucket = fakeBucket();
  const off = { LIVE: bucket, NETWORK_RAIL_USERNAME: "me", NETWORK_RAIL_PASSWORD: "pw" };
  const b = fakeBroker([]);
  const st = await runCycle({ state: emptyState(), env: off, open: b.open, now: T0 });
  assert.equal(st.tsr, null);
  assert.ok(!b.seen.some((f) => f.headers?.["client-id"] === TSR_SUBSCRIPTION));
  // On, and not due yet (looked at an hour ago): its last state is in the status.
  const state = emptyState();
  state.tsr = { triedAt: T0 - 3_600_000, at: "2026-11-12T16:47:00.000Z", ok: true, messages: 3, bytes: 900, total: 3, files: [{ key: "uk/tsr/capture-x.json" }] };
  const st2 = await runCycle({ state, env: { ...off, UK_TSR_CAPTURE: "true" }, open: fakeBroker([]).open, now: T0 });
  assert.equal(st2.tsr.total, 3);
  assert.equal(st2.tsr.files.length, 1);
  // A failed TRUST login: the capture isn't tried (the broker may be blocking us).
  const b3 = fakeBroker([], { badLogin: true });
  await runCycle({ state: emptyState(), env: { ...off, UK_TSR_CAPTURE: "true" }, open: b3.open, now: T0 });
  assert.ok(!b3.seen.some((f) => f.headers?.["client-id"] === TSR_SUBSCRIPTION));
});
