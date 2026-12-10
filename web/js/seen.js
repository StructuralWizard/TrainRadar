// The notices marked as read (main.js noticesSeen): kept in this WebView's
// localStorage and, on Android, mirrored into the app's shared preferences
// (Capacitor Preferences), where the native app (nativeapp/notices) reads
// and writes the same key, so a notice read in one app is read in the other.

/** The key, per country. */
export const seenKey = (country) => `trainradar.noticesSeen.${country}`;

/**
 * What to do with the two copies at start and on resume: every change is
 * written to both, so the shared one is the newest; before this mirror
 * existed only the local one had it. `adopt`: the local copy becomes this;
 * `mirror`: the shared copy becomes this; nothing when they agree.
 */
export function reconcileSeen(local, shared) {
  if (shared === null || shared === undefined) return local ? { mirror: local } : {};
  return shared === local ? {} : { adopt: shared };
}
