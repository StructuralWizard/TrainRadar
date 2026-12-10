// Settings the WebView app and the native app (docs/plan-native-android.md)
// both use. The WebView keeps them in localStorage, which the native screens
// can't read; on Android the app also keeps a copy of them in Capacitor
// Preferences (the shared preferences file `CapacitorStorage`), under one key,
// as the same strings. Each app writes the copy when it changes one, and the
// WebView takes the copy's values when it starts and when it comes back to
// the front, so switching apps keeps them. The native side:
// app/android/.../nativeapp/more/SharedSettings.kt.

export const SHARED_SETTINGS_KEY = "web-settings";
/** The localStorage keys copied, with their values as stored. */
export const SHARED_SETTINGS = ["lang", "basemap", "lefty", "train-size", "native-preview"];

/** The copy to write: each setting that has a value, from `get(key)`. */
export function sharedSnapshot(get) {
  const out = {};
  for (const k of SHARED_SETTINGS) {
    const v = get(k);
    if (typeof v === "string") out[k] = v;
  }
  return JSON.stringify(out);
}

/** The stored copy, or null when there is none (or it isn't one). */
export function parseShared(json) {
  let o;
  try {
    o = JSON.parse(json || "null");
  } catch {
    return null;
  }
  if (!o || typeof o !== "object" || Array.isArray(o)) return null;
  const out = {};
  for (const k of SHARED_SETTINGS) if (typeof o[k] === "string" && o[k].length < 20) out[k] = o[k];
  return out;
}

/** What the copy changes here: `[key, value]` for each setting that differs
 * from `get(key)` (a missing value counts as ""). */
export function sharedChanges(shared, get) {
  if (!shared) return [];
  return SHARED_SETTINGS.filter((k) => k in shared && shared[k] !== (get(k) ?? "")).map((k) => [k, shared[k]]);
}
