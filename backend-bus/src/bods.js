// The Bus Open Data Service's live positions (GTFS-Realtime VehiclePositions)
// for all of England, in one request. BODS refuses the feed without a box
// from some networks (GitHub's runners on 2026-12-01: 403, and 200 with
// one), so it is always asked for England's box. The key goes in the URL
// (`api_key=`), the only way BODS takes it: an exception in AGENTS.md. It
// is never logged, and errors name the path and status only.

import { fields, float, text } from "./protobuf.js";

export const HOST = "https://data.bus-data.dft.gov.uk";
export const PATH = "/api/v1/gtfsrtdatafeed/";
/** England and a margin: minLon, minLat, maxLon, maxLat. */
export const ENGLAND = [-6.5, 49.8, 2.0, 55.9];
const UA = "Metranos-TrainRadar bus (+https://mytrainradar.com)";

/** The feed's bytes, or a thrown Error naming only the path and the status. */
export async function fetchFeed(env, fetchFn = fetch) {
  const key = String(env.UK_BODS_API_KEY || "").trim();
  if (!key) throw new Error("no UK_BODS_API_KEY");
  const url = `${HOST}${PATH}?boundingBox=${ENGLAND.join(",")}&api_key=${encodeURIComponent(key)}`;
  let r;
  try {
    r = await fetchFn(url, { headers: { "User-Agent": UA }, signal: AbortSignal.timeout(30_000) });
  } catch (e) {
    throw new Error(`${PATH}: ${e?.name === "TimeoutError" ? "timed out" : "network error"}`);
  }
  if (!r.ok) throw new Error(`${PATH}: HTTP ${r.status}`);
  return new Uint8Array(await r.arrayBuffer());
}

/**
 * The buses in a feed: { at: the feed's time (s) or null, buses: [{ id,
 * trip, route, dir, lat, lon, bearing, ts }] }. Only vehicles with a
 * position; `id` is the vehicle's id (else the entity's).
 */
export function parseFeed(buf) {
  let at = null;
  const buses = [];
  for (const f of fields(buf)) {
    if (f.wire !== 2) continue;
    if (f.field === 1) {
      for (const h of fields(f.value)) if (h.field === 3 && h.wire === 0) at = h.value;
      continue;
    }
    if (f.field !== 2) continue;
    let entityId = "";
    let vp = null;
    for (const e of fields(f.value)) {
      if (e.field === 1 && e.wire === 2) entityId = text(e.value);
      else if (e.field === 4 && e.wire === 2) vp = e.value;
    }
    if (!vp) continue;
    const bus = { id: entityId, trip: "", route: "", dir: null, lat: null, lon: null, bearing: null, ts: null };
    for (const v of fields(vp)) {
      if (v.field === 1 && v.wire === 2) {
        for (const t of fields(v.value)) {
          if (t.field === 1 && t.wire === 2) bus.trip = text(t.value);
          else if (t.field === 5 && t.wire === 2) bus.route = text(t.value);
          else if (t.field === 6 && t.wire === 0) bus.dir = t.value;
        }
      } else if (v.field === 2 && v.wire === 2) {
        for (const p of fields(v.value)) {
          if (p.wire !== 5) continue;
          if (p.field === 1) bus.lat = float(p.value);
          else if (p.field === 2) bus.lon = float(p.value);
          else if (p.field === 3) bus.bearing = float(p.value);
        }
      } else if (v.field === 5 && v.wire === 0) bus.ts = v.value;
      else if (v.field === 8 && v.wire === 2) {
        for (const d of fields(v.value)) if (d.field === 1 && d.wire === 2 && d.value.length) bus.id = text(d.value);
      }
    }
    if (bus.lat == null || bus.lon == null || !Number.isFinite(bus.lat) || !Number.isFinite(bus.lon)) continue;
    if (bus.lat === 0 && bus.lon === 0) continue;
    buses.push(bus);
  }
  return { at, buses };
}
