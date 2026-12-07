// Travellers' step-free reports (docs/uk-multimodal/PLAN.md, M2; the
// maintainer's decision of 7 December 2026): "this station is step-free
// from street to platform: yes / no", from a phone whose app checked, on
// the phone, that it was at the station. They correct TfL's lift flag
// (backend-uk/src/stepfree.js), which misses stations step-free by ramp.
// Pure rules, tested in Node. No coordinates arrive here.

/** Phones that must lead the other answer before a station's is published. */
export const ACCESS_MIN = 3;
/** A phone's answer for a station is kept this long (stations change little). */
export const ACCESS_KEEP_MS = 180 * 24 * 3600_000;
/** Answers per phone per day, and in all (the store is one small object). */
export const ACCESS_DAILY = 10;
export const ACCESS_MAX = 15_000;
const TOKEN = /^[A-Za-z0-9_-]{22,64}$/;
const STATION = /^[A-Za-z0-9:_-]{2,40}$/;

/** The answer in a request body, checked: { access } or { error }. */
export function validateAccess(b, { countries, now }) {
  if (!b || typeof b !== "object") return { error: "body" };
  if (!countries.includes(b.country)) return { error: "country" };
  if (typeof b.station !== "string" || !STATION.test(b.station)) return { error: "station" };
  if (b.v !== 0 && b.v !== 1) return { error: "answer" };
  if (!Number.isFinite(b.at) || Math.abs(now - b.at) > 5 * 60_000) return { error: "time" };
  if (typeof b.token !== "string" || !TOKEN.test(b.token)) return { error: "token" };
  if (typeof b.integrity !== "string" || !b.integrity || b.integrity.length > 8000) return { error: "integrity" };
  return { access: { station: b.station, v: b.v, at: b.at } };
}

/** What the app hashed into the Play Integrity nonce (web/js/reports.js
 * accessNonce builds the same string). */
export const accessNonce = (b) => ["access", b.country, b.station, b.v, b.at, b.token].join("|");

/** `votes`: { station: { phone hash: [v, at] } }. Drop what's too old. */
export function pruneAccess(votes, now) {
  for (const [st, by] of Object.entries(votes)) {
    for (const [h, [, at]] of Object.entries(by)) if (now - at >= ACCESS_KEEP_MS) delete by[h];
    if (!Object.keys(by).length) delete votes[st];
  }
  return votes;
}

/** Record a phone's answer (its latest for a station replaces the one
 * before): null, or why not ("daily", "full"). */
export function vote(votes, h, a, now) {
  let today = 0;
  let all = 0;
  for (const by of Object.values(votes)) {
    all += Object.keys(by).length;
    if (by[h] && now - by[h][1] < 24 * 3600_000) today++;
  }
  const again = !!votes[a.station]?.[h];
  if (!again && today >= ACCESS_DAILY) return "daily";
  if (!again && all >= ACCESS_MAX) return "full";
  (votes[a.station] ||= {})[h] = [a.v, now];
  return null;
}

/** Take a phone's answers out (Settings → "Delete my reports"): how many. */
export function forgetAccess(votes, h) {
  let n = 0;
  for (const [st, by] of Object.entries(votes)) {
    if (by[h]) {
      delete by[h];
      n++;
    }
    if (!Object.keys(by).length) delete votes[st];
  }
  return n;
}

/** The published file (`<cc>/rt/stepfree-reports.json`): a station's answer
 * once ACCESS_MIN more phones say it than say the other. No codes, no
 * times, no counts. */
export function publishAccess(votes, now, on = true) {
  const s = {};
  for (const [st, by] of Object.entries(votes)) {
    let yes = 0;
    let no = 0;
    for (const [v, at] of Object.values(by)) {
      if (now - at >= ACCESS_KEEP_MS) continue;
      if (v === 1) yes++;
      else no++;
    }
    if (yes - no >= ACCESS_MIN) s[st] = 1;
    else if (no - yes >= ACCESS_MIN) s[st] = 0;
  }
  return { on, at: Math.floor(now / 1000), s };
}
