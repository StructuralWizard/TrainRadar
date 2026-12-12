// UK buses, phase B1 of docs/plan-buses.md: the map's Buses mode. Pure
// helpers (the tiles to ask for, the markers, the card's facts); main.js
// fetches and draws. The buses Worker (backend-bus/) serves zoom-11 tiles:
//   { at, z, x, y, b: [[id, route number, lon, lat, bearing, seen (s), trip id, route id, operator]] }

/** Buses appear from this zoom (one dot each), their route numbers from LABEL_ZOOM. */
export const BUS_ZOOM = 12;
export const LABEL_ZOOM = 15;
/** With routes chosen, their lines and buses show from here already: far
 * enough out to follow a route across a city. */
export const ROUTES_ZOOM = 10;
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
export function tilesFor(bounds, zoom, minZoom = BUS_ZOOM) {
  if (zoom < minZoom) return [];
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

/** A tile ("x/y") and its eight neighbours. */
export function tilesAround(key) {
  const [x, y] = key.split("/").map(Number);
  const out = [];
  for (let dy = -1; dy <= 1; dy++) for (let dx = -1; dx <= 1; dx++) out.push(`${x + dx}/${y + dy}`);
  return out;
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
// Away from the buses' own red: blue, teal, violet, brown.
export const ROUTE_COLORS = ["#1d4ed8", "#0f766e", "#7c3aed", "#92400e"]; // not the buses' red, nor the delays' amber
export const MAX_ROUTES = ROUTE_COLORS.length;
const routeColor = (routes, r) => ROUTE_COLORS[routes.indexOf(r)];

/** The routes' lines; with routes chosen, only theirs, each in its colour (`c`). */
/** Whether a route ([number, operator, hours]; tools/uk/bus-lines.py: bit h
 * of `hours` set when it runs between h:00 and h:59 on some day) runs at
 * `hour`. Without its hours, or without an hour to ask about: yes. */
export function runsAt(route, hour) {
  const hours = route?.[2];
  if (hour === null || hour === undefined || !hours) return true;
  // The night: any of 01:00 to 04:59.
  return hour === NIGHT ? (hours & 0b11110) !== 0 : ((hours >> hour) & 1) === 1;
}
/** In place of an hour: the routes that run in the small hours. */
export const NIGHT = "night";

/** The hour of the day in London (0-23) at an instant. */
export const londonHour = (ms) => Number(new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/London", hour: "2-digit", hourCycle: "h23" }).format(new Date(ms)));

export function linesGeoJson(tiles, routes = [], hour = null) {
  const features = [];
  for (const tile of tiles.values()) {
    for (const l of tile?.l || []) {
      if (l.length < 5) continue;
      const r = tile.r?.[l[0]]?.[0] || "";
      if (routes.length && !routes.includes(r)) continue;
      // No route chosen: only the routes that run at this hour (`hour`,
      // 0-23 in London), so the night shows the night buses and not the
      // whole day's web. A chosen route is always drawn.
      if (!routes.length && !runsAt(tile.r?.[l[0]], hour)) continue;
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

/** The buses inside a view ([west, south, east, north]; null: every bus),
 * each once: the tiles loaded reach well past the screen. */
export function busesInView(tiles, bounds) {
  const out = [];
  const seen = new Set();
  for (const tile of tiles.values()) {
    for (const row of tile?.b || []) {
      const bus = busFromRow(row);
      if (seen.has(bus.id) || !Number.isFinite(bus.lon) || !Number.isFinite(bus.lat)) continue;
      if (bounds && (bus.lat < bounds[1] || bus.lat > bounds[3] || bus.lon < bounds[0] || bus.lon > bounds[2])) continue;
      seen.add(bus.id);
      out.push(bus);
    }
  }
  return out;
}

/** The stops nearest a place in the line tiles loaded: up to `n` within
 * `maxM` metres, nearest first, as {id, key, name, lon, lat, m}. */
export function nearestStops(tiles, lon, lat, n = 3, maxM = 1000) {
  const out = [];
  const seen = new Set();
  for (const [key, tile] of tiles) {
    for (const s of tile?.s || []) {
      if (s.length < 4 || seen.has(s[0])) continue;
      seen.add(s[0]);
      const m = metres(lon, lat, s[2] / 1e5, s[3] / 1e5);
      if (m <= maxM) out.push({ id: s[0], key, name: s[1], lon: s[2] / 1e5, lat: s[3] / 1e5, m });
    }
  }
  return out.sort((a, b) => a.m - b.m).slice(0, n);
}

/** The route numbers of some buses, in order ("9" before "10", "N9" after
 * the numbers), each once. */
export function routesOf(busList) {
  const key = (r) => [/^\d/.test(r) ? 0 : 1, Number.parseInt(r, 10) || 0, r];
  return [...new Set(busList.map((b) => b.route).filter(Boolean))].sort((a, b) => {
    const [ka, kb] = [key(a), key(b)];
    return ka[0] - kb[0] || ka[1] - kb[1] || (ka[2] < kb[2] ? -1 : ka[2] > kb[2] ? 1 : 0);
  });
}

/** A bus by id across the tiles, or null. */
export function findBus(tiles, id) {
  for (const tile of tiles.values()) for (const row of tile?.b || []) if (row[0] === id) return busFromRow(row);
  return null;
}

/** The compass point for a bearing (0 = north), as an index 0–7 into N, NE, E… */
export const compass = (deg) => (deg == null ? null : Math.round((((deg % 360) + 360) % 360) / 45) % 8);

/** A stop's letter from its name ("Trafalgar Square (Stop S)" → "S"; also
 * "Stand B", "Stop 12"), or "": for its plate on the map. */
export function stopLetter(name) {
  const m = /\((?:Stop|Stand|Bay)\s+([A-Za-z0-9]{1,3})\)\s*$/.exec(name || "") || /\b(?:Stop|Stand|Bay)\s+([A-Za-z0-9]{1,3})\s*$/.exec(name || "");
  return m ? m[1].toUpperCase() : "";
}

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
      const properties = { id: s[0], n: s[1] };
      const letter = stopLetter(s[1]);
      if (letter) properties.l = letter;
      features.push({ type: "Feature", geometry: { type: "Point", coordinates: [s[2] / 1e5, s[3] / 1e5] }, properties });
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

// ── Live estimates (docs/plan-buses.md, "Times", part 2) ────────────────
// A live bus that names its trip is set against that trip's timetable
// (the buses Worker's /v1/trip/<id>): how late it is where it is now, and
// when it should reach its next stops. All of it worked out here, from the
// bus's position: an estimate, said as such.

/** A trip's stops and times: {id, r: [number, operator], h, m: days, base,
 * s: [[stop id, seconds after its service day's midnight, lon, lat]…]}
 * (positions in 1e-5 degrees; `m` bit i: runs on day `base` + i). */
export const tripUrl = (base, tripId) => `${base}v1/trip/${encodeURIComponent(tripId)}`;

/** London's offset from UTC in seconds at an instant (ms). */
function londonOffsetS(ms) {
  const p = Object.fromEntries(
    new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/London", hourCycle: "h23", year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", second: "2-digit" })
      .formatToParts(new Date(ms))
      .map((x) => [x.type, Number(x.value)]),
  );
  return (Date.UTC(p.year, p.month - 1, p.day, p.hour, p.minute, p.second) - Math.floor(ms / 1000) * 1000) / 1000;
}
const DAY_MS = 86_400_000;
const isoDay = (ms) => new Date(ms).toISOString().slice(0, 10);
/** The unix seconds of a service day's "midnight" in London: noon less 12 h
 * (right on the days the clocks change), as the Worker's times.js. */
export function serviceMidnightS(date) {
  const noon = Date.parse(`${date}T12:00:00Z`);
  return noon / 1000 - londonOffsetS(noon) - 12 * 3600;
}

/** Metres between two points (equirectangular: fine over a bus route). */
function metres(lon1, lat1, lon2, lat2) {
  const k = Math.cos(((lat1 + lat2) / 2) * (Math.PI / 180));
  return Math.hypot((lon2 - lon1) * k, lat2 - lat1) * 111_320;
}

/** Further than this from every stretch between two stops: not on this trip. */
export const OFF_ROUTE_M = 400;
/** A bus this much "early" or "late" isn't on this run of the trip. */
const MAX_EARLY_S = 20 * 60;
const MAX_LATE_S = 3 * 3600;

/**
 * Where a live bus is on its trip, at its fix (`bus.seen`, else `nowS`):
 * { delayS, at: index of the stop it last passed, midnightS,
 *   next: [{ id, lon, lat, sched, eta }…] } (unix seconds; every stop still
 * ahead), or null when the trip doesn't run now or the bus isn't on it.
 *
 * The bus is put on the nearest stretch between two consecutive stops;
 * where a route passes a place twice, the stretch whose timetable is
 * nearest to the bus's time wins. Its delay is its time less the
 * timetable's at that point; the next stops are the timetable's times
 * plus that delay (never before the fix).
 */
export function tripProgress(trip, bus, nowS) {
  const s = trip?.s;
  if (!s || s.length < 2 || !trip.base || !Number.isFinite(bus?.lon) || !Number.isFinite(bus?.lat)) return null;
  const fix = bus.seen || nowS;
  const base = Date.parse(`${trip.base}T00:00:00Z`);
  const today = isoDay(fix * 1000 + londonOffsetS(fix * 1000) * 1000);
  let best = null;
  // Yesterday's service day too: trips past midnight.
  for (const date of [isoDay(Date.parse(`${today}T00:00:00Z`) - DAY_MS), today]) {
    const i = Math.round((Date.parse(`${date}T00:00:00Z`) - base) / DAY_MS);
    if (i < 0 || i > 30 || !((trip.m >> i) & 1)) continue;
    const mid = serviceMidnightS(date);
    for (let k = 0; k + 1 < s.length; k++) {
      const [ax, ay, bx, by] = [s[k][2] / 1e5, s[k][3] / 1e5, s[k + 1][2] / 1e5, s[k + 1][3] / 1e5];
      // The nearest point of the stretch, as a fraction of it.
      const kx = Math.cos(ay * (Math.PI / 180));
      const [dx, dy] = [(bx - ax) * kx, by - ay];
      const len2 = dx * dx + dy * dy;
      const f = len2 ? Math.max(0, Math.min(1, (((bus.lon - ax) * kx) * dx + (bus.lat - ay) * dy) / len2)) : 0;
      const off = metres(bus.lon, bus.lat, ax + (bx - ax) * f, ay + (by - ay) * f);
      if (off > OFF_ROUTE_M) continue;
      const sched = mid + s[k][1] + f * (s[k + 1][1] - s[k][1]);
      const delay = fix - sched;
      if (delay < -MAX_EARLY_S || delay > MAX_LATE_S) continue;
      // Nearest stretch; between two as near (within 30 m), the one on time.
      const score = off + Math.abs(delay) / 60;
      if (!best || score < best.score) best = { score, k, f, mid, delay };
    }
  }
  if (!best) return null;
  const delayS = Math.round(best.delay);
  const next = [];
  for (let k = best.k + 1; k < s.length; k++) {
    const sched = best.mid + s[k][1];
    next.push({ id: s[k][0], lon: s[k][2] / 1e5, lat: s[k][3] / 1e5, sched, eta: Math.max(fix, sched + delayS) });
  }
  return { delayS, at: best.k, midnightS: best.mid, next };
}

// A bus whose trip the timetable doesn't know (the feed gives none, or one
// that isn't in this week's file: most of London's): the trip of its route
// that fits where it is now is taken instead, and shown as a guess.
const GUESS_EARLY_S = 5 * 60;
const GUESS_LATE_S = 25 * 60;

/** Stops of a bus's route to ask for their departures (the line tiles
 * loaded): the two nearest and the two after them from 400 m on (the
 * nearest two can be on the same side of the road), within `maxM`. Their
 * boards with the last half hour (`pastStopUrl`) hold the trip the bus is
 * on, either way along the road.
 * → [{id, key, name, lon, lat, m}], nearest first. */
export function routeStopsNear(tiles, bus, maxM = 1500) {
  const all = [];
  const seen = new Set();
  for (const [key, tile] of tiles) {
    for (const st of tile?.s || []) {
      if (st.length < 5 || seen.has(st[0])) continue;
      if (!st.slice(4).some((i) => tile.r?.[i]?.[0] === bus.route)) continue;
      seen.add(st[0]);
      const m = metres(bus.lon, bus.lat, st[2] / 1e5, st[3] / 1e5);
      if (m <= maxM) all.push({ id: st[0], key, name: st[1], lon: st[2] / 1e5, lat: st[3] / 1e5, m });
    }
  }
  all.sort((a, b) => a.m - b.m);
  const band = (from) => all.filter((x) => x.m >= from).slice(0, 2);
  return [...new Set([...band(0), ...band(400)])];
}

/** A stop's board with the departures of the last half hour too. */
export const pastStopUrl = (base, stop) => `${stopUrl(base, stop)}?past=1`;

/** The trips of a route leaving a stop about now (its board): those from
 * half an hour ago (a late bus) to 10 minutes ahead, the nearest to now
 * first, at most `max` ids. */
export function tripsAboutNow(board, route, nowS, max = 8) {
  return (board?.d || [])
    .filter((d) => board.r?.[d[1]]?.[0] === route && d[3] && d[0] >= nowS - GUESS_LATE_S - 300 && d[0] <= nowS + GUESS_EARLY_S + 300)
    .sort((a, b) => Math.abs(a[0] - nowS) - Math.abs(b[0] - nowS))
    .slice(0, max)
    .map((d) => d[3]);
}

/** Among trips' timetables ([{id, doc}]), the one a bus is most likely
 * running: on its line, heading its way (within 135° when the bus says where
 * it's heading; 0 counts as not said), and nearest its timetable (5 minutes early to 25 late).
 * → {id, doc} or null. */
export function guessTrip(bus, trips, nowS) {
  let best = null;
  for (const t of trips) {
    const p = tripProgress(t.doc, bus, nowS);
    if (!p || p.delayS < -GUESS_EARLY_S || p.delayS > GUESS_LATE_S || !p.next.length) continue;
    const [a, b] = [t.doc.s[p.at], t.doc.s[p.at + 1]];
    // (London's buses give their heading to 45°, and 0 for none too.)
    if (bus.bearing != null && bus.bearing > 0 && b) {
      const kx = Math.cos((a[3] / 1e5) * (Math.PI / 180));
      const way = ((Math.atan2((b[2] - a[2]) * kx, b[3] - a[3]) * 180) / Math.PI + 360) % 360;
      const off = Math.abs(((way - bus.bearing + 540) % 360) - 180);
      if (off > 135) continue;
    }
    const score = Math.abs(p.delayS);
    if (!best || score < best.score) best = { score, id: t.id, doc: t.doc };
  }
  return best && { id: best.id, doc: best.doc };
}

/** A live bus running a trip, across the tiles, or null. */
export function findBusByTrip(tiles, tripId) {
  if (!tripId) return null;
  for (const tile of tiles.values()) for (const row of tile?.b || []) if (row[6] === tripId) return busFromRow(row);
  return null;
}

/** A stop's name by its id in the line tiles loaded, or null. */
export function stopName(tiles, id) {
  for (const tile of tiles.values()) {
    const s = (tile?.s || []).find((x) => x[0] === id);
    if (s) return s[1];
  }
  return null;
}

/** The zoom-11 tile ("x/y") a place is in: where its stop's name is. */
export const tileKeyOf = (lon, lat) => tileXY(lon, lat, TILE_Z).join("/");

// ── Where the buses are, zoomed out ─────────────────────────────────────
// ── Bus notices: London's (TfL) and the rest of England's (BODS) ─────────
/** Diversions, closures and other notices (the Worker's /v1/notices:
 * { at, r: { route: [[kind, text, until]…] }, e: […] }). */
export const noticesUrl = (base) => `${base}v1/notices`;
export const NOTICES_EVERY_MS = 5 * 60_000;
export const NOTICES_KEY = "bus-notices";
/** Greater London, roughly: TfL's route numbers mean TfL's routes only
 * here (a route 1 runs in many towns). */
const LONDON = [-0.53, 51.26, 0.34, 51.71];
export const inLondon = (lon, lat) => lon >= LONDON[0] && lon <= LONDON[2] && lat >= LONDON[1] && lat <= LONDON[3];

const kmBetween = (lon0, lat0, lon1, lat1) => {
  const x = (lon1 - lon0) * Math.cos(((lat0 + lat1) / 2) * (Math.PI / 180));
  return Math.hypot(x, lat1 - lat0) * 111.32;
};

/** The notices of routes at a place: [{route, kind, text, until, src}],
 * the diversions first, in the routes' order. London's (`doc.r`, TfL, by
 * route) hold inside London only; the rest of England's (`doc.e`, the Bus
 * Open Data Service: [kind, text, until, lon, lat, km, lines, stops]) hold
 * within their own distance of where they are, for the routes they name
 * and, with `stopId`, for the stop they name (`route` "" then). */
export function routeNotices(doc, routes, lon, lat, stopId = null) {
  const rank = { diversion: 0, closure: 1, notice: 2 };
  const out = [];
  const wanted = [...new Set(routes.map((r) => String(r)))];
  if (doc?.r && inLondon(lon, lat)) {
    for (const route of wanted) {
      for (const [kind, text, until] of doc.r[route.toUpperCase()] || []) out.push({ route, kind, text, until, src: "tfl" });
    }
  }
  for (const e of Array.isArray(doc?.e) ? doc.e : []) {
    if (!Array.isArray(e) || typeof e[1] !== "string" || !Number.isFinite(e[3]) || !Number.isFinite(e[4])) continue;
    if (kmBetween(lon, lat, e[3], e[4]) > (Number(e[5]) || 0)) continue;
    const lines = Array.isArray(e[6]) ? e[6] : [];
    const route = wanted.find((r) => lines.includes(r.toUpperCase()));
    const atStop = !!stopId && Array.isArray(e[7]) && e[7].includes(stopId);
    if (route === undefined && !atStop) continue;
    out.push({ route: route ?? "", kind: rank[e[0]] === undefined ? "notice" : e[0], text: e[1], until: Number(e[2]) || 0, src: "bods" });
  }
  return out.sort((a, b) => (rank[a.kind] ?? 2) - (rank[b.kind] ?? 2));
}

/** Every tile with bus routes and how much it holds (the Worker's
 * /v1/coverage: {z, t: "x/y:w …"}, w 1-9). */
export const coverageUrl = (base) => `${base}v1/coverage`;

/** A tile's corners: [west, south, east, north]. */
export function tileBounds(x, y, z = TILE_Z) {
  const n = 2 ** z;
  const lat = (ty) => (Math.atan(Math.sinh(Math.PI * (1 - (2 * ty) / n))) * 180) / Math.PI;
  return [(x / n) * 360 - 180, lat(y + 1), ((x + 1) / n) * 360 - 180, lat(y)];
}

/** The same tiles as points at their centres (`w` 1-9), for a soft shade:
 * tiles as squares had hard edges and read as a warning. */
export function coveragePoints(doc) {
  const features = coverageGeoJson(doc).features.map((f) => {
    const [[w, s], , [e, n]] = f.geometry.coordinates[0];
    return { type: "Feature", geometry: { type: "Point", coordinates: [(w + e) / 2, (s + n) / 2] }, properties: f.properties };
  });
  return { type: "FeatureCollection", features };
}

/** The coverage as squares to shade, each with its weight `w`. */
export function coverageGeoJson(doc) {
  const features = [];
  for (const part of String(doc?.t || "").split(" ")) {
    const m = part.match(/^(\d+)\/(\d+):(\d)$/);
    if (!m) continue;
    const [w, s, e, n] = tileBounds(Number(m[1]), Number(m[2]), doc.z || TILE_Z);
    features.push({ type: "Feature", geometry: { type: "Polygon", coordinates: [[[w, s], [e, s], [e, n], [w, n], [w, s]]] }, properties: { w: Number(m[3]) } });
  }
  return { type: "FeatureCollection", features };
}

/** The search (the Worker's /v1/search, backend-bus/src/search.js): stops by
 * name and routes by number. `near` is the map's centre to a tenth of a
 * degree (some 10 km): enough to put this town's "High Street" first. */
export const SEARCH_MIN = 2;
export const searchUrl = (base, q, near = null) =>
  `${base}v1/search?q=${encodeURIComponent(q.trim().slice(0, 60))}${near ? `&near=${near[0].toFixed(1)},${near[1].toFixed(1)}` : ""}`;

/** Whether a query is worth asking: a route's number ("38", "N29") or
 * three letters of a stop's name. */
export function searchable(q) {
  const words = q.toLowerCase().match(/[a-z0-9]+/g) || [];
  return words.some((w) => w.length >= 3) || (words.length === 1 && /\d/.test(words[0])) || (words.length === 1 && words[0].length === 2);
}

/** The search's answer → {stops: [{id, key, name, lon, lat}], routes:
 * [{route, operator, lon, lat}]}, dropping anything malformed. */
export function parseBusSearch(doc) {
  const num = (v) => typeof v === "number" && Number.isFinite(v);
  const text = (v) => typeof v === "string" && v.length > 0 && v.length <= 120;
  const stops = (Array.isArray(doc?.s) ? doc.s : [])
    .filter((r) => Array.isArray(r) && text(r[0]) && typeof r[1] === "string" && num(r[2]) && num(r[3]))
    .map((r) => ({ id: r[0], key: tileKeyOf(r[2], r[3]), name: r[1].slice(0, 120), lon: r[2], lat: r[3] }));
  const routes = (Array.isArray(doc?.r) ? doc.r : [])
    .filter((r) => Array.isArray(r) && text(r[0]) && typeof r[1] === "string" && num(r[2]) && num(r[3]))
    .map((r) => ({ route: r[0], operator: r[1].slice(0, 80), lon: r[2], lat: r[3] }));
  return { stops, routes };
}

// Saved bus stops and routes (the stop card's and the route's star), newest
// first, kept on the device.
export const BUS_FAVS_MAX = 30;
export function parseBusStopFavs(json) {
  try {
    const list = JSON.parse(json || "[]");
    return Array.isArray(list)
      ? list
          .filter((f) => f && typeof f.id === "string" && /^[A-Za-z0-9_-]{1,40}$/.test(f.id) && Number.isFinite(f.lon) && Number.isFinite(f.lat))
          .map((f) => ({ id: f.id, key: tileKeyOf(f.lon, f.lat), name: String(f.name || "").slice(0, 120), lon: f.lon, lat: f.lat }))
          .slice(0, BUS_FAVS_MAX)
      : [];
  } catch {
    return [];
  }
}
export function parseBusRouteFavs(json) {
  try {
    const list = JSON.parse(json || "[]");
    return Array.isArray(list)
      ? list
          .filter((f) => f && typeof f.route === "string" && /^[A-Za-z0-9 ._-]{1,12}$/.test(f.route) && Number.isFinite(f.lon) && Number.isFinite(f.lat))
          .map((f) => ({ route: f.route, operator: String(f.operator || "").slice(0, 80), lon: f.lon, lat: f.lat }))
          .slice(0, BUS_FAVS_MAX)
      : [];
  } catch {
    return [];
  }
}
/** Who wrote the shared copy of the saved stops last (Capacitor Preferences): "native" or "web". */
export const BUS_STOP_FAVS_BY = "bus-stop-favs-by";
/**
 * Android: what the WebView app does with the shared copy of the saved
 * stops (the bus stop widget reads it; the native app saves stops there
 * and marks it "native"). `by`: the marker; `shared`: the copy's text or
 * null; `local`: this app's list; `first`: the call at start. Returns
 * { adopt, write, mark }:
 *  - the copy is the native app's ("native") and reads as a list: `adopt`
 *    is that list, to make this app's own, and `mark` is "web";
 *  - otherwise nothing is read back, and at start a list this app has is
 *    written to the copy (`write`: its JSON), as it always was.
 * A copy this app wrote is never adopted, so a stale one undoes nothing.
 */
export function reconcileBusStopFavs(state) {
  return reconcileBusFavs(state, parseBusStopFavs);
}
/** Who wrote the shared copy of the saved bus routes last: "native" or "web". */
export const BUS_ROUTE_FAVS_BY = "bus-route-favs-by";
/**
 * The same for the saved bus routes (the native app saves them from a
 * bus's card). Their copy is new with the native app, so at start this app
 * always publishes its list, even an empty one, and marks it "web": the
 * native app saves a route only once that mark is there, so its first save
 * can't stand in for a list it never saw.
 */
export function reconcileBusRouteFavs(state) {
  return reconcileBusFavs(state, parseBusRouteFavs, true);
}
function reconcileBusFavs({ by, shared, local, first = false }, parse, publish = false) {
  const none = { adopt: null, write: null, mark: null };
  if (by !== "native") {
    if (first && publish) return { adopt: null, write: JSON.stringify(local), mark: "web" };
    return first && local.length ? { ...none, write: JSON.stringify(local) } : none;
  }
  if (typeof shared !== "string") return none;
  // A copy that doesn't read as a list is left alone: never taken as "no stops".
  try {
    if (!Array.isArray(JSON.parse(shared))) return none;
  } catch {
    return none;
  }
  return { adopt: parse(shared), write: null, mark: "web" };
}
export const sameBusRoute = (a, b) => a.route === b.route && (a.operator || "") === (b.operator || "");

/** Places by name for a journey's ends (the Worker's /v1/places,
 * backend-bus/src/places.js): postcodes, towns, streets, points of
 * interest. What is sent is the words typed and the middle of the map to
 * a tenth of a degree; never where the phone is. */
export const placesUrl = (base, q, near = null) =>
  `${base}v1/places?q=${encodeURIComponent(q.trim().slice(0, 60))}${near ? `&near=${near[0].toFixed(1)},${near[1].toFixed(1)}` : ""}`;

/** Its answer → [{name, kind, town, lon, lat}] (kind 0 town, 1 smaller
 * place, 2 point of interest, 3 street, 4 postcode), malformed rows dropped. */
export function parsePlaces(doc) {
  const num = (v) => typeof v === "number" && Number.isFinite(v);
  return (Array.isArray(doc?.p) ? doc.p : [])
    .filter((r) => Array.isArray(r) && typeof r[0] === "string" && r[0] && num(r[3]) && num(r[4]) && Math.abs(r[3]) <= 180 && Math.abs(r[4]) <= 90)
    .map((r) => ({ name: r[0].slice(0, 100), kind: Number(r[1]) || 0, town: typeof r[2] === "string" ? r[2].slice(0, 80) : "", lon: r[3], lat: r[4] }));
}

// ── London's cycle hire docks (TfL, Santander Cycles) ───────────────────
export const BIKES_KEY = "bike-docks";
export const BIKES_EVERY_MS = 2 * 60_000;
/** The docks show from the zoom the buses do. */
export const BIKES_ZOOM = BUS_ZOOM;
/** The UK Worker's uk/rt/bikes.json → GeoJSON points {id, name, bikes,
 * ebikes, spaces, n: the number drawn (bikes to take)}. */
export function bikesGeoJson(doc) {
  const features = [];
  for (const r of Array.isArray(doc?.d) ? doc.d : []) {
    if (!Array.isArray(r) || r.length < 7 || !Number.isFinite(r[2]) || !Number.isFinite(r[3])) continue;
    const [bikes, ebikes, spaces] = [r[4], r[5], r[6]].map((v) => Math.max(0, Number(v) || 0));
    features.push({ type: "Feature", geometry: { type: "Point", coordinates: [r[2] / 1e5, r[3] / 1e5] }, properties: { id: String(r[0]), name: String(r[1] || "").slice(0, 80), bikes, ebikes, spaces, n: String(bikes) } });
  }
  return { type: "FeatureCollection", features };
}

/** The area the docks (bikesGeoJson) cover, as one polygon to shade while
 * they are too far out to draw: round the docks' centre, every 10 degrees,
 * as far as the farthest dock near that direction and 500 m more. The
 * Android app draws the same shape. No features with fewer than 3 docks. */
export function bikesAreaGeoJson(docks, directions = 36, marginM = 500) {
  const points = (docks?.features || []).map((f) => f.geometry.coordinates);
  if (points.length < 3) return { type: "FeatureCollection", features: [] };
  const mean = (i) => points.reduce((sum, p) => sum + p[i], 0) / points.length;
  const [lon0, lat0] = [mean(0), mean(1)];
  const mLat = 111_320; // metres in a degree of latitude
  const mLon = mLat * Math.cos((lat0 * Math.PI) / 180);
  const step = (2 * Math.PI) / directions;
  const far = new Array(directions).fill(0);
  for (const [lon, lat] of points) {
    const [x, y] = [(lon - lon0) * mLon, (lat - lat0) * mLat];
    const before = Math.floor(((Math.atan2(y, x) + 2 * Math.PI) % (2 * Math.PI)) / step) % directions;
    for (const i of [before, (before + 1) % directions]) far[i] = Math.max(far[i], Math.hypot(x, y));
  }
  const ring = far.map((m, i) => [lon0 + ((m + marginM) * Math.cos(i * step)) / mLon, lat0 + ((m + marginM) * Math.sin(i * step)) / mLat]);
  ring.push(ring[0]);
  return { type: "FeatureCollection", features: [{ type: "Feature", geometry: { type: "Polygon", coordinates: [ring] }, properties: {} }] };
}

/** The places saved for journeys (kept on the device) → [{kind, id, key,
 * name, lon, lat}], malformed ones dropped, twelve at most. */
export function parseJourneyPlaces(json) {
  try {
    const list = JSON.parse(json || "[]");
    return Array.isArray(list)
      ? list
          .filter((p) => p && typeof p.name === "string" && p.name && Number.isFinite(p.lon) && Number.isFinite(p.lat) && Math.abs(p.lon) <= 180 && Math.abs(p.lat) <= 90)
          .map((p) => ({ kind: ["station", "stop", "place"].includes(p.kind) ? p.kind : "place", id: typeof p.id === "string" ? p.id.slice(0, 60) : null, key: typeof p.key === "string" && /^\d+\/\d+$/.test(p.key) ? p.key : null, name: p.name.slice(0, 100), lon: p.lon, lat: p.lat }))
          .slice(0, 12)
      : [];
  } catch {
    return [];
  }
}

/** London's stops (NaPTAN 490…): TfL predicts their arrivals (the buses
 * Worker's /v1/arrivals/<id>, backend-bus/src/arrivals.js). */
export const isLondonStop = (id) => /^490[0-9A-Z]{4,12}$/.test(String(id));
export const arrivalsUrl = (base, id) => `${base}v1/arrivals/${encodeURIComponent(id)}`;
/** The Worker's answer, checked: [{ route, head, t (unix seconds), vehicle }]. */
export function parseArrivals(doc) {
  const out = [];
  for (const row of Array.isArray(doc?.a) ? doc.a : []) {
    if (!Array.isArray(row) || typeof row[0] !== "string" || !Number.isFinite(row[2])) continue;
    out.push({ route: row[0].slice(0, 12), head: String(row[1] ?? "").slice(0, 80), t: row[2], vehicle: String(row[3] ?? "").slice(0, 16) });
  }
  return out;
}
/** Timetable rows this near a predicted arrival are that same bus. */
const SAME_BUS_S = 4 * 60;
/**
 * A London stop's board: TfL's predicted arrivals first-hand, and the
 * timetable only where TfL says nothing. For each route TfL predicts, the
 * timetable's rows up to its last prediction (and a little after) give way:
 * the predictions are the buses really coming, and the national timetable
 * misses some of London's trips. Routes TfL doesn't mention, and times
 * beyond its predictions, stay by timetable. Soonest first.
 */
export function withArrivals(list, arrivals, nowS) {
  const live = arrivals.filter((a) => a.t >= nowS - 30);
  if (!live.length) return list;
  const until = new Map();
  for (const a of live) until.set(a.route, Math.max(until.get(a.route) || 0, a.t + SAME_BUS_S));
  const kept = list.filter((d) => !(until.has(d.route) && d.t <= until.get(d.route)));
  const rows = live.map((a) => ({ t: a.t, route: a.route, operator: "", head: a.head, trip: "", live: { busId: null, eta: a.t, delayS: 0, tfl: true, vehicle: a.vehicle } }));
  return [...rows, ...kept].sort((a, b) => (a.live?.eta ?? a.t) - (b.live?.eta ?? b.t));
}
