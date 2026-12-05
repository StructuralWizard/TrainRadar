// Bus stops by name and routes by number (docs/plan-buses.md):
// /v1/search?q=<words>[&near=lon,lat] answers up to 20 stops and 8 routes as
// { q, s: [[stop id, name, lon, lat]…], r: [[number, operator, lon, lat]…] }
// (degrees; a route's point is the middle of its line).
// The weekly lines file (tools/uk/bus-lines.py) holds the stops by the first
// three characters of each word of their name; a query reads one of those
// lists by a byte range and filters it: every word of the query must start
// a word of the name. With `near` the nearest come first (the same name is
// in many towns), else names that start with the query, then by name.

export const MIN_QUERY = 3;
export const MAX_RESULTS = 20;
const SEARCH_S = 3600;

/** A text's words: lower case, letters and digits only (as bus-lines.py search_words). */
export const searchWords = (text) => String(text || "").toLowerCase().match(/[a-z0-9]+/g) || [];

/** The list to read for a query: its longest word's first three characters
 * (the most selective), or null when no word is long enough. */
export function shardOf(words) {
  const w = [...words].sort((a, b) => b.length - a.length)[0];
  return w && w.length >= MIN_QUERY ? w.slice(0, 3) : null;
}

const metres = (lon0, lat0, lon1, lat1) => {
  const x = (lon1 - lon0) * Math.cos(((lat0 + lat1) / 2) * (Math.PI / 180));
  return Math.hypot(x, lat1 - lat0) * 111_320;
};

/** The rows ([id, name, lon 1e5, lat 1e5]) that match the query's words,
 * ranked, at most MAX_RESULTS, as [id, name, lon, lat] in degrees. */
export function matchStops(rows, words, near = null) {
  const hits = [];
  for (const r of rows || []) {
    const name = searchWords(r[1]);
    if (words.every((q) => name.some((w) => w.startsWith(q)))) hits.push(r);
  }
  const text = words.join(" ");
  const starts = (r) => (searchWords(r[1]).join(" ").startsWith(text) ? 0 : 1);
  if (near) {
    const d = (r) => metres(near[0], near[1], r[2] / 1e5, r[3] / 1e5);
    hits.sort((a, b) => d(a) - d(b));
  } else {
    hits.sort((a, b) => starts(a) - starts(b) || a[1].localeCompare(b[1]) || (a[0] < b[0] ? -1 : 1));
  }
  return hits.slice(0, MAX_RESULTS).map((r) => [r[0], r[1], r[2] / 1e5, r[3] / 1e5]);
}

/** The list of routes to read for a query: one word of at most six
 * characters ("38", "x5", "n29") → its first two; else null. */
export function routeShardOf(words) {
  return words.length === 1 && words[0].length <= 6 ? words[0].slice(0, 2) : null;
}

/** The routes ([number, operator, lon 1e5, lat 1e5]) whose number starts
 * with the query: the exact number first, then the nearest (or by number),
 * at most `max`, in degrees. */
export function matchRoutes(rows, word, near = null, max = 8) {
  const norm = (n) => searchWords(n).join("");
  const hits = (rows || []).filter((r) => norm(r[0]).startsWith(word));
  const exact = (r) => (norm(r[0]) === word ? 0 : 1);
  const d = (r) => (near ? metres(near[0], near[1], r[2] / 1e5, r[3] / 1e5) : 0);
  hits.sort((a, b) => exact(a) - exact(b) || d(a) - d(b) || a[0].localeCompare(b[0], "en", { numeric: true }) || a[1].localeCompare(b[1]));
  return hits.slice(0, max).map((r) => [r[0], r[1], r[2] / 1e5, r[3] / 1e5]);
}

const json = (body, maxAge, code = 200) =>
  new Response(JSON.stringify(body), {
    status: code,
    headers: { "Content-Type": "application/json", "Cache-Control": `public, max-age=${maxAge}`, "Access-Control-Allow-Origin": "*" },
  });

/** `idx`: the lines' index ({file, search: {shard: [offset, length]},
 * route_search: the same for routes}); `read(file, offset, length)` → the
 * list's text, or null. Answers {q, s: stops, r: routes}. */
export async function searchStops(idx, read, q, nearText = "") {
  const words = searchWords(q).slice(0, 6);
  const shard = shardOf(words);
  const routeShard = routeShardOf(words);
  if (!shard && !routeShard) return json({ q, s: [], r: [], short: true }, SEARCH_S);
  if (!idx?.search) return json({ error: "no stop search yet" }, 300, 404);
  const at = shard ? idx.search[shard] : null;
  const routeAt = routeShard ? idx.route_search?.[routeShard] : null;
  if (!at && !routeAt) return json({ q, s: [], r: [] }, SEARCH_S);
  const [text, routeText] = await Promise.all([at ? read(idx.file, at[0], at[1]) : "[]", routeAt ? read(idx.file, routeAt[0], routeAt[1]) : "[]"]);
  if (text === null || routeText === null) return json({ error: "bus lines file missing" }, 60, 503);
  const m = /^(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)$/.exec(nearText || "");
  const near = m ? [Number(m[1]), Number(m[2])] : null;
  return json({ q, s: matchStops(JSON.parse(text), words, near), r: matchRoutes(JSON.parse(routeText), words[0], near) }, near ? 300 : SEARCH_S);
}
