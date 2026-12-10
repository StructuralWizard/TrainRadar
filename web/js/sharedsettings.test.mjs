import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { SHARED_SETTINGS, parseShared, sharedChanges, sharedSnapshot } from "./sharedsettings.js";
import { makeBackup, parseBackup } from "./backup.js";

test("shared settings: the copy holds the WebView's values as stored", () => {
  const local = { lang: "en", lefty: "1", "train-size": "large", country: "es", basemap: null };
  const json = sharedSnapshot((k) => local[k] ?? null);
  assert.deepEqual(JSON.parse(json), { lang: "en", lefty: "1", "train-size": "large" }, "only the shared ones, only set ones");
  assert.deepEqual(parseShared(json), JSON.parse(json));
  assert.ok(SHARED_SETTINGS.includes("native-preview"));
});

test("shared settings: what the native app changed is applied here", () => {
  const local = { lang: "es", lefty: "", "train-size": "small" };
  const get = (k) => local[k] ?? null;
  const shared = parseShared(JSON.stringify({ lang: "fr", lefty: "", "train-size": "small", "native-preview": "", other: "x" }));
  // "native-preview": "" and a missing value are the same (off).
  assert.deepEqual(sharedChanges(shared, get), [["lang", "fr"]]);
  assert.deepEqual(sharedChanges(parseShared(sharedSnapshot(get)), get), [], "its own copy changes nothing");
  assert.deepEqual(sharedChanges(null, get), []);
  for (const junk of ["", "{", "[1]", "null", '"x"']) assert.equal(parseShared(junk), null, junk);
  assert.deepEqual(parseShared(JSON.stringify({ lang: 5, basemap: "x".repeat(40) })), {}, "not text, or too long: ignored");
});

// The same file the Kotlin tests read (BackupTest): what the web makes is
// what the native app makes from it, byte for byte, and the other way round.
test("backup: the shared fixture is what the web app makes", () => {
  const text = readFileSync(new URL("../../app/android/app/src/test/resources/more/backup-web.json", import.meta.url), "utf8").replace(/\r\n/g, "\n").replace(/\n$/, "");
  const b = JSON.parse(text);
  const parsed = parseBackup(text);
  assert.equal(makeBackup({ favourites: parsed.favourites, trips: parsed.trips, settings: parsed.settings }, new Date(b.exportedAt)), text);
});
