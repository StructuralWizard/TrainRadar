// London's bus stops: TfL's own predicted arrivals (Unified API
// /StopPoint/<id>/Arrivals, Powered by TfL Open Data), asked for when a
// stop's card is open. The national timetable (BODS) is missing some of
// London's trips (North Greenwich, 7 December 2026: the 132 of 19:54 and
// 20:06), and TfL's predictions are what the stops' own signs show.
//   /v1/arrivals/<stop id> → { at, a: [[line, destination, expected (unix
//   seconds), vehicle]] } soonest first.
// One answer per stop per 20 s per data centre. The key (UK_TFL_APP_KEY)
// goes only in the `app_key` request header, never in a URL; without it
// TfL's anonymous allowance is used. Nothing about who asks is sent on.

const CORS = { "Access-Control-Allow-Origin": "*" };
const UA = "Metranos-TrainRadar bus (+https://mytrainradar.com)";
export const ARRIVALS_S = 20;
/** London's stops in NaPTAN: 490 and the stop's own code. */
export const isLondonStop = (id) => /^490[0-9A-Z]{4,12}$/.test(String(id));
const json = (o, maxAge, status = 200) =>
  new Response(JSON.stringify(o), { status, headers: { "Content-Type": "application/json", "Cache-Control": `public, max-age=${maxAge}`, ...CORS } });
// Plain text of a sensible length (TfL's names; the app puts them in textContent).
const text = (v, max) => String(v ?? "").replace(/[\u0000-\u001f<>]/g, "").slice(0, max);

/** TfL's predictions → rows, soonest first; nothing already gone, nothing
 * more than two hours off, at most 40. */
export function arrivalsOf(list, nowS) {
  const out = [];
  for (const p of Array.isArray(list) ? list : []) {
    const at = Math.floor(Date.parse(p?.expectedArrival) / 1000);
    if (!Number.isFinite(at) || at < nowS - 60 || at > nowS + 7200) continue;
    const line = text(p.lineName, 12);
    if (!line) continue;
    out.push([line, text(p.destinationName || p.towards, 80), at, text(p.vehicleId, 16)]);
  }
  return out.sort((a, b) => a[2] - b[2]).slice(0, 40);
}

export async function arrivals(env, ctx, id, now = Date.now(), fetcher = null) {
  if (!isLondonStop(id)) return json({ error: "London's stops only" }, 3600, 404);
  const key = new Request(`https://bus.mytrainradar.com/v1/arrivals/${id}?s=${Math.floor(now / (ARRIVALS_S * 1000))}`);
  const cache = caches.default;
  const hit = await cache.match(key);
  if (hit) return hit;
  const headers = { "User-Agent": UA, Accept: "application/json" };
  const appKey = String(env?.UK_TFL_APP_KEY || "").trim();
  if (appKey) headers.app_key = appKey;
  const url = `https://api.tfl.gov.uk/StopPoint/${id}/Arrivals`;
  let r;
  try {
    // The global fetch called as itself (through another name a Worker
    // refuses it).
    r = await (fetcher ? fetcher(url, { headers }) : fetch(url, { headers }));
  } catch {
    return json({ error: "TfL isn't answering" }, 20, 503);
  }
  // A stop TfL doesn't know: no arrivals, and not asked again for a while.
  if (r.status === 404) return json({ at: Math.floor(now / 1000), a: [] }, 600);
  if (!r.ok) return json({ error: "TfL isn't answering", why: `TfL ${r.status}` }, 20, 503);
  const nowS = Math.floor(now / 1000);
  const res = json({ at: nowS, a: arrivalsOf(await r.json(), nowS) }, ARRIVALS_S);
  ctx?.waitUntil?.(cache.put(key, res.clone()));
  return res;
}
