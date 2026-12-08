// The Android app's native side (Capacitor, app/), used only when present:
// on the web every function falls back to the browser. Plugins are reached
// through the bridge Capacitor injects (window.Capacitor.Plugins), so the
// web code needs no bundler.

function cap() {
  return typeof window !== "undefined" ? window.Capacitor : undefined;
}

export function isNative() {
  return !!cap()?.isNativePlatform?.();
}

function plugin(name) {
  return isNative() ? cap().Plugins?.[name] : undefined;
}

/** Key–value storage: Android's shared preferences (included in Android's
 * backup), else this browser's localStorage. */
export const prefs = {
  async get(key) {
    const p = plugin("Preferences");
    if (p) return (await p.get({ key })).value ?? null;
    try {
      return localStorage.getItem(key);
    } catch {
      return null;
    }
  },
  async set(key, value) {
    const p = plugin("Preferences");
    if (p) return p.set({ key, value });
    try {
      localStorage.setItem(key, value);
    } catch {
      // private mode: not remembered
    }
  },
  /** Delete everything this app stored (favourites, settings, caches). */
  async clear() {
    const p = plugin("Preferences");
    if (p) await p.clear();
    try {
      localStorage.clear();
    } catch {
      // nothing stored
    }
  },
};

/** Save a text file the user chose to export: the Android share sheet
 * (Drive, e-mail, Files…) or a download in the browser. */
export async function exportFile(name, text, type = "application/json") {
  const fs = plugin("Filesystem");
  const sh = plugin("Share");
  if (fs && sh) {
    const r = await fs.writeFile({ path: name, data: text, directory: "CACHE", encoding: "utf8" });
    await sh.share({ title: name, files: [r.uri], dialogTitle: name });
    return;
  }
  const url = URL.createObjectURL(new Blob([text], { type }));
  const a = Object.assign(document.createElement("a"), { href: url, download: name });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}

/** Save or share a binary file (an image): the share sheet in the app, a
 * download in the browser. */
export async function exportBlob(name, blob) {
  const fs = plugin("Filesystem");
  const sh = plugin("Share");
  if (fs && sh) {
    const data = await new Promise((resolve, reject) => {
      const r = new FileReader();
      r.onload = () => resolve(String(r.result).split(",")[1]);
      r.onerror = () => reject(r.error);
      r.readAsDataURL(blob);
    });
    const w = await fs.writeFile({ path: name, data, directory: "CACHE" });
    await sh.share({ title: name, files: [w.uri], dialogTitle: name });
    return;
  }
  const url = URL.createObjectURL(blob);
  const a = Object.assign(document.createElement("a"), { href: url, download: name });
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}

/** Copy text to the clipboard; false when that isn't possible. */
export async function copyText(text) {
  try {
    await navigator.clipboard.writeText(text);
    return true;
  } catch {
    return false;
  }
}

/** Run `handler` when the app comes back to the foreground. */
export function onResume(handler) {
  plugin("App")?.addListener("resume", handler);
}

/** Android back button: `handler()` returns true when it closed something;
 * otherwise the app goes to the background, like other apps. */
export function onBackButton(handler) {
  const app = plugin("App");
  if (!app) return;
  app.addListener("backButton", () => {
    if (!handler()) app.minimizeApp();
  });
}

/** Links that open the app (trainradar://…), at launch and while running. */
export async function onAppLink(handler) {
  const app = plugin("App");
  if (!app) return;
  app.addListener("appUrlOpen", (e) => handler(e.url));
  const launch = await app.getLaunchUrl().catch(() => null);
  if (launch?.url) handler(launch.url);
}

/** Share sheet (Android, or the browser's when it has one). False when
 * sharing isn't available or the user cancelled. */
export async function share({ title, text, url }) {
  const p = plugin("Share");
  try {
    if (p) {
      await p.share({ title, text, url, dialogTitle: title });
      return true;
    }
    if (typeof navigator !== "undefined" && navigator.share) {
      await navigator.share({ title, text, url });
      return true;
    }
  } catch {
    // cancelled
  }
  return false;
}

/** A light tick (a sheet snapping into place): Android app only. */
export function haptic() {
  plugin("Haptics")?.impact({ style: "LIGHT" }).catch?.(() => {});
}

export function canShare() {
  return !!plugin("Share") || (typeof navigator !== "undefined" && !!navigator.share);
}

/** Android status bar in the app's colours. */
export function styleStatusBar() {
  const p = plugin("StatusBar");
  p?.setStyle?.({ style: "LIGHT" }).catch(() => {});
}

/**
 * What a link asks to open: `trainradar://train/03020`,
 * `trainradar://station/18000`, or the web's `?train=` / `?station=`.
 * Returns `{type: "train", number}`, `{type: "station", id}` or null.
 */
export function parseLink(href) {
  let u;
  try {
    u = new URL(href);
  } catch {
    return null;
  }
  const ok = (s) => (/^[A-Za-z0-9._-]{1,40}$/.test(s || "") ? s : null);
  // Station ids: some countries' have colons (Germany's "de:11000:900003201").
  const okStation = (s) => (/^[A-Za-z0-9._:-]{1,60}$/.test(s || "") ? s : null);
  const okCountry = (s) => (/^[a-z]{2}$/.test(s || "") ? s : null);
  const okIndex = (s) => (/^\d{1,2}$/.test(s || "") ? Number(s) : null);
  if (u.protocol === "trainradar:") {
    // trainradar://train/03020 → host "train", path "/03020"; with the
    // country (home-screen shortcuts): trainradar://station/de/<id>.
    const parts = [u.host, ...u.pathname.split("/")].filter(Boolean).map((x) => decodeURIComponent(x));
    const [kind, a, b] = parts;
    const country = b !== undefined ? okCountry(a) : null;
    if (b !== undefined && !country) return null;
    const id = b !== undefined ? b : a;
    const where = country ? { country } : {};
    if (kind === "train" && ok(id)) return { type: "train", number: id, ...where };
    if (kind === "station" && okStation(id)) return { type: "station", id, ...where };
    if (kind === "commute" && okIndex(id) !== null) return { type: "commute", index: okIndex(id), ...where };
    // A saved bus stop or route: "<id>@<lon>,<lat>" (js/buses.js busLinkId).
    if (kind === "busstop" || kind === "busroute") {
      const at = parseBusLinkId(id, kind === "busstop" ? /^[A-Za-z0-9_-]{1,40}$/ : /^[A-Za-z0-9 ._-]{1,12}$/);
      return at ? { type: kind, ...at, ...where } : null;
    }
    return null;
  }
  const country = okCountry(u.searchParams.get("country"));
  const where = country ? { country } : {};
  const train = ok(u.searchParams.get("train"));
  if (train) return { type: "train", number: train, ...where };
  const station = okStation(u.searchParams.get("station"));
  if (station) return { type: "station", id: station, ...where };
  const commute = okIndex(u.searchParams.get("commute"));
  if (commute !== null) return { type: "commute", index: commute, ...where };
  for (const kind of ["busstop", "busroute"]) {
    const at = parseBusLinkId(u.searchParams.get(kind), kind === "busstop" ? /^[A-Za-z0-9_-]{1,40}$/ : /^[A-Za-z0-9 ._-]{1,12}$/);
    if (at) return { type: kind, ...at, ...where };
  }
  return null;
}

/** A saved stop or route in a link (home-screen shortcuts, widgets):
 * "<id>@<lon>,<lat>", the place to five decimals. */
export const busLinkId = (id, lon, lat) => `${id}@${lon.toFixed(5)},${lat.toFixed(5)}`;
export function parseBusLinkId(text, idPattern = /^[A-Za-z0-9 ._-]{1,40}$/) {
  const m = /^([^@]+)@(-?\d{1,3}(?:\.\d{1,6})?),(-?\d{1,2}(?:\.\d{1,6})?)$/.exec(text || "");
  if (!m || !idPattern.test(m[1])) return null;
  const [lon, lat] = [Number(m[2]), Number(m[3])];
  return Math.abs(lon) <= 180 && Math.abs(lat) <= 90 ? { id: m[1], lon, lat } : null;
}

/** The app link a home-screen shortcut opens: `trainradar://<kind>/<country>/<id>`. */
export const shortcutLink = (kind, country, id) => `trainradar://${kind}/${country}/${encodeURIComponent(id)}`;

/** The app's own native plugin (app/android/…/TrainRadarPlugin.java):
 * background delay alerts, notifications and the widget. No-ops on the web. */
export const appNative = {
  available: () => !!plugin("TrainRadar"),
  /** A Play Integrity token bound to `nonce` (travellers' reports), or null. */
  async integrityToken(nonce) {
    const p = plugin("TrainRadar");
    if (!p?.integrityToken) return null;
    return (await p.integrityToken({ nonce }).catch(() => null))?.token || null;
  },
  async setAlerts(enabled, lang) {
    await plugin("TrainRadar")?.setAlerts({ enabled, lang });
  },
  async requestNotifications() {
    const p = plugin("TrainRadar");
    if (!p) return false;
    return !!(await p.requestNotifications()).granted;
  },
  /** The phone's location switched on, asking with the system's dialog when
   * it is off (Android): {on, asked}. On the web, or with an app that can't
   * ask: {on: true} (the browser's own prompt does the rest). */
  async ensureLocation() {
    const p = plugin("TrainRadar");
    if (!p?.ensureLocation) return { on: true, asked: false };
    const r = await p.ensureLocation().catch(() => null);
    return r ? { on: r.on !== false, asked: !!r.asked } : { on: true, asked: false };
  },
  /** A journey under way (Android): the service that says "get off" before
   * each stop (TripService.java). → {started, reason}; on the web, or with
   * an older app, {started: false, reason: "none"}. */
  async startTrip(trip) {
    const p = plugin("TrainRadar");
    if (!p?.startTrip) return { started: false, reason: "none" };
    const r = await p.startTrip({ trip: JSON.stringify(trip) }).catch(() => null);
    return { started: !!r?.started, reason: r?.reason || "" };
  },
  /** The native app's first screen (docs/plan-native-android.md, step N0):
   * Google's map with the live trains. `live`: the feeds' base (the live
   * bucket, or "rt/" for a test build's bundled feeds); `status`: whether it
   * has status.json. → true when it opened. */
  async openNativeMap(live, status, lang) {
    const p = plugin("TrainRadar");
    if (!p?.openNativeMap) return false;
    return p.openNativeMap({ live, status, lang }).then(
      () => true,
      () => false,
    );
  },
  async stopTrip() {
    await plugin("TrainRadar")?.stopTrip?.().catch(() => {});
  },
  async notify(trainNo, title, body) {
    await plugin("TrainRadar")?.notify({ trainNo, title, body });
  },
  async refreshWidget() {
    await plugin("TrainRadar")?.refreshWidget();
  },
  /** An icon on the home screen that opens `url` (TrainRadar Pro). Resolves
   * {pinned}: false when the launcher can't take one. */
  async pinShortcut({ id, label, url, kind }) {
    const p = plugin("TrainRadar");
    if (!p?.pinShortcut) return false;
    return !!(await p.pinShortcut({ id, label, url, kind })).pinned;
  },
  /** The phone's country (SIM, network, else the language's region), for
   * the first map: a lower-case code, or "" (also on the web, or when the
   * plugin doesn't answer within `ms`). */
  async deviceCountry(ms = 800) {
    const p = plugin("TrainRadar");
    if (!p?.deviceCountry) return "";
    try {
      const r = await Promise.race([p.deviceCountry(), new Promise((ok) => setTimeout(() => ok(null), ms))]);
      return /^[a-z]{2}$/.test(r?.country || "") ? r.country : "";
    } catch {
      return "";
    }
  },
  /** The app icon's long-press menu: up to four favourites (Pro), [] to clear. */
  /** Ids of the home-screen icons pinned now, or null if unknown. */
  async pinnedShortcuts() {
    const p = plugin("TrainRadar");
    if (!p?.pinnedShortcuts) return null;
    return (await p.pinnedShortcuts().catch(() => null))?.ids ?? null;
  },
  async setShortcuts(items) {
    await plugin("TrainRadar")?.setShortcuts?.({ items });
  },
};
