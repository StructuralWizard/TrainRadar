// The UK ingest Worker's minute (plan 3, phase 3c), without Cloudflare
// imports so it runs in Node tests: take TRUST's messages from the lasting
// connection (link.js), logging in if there is none, update the trains, write
// uk/rt/trip_updates.pb and uk/rt/status.json to the live bucket.

import { OLD_SUBSCRIPTIONS, removeSubscription } from "./drain.js";
import { Link } from "./link.js";
import { applyMessage, expire, tripUpdates } from "./trust.js";
import { encodeTripUpdates } from "./gtfsrt.js";
import { refreshIncidents } from "./kb.js";
import { refreshTfl } from "./tfl.js";
import { captureTsr } from "./tsr.js";
import { refreshBikes } from "./bikes.js";
import { refreshLifts } from "./lifts.js";
import { refreshStepFree } from "./stepfree.js";

export const CYCLE_MS = 60_000;
export const CACHE = "public, max-age=30";
/**
 * After a failed login, wait before the next one: 1, 2, 4… minutes, at most
 * an hour (a wrong password, the broker down, the network).
 */
export const BACKOFF_MAX_MS = 60 * 60_000;
export function backoffMs(failures) {
  return Math.min(BACKOFF_MAX_MS, CYCLE_MS * 2 ** Math.max(0, failures - 1));
}
/**
 * Refused with AMQ339009: the account connected too often and is blocked for
 * some 20 minutes, and a try meanwhile starts them again (CACI, who run the
 * feeds, quoted on openraildata-talk, May 2025). So: stop for longer than
 * that, then try once. Only the first refusal gets a quick second try: just
 * after a redeploy it's the client-id our cut connection still holds.
 */
export const REFUSED_FIRST_MS = 2 * 60_000;
export const REFUSED_MS = 25 * 60_000;
export function waitMs(failures, error) {
  if (!/AMQ339009/.test(error || "")) return backoffMs(failures);
  return failures <= 1 ? REFUSED_FIRST_MS : REFUSED_MS;
}
/** A connection that lasted less than this didn't work out: wait before the
 * next (1, 2, 4, at most 5 minutes), never one login after another. */
export const STEADY_MS = 5 * 60_000;

/** Never the login or the password in a status anyone can read. */
function hide(text, env) {
  let out = String(text || "");
  for (const v of [env.NETWORK_RAIL_PASSWORD, env.NETWORK_RAIL_USERNAME]) if (v) out = out.replaceAll(v, "***");
  return out.slice(0, 300);
}

/**
 * One minute's work, with the I/O injected (tests run it in Node). `link`:
 * the connection kept between minutes; without one, it is opened for this
 * minute and closed after it.
 */
export async function runCycle({ state, env, open, link = null, fetchFn = fetch, now = Date.now() }) {
  const lasting = link || new Link();
  try {
    return await minute({ state, env, open, link: lasting, fetchFn, now });
  } finally {
    if (!link) lasting.close();
  }
}

async function minute({ state, env, open, link, fetchFn, now }) {
  const cycle = { at: new Date(now).toISOString(), ok: true, frames: 0, messages: 0, bytes: 0, ms: 0 };
  const take = () => {
    const got = link.take();
    for (const m of got.list) applyMessage(state, m, now);
    for (const k of ["frames", "messages", "bytes"]) cycle[k] += got[k];
  };
  const failed = (error, wait) => {
    cycle.ok = false;
    cycle.error = hide(error, env);
    state.failingSince ||= cycle.at;
    state.nextLoginAt = now + wait;
    state.lastError = cycle.error;
    state.lastFailure = { at: cycle.at, error: cycle.error };
  };
  take(); // what arrived since the last minute, also if it has ended since
  if (link.lost()) {
    const lived = now - link.since;
    const why = `${link.ended} (after ${Math.round(lived / 60_000)} min)`;
    link.close();
    state.shortLived = lived < STEADY_MS ? (state.shortLived || 0) + 1 : 0;
    if (state.shortLived) failed(why, Math.min(STEADY_MS, backoffMs(state.shortLived)));
    else state.lastFailure = { at: cycle.at, error: hide(why, env) };
  } else if (link.alive() && now - link.since >= STEADY_MS) state.shortLived = 0;
  if (!link.alive()) {
    // Waiting after a failed login: none this minute (the notices and the
    // status still update).
    if (state.nextLoginAt && now < state.nextLoginAt) {
      cycle.ok = false;
      cycle.skipped = true;
      cycle.error = state.lastError || "waiting before the next login";
    } else {
      state.lastLoginAt = cycle.at;
      const day = cycle.at.slice(0, 10);
      if (state.logins?.day !== day) state.logins = { day, n: 0 };
      state.logins.n += 1;
      const t0 = Date.now();
      try {
        await link.connect({ open, login: env.NETWORK_RAIL_USERNAME, passcode: env.NETWORK_RAIL_PASSWORD, now });
        state.failures = 0;
      } catch (e) {
        state.failures = (state.failures || 0) + 1;
        const error = String(e?.message || e);
        failed(error, waitMs(state.failures, error));
      }
      cycle.ms = Date.now() - t0;
      take();
    }
  }
  if (cycle.ok) {
    state.lastLoginAt = cycle.at;
    state.failingSince = null;
    state.nextLoginAt = null;
    state.lastError = null;
  }
  expire(state, now);
  const updates = tripUpdates(state);
  if (cycle.ok) {
    state.feedLm = new Date(now).toUTCString();
    await env.LIVE.put("uk/rt/trip_updates.pb", encodeTripUpdates(updates, Math.round(now / 1000)), {
      httpMetadata: { contentType: "application/x-protobuf", cacheControl: CACHE },
    });
  }
  // Old durable subscriptions: removed once the broker lets us (at most every
  // 10 minutes each, and not while backing off), so it stops queueing
  // messages nobody reads.
  state.removed ||= [];
  for (const name of OLD_SUBSCRIPTIONS) {
    if (!cycle.ok || state.removed.includes(name) || now - (state.removeTriedAt || 0) < 10 * 60_000) continue;
    state.removeTriedAt = now;
    try {
      await removeSubscription({ open, login: env.NETWORK_RAIL_USERNAME, passcode: env.NETWORK_RAIL_PASSWORD, name });
      state.removed.push(name);
    } catch {
      // still held: next time
    }
  }
  // The speed restrictions' capture (tsr.js): every six hours, and only
  // after a good TRUST drain (never while the broker is refusing logins).
  const tsr = cycle.ok ? await captureTsr({ state, env, open, now }).catch(() => state.tsr || null) : state.tsr || null;
  // National Rail incidents, every few minutes (never stops the TRUST work).
  await refreshIncidents({ state, env, fetchFn, now }).catch(() => {});
  // London Underground, DLR and Trams: TfL's arrivals matched to the
  // timetable (tfl.js), with the key; independent of TRUST.
  const tfl = env.UK_TFL_APP_KEY ? await refreshTfl({ env, fetchFn, now, encode: encodeTripUpdates }) : null;
  // London's cycle hire docks, every few minutes (with the same key).
  const bikes = env.UK_TFL_APP_KEY ? await refreshBikes({ state, env, fetchFn, now }).catch(() => state.bikes || null) : null;
  // Lifts out of service at London's stations, every five minutes.
  const lifts = env.UK_TFL_APP_KEY ? await refreshLifts({ state, env, fetchFn, now }).catch(() => state.lifts || null) : null;
  // Which of London's stations are step-free, once a day.
  const stepfree = env.UK_TFL_APP_KEY ? await refreshStepFree({ state, env, fetchFn, now }).catch(() => state.stepfree || null) : null;
  // When TfL's file was last written: the app downloads a feed only when
  // this stamp changes (web/js/source.js changedFeeds), so without it the
  // Underground, DLR and Trams never got their delays.
  if (tfl?.ok) state.tflLm = new Date(now).toUTCString();
  const trains = Object.values(state.trains);
  const status = {
    updatedAt: cycle.at,
    ok: cycle.ok,
    error: cycle.error || null,
    failingSince: state.failingSince || null,
    // Backing off: how many logins failed in a row, and when the next one is.
    failures: state.failures || 0,
    nextLoginAt: state.nextLoginAt ? new Date(state.nextLoginAt).toISOString() : null,
    skipped: !!cycle.skipped,
    lastDrain: { frames: cycle.frames ?? 0, messages: cycle.messages ?? 0, bytes: cycle.bytes ?? 0, ms: cycle.ms ?? 0 },
    trains: trains.length,
    withDelay: trains.filter((t) => t.delay !== undefined).length,
    activated: trains.filter((t) => t.uid).length,
    canceled: trains.filter((t) => t.canceled).length,
    published: updates.length,
    totals: state.counts,
    // The connection: since when (null: none), today's logins (UTC; the aim
    // is one or two, not one a minute), and the last time one failed or ended.
    connection: { since: link.alive() ? new Date(link.since).toISOString() : null, logins: state.logins || null, lastFailure: state.lastFailure || null },
    incidents: state.kb || null,
    oldSubscriptionsRemoved: state.removed,
    // The speed restrictions' capture: when it last looked, what it got, its files.
    tsr: tsr ? { at: tsr.at || null, ok: tsr.ok ?? null, error: tsr.error || null, messages: tsr.messages ?? 0, bytes: tsr.bytes ?? 0, total: tsr.total || 0, files: tsr.files || [], ended: tsr.ended || null } : null,
    tfl,
    bikes: bikes ? { at: bikes.at || null, ok: bikes.ok ?? null, error: bikes.error || null, docks: bikes.docks || 0 } : null,
    lifts: lifts ? { at: lifts.at || null, ok: lifts.ok ?? null, error: lifts.error || null, stations: lifts.stations || 0 } : null,
    stepfree: stepfree ? { at: stepfree.at || null, ok: stepfree.ok ?? null, error: stepfree.error || null, stations: stepfree.stations || 0, yes: stepfree.yes || 0 } : null,
    // The same shape as Spain's poller status (backend/src/poller.js), so
    // the app's live mode reads the UK feed with the same code.
    feeds: {
      "trip_updates.pb": { ok: cycle.ok, fetchedAt: cycle.skipped ? state.lastLoginAt || null : cycle.at, renfeLastModified: state.feedLm || null },
      ...(tfl ? { "tfl_updates.pb": { ok: tfl.ok, fetchedAt: tfl.ok ? tfl.at : null, renfeLastModified: state.tflLm || null, kept: tfl.trips ?? 0 } } : {}),
    },
  };
  await env.LIVE.put("uk/rt/status.json", JSON.stringify(status), {
    httpMetadata: { contentType: "application/json", cacheControl: "public, max-age=10" },
  });
  return status;
}

