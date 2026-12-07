// TrainRadar UK buses Worker (docs/plan-buses.md, B1).
//
// BusLive, one Durable Object: an alarm polls BODS (live.js) every 20 s (60 s
// at night and while the feed doesn't change; backing off on errors) and
// keeps England's buses in memory by tile. Nothing about positions is
// written anywhere: a restarted object is empty until its next poll.
//
// The Worker, at bus.mytrainradar.com:
//   /v1/tile/11/<x>/<y>  the buses in that tile (tiles.js), cached at the
//                        edge for 15 s, so only a miss asks the object
//   /v1/lines/11/<x>/<y> the bus routes' lines in that tile, built weekly
//                        (tools/uk/bus-lines.py, the bus-lines workflow) into
//                        one file in the live bucket, read by byte range
//                        through its index; cached at the edge for a day
//   /v1/coverage         where the bus routes are, for the map zoomed out:
//                        every tile that has lines, with a weight 1-9 by
//                        how much it holds (cities dark, countryside
//                        light); from the lines' index, cached for a day
//   /v1/arrivals/<id>         a London stop's arrivals as TfL predicts them (arrivals.js)
//   /v1/stop/11/<x>/<y>/<id> a bus stop's next departures (?past=1: the
//                        last half hour's too), from the weekly
//                        timetable file (tools/uk/bus-times.py, times.js)
//   /v1/trip/<id>        a bus trip's stops and times, from the same file
//   /v1/search?q=…       bus stops by name, from the weekly lines file's
//                        index of names (search.js); &near=lon,lat puts
//                        the nearest first
//   /v1/places?q=…       Great Britain's places by name: postcodes, towns,
//                        streets, points of interest (places.js), for the
//                        journey planner's ends
//   /v1/notices          London's bus notices (diversions, closures) by
//                        route, from TfL's open data (notices.js), cached
//                        for five minutes
//   /v1/status           health (live.js status())
// and every 5 minutes the status goes to bus/rt/status.json in the live
// bucket for ops. A cron (every minute) re-arms the alarm. BUS_ENABLED is the
// kill switch; the key is the Worker secret UK_BODS_API_KEY.

import { arrivals } from "./arrivals.js";
import { emptyState, nextDelayMs, poll, status } from "./live.js";
import { inEngland, tileBody, Z } from "./tiles.js";
import { notices } from "./notices.js";
import { searchStops } from "./search.js";
import { searchPlaces } from "./places.js";
import { stopBoard, tripStops } from "./times.js";

const TILE_S = 15;
const STATUS_EVERY_MS = 5 * 60_000;
const ROUTES_EVERY_MS = 24 * 3600_000;
/** Until the route numbers have loaded once (the site may not have them yet). */
const ROUTES_RETRY_MS = 15 * 60_000;
const CORS = { "Access-Control-Allow-Origin": "*" };
/** The bus lines (weekly): their index in the live bucket, read again hourly. */
export const LINES_INDEX = "bus/lines/index.json";
const LINES_DIR = "bus/lines/";
const LINES_INDEX_MS = 3600_000;
const LINES_S = 86_400;

const enabled = (env) => env.BUS_ENABLED === "true" && !!String(env.UK_BODS_API_KEY || "").trim();

const json = (body, maxAge, code = 200) =>
  new Response(typeof body === "string" ? body : JSON.stringify(body), {
    status: code,
    headers: { "Content-Type": "application/json", "Cache-Control": maxAge ? `public, max-age=${maxAge}` : "no-store", ...CORS },
  });

export class BusLive {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
    this.tiles = new Map(); // "x/y" → rows; memory only
    this.routes = {};
    this.routesCount = 0;
    this.routesAt = 0;
    this.statusAt = 0;
  }

  async state() {
    return { ...emptyState(), ...((await this.ctx.storage.get("state")) || {}) };
  }

  /** Route numbers for BODS's route ids, from the site, once a day; every
   * 15 minutes until they've loaded (the first deploy builds them after the
   * Worker starts). Optional: without them, buses have no numbers. */
  async loadRoutes(now) {
    if (now - this.routesAt < (this.routesCount ? ROUTES_EVERY_MS : ROUTES_RETRY_MS)) return;
    this.routesAt = now;
    try {
      const r = await fetch(`${this.env.SITE_URL || "https://mytrainradar.com/"}data/uk/bus-routes.json`);
      if (!r.ok) return;
      const j = await r.json();
      this.routes = j.routes || {};
      this.routesCount = Object.keys(this.routes).length;
    } catch {
      // keep the previous ones (or none: buses without route numbers)
    }
  }

  async fetch(request) {
    const url = new URL(request.url);
    if (url.pathname === "/ensure") {
      if (enabled(this.env) && (await this.ctx.storage.getAlarm()) === null) {
        await this.ctx.storage.setAlarm(Date.now() + 1000);
        return new Response("armed");
      }
      return new Response(enabled(this.env) ? "running" : "disabled");
    }
    if (url.pathname === "/tile") {
      const x = Number(url.searchParams.get("x"));
      const y = Number(url.searchParams.get("y"));
      const st = await this.state();
      return json(tileBody(st.feedAt, x, y, this.tiles.get(`${x}/${y}`)), TILE_S);
    }
    if (url.pathname === "/status") return json(status(await this.state(), Date.now(), this.routesCount), 10);
    return new Response("not found", { status: 404 });
  }

  async alarm() {
    if (!enabled(this.env)) return;
    const now = Date.now();
    const state = await this.state();
    try {
      await this.loadRoutes(now);
      const tiles = await poll({ state, env: this.env, now, routes: this.routes });
      if (tiles) this.tiles = tiles;
      // Too old to show: a failing feed empties the map after SEEN_S rather
      // than freezing it.
      else if (state.okAt && now - state.okAt > 5 * 60_000) this.tiles = new Map();
      if (now - this.statusAt >= STATUS_EVERY_MS) {
        this.statusAt = now;
        await this.env.LIVE.put("bus/rt/status.json", JSON.stringify(status(state, now, this.routesCount)), {
          httpMetadata: { contentType: "application/json", cacheControl: "public, max-age=60" },
        });
      }
    } finally {
      await this.ctx.storage.put("state", state);
      await this.ctx.storage.setAlarm(now + nextDelayMs(state, now));
    }
  }
}

const stub = (env) => env.BUS_LIVE.get(env.BUS_LIVE.idFromName("england"));

let linesIndex = { at: 0, doc: null };
export const resetLines = () => (linesIndex = { at: 0, doc: null });
async function loadLinesIndex(env, now) {
  if (linesIndex.doc && now - linesIndex.at < LINES_INDEX_MS) return linesIndex.doc;
  const o = await env.LIVE.get(LINES_INDEX);
  // No index yet (the first weekly build hasn't run): try again in a minute.
  linesIndex = o ? { at: now, doc: JSON.parse(await o.text()) } : { at: now - LINES_INDEX_MS + 60_000, doc: linesIndex.doc };
  return linesIndex.doc;
}

// The weekly places file (tools/uk/places.py), as the lines': its index kept
// for a few minutes, its lists read by a byte range.
const PLACES_DIR = "bus/places/";
let placesIndex = { at: 0, doc: null };
export const resetPlaces = () => (placesIndex = { at: 0, doc: null });
async function loadPlacesIndex(env, now) {
  if (placesIndex.doc && now - placesIndex.at < LINES_INDEX_MS) return placesIndex.doc;
  const o = await env.LIVE.get(`${PLACES_DIR}index.json`);
  placesIndex = o ? { at: now, doc: JSON.parse(await o.text()) } : { at: now - LINES_INDEX_MS + 60_000, doc: placesIndex.doc };
  return placesIndex.doc;
}

/** One tile of bus lines: its bytes from the weekly file, or an empty tile. */
async function linesTile(env, ctx, x, y) {
  const idx = await loadLinesIndex(env, Date.now());
  if (!idx?.file) return json({ error: "no bus lines yet" }, 300, 404);
  const empty = () => json({ z: Z, x, y, r: [], l: [] }, LINES_S);
  const at = idx.tiles?.[`${x}/${y}`];
  if (!at) return empty();
  const key = new Request(`https://bus.mytrainradar.com/v1/lines/${Z}/${x}/${y}?f=${idx.file}`);
  const cache = caches.default;
  const hit = await cache.match(key);
  if (hit) return hit;
  const o = await env.LIVE.get(LINES_DIR + idx.file, { range: { offset: at[0], length: at[1] } });
  if (!o) return json({ error: "bus lines file missing" }, 60, 503);
  const res = json(await o.text(), LINES_S);
  ctx.waitUntil(cache.put(key, res.clone()));
  return res;
}

/** How much a tile of lines holds, 1-9: by its size in the weekly file, on
 * a log scale between a hamlet's one route and a city centre's hundreds. */
export function coverageWeight(bytes, max) {
  const lo = Math.log(1500);
  const hi = Math.log(Math.max(max, 3000));
  return Math.max(1, Math.min(9, Math.round(1 + (8 * (Math.log(Math.max(bytes, 1)) - lo)) / (hi - lo))));
}

/** Every tile with bus lines and its weight: {z, t: "x/y:w x/y:w …"}. */
async function coverage(env, ctx) {
  const idx = await loadLinesIndex(env, Date.now());
  if (!idx?.file) return json({ error: "no bus lines yet" }, 300, 404);
  const key = new Request(`https://bus.mytrainradar.com/v1/coverage?f=${idx.file}`);
  const cache = caches.default;
  const hit = await cache.match(key);
  if (hit) return hit;
  const tiles = Object.entries(idx.tiles || {});
  const max = tiles.reduce((m, [, at]) => Math.max(m, at[1]), 0);
  const res = json({ z: Z, t: tiles.map(([k, at]) => `${k}:${coverageWeight(at[1], max)}`).join(" ") }, LINES_S);
  ctx.waitUntil(cache.put(key, res.clone()));
  return res;
}

export default {
  async scheduled(event, env) {
    if (enabled(env)) await stub(env).fetch("https://bus/ensure");
  },

  async fetch(request, env, ctx) {
    const url = new URL(request.url);
    if (request.method === "OPTIONS") return new Response(null, { headers: { ...CORS, "Access-Control-Allow-Methods": "GET", "Access-Control-Max-Age": "86400" } });
    if (request.method !== "GET") return new Response("method not allowed", { status: 405, headers: CORS });
    if (url.pathname === "/v1/status") {
      if (!enabled(env)) return json({ ok: false, off: true }, 60);
      return stub(env).fetch("https://bus/status");
    }
    if (url.pathname === "/v1/search") {
      if (!enabled(env)) return json({ error: "off" }, 60, 503);
      const idx = await loadLinesIndex(env, Date.now());
      const read = async (file, offset, length) => {
        const o = await env.LIVE.get(LINES_DIR + file, { range: { offset, length } });
        return o ? o.text() : null;
      };
      return searchStops(idx, read, (url.searchParams.get("q") || "").slice(0, 80), url.searchParams.get("near") || "");
    }
    if (url.pathname === "/v1/places") {
      if (!enabled(env)) return json({ error: "off" }, 60, 503);
      const idx = await loadPlacesIndex(env, Date.now());
      const read = async (file, offset, length) => {
        const o = await env.LIVE.get(PLACES_DIR + file, { range: { offset, length } });
        return o ? o.text() : null;
      };
      return searchPlaces(idx, read, (url.searchParams.get("q") || "").slice(0, 80), url.searchParams.get("near") || "");
    }
    if (url.pathname === "/v1/notices") return enabled(env) ? notices(env, ctx) : json({ error: "off" }, 60, 503);
    if (url.pathname === "/v1/coverage") return enabled(env) ? coverage(env, ctx) : json({ error: "off" }, 60, 503);
    const arr = url.pathname.match(/^\/v1\/arrivals\/([A-Za-z0-9]{1,20})$/);
    if (arr) return enabled(env) ? arrivals(env, ctx, arr[1]) : json({ error: "off" }, 60, 503);
    const stop = url.pathname.match(/^\/v1\/stop\/(\d+)\/(\d+)\/(\d+)\/([^/]{1,64})$/);
    const trip = url.pathname.match(/^\/v1\/trip\/([^/]{1,128})$/);
    if (stop || trip) {
      if (!enabled(env)) return json({ error: "off" }, 60, 503);
      if (trip) return tripStops(env, ctx, decodeURIComponent(trip[1]));
      const [z, x, y] = stop.slice(1, 4).map(Number);
      if (z !== Z) return json({ error: `zoom ${Z} tiles only` }, 3600, 400);
      if (!inEngland(x, y)) return json({ error: "outside England" }, 3600, 404);
      return stopBoard(env, ctx, x, y, decodeURIComponent(stop[4]), Date.now(), url.searchParams.get("past") === "1");
    }
    const m = url.pathname.match(/^\/v1\/(tile|lines)\/(\d+)\/(\d+)\/(\d+)$/);
    if (!m) return new Response("TrainRadar buses: /v1/tile/11/<x>/<y>, /v1/lines/11/<x>/<y>, /v1/coverage, /v1/search?q=, /v1/places?q=, /v1/notices, /v1/stop/11/<x>/<y>/<id>, /v1/arrivals/<id>, /v1/trip/<id>, /v1/status\n", { status: 404, headers: CORS });
    const [z, x, y] = m.slice(2).map(Number);
    if (z !== Z) return json({ error: `zoom ${Z} tiles only` }, 3600, 400);
    if (!enabled(env)) return json({ error: "off" }, 60, 503);
    if (m[1] === "lines") return inEngland(x, y) ? linesTile(env, ctx, x, y) : json({ z: Z, x, y, r: [], l: [] }, LINES_S);
    // Outside England: always empty, without asking the object.
    if (!inEngland(x, y)) return json(tileBody(null, x, y, []), 3600);
    // One answer per tile per 15-second slot, shared by everyone at this data centre.
    const slot = Math.floor(Date.now() / (TILE_S * 1000));
    const key = new Request(`https://bus.mytrainradar.com/v1/tile/${Z}/${x}/${y}?s=${slot}`);
    const cache = caches.default;
    const hit = await cache.match(key);
    if (hit) return hit;
    const res = await stub(env).fetch(`https://bus/tile?x=${x}&y=${y}`);
    if (res.ok) ctx.waitUntil(cache.put(key, res.clone()));
    return res;
  },
};
