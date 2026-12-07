// Which of London's stations are step-free (docs/uk-multimodal/PLAN.md, M2;
// the maintainer's decision of 7 December 2026: TfL's flag as it is, and
// travellers' reports to come on top). From TfL's Unified API
// /Line/<line>/StopPoints (Powered by TfL Open Data), once a day:
//   uk/rt/stepfree.json → { at, s: { "<station id>": 1 | 0 } }
// 1: TfL lists access by lift ("AccessViaLift" = Yes), or the station is on
// the DLR or the Trams, whose every stop is step-free from street to
// platform (by lift or ramp); 0: TfL lists none. The flag knows lifts
// only: a station step-free by ramp or level access elsewhere reads 0.

import { tflGet } from "./tfl.js";

export const STEPFREE_EVERY_MS = 24 * 3600_000;
export const STEPFREE_KEY = "uk/rt/stepfree.json";
const TUBE = ["bakerloo", "central", "circle", "district", "hammersmith-city", "jubilee", "metropolitan", "northern", "piccadilly", "victoria", "waterloo-city"];
/** Every stop of these is step-free from street to platform. */
const ALL_STEPFREE = ["dlr", "tram"];

/** A line's stop points → { station id: 1 | 0 } (the station of each: its
 * own id, or the one it belongs to). */
export function stepFreeOf(points, all = false) {
  const out = {};
  for (const p of Array.isArray(points) ? points : []) {
    const id = String(p?.stationNaptan || p?.id || "");
    if (!/^[A-Za-z0-9]{3,20}$/.test(id)) continue;
    const lift = (p.additionalProperties || []).find((x) => x.key === "AccessViaLift")?.value;
    // No flag at all for this station: not known, left out.
    if (!all && lift == null) continue;
    const yes = all || String(lift).toLowerCase() === "yes";
    // A station on two lines: step-free if either lists it so.
    out[id] = out[id] || yes ? 1 : 0;
  }
  return out;
}

/** Once a day, ask TfL line by line and write the file; `state.stepfree`
 * keeps { at, ok, error, stations, yes }. Never throws; a line that fails
 * fails the day's file (yesterday's stays), tried again in an hour. */
export async function refreshStepFree({ state, env, fetchFn = fetch, now = Date.now() }) {
  const sf = (state.stepfree ||= { triedAt: 0 });
  const wait = sf.ok === false ? 3600_000 : STEPFREE_EVERY_MS;
  if (env.UK_TFL_ENABLED === "false" || now - (sf.triedAt || 0) < wait) return sf;
  sf.triedAt = now;
  try {
    const s = {};
    for (const line of [...TUBE, ...ALL_STEPFREE]) {
      const got = stepFreeOf(await tflGet(`/Line/${line}/StopPoints`, env, fetchFn), ALL_STEPFREE.includes(line));
      for (const [id, v] of Object.entries(got)) s[id] = s[id] || v ? 1 : 0;
    }
    if (Object.keys(s).length < 50) throw new Error("too few stations in TfL's answers");
    await env.LIVE.put(STEPFREE_KEY, JSON.stringify({ at: Math.floor(now / 1000), s }), {
      httpMetadata: { contentType: "application/json", cacheControl: "public, max-age=3600" },
    });
    Object.assign(sf, { at: new Date(now).toISOString(), ok: true, error: null, stations: Object.keys(s).length, yes: Object.values(s).filter(Boolean).length });
  } catch (e) {
    Object.assign(sf, { ok: false, error: String(e?.message || e).slice(0, 200) });
  }
  return sf;
}
