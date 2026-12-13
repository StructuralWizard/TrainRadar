import { test } from "node:test";
import assert from "node:assert/strict";
import { REFUSED_FIRST_MS, REFUSED_MS, STEADY_MS, runCycle, waitMs } from "../src/cycle.js";
import { SUBSCRIPTION } from "../src/drain.js";
import { Link, PROMISE_MS, SILENT_MS } from "../src/link.js";
import { pack, unpack } from "../src/persist.js";
import { FrameReader, encodeFrame } from "../src/stomp.js";
import { emptyState } from "../src/trust.js";

const T0 = Date.parse("2026-12-13T09:00:00Z");
const MIN = 60_000;
const movement = (id) => ({ header: { msg_type: "0003" }, body: { train_id: id, planned_timestamp: "1", actual_timestamp: "1", timetable_variation: "0", variation_status: "ON TIME" } });

/** A broker whose connections stay open: `send(list)` to the live one, `cut()` it. */
function broker({ refuse = 0, refusal = { message: "AMQ339009 Exception getting session" }, body = "", beat = null } = {}) {
  const b = { logins: 0, seen: [], live: null, refuse };
  b.open = async () => {
    const r = new FrameReader();
    const queue = [];
    let wake = null;
    let done = false;
    const push = (x) => (queue.push(x), wake?.());
    const conn = { push, end: () => ((done = true), wake?.()) };
    return {
      write: async (bytes) => {
        for (const f of r.push(bytes)) {
          b.seen.push(f);
          if (f.command === "CONNECT") {
            b.logins += 1;
            if (b.refuse > 0) (b.refuse -= 1), push(encodeFrame("ERROR", refusal, body));
            else (b.live = conn), push(encodeFrame("CONNECTED", { version: "1.2", ...(beat ? { "heart-beat": beat } : {}) }));
          }
          if (f.command === "SUBSCRIBE") push(encodeFrame("MESSAGE", {}, JSON.stringify([movement("first")])));
        }
      },
      read: async () => {
        while (!queue.length && !done) await new Promise((res) => (wake = res));
        return queue.length ? { value: queue.shift(), done: false } : { done: true };
      },
      close: () => conn.end(),
    };
  };
  b.send = (list) => b.live.push(encodeFrame("MESSAGE", {}, JSON.stringify(list)));
  b.cut = () => b.live.end();
  return b;
}
const tick = () => new Promise((r) => setTimeout(r, 20));
const setup = () => {
  const files = new Map();
  const env = { LIVE: { put: async (k, v) => files.set(k, v) }, NETWORK_RAIL_USERNAME: "someone@example.test", NETWORK_RAIL_PASSWORD: "s3cret" };
  const state = emptyState();
  state.removed = ["trainradar-uk"]; // removed long ago
  const link = new Link();
  return { files, state, link, cycle: (b, now) => runCycle({ state, env, open: b.open, link, now }) };
};

test("link: one login, then the minutes take what arrived on the same connection", async () => {
  const { link, cycle } = setup();
  const b = broker();
  let st = await cycle(b, T0);
  assert.equal(st.ok, true);
  assert.equal(st.lastDrain.messages, 1);
  assert.equal(st.connection.since, new Date(T0).toISOString());
  const connect = b.seen.find((f) => f.command === "CONNECT");
  assert.equal(connect.headers["client-id"], SUBSCRIPTION);
  assert.match(connect.headers["heart-beat"], new RegExp(`^${PROMISE_MS},`));
  for (let i = 1; i <= 10; i++) {
    b.send([movement(`a${i}`), movement(`b${i}`)]);
    await tick();
    st = await cycle(b, T0 + i * MIN);
    assert.equal(st.ok, true);
    assert.equal(st.lastDrain.messages, 2, "each minute's, once");
  }
  st = await cycle(b, T0 + 11 * MIN);
  assert.equal(st.ok, true, "a quiet minute is fine");
  assert.equal(st.lastDrain.messages, 0);
  assert.equal(st.totals.movements, 21);
  assert.equal(b.logins, 1);
  assert.deepEqual(st.connection.logins, { day: "2026-12-13", n: 1 });
  assert.ok(!b.seen.some((f) => f.command === "DISCONNECT" || f.command === "UNSUBSCRIBE"));
  link.close();
  assert.ok(b.seen.some((f) => f.command === "DISCONNECT"));
});

test("link: cut after a good while, it logs in again the same minute; nothing received is lost", async () => {
  const { link, cycle } = setup();
  const b = broker();
  await cycle(b, T0);
  b.send([movement("last")]);
  await tick();
  b.cut();
  await tick();
  const st = await cycle(b, T0 + STEADY_MS);
  assert.equal(st.ok, true);
  assert.equal(b.logins, 2);
  assert.equal(st.lastDrain.messages, 2, "what came before the cut, and after the new login");
  assert.match(st.connection.lastFailure.error, /closed the connection \(after 5 min\)/);
  link.close();
});

test("link: one that keeps being cut at once isn't followed by a login every minute", async () => {
  const { link, cycle } = setup();
  const b = broker();
  let last = 0;
  for (let i = 0; i < 30; i++) {
    const before = b.logins;
    await cycle(b, T0 + i * MIN);
    if (b.logins > before) {
      last = i;
      b.cut();
      await tick();
    }
  }
  assert.ok(last > 20, "it never gives up");
  assert.ok(b.logins <= 9, `${b.logins} logins in 30 minutes`);
  link.close();
});

test("cycle: refused (AMQ339009), one quick second try, then silence for longer than the block", async () => {
  assert.equal(waitMs(1, "STOMP ERROR: AMQ339009 x"), REFUSED_FIRST_MS);
  assert.equal(waitMs(2, "STOMP ERROR: AMQ339009 x"), REFUSED_MS);
  assert.equal(waitMs(9, "STOMP ERROR: AMQ339009 x"), REFUSED_MS);
  assert.ok(REFUSED_MS > 20 * MIN);
  assert.equal(waitMs(3, "STOMP ERROR: bad login"), 4 * MIN);
  const { link, cycle } = setup();
  const b = broker({ refuse: 2 });
  const at = [];
  let st;
  for (let i = 0; i <= 27; i++) {
    const before = b.logins;
    st = await cycle(b, T0 + i * MIN);
    if (b.logins > before) at.push(i);
    if (i === 26) assert.deepEqual([st.ok, st.skipped, st.failures], [false, true, 2]);
  }
  assert.deepEqual(at, [0, 2, 27]);
  assert.equal(st.ok, true);
  assert.equal(st.failures, 0);
  assert.equal(st.failingSince, null);
  assert.match(st.connection.lastFailure.error, /AMQ339009/, "the last failure stays readable");
  link.close();
});

test("cycle: the broker's whole reason is in the status, never the login", async () => {
  const { files, cycle } = setup();
  const b = broker({ refuse: 9, refusal: { message: "AMQ339009 Exception getting session" }, body: "too many connections for someone@example.test / s3cret" });
  const st = await cycle(b, T0);
  assert.equal(st.error, "STOMP ERROR: AMQ339009 Exception getting session: too many connections for *** / ***");
  assert.ok(!/s3cret|someone@/.test(files.get("uk/rt/status.json")));
});

test("link: a broker that promised heart-beats and goes silent counts as gone; one that didn't may be quiet", async () => {
  for (const [beat, alive] of [["10000,10000", false], ["0,10000", true], [null, true]]) {
    const link = new Link();
    await link.connect({ open: broker({ beat }).open, login: "a", passcode: "b", now: T0, idleMs: 20, firstMs: 50 });
    assert.equal(link.alive(), true);
    link.lastByte -= SILENT_MS + 1000;
    assert.equal(link.alive(), alive, String(beat));
    assert.equal(link.lost(), !alive);
    link.close();
  }
});

test("link: hung up on before an answer, or an error after the login: connect() says why", async () => {
  const link = new Link();
  const deaf = async () => ({ write: async () => {}, read: async () => ({ done: true }), close: () => {} });
  await assert.rejects(link.connect({ open: deaf, login: "a", passcode: "b" }), /closed the connection/);
  const b = broker();
  const go = link.connect({ open: b.open, login: "a", passcode: "b", idleMs: 200 });
  go.catch(() => {});
  await tick();
  b.live.push(encodeFrame("ERROR", { message: "AMQ229032: no permission" }));
  await assert.rejects(go, /no permission/);
  assert.equal(link.alive(), false);
  assert.equal(link.lost(), false, "never counted as connected");
});

test("persist: everything in the state comes back, so no job forgets when it last ran", async () => {
  const state = emptyState();
  for (let i = 0; i < 950; i++) state.trains[`t${i}`] = { id: `t${i}`, delay: i };
  Object.assign(state, { failures: 2, nextLoginAt: T0, tsr: { triedAt: T0 }, bikes: { triedAt: 1 }, lifts: { triedAt: 2 }, stepfree: { triedAt: 3 }, tflLm: "x", logins: { day: "2026-12-13", n: 1 }, aNewJob: { triedAt: 4 } });
  const { puts, chunks } = pack(state);
  assert.equal(chunks, 3);
  const stored = structuredClone(puts);
  const back = await unpack(async (k) => stored[k]);
  assert.deepEqual(back, { state, chunks: 3 });
  // Nothing stored yet.
  assert.deepEqual(await unpack(async () => undefined), { state: emptyState(), chunks: 0 });
});

test("the Worker keeps its state with pack() and unpack(), whole", async () => {
  const { readFile } = await import("node:fs/promises");
  const src = await readFile(new URL("../src/index.js", import.meta.url), "utf8");
  assert.match(src, /await unpack\(/);
  assert.match(src, /pack\(state\)/);
  assert.match(src, /link: this\.link/);
});
