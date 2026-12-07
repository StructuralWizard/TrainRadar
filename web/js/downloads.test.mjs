// Run with: node --test web/js/downloads.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { canDownload, deletePack, downloadPack, newerPack, onMobileData, packBase, packBytes, packFiles, packStale, packStamp, packUntil, readDownloads, sizeText } from "./downloads.js";

const MANIFEST = {
  generated_at: 1796609946,
  window_start: "2026-12-06",
  window_days: 8,
  stations: { file: "stations.aa.bin.gz", bytes: 96_694 },
  network: { file: "rail.bb.bin.gz", bytes: 300_000 },
  regions: [
    { code: "uk", file: "tt-uk.cc.bin.gz", bytes: 6_615_705, geometry: { file: "geo-uk.dd.bin.gz", bytes: 1_200_000 } },
    { code: "ni", file: "tt-ni.ee.bin.gz", bytes: 38_925 },
  ],
};

test("a country's address, files, size and last day", () => {
  assert.equal(packBase("data/uk/", "uk", "es"), "data/");
  assert.equal(packBase("data/uk/", "uk", "fr"), "data/fr/");
  assert.equal(packBase("data/", "es", "uk"), "data/uk/");
  assert.equal(packBase("https://mytrainradar.com/data/ie", "ie", "ie"), "https://mytrainradar.com/data/ie/");
  assert.deepEqual(packFiles(MANIFEST).map((f) => f.file), ["stations.aa.bin.gz", "rail.bb.bin.gz", "tt-uk.cc.bin.gz", "geo-uk.dd.bin.gz", "tt-ni.ee.bin.gz"]);
  assert.equal(packBytes(MANIFEST), 8_251_324);
  assert.equal(sizeText(8_251_324), "8.3 MB");
  assert.equal(sizeText(38_925), "39 kB");
  assert.equal(packUntil(MANIFEST), "2026-12-13");
  assert.equal(packUntil({}), "");
  assert.equal(packStale("2026-12-13", Date.UTC(2026, 11, 13, 23)), false);
  assert.equal(packStale("2026-12-13", Date.UTC(2026, 11, 14, 1)), true);
  assert.equal(packStamp(MANIFEST), "2026-12-06:1796609946");
});

test("the saved list is read with care; one country without Pro", () => {
  assert.deepEqual(readDownloads("nonsense"), {});
  const list = readDownloads(JSON.stringify({ uk: { at: 5, bytes: 9, until: "2026-12-13", stamp: "s" }, "<x>": {}, es: null }));
  assert.deepEqual(list, { uk: { at: 5, bytes: 9, until: "2026-12-13", stamp: "s" } });
  assert.equal(canDownload(list, "uk", false), true, "again, the one it has");
  assert.equal(canDownload(list, "es", false), false);
  assert.equal(canDownload(list, "es", true), true);
  assert.equal(canDownload({}, "es", false), true);
  assert.equal(onMobileData({ connection: { type: "cellular" } }), true);
  assert.equal(onMobileData({ connection: { type: "wifi", saveData: true } }), true);
  assert.equal(onMobileData({ connection: { type: "wifi" } }), false);
  assert.equal(onMobileData({}), false, "not known: not held back");
});

// A Cache API and a site, in memory.
function world() {
  const store = new Map();
  const cache = {
    match: async (url) => store.get(typeof url === "string" ? url : url.url) || undefined,
    put: async (url, r) => void store.set(url, r),
    keys: async () => [...store.keys()].map((url) => ({ url })),
    delete: async (req) => store.delete(req.url),
  };
  globalThis.caches = { open: async () => cache };
  globalThis.location = { href: "https://app.example/", origin: "https://app.example" };
  const site = new Map([["https://site.example/data/uk/manifest.json", JSON.stringify(MANIFEST)], ...packFiles(MANIFEST).map((f) => [`https://site.example/data/uk/${f.file}`, "x"])]);
  const asked = [];
  const fetchFn = async (url) => {
    asked.push(url);
    return site.has(url) ? new Response(site.get(url)) : new Response("", { status: 404 });
  };
  return { store, site, asked, fetchFn };
}

test("a download keeps every file and the manifest; the next one fetches only what changed; delete removes them", async () => {
  const w = world();
  const base = "https://site.example/data/uk/";
  const seen = [];
  const got = await downloadPack(base, { fetchFn: w.fetchFn, onProgress: (d, t) => seen.push([d, t]) });
  assert.deepEqual(got, { bytes: 8_251_324, until: "2026-12-13", stamp: "2026-12-06:1796609946" });
  assert.equal(w.store.size, 6);
  assert.deepEqual(seen.at(-1), [8_251_324, 8_251_324]);
  // The site publishes new timetables for Great Britain: one file changes.
  const next = { ...MANIFEST, generated_at: 1796700000, regions: [{ ...MANIFEST.regions[0], file: "tt-uk.ff.bin.gz" }, MANIFEST.regions[1]] };
  w.site.set(`${base}manifest.json`, JSON.stringify(next));
  w.site.set(`${base}tt-uk.ff.bin.gz`, "y");
  assert.equal(await newerPack(base, got.stamp, w.fetchFn), "2026-12-06:1796700000");
  w.asked.length = 0;
  await downloadPack(base, { fetchFn: w.fetchFn });
  assert.deepEqual(w.asked, [`${base}manifest.json`, `${base}tt-uk.ff.bin.gz`]);
  assert.ok(!w.store.has(`${base}tt-uk.cc.bin.gz`), "the old timetable is dropped");
  assert.equal(w.store.size, 6);
  // Spain's files sit beside the other countries' folders: untouched.
  w.store.set("https://site.example/data/manifest.json", new Response("{}"));
  assert.equal(await deletePack(base), 6);
  assert.equal(w.store.size, 1);
  // A failed file stops the download and leaves no manifest behind.
  w.site.delete(`${base}tt-ni.ee.bin.gz`);
  await assert.rejects(downloadPack(base, { fetchFn: w.fetchFn }), /404/);
  assert.ok(!w.store.has(`${base}manifest.json`));
});
