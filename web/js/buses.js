// UK buses, phase B1 of docs/plan-buses.md: the map's Buses mode. Pure
// helpers (the tiles to ask for, the markers, the card's facts); main.js
// fetches and draws. The buses Worker (backend-bus/) serves zoom-11 tiles:
//   { at, z, x, y, b: [[id, route number, lon, lat, bearing, seen (s), trip id, route id, operator]] }

/** Buses appear from this zoom (one dot each), their route numbers from LABEL_ZOOM. */
export const BUS_ZOOM = 12;
export const LABEL_ZOOM = 15;
/** The Worker's tile zoom, and how often the app asks again (its edge cache: 15 s). */
export const TILE_Z = 11;
export const BUS_EVERY_MS = 15_000;
/** At most this many tiles at once (a phone at zoom 12 needs 1–4). */
export const MAX_TILES = 9;
/** The countries with buses. */
export const BUS_COUNTRIES = ["uk"];
/** The stored choice (localStorage): "buses" or anything else (trains). */
export const MODE_KEY = "map-mode";
/** The one-time tip "New: buses" (localStorage): shown once. */
export const TIP_KEY = "bus-tip";

export const busesOffered = (country, busBase) => !!busBase && BUS_COUNTRIES.includes(country);
export const busMode = (stored, offered) => offered && stored === "buses";

function tileXY(lon, lat, z) {
  const n = 2 ** z;
  const x = Math.floor(((lon + 180) / 360) * n);
  const r = (Math.max(-85, Math.min(85, lat)) * Math.PI) / 180;
  const y = Math.floor(((1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2) * n);
  return [Math.min(n - 1, Math.max(0, x)), Math.min(n - 1, Math.max(0, y))];
}

/**
 * The zoom-11 tiles covering a view [[west, south], [east, north]], as
 * "x/y", nearest the centre first, at most MAX_TILES; none below BUS_ZOOM.
 */
export function tilesFor(bounds, zoom) {
  if (zoom < BUS_ZOOM) return [];
  const [[w, s], [e, n]] = bounds;
  const [x0, y0] = tileXY(w, n, TILE_Z);
  const [x1, y1] = tileXY(e, s, TILE_Z);
  const cx = (x0 + x1) / 2;
  const cy = (y0 + y1) / 2;
  const out = [];
  for (let x = x0; x <= x1; x++) for (let y = y0; y <= y1; y++) out.push([x, y]);
  out.sort((a, b) => Math.hypot(a[0] - cx, a[1] - cy) - Math.hypot(b[0] - cx, b[1] - cy));
  return out.slice(0, MAX_TILES).map(([x, y]) => `${x}/${y}`);
}

export const tileUrl = (base, key) => `${base}v1/tile/${TILE_Z}/${key}`;
/** The bus routes' lines in a tile (weekly; tools/uk/bus-lines.py):
 *   { z, x, y, r: [[route number, operator]], l: [[route index, lon0, lat0, dlon, dlat, …]] }
 * in 1e-5 degrees, each point after the first as a difference. */
export const linesUrl = (base, key) => `${base}v1/lines/${TILE_Z}/${key}`;

/**
 * The lines: a GeoJSON FeatureCollection of the routes in `tiles` (Map
 * "x/y" → lines tile), each with its route number (`r`) and `dim` as for
 * the markers.
 */
/** Chosen routes (up to MAX_ROUTES), each in its own colour on the map and
 * in its chip (none chosen: every line blue): pink, teal, violet, orange. */
export const ROUTE_COLORS = ["#db2777", "#0f766e", "#7c3aed", "#c2410c"];
export const MAX_ROUTES = ROUTE_COLORS.length;
const routeColor = (routes, r) => ROUTE_COLORS[routes.indexOf(r)];

/** The routes' lines; with routes chosen, only theirs, each in its colour (`c`). */
export function linesGeoJson(tiles, routes = []) {
  const features = [];
  for (const tile of tiles.values()) {
    for (const l of tile?.l || []) {
      if (l.length < 5) continue;
      const r = tile.r?.[l[0]]?.[0] || "";
      if (routes.length && !routes.includes(r)) continue;
      let lon = l[1];
      let lat = l[2];
      const coordinates = [[lon / 1e5, lat / 1e5]];
      for (let i = 3; i + 1 < l.length; i += 2) {
        lon += l[i];
        lat += l[i + 1];
        coordinates.push([lon / 1e5, lat / 1e5]);
      }
      const properties = { r };
      if (routes.length) properties.c = routeColor(routes, r);
      features.push({ type: "Feature", geometry: { type: "LineString", coordinates }, properties });
    }
  }
  return { type: "FeatureCollection", features };
}

/** One bus from a tile row. */
export const busFromRow = (r) => ({ id: r[0], route: r[1] || "", lon: r[2], lat: r[3], bearing: r[4], seen: r[5], trip: r[6] || "", routeId: r[7] || "", operator: r[8] || "" });

/**
 * The markers: a GeoJSON FeatureCollection of every bus in `tiles` (Map
 * "x/y" → tile document), each with its id, route number (`r`), bearing
 * (`b`, when known) and whether it's on the chosen route (`dim`: 1 when a
 * route is chosen and it's another).
 */
/** The buses' markers; with routes chosen, theirs in their colours (`c`) and
 * the others faint (`dim`), still there to tap and add their route. */
export function busesGeoJson(tiles, routes = []) {
  const features = [];
  const seen = new Set();
  for (const tile of tiles.values()) {
    for (const row of tile?.b || []) {
      const bus = busFromRow(row);
      if (seen.has(bus.id) || !Number.isFinite(bus.lon) || !Number.isFinite(bus.lat)) continue;
      seen.add(bus.id);
      const properties = { id: bus.id, r: bus.route };
      if (routes.includes(bus.route)) properties.c = routeColor(routes, bus.route);
      else if (routes.length) properties.dim = 1;
      if (bus.bearing != null) properties.b = bus.bearing;
      features.push({ type: "Feature", geometry: { type: "Point", coordinates: [bus.lon, bus.lat] }, properties });
    }
  }
  return { type: "FeatureCollection", features };
}

/** A bus by id across the tiles, or null. */
export function findBus(tiles, id) {
  for (const tile of tiles.values()) for (const row of tile?.b || []) if (row[0] === id) return busFromRow(row);
  return null;
}

/** The compass point for a bearing (0 = north), as an index 0–7 into N, NE, E… */
export const compass = (deg) => (deg == null ? null : Math.round((((deg % 360) + 360) % 360) / 45) % 8);

/**
 * The bus stops in the line tiles (weekly, tools/uk/bus-lines.py "s":
 * [id, name, lon, lat, route index…] in 1e-5 degrees), shown from
 * LABEL_ZOOM; with routes chosen, only the stops they call at.
 */
export function stopsGeoJson(tiles, routes = []) {
  const features = [];
  const seen = new Set();
  for (const tile of tiles.values()) {
    for (const s of tile?.s || []) {
      if (seen.has(s[0]) || s.length < 4) continue;
      if (routes.length && !s.slice(4).some((i) => routes.includes(tile.r?.[i]?.[0]))) continue;
      seen.add(s[0]);
      features.push({ type: "Feature", geometry: { type: "Point", coordinates: [s[2] / 1e5, s[3] / 1e5] }, properties: { id: s[0], n: s[1] } });
    }
  }
  return { type: "FeatureCollection", features };
}

/** A stop by id across the line tiles: { id, name, lon, lat, routes: [[number, operator]…] }, or null. */
export function findStop(tiles, id) {
  for (const [key, tile] of tiles) {
    const s = (tile?.s || []).find((x) => x[0] === id);
    if (s) return { id, key, name: s[1], lon: s[2] / 1e5, lat: s[3] / 1e5, routes: s.slice(4).map((i) => tile.r?.[i]).filter(Boolean) };
  }
  return null;
}

/** A stop's next departures (weekly timetable; tools/uk/bus-times.py), by
 * the tile it is in: {id, at, r: [[number, operator]], h: [headsign],
 * d: [[unix seconds, route index, headsign index, trip id]]}. */
export const stopUrl = (base, stop) => `${base}v1/stop/${TILE_Z}/${stop.key}/${encodeURIComponent(stop.id)}`;

/** A stop board → [{t, route, operator, head, trip}], from a minute ago on, at most `max`. */
export function departures(board, nowS, max = 12) {
  return (board?.d || [])
    .filter((d) => d[0] >= nowS - 60)
    .slice(0, max)
    .map(([t, ri, hi, trip]) => ({ t, route: board.r?.[ri]?.[0] || "", operator: board.r?.[ri]?.[1] || "", head: board.h?.[hi] || "", trip }));
}

const metresBetween = (lon0, lat0, lon1, lat1) => {
  const kx = 111_320 * Math.cos((((lat0 + lat1) / 2) * Math.PI) / 180);
  return Math.hypot((lon1 - lon0) * kx, (lat1 - lat0) * 110_540);
};
const bearingTo = (lon0, lat0, lon1, lat1) => {
  const kx = Math.cos((((lat0 + lat1) / 2) * Math.PI) / 180);
  return ((Math.atan2((lon1 - lon0) * kx, lat1 - lat0) * 180) / Math.PI + 360) % 360;
};

/**
 * The live buses of a stop's routes on their way to it: within `maxM`, and
 * heading towards it (within 75° of the stop's direction; any heading when
 * the bus has none or is almost there). Nearest first, at most `max`. Until
 * buses are matched to their trips (B3) a bus that has already passed the
 * stop on a winding road can show; its distance says so.
 */
export function busesComing(busTiles, stop, { maxM = 5000, max = 8 } = {}) {
  const numbers = new Set(stop.routes.map((r) => r[0]));
  const out = [];
  const seen = new Set();
  for (const tile of busTiles.values()) {
    for (const row of tile?.b || []) {
      const bus = busFromRow(row);
      if (seen.has(bus.id) || !numbers.has(bus.route) || !Number.isFinite(bus.lon)) continue;
      seen.add(bus.id);
      const m = metresBetween(bus.lon, bus.lat, stop.lon, stop.lat);
      if (m > maxM) continue;
      if (bus.bearing != null && m > 80) {
        const d = Math.abs(((bearingTo(bus.lon, bus.lat, stop.lon, stop.lat) - bus.bearing + 540) % 360) - 180);
        if (d > 75) continue;
      }
      out.push({ bus, m });
    }
  }
  return out.sort((a, b) => a.m - b.m).slice(0, max);
}
