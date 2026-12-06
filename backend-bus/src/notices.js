// London's bus notices (diversions, closures, stops not served): TfL's
// status of every bus route (Unified API, Line/Mode/bus/Status; Powered by
// TfL Open Data), made small and cached at the edge for five minutes:
//   /v1/notices → { at, r: { "<route>": [[kind, text, until]…] }, e: […] }
// with, in `e`, the rest of England's from the Bus Open Data Service
// (disruptions.js). Either source failing leaves the other's.
// `kind`: "diversion", "closure" or "notice"; `until`: epoch seconds or 0.
// TfL's key (the Worker secret UK_TFL_APP_KEY, the same as the UK Worker's)
// goes only in the `app_key` request header, never in a URL; without it the
// request is anonymous.
// Only routes with something to say are listed.

import { fetchDisruptions } from "./disruptions.js";

const TFL_STATUS = "https://api.tfl.gov.uk/Line/Mode/bus/Status";
const UA = "Metranos-TrainRadar bus (+https://mytrainradar.com)";
export const NOTICES_S = 300;
const MAX_TEXT = 1200;
const GOOD_SERVICE = 10;

/** What a notice is about, from its words (TfL's categories don't say). */
export function noticeKind(text) {
  const s = text.toLowerCase();
  if (/\b(on diversion|diverted|divert(s|ing)?)\b/.test(s)) return "diversion";
  if (/\b(closed|closure|not served|not serving|suspended|no service)\b/.test(s)) return "closure";
  return "notice";
}

/** TfL's status document → { "<route>": [[kind, text, until]…] }. */
export function noticesOf(lines, nowS) {
  const out = {};
  for (const line of Array.isArray(lines) ? lines : []) {
    const route = String(line?.name || line?.id || "").toUpperCase();
    if (!route) continue;
    const seen = new Set();
    for (const st of line.lineStatuses || []) {
      if (st.statusSeverity === GOOD_SERVICE) continue;
      const text = String(st.reason || st.disruption?.description || "").replace(/\s+/g, " ").trim().slice(0, MAX_TEXT);
      if (!text || seen.has(text)) continue;
      const until = Math.max(0, ...(st.validityPeriods || []).map((p) => Math.floor(Date.parse(p.toDate) / 1000) || 0));
      if (until && until < nowS) continue; // over
      seen.add(text);
      (out[route] ??= []).push([noticeKind(text), text, until]);
    }
  }
  return out;
}

const json = (body, maxAge, code = 200) =>
  new Response(JSON.stringify(body), {
    status: code,
    headers: { "Content-Type": "application/json", "Cache-Control": `public, max-age=${maxAge}`, "Access-Control-Allow-Origin": "*" },
  });

/** /v1/notices: one answer per five minutes per data centre. TfL or BODS
 * failing leaves the other's notices (and says which failed, by status
 * only); both failing gives 503 for a minute (the app keeps what it had). */
export async function notices(env, ctx, now = Date.now(), fetcher = null) {
  const key = new Request(`https://bus.mytrainradar.com/v1/notices?s=${Math.floor(now / (NOTICES_S * 1000))}&v=2`);
  const cache = caches.default;
  const hit = await cache.match(key);
  if (hit) return hit;
  const nowS = Math.floor(now / 1000);
  const tfl = async () => {
    const headers = { "User-Agent": UA, Accept: "application/json" };
    const appKey = String(env?.UK_TFL_APP_KEY || "").trim();
    if (appKey) headers.app_key = appKey;
    // The global fetch called as itself: through another name a Worker
    // refuses it ("Illegal invocation").
    const r = await (fetcher ? fetcher(TFL_STATUS, { headers }) : fetch(TFL_STATUS, { headers }));
    if (!r.ok) throw new Error(`TfL ${r.status}`);
    return noticesOf(await r.json(), nowS);
  };
  const why = (e) => String(e?.message || e).slice(0, 40);
  const [london, england] = await Promise.allSettled([tfl(), fetchDisruptions(env, nowS, fetcher)]);
  if (london.status === "rejected" && england.status === "rejected") {
    // The sources' status codes only (never a key), to tell a refusal from a fault.
    return json({ error: "The bus notices aren't arriving", why: `${why(london.reason)}; ${why(england.reason)}` }, 60, 503);
  }
  const body = { at: nowS, r: london.status === "fulfilled" ? london.value : {}, e: england.status === "fulfilled" ? england.value : [] };
  const failed = london.status === "rejected" ? why(london.reason) : england.status === "rejected" ? why(england.reason) : "";
  if (failed) body.why = failed;
  // With one source down, a shorter life: it is asked again in a minute.
  const res = json(body, failed ? 60 : NOTICES_S);
  if (!failed) ctx.waitUntil(cache.put(key, res.clone()));
  return res;
}
