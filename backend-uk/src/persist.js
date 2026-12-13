// What the Durable Object keeps between minutes: the whole state, the trains
// apart in pieces (a stored value is limited in size). Everything in the
// state is kept, so a new job's "last tried" can't be forgotten: until
// December 2026 the fields were listed by hand, the speed restrictions',
// docks', lifts' and step-free times weren't among them, and those jobs ran
// every minute instead of every six hours, three or five minutes, or a day.

import { emptyState } from "./trust.js";

/** Trains per piece. */
export const CHUNK = 400;

/** The state → { puts: { key: value }, chunks }. */
export function pack(state) {
  const { trains, ...rest } = state;
  const list = Object.values(trains);
  const chunks = Math.ceil(list.length / CHUNK);
  const puts = { meta: { ...rest, chunks } };
  for (let i = 0; i < chunks; i++) puts[`trains:${i}`] = list.slice(i * CHUNK, (i + 1) * CHUNK);
  return { puts, chunks };
}

/** Back from storage: `get(key)` → value. → { state, chunks }. */
export async function unpack(get) {
  const { chunks = 0, ...rest } = (await get("meta")) || {};
  const state = { ...emptyState(), ...rest, trains: {} };
  for (let i = 0; i < chunks; i++) for (const t of (await get(`trains:${i}`)) || []) state.trains[t.id] = t;
  return { state, chunks };
}
