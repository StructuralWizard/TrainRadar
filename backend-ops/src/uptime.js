// Feed uptime history (backend-ops): when each country's live data, and
// each of its feeds, lost contact and came back, for the dashboard's
// timeline. Pure: the Worker reads the statuses every 5 minutes, calls
// record() and keeps the history in its Durable Object.
//
// States, each its own colour on the dashboard:
// - "ok";
// - "partial": the country's trains are fine but some of its data isn't
//   (a notices feed, one region of several, TfL's London): not downtime;
// - "fail": the source answers with errors, or the data isn't fetched;
// - "refused": the provider refuses us (HTTP 401/403, a key or a quota);
// - "stale": the country's ingest Worker stopped writing its status: no
//   contact at all;
// - "unknown": ops itself didn't check; "off": the country is switched off.
// A failure counts only after GRACE_MS: one failed fetch that the next one
// mends is a blip, not an outage (the alerts wait FAILING_MS).
// Only changes are kept: [[time, state, why]] per key ("es",
// "es/trip_updates.pb"), for KEEP_MS.

import { DISABLED_MS, failingMs, staleStatusMs } from "./rules.js";

const MIN = 60_000;
export const KEEP_MS = 14 * 24 * 60 * MIN;
/** Checks further apart than this: ops wasn't running in between. */
export const GAP_MS = 15 * MIN;
/** Failing for less than this: a blip, not an outage. */
export const GRACE_MS = 10 * MIN;
/** States that are downtime. */
export const DOWN = new Set(["fail", "refused", "stale"]);
/** Feeds that carry notices, not trains: failing, they make a country "partial". */
export const isSecondary = (name) => /alert|^al_/i.test(name);
/** An error that says the provider refuses us (a key, a subscription, a quota). */
export const isRefusal = (why) => /HTTP (401|403)\b|refus|quota|subscription|unauthori[sz]ed|forbidden/i.test(String(why || ""));
const MAX_CHANGES = 600;

const ts = (s) => Date.parse(s || "") || null;
const mins = (ms) => (ms >= 2 * 60 * MIN ? `${(ms / (60 * MIN)).toFixed(1)} h` : `${Math.round(ms / MIN)} min`);

/**
 * Each key's state now: { key: { s, why, since } }. `since`: when it really
 * started, if the status says (the last good fetch, failingSince), so the
 * timeline doesn't start up to 30 minutes late.
 */
export function health(statuses, now) {
  const out = {};
  for (const [cc, st] of Object.entries(statuses || {})) {
    const at = ts(st?.updatedAt || st?.generatedAt);
    if (!st || !at || now - at > DISABLED_MS) {
      out[cc] = { s: "off" };
      continue;
    }
    if (now - at > staleStatusMs(st)) {
      out[cc] = { s: "stale", why: `ingest stopped: status not updated for ${mins(now - at)}`, since: at };
      continue;
    }
    const failingSince = ts(st.failingSince);
    const main = [];
    const badMain = [];
    const badOther = [];
    for (const [name, f] of Object.entries(st.feeds || {})) {
      const got = ts(f?.fetchedAt);
      const key = `${cc}/${name}`;
      if (!isSecondary(name)) main.push(name);
      let state = { s: "ok" };
      if (got && now - got > failingMs(st, f)) {
        state = { s: "fail", why: `not fetched for ${mins(now - got)}`, since: got };
      } else if (f?.ok === false) {
        // Never fetched: refused from the start (a key, a subscription).
        if (!got) state = { s: "refused", why: String(f.error || "never fetched: refused (key or subscription?)").slice(0, 160), since: failingSince };
        else if (now - got > GRACE_MS) state = { s: isRefusal(f.error || st.error) ? "refused" : "fail", why: String(f.error || st.error || "failing").slice(0, 160), since: got };
      }
      out[key] = state;
      if (state.s !== "ok") (isSecondary(name) ? badOther : badMain).push(name);
    }
    const tflDown = cc === "uk" && st.tfl && st.tfl.ok === false;
    const why = String(st.error || "failing").slice(0, 160);
    if (st.ok === false && failingSince && now - failingSince > GRACE_MS) {
      out[cc] = { s: isRefusal(st.error) ? "refused" : "fail", why, since: failingSince };
    } else if (badMain.length && badMain.length === main.length) {
      const states = badMain.map((n) => out[`${cc}/${n}`]);
      out[cc] = { s: states.every((x) => x.s === "refused") ? "refused" : "fail", why: `${badMain.join(", ")} failing`, since: Math.min(...states.map((x) => x.since || now)) };
    } else if (badMain.length || badOther.length || tflDown) {
      const parts = [...badMain, ...badOther].map((n) => `${n} failing`);
      if (tflDown) parts.push(`TfL: ${st.tfl.error || "failing"}`);
      out[cc] = { s: "partial", why: parts.join(", ").slice(0, 160) };
    } else out[cc] = { s: "ok" };
  }
  return out;
}

/**
 * Add this check to the history (changed in place and returned).
 * `hist`: { at: last check, keys: { key: [[t, s, why]] } }.
 */
export function record(hist, current, now) {
  hist ||= {};
  hist.keys ||= {};
  // Ops didn't check for a while: that stretch is unknown, not "ok".
  if (hist.at && now - hist.at > GAP_MS) {
    for (const list of Object.values(hist.keys)) {
      const last = list.at(-1);
      if (last && last[1] !== "unknown" && last[1] !== "off") list.push([hist.at + 5 * MIN, "unknown", "ops wasn't checking"]);
    }
  }
  for (const key of new Set([...Object.keys(hist.keys), ...Object.keys(current)])) {
    const cur = current[key] || { s: "off" };
    const list = (hist.keys[key] ||= []);
    const last = list.at(-1);
    if (last && last[1] === cur.s) continue;
    if (!last && cur.s === "off") {
      delete hist.keys[key];
      continue;
    }
    // When it really changed, never before the previous change nor after now.
    const t = Math.min(now, Math.max(last ? last[0] + 1 : 0, DOWN.has(cur.s) && cur.since ? cur.since : now));
    list.push([t, cur.s, cur.why || ""]);
  }
  // Keep KEEP_MS (and the change in force at the cut); a key only changes
  // when its state does, so the Worker stores just those.
  const cut = now - KEEP_MS;
  for (const [key, list] of Object.entries(hist.keys)) {
    let i = 0;
    while (i + 1 < list.length && list[i + 1][0] <= cut) i++;
    if (i || list.length > MAX_CHANGES) hist.keys[key] = list.slice(Math.max(i, list.length - MAX_CHANGES));
    const kept = hist.keys[key];
    if (kept.length === 1 && kept[0][1] === "off" && kept[0][0] <= cut) delete hist.keys[key];
  }
  hist.started ||= now;
  hist.at = now;
  return hist;
}

/** One key's history between `from` and `to`: [{ from, to, s, why }]. */
export function segments(list, from, to) {
  const out = [];
  for (let i = 0; i < list.length; i++) {
    const a = Math.max(from, list[i][0]);
    const b = Math.min(to, i + 1 < list.length ? list[i + 1][0] : to);
    if (b > a) out.push({ from: a, to: b, s: list[i][1], why: list[i][2] });
  }
  return out;
}

/** Downtime in `segs`: total ms down (failing, refused or stale), how many
 * outages, the longest; and the time only partly working, and unknown. */
export function downtime(segs) {
  let down = 0;
  let unknown = 0;
  let partial = 0;
  let outages = 0;
  let longest = 0;
  let run = 0;
  for (const g of segs) {
    const len = g.to - g.from;
    if (DOWN.has(g.s)) {
      down += len;
      if (!run) outages++;
      run += len;
      longest = Math.max(longest, run);
    } else {
      if (g.s === "unknown") unknown += len;
      if (g.s === "partial") partial += len;
      run = 0;
    }
  }
  return { down, unknown, partial, outages, longest };
}

/** The dashboard's timeline: the last `days` days, every key with its segments and downtime. */
export function timeline(hist, now, days = 7) {
  const from = now - days * 24 * 60 * MIN;
  const rows = Object.entries(hist?.keys || {})
    .map(([key, list]) => {
      const segs = segments(list, from, now);
      const [country, feed] = key.split("/");
      return { key, country, feed: feed || null, segments: segs, ...downtime(segs) };
    })
    .filter((r) => r.segments.some((g) => g.s !== "off"))
    .sort((a, b) => a.country.localeCompare(b.country) || (a.feed ? 1 : 0) - (b.feed ? 1 : 0) || String(a.feed).localeCompare(String(b.feed)));
  return { from, to: now, since: hist?.started || null, rows };
}
