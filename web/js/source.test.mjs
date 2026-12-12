// Run with: node --test web/js/source.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { FAILS_TO_FALLBACK, FALLBACK_MS, SourceSwitch, ageLimits, changedFeeds, feedUrl } from "./source.js";
import { BANNER_FROM_VISIT, MAX_DISMISSALS, SNOOZE_MS, appLink, countVisit, deviceKind, dismissAppBanner, showAppBanner } from "./visits.js";

test("falls back to the pass-through after 3 failures, back to live after 10 min", () => {
  const s = new SourceSwitch({ live: "https://live/rt/", fallback: "https://proxy/" });
  assert.equal(s.usingLive(0), true);
  assert.equal(s.liveFailed(1000), false);
  s.liveOk(); // a success resets the count
  assert.equal(s.liveFailed(2000), false);
  assert.equal(s.liveFailed(3000), false);
  assert.equal(s.liveFailed(4000), true, `switches on failure ${FAILS_TO_FALLBACK}`);
  assert.equal(s.usingLive(4000 + FALLBACK_MS - 1), false);
  assert.equal(s.usingLive(4000 + FALLBACK_MS), true, "tries live again");
});

test("no live bucket: pass-through only; no fallback: live only", () => {
  assert.equal(new SourceSwitch({ live: "", fallback: "https://proxy/" }).usingLive(0), false);
  const only = new SourceSwitch({ live: "https://live/rt/", fallback: "" });
  for (let i = 0; i < 5; i++) only.liveFailed(i);
  assert.equal(only.usingLive(10), true);
});

test("downloads only the feeds Renfe changed", () => {
  const status = {
    feeds: {
      "vehicle_positions.pb": { renfeLastModified: "Wed, 04 Nov 2026 07:00:20 GMT" },
      "alerts.pb": { renfeLastModified: "Wed, 07 Oct 2026 10:00:00 GMT" },
      "trip_updates.pb": { renfeLastModified: null },
    },
  };
  const seen = { "alerts.pb": "Wed, 07 Oct 2026 10:00:00 GMT", "vehicle_positions.pb": "Wed, 04 Nov 2026 07:00:00 GMT" };
  assert.deepEqual(changedFeeds(status, seen), [{ path: "vehicle_positions.pb", lastModified: "Wed, 04 Nov 2026 07:00:20 GMT" }]);
  assert.deepEqual(changedFeeds(null, {}), []);
  assert.equal(feedUrl("https://live/rt/", "alerts.pb", "Wed, 07 Oct 2026 10:00:00 GMT"), "https://live/rt/alerts.pb?v=Wed%2C%2007%20Oct%202026%2010%3A00%3A00%20GMT");
});

function memory() {
  const m = new Map();
  return { getItem: (k) => (m.has(k) ? m.get(k) : null), setItem: (k, v) => m.set(k, String(v)) };
}

test("app banner: Android phones from the 2nd visit, computers from the 3rd, never iPhones", () => {
  const cfg = { playUrl: "https://play.google.com/store/apps/details?id=x", platform: "web" };
  const visits = (device) => {
    const st = memory();
    return [1, 2, 3, 4].map(() => showAppBanner(st, countVisit(st), cfg, device, 0));
  };
  assert.deepEqual(visits("android"), [false, true, true, true]);
  assert.deepEqual(visits("desktop"), [false, false, true, true]);
  assert.deepEqual(visits("ios"), [false, false, false, false]);
  assert.deepEqual(BANNER_FROM_VISIT, { android: 2, desktop: 3 });
  assert.equal(showAppBanner(memory(), 5, { ...cfg, playUrl: "" }, "android"), false, "no listing");
  assert.equal(showAppBanner(memory(), 5, { ...cfg, platform: "android" }, "android"), false, "not inside the app");
});

test("app banner: closing it hides it for 30 days, for good after the 3rd close", () => {
  const cfg = { playUrl: "x", platform: "web" };
  const st = memory();
  const day = 86_400_000;
  let now = 0;
  assert.equal(showAppBanner(st, 5, cfg, "android", now), true);
  for (let close = 1; close <= MAX_DISMISSALS; close++) {
    dismissAppBanner(st, now);
    assert.equal(showAppBanner(st, 5, cfg, "android", now + 29 * day), false, `close ${close}: hidden 29 days later`);
    now += SNOOZE_MS;
    assert.equal(showAppBanner(st, 5, cfg, "android", now), close < MAX_DISMISSALS, `close ${close}: after 30 days`);
  }
  assert.equal(showAppBanner(st, 5, cfg, "android", now + 400 * day), false, "gone for good");
});

test("device kind and the app link: none for iPhones and iPads", () => {
  assert.equal(deviceKind("Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X)"), "ios");
  assert.equal(deviceKind("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Safari/605", 5), "ios", "iPadOS");
  assert.equal(deviceKind("Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Safari/605", 0), "desktop");
  assert.equal(deviceKind("Mozilla/5.0 (Linux; Android 14; Pixel 8) Mobile"), "android");
  assert.equal(deviceKind("Mozilla/5.0 (Windows NT 10.0; Win64; x64)"), "desktop");
  const cfg = { playUrl: "https://play", platform: "web" };
  assert.equal(appLink(cfg, "android"), "https://play");
  assert.equal(appLink(cfg, "desktop"), "https://play");
  assert.equal(appLink(cfg, "ios"), "");
  assert.equal(appLink({ ...cfg, platform: "android" }, "android"), "");
});

test("visit counter survives broken storage", () => {
  const broken = { getItem() { throw new Error("denied"); }, setItem() { throw new Error("denied"); } };
  assert.equal(countVisit(broken), 1);
  assert.equal(showAppBanner(broken, 3, { playUrl: "x", platform: "web" }, "desktop"), true);
  dismissAppBanner(broken); // no throw
  assert.equal(countVisit(undefined), 1);
});

test("live data's age: a country polled every 15 minutes isn't down between two calls", () => {
  assert.deepEqual(ageLimits(undefined), { stale: 120, down: 300 });
  assert.deepEqual(ageLimits(30_000), { stale: 120, down: 300 });
  // An alerts turn can make the delays wait for two.
  const be = ageLimits(15 * 60_000);
  assert.ok(be.stale > 30 * 60 && be.down > 30 * 60 && be.down < 45 * 60);
});
