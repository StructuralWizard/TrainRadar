// England's bus disruptions outside London: the Bus Open Data Service's
// SIRI-SX feed (local transport authorities' roadworks, closures and
// diversions; OGL v3.0), made small for /v1/notices:
//   e: [[kind, text, until, lon, lat, km, [line names], [stop ids]]…]
// `kind` as London's ("diversion", "closure", "notice"); `until` epoch
// seconds or 0; lon/lat the middle of the stops it names and `km` how far
// from there it holds (a route number means a route only near its notice: a
// route 1 runs in many towns). A situation that names no stop can't be
// placed and is left out, as are those over, not yet near, or left open for
// months with no end.
//
// The feed is XML and a Worker has no XML parser: the few elements needed
// are read with expressions (the feed is machine-made and regular; the tests
// hold a real situation's shape). The key goes in the URL's api_key, the
// only way BODS takes it (AGENTS.md), and is never logged.

import { noticeKind } from "./notices.js";

const HOST = "https://data.bus-data.dft.gov.uk";
const PATH = "/api/v1/siri-sx/";
const MAX_TEXT = 700;
const MAX_STOPS = 60;
const MAX_LINES = 40;
/** In force within a day counts already (tomorrow's closure). */
const SOON_S = 86_400;
/** With no end, a situation older than this is taken for forgotten. */
const STALE_S = 60 * 86_400;
const MIN_KM = 3;
const MAX_KM = 40;
/** Beyond the stops named: the rest of the routes' way through the area. */
const PAD_KM = 3;

const ENTITIES = { amp: "&", lt: "<", gt: ">", quot: '"', apos: "'" };
export function unescapeXml(s) {
  return s.replace(/&(#x?[0-9a-fA-F]+|\w+);/g, (m, e) => {
    if (e[0] !== "#") return ENTITIES[e] ?? m;
    const n = e[1] === "x" || e[1] === "X" ? Number.parseInt(e.slice(2), 16) : Number.parseInt(e.slice(1), 10);
    return Number.isFinite(n) && n > 0 && n <= 0x10ffff ? String.fromCodePoint(n) : "";
  });
}

/** Every <Name>…</Name> in a piece of XML (any prefix, attributes allowed). */
function all(xml, name) {
  const re = new RegExp(`<(?:\\w+:)?${name}(?:\\s[^>]*)?>([\\s\\S]*?)</(?:\\w+:)?${name}>`, "g");
  const out = [];
  for (let m; (m = re.exec(xml)); ) out.push(m[1]);
  return out;
}
const first = (xml, name) => all(xml, name)[0] ?? "";
const text = (xml, name) => unescapeXml(first(xml, name).replace(/<[^>]*>/g, " ")).replace(/\s+/g, " ").trim();
const epoch = (s) => Math.floor(Date.parse(s) / 1000) || 0;

const kmBetween = (lon0, lat0, lon1, lat1) => {
  const x = (lon1 - lon0) * Math.cos(((lat0 + lat1) / 2) * (Math.PI / 180));
  return Math.hypot(x, lat1 - lat0) * 111.32;
};

/** One situation → [kind, text, until, lon, lat, km, lines, stops], or null. */
export function situation(xml, nowS) {
  const periods = all(xml, "ValidityPeriod").map((p) => [epoch(text(p, "StartTime")), epoch(text(p, "EndTime"))]);
  if (!periods.length) return null;
  const live = periods.filter(([a, b]) => a <= nowS + SOON_S && (!b || b >= nowS));
  if (!live.length) return null;
  if (live.every(([a, b]) => !b && nowS - a > STALE_S)) return null;
  const until = live.some(([, b]) => !b) ? 0 : Math.max(...live.map(([, b]) => b));
  const stops = [];
  for (const s of all(xml, "AffectedStopPoint")) {
    const id = text(s, "StopPointRef");
    const [lon, lat] = [Number(text(s, "Longitude")), Number(text(s, "Latitude"))];
    if (!/^[A-Za-z0-9_-]{1,40}$/.test(id) || !Number.isFinite(lon) || !Number.isFinite(lat) || (!lon && !lat)) continue;
    stops.push([id, lon, lat]);
  }
  if (!stops.length) return null;
  const lon = stops.reduce((a, s) => a + s[1], 0) / stops.length;
  const lat = stops.reduce((a, s) => a + s[2], 0) / stops.length;
  const far = Math.max(...stops.map((s) => kmBetween(lon, lat, s[1], s[2])));
  const lines = [...new Set(all(xml, "AffectedLine").map((l) => text(l, "PublishedLineName").toUpperCase()).filter((n) => n && n.length <= 12))].slice(0, MAX_LINES);
  const summary = text(xml, "Summary");
  const description = text(xml, "Description");
  const words = (description && !description.startsWith(summary) ? `${summary}${/[.!?:]$/.test(summary) || !summary ? "" : "."} ${description}` : description || summary).trim().slice(0, MAX_TEXT);
  if (!words) return null;
  const closed = /roadClosed/.test(xml) || /\bclos(ed|ure)\b/i.test(summary);
  // ("Subject to diversion", "will divert via…": the authorities' own words.)
  const kind = /\bdiver(t|sion)/i.test(words) && !/\bno (service )?diversions?\b/i.test(words) ? "diversion" : closed ? "closure" : noticeKind(words);
  return [kind, words, until, Math.round(lon * 1e4) / 1e4, Math.round(lat * 1e4) / 1e4, Math.round(Math.min(MAX_KM, Math.max(MIN_KM, far + PAD_KM)) * 10) / 10, lines, [...new Set(stops.map((s) => s[0]))].slice(0, MAX_STOPS)];
}

/** The feed → its situations in force (or about to be), each once. */
export function disruptionsOf(xml, nowS) {
  const out = [];
  const seen = new Set();
  for (const block of all(String(xml || ""), "PtSituationElement")) {
    const s = situation(block, nowS);
    if (!s) continue;
    const key = `${s[1]}|${s[3]}|${s[4]}`;
    if (seen.has(key)) continue;
    seen.add(key);
    out.push(s);
  }
  return out;
}

/** Ask BODS; throws with the status only (the URL holds the key). */
export async function fetchDisruptions(env, nowS, fetcher = null) {
  const key = String(env?.UK_BODS_API_KEY || "").trim();
  if (!key) throw new Error("no key");
  const url = `${HOST}${PATH}?api_key=${encodeURIComponent(key)}`;
  let r;
  try {
    r = await (fetcher ? fetcher(url) : fetch(url));
  } catch {
    throw new Error("BODS unreachable");
  }
  if (!r.ok) throw new Error(`BODS ${r.status}`);
  return disruptionsOf(await r.text(), nowS);
}
