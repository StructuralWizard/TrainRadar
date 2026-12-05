// Bus timetables (docs/plan-buses.md, "Times"): the weekly files that
// tools/uk/bus-times.py builds (gzip members, one JSON document each, in
// files of at most 256 MiB) and their index, in the live bucket under
// bus/times/; a pointer is [file, offset, length]. A stop's next departures
// take two byte-range reads (its tile's stop index, then its own document);
// a trip's stops take two more (its shard, then the trip).

import { Z } from "./tiles.js";

export const TIMES_INDEX = "bus/times/index.json";
const TIMES_DIR = "bus/times/";
const INDEX_MS = 3600_000;
export const SHARDS = 512;
/** How far ahead a stop's board looks, and how many departures at most. */
export const AHEAD_S = 3 * 3600;
export const MAX_DEPARTURES = 30;
const STOP_S = 60;
const TRIP_S = 3600;
const LONDON = "Europe/London";

/** FNV-1a (32 bits) of the UTF-8 bytes, modulo SHARDS: the same as bus-times.py shard_of. */
export function shardOf(id) {
  let h = 0x811c9dc5;
  for (const b of new TextEncoder().encode(id)) h = Math.imul(h ^ b, 0x01000193) >>> 0;
  return h % SHARDS;
}

/** London's offset from UTC, in seconds, at the instant ms. */
function londonOffsetS(ms) {
  const p = Object.fromEntries(
    new Intl.DateTimeFormat("en-GB", { timeZone: LONDON, hourCycle: "h23", year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", second: "2-digit" })
      .formatToParts(new Date(ms))
      .map((x) => [x.type, Number(x.value)]),
  );
  return (Date.UTC(p.year, p.month - 1, p.day, p.hour, p.minute, p.second) - Math.floor(ms / 1000) * 1000) / 1000;
}

/** "YYYY-MM-DD": London's date at the instant ms. */
export function londonDate(ms) {
  return new Date(ms + londonOffsetS(ms) * 1000).toISOString().slice(0, 10);
}

/** The epoch seconds of a GTFS service day's "midnight": noon London time
 * less 12 hours, which is right on the days the clocks change too. */
export function serviceMidnightS(date) {
  const noonUtc = Date.parse(`${date}T12:00:00Z`);
  return noonUtc / 1000 - londonOffsetS(noonUtc) - 12 * 3600;
}

const dayIndex = (base, date) => Math.round((Date.parse(`${date}T00:00:00Z`) - Date.parse(`${base}T00:00:00Z`)) / 86_400_000);
const addDays = (date, n) => new Date(Date.parse(`${date}T00:00:00Z`) + n * 86_400_000).toISOString().slice(0, 10);

async function gunzipJson(o) {
  const stream = new Blob([await o.arrayBuffer()]).stream().pipeThrough(new DecompressionStream("gzip"));
  return JSON.parse(await new Response(stream).text());
}

let index = { at: 0, doc: null };
const tileIndexes = new Map(); // "file x/y" → {stop id: [offset, length]}, a few at a time
export const resetTimes = () => {
  index = { at: 0, doc: null };
  tileIndexes.clear();
};

async function loadIndex(env, now) {
  if (index.doc && now - index.at < INDEX_MS) return index.doc;
  const o = await env.LIVE.get(TIMES_INDEX);
  index = o ? { at: now, doc: JSON.parse(await o.text()) } : { at: now - INDEX_MS + 60_000, doc: index.doc };
  return index.doc;
}

async function part(env, idx, at) {
  const o = await env.LIVE.get(TIMES_DIR + idx.files[at[0]], { range: { offset: at[1], length: at[2] } });
  return o ? gunzipJson(o) : null;
}

async function tileStops(env, idx, x, y) {
  const k = `${idx.files[0]} ${x}/${y}`;
  if (tileIndexes.has(k)) return tileIndexes.get(k);
  const at = idx.tiles?.[`${x}/${y}`];
  const doc = at ? await part(env, idx, at) : {};
  if (doc === null) return null;
  if (tileIndexes.size >= 64) tileIndexes.delete(tileIndexes.keys().next().value);
  tileIndexes.set(k, doc);
  return doc;
}

/** How far back `?past=1` goes: the trips due here up to half an hour ago
 * (the app looks among them for the trip of a bus the feed doesn't name). */
export const PAST_S = 30 * 60;

/** A stop's departures from nowS (less `pastS`) to nowS + AHEAD_S, at most
 * MAX_DEPARTURES, from the services of yesterday (times past 24:00) and today:
 * {"r": routes, "h": headsigns, "d": [[epoch seconds, route index, headsign index, trip id]…]}. */
export function nextDepartures(doc, base, days, nowS, pastS = 60) {
  const today = londonDate(nowS * 1000);
  const out = [];
  for (const date of [addDays(today, -1), today]) {
    const i = dayIndex(base, date);
    if (i < 0 || i >= days) continue;
    const mid = serviceMidnightS(date);
    for (const [secs, ri, hi, m, trip] of doc.d) {
      const t = mid + secs;
      if (t >= nowS - pastS && t <= nowS + AHEAD_S && (m >> i) & 1) out.push([t, ri, hi, trip]);
    }
  }
  out.sort((a, b) => a[0] - b[0]);
  return { r: doc.r, h: doc.h, d: out.slice(0, MAX_DEPARTURES) };
}

const json = (body, maxAge, code = 200) =>
  new Response(JSON.stringify(body), {
    status: code,
    headers: { "Content-Type": "application/json", "Cache-Control": maxAge ? `public, max-age=${maxAge}` : "no-store", "Access-Control-Allow-Origin": "*" },
  });

async function cached(ctx, key, make) {
  const cache = caches.default;
  const hit = await cache.match(key);
  if (hit) return hit;
  const res = await make();
  if (res.ok) ctx.waitUntil(cache.put(key, res.clone()));
  return res;
}

/** /v1/stop/11/<x>/<y>/<stop id>: the stop's next departures; with
 * `past`, those of the last half hour too. */
export async function stopBoard(env, ctx, x, y, stopId, now = Date.now(), past = false) {
  const idx = await loadIndex(env, now);
  if (!idx?.files?.length) return json({ error: "no bus times yet" }, 300, 404);
  const slot = Math.floor(now / (STOP_S * 1000));
  const key = new Request(`https://bus.mytrainradar.com/v1/stop/${Z}/${x}/${y}/${encodeURIComponent(stopId)}?f=${idx.files[0]}&s=${slot}${past ? "&p=1" : ""}`);
  return cached(ctx, key, async () => {
    const stops = await tileStops(env, idx, x, y);
    if (stops === null) return json({ error: "bus times file missing" }, 60, 503);
    const at = stops[stopId];
    const nowS = Math.floor(now / 1000);
    if (!at) return json({ id: stopId, at: nowS, r: [], h: [], d: [] }, STOP_S);
    const doc = await part(env, idx, at);
    if (!doc) return json({ error: "bus times file missing" }, 60, 503);
    return json({ id: stopId, at: nowS, ...nextDepartures(doc, idx.base, idx.days, nowS, past ? PAST_S : 60) }, STOP_S);
  });
}

/** /v1/trip/<trip id>: the trip's route, headsign, days and stops, as built. */
export async function tripStops(env, ctx, tripId, now = Date.now()) {
  const idx = await loadIndex(env, now);
  if (!idx?.files?.length) return json({ error: "no bus times yet" }, 300, 404);
  const key = new Request(`https://bus.mytrainradar.com/v1/trip/${encodeURIComponent(tripId)}?f=${idx.files[0]}`);
  return cached(ctx, key, async () => {
    const at = idx.shards?.[shardOf(tripId)];
    const shard = at ? await part(env, idx, at) : {};
    if (shard === null) return json({ error: "bus times file missing" }, 60, 503);
    if (!shard[tripId]) return json({ error: "no such trip" }, TRIP_S, 404);
    const doc = await part(env, idx, shard[tripId]);
    if (!doc) return json({ error: "bus times file missing" }, 60, 503);
    return json({ ...doc, base: idx.base }, TRIP_S);
  });
}
