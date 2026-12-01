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
//   /v1/status           health (live.js status())
// and every 5 minutes the status goes to bus/rt/status.json in the live
// bucket for ops. A cron (every minute) re-arms the alarm. BUS_ENABLED is the
// kill switch; the key is the Worker secret UK_BODS_API_KEY.

import { emptyState, nextDelayMs, poll, status } from "./live.js";
import { inEngland, tileBody, Z } from "./tiles.js";

const TILE_S = 15;
const STATUS_EVERY_MS = 5 * 60_000;
const ROUTES_EVERY_MS = 24 * 3600_000;
/** Until the route numbers have loaded once (the site may not have them yet). */
const ROUTES_RETRY_MS = 15 * 60_000;
const CORS = { "Access-Control-Allow-Origin": "*" };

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
    const m = url.pathname.match(/^\/v1\/tile\/(\d+)\/(\d+)\/(\d+)$/);
    if (!m) return new Response("TrainRadar buses: /v1/tile/11/<x>/<y>, /v1/status\n", { status: 404, headers: CORS });
    const [z, x, y] = m.slice(1).map(Number);
    if (z !== Z) return json({ error: `zoom ${Z} tiles only` }, 3600, 400);
    if (!enabled(env)) return json({ error: "off" }, 60, 503);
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
