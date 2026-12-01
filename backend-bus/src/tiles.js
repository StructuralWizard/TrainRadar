// Buses by map tile (web-mercator zoom 11: about 20 × 20 km in England).
// A tile is a small JSON document, compressed by Cloudflare on the way out:
//   { "at": feed time (s), "z": 11, "x": …, "y": …,
//     "b": [[id, route number, lon, lat, bearing, seen (s), trip id, route id, operator], …] }
// The route number ("38") and operator come from the timetable's routes
// (data/uk/bus-routes.json, tools/uk/bus-routes.py); "" when unknown.

import { ENGLAND } from "./bods.js";

export const Z = 11;
/** Buses not seen for this long are dropped. */
export const SEEN_S = 300;

export function tileOf(lon, lat, z = Z) {
  const n = 2 ** z;
  const x = Math.floor(((lon + 180) / 360) * n);
  const r = (lat * Math.PI) / 180;
  const y = Math.floor(((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2) * n);
  return [Math.min(n - 1, Math.max(0, x)), Math.min(n - 1, Math.max(0, y))];
}

/** The tiles that can hold a bus: England's box. */
const [X0, Y1] = tileOf(ENGLAND[0], ENGLAND[1]);
const [X1, Y0] = tileOf(ENGLAND[2], ENGLAND[3]);
export const inEngland = (x, y) => x >= X0 && x <= X1 && y >= Y0 && y <= Y1;

const r5 = (n) => Math.round(n * 1e5) / 1e5;

/**
 * Index the buses seen in the last SEEN_S seconds by tile: Map "x/y" →
 * rows. `routes`: route id → [route number, operator] (or {}).
 */
export function index(buses, nowS, routes = {}) {
  const tiles = new Map();
  for (const b of buses) {
    if (!b.ts || nowS - b.ts > SEEN_S) continue;
    const [x, y] = tileOf(b.lon, b.lat);
    const k = `${x}/${y}`;
    let rows = tiles.get(k);
    if (!rows) tiles.set(k, (rows = []));
    const [number = "", operator = ""] = routes[b.route] || [];
    rows.push([
      b.id,
      number,
      r5(b.lon),
      r5(b.lat),
      b.bearing == null ? null : Math.round(b.bearing),
      b.ts,
      b.trip,
      b.route,
      operator,
    ]);
  }
  return tiles;
}

export const tileBody = (at, x, y, rows) => JSON.stringify({ at, z: Z, x, y, b: rows || [] });
