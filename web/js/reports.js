// Travellers' reports (docs/plan-crowd-reports.md), the UK only: "N
// travellers report a delay on this train". Reading the counts is for
// everyone (<cc>/rt/reports.json, from the live bucket). Sending is only in
// the Android app, with the user's consent, after a check ON THE PHONE that
// they're on the train or at one of its stations: the location fix never
// leaves the phone; only the check's result and rough bands are sent, with
// a Play Integrity token and a random token that changes every month.

/** What can be reported: where from, and the phones needed to show it
 * (the same as backend-reports/src/rules.js KINDS). */
export const REPORT_KINDS = {
  delay: { where: ["train", "station"], min: 3 },
  cancel: { where: ["station"], min: 3 },
  incident: { where: ["train", "station"], min: 5 },
};
/** Countries reports are taken in (backend-reports REPORT_COUNTRIES). */
export const REPORT_COUNTRIES = ["uk"];
const ON_TRAIN_M = 300; // from the train's track
const NEAR_TRAIN_M = 3000; // from where the app places the train
const AT_STATION_M = 400;
const BEFORE_S = 30 * 60; // at a station: from 30 min before the train's time…
const AFTER_S = 90 * 60; // …to 90 min after

const RAD = Math.PI / 180;
/** Metres between two [lon, lat] points (haversine). */
export function distM([lon1, lat1], [lon2, lat2]) {
  const a = Math.sin(((lat2 - lat1) * RAD) / 2) ** 2 + Math.cos(lat1 * RAD) * Math.cos(lat2 * RAD) * Math.sin(((lon2 - lon1) * RAD) / 2) ** 2;
  return 2 * 6371000 * Math.asin(Math.sqrt(a));
}

/** Metres from point `p` to a polyline of [lon, lat] (flat-earth, fine at these distances). */
export function lineDistM(p, line) {
  if (!line?.length) return Infinity;
  if (line.length === 1) return distM(p, line[0]);
  const kx = 111320 * Math.cos(p[1] * RAD);
  const ky = 110540;
  let best = Infinity;
  for (let i = 1; i < line.length; i++) {
    const ax = (line[i - 1][0] - p[0]) * kx, ay = (line[i - 1][1] - p[1]) * ky;
    const bx = (line[i][0] - p[0]) * kx, by = (line[i][1] - p[1]) * ky;
    const dx = bx - ax, dy = by - ay;
    const len = dx * dx + dy * dy;
    const t = len ? Math.max(0, Math.min(1, -(ax * dx + ay * dy) / len)) : 0;
    best = Math.min(best, Math.hypot(ax + t * dx, ay + t * dy));
  }
  return best;
}

const band = (m) => (m < 300 ? "300" : m < 1000 ? "1000" : "3000");

/**
 * The on-phone check. `fix`: { lat, lon, accuracy } (metres); `info`: the
 * train (lon, lat, delay); `trip`: tripJson ({ line, stops: [{ name, lon,
 * lat, time }] }, times expected, Unix seconds). Returns what may be sent —
 * { where: "train" | "station", station, band, acc } — or { error }:
 * "accuracy" (fix too rough), "where" (neither on the train nor at one of
 * its stations around its time).
 */
export function placeCheck(kind, fix, info, trip, nowSecs) {
  const spec = REPORT_KINDS[kind];
  if (!spec || !fix) return { error: "where" };
  if (!(fix.accuracy <= 500)) return { error: "accuracy" };
  const acc = fix.accuracy <= 20 ? "20" : fix.accuracy <= 100 ? "100" : "500";
  const p = [fix.lon, fix.lat];
  if (spec.where.includes("train") && Number.isFinite(info?.lon)) {
    const near = distM(p, [info.lon, info.lat]);
    const track = trip?.line?.length ? lineDistM(p, trip.line) : near;
    if (near <= NEAR_TRAIN_M && track <= ON_TRAIN_M) return { where: "train", station: "", band: band(near), acc };
  }
  if (spec.where.includes("station")) {
    const delay = info?.delay || 0;
    let bestStop = null;
    let bestD = Infinity;
    for (const s of trip?.stops || []) {
      const sched = s.time - delay;
      if (nowSecs < sched - BEFORE_S || nowSecs > sched + AFTER_S) continue;
      const d = distM(p, [s.lon, s.lat]);
      if (d <= AT_STATION_M && d < bestD) {
        bestD = d;
        bestStop = s;
      }
    }
    if (bestStop) return { where: "station", station: bestStop.name, band: band(bestD), acc };
  }
  return { error: "where" };
}

/** What the Play Integrity nonce hashes (backend-reports rules.js nonceText). */
export function nonceText(b, dispute = false) {
  return dispute
    ? ["dispute", b.country, b.trip, b.kind, b.at, b.token].join("|")
    : ["report", b.country, b.trip, b.kind, b.where, b.where === "station" ? b.station : "", b.at, b.token].join("|");
}

/** base64url SHA-256 of `text`: the nonce. */
export async function sha256b64(text) {
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text));
  return btoa(String.fromCharCode(...new Uint8Array(d))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

/** The phone's reporting token: random, new every calendar month (UTC).
 * `saved`: the stored { month, token } or null. Returns the one to use and
 * store. */
export function monthlyToken(saved, now = Date.now(), random = (n) => crypto.getRandomValues(new Uint8Array(n))) {
  const month = new Date(now).toISOString().slice(0, 7);
  if (saved?.month === month && /^[A-Za-z0-9_-]{22,64}$/.test(saved.token || "")) return saved;
  const token = btoa(String.fromCharCode(...random(24))).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
  return { month, token };
}

/**
 * Android: one consent and one token for the WebView app and the native
 * app (nativeapp/reports), which can't read this app's localStorage. Each
 * keeps a copy in Capacitor Preferences. `local`: this app's { consent,
 * token } (strings as stored, or null); `shared`: the copy's. Returns what
 * to write: `local` and `shared`, each { consent?, token? } (only what
 * changes). A consent the other app set ("yes" or "no") is taken; this
 * app's goes to the copy when the copy has none. This month's valid token
 * in the copy is taken; else this app's goes there.
 */
export function reconcileReports(local, shared, now = Date.now()) {
  const out = { local: {}, shared: {} };
  const ok = (c) => c === "yes" || c === "no";
  if (ok(shared?.consent)) {
    if (shared.consent !== local?.consent) out.local.consent = shared.consent;
  } else if (ok(local?.consent)) out.shared.consent = local.consent;
  const month = new Date(now).toISOString().slice(0, 7);
  const valid = (json) => {
    try {
      const o = JSON.parse(json || "null");
      return o?.month === month && /^[A-Za-z0-9_-]{22,64}$/.test(o.token || "");
    } catch {
      return false;
    }
  };
  if (valid(shared?.token)) {
    if (shared.token !== local?.token) out.local.token = shared.token;
  } else if (valid(local?.token)) out.shared.token = local.token;
  return out;
}

/** "Undo" is offered this long after sending a report. */
export const UNDO_MS = 60_000;

/**
 * Whether the operator's own data, updated after the last traveller report,
 * now says otherwise: a reported delay but the train is on time (2 min or
 * less), or "hasn't come" but the train has since been reported running.
 * Accidents and incidents never resolve this way. `info`: the train as the
 * engine shows it (delay, canceled, official_at in Unix seconds).
 */
export function reportResolved(r, info) {
  if (!info || info.timetable_only || !Number.isFinite(info.official_at)) return false;
  if (info.official_at * 1000 <= r.last) return false;
  if (r.kind === "delay") return Number.isFinite(info.delay) && Math.round(info.delay / 60) <= 2;
  if (r.kind === "cancel") return !info.canceled;
  return false;
}

/** A train's shown counts from reports.json: [{ kind, n, last }], biggest worry first. */
export function trainReports(doc, tripId) {
  const t = doc?.trips?.[tripId];
  if (!t) return [];
  return ["incident", "cancel", "delay"].filter((k) => t[k]?.n >= REPORT_KINDS[k].min).map((k) => ({ kind: k, n: t[k].n, last: t[k].last }));
}

/** Fewer shown counts than this in 30 days: too few to say how reliable. */
export const TRUST_MIN = 20;

/** The trust line's numbers for a kind from reports-stats.json, or null:
 * { confirmed (%), earlierMin (minutes or null) }. */
export function trustFor(stats, kind) {
  const k = stats?.kinds?.[kind];
  if (!k || k.shown < TRUST_MIN || k.confirmed === null) return null;
  return { confirmed: k.confirmed, earlierMin: k.earlier >= 25 && k.earlierMin ? k.earlierMin : null };
}

/** Step-free answers (backend-reports/src/access.js): the phone must be
 * this near the station, by a fix this good. */
const ACCESS_AT_M = 400;
/** The on-phone check for a step-free answer: null when the fix is at the
 * station, else "accuracy" or "where". The fix goes no further. */
export function atStation(fix, lon, lat) {
  if (!fix || !Number.isFinite(lon) || !Number.isFinite(lat)) return "where";
  if (!(fix.accuracy <= 200)) return "accuracy";
  return distM([fix.lon, fix.lat], [lon, lat]) <= ACCESS_AT_M ? null : "where";
}
/** What the Play Integrity nonce hashes for a step-free answer. */
export const accessNonce = (b) => ["access", b.country, b.station, b.v, b.at, b.token].join("|");
/** A station's step-free state: travellers' agreed answer where there is
 * one, else TfL's flag: { v: 1 | 0, by: "travellers" | "tfl" } or null. */
export function stepFreeState(id, tfl, travellers) {
  const a = travellers?.[id];
  if (a === 1 || a === 0) return { v: a, by: "travellers" };
  const b = tfl?.[id];
  return b === 1 || b === 0 ? { v: b, by: "tfl" } : null;
}
