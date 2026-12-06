// Lifts out of service at London's stations (docs/uk-multimodal/PLAN.md,
// M2): TfL's Unified API /Disruptions/Lifts/v2 (Powered by TfL Open Data),
// asked every five minutes and written to the live bucket:
//   uk/rt/lifts.json → { at, s: { "<station id>": "TfL's message" } }
// by TfL's station id (the same NaPTAN ids as the Underground's and the
// DLR's stations in the app's data; hubs by their hub id).

import { tflGet } from "./tfl.js";

export const LIFTS_EVERY_MS = 5 * 60_000;
export const LIFTS_KEY = "uk/rt/lifts.json";

/** TfL's answer → { station id: message }, one message per station. */
export function liftNotices(list) {
  const out = {};
  for (const x of Array.isArray(list) ? list : []) {
    const id = String(x?.stationUniqueId || "");
    const text = String(x?.message || "").replace(/\s+/g, " ").trim().slice(0, 400);
    if (!/^[A-Za-z0-9]{3,20}$/.test(id) || !text) continue;
    out[id] = out[id] && !out[id].includes(text) ? `${out[id]} ${text}`.slice(0, 600) : text;
  }
  return out;
}

/** When due, ask TfL and write the file; `state.lifts` keeps { at, ok,
 * error, stations }. Never throws. */
export async function refreshLifts({ state, env, fetchFn = fetch, now = Date.now() }) {
  const l = (state.lifts ||= { triedAt: 0 });
  if (env.UK_TFL_ENABLED === "false" || now - (l.triedAt || 0) < LIFTS_EVERY_MS) return l;
  l.triedAt = now;
  try {
    const s = liftNotices(await tflGet("/Disruptions/Lifts/v2/", env, fetchFn));
    await env.LIVE.put(LIFTS_KEY, JSON.stringify({ at: Math.floor(now / 1000), s }), {
      httpMetadata: { contentType: "application/json", cacheControl: "public, max-age=120" },
    });
    Object.assign(l, { at: new Date(now).toISOString(), ok: true, error: null, stations: Object.keys(s).length });
  } catch (e) {
    Object.assign(l, { ok: false, error: String(e?.message || e).slice(0, 200) });
  }
  return l;
}
