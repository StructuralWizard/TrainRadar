// Bus journeys from one stop to another, planned on the device
// (docs/plan-buses.md): no journey planner on a server. What the device has:
// - the weekly line tiles (buses.js): every stop with the routes that call
//   there, so which routes meet which (no order, no direction);
// - from the Worker, a stop's next departures (/v1/stop) and a trip's stops
//   and times (/v1/trip), each a small cached answer.
// The plan: from the tiles, how many more buses each route is from the
// destination (0: it calls there); then, ride by ride from the origin, only
// the routes that can still get there in the rides left are asked for, and
// their real trips say where and when they go. Changes are at a shared stop
// or a short walk between two stops.

const WALK_MPS = 1.25;
/** Stops this near count as the same place: the other side of the road. */
export const SAME_PLACE_M = 150;
/** A change on foot between two stops, at most. */
export const CHANGE_WALK_M = 250;
/** Time to change buses, besides the walk. */
const CHANGE_S = 60;
const CELL = 0.004; // degrees: the grid the stops are looked up by
/** Answers asked of the Worker per ride: stop boards, then trips. */
const MAX_BOARDS = 8;
const MAX_TRIPS = 16;

const rad = Math.PI / 180;
export function metres(aLon, aLat, bLon, bLat) {
  const x = (bLon - aLon) * Math.cos(((aLat + bLat) / 2) * rad);
  const y = bLat - aLat;
  return Math.sqrt(x * x + y * y) * 111_320;
}
const walkS = (m) => Math.round(m / WALK_MPS);
const routeKey = (r) => `${r[0]}|${r[1] || ""}`;

/** The stops and routes of the line tiles (Map "x/y" → tile document):
 * `stops` id → {id, name, lon, lat, key, routes: Set of "number|operator"},
 * `routes` "number|operator" → Set of stop ids, and `near(lon, lat, m)` →
 * [{stop, m}], nearest first. */
export function busGraph(tiles) {
  const stops = new Map();
  const routes = new Map();
  const grid = new Map();
  for (const [key, tile] of tiles) {
    for (const s of tile?.s || []) {
      if (s.length < 4) continue;
      let stop = stops.get(s[0]);
      if (!stop) {
        stop = { id: s[0], name: s[1], lon: s[2] / 1e5, lat: s[3] / 1e5, key, routes: new Set() };
        stops.set(stop.id, stop);
        const cell = `${Math.floor(stop.lon / CELL)}/${Math.floor(stop.lat / CELL)}`;
        if (!grid.has(cell)) grid.set(cell, []);
        grid.get(cell).push(stop);
      }
      for (const i of s.slice(4)) {
        const r = tile.r?.[i];
        if (!r) continue;
        const k = routeKey(r);
        stop.routes.add(k);
        if (!routes.has(k)) routes.set(k, new Set());
        routes.get(k).add(stop.id);
      }
    }
  }
  const near = (lon, lat, m) => {
    const out = [];
    const [cx, cy] = [Math.floor(lon / CELL), Math.floor(lat / CELL)];
    const span = Math.ceil(m / (CELL * 111_320 * Math.cos(lat * rad))) + 1;
    for (let x = cx - span; x <= cx + span; x++) {
      for (let y = cy - span; y <= cy + span; y++) {
        for (const stop of grid.get(`${x}/${y}`) || []) {
          const d = metres(lon, lat, stop.lon, stop.lat);
          if (d <= m) out.push({ stop, m: d });
        }
      }
    }
    return out.sort((a, b) => a.m - b.m);
  };
  return { stops, routes, near };
}

/** How many more buses each route is from the stops `destIds`: 0 when it
 * calls at one, 1 when it meets (a shared stop or a short walk) a route
 * that does… up to `max`. Routes further away aren't in the Map. */
export function routeHops(graph, destIds, max = 3) {
  const hops = new Map();
  let frontier = [];
  for (const id of destIds) {
    for (const k of graph.stops.get(id)?.routes || []) {
      if (!hops.has(k)) {
        hops.set(k, 0);
        frontier.push(k);
      }
    }
  }
  for (let h = 1; h <= max && frontier.length; h++) {
    const next = [];
    const seen = new Set();
    for (const k of frontier) {
      for (const id of graph.routes.get(k) || []) {
        if (seen.has(id)) continue;
        seen.add(id);
        const stop = graph.stops.get(id);
        for (const { stop: other } of graph.near(stop.lon, stop.lat, CHANGE_WALK_M)) {
          for (const r of other.routes) {
            if (!hops.has(r)) {
              hops.set(r, h);
              next.push(r);
            }
          }
        }
      }
    }
    frontier = next;
  }
  return hops;
}

/**
 * Journeys from the stop `from` to the stop `to` (ids in the graph), leaving
 * from `nowS` (epoch seconds), with at most `maxChanges` changes.
 * `io.board(stop)` → the Worker's stop board ({r, h, d: [[epoch, route
 * index, headsign index, trip id]…]}) or null; `io.trip(id)` → its trip
 * ({s: [[stop id, seconds, lon, lat]…]}) or null. Returns, soonest arrival
 * first, up to `limit` of:
 *   { dep, arr, changes, legs: [ride | walk] }
 *   ride: { route, operator, head, trip, from, to, dep, arr } (from/to:
 *         {id, name, lon, lat}), walk: { walk: true, from, to, secs, m }
 * `onRound(n)` is told each round of asking (for a progress line).
 */
export async function planBusJourneys({ graph, from, to, nowS, io, maxChanges = 3, limit = 5, horizonS = 3 * 3600, onRound = null }) {
  const origin = graph.stops.get(from);
  const dest = graph.stops.get(to);
  if (!origin || !dest || from === to) return [];
  const place = (s) => ({ id: s.id, name: s.name, lon: s.lon, lat: s.lat });
  // The destination: the stop itself or one across the road, then on foot.
  const destWalk = new Map(graph.near(dest.lon, dest.lat, SAME_PLACE_M).map(({ stop, m }) => [stop.id, m]));
  destWalk.set(dest.id, 0);
  // Across the road from each other: on foot, no bus.
  if (destWalk.has(origin.id)) {
    const m = destWalk.get(origin.id);
    return [{ dep: nowS, arr: nowS + walkS(m), changes: 0, legs: [{ walk: true, from: place(origin), to: place(dest), secs: walkS(m), m: Math.round(m) }] }];
  }
  const maxRides = maxChanges + 1;
  const hops = routeHops(graph, [...destWalk.keys()], maxChanges);
  const found = [];
  const key = (j) => j.legs.filter((l) => !l.walk).map((l) => l.trip).join(">");
  const finish = (legs, stop, arr) => {
    const m = destWalk.get(stop.id);
    const all = m > 0 ? [...legs, { walk: true, from: place(stop), to: place(dest), secs: walkS(m), m: Math.round(m) }] : legs;
    const rides = all.filter((l) => !l.walk);
    found.push({ dep: rides[0].dep, arr: arr + (m > 0 ? walkS(m) : 0), changes: rides.length - 1, legs: all });
  };

  // Where one can be, and when, before the next ride: the origin (or across
  // the road from it), then the stops reached by the rides so far.
  let sources = graph.near(origin.lon, origin.lat, SAME_PLACE_M).map(({ stop, m }) => ({
    stop,
    t: nowS + (stop.id === origin.id ? 0 : walkS(m)),
    legs: stop.id === origin.id || m === 0 ? [] : [{ walk: true, from: place(origin), to: place(stop), secs: walkS(m), m: Math.round(m) }],
  }));
  if (!sources.some((s) => s.stop.id === origin.id)) sources.unshift({ stop: origin, t: nowS, legs: [] });

  for (let ride = 1; ride <= maxRides && sources.length; ride++) {
    onRound?.(ride);
    const left = maxRides - ride; // rides allowed after this one
    const usable = (stop) => [...stop.routes].filter((k) => hops.has(k) && hops.get(k) <= left);
    // The stops worth asking: those with a route that can still get there,
    // the routes nearest the destination first.
    const ask = sources
      .map((s) => ({ ...s, best: Math.min(...usable(s.stop).map((k) => hops.get(k)), 99) }))
      .filter((s) => s.best < 99)
      .sort((a, b) => a.best - b.best || a.t - b.t)
      .slice(0, MAX_BOARDS);
    const reached = new Map(); // stop id → {stop, t, legs}
    const rides = [];
    await Promise.all(
      ask.map(async (src) => {
        const board = await io.board(src.stop);
        if (!board?.d) return;
        const ok = new Set(usable(src.stop));
        const taken = new Map(); // "route|head" → how many
        for (const [t, ri, hi, trip] of board.d) {
          if (t < src.t + (src.legs.some((l) => !l.walk) ? CHANGE_S : 0) || t > nowS + horizonS) continue;
          const r = board.r?.[ri];
          if (!r || !ok.has(routeKey(r))) continue;
          const k = `${routeKey(r)}|${hi}`;
          // The next two of each route and direction from the origin (a
          // choice of times), then the next one: each is an answer to ask.
          if ((taken.get(k) || 0) >= (ride === 1 ? 2 : 1)) continue;
          taken.set(k, (taken.get(k) || 0) + 1);
          rides.push({ src, t, r, head: board.h?.[hi] || "", trip });
        }
      }),
    );
    // The routes nearest the destination first, then the soonest; so many.
    const hop = (rd) => hops.get(routeKey(rd.r)) ?? 9;
    rides.sort((a, b) => hop(a) - hop(b) || a.t - b.t);
    await Promise.all(
      rides.slice(0, MAX_TRIPS).map(async (rd) => {
        const doc = await io.trip(rd.trip);
        const s = doc?.s;
        if (!s) return;
        const i = s.findIndex((x) => x[0] === rd.src.stop.id);
        if (i < 0) return;
        for (let j = i + 1; j < s.length; j++) {
          const stop = graph.stops.get(s[j][0]) || { id: s[j][0], name: "", lon: s[j][2] / 1e5, lat: s[j][3] / 1e5, routes: new Set() };
          const arr = rd.t + (s[j][1] - s[i][1]);
          const legs = [...rd.src.legs, { route: rd.r[0], operator: rd.r[1] || "", head: rd.head, trip: rd.trip, from: place(rd.src.stop), to: place(stop), dep: rd.t, arr }];
          if (destWalk.has(stop.id)) finish(legs, stop, arr);
          const had = reached.get(stop.id);
          if (!had || arr < had.t) reached.set(stop.id, { stop, t: arr, legs });
        }
      }),
    );
    // Found some: more changes are only worth asking for when nothing has
    // been found yet (they'd rarely be better, and each round costs).
    if (found.length || !left) break;
    // The next ride's stops: for each route that can still get there, where
    // it can be boarded soonest and where nearest the destination, at a
    // stop reached or a short walk from one.
    const perRoute = new Map(); // route → [{stop, t, legs, toDest}]
    for (const at of reached.values()) {
      for (const { stop, m } of graph.near(at.stop.lon, at.stop.lat, CHANGE_WALK_M)) {
        if (stop.id !== at.stop.id && m === 0) continue;
        const walk = stop.id === at.stop.id ? [] : [{ walk: true, from: place(at.stop), to: place(stop), secs: walkS(m), m: Math.round(m) }];
        const cand = { stop, t: at.t + (walk.length ? walkS(m) : 0), legs: [...at.legs, ...walk], toDest: metres(stop.lon, stop.lat, dest.lon, dest.lat) };
        const last = at.legs.findLast((l) => !l.walk);
        for (const k of stop.routes) {
          if (!hops.has(k) || hops.get(k) > left - 1) continue;
          // Not back on a route already ridden, nor one no nearer than the last.
          if (at.legs.some((l) => !l.walk && routeKey([l.route, l.operator]) === k)) continue;
          if (last && hops.get(k) >= (hops.get(routeKey([last.route, last.operator])) ?? 9)) continue;
          if (!perRoute.has(k)) perRoute.set(k, []);
          perRoute.get(k).push(cand);
        }
      }
    }
    const next = new Map();
    const keep = (c) => {
      const had = next.get(c.stop.id);
      if (!had || c.t < had.t) next.set(c.stop.id, c);
    };
    for (const cands of perRoute.values()) {
      keep(cands.reduce((a, b) => (b.t < a.t ? b : a)));
      keep(cands.reduce((a, b) => (b.toDest < a.toDest ? b : a)));
    }
    sources = [...next.values()];
  }

  // Each set of trips once; then none that leaves no later and arrives no
  // sooner than another with no more changes.
  const byKey = new Map();
  for (const j of found) {
    const had = byKey.get(key(j));
    if (!had || j.arr < had.arr) byKey.set(key(j), j);
  }
  const all = [...byKey.values()].sort((a, b) => a.arr - b.arr || a.changes - b.changes);
  const kept = all.filter((j) => !all.some((o) => o !== j && o.arr <= j.arr && o.dep >= j.dep && o.changes <= j.changes && (o.arr < j.arr || o.dep > j.dep || o.changes < j.changes)));
  return kept.slice(0, limit);
}

/** The tiles ("x/y", zoom 11) a journey between two places may need: the
 * box around both, a tile more each way, at most `max` (else null: too far). */
export function journeyTiles(aKey, bKey, max = 20) {
  const [ax, ay] = aKey.split("/").map(Number);
  const [bx, by] = bKey.split("/").map(Number);
  const [x0, x1, y0, y1] = [Math.min(ax, bx) - 1, Math.max(ax, bx) + 1, Math.min(ay, by) - 1, Math.max(ay, by) + 1];
  if ((x1 - x0 + 1) * (y1 - y0 + 1) > max) return null;
  const out = [];
  for (let x = x0; x <= x1; x++) for (let y = y0; y <= y1; y++) out.push(`${x}/${y}`);
  return out;
}
