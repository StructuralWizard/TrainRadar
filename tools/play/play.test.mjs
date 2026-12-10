// Run with: node --test tools/play/play.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtempSync, readFileSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { basename, join } from "node:path";
import { parseListings, parseNotes, productionRelease, screenshotFiles } from "./play.mjs";

test("the release notes in the repository parse, every language under 500 characters", () => {
  const md = readFileSync(new URL("../../docs/releases/v3.7.0.md", import.meta.url), "utf8");
  const notes = parseNotes(md.slice(md.indexOf("## Google Play")));
  assert.equal(notes.length, 21);
  assert.deepEqual(notes.slice(0, 2).map((n) => n.language), ["es-ES", "en-GB"]);
  assert.ok(notes.some((n) => n.language === "zh-HK") && notes.some((n) => n.language === "fil"));
  assert.throws(() => parseNotes(`<en-GB>\n${"x".repeat(501)}\n</en-GB>`), /500/);
});

test("the store listings in docs/play-store.md parse: 22 languages within Play's limits", () => {
  const list = parseListings(readFileSync(new URL("../../docs/play-store.md", import.meta.url), "utf8"));
  assert.equal(list.length, 22);
  const en = list.find((l) => l.language === "en-GB");
  assert.ok(en.title.startsWith("TrainRadar"));
  assert.ok(en.fullDescription.length > 1000 && !en.fullDescription.includes("```"));
  assert.ok(list.every((l) => [...l.title].length <= 30 && [...l.shortDescription].length <= 80));
});

test("production releases: staged below 100 %, complete at 100 %", () => {
  assert.deepEqual(productionRelease(30700, 20, [], "3.7.0"), { name: "3.7.0", versionCodes: ["30700"], releaseNotes: [], status: "inProgress", userFraction: 0.2 });
  assert.equal(productionRelease(30700, 100, []).status, "completed");
  assert.throws(() => productionRelease(30700, 0, []), /percent/);
  assert.throws(() => productionRelease(30700, 150, []), /percent/);
});

test("the en-GB listing carries its YouTube video; a bad video link is refused", () => {
  const list = parseListings(readFileSync(new URL("../../docs/play-store.md", import.meta.url), "utf8"));
  assert.match(list.find((l) => l.language === "en-GB").video, /^https:\/\/www\.youtube\.com\/watch\?v=/);
  // A listing without one (Portuguese, Swedish) has none.
  assert.equal(list.find((l) => l.language === "pt-PT").video, undefined);
  const md = "### en-GB\n- **App name**: `A`\n- **Short description**: `B`\n- **Video**: `https://youtube.com/shorts/x`\n- **Full description**:\n```\nC\n```\n";
  assert.throws(() => parseListings(md), /video/);
});

test("screenshots: in number order, PNG or JPEG, 2 to 8, each under 8 MB", () => {
  const dir = mkdtempSync(join(tmpdir(), "shots-"));
  for (const f of ["10.png", "2.jpg", "1.png"]) writeFileSync(join(dir, f), "x");
  assert.deepEqual(screenshotFiles(dir).map((f) => [basename(f.path), f.type]), [["1.png", "image/png"], ["2.jpg", "image/jpeg"], ["10.png", "image/png"]]);
  assert.throws(() => screenshotFiles(dir, () => 9e6), /8 MB/);
  writeFileSync(join(dir, "3.gif"), "x");
  assert.throws(() => screenshotFiles(dir), /PNG or JPEG/);
  const one = mkdtempSync(join(tmpdir(), "shots-"));
  writeFileSync(join(one, "1.png"), "x");
  assert.throws(() => screenshotFiles(one), /2 to 8/);
});
