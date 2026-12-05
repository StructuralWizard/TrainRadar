// Browser test on demo data of the map tools: train search, the train and
// station sheets (phone), layer switches, base map switch; then on a
// desktop-sized window the map popups, dragged out of the way.
//
//   node tools/feed-check/features-smoke.mjs http://localhost:8080/ OUT_DIR
import { chromium } from "playwright";

const [url, out = "."] = process.argv.slice(2);
const browser = await chromium.launch();
const page = await browser.newPage({ locale: "es-ES", viewport: { width: 390, height: 780 }, deviceScaleFactor: 2 });
const errors = [];
page.on("pageerror", (e) => errors.push(e.message));
const fail = async (msg) => {
  console.error(`FAIL: ${msg}`);
  await page.screenshot({ path: `${out}/features-failure.png` }).catch(() => {});
  await browser.close();
  process.exit(1);
};

await page.goto(url);
await page.waitForFunction(() => window.__trainradar?.map?.getLayer("track-av"), null, { timeout: 30000 });
await page.waitForFunction(() => window.__trainradar.engine.positions(Date.now()).length > 0, null, { timeout: 30000 });

// Search by train number: pick a live train's number, type it, choose it.
// One that isn't about to finish its trip: its popup closes when it does.
const first = await page.evaluate(() => {
  const { engine } = window.__trainradar;
  const n = engine.positions(Date.now()).length / 6;
  let fallback = null;
  for (let i = 0; i < n; i++) {
    const t = JSON.parse(engine.trainJson(i, Date.now()));
    fallback ??= t;
    if (t.origin && !t.timetable_only && t.next_stop && t.next_stop !== t.destination) return t;
  }
  return fallback;
});
const number = first.number;
await page.fill("#search-q", number);
await page.waitForSelector("#search-results li button", { timeout: 5000 }).catch(() => fail("no search results"));
console.log("search:", number, "→", (await page.textContent("#search-results")).replace(/\s+/g, " "));
await page.click(`#search-results li button:has-text("${number}")`);
await page.waitForSelector(".popup", { timeout: 5000 }).catch(() => fail("search didn't open the train"));
const title = await page.textContent(".popup .popup-title");
if (!title.includes(number)) await fail(`popup shows ${title}, not ${number}`);
const popupText = (await page.textContent(".popup")).replace(/\s+/g, " ");
for (const want of ["Posición: GPS de Renfe", "tiempo real"]) {
  if (!popupText.includes(want)) await fail(`popup lacks "${want}"`);
}

const openTrainAgain = async () => {
  if (await page.$("#detail:not([hidden]) .popup-title")) return;
  await page.fill("#search-q", number);
  await page.waitForSelector("#search-results li button");
  await page.click(`#search-results li button:has-text("${number}")`);
  await page.waitForSelector(".popup .popup-title");
};
// Line punctuality, last 7 days (the dev server stands in for the API).
if (first.origin && !first.timetable_only) {
  await page.waitForSelector(".popup #history-box", { timeout: 5000 }).catch(() => fail("no history teaser"));
  const h = (await page.textContent("#history-box")).replace(/\s+/g, " ");
  console.log("history:", h);
  if (!/85 % a su hora/.test(h) || !/en 7 días/.test(h)) await fail(`history teaser says "${h}"`);
  // The history screen: 7 days with a chart; longer ranges are Pro (locked on the web).
  await page.click("#history-open");
  await page.waitForSelector("#history-body .history-chart rect", { timeout: 5000 }).catch(() => fail("history chart missing"));
  const bars = await page.$$eval("#history-body .history-chart rect", (r) => r.length);
  const locked = await page.$$eval("#history-body button", (b) => b.filter((x) => x.textContent.includes("🔒")).length);
  console.log("history sheet:", bars, "bars,", locked, "locked ranges");
  if (bars !== 7 || locked !== 3) await fail(`history sheet: ${bars} bars, ${locked} locked`);
  // When the history starts, and Renfe's official monthly figures.
  const since = await page.textContent("#hist-since").catch(() => "");
  const official = await page.getAttribute("#hist-official", "href").catch(() => "");
  console.log("history since:", since, "| official:", official);
  if (!/registra los retrasos desde el/.test(since)) await fail(`history start note: "${since}"`);
  if (!/^https:\/\/grupo\.renfe\.com\/.*puntualidad-en-los-servicios/.test(official || "")) await fail(`Renfe's official link: "${official}"`);
  await page.screenshot({ path: `${out}/history-sheet.png` });
  await page.click("#history-close");
  await openTrainAgain();
}

// Phone: the train sheet drags up to full height (dimming the map) and
// swipes down to close, which drops the selection.
const handle = await page.locator("#detail .sheet-handle").boundingBox();
if (!handle) await fail("train sheet has no handle");
const drag = async (from, to) => {
  await page.mouse.move(handle.x + handle.width / 2, from);
  await page.mouse.down();
  await page.mouse.move(handle.x + handle.width / 2, to, { steps: 8 });
  await page.mouse.up();
  await page.waitForTimeout(450);
};
await drag(handle.y + 8, 60);
const snap = await page.getAttribute("#detail", "data-snap");
console.log("train sheet dragged up:", snap, "| scrim:", await page.isVisible("#scrim"));
if (snap !== "full" || !(await page.isVisible("#scrim"))) await fail(`train sheet at ${snap} after dragging up`);
await page.screenshot({ path: `${out}/train-sheet-full.png` });
const top = await page.locator("#detail .sheet-handle").boundingBox();
await drag(top.y + 8, 760);
if (!(await page.isHidden("#detail"))) await fail("train sheet still open after swiping down");
if (await page.evaluate(() => window.__trainradar.map.getSource("selected").serialize().data.features?.length)) await fail("train still selected");

// Station sheet: click a C3 station square that no train or notice marker
// covers right now (trains and notices take the tap first, by design).
const pt = await page.evaluate(async () => {
  const { map } = window.__trainradar;
  const stops = [[-3.7110, 40.3460], [-3.7186, 40.3115], [-3.6763, 40.1905], [-3.6157, 40.0358]];
  for (const c of stops) {
    map.jumpTo({ center: c, zoom: 13 });
    await new Promise((r) => setTimeout(r, 1200));
    const p = map.project(c);
    // As the app's tap sees it, with room to spare (see the desktop check below).
    const box = [[p.x - 28, p.y - 28], [p.x + 28, p.y + 28]];
    if (p.y < 680 && !map.queryRenderedFeatures(box, { layers: ["trains", "trains-ring", "incidents"] }).length) return p;
  }
  return null;
});
if (!pt) await fail("every C3 station had a train on it");
await page.mouse.click(pt.x, pt.y);
await page.waitForSelector("#detail:not([hidden]) .sheet-station #seg-dep", { timeout: 5000 }).catch(() => fail("station sheet didn't open"));
console.log("station:", (await page.textContent("#detail")).replace(/\s+/g, " ").slice(0, 200));
if ((await page.getAttribute("#detail", "data-snap")) !== "full") await fail(`station sheet opened at ${await page.getAttribute("#detail", "data-snap")}, not full screen`);
await page.screenshot({ path: `${out}/station.png` });
await page.click("#seg-arr");
if ((await page.getAttribute("#seg-arr", "aria-selected")) !== "true") await fail("Llegando tab not selected");
await page.click("#detail-close");
if (!(await page.isHidden("#detail"))) await fail("station sheet didn't close");
// Phone search finds stations too, accents ignored.
await page.fill("#search-q", "cordoba");
await page.waitForSelector("#search-results .search-station", { timeout: 5000 }).catch(() => fail("search found no station"));
await page.click("#search-results .search-station");
await page.waitForFunction(() => /Córdoba/.test(document.querySelector("#detail:not([hidden]) .sheet-station h2")?.textContent || ""), null, { timeout: 8000 })
  .catch(() => fail("station from the search didn't open"));
console.log("network chip:", await page.textContent("#net-chip"));
await page.click("#detail-close");

// Layer switches hide and show their layers; the satellite choice adds imagery.
await page.click("#fab-layers"); // phone: Capas is a sheet of switches
await page.waitForSelector("#layers-panel:not([hidden]) #sw-mx-av-l", { timeout: 5000 }).catch(() => fail("layers sheet didn't open"));
await page.screenshot({ path: `${out}/layers-sheet.png` });
// The matrix: a row's "Lines" cell is its track; "Stations", the column's
// name, turns every row's stations off and on.
for (const [box, layer] of [["#sw-mx-av-l", "track-av"], ["#sw-mx-ld-l", "track-ld"], ["#sw-mx-md-l", "track-md"], ["#sw-mx-commuter-l", "lines"], ["#sw-f-stopped", "stopped-ring"]]) {
  await page.uncheck(box);
  const v = await page.evaluate((l) => window.__trainradar.map.getLayoutProperty(l, "visibility"), layer);
  if (v !== "none") await fail(`${layer} still visible`);
  await page.check(box);
}
const stationCount = () => page.evaluate(async () => (await window.__trainradar.map.getSource("stations").getData()).features.length);
const allStations = await stationCount();
await page.uncheck("#sw-mx-commuter-s");
const noCercanias = await stationCount();
console.log("stations with / without Cercanías:", allStations, noCercanias);
if (!(noCercanias > 0 && noCercanias < allStations)) await fail(`Cercanías stations off: ${noCercanias} of ${allStations}`);
await page.check("#sw-mx-commuter-s");
await page.click("#sw-mx-col-s");
if ((await page.evaluate(() => window.__trainradar.map.getLayoutProperty("stations", "visibility"))) !== "none") await fail("stations still visible with the column off");
if (await page.isChecked("#sw-mx-av-s")) await fail("the Stations column name didn't turn its cells off");
await page.click("#sw-mx-col-s");
if ((await stationCount()) !== allStations) await fail("stations not back with the column on");
// "Night lines only": the lines are filtered to those with a train in the
// small hours (the engine marks each line); kept on the device; off again.
const nightMarked = await page.evaluate(async () => (await window.__trainradar.map.getSource("lines").getData()).features.every((f) => typeof f.properties.night === "boolean"));
if (!nightMarked) await fail("lines without the night mark");
await page.check("#sw-night-lines");
const nightFilter = await page.evaluate(() => JSON.stringify(window.__trainradar.map.getFilter("lines")));
if (!/night/.test(nightFilter || "")) await fail(`night lines: the filter is ${nightFilter}`);
if ((await page.evaluate(() => localStorage.getItem("night-lines"))) !== "1") await fail("night lines choice not kept");
await page.uncheck("#sw-night-lines");
if (await page.evaluate(() => window.__trainradar.map.getFilter("lines"))) await fail("lines still filtered with night lines off");
// Notice kinds: the demo's Pinto marker is a works notice.
const markers = () => page.evaluate(() => window.__trainradar.map.getSource("incidents").serialize().data.features.length);
if ((await markers()) < 1) await fail("no notice marker");
await page.uncheck("#sw-f-k-works");
if ((await markers()) !== 0) await fail("works notices still on the map");
await page.check("#sw-f-k-works");
// Train types: hiding high speed removes the AVE trains.
const count = () => page.evaluate(() => window.__trainradar.map.getSource("trains").serialize().data.features.length);
const before = await count();
await page.uncheck("#sw-mx-av-t");
await page.waitForTimeout(1500);
const after = await count();
console.log("trains with / without AV:", before, after);
if (!(after < before)) await fail("hiding AV didn't hide any train");
await page.check("#sw-mx-av-t");
await page.click("#base-satellite");
const sat = await page.evaluate(() => window.__trainradar.map.getLayoutProperty("satellite", "visibility"));
if (sat !== "visible") await fail("satellite layer not shown");
if ((await page.getAttribute("#base-satellite", "aria-pressed")) !== "true") await fail("satellite card not marked");
await page.click("#base-standard");
await page.click("#layers-panel-close");

// Network picker: the chip opens it, a network flies there.
await page.click("#net-chip");
await page.waitForSelector("#networks:not([hidden]) .net-row", { timeout: 5000 }).catch(() => fail("network picker didn't open"));
console.log("networks:", (await page.textContent("#networks-body")).replace(/\s+/g, " ").slice(0, 160));
await page.screenshot({ path: `${out}/networks-sheet.png` });
// The picker's train count is the map chip's (they disagreed: the picker
// counted the trains by timetable too).
const counts = await page.evaluate(() => ({ chip: document.getElementById("live-text").textContent.match(/\d[\d.,\s]*/)?.[0].trim(), picker: document.querySelector("#net-spain .net-card-k")?.textContent.match(/\d[\d.,\s]*/)?.[0].trim() }));
if (!counts.chip || counts.chip !== counts.picker) await fail(`train counts: chip ${counts.chip}, picker ${counts.picker}`);
await page.fill("#net-q", "madr");
const netRows = await page.$$eval("#networks .net-row", (r) => r.map((x) => x.dataset.code));
// The Cercanías network first, then its community and province.
if (netRows.length !== 3 || netRows[1] !== "ccaa:md" || netRows[2] !== "prov:28") await fail(`network search: ${netRows}`);
await page.click("#networks .net-row");
await page.waitForTimeout(1500);
if (!(await page.isHidden("#networks"))) await fail("network picker still open");
const chip = await page.textContent("#net-chip");
if (!/Madrid/.test(chip)) await fail(`network chip says ${chip}`);
// A province, found with a typo.
await page.click("#net-chip");
await page.fill("#net-q", "sevlla");
await page.click('#networks .net-row[data-code="prov:41"]').catch(() => fail("province not found"));
await page.waitForTimeout(1500);
if ((await page.textContent("#net-chip")).trim() !== "Sevilla") await fail("province not on the chip");

// Search: a city (typo forgiven), then origin → destination.
await page.fill("#search-q", "zaragoz");
await page.waitForSelector('#search-results [data-kind="city"]', { timeout: 5000 }).catch(() => fail("no city in the search"));
await page.fill("#search-q", "zaragoza a madrid");
await page.click("#search-route-go").catch(() => fail("no origin → destination row"));
await page.waitForSelector("#route:not([hidden]) #route-count, #route:not([hidden]) #route-none", { timeout: 5000 }).catch(() => fail("route sheet empty"));
console.log("route:", (await page.textContent("#route-body")).replace(/\s+/g, " ").slice(0, 160));
await page.screenshot({ path: `${out}/route-sheet.png` });
await page.click("#route-swap");
if ((await page.inputValue("#route-from")) !== "Madrid") await fail("swap didn't swap");
await page.fill("#route-to", "cordoba");
await page.press("#route-to", "Enter");
if ((await page.inputValue("#route-to")) !== "Córdoba") await fail("suggestion not picked");
await page.click("#route-close");

// Future timetables (plan future): a date two weeks ahead (beyond today's
// 8-day files), from the plan-ahead files in data/plan/.
const later = await page.evaluate(() => {
  const d = new Date(Date.now() + 14 * 86_400_000);
  const p = Object.fromEntries(new Intl.DateTimeFormat("en-GB", { timeZone: "Europe/Madrid", year: "numeric", month: "2-digit", day: "2-digit" }).formatToParts(d).map((x) => [x.type, x.value]));
  return `${p.year}-${p.month}-${p.day}T10:00`;
});
// Cómo llegar on that date: Zaragoza → Pinto (AVE + Cercanías).
await page.fill("#search-q", "zaragoza a pinto");
await page.click("#search-route-go").catch(() => fail("no Zaragoza → Pinto row"));
// The date picker (step 8 of docs/design/ui-redesign/PLAN.md): "Otro día",
// then the date and the time.
const pickDay = async (id) => {
  await page.click(`#${id}-other`);
  await page.waitForSelector(`#${id}-date`);
  await page.fill(`#${id}-date`, later.slice(0, 10));
  await page.waitForSelector(`#${id}-time`);
  await page.fill(`#${id}-time`, later.slice(11, 16));
};
await page.waitForSelector("#route:not([hidden]) #route-when");
await pickDay("route-when");
await page.waitForSelector("#route #route-planned", { timeout: 15000 }).catch(() => fail("route: no timetable mode for a later date"));
await page.waitForSelector('#route .journey-row[data-changes="1"]', { timeout: 15000 }).catch(async () => fail(`route on a later date: ${await page.textContent("#route-body")}`));
console.log("route later:", (await page.textContent("#route-body")).replace(/\s+/g, " ").slice(0, 200));
await page.screenshot({ path: `${out}/route-later.png` });
await page.click("#route-when-now");
await page.waitForFunction(() => !document.getElementById("route-planned"), null, { timeout: 5000 }).catch(() => fail("route: 'Ahora' didn't go back to live"));
await page.click("#route-close");
// A station's departures that day, then one of its trains that day.
await page.fill("#search-q", "zaragoza deli");
await page.waitForSelector("#search-results .search-station", { timeout: 5000 });
await page.click("#search-results .search-station");
await page.waitForSelector("#detail:not([hidden]) .sheet-station #station-when", { timeout: 8000 }).catch(() => fail("no date field on the station sheet"));
await pickDay("station-when");
await page.waitForFunction(() => /Según horario/.test(document.getElementById("station-planned")?.textContent || "") && document.querySelectorAll("#detail .sheet-station .dep-row").length > 0, null, { timeout: 15000 })
  .catch(async () => fail(`station on a later date: ${(await page.textContent("#detail")).slice(0, 300)}`));
console.log("station later:", (await page.textContent("#detail .sheet-station")).replace(/\s+/g, " ").slice(0, 200));
await page.screenshot({ path: `${out}/station-later.png` });
await page.click("#detail .sheet-station .dep-row >> nth=0");
await page.waitForSelector("#trainday .trainday-stops li", { timeout: 15000 }).catch(async () => fail(`train on a date: ${await page.textContent("#detail")}`));
console.log("train that day:", (await page.textContent("#trainday")).replace(/\s+/g, " ").slice(0, 200));
await page.screenshot({ path: `${out}/train-later.png` });
// The search offers any train number's timetable on another day.
await page.click("#trainday-close");
await page.fill("#search-q", "99999");
await page.click("#search-trainday").catch(() => fail("no 'another day' row for a train number"));
await page.waitForSelector("#trainday #trainday-none", { timeout: 15000 }).catch(() => fail("a train that doesn't exist: not said"));
await page.click("#trainday-close");


// Favourites: "Añadir favorito" by searching a station.
await page.click("#tab-favs");
await page.click("#fav-add");
await page.fill("#fav-q", "pinto");
await page.click('#fav-q-sugg button[data-key^="s:"] >> nth=0').catch(() => fail("no station to add"));
await page.waitForFunction(() => /Pinto/.test(document.getElementById("favs-body").textContent), null, { timeout: 5000 }).catch(() => fail("favourite not added"));
console.log("favourite added:", await page.textContent("#fav-add-msg"));
await page.click("#favs-close");

// Más: a link to GitHub issues for ideas and bug reports.
await page.click("#tab-more");
const feedback = await page.getAttribute("#more-feedback", "href");
if (!/github\.com\/StructuralWizard\/TrainRadar\/issues/.test(feedback || "")) await fail(`feedback link: ${feedback}`);
await page.screenshot({ path: `${out}/more-feedback.png` });
await page.click("#more-close");

// Left-handed mode (Más): map buttons move to the left, and back.
await page.click("#tab-more");
await page.click("#more-lefty");
await page.click("#more-close");
const fabX = await page.$eval("#fab-layers", (e) => e.getBoundingClientRect().x);
if (fabX > 100) await fail(`left-handed: map buttons at x=${fabX}`);
await page.click("#tab-more");
await page.click("#more-lefty");
await page.click("#more-close");
if ((await page.$eval("#fab-layers", (e) => e.getBoundingClientRect().x)) < 200) await fail("right-handed again: buttons still left");

// Desktop (≥ 900 px): the side panel (docs/design/ui-redesign/PLAN.md,
// step 3). The tabs are a segmented control at the top of the panel, and a
// train or station opens in the panel, not in a popup on the map.
{
  const page = await browser.newPage({ locale: "es-ES", viewport: { width: 1280, height: 800 } });
  page.on("pageerror", (e) => errors.push(e.message));
  await page.goto(url);
  await page.waitForFunction(() => window.__trainradar?.engine?.positions(Date.now()).length > 0, null, { timeout: 30000 });
  const tabs = await page.locator("#tabbar").boundingBox();
  if (!tabs || tabs.y > 200 || tabs.x > 40) await fail(`desktop: the tabs aren't at the top of the side panel: ${JSON.stringify(tabs)}`);
  const mapBox = await page.locator("#map").boundingBox();
  if (!mapBox || mapBox.x < 380) await fail(`desktop: the map isn't beside the panel: ${JSON.stringify(mapBox)}`);
  await page.fill("#search-q", number);
  await page.waitForSelector("#search-results li button");
  await page.click(`#search-results li button:has-text("${number}")`);
  await page.waitForFunction((n) => {
    const d = document.getElementById("detail");
    return d && !d.hidden && d.textContent.includes(n);
  }, number.replace(/^0+/, ""), { timeout: 5000 }).catch(() => fail("desktop: the train didn't open in the side panel"));
  if (await page.$(".maplibregl-popup .popup-title")) await fail("desktop: a train popup opened on the map too");
  const panel = await page.locator("#detail").boundingBox();
  if (!panel || panel.x > 10 || panel.width > 400) await fail(`desktop: the train isn't in the side panel: ${JSON.stringify(panel)}`);
  await page.screenshot({ path: `${out}/desktop-train.png` });

  // Station: click a C3 station square that no train or notice marker
  // covers right now (trains and notices take the tap first, by design).
  const pt = await page.evaluate(async () => {
    const { map } = window.__trainradar;
    const stops = [[-3.7110, 40.3460], [-3.7186, 40.3115], [-3.6763, 40.1905], [-3.6157, 40.0358]];
    const r = map.getContainer().getBoundingClientRect();
    for (const c of stops) {
      map.jumpTo({ center: c, zoom: 13 });
      await new Promise((ok) => setTimeout(ok, 1200));
      const p = map.project(c);
      // The layers the app's own tap looks at (main.js: trains and their
      // rings, then notices), with room to spare: the tap takes anything
      // within 10 px, and a train moves on while this looks. Without the
      // rings, a train some 30 px away passed as "not there" and took the tap.
      const box = [[p.x - 28, p.y - 28], [p.x + 28, p.y + 28]];
      if (!map.queryRenderedFeatures(box, { layers: ["trains", "trains-ring", "incidents"] }).length) return { x: p.x + r.left, y: p.y + r.top };
    }
    return null;
  });
  if (!pt) await fail("every C3 station had a train on it");
  await page.mouse.click(pt.x, pt.y);
  await page.waitForFunction(() => {
    const d = document.getElementById("detail");
    return d && !d.hidden && d.querySelector(".sheet-station");
  }, null, { timeout: 5000 }).catch(() => fail("desktop: the station didn't open in the side panel"));
  console.log("station:", (await page.textContent("#detail")).replace(/\s+/g, " ").slice(0, 200));
  await page.screenshot({ path: `${out}/station.png` });
}

if (errors.length) await fail(`page errors: ${errors.join("; ")}`);
console.log("OK");
await browser.close();
