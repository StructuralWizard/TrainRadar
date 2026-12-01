// One poll of BODS and what follows: the buses by tile, the status, and when
// to poll next. Pure apart from the fetch: the Durable Object (index.js)
// keeps `state` in storage and the tiles in memory.

import { fetchFeed, parseFeed } from "./bods.js";
import { index } from "./tiles.js";

const S = 1000;
export const EVERY_MS = 20 * S;
/** At night (01:00–05:00 in London), and while the feed doesn't change. */
export const SLOW_MS = 60 * S;
export const MAX_BACKOFF_MS = 15 * 60 * S;
/** At most this many calls a London day (20 s all day is 4,320). */
export const DAILY_CAP = 6000;

const londonParts = (ms) =>
  Object.fromEntries(
    new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/London", year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", hourCycle: "h23" })
      .formatToParts(new Date(ms))
      .map((p) => [p.type, p.value]),
  );
export const londonDay = (ms) => {
  const p = londonParts(ms);
  return `${p.year}-${p.month}-${p.day}`;
};
export const londonHour = (ms) => Number(londonParts(ms).hour);

export const emptyState = () => ({ failures: 0, failingSince: null, lastError: null, day: null, callsToday: 0, polls: 0, feedAt: null, unchanged: false, okAt: null, changedAt: null, buses: 0, tiles: 0 });

/** How long until the next poll. */
export function nextDelayMs(state, now) {
  if (state.failures > 0) return Math.min(MAX_BACKOFF_MS, EVERY_MS * 2 ** (state.failures - 1));
  if (state.day === londonDay(now) && state.callsToday >= DAILY_CAP) return MAX_BACKOFF_MS;
  const h = londonHour(now);
  if ((h >= 1 && h < 5) || state.unchanged) return SLOW_MS;
  return EVERY_MS;
}

/**
 * Poll once (unless today's cap is reached). Returns the new tiles (Map
 * "x/y" → rows) when the feed was read, else null; `state` is updated in
 * place. Never throws.
 */
export async function poll({ state, env, now, routes = {}, fetchFn = fetch }) {
  const day = londonDay(now);
  if (state.day !== day) Object.assign(state, { day, callsToday: 0 });
  if (state.callsToday >= DAILY_CAP) {
    state.lastError = `daily cap of ${DAILY_CAP} calls reached`;
    return null;
  }
  state.callsToday++;
  state.polls++;
  try {
    const { at, buses } = parseFeed(await fetchFeed(env, fetchFn));
    const tiles = index(buses, at || Math.round(now / S), routes);
    state.unchanged = at != null && at === state.feedAt;
    if (!state.unchanged) state.changedAt = now;
    Object.assign(state, { feedAt: at, okAt: now, failures: 0, failingSince: null, lastError: null });
    state.buses = [...tiles.values()].reduce((n, rows) => n + rows.length, 0);
    state.tiles = tiles.size;
    return tiles;
  } catch (e) {
    state.failures++;
    state.failingSince ||= now;
    state.lastError = String(e?.message || e).slice(0, 200);
    return null;
  }
}

const iso = (ms) => (ms ? new Date(ms).toISOString() : null);

/** The health, in the live countries' shape (ops reads `feeds`, `ok`, `failingSince`). */
export function status(state, now, routesCount = 0) {
  const ok = state.failures === 0 && !!state.okAt;
  return {
    updatedAt: iso(now),
    ok,
    error: state.lastError,
    failingSince: iso(state.failingSince),
    failures: state.failures,
    polls: state.polls,
    callsToday: state.callsToday,
    dailyCap: DAILY_CAP,
    buses: state.buses,
    tiles: state.tiles,
    feedAt: state.feedAt ? iso(state.feedAt * S) : null,
    changedAt: iso(state.changedAt),
    routes: routesCount,
    feeds: { "vehicles.pb": { ok, fetchedAt: iso(state.okAt) } },
  };
}
