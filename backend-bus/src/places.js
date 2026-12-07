// Great Britain's places by name (docs/uk-multimodal/PLAN.md, M1), for the
// journey planner's ends: /v1/places?q=<words>[&near=lon,lat] answers
//   { q, p: [[name, kind, town, lon, lat]…] }   (degrees; at most 12)
// kind 0 a city or town, 1 a smaller place, 2 a point of interest, 3 a
// street, 4 a postcode. From the weekly places file (tools/uk/places.py:
// Code-Point Open's postcodes, OGL; OpenStreetMap's names, ODbL), one list
// read by a byte range per question. The words typed are looked up and
// forgotten: nothing is stored, and no question carries who asks or where
// they are (`near`, when sent, is the middle of the map on screen, coarse).

export const MAX_PLACES = 12;
const PLACES_S = 3600;
/** As tools/uk/places.py COMMON: a name isn't listed under these. */
const COMMON = new Set(["road", "street", "lane", "avenue", "close", "drive", "way", "the", "and", "of", "court", "place", "gardens", "crescent", "terrace", "grove", "park", "saint", "hill", "view", "walk", "rise", "green", "square"]);

/** A text's words (as places.py words). */
export const placeWords = (text) => String(text || "").toLowerCase().replace(/'/g, "").match(/[a-z0-9]+/g) || [];

/** A postcode typed, whole or in part: {outward, inward} ("SW1A 1AA",
 * "sw1a1", "M1"), or null. A whole one is split three from the end. */
export function postcodeOf(q) {
  const s = String(q || "").toUpperCase().replace(/[^A-Z0-9 ]/g, "").trim();
  const whole = /^([A-Z]{1,2}\d[A-Z\d]?)\s*(\d[A-Z]{2})$/.exec(s);
  if (whole) return { outward: whole[1], inward: whole[2] };
  const spaced = /^([A-Z]{1,2}\d[A-Z\d]?)\s+(\d[A-Z]?)$/.exec(s);
  if (spaced) return { outward: spaced[1], inward: spaced[2] };
  const outward = /^([A-Z]{1,2}\d[A-Z\d]?)$/.exec(s);
  return outward ? { outward: outward[1], inward: "" } : null;
}

/** The lists of names to try, in order: the first three letters of each
 * word typed that isn't a common one, as typed (the name comes first, its
 * town after: "meadow street sheffield" → "mea", then "she"); of common
 * words only, of the longest. At most three. */
export function nameKeysOf(words) {
  const long = words.filter((w) => w.length >= 3);
  const good = long.filter((w) => !COMMON.has(w));
  const pick = good.length ? good : [...long].sort((a, b) => b.length - a.length).slice(0, 1);
  return [...new Set(pick.map((w) => w.slice(0, 3)))].slice(0, 3);
}
export const nameKeyOf = (words) => nameKeysOf(words)[0] ?? null;

const metres = (lon0, lat0, lon1, lat1) => {
  const x = (lon1 - lon0) * Math.cos(((lat0 + lat1) / 2) * (Math.PI / 180));
  return Math.hypot(x, lat1 - lat0) * 111_320;
};

/** A postcode list's rows ([inward, lon 1e5, lat 1e5]; the first the middle
 * of them all) → places: the unit typed, the units that start as typed, or
 * the outward code itself. */
export function matchPostcode(rows, pc) {
  const list = Array.isArray(rows) ? rows : [];
  const out = [];
  const place = (inward, r) => [`${pc.outward}${inward ? ` ${inward}` : ""}`, 4, "", r[1] / 1e5, r[2] / 1e5];
  if (!pc.inward) {
    if (list[0]) out.push(place("", list[0]));
    return out;
  }
  for (const r of list) {
    if (r[0] && r[0].startsWith(pc.inward)) out.push(place(r[0], r));
    if (out.length >= MAX_PLACES) break;
  }
  // Nothing by that unit (a new or mistyped one): the outward code's middle.
  if (!out.length && list[0]) out.push(place("", list[0]));
  return out;
}

/** A name list's rows ([name, kind, town, lon 1e5, lat 1e5]) that match:
 * every word typed starts a word of the name or of its town. Towns before
 * streets when they are what was typed; with `near`, the nearest first
 * among the same kind of match. */
export function matchNames(rows, words, near = null) {
  const hits = [];
  for (const r of Array.isArray(rows) ? rows : []) {
    const name = placeWords(r[0]);
    const town = placeWords(r[2]);
    // The words typed that are the name's (the rest are its town's).
    const mine = [];
    const ok = words.every((q) => {
      if (name.some((w) => w.startsWith(q))) return mine.push(q), true;
      return town.some((w) => w.startsWith(q));
    });
    if (!ok || !mine.length) continue;
    const text = mine.join(" ");
    const joined = name.join(" ");
    // 0: the name is what was typed; 1: it starts with it; 2: it holds it.
    const fit = joined === text ? 0 : joined.startsWith(text) ? 1 : 2;
    hits.push({ r, fit, d: near ? metres(near[0], near[1], r[3] / 1e5, r[4] / 1e5) : 0 });
  }
  // A town typed in full comes first wherever it is; else nearer first.
  const rank = (h) => (h.r[1] === 0 && h.fit === 0 ? 0 : 1);
  hits.sort((a, b) => rank(a) - rank(b) || (near ? Math.round(a.d / 2000) - Math.round(b.d / 2000) : 0) || a.fit - b.fit || a.r[1] - b.r[1] || a.d - b.d || a.r[0].localeCompare(b.r[0]) || a.r[2].localeCompare(b.r[2]));
  return hits.slice(0, MAX_PLACES).map(({ r }) => [r[0], r[1], r[2], r[3] / 1e5, r[4] / 1e5]);
}

const json = (body, maxAge, code = 200) =>
  new Response(JSON.stringify(body), {
    status: code,
    headers: { "Content-Type": "application/json", "Cache-Control": `public, max-age=${maxAge}`, "Access-Control-Allow-Origin": "*" },
  });

/** `idx`: the places' index ({file, postcodes, names}); `read(file, offset,
 * length)` → the list's text, or null. */
export async function searchPlaces(idx, read, q, nearText = "") {
  if (!idx?.file) return json({ error: "no places yet" }, 300, 404);
  const m = /^(-?\d+(?:\.\d+)?),(-?\d+(?:\.\d+)?)$/.exec(nearText || "");
  const near = m ? [Number(m[1]), Number(m[2])] : null;
  const get = async (at) => {
    if (!at) return [];
    const text = await read(idx.file, at[0], at[1]);
    return text === null ? null : JSON.parse(text);
  };
  const pc = postcodeOf(q);
  if (pc && idx.postcodes?.[pc.outward]) {
    const rows = await get(idx.postcodes[pc.outward]);
    if (rows === null) return json({ error: "places file missing" }, 60, 503);
    return json({ q, p: matchPostcode(rows, pc) }, PLACES_S);
  }
  const words = placeWords(q).slice(0, 6);
  const keys = nameKeysOf(words);
  if (!keys.length) return json({ q, p: [], short: true }, PLACES_S);
  // The name's own list is the first that has what was typed (a word of
  // the town leads to a list without it: the next is tried).
  let p = [];
  for (const key of keys) {
    const rows = await get(idx.names?.[key]);
    if (rows === null) return json({ error: "places file missing" }, 60, 503);
    p = matchNames(rows, words, near);
    if (p.length) break;
  }
  return json({ q, p }, near ? 600 : PLACES_S);
}
