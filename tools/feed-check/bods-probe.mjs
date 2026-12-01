// UK buses, phase B0 (docs/plan-buses.md): one look at the Bus Open Data
// Service, to size the work before building anything.
//
//   UK_BODS_API_KEY=… node tools/feed-check/bods-probe.mjs OUT_DIR
//
// - The live positions for all of England (GTFS-Realtime, one file): its
//   size, how many buses, how fresh, how many with a trip, and London's.
// - London's GTFS timetable: its size, and how many of London's live buses'
//   trips it has (the trip matching B3 needs).
//
// The key goes in the URL (`api_key=`), the only way BODS takes it, an
// exception in AGENTS.md: it is never printed, and errors name the path only.
// Three requests a run.
import { createWriteStream, mkdirSync, statSync } from "node:fs";
import { Readable } from "node:stream";
import { pipeline } from "node:stream/promises";
import { execFileSync } from "node:child_process";
import { fields, str, sub } from "../../backend-eu/src/protobuf.js";

// BODS_BASE: a local stand-in for tests only.
const HOST = process.env.BODS_BASE || "https://data.bus-data.dft.gov.uk";
const RT = "/api/v1/gtfsrtdatafeed/";
const LONDON_GTFS = "/timetable/download/gtfs-file/london/";
const UA = "Metranos-TrainRadar bods-probe (+https://mytrainradar.com)";
// Greater London, roughly: minLon, minLat, maxLon, maxLat.
const LONDON = [-0.52, 51.28, 0.34, 51.7];
// All of England (and a margin), for when BODS refuses the feed without a box:
// on 2026-12-01 GitHub's runners got 403 for it, and 200 with a box.
const ENGLAND = "boundingBox=-6.5,49.8,2.0,55.9";

const out = process.argv[2] || "probe-bods";
mkdirSync(out, { recursive: true });
const key = String(process.env.UK_BODS_API_KEY || "").trim();
if (!key) {
  console.log("bods: no UK_BODS_API_KEY (a fork, or not set): skipped.");
  process.exit(0);
}

/** GET a BODS path, the key in the query; an error names the path, never the URL. */
async function get(path, { withKey = true, ua = UA, query = "" } = {}) {
  const q = [query, withKey ? `api_key=${encodeURIComponent(key)}` : ""].filter(Boolean).join("&");
  const url = `${HOST}${path}${q ? `?${q}` : ""}`;
  let r;
  try {
    r = await fetch(url, { headers: { "User-Agent": ua }, redirect: "follow", signal: AbortSignal.timeout(300_000) });
  } catch (e) {
    throw new Error(`${path}: ${e.name === "TimeoutError" ? "timed out" : "network error"}`);
  }
  if (!r.ok) throw new Error(`${path}: HTTP ${r.status}${await said(r)}`);
  return r;
}

/** The start of an error page, as text, without the key: says who refused
 * (BODS's API, "Invalid token", or a firewall's page). */
async function said(r) {
  const text = (await r.text().catch(() => ""))
    .split(key).join("[key]")
    .split(encodeURIComponent(key)).join("[key]")
    .replace(/api_key=[^&\s"'<>]*/gi, "api_key=[key]")
    .replace(/<[^>]*>/g, " ")
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, 160);
  return text ? ` (${text})` : "";
}

/** The live feed was refused: find out whether it's the key or GitHub's
 * network. Never the key itself: its shape only (length, hex, a "NAME="
 * prefix, inner spaces), then the same small call with and without it and
 * with a browser's User-Agent. */
async function diagnose() {
  console.log(
    `bods diagnose: key ${key.length} chars; hex only: ${/^[0-9a-f]+$/i.test(key)}; ` +
      `"NAME=" prefix: ${/^[A-Z_]+=/.test(key)}; inner whitespace: ${/\s/.test(key)}`,
  );
  const tries = [
    ["dataset list, our User-Agent", {}],
    ["dataset list, a browser's User-Agent", { ua: "Mozilla/5.0 (Windows NT 10.0; Win64; x64)" }],
    ["dataset list, without the key", { withKey: false }],
    // The live feed for a small box (central London) instead of all England.
    ["live feed, central London only", { path: RT, query: "boundingBox=-0.15,51.49,-0.10,51.52" }],
  ];
  for (const [what, { path = "/api/v1/dataset/", query = "limit=1", ...opts }] of tries) {
    try {
      const r = await get(path, { query, ...opts });
      console.log(`bods diagnose: ${what}: HTTP ${r.status}`);
    } catch (e) {
      console.log(`bods diagnose: ${what}: ${e.message}`);
    }
  }
}

/** Field `n` of a protobuf message as a number (varint), fixed32 float or fixed64; else null. */
function num(buf, n, kind = "varint") {
  for (const f of fields(buf)) {
    if (f.field !== n) continue;
    if (kind === "float" && f.wire === 5) return new DataView(f.value.buffer, f.value.byteOffset, 4).getFloat32(0, true);
    if (kind === "varint" && f.wire === 0) return Number(f.value);
  }
  return null;
}

const pct = (a, b) => (b ? `${Math.round((100 * a) / b)} %` : "—");
const inLondon = (lon, lat) => lon >= LONDON[0] && lon <= LONDON[2] && lat >= LONDON[1] && lat <= LONDON[3];

// 1. Live positions: all of England in one GTFS-Realtime file.
const t0 = Date.now();
let rt;
try {
  rt = new Uint8Array(await (await get(RT)).arrayBuffer());
  console.log("bods live: the whole feed, without a box: OK");
} catch (e) {
  console.log(`bods live: ${e.message}`); // the path and status only
  await diagnose();
  try {
    rt = new Uint8Array(await (await get(RT, { query: ENGLAND })).arrayBuffer());
    console.log("bods live: England's box instead: OK (the numbers below)");
  } catch (e2) {
    console.log(`bods live, England's box: ${e2.message}`);
    process.exit(1);
  }
}
const tookMs = Date.now() - t0;
let headerTs = null;
const buses = [];
for (const f of fields(rt)) {
  if (f.field === 1 && f.wire === 2) headerTs = num(f.value, 3);
  if (f.field !== 2 || f.wire !== 2) continue;
  const vp = sub(f.value, 4); // FeedEntity.vehicle
  if (!vp) continue;
  const trip = sub(vp, 1);
  const pos = sub(vp, 2);
  if (!pos) continue;
  const lat = num(pos, 1, "float");
  const lon = num(pos, 2, "float");
  if (lat == null || lon == null) continue;
  buses.push({
    trip: trip ? str(trip, 1) : "",
    route: trip ? str(trip, 5) : "",
    bearing: num(pos, 3, "float"),
    ts: num(vp, 5),
    london: inLondon(lon, lat),
  });
}
const now = Math.round(Date.now() / 1000);
const fresh = buses.filter((b) => b.ts && now - b.ts <= 300).length;
const ages = buses.map((b) => (b.ts ? now - b.ts : null)).filter((a) => a != null).sort((a, b) => a - b);
const london = buses.filter((b) => b.london);
console.log(`bods live: ${(rt.length / 1e6).toFixed(1)} MB in ${(tookMs / 1000).toFixed(1)} s; feed ${headerTs ? `${now - headerTs} s old` : "without a timestamp"}`);
console.log(
  `bods live: ${buses.length} buses with a position; ${fresh} (${pct(fresh, buses.length)}) seen in the last 5 min; median age ${ages.length ? ages[ages.length >> 1] : "—"} s`,
);
console.log(
  `bods live: ${pct(buses.filter((b) => b.trip).length, buses.length)} with a trip id, ${pct(buses.filter((b) => b.route).length, buses.length)} with a route id, ${pct(buses.filter((b) => b.bearing != null).length, buses.length)} with a bearing`,
);
console.log(`bods live: London ${london.length} buses (${pct(london.length, buses.length)} of England's)`);

// 2. London's timetable (GTFS), and how many of London's live trips it has.
let zip = `${out}/london-gtfs.zip`;
try {
  let r;
  try {
    r = await get(LONDON_GTFS, { withKey: false });
  } catch {
    r = await get(LONDON_GTFS); // if the download wants the key as well
  }
  await pipeline(Readable.fromWeb(r.body), createWriteStream(zip));
} catch (e) {
  console.log(`bods timetable: ${e.message}`);
  zip = null;
}
if (zip) {
  console.log(`bods timetable: London GTFS ${(statSync(zip).size / 1e6).toFixed(0)} MB`);
  const csv = (name) => execFileSync("unzip", ["-p", zip, name], { maxBuffer: 2e9 }).toString("utf8").split("\n");
  const head = (rows) => rows[0].replace(/^﻿/, "").trim().split(",");
  const trips = csv("trips.txt");
  const ti = head(trips).indexOf("trip_id");
  const known = new Set(trips.slice(1).map((l) => l.split(",")[ti]).filter(Boolean));
  const routes = csv("routes.txt");
  const agencies = new Set(routes.slice(1).map((l) => l.split(",")[head(routes).indexOf("agency_id")]).filter(Boolean));
  const withTrip = london.filter((b) => b.trip);
  const matched = withTrip.filter((b) => known.has(b.trip)).length;
  const sample = withTrip.filter((b) => !known.has(b.trip)).slice(0, 3).map((b) => b.trip).join(" ");
  console.log(`bods timetable: ${known.size} trips, ${routes.length - 2} routes, ${agencies.size} operators`);
  console.log(`bods matching: London's live buses with a trip id: ${withTrip.length}; in the timetable: ${matched} (${pct(matched, withTrip.length)})${sample ? `; not found e.g. ${sample}` : ""}`);
}
