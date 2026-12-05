// Browser smoke test of the web app (phone-sized viewport):
// trains appear, a popup opens, the delayed list and language switch work.
//
//   node tools/feed-check/web-smoke.mjs http://localhost:8080/ OUT_DIR [--print-screenshot]
//
// LIVE_FEEDS=1 (the real feeds: the Refdata job and the deploy's check of the
// live site): Spain's trains stop for the night, and between 00:30 and 05:30
// in Madrid the feeds are up to date and hold none. Then, and only then, the
// page, the map, the notices and the language switch are checked and the
// two checks that need a train (its popup, the delayed list) are said to be
// left out; at any other hour, and always on the demo data, no train fails.
//
// Exits non-zero on failure. --print-screenshot writes a small JPEG of the
// map as base64 to stdout (between markers), so it can be read from CI logs.
import { chromium } from "playwright";
import { readFile } from "node:fs/promises";

const [url, out = ".", flag] = process.argv.slice(2);
const browser = await chromium.launch();
const page = await browser.newPage({ locale: "es-ES", viewport: { width: 390, height: 780 }, deviceScaleFactor: 2 });
const errors = [];
page.on("pageerror", (e) => errors.push(e.message));
const fail = async (msg) => {
  console.error(`FAIL: ${msg}`);
  await page.screenshot({ path: `${out}/failure.png` }).catch(() => {});
  await browser.close();
  process.exit(1);
};

/** Minutes after midnight in Madrid, now. */
const madridMinutes = () => {
  const [h, m] = new Date().toLocaleTimeString("en-GB", { timeZone: "Europe/Madrid", hour: "2-digit", minute: "2-digit", hourCycle: "h23" }).split(":").map(Number);
  return h * 60 + m;
};
const nightHour = () => madridMinutes() >= 30 && madridMinutes() <= 5 * 60 + 30;
let night = false;

try {
  await page.goto(url);
  const trains = await page
    .waitForFunction(() => /[1-9][\d.]* trenes/.test(document.getElementById("stats").textContent), null, { timeout: 60_000 })
    .then(() => true, () => false);
  if (!trains) {
    // The real feeds at night: read and current, with no train in them.
    const state = await page.evaluate(() => ({
      n: window.__trainradar?.engine ? window.__trainradar.engine.positions(Date.now()).length / 6 : null,
      status: document.getElementById("status")?.textContent || "",
      stats: document.getElementById("stats")?.textContent || "",
    }));
    night = process.env.LIVE_FEEDS === "1" && nightHour() && state.n === 0 && /Actualizado/.test(state.status);
    if (!night) await fail(`no trains after 60 s: ${JSON.stringify(state)}`);
    console.log(`night in Spain (${String(Math.floor(madridMinutes() / 60)).padStart(2, "0")}:${String(madridMinutes() % 60).padStart(2, "0")} in Madrid): the feeds are current and hold no train (${state.stats} | ${state.status})`);
  }
  await page.waitForFunction(() => window.__trainradar?.map?.getSource("trains"), null, { timeout: 30_000 });
  await page.waitForTimeout(3000); // tiles and a second render
  console.log("stats:", await page.textContent("#stats"), "|", await page.textContent("#status"), "| chip:", await page.textContent("#live-chip"));
  if (!(await page.isVisible("#live-chip")) || !/trenes/.test(await page.textContent("#live-chip"))) await fail("no live status chip");
  if (await page.isVisible(".bar")) await fail("desktop header shown on a phone");
  await page.screenshot({ path: `${out}/map.png` });
  if (flag === "--print-screenshot") {
    await page.screenshot({ path: `${out}/map-small.jpg`, type: "jpeg", quality: 55, scale: "css" });
    console.log("SCREENSHOT-BEGIN");
    console.log((await readFile(`${out}/map-small.jpg`)).toString("base64"));
    console.log("SCREENSHOT-END");
  }

  if (night) console.log("night: a train's popup and the delayed list not checked (no train to open)");
  // Open the popup of a train with a gradient (track height known), else
  // one with a timetable match, else any.
  const pt = night ? null : await page.evaluate(async () => {
    const { engine, map } = window.__trainradar;
    const n = engine.positions(Date.now()).length / 6;
    let pick = -1;
    let graded = false;
    for (let i = 0; i < n; i++) {
      const info = JSON.parse(engine.trainJson(i, Date.now()));
      if (info.grade_permille !== undefined) {
        pick = i;
        graded = true;
        break;
      }
      if (info.origin && pick < 0) pick = i;
    }
    pick = Math.max(pick, 0);
    const p = engine.positions(Date.now());
    map.jumpTo({ center: [p[pick * 6], p[pick * 6 + 1]], zoom: 11 });
    await new Promise((r) => setTimeout(r, 2000));
    const q = engine.positions(Date.now());
    return { ...map.project([q[pick * 6], q[pick * 6 + 1]]), graded };
  });
  if (pt) {
  await page.mouse.click(pt.x, pt.y);
  await page.waitForSelector(".popup", { timeout: 5000 }).catch(() => fail("popup did not open"));
  console.log("popup:", (await page.textContent(".popup")).replace(/\s+/g, " "));
  await page.screenshot({ path: `${out}/popup.png` });
  // The tap can land on a neighbouring train, so check the popup that
  // opened: if it shows a gradient, it must also show the height profile.
  const shown = await page.textContent(".popup");
  if (/Pendiente|Gradient/.test(shown) && !(await page.$(".popup svg.profile path"))) {
    await fail("popup shows a gradient but no height profile");
  }

  await page.click("#tab-map"); // phone: back to the map, then expand the home sheet
  await page.click(".bucket-major");
  await page.waitForTimeout(400);
  const rows = await page.$$eval("#delayed-list li", (l) => l.length);
  console.log("delayed list rows:", rows);
  if (rows < 1) await fail("delayed list is empty");
  await page.screenshot({ path: `${out}/delayed.png` });
  }

  // Notices panel with whatever Renfe publishes right now. On a phone the
  // open sheet covers the bottom buttons, so close it first like a person.
  await page.click("#tab-map");
  await page.click("#tab-incidents");
  await page.waitForTimeout(500);
  console.log("notices:", (await page.textContent("#incidents")).replace(/\s+/g, " ").slice(0, 300));
  await page.screenshot({ path: `${out}/notices.png` });
  await page.click("#inc-close");

  await page.click("#tab-more");
  await page.click("#more-lang");
  await page.click("#lang-en");
  await page.waitForFunction(() => /trains|timetable/.test(document.getElementById("stats").textContent + document.getElementById("live-chip").textContent));
  console.log("english:", await page.textContent("#stats"));
  // The page's hidden heading follows the language too (it stayed in Spanish).
  const h1 = await page.textContent("h1");
  if (h1 !== (await page.title()) || /trenes|retrasos/.test(h1)) throw new Error(`the page heading in English: ${h1}`);
  if (errors.length) await fail(`page errors: ${errors.join("; ")}`);
  console.log("OK");
} catch (e) {
  await fail(e.message);
}

// The layout at every size (docs/design/ui-redesign, round 2): the credits
// are open on load as a strip along the map's bottom edge, at most two
// lines, with nothing on top of them (the data's licences ask for them).
for (const [w, h] of [[375, 812], [768, 1024], [1024, 768], [1440, 900]]) {
  const p = await browser.newPage({ locale: "es-ES", viewport: { width: w, height: h } });
  try {
    await p.goto(url);
    await p.waitForFunction(() => window.__trainradar?.engine?.positions(Date.now()).length > 0, null, { timeout: 30000 });
    await p.waitForTimeout(1500);
    const c = await p.evaluate(() => {
      const strip = document.querySelector(".maplibregl-ctrl-attrib");
      if (!strip) return { missing: true };
      const r = strip.getBoundingClientRect();
      // What is drawn at points along the strip: the strip itself, or something over it.
      const over = [];
      for (const f of [0.05, 0.3, 0.6, 0.95]) {
        const top = document.elementFromPoint(r.left + r.width * f, r.top + r.height / 2);
        if (top && !strip.contains(top)) over.push(top.id || top.className || top.tagName);
      }
      return { text: strip.textContent, h: Math.round(r.height), bottom: Math.round(r.bottom), over, more: !!strip.querySelector(".credits-more"), compact: strip.classList.contains("maplibregl-compact") };
    });
    if (c.missing || c.compact) throw new Error("the credits aren't open on load");
    if (!/Renfe/.test(c.text) || !/OpenStreetMap/.test(c.text)) throw new Error(`credits text: ${c.text.slice(0, 160)}`);
    if (!c.more) throw new Error("no Sources link in the credits");
    if (c.h < 14 || c.h > 44) throw new Error(`the credits strip is ${c.h} px high`);
    if (c.bottom > h + 1) throw new Error(`the credits end below the screen (${c.bottom} of ${h})`);
    if (c.over.length) throw new Error(`the credits are covered by ${c.over.join(", ")}`);
    console.log(`layout ${w}×${h}: credits ${c.h} px, uncovered`);
  } catch (e) {
    await p.screenshot({ path: `${out}/layout-${w}-failure.png` }).catch(() => {});
    await fail(`layout ${w}×${h}: ${e.message}`);
  }
  await p.close();
}

// First load: a skeleton and "Cargando trenes…", never zeros or an empty
// panel, until the first trains arrive; then the real numbers.
for (const [w, h] of [[375, 812], [1440, 900]]) {
  const p = await browser.newPage({ locale: "es-ES", viewport: { width: w, height: h } });
  try {
    // The data and the feeds held back, as on a slow connection.
    let release;
    const held = new Promise((r) => (release = r));
    await p.route(/\/(data|rt)\//, async (route) => {
      await held;
      route.continue();
    });
    await p.goto(url);
    await p.waitForSelector("#delayed-skeleton", { timeout: 10000 });
    await p.waitForTimeout(800);
    const loading = await p.evaluate(() => ({
      chip: document.getElementById("live-text").textContent,
      panel: document.getElementById("delayed").textContent,
      cards: document.querySelectorAll("#delayed-skeleton .skel-card").length,
      rows: document.querySelectorAll("#delayed-list .skel-row").length,
      shown: !!document.getElementById("delayed-skeleton").getClientRects().length,
    }));
    if (!/Cargando/.test(loading.chip)) throw new Error(`the chip while loading: ${loading.chip}`);
    if (!loading.shown || loading.cards !== 3) throw new Error(`no skeleton cards: ${JSON.stringify(loading)}`);
    if (w >= 900 && loading.rows < 3) throw new Error(`no skeleton rows in the panel: ${loading.rows}`);
    if (/\b0\b|Ningún tren/.test(loading.panel)) throw new Error(`zeros or the empty state while loading: ${loading.panel.slice(0, 120)}`);
    release();
    await p.waitForFunction(() => window.__trainradar?.engine?.positions(Date.now()).length > 0 && !document.getElementById("delayed-skeleton"), null, { timeout: 30000 });
    if (!(await p.$("#bucket-ontime-n"))) throw new Error("no delay cards after loading");
    console.log(`first load ${w}×${h}: skeleton, then the delays`);
  } catch (e) {
    await p.screenshot({ path: `${out}/skeleton-${w}-failure.png` }).catch(() => {});
    await fail(`first load ${w}×${h}: ${e.message}`);
  }
  await p.close();
}

// The other countries deployed (COUNTRIES="uk ie fr …", from the site's
// data/ folders): each must open from its link with its own data. Reported,
// not failed: countries still being built never stop Spain's deploy.
for (const c of (process.env.COUNTRIES || "").split(/\s+/).filter(Boolean)) {
  const p = await browser.newPage({ locale: "es-ES", viewport: { width: 390, height: 780 } });
  const errs = [];
  p.on("pageerror", (e) => errs.push(e.message));
  try {
    await p.goto(`${url}?country=${c}`);
    await p.waitForFunction(() => window.__trainradar?.ref?.manifest, null, { timeout: 60_000 });
    await p.waitForTimeout(4000);
    const r = await p.evaluate(() => {
      const { ref, engine, map } = window.__trainradar;
      const at = map.getCenter();
      return {
        regions: ref.manifest.regions.map((x) => x.code).join(","),
        trains: engine.positions(Date.now()).length / 6,
        center: `${at.lng.toFixed(1)},${at.lat.toFixed(1)}`,
      };
    });
    await p.screenshot({ path: `${out}/country-${c}.png` });
    console.log(`country ${c}: OK, ${r.trains} trains, regions ${r.regions}, map at ${r.center}${errs.length ? `, errors: ${errs.join("; ")}` : ""}`);
  } catch (e) {
    await p.screenshot({ path: `${out}/country-${c}.png` }).catch(() => {});
    console.log(`country ${c}: FAIL ${e.message.split("\n")[0]} | ${await p.textContent("#status").catch(() => "")}`);
  }
  await p.close();
}
await browser.close();
