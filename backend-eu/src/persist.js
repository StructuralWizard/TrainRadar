// State kept in memory between cycles (Germany's boards, Denmark's journeys,
// Poland's updates) is also saved in the live bucket, only so a restarted
// Worker picks up where it was. Saving it on every cycle was most of those
// countries' R2 writes (Class A operations, billed past a million a month):
// now at most every PERSIST_EVERY_MS per file. A restart loses at most that
// much, which the next cycles fill in again.

export const PERSIST_EVERY_MS = 120_000;
const last = new Map();

/** Time to save `key` again? (Remembers that it's being saved now.) */
export function persistDue(key, now) {
  if (now - (last.get(key) ?? -Infinity) < PERSIST_EVERY_MS) return false;
  last.set(key, now);
  return true;
}
export const resetPersist = () => last.clear();
