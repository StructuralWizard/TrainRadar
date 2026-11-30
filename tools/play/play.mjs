#!/usr/bin/env node
// Google Play publishing (approved by the maintainer on 2026-11-29), run only
// from .github/workflows/play.yml, which the maintainer starts by hand:
//
//   node tools/play/play.mjs upload  <signed.aab> <notes.txt>   → internal testing
//   node tools/play/play.mjs promote <versionCode> <percent>    → production, staged
//   node tools/play/play.mjs closed <versionCode> [track]       → closed testing ("alpha")
//   node tools/play/play.mjs listings <docs/play-store.md> [store-assets]
//                                                               → store listings, all languages; the
//                                                                 phone screenshots of any language
//                                                                 with store-assets/<lang>/phone/
//   node tools/play/play.mjs check                              → what the account may do (changes nothing)
//
// Each command is one Play "edit", committed at the end or not at all. The
// service account key comes from GOOGLE_PLAY_SERVICE_ACCOUNT_JSON (never
// printed); DRY_RUN=1 prints what would be sent (without the key) and calls
// nothing. Production only ever comes from "promote", never from "upload".

import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { extname, join } from "node:path";

export const PACKAGE = "com.metranos.trainradar";
const API = `https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${PACKAGE}`;
const UPLOAD = `https://androidpublisher.googleapis.com/upload/androidpublisher/v3/applications/${PACKAGE}`;
const SCOPE = "https://www.googleapis.com/auth/androidpublisher";
/** Read-only Cloud Storage, only for `check`'s test of Play's report bucket. */
const STORAGE_SCOPE = "https://www.googleapis.com/auth/devstorage.read_only";
/** Play's limits: release notes per language; listing fields. */
export const LIMITS = { notes: 500, title: 30, short: 80, full: 4000 };

// ---- Parsing what's in the repository (tested) ----

/** "What's new" per language from a release's Play section ("<es-ES>\n…\n</es-ES>"). */
export function parseNotes(text) {
  const out = [];
  for (const m of text.matchAll(/<([A-Za-z]{2,3}(?:-[A-Za-z0-9]+)?)>\n([\s\S]*?)\n<\/\1>/g)) {
    const t = m[2].trim();
    if (t.length > LIMITS.notes) throw new Error(`release notes for ${m[1]}: ${t.length} characters (Play allows ${LIMITS.notes})`);
    out.push({ language: m[1], text: t });
  }
  if (!out.length) throw new Error("no release notes found");
  return out;
}

/** The store listings in docs/play-store.md: each "### <lang>" section with
 * its app name, short description and the full description's code block. */
export function parseListings(md) {
  const out = [];
  const sections = md.split(/^### /m).slice(1);
  for (const sec of sections) {
    const language = sec.slice(0, sec.indexOf("\n")).trim();
    const title = sec.match(/\*\*App name\*\*[^`]*`([^`]+)`/)?.[1];
    const short = sec.match(/\*\*Short description\*\*[^`]*`([^`]+)`/)?.[1];
    const full = sec.match(/\*\*Full description\*\*[\s\S]*?```\n([\s\S]*?)\n```/)?.[1];
    const video = sec.match(/\*\*Video\*\*[^`]*`([^`]+)`/)?.[1];
    if (!title || !short || !full) continue; // not a listing ("Graphics", …)
    for (const [k, v] of [["title", title], ["short", short], ["full", full]]) {
      if ([...v].length > LIMITS[k]) throw new Error(`${language} ${k}: ${[...v].length} characters (Play allows ${LIMITS[k]})`);
    }
    if (video && !/^https:\/\/www\.youtube\.com\/watch\?v=[\w-]{11}$/.test(video)) throw new Error(`${language} video: give it as https://www.youtube.com/watch?v=<id>`);
    out.push({ language, title, shortDescription: short, fullDescription: full, ...(video ? { video } : {}) });
  }
  if (!out.length) throw new Error("no listings found");
  return out;
}

/** Play's phone screenshots: 2 to 8 PNG or JPEG files, up to 8 MB each. */
export const SHOTS = { min: 2, max: 8, bytes: 8 * 1024 * 1024 };
const IMAGE_TYPES = { ".png": "image/png", ".jpg": "image/jpeg", ".jpeg": "image/jpeg" };

/** The phone screenshots in a folder, in the order of the numbers in their
 * names (1.png, 2.png, … 10.png), checked against Play's limits. */
export function screenshotFiles(dir, sizeOf = (f) => statSync(f).size) {
  const files = readdirSync(dir)
    .filter((f) => !f.startsWith("."))
    .sort((a, b) => (parseInt(a, 10) || 0) - (parseInt(b, 10) || 0) || a.localeCompare(b));
  for (const f of files) {
    if (!IMAGE_TYPES[extname(f).toLowerCase()]) throw new Error(`${dir}/${f}: Play takes PNG or JPEG screenshots`);
    if (sizeOf(join(dir, f)) > SHOTS.bytes) throw new Error(`${dir}/${f}: over 8 MB`);
  }
  if (files.length < SHOTS.min || files.length > SHOTS.max) throw new Error(`${dir}: ${files.length} screenshots (Play takes ${SHOTS.min} to ${SHOTS.max})`);
  return files.map((f) => ({ path: join(dir, f), type: IMAGE_TYPES[extname(f).toLowerCase()] }));
}

/** A production release at `percent` % (100 = everyone). */
export function productionRelease(versionCode, percent, releaseNotes, name) {
  const p = Number(percent);
  if (!(p > 0 && p <= 100)) throw new Error(`rollout percent must be in (0, 100]: ${percent}`);
  const r = { name, versionCodes: [String(versionCode)], releaseNotes };
  return p === 100 ? { ...r, status: "completed" } : { ...r, status: "inProgress", userFraction: p / 100 };
}

// ---- Google Play's API ----

const b64url = (bytes) => Buffer.from(bytes).toString("base64").replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");

async function accessToken(saJson, scope = SCOPE) {
  const sa = JSON.parse(saJson);
  const pem = sa.private_key.replace(/-----[^-]+-----/g, "").replace(/\s+/g, "");
  const key = await crypto.subtle.importKey("pkcs8", Buffer.from(pem, "base64"), { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
  const iat = Math.floor(Date.now() / 1000);
  const unsigned = `${b64url(Buffer.from(JSON.stringify({ alg: "RS256", typ: "JWT" })))}.${b64url(
    Buffer.from(JSON.stringify({ iss: sa.client_email, scope, aud: "https://oauth2.googleapis.com/token", iat, exp: iat + 3000 })),
  )}`;
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", key, Buffer.from(unsigned));
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: `${unsigned}.${b64url(new Uint8Array(sig))}` }),
  });
  const j = await r.json().catch(() => ({}));
  if (!r.ok || !j.access_token) throw new Error(`Google token: HTTP ${r.status}`);
  return j.access_token;
}

class Edit {
  constructor(dry) {
    this.dry = dry;
  }
  async open() {
    if (this.dry) return (this.id = "dry-run");
    this.token = await accessToken(process.env.GOOGLE_PLAY_SERVICE_ACCOUNT_JSON || "");
    this.id = (await this.call("POST", `${API}/edits`, {})).id;
  }
  async call(method, url, body, raw, type = "application/octet-stream") {
    if (this.dry) {
      console.log(method, url.replace(API, "…"), raw ? `<${raw.length} bytes>` : JSON.stringify(body ?? null, null, 1).slice(0, 2000));
      return {};
    }
    const r = await fetch(url, {
      method,
      headers: { Authorization: `Bearer ${this.token}`, "Content-Type": raw ? type : "application/json" },
      body: raw ?? (body === undefined ? undefined : JSON.stringify(body)),
    });
    const j = await r.json().catch(() => ({}));
    if (!r.ok) throw new Error(`${method} ${url.replace(API, "").replace(UPLOAD, "")}: HTTP ${r.status} ${j.error?.message || ""}`.trim());
    return j;
  }
  path(p) {
    return `${API}/edits/${this.id}${p}`;
  }
  commit() {
    return this.call("POST", this.path(":commit"));
  }
}

async function upload(aabPath, notesPath, dry) {
  const notes = parseNotes(readFileSync(notesPath, "utf8"));
  const e = new Edit(dry);
  await e.open();
  const bundle = await e.call("POST", `${UPLOAD}/edits/${e.id}/bundles?uploadType=media`, undefined, readFileSync(aabPath));
  const versionCode = bundle.versionCode ?? "(from the bundle)";
  await e.call("PUT", e.path("/tracks/internal"), {
    track: "internal",
    releases: [{ name: process.env.RELEASE_NAME || undefined, versionCodes: [String(versionCode)], status: "completed", releaseNotes: notes }],
  });
  await e.commit();
  console.log(`Uploaded versionCode ${versionCode} to internal testing, with notes in ${notes.length} languages.`);
  return versionCode;
}

async function promote(versionCode, percent, dry) {
  const e = new Edit(dry);
  await e.open();
  // The notes come from the internal release of the same versionCode.
  const internal = await e.call("GET", e.path("/tracks/internal"));
  const rel = (internal.releases || []).find((r) => (r.versionCodes || []).includes(String(versionCode)));
  if (!rel && !dry) throw new Error(`versionCode ${versionCode} isn't on internal testing: upload it first`);
  await e.call("PUT", e.path("/tracks/production"), { track: "production", releases: [productionRelease(versionCode, percent, rel?.releaseNotes || [], rel?.name)] });
  await e.commit();
  console.log(`Production: versionCode ${versionCode} at ${percent}%.`);
}

/** Copy a versionCode from internal testing to a closed testing track (Play's
 * default closed track is "alpha"), with the same notes, for all its testers. */
async function closed(versionCode, track = "alpha", dry) {
  if (!/^[a-z0-9:_-]+$/i.test(track) || track === "production" || track === "internal") throw new Error(`not a closed testing track: ${track}`);
  const e = new Edit(dry);
  await e.open();
  const internal = await e.call("GET", e.path("/tracks/internal"));
  const rel = (internal.releases || []).find((r) => (r.versionCodes || []).includes(String(versionCode)));
  if (!rel && !dry) throw new Error(`versionCode ${versionCode} isn't on internal testing: upload it first`);
  await e.call("PUT", e.path(`/tracks/${encodeURIComponent(track)}`), {
    track,
    releases: [{ name: rel?.name, versionCodes: [String(versionCode)], status: "completed", releaseNotes: rel?.releaseNotes || [] }],
  });
  await e.commit();
  console.log(`Closed testing (${track}): versionCode ${versionCode}.`);
}

async function listings(mdPath, assetsDir, dry) {
  const list = parseListings(readFileSync(mdPath, "utf8"));
  // Screenshots only for the languages that have a folder of them (checked
  // before anything is sent); the others keep the ones they have.
  const shots = list
    .map((l) => ({ language: l.language, dir: assetsDir && join(assetsDir, l.language, "phone") }))
    .filter((x) => x.dir && existsSync(x.dir))
    .map((x) => ({ ...x, files: screenshotFiles(x.dir) }));
  const e = new Edit(dry);
  await e.open();
  // PATCH: what the listing doesn't give (a video, say) stays as it is. A
  // language Play doesn't have yet is created (PUT).
  const have = new Set(((await e.call("GET", e.path("/listings"))).listings || []).map((l) => l.language));
  for (const l of list) await e.call(have.has(l.language) || dry ? "PATCH" : "PUT", e.path(`/listings/${encodeURIComponent(l.language)}`), l);
  const added = list.filter((l) => !have.has(l.language) && !dry).map((l) => l.language);
  for (const s of shots) {
    const at = `/listings/${encodeURIComponent(s.language)}/phoneScreenshots`;
    await e.call("DELETE", e.path(at));
    for (const f of s.files) await e.call("POST", `${UPLOAD}/edits/${e.id}${at}?uploadType=media`, undefined, readFileSync(f.path), f.type);
  }
  await e.commit();
  console.log(`Store listings updated: ${list.map((l) => l.language).join(", ")}.`);
  if (added.length) console.log(`New listings: ${added.join(", ")}.`);
  for (const l of list.filter((x) => x.video)) console.log(`Video (${l.language}): ${l.video}`);
  for (const s of shots) console.log(`Phone screenshots (${s.language}): ${s.files.length}, replacing the old ones.`);
}

/** Which step works: the key (a token), reading the app (its reviews),
 * editing it (an edit opened and thrown away). Changes nothing. */
async function check() {
  const say = (ok, what, detail = "") => console.log(`${ok ? "✅" : "❌"} ${what}${detail ? `: ${detail}` : ""}`);
  let token;
  try {
    token = await accessToken(process.env.GOOGLE_PLAY_SERVICE_ACCOUNT_JSON || "");
    say(true, "the service account key gives a Google token");
  } catch (e) {
    say(false, "the service account key", e.message);
    return false;
  }
  const call = async (method, url) => {
    const r = await fetch(url, { method, headers: { Authorization: `Bearer ${token}` } });
    const j = await r.json().catch(() => ({}));
    return { ok: r.ok, status: r.status, j, msg: j.error?.message || "" };
  };
  const reviews = await call("GET", `${API}/reviews?maxResults=1`);
  say(reviews.ok, "read access to TrainRadar (reviews)", reviews.ok ? "" : `HTTP ${reviews.status} ${reviews.msg}`);
  const edit = await call("POST", `${API}/edits`);
  say(edit.ok, "edit access to TrainRadar (open an edit)", edit.ok ? "" : `HTTP ${edit.status} ${edit.msg}`);
  if (edit.ok && edit.j.id) {
    const listings = await call("GET", `${API}/edits/${edit.j.id}/listings`);
    say(listings.ok, "read the store listings", listings.ok ? `${(listings.j.listings || []).map((l) => l.language).join(", ")}` : `HTTP ${listings.status} ${listings.msg}`);
    await call("DELETE", `${API}/edits/${edit.j.id}`);
  }
  // Play's report bucket (the dashboard's installs and subscriptions), when
  // PLAY_REPORTS_BUCKET names it: list a few files of this month's reports.
  const bucket = (process.env.PLAY_REPORTS_BUCKET || "").replace(/^gs:\/\//, "").replace(/\/.*$/, "");
  if (bucket) {
    try {
      const st = await accessToken(process.env.GOOGLE_PLAY_SERVICE_ACCOUNT_JSON || "", STORAGE_SCOPE);
      for (const [what, prefix] of [["installs reports", "stats/installs/"], ["subscription reports (needs 'View financial data')", "financial-stats/subscriptions/"]]) {
        const r = await fetch(`https://storage.googleapis.com/storage/v1/b/${encodeURIComponent(bucket)}/o?prefix=${encodeURIComponent(prefix)}&maxResults=5`, { headers: { Authorization: `Bearer ${st}` } });
        const j = await r.json().catch(() => ({}));
        say(r.ok, `read Play's report bucket: ${what}`, r.ok ? `${(j.items || []).length} file(s) found` : `HTTP ${r.status} ${(j.error?.message || "").slice(0, 160)}`);
      }
    } catch (e) {
      say(false, "read Play's report bucket", e.message);
    }
  } else {
    console.log("(PLAY_REPORTS_BUCKET not set: report bucket not tested)");
  }
  return reviews.ok && edit.ok;
}

if (import.meta.url === `file://${process.argv[1]}`) {
  const [cmd, a, b] = process.argv.slice(2);
  const dry = process.env.DRY_RUN === "1";
  const run = {
    upload: () => upload(a, b, dry),
    promote: () => promote(a, b, dry),
    closed: () => closed(a, b || "alpha", dry),
    listings: () => listings(a, b, dry),
    check: async () => {
      if (!(await check())) throw new Error("the account can't do everything the workflow needs (see above)");
    },
  }[cmd];
  if (!run) {
    console.error("usage: play.mjs upload <aab> <notes> | promote <versionCode> <percent> | closed <versionCode> [track] | listings <play-store.md> [store-assets] | check");
    process.exit(2);
  }
  run().catch((err) => {
    console.error(`::error::${err.message}`);
    process.exit(1);
  });
}
