// "Get the Android app" banner (phase C2, then docs/play-store.md "Web to
// app"): on the web only, with a Play listing, never on iPhones and iPads
// (there's no iOS app). Android phones see it from the 2nd visit, computers
// (where it says "on your Android phone") from the 3rd. Closing it hides it
// for 30 days; after the 3rd close it stays hidden. The visit count and the
// closes live in this browser's localStorage only: no cookies, nothing sent
// anywhere. Every storage access is guarded (private mode, blocked storage).

export const BANNER_FROM_VISIT = { android: 2, desktop: 3 };
export const SNOOZE_MS = 30 * 86_400_000;
export const MAX_DISMISSALS = 3;
const VISITS = "visits";
const DISMISSED = "appBannerDismissed"; // "1" (before snoozes): for good
const DISMISSED_AT = "appBannerDismissedAt";
const DISMISSALS = "appBannerDismissals";

function get(storage, k) {
  try {
    return storage?.getItem(k) ?? null;
  } catch {
    return null;
  }
}

function set(storage, k, v) {
  try {
    storage?.setItem(k, v);
  } catch {
    /* storage unavailable: the banner just may show again */
  }
}

/** "ios", "android" or "desktop", from the browser's user agent. iPadOS
 * reports itself as a Mac: a Mac with a touch screen is an iPad. */
export function deviceKind(ua = "", touchPoints = 0) {
  if (/iPhone|iPad|iPod/i.test(ua)) return "ios";
  if (/Macintosh/i.test(ua) && touchPoints > 1) return "ios";
  if (/Android/i.test(ua)) return "android";
  return "desktop";
}

/** The Play link to show on this device, or "" (inside the app, no listing
 * yet, or an iPhone/iPad, where the Android app is no use). */
export function appLink({ playUrl, platform }, device) {
  return playUrl && platform === "web" && device !== "ios" ? playUrl : "";
}

/** Count this visit; returns the visit number (1 for the first). */
export function countVisit(storage) {
  const n = (Number.parseInt(get(storage, VISITS) || "0", 10) || 0) + 1;
  set(storage, VISITS, String(n));
  return n;
}

/** Show the app banner on this visit? */
export function showAppBanner(storage, visit, cfg, device = "desktop", now = Date.now()) {
  if (!appLink(cfg, device)) return false;
  if (visit < (BANNER_FROM_VISIT[device] ?? BANNER_FROM_VISIT.desktop)) return false;
  if (get(storage, DISMISSED) === "1") return false;
  const closes = Number.parseInt(get(storage, DISMISSALS) || "0", 10) || 0;
  if (closes >= MAX_DISMISSALS) return false;
  const at = get(storage, DISMISSED_AT);
  return at === null || now - Number(at) >= SNOOZE_MS;
}

/** The banner was closed: hide it for 30 days (for good after the 3rd). */
export function dismissAppBanner(storage, now = Date.now()) {
  const closes = (Number.parseInt(get(storage, DISMISSALS) || "0", 10) || 0) + 1;
  set(storage, DISMISSALS, String(closes));
  set(storage, DISMISSED_AT, String(now));
}
