// London's bus notices (diversions, closures, stops not served): TfL's
// status of every bus route (Unified API, Line/Mode/bus/Status; Powered by
// TfL Open Data), made small and cached at the edge for five minutes:
//   /v1/notices → { at, r: { "<route>": [[kind, text, until]…] } }
// `kind`: "diversion", "closure" or "notice"; `until`: epoch seconds or 0.
// TfL's key (the Worker secret UK_TFL_APP_KEY, the same as the UK Worker's)
// goes only in the `app_key` request header, never in a URL; without it the
// request is anonymous.
// Only routes with something to say are listed.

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

/** /v1/notices: one answer per five minutes per data centre; TfL failing
 * gives 503 for a minute (the app keeps what it had). */
export async function notices(env, ctx, now = Date.now(), fetcher = null) {
  const key = new Request(`https://bus.mytrainradar.com/v1/notices?s=${Math.floor(now / (NOTICES_S * 1000))}`);
  const cache = caches.default;
  const hit = await cache.match(key);
  if (hit) return hit;
  let res;
  try {
    const headers = { "User-Agent": UA, Accept: "application/json" };
    const key = String(env?.UK_TFL_APP_KEY || "").trim();
    if (key) headers.app_key = key;
    // The global fetch called as itself: through another name a Worker
    // refuses it ("Illegal invocation").
    const r = await (fetcher ? fetcher(TFL_STATUS, { headers }) : fetch(TFL_STATUS, { headers }));
    if (!r.ok) throw new Error(`TfL ${r.status}`);
    res = json({ at: Math.floor(now / 1000), r: noticesOf(await r.json(), Math.floor(now / 1000)) }, NOTICES_S);
    ctx.waitUntil(cache.put(key, res.clone()));
  } catch (e) {
    // TfL's status code only (never the key), to tell a refusal from a fault.
    res = json({ error: "TfL's bus notices aren't arriving", why: String(e?.message || e).slice(0, 40) }, 60, 503);
  }
  return res;
}
