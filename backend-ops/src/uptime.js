// Feed uptime history (backend-ops): when each country's live data, and
// each of its feeds, lost contact and came back, for the dashboard's
// timeline. Pure: the Worker reads the statuses every 5 minutes, calls
// record() and keeps the history in its Durable Object.
//
// States: "ok"; "fail" (the source answers with errors, or a feed isn't
// fetched); "stale" (the country's ingest Worker stopped writing its status:
// no contact at all); "unknown" (ops itself didn't check); "off" (the
// country is switched off). Only changes are kept: [[time, state, why]] per
// key ("es", "es/trip_updates.pb"), for KEEP_MS.

import { DISABLED_MS, FAILING_MS, STALE_STATUS_MS } from "./rules.js";

const MIN = 60_000;
export const KEEP_MS = 14 * 24 * 60 * MIN;
/** Checks further apart than this: ops wasn't running in between. */
export const GAP_MS = 15 * MIN;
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
    if (now - at > STALE_STATUS_MS) {
      out[cc] = { s: "stale", why: `ingest stopped: status not updated for ${mins(now - at)}`, since: at };
      continue;
    }
    const bad = [];
    for (const [name, f] of Object.entries(st.feeds || {})) {
      const got = ts(f?.fetchedAt);
      const old = got && now - got > FAILING_MS;
      if (f?.ok === false || old) {
        const why = f?.ok === false ? String(f.error || st.error || "failing") : `not fetched for ${mins(now - got)}`;
        out[`${cc}/${name}`] = { s: "fail", why: why.slice(0, 160), since: got || ts(st.failingSince) || null };
        bad.push(name);
      } else out[`${cc}/${name}`] = { s: "ok" };
    }
    const tflDown = cc === "uk" && st.tfl && st.tfl.ok === false;
    if (st.ok === false || tflDown || bad.length) {
      const why = st.ok === false ? String(st.error || "failing") : tflDown ? `TfL: ${st.tfl.error || "failing"}` : `${bad.join(", ")} failing`;
      out[cc] = { s: "fail", why: why.slice(0, 160), since: ts(st.failingSince) };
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
    const t = Math.min(now, Math.max(last ? last[0] + 1 : 0, cur.s !== "ok" && cur.since ? cur.since : now));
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

/** Downtime in `segs`: total ms failing or stale, how many outages, the longest. */
export function downtime(segs) {
  let down = 0;
  let unknown = 0;
  let outages = 0;
  let longest = 0;
  let run = 0;
  for (const g of segs) {
    const len = g.to - g.from;
    if (g.s === "fail" || g.s === "stale") {
      down += len;
      if (!run) outages++;
      run += len;
      longest = Math.max(longest, run);
    } else {
      if (g.s === "unknown") unknown += len;
      run = 0;
    }
  }
  return { down, unknown, outages, longest };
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
