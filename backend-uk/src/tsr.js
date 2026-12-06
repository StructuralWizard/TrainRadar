// A capture of Network Rail's Temporary Speed Restrictions (TSR), to see
// what the feed really holds before anything is built on it
// (docs/data-sources-uk.md). The topic gets one batch a week (Fridays,
// about 06:00 UTC), so it needs a durable subscription of its own: the
// broker keeps the batch until we next log in. Every six hours, after the
// minute's TRUST drain, we log in with that subscription's client-id, read
// what is queued and keep it, as it came, in the live bucket under
// uk/tsr/. The capture ends by itself on CAPTURE_UNTIL: the subscription
// is then removed, so the broker stops queueing for nobody.
//
// The account must have the TSR feed chosen on Network Rail's portal ("My
// feeds"); without it the broker refuses the subscription and the status
// says so (uk/rt/status.json, "tsr"). On only with the variable
// UK_TSR_CAPTURE = "true" (wrangler.toml).

import { drain, removeSubscription } from "./drain.js";

export const TSR_TOPIC = "/topic/TSR_ALL_ROUTE";
export const TSR_SUBSCRIPTION = "trainradar-uk-tsr";
export const TSR_EVERY_MS = 6 * 3600_000;
/** The capture's last day: two Fridays' batches (11 and 18 December 2026). */
export const CAPTURE_UNTIL = Date.UTC(2026, 11, 20);
/** At most this much of a batch is kept (it is expected well under it). */
const MAX_BYTES = 20_000_000;

/**
 * One look at the TSR subscription when it is due; `state.tsr` keeps
 * { triedAt, at, ok, error, messages, bytes, files, ended }. Never throws:
 * the minute's other work goes on. → state.tsr (for the status), or null
 * when nothing was tried and nothing is known yet.
 */
export async function captureTsr({ state, env, open, now = Date.now(), until = CAPTURE_UNTIL, firstMs = 4_000, idleMs = 2_500 }) {
  // Only where it is switched on (wrangler.toml UK_TSR_CAPTURE).
  if (env.UK_TSR_CAPTURE !== "true") return state.tsr || null;
  const t = (state.tsr ||= { triedAt: 0, files: [] });
  if (t.ended) return t;
  const creds = { open, login: env.NETWORK_RAIL_USERNAME, passcode: env.NETWORK_RAIL_PASSWORD };
  if (now >= until) {
    // Over: the subscription is removed (tried again each six hours until done).
    if (now - (t.triedAt || 0) < TSR_EVERY_MS) return t;
    t.triedAt = now;
    try {
      await removeSubscription({ ...creds, name: TSR_SUBSCRIPTION, topic: TSR_TOPIC });
      t.ended = new Date(now).toISOString();
    } catch (e) {
      t.error = `removing the subscription: ${String(e?.message || e).slice(0, 200)}`;
    }
    return t;
  }
  if (now - (t.triedAt || 0) < TSR_EVERY_MS) return t;
  t.triedAt = now;
  t.at = new Date(now).toISOString();
  const batches = [];
  let size = 0;
  try {
    const res = await drain({
      ...creds,
      name: TSR_SUBSCRIPTION,
      topic: TSR_TOPIC,
      maxMs: 20_000,
      firstMs,
      idleMs,
      onMessages: (list) => {
        const text = JSON.stringify(list);
        if (size + text.length > MAX_BYTES) return;
        size += text.length;
        batches.push(list);
      },
    });
    t.ok = true;
    t.error = null;
    t.messages = res.messages;
    t.bytes = res.bytes;
    if (batches.length) {
      const key = `uk/tsr/capture-${t.at.replace(/[:.]/g, "-")}.json`;
      await env.LIVE.put(key, JSON.stringify({ capturedAt: t.at, topic: TSR_TOPIC, frames: res.frames, messages: res.messages, batches }), {
        httpMetadata: { contentType: "application/json", cacheControl: "public, max-age=3600" },
      });
      t.files = [...(t.files || []), { key, at: t.at, messages: res.messages, bytes: res.bytes }].slice(-20);
      t.total = (t.total || 0) + res.messages;
    }
  } catch (e) {
    t.ok = false;
    t.error = String(e?.message || e).slice(0, 300);
  }
  return t;
}
