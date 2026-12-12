// One cycle's work for a country's feeds, with the I/O injected so the
// tests run it in Node: fetch one of its feeds (within the provider's call
// budget), keep its operator's entities, write them to the live bucket next
// to Spain's and the UK's, and publish status.json in the same shape as
// theirs, so the app's live mode reads it with the same code. Each country
// (ireland.js, france.js) says where its feeds are, how often, with which
// headers, and what to keep.

import { filterFeed } from "./gtfsrt.js";
import { concat } from "./protobuf.js";
import { IE, feedFor } from "./ireland.js";
import { providerSaid } from "./said.js";

/** Ireland's cycle (kept for the tests; each country has its `cycleMs`). */
export const CYCLE_MS = IE.cycleMs;
export const CACHE = "public, max-age=30";
/** status.json is rewritten at most this often, unless a feed changed or the
 * country started or stopped failing (each write is an R2 Class A
 * operation, billed past a million a month). The app reads it every 10 s. */
export const STATUS_EVERY_MS = 30_000;
/** No file in the bucket is rewritten more often than this (the
 * maintainer's decision of 7 December 2026, to cut R2 writes): a feed that
 * changed sooner is held, and the newest is written once this has passed.
 * Countries whose feeds take turns keep calling at their own pace (each
 * call is another feed, or another station), but publish at this one. */
export const WRITE_EVERY_MS = 30_000;

/** While nothing changes (at night, mostly), a country polls less often:
 * after a round of its feeds unchanged, every 2 cycles; after two rounds,
 * every 4; never slower than QUIET_CAP_MS between calls (nor slower than its
 * own cycle), so its trains' data stays under the app's 2 minutes before it
 * calls it stale (a feed of a rotating country, Australia's GPS, comes every
 * fourth call). The first change brings it back to every cycle. */
export const QUIET_MAX = 4;
export const QUIET_CAP_MS = 15_000;
export function nextDelayMs(state, country) {
  const round = Math.max(1, country.feeds?.length || 1);
  const q = state.quiet || 0;
  const slowed = country.cycleMs * (q >= 2 * round ? QUIET_MAX : q >= round ? 2 : 1);
  return Math.max(country.cycleMs, Math.min(slowed, QUIET_CAP_MS));
}

/** A feed's fingerprint: SHA-256 of its entities (hex), to skip rewriting a
 * feed the provider sent again unchanged. */
export async function fingerprint(bytes) {
  const d = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
  return Array.from(d, (b) => b.toString(16).padStart(2, "0")).join("");
}
/** After a failure, wait 1, 2, 4… minutes before the next call, at most 30. */
export const BACKOFF_MAX_MS = 30 * 60_000;
export const backoffMs = (failures) => Math.min(BACKOFF_MAX_MS, 60_000 * 2 ** Math.max(0, failures - 1));

export const emptyState = () => ({ minute: 0, failures: 0, nextAt: null, failingSince: null, lastError: null, feeds: {}, calls: { day: "", n: 0 } });

/** A feed that refuses us (401, 403, 404: a key without that product, or a
 * feed gone) rests this long before it is asked again; the others keep
 * their turns. */
export const REFUSED_REST_MS = 30 * 60_000;
/** Calls a country may make in a UTC day: its planned rate (one per
 * cycleMs) and a quarter more, or its own `dailyMax`. A safety net, so a
 * scheduling fault (two alarms, a tight loop) can't hammer a provider into
 * banning us; the planned rates are within each provider's quota. */
export const dailyCap = (country) => country.dailyMax ?? Math.ceil((1.25 * 86_400_000) / country.cycleMs);

/** How often a feed's turn comes, in ms: its `every`, or the whole round. */
export function feedEveryMs(country, name) {
  const turns = country.rotate ? country.feeds.length : country.feeds.find((f) => f.name === name)?.every || 1;
  return country.cycleMs * turns;
}

/** The pause a 429 or 503 asks for (its Retry-After, seconds or a date), in
 * ms; null when it doesn't say. */
export function retryAfterMs(value, now = Date.now()) {
  if (!value) return null;
  const s = Number(value);
  if (Number.isFinite(s)) return Math.max(0, s * 1000);
  const t = Date.parse(value);
  return Number.isFinite(t) ? Math.max(0, t - now) : null;
}

/** Calls made so far this UTC day (the counter resets at midnight UTC). */
function callsToday(state, now) {
  const day = new Date(now).toISOString().slice(0, 10);
  if (!state.calls || state.calls.day !== day) state.calls = { day, n: 0 };
  return state.calls.n;
}

export async function runCycle({ state, env, fetchFn = fetch, now = Date.now(), country = IE }) {
  const at = new Date(now).toISOString();
  const cycle = { at, ok: true, feed: null, skipped: false, error: null };
  // When each file was last written (WRITE_EVERY_MS).
  const puts = (state.puts ||= {});
  const due = (key) => now - (puts[key] ?? -Infinity) >= WRITE_EVERY_MS;
  const missing = country.missing(env);
  if (missing) {
    cycle.ok = false;
    cycle.error = missing;
  } else if (state.nextAt && now < state.nextAt) {
    cycle.ok = false;
    cycle.skipped = true;
    cycle.error = state.lastError || "backing off";
  } else if (callsToday(state, now) >= dailyCap(country)) {
    cycle.ok = false;
    cycle.skipped = true;
    cycle.error = `daily call cap reached (${dailyCap(country)})`;
  } else {
    let feed = feedFor(state.minute, country);
    // A feed whose own key isn't set (Switzerland: one key per API) gives
    // its turn to the main feed.
    if (country.ready && !country.ready(env, feed)) feed = country.feeds[0];
    state.minute = (state.minute + 1) % 1_000_000;
    cycle.feed = feed.name;
    const resting = state.feeds[feed.name]?.restUntil;
    if (resting && now < resting) {
      // This feed refused us lately: its turn passes without a call.
      cycle.ok = false;
      cycle.skipped = true;
      cycle.error = state.feeds[feed.name].error || "resting";
    } else
    try {
      state.calls.n++;
      // Sweden: the key in the URL (Trafiklab's only way; AGENTS.md). Errors
      // name feed.path, never this URL.
      let bytes;
      if (feed.produce) {
        // Denmark: messages received from a queue and merged into the
        // feed's own state, not one file fetched.
        bytes = (await feed.produce({ env, fetchFn, now, feed })).bytes;
      } else {
        const url = country.url ? country.url(env, feed) : country.base + feed.path;
        const r = await fetchFn(url, { headers: country.headers(env, feed) });
        if (!r.ok) {
          // With the provider's own words (a quota, a moved API…); keys are
          // masked when the error is recorded, below.
          const said = await providerSaid(r);
          const err = new Error(`${feed.path}: HTTP ${r.status}${said}`);
          err.status = r.status;
          if (r.status === 429 || r.status === 503) err.retryAfter = retryAfterMs(r.headers?.get?.("retry-after"), now);
          // A spent quota (Belgium's gateway: 403 "Out of call volume quota.
          // Quota will be replenished in 04:31:37."): no calls until then.
          const q = said.match(/quota[^(]*replenished in (\d+):(\d\d):(\d\d)/i);
          if (q) Object.assign(err, { quota: true, retryAfter: ((+q[1] * 60 + +q[2]) * 60 + +q[3]) * 1000 });
          throw err;
        }
        bytes = new Uint8Array(await r.arrayBuffer());
      }
      if (bytes.length === 0) throw new Error(`${feed.path}: empty response`);
      // JSON sources (Poland) become GTFS-Realtime here.
      if (feed.convert) bytes = feed.convert(bytes, now);
      const keep = await country.keep(feed.name, bytes, { env, fetchFn, now });
      const out = filterFeed(bytes, keep || (() => true));
      const meta = { httpMetadata: { contentType: "application/x-protobuf", cacheControl: CACHE } };
      // The same entities as last time: the file in the bucket stays, and so
      // does its Last-Modified, so the app doesn't download it again either.
      const fp = await fingerprint(out.body);
      const before = state.feeds[feed.name];
      const same = before?.ok && before.fp === fp && before.lm;
      // Changed, but written less than WRITE_EVERY_MS ago: held. Its old
      // fingerprint stays, so its next call writes whatever is newest then.
      const held = !same && !due(feed.name);
      if (!same) cycle.changed = true;
      if (!same && !held) {
        await env.LIVE.put(country.prefix + feed.name, out.bytes, meta);
        puts[feed.name] = now;
        cycle.wrote = true;
        // Parts of one file (Switzerland's planned and unplanned alerts):
        // the whole is put together below, at the same pace.
        if (feed.part) (state.stale ||= {})[feed.part] = true;
      }
      state.feeds[feed.name] = { ok: true, restUntil: null, fetchedAt: at, lm: same || held ? before.lm : new Date(now).toUTCString(), fp: held ? before.fp : fp, entities: out.total, kept: out.kept, bytes: out.bytes.length };
      state.failures = 0;
      state.nextAt = null;
      state.failingSince = null;
      state.lastError = null;
    } catch (e) {
      cycle.ok = false;
      cycle.error = String(e?.message || e)
        .replaceAll(env.SE_TRAFIKLAB_RT_KEY || "\u0000", "***")
        .replaceAll(env.SE_TRAFIKVERKET_KEY || "\u0000", "***")
        .replaceAll(env.DK_NAP_CLIENT_SECRET || "\u0000", "***")
        .replaceAll(env.DE_DB_API_KEY || "\u0000", "***")
        .replaceAll(env.DE_DB_CLIENT_ID || "\u0000", "***")
        .replaceAll(env.BE_SNCB_KEY || "\u0000", "***")
        .replaceAll(env.AU_NSW_API_KEY || "\u0000", "***")
        .replaceAll(env.AU_VIC_API_KEY || "\u0000", "***")
        .replaceAll(env.NZ_METLINK_API_KEY || "\u0000", "***")
        .replaceAll(env.NZ_AT_API_KEY || "\u0000", "***")
        .replaceAll(env.SG_LTA_ACCOUNT_KEY || "\u0000", "***")
        .slice(0, 300);
      state.failures = (state.failures || 0) + 1;
      // Sweden's regions take turns: one failing region skips its turn
      // instead of stopping the others...
      if (!country.rotate) state.nextAt = now + backoffMs(state.failures);
      // ...unless the provider says we call too often (429, 503): then the
      // whole country pauses, as long as it asks and at least the backoff.
      if (e?.status === 429 || e?.status === 503 || e?.quota) state.nextAt = now + Math.max(backoffMs(state.failures), e.retryAfter || 0);
      // A rotating country whose feeds all fail in a row backs off too.
      else if (country.rotate && state.failures >= country.feeds.length + 1) state.nextAt = now + backoffMs(state.failures - country.feeds.length);
      // A feed that refuses us rests; the country's other feeds go on.
      if (e?.status === 401 || e?.status === 403 || e?.status === 404) {
        state.feeds[feed.name] = { ...(state.feeds[feed.name] || {}), ok: false, restUntil: now + REFUSED_REST_MS, error: cycle.error };
      }
      // A refused login (Denmark, Germany) won't fix itself: wait the longest.
      if (e?.fatal) state.nextAt = now + BACKOFF_MAX_MS;
      state.failingSince ||= at;
      state.lastError = cycle.error;
      if (state.feeds[feed.name]) Object.assign(state.feeds[feed.name], { ok: false, error: cycle.error });
    }
  }
  // A file made of parts whose parts changed: all its parts' entities, one
  // after the other (repeated protobuf fields concatenate), read back from
  // the bucket; at most every WRITE_EVERY_MS too.
  for (const part of Object.keys(state.stale || {})) {
    if (!country.parts?.[part] || !due(part)) continue;
    try {
      const parts = [];
      for (const name of country.parts[part]) {
        const o = await env.LIVE.get(country.prefix + name);
        parts.push(o ? new Uint8Array(await o.arrayBuffer()) : new Uint8Array());
      }
      await env.LIVE.put(country.prefix + part, concat(parts), { httpMetadata: { contentType: "application/x-protobuf", cacheControl: CACHE } });
      puts[part] = now;
      (state.wholes ||= {})[part] = new Date(now).toUTCString();
      delete state.stale[part];
    } catch {
      // next cycle
    }
  }
  // The files made of parts, as the apps ask for them: the apps download
  // only what the status lists, by name, when its renfeLastModified changes.
  // Without these lines they never fetched trip_updates.pb in Denmark or
  // Sweden, nor Australia's and New Zealand's files (no delays, no "Updated").
  const newest = (dates) => dates.filter(Boolean).sort((x, y) => Date.parse(x) - Date.parse(y)).at(-1);
  const wholes = [];
  for (const [whole, names] of Object.entries(country.parts || {})) {
    const got = names.map((name) => state.feeds[name]).filter((f) => f?.lm);
    const written = state.wholes?.[whole];
    // No part fetched yet, or the first whole still to be written: not listed.
    if (!got.length || (!written && state.stale?.[whole])) continue;
    // Checked as lately as its newest part; changed when it was last put
    // together (before this was recorded: when its newest part changed).
    wholes.push([whole, { ok: got.some((f) => f.ok), fetchedAt: newest(got.map((f) => f.fetchedAt)), renfeLastModified: written || newest(got.map((f) => f.lm)) }]);
  }
  const status = {
    updatedAt: at,
    callsToday: state.calls?.n || 0,
    dailyCap: dailyCap(country),
    // Its planned pace, so a slow country (Belgium, every 15 minutes) isn't
    // taken for a stopped one (world.js, backend-ops).
    everyMs: country.cycleMs,
    ok: cycle.ok,
    error: cycle.error,
    skipped: cycle.skipped,
    fetched: cycle.feed,
    failingSince: state.failingSince,
    failures: state.failures || 0,
    nextCallAt: state.nextAt ? new Date(state.nextAt).toISOString() : null,
    source: country.source,
    // The same shape as Spain's and the UK's (renfeLastModified is the
    // field the app reads for "this file changed").
    feeds: Object.fromEntries(
      wholes.concat(Object.entries(state.feeds).map(([name, f]) => [name, { ok: f.ok, fetchedAt: f.fetchedAt, everyMs: feedEveryMs(country, name), renfeLastModified: f.lm, entities: f.entities, kept: f.kept, bytes: f.bytes, ...(f.ok === false && f.error ? { error: f.error } : {}) }])),
    ),
  };
  // Quiet cycles: a feed fetched and unchanged (failures and skipped turns
  // don't count either way).
  if (cycle.changed) state.quiet = 0;
  else if (cycle.ok && !cycle.skipped && cycle.feed) state.quiet = (state.quiet || 0) + 1;
  // Written when the country starts or stops failing, and otherwise at most
  // every STATUS_EVERY_MS (not with every feed written: that doubled the
  // bucket's writes).
  const failing = state.failingSince || null;
  if (failing !== (state.statusFailing ?? null) || !state.statusAt || now - state.statusAt >= STATUS_EVERY_MS) {
    await env.LIVE.put(country.prefix + "status.json", JSON.stringify(status), {
      httpMetadata: { contentType: "application/json", cacheControl: "public, max-age=10" },
    });
    state.statusAt = now;
    state.statusFailing = failing;
    status.written = true;
  }
  return status;
}
