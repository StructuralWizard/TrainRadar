// Downloads (docs/uk-multimodal/PLAN.md, M5): a country's timetables and
// stations kept whole on the device, so the app opens and plans journeys
// there without a connection (by timetable: no live data offline).
//
// The files are the ones the app loads anyway (js/data.js): the manifest,
// the stations, each region's timetable and track. Opening a country keeps
// what was looked at; a download keeps all of it and renews it when the
// site publishes new timetables. They go where the app already reads them
// from: the Cache API ("trainradar-data-v1" for files from another origin,
// as in the Android app; the service worker's "data-v1" for the website's
// own). Nothing here is sent anywhere: these are plain downloads.

const FAR_CACHE = "trainradar-data-v1";
const SW_CACHE = "data-v1";
/** The list of what was downloaded on purpose, in the app's store. */
export const DOWNLOADS_KEY = "downloads";
export const WIFI_KEY = "downloads-wifi";
/** Countries kept without Pro (the plan's suggestion: one; more with Pro). */
export const FREE_PACKS = 1;

const slash = (s) => s.replace(/\/?$/, "/");
/** A country's data address from the one in use: `base` is `country`'s
 * (Spain's is the root; the others are a folder in it). */
export function packBase(base, country, code) {
  const root = country === "es" ? slash(base) : slash(base).replace(new RegExp(`${country}/$`), "");
  return code === "es" ? root : `${root}${code}/`;
}

/** A manifest's files: [{ file, bytes }] (stations, network, each region's
 * timetable and track). */
export function packFiles(manifest) {
  const out = [];
  const add = (f) => f?.file && out.push({ file: f.file, bytes: Number(f.bytes) || 0 });
  add(manifest?.stations);
  add(manifest?.network);
  for (const r of manifest?.regions || []) {
    add(r);
    add(r.geometry);
  }
  return out;
}
export const packBytes = (manifest) => packFiles(manifest).reduce((a, f) => a + f.bytes, 0);

/** The last day the timetables cover (YYYY-MM-DD), or "". */
export function packUntil(manifest) {
  const start = Date.parse(`${manifest?.window_start}T00:00:00Z`);
  const days = Number(manifest?.window_days);
  if (!Number.isFinite(start) || !(days > 0)) return "";
  return new Date(start + (days - 1) * 86_400_000).toISOString().slice(0, 10);
}
/** Past its dates: nothing in it runs today any more. */
export const packStale = (until, now = Date.now()) => !!until && new Date(now).toISOString().slice(0, 10) > until;

/** "8.4 MB", "640 kB". */
export function sizeText(bytes) {
  if (!(bytes > 0)) return "0 kB";
  return bytes >= 1e6 ? `${(bytes / 1e6).toFixed(1)} MB` : `${Math.max(1, Math.round(bytes / 1e3))} kB`;
}

/** The saved list: { code: { at, bytes, until, stamp } }. */
export function readDownloads(text) {
  try {
    const o = JSON.parse(text || "{}");
    const out = {};
    for (const [k, v] of Object.entries(o && typeof o === "object" ? o : {})) {
      if (/^[a-z]{2}$/.test(k) && v && typeof v === "object") out[k] = { at: Number(v.at) || 0, bytes: Number(v.bytes) || 0, until: String(v.until || "").slice(0, 10), stamp: String(v.stamp || "").slice(0, 40) };
    }
    return out;
  } catch {
    return {};
  }
}
/** What tells one build of a country's data from the next. */
export const packStamp = (manifest) => `${manifest?.window_start || ""}:${manifest?.generated_at || 0}`;

/** May another country be downloaded? (`list`: the saved ones.) */
export const canDownload = (list, code, pro) => pro || code in list || Object.keys(list).length < FREE_PACKS;

/** On mobile data (or with data saving on), as far as the browser says. */
export function onMobileData(nav = typeof navigator !== "undefined" ? navigator : null) {
  const c = nav?.connection;
  return !!c && (c.type === "cellular" || c.saveData === true);
}

const cacheFor = (url) => {
  const far = new URL(url, location.href).origin !== location.origin;
  return caches.open(far ? FAR_CACHE : SW_CACHE);
};
const abs = (url) => new URL(url, location.href).href;

/**
 * Download all of a country's files into the cache: the manifest last, so
 * a download cut short leaves the old one working. `onProgress(done,
 * total)` in bytes. → { bytes, until, stamp } (throws when the network
 * fails; what was fetched stays, and the next try skips it).
 */
export async function downloadPack(base, { onProgress = null, fetchFn = fetch } = {}) {
  const murl = abs(`${base}manifest.json`);
  const mr = await fetchFn(murl, { cache: "no-cache" });
  if (!mr.ok) throw new Error(`HTTP ${mr.status}`);
  const manifestCopy = mr.clone();
  const manifest = await mr.json();
  const files = packFiles(manifest);
  const total = files.reduce((a, f) => a + f.bytes, 0);
  const c = await cacheFor(murl);
  let done = 0;
  for (const f of files) {
    const url = abs(base + f.file);
    if (!(await c.match(url))) {
      const r = await fetchFn(url);
      if (!r.ok) throw new Error(`HTTP ${r.status}`);
      await c.put(url, r);
    }
    done += f.bytes;
    onProgress?.(done, total);
  }
  await c.put(murl, manifestCopy);
  // The files of the build before, which the new manifest doesn't name.
  const named = new Set([murl, ...files.map((f) => abs(base + f.file))]);
  const root = abs(base);
  for (const req of await c.keys()) {
    if (req.url.startsWith(root) && !req.url.slice(root.length).includes("/") && !named.has(req.url)) await c.delete(req);
  }
  return { bytes: total, until: packUntil(manifest), stamp: packStamp(manifest) };
}

/** Delete a country's files from the device: how many went. */
export async function deletePack(base) {
  const root = abs(base);
  const c = await cacheFor(root);
  let n = 0;
  for (const req of await c.keys()) {
    if (req.url.startsWith(root) && !req.url.slice(root.length).includes("/")) {
      await c.delete(req);
      n++;
    }
  }
  return n;
}

/** A downloaded country's newer build, if the site has one: its stamp, or
 * "" (the same, or no network). */
export async function newerPack(base, stamp, fetchFn = fetch) {
  try {
    const r = await fetchFn(abs(`${base}manifest.json`), { cache: "no-cache", signal: AbortSignal.timeout(10_000) });
    if (!r.ok) return "";
    const s = packStamp(await r.json());
    return s !== stamp ? s : "";
  } catch {
    return "";
  }
}
