// London's cycle hire docks (Santander Cycles), for a layer on the map
// (docs/uk-multimodal/PLAN.md, M2): TfL's Unified API /BikePoint (Powered by
// TfL Open Data; the key in the app_key header as the rest), asked every
// three minutes and written small to the live bucket:
//   uk/rt/bikes.json → { at, d: [[id, name, lon, lat, bikes, ebikes, spaces]…] }
// (lon/lat in 1e-5 degrees; `bikes` includes the e-bikes). Docks not
// installed, locked or without a place are left out.

import { tflGet } from "./tfl.js";

export const BIKES_EVERY_MS = 3 * 60_000;
export const BIKES_KEY = "uk/rt/bikes.json";

/** TfL's bike points → the rows above, by name. */
export function bikeRows(points) {
  const out = [];
  for (const p of Array.isArray(points) ? points : []) {
    const props = Object.fromEntries((p?.additionalProperties || []).map((x) => [x.key, x.value]));
    const n = (k) => Math.max(0, Number.parseInt(props[k], 10) || 0);
    if (!p?.id || !Number.isFinite(p.lat) || !Number.isFinite(p.lon) || (!p.lat && !p.lon)) continue;
    if (props.Installed === "false" || props.Locked === "true") continue;
    out.push([String(p.id).replace(/^BikePoints_/, ""), String(p.commonName || "").replace(/\s+,/g, ",").replace(/\s+/g, " ").trim().slice(0, 80), Math.round(p.lon * 1e5), Math.round(p.lat * 1e5), n("NbBikes"), n("NbEBikes"), n("NbEmptyDocks")]);
  }
  return out.sort((a, b) => a[1].localeCompare(b[1]) || a[0].localeCompare(b[0]));
}

/** When due, ask TfL and write the file; `state.bikes` keeps { at, ok,
 * error, docks }. Never throws. */
export async function refreshBikes({ state, env, fetchFn = fetch, now = Date.now() }) {
  const b = (state.bikes ||= { triedAt: 0 });
  if (env.UK_TFL_ENABLED === "false" || now - (b.triedAt || 0) < BIKES_EVERY_MS) return b;
  b.triedAt = now;
  try {
    const rows = bikeRows(await tflGet("/BikePoint", env, fetchFn));
    if (!rows.length) throw new Error("no docks in TfL's answer");
    await env.LIVE.put(BIKES_KEY, JSON.stringify({ at: Math.floor(now / 1000), d: rows }), {
      httpMetadata: { contentType: "application/json", cacheControl: "public, max-age=60" },
    });
    Object.assign(b, { at: new Date(now).toISOString(), ok: true, error: null, docks: rows.length });
  } catch (e) {
    Object.assign(b, { ok: false, error: String(e?.message || e).slice(0, 200) });
  }
  return b;
}
