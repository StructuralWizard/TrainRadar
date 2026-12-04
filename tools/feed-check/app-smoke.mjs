// Browser test of the Android app's web bundle (TARGET=android, with the
// demo data and fixture feeds bundled, like the app's test build):
// - free edition: no enthusiast details (track facts, gradient, spacing);
// - favourites: save a train and a station, the 2-item limit, the panel,
//   kept after a reload;
// - links (?train=…) open the train; no coffee link, no service worker;
// - settings: backup export/import; Pro (with a stand-in for Google Play)
//   unlocks the details and unlimited favourites.
//
//   TARGET=android DIST=dir DATA_DIR=demo/data RT_FIXTURES=demo/rt tools/build-web.sh
//   (cd dir && python3 -m http.server 8090) &
//   node tools/feed-check/app-smoke.mjs http://localhost:8090/ OUT_DIR
import { chromium } from "playwright";

const [url, out = "."] = process.argv.slice(2);
const browser = await chromium.launch();
const context = await browser.newContext({ locale: "es-ES", viewport: { width: 390, height: 780 } });
const page = await context.newPage({ locale: "es-ES" });
const errors = [];
page.on("pageerror", (e) => errors.push(e.message));
const fail = async (msg) => {
  console.error(`FAIL: ${msg}`);
  await page.screenshot({ path: `${out}/app-failure.png` }).catch(() => {});
  await browser.close();
  process.exit(1);
};
const ready = () => page.waitForFunction(() => window.__trainradar?.engine?.positions(Date.now()).length > 0, null, { timeout: 30000 });

await page.goto(url);
await ready();
const live = await page.evaluate(() => {
  const { engine } = window.__trainradar;
  const n = engine.positions(Date.now()).length / 6;
  const out = [];
  for (let i = 0; i < n; i++) {
    const t = JSON.parse(engine.trainJson(i, Date.now()));
    if (t.origin && !t.timetable_only) out.push(t.number);
  }
  return out;
});
if (live.length < 3) await fail(`only ${live.length} matched trains`);

async function openTrain(number) {
  await page.fill("#search-q", number);
  await page.waitForSelector("#search-results li button", { timeout: 5000 });
  await page.click("#search-results li button");
  await page.waitForSelector(".popup .popup-title", { timeout: 5000 });
}

// No Pro sticker without Pro.
if (await page.isVisible("#pro-chip")) await fail("Pro sticker without Pro");

// Free edition: the same train details as the web ("Más datos": origin,
// track…), free in the app too. The trains ahead and behind are cards shown
// only when there is one (docs/design/ui-redesign/PLAN.md, step 4).
await openTrain(live[0]);
await page.waitForFunction(() => /Más datos/.test(document.querySelector(".popup")?.textContent || "") && document.querySelector(".popup .ts-details"), null, { timeout: 8000 })
  .catch(() => fail("free app lacks the train details"));
const text = (await page.textContent(".popup")).replace(/\s+/g, " ");
console.log("popup:", text.slice(0, 200));
if (!text.includes("Retraso")) await fail("popup lacks the delay");

// Favourites: save two trains, the third hits the limit.
await page.click(".popup .fav-btn");
await page.waitForSelector('.popup .fav-btn[aria-pressed="true"]');
await page.click("#detail-close");
await openTrain(live[1]);
await page.click(".popup .fav-btn");
await page.waitForSelector('.popup .fav-btn[aria-pressed="true"]');
await page.click("#detail-close");
await openTrain(live[2]);
await page.click(".popup .fav-btn");
await page.waitForSelector(".popup .fav-full", { timeout: 3000 }).catch(() => fail("no limit message"));
if (await page.$('.popup .fav-btn[aria-pressed="true"]')) await fail("third favourite saved past the limit");
await page.click("#detail-close");

// Kept after a reload, and the app now opens on them (daily trips first);
// the panel lists them (stations, then the usual commutes, then trains:
// two trains here, so the commute offer comes first), and opens one.
await page.reload();
await ready();
await page.waitForSelector("#favs:not([hidden]) #favs-body li", { timeout: 30000 }).catch(() => fail("the app didn't open on the favourites"));
const groups = await page.$$eval("#favs-body .group-h", (h) => h.map((x) => x.id));
if (JSON.stringify(groups) !== JSON.stringify(["favs-commutes-h", "favs-trains-h"])) await fail(`favourites' groups: ${JSON.stringify(groups)}`);
const items = await page.$$eval("#favs-body li", (l) => l.length);
console.log("favourites:", (await page.textContent("#favs-body")).replace(/\s+/g, " "));
if (items !== 2) await fail(`${items} favourites after reload, expected 2`);
await page.click("#favs-trains li button.link");
await page.waitForSelector(".popup .popup-title", { timeout: 5000 }).catch(() => fail("favourite didn't open its train"));
if (!(await page.isHidden("#favs"))) await fail("panel still open");
await page.screenshot({ path: `${out}/app-favourite.png` });

// A link opens its train.
await page.goto(`${url}?train=${live[1]}`);
await ready();
await page.waitForSelector(".popup .popup-title", { timeout: 25000 }).catch(() => fail("?train= link didn't open the train"));
const title = await page.textContent(".popup .popup-title");
if (!title.includes(live[1].replace(/^0+/, ""))) await fail(`link opened ${title}`);

// Más: the Pro tools are listed, tagged "Pro" without it.
await page.click("#tab-more");
const proTags = await page.$$eval("#more-pro .menu-row", (r) => r.map((x) => x.querySelector(".menu-value")?.textContent));
if (proTags.length < 4 || proTags.some((x) => x !== "Pro")) await fail(`Pro rows in Más: ${proTags}`);
// About: no coffee link in the app.
await page.click("#more-about");
if ((await page.textContent("#about")).includes("café")) await fail("coffee link in the app");
const sw = await page.evaluate(() => navigator.serviceWorker?.getRegistrations().then((r) => r.length) ?? 0);
if (sw) await fail("service worker registered in the app bundle");

// Settings: Pro screen (no Play in a browser), backup export and import.
if (await page.isHidden("#about")) {
  await page.click("#tab-more");
  await page.click("#more-about");
}
await page.click("#settings-btn");
await page.waitForSelector("#pro-state");
const settings = (await page.textContent("#settings")).replace(/\s+/g, " ");
console.log("settings:", settings.slice(0, 160));
if (!settings.includes("versión gratuita")) await fail("Pro state missing");
const [download] = await Promise.all([page.waitForEvent("download"), page.click("#backup-export")]);
const backupPath = `${out}/${download.suggestedFilename()}`;
await download.saveAs(backupPath);
if (!/^trainradar-backup-\d{8}\.json$/.test(download.suggestedFilename())) await fail(`backup named ${download.suggestedFilename()}`);
const { readFile, writeFile } = await import("node:fs/promises");
const saved = JSON.parse(await readFile(backupPath, "utf8"));
if (saved.app !== "trainradar" || saved.favourites.length !== 2) await fail(`backup content ${JSON.stringify(saved).slice(0, 200)}`);
await writeFile(`${out}/bad.json`, '{"app":"other"}');
await page.setInputFiles("#import-file", `${out}/bad.json`);
await page.waitForSelector("#settings-msg");
if (!(await page.textContent("#settings-msg")).includes("no es una copia")) await fail("bad backup accepted");
await page.setInputFiles("#import-file", backupPath);
await page.waitForFunction(() => /Importado: 0/.test(document.getElementById("settings-msg")?.textContent || ""));

// Pro (a stand-in for Google Play): details and unlimited favourites.
const pro = await browser.newContext({ locale: "es-ES", viewport: { width: 390, height: 780 } });
await pro.addInitScript(() => {
  const owned = { pro_monthly: true };
  const product = (id) => ({ id, title: id, owned: !!owned[id], getOffer: () => ({ pricingPhases: [{ price: "1,99 €" }], order: async () => {} }) });
  const when = { approved: () => when, finished: () => when, productUpdated: () => when, receiptUpdated: () => when };
  window.CdvPurchase = {
    ProductType: { PAID_SUBSCRIPTION: "s", CONSUMABLE: "c", NON_CONSUMABLE: "n" },
    Platform: { GOOGLE_PLAY: "g" },
    ErrorCode: {},
    store: {
      register() {}, when: () => when, error() {}, initialize: async () => [], get: product,
      localTransactions: [{ products: [{ id: "pro_monthly" }], isAutoRenewing: true }],
      restorePurchases: async () => {}, manageSubscriptions() {}, update: async () => {},
    },
  };
});
// …and for the app's own plugin (alerts, widget), recording its calls.
await pro.addInitScript(() => {
  const calls = [];
  window.__nativeCalls = calls;
  window.Capacitor = {
    isNativePlatform: () => true,
    Plugins: {
      TrainRadar: {
        setAlerts: async (o) => calls.push(["setAlerts", o]),
        requestNotifications: async () => (calls.push(["requestNotifications"]), { granted: true }),
        notify: async (o) => calls.push(["notify", o]),
        refreshWidget: async () => calls.push(["refreshWidget"]),
      },
    },
  };
});
const pp = await pro.newPage({ locale: "es-ES" });
/** The Más tab (where the Pro tools are), opened if it isn't. */
const toMore = async () => {
  if (await pp.isHidden("#more")) await pp.click("#tab-more");
  await pp.waitForSelector("#more:not([hidden]) #more-pro");
};
/** The commute screen (Pro), from the Más tab. */
const openCommute = async () => {
  await toMore();
  await pp.click("#commute-btn");
  await pp.waitForSelector("#commute:not([hidden])");
};
// The history API (absent from the static bundle): made-up days.
await pp.route("**/v1/history/**", (route) => {
  const u = new URL(route.request().url());
  const n = Number(u.searchParams.get("days")) || 7;
  const dates = Array.from({ length: n }, (_, i) => new Date(Date.now() - (n - i) * 86_400_000).toISOString().slice(0, 10));
  const kind = u.pathname.split("/")[3];
  const products = ["CERCANIAS", "AVE", "ALVIA", "MD", "AVLO", "AVANT", "REGIONAL", "INTERCITY"];
  const body = kind === "train"
    ? { runs: dates.map((date, i) => ({ date, arr_delay_min: i % 9, cancelled: false })) }
    : { days: dates.flatMap((date) => products.map((product) => ({ date, product, trips: 20, on_time: 17, late_5: 3, late_15: 1, cancelled: 0, median_delay: 2 }))) };
  route.fulfill({ contentType: "application/json", body: JSON.stringify(body) });
});
pp.on("pageerror", (e) => errors.push(e.message));
await pp.goto(url);
await pp.waitForFunction(() => window.__trainradar?.engine?.positions(Date.now()).length > 0, null, { timeout: 30000 });
await pp.fill("#search-q", live[0]);
await pp.waitForSelector("#search-results li button");
await pp.click("#search-results li button");
await pp.waitForSelector(".popup .popup-title");
await pp.waitForFunction(() => /Tren anterior|Vía/.test(document.querySelector(".popup")?.textContent || ""), null, { timeout: 8000 })
  .catch(() => fail("Pro lost the train details"));
for (const n of live.slice(0, 3)) {
  await pp.click("#detail-close").catch(() => {});
  await pp.fill("#search-q", n);
  await pp.waitForSelector("#search-results li button");
  await pp.click("#search-results li button");
  await pp.click(".popup .fav-btn");
  await pp.waitForSelector('.popup .fav-btn[aria-pressed="true"]', { timeout: 3000 }).catch(() => fail(`Pro couldn't save favourite ${n}`));
}
// Pro history: 30 days unlocked.
await pp.click("#history-open").catch(() => fail("no history link in the Pro popup"));
await pp.waitForSelector("#history-body .history-chart rect");
await pp.click("#history-body button:text-is('30 días')");
await pp.waitForFunction(() => document.querySelectorAll("#history-body .history-chart rect").length === 30, null, { timeout: 5000 })
  .catch(() => fail("Pro didn't get 30 days of history"));
await pp.click("#history-close");
if (!(await pp.$(".popup .trip-btn"))) {
  await pp.fill("#search-q", live[2]);
  await pp.waitForSelector("#search-results li button");
  await pp.click("#search-results li button");
  await pp.waitForSelector(".popup .trip-btn");
}

// My trips: log the open train, stop it, claim summary, CSV and image.
await pp.click(".popup .trip-btn");
await pp.waitForSelector('.popup .trip-btn[aria-pressed="true"]', { timeout: 3000 }).catch(() => fail("trip not logged"));
await pp.click(".popup .trip-btn"); // stop: the trip ends
await pp.waitForSelector('.popup .trip-btn[aria-pressed="false"]');
await pp.click("#detail-close");
await pp.click("#tab-more");
await pp.click("#more-about");
await pp.click("#settings-btn");
await pp.waitForSelector("#pro-state.pro-on");
console.log("pro:", await pp.textContent("#pro-state"));
if (!(await pp.isVisible("#pro-chip"))) await fail("no Pro sticker with Pro");
await toMore();
// Delay alerts: on → permission asked, background check scheduled, config
// stored for it; favourites refreshed the widget.
await pp.click("#alerts-btn");
await pp.waitForSelector('#alerts-btn[aria-pressed="true"]', { timeout: 3000 }).catch(() => fail("alerts didn't turn on"));
const native = await pp.evaluate(() => ({ calls: window.__nativeCalls.map((c) => c[0]), cfg: JSON.parse(localStorage.getItem("alert-config") || "{}") }));
console.log("native:", JSON.stringify(native));
if (!native.calls.includes("requestNotifications") || !native.calls.includes("setAlerts")) await fail("alerts not scheduled");
if (!native.calls.includes("refreshWidget")) await fail("saving a favourite didn't refresh the widget");
// The list widgets' settings (WidgetStore.appConfig): the live API and the language.
const widgetCfg = await pp.evaluate(() => JSON.parse(localStorage.getItem("widget-config") || "{}"));
if (widgetCfg.lang !== "es" || typeof widgetCfg.apiBase !== "string") await fail(`widget config: ${JSON.stringify(widgetCfg)}`);
if (native.cfg.enabled !== true || native.cfg.minor !== 5 || native.cfg.major !== 15) await fail(`alert config ${JSON.stringify(native.cfg)}`);
await pp.click("#trips-btn");
await pp.waitForSelector(".trips-list li");
console.log("trips:", (await pp.textContent("#trips-body")).replace(/\s+/g, " ").slice(0, 200));
await pp.click(".trips-list li button:text-is('Reclamar')");
await pp.waitForSelector("#claim-text");
const claim = await pp.textContent("#claim-text");
if (!/^Tren .+ Llegada prevista/.test(claim)) await fail(`claim text: ${claim}`);
if (!(await pp.$('a[href="https://www.renfe.com/es/es/ayuda/compromiso-puntualidad"]'))) await fail("no link to Renfe's punctuality commitment");
const [csv] = await Promise.all([pp.waitForEvent("download"), pp.click("#trips-csv")]);
await csv.saveAs(`${out}/trips.csv`);
const csvText = await readFile(`${out}/trips.csv`, "utf8");
if (csvText.trim().split("\n").length !== 2) await fail(`trips CSV: ${csvText}`);
if (!csvText.startsWith("fecha;tren;origen;destino;")) await fail(`trips CSV headings: ${csvText.split("\n")[0]}`);
const [png] = await Promise.all([pp.waitForEvent("download"), pp.click(".trips-list li button:text-is('Imagen')")]);
if (!png.suggestedFilename().endsWith(".png")) await fail(`card named ${png.suggestedFilename()}`);
await png.saveAs(`${out}/trip-card.png`);
await pp.screenshot({ path: `${out}/app-trips.png` });

// Commute mode: a saved commute opens on its next trains at start.
const pair = await pp.evaluate(() => {
  const { engine } = window.__trainradar;
  const st = JSON.parse(engine.stationsGeoJson()).features.map((f) => ({ id: f.properties.id, name: f.properties.name, lon: f.geometry.coordinates[0], lat: f.geometry.coordinates[1] }));
  for (const a of st) for (const b of st) if (a.id !== b.id && JSON.parse(engine.commuteJson(a.id, b.id, Date.now(), 3 * 3600, 8)).length) return { from: a, to: b };
  return null;
});
if (!pair) await fail("no commute in the demo data");
await pp.evaluate((c) => localStorage.setItem("commute", JSON.stringify(c)), pair);
await pp.reload();
await pp.waitForSelector("#commute:not([hidden]) #commute-body li", { timeout: 30000 }).catch(() => fail("commute didn't open at start"));
console.log("commute:", (await pp.textContent("#commute-body")).replace(/\s+/g, " ").slice(0, 160));
await pp.screenshot({ path: `${out}/app-commute.png` });

// Several commutes (Pro): tabs, the last used one opens, switching works.
const back = { from: pair.to, to: pair.from };
await pp.evaluate((s) => localStorage.setItem("commute", JSON.stringify(s)), { v: 2, list: [pair, back], active: 1, draft: null });
await pp.reload();
await pp.waitForSelector("#commute:not([hidden]) .commute-tabs button", { timeout: 30000 }).catch(() => fail("commute tabs didn't show"));
const tabs = await pp.$$eval("#commute .commute-tabs button", (b) => b.map((x) => [x.textContent, x.getAttribute("aria-pressed")]));
if (tabs.length !== 2 || tabs[1][1] !== "true") await fail(`commute tabs: ${JSON.stringify(tabs)}`);
await pp.click("#commute .commute-tabs button >> nth=0");
await pp.waitForFunction((name) => document.querySelector("#commute-body strong")?.textContent.startsWith(name), pair.from.name, { timeout: 5000 }).catch(() => fail("switching commute didn't change the board"));
const savedActive = await pp.evaluate(() => JSON.parse(localStorage.getItem("commute")).active);
if (savedActive !== 0) await fail(`active commute not saved: ${savedActive}`);
console.log("commutes:", tabs.map((t) => t[0]).join(" | "));
await pp.screenshot({ path: `${out}/app-commutes.png` });
// …also in Favoritos: tapping one opens it.
await pp.click("#commute-close");
await pp.click("#tab-favs");
await pp.waitForSelector("#favs:not([hidden]) #favs-commutes li", { timeout: 5000 }).catch(() => fail("commutes not in Favoritos"));
const favCommutes = await pp.$$eval("#favs-commutes li", (l) => l.map((x) => x.textContent));
if (favCommutes.length !== 2) await fail(`Favoritos commutes: ${favCommutes}`);
await pp.screenshot({ path: `${out}/app-favs-commutes.png` });
await pp.click("#favs-commutes li:nth-child(2) button");
await pp.waitForFunction((name) => !document.getElementById("commute").hidden && document.querySelector("#commute-body strong")?.textContent.startsWith(name), back.from.name, { timeout: 5000 }).catch(() =>
  fail("commute from Favoritos didn't open"),
);

// Replay (Pro): a made-up hour of three trains moving, served for any hour
// asked (the recorder writes these files in production).
await pp.route("**/replay/**", async (route) => {
  const url = route.request().url();
  if (url.endsWith("/replay/first.json")) {
    const h = new Date(Date.now() - 6 * 3_600_000).toISOString().slice(0, 13);
    return route.fulfill({ contentType: "application/json", body: JSON.stringify({ hour: h }) });
  }
  const m = url.match(/replay\/(\d{4}-\d\d-\d\d)\/(\d\d)\.json\.gz/);
  if (!m) return route.fulfill({ status: 404, body: "" });
  const t0 = Date.parse(`${m[1]}T${m[2]}:00:00Z`) / 1000;
  const frames = [];
  for (let k = 0; k < 60; k++) {
    frames.push([t0 + k * 60, [[0, -370000, 4030000 + k * 100, 180, 60, 8], [1, -369000, 4032000, 0, 700, 8], [2, -120000, 4110000 - k * 300, 225, 1200, 16]]]);
  }
  const doc = { v: 1, hour: `${m[1]}T${m[2]}`, trains: [["a", "C3", "20047", "Aranjuez"], ["b", "C3", "21047", "Atocha"], ["c", "AVE", "03001", "Barcelona-Sants"]], frames };
  return route.fulfill({ contentType: "application/json", body: JSON.stringify(doc) });
});
await toMore();
await pp.screenshot({ path: `${out}/app-more-pro.png` });
await pp.click("#replay-btn");
await pp.waitForSelector("#replay-bar:not([hidden]) #replay-play", { timeout: 5000 }).catch(() => fail("replay controls didn't show"));
await pp.waitForFunction(() => /Moviola · .* · 3 trenes · 2 con retraso/.test(document.getElementById("stats").textContent), null, { timeout: 10000 }).catch(async () =>
  fail(`replay stats: ${await pp.textContent("#stats")}`),
);
const at0 = await pp.inputValue("#replay-time");
await pp.click("#replay-bar button:text-is('×300')");
await pp.click("#replay-play");
await pp.waitForFunction((t) => document.getElementById("replay-time").value !== t, at0, { timeout: 10000 }).catch(() => fail("replay didn't play"));
await pp.click("#replay-play"); // pause
// ⏪ / ⏩: five minutes back and forward.
const mins = (v) => Number(v.slice(0, 2)) * 60 + Number(v.slice(3, 5));
const before = await pp.inputValue("#replay-time");
await pp.click("#replay-back");
await pp.waitForFunction((t) => document.getElementById("replay-time").value !== t, before, { timeout: 5000 }).catch(() => fail("⏪ didn't go back"));
const stepped = await pp.inputValue("#replay-time");
if ((mins(before) - mins(stepped) + 1440) % 1440 !== 5) await fail(`⏪: ${before} → ${stepped}`);
await pp.click("#replay-fwd");
await pp.waitForFunction((t) => document.getElementById("replay-time").value === t, before, { timeout: 5000 }).catch(() => fail("⏩ didn't go forward"));
// Phone dark mode: map popups (the replay's train) dark, text light.
await pp.emulateMedia({ colorScheme: "dark" });
const darkPop = await pp.evaluate(() => {
  const d = Object.assign(document.createElement("div"), { className: "maplibregl-popup-content" });
  d.append(Object.assign(document.createElement("div"), { className: "popup", textContent: "x" }));
  document.body.append(d);
  const out = [getComputedStyle(d).backgroundColor, getComputedStyle(d.firstChild).color];
  d.remove();
  return out;
});
await pp.emulateMedia({ colorScheme: "light" });
if (darkPop[0] !== "rgb(17, 24, 39)" || darkPop[1] !== "rgb(243, 244, 246)") await fail(`dark popup colours: ${darkPop}`);
console.log("replay:", await pp.textContent("#stats"), "| from", at0, "to", await pp.inputValue("#replay-time"));
await pp.screenshot({ path: `${out}/app-replay.png` });
// An hour with no file: no trains, and it says so.
await pp.route("**/replay/2020-**", (r) => r.fulfill({ status: 404, body: "" }));
await pp.click("#replay-live");
await pp.waitForFunction(() => !/Moviola/.test(document.getElementById("stats").textContent), null, { timeout: 10000 }).catch(() => fail("didn't go back to live"));
if (!(await pp.isHidden("#replay-bar"))) await fail("replay bar still showing");

// Add a commute by searching (Pro): origin, destination, save.
await pp.click("#commute-close", { timeout: 2000 }).catch(() => {});
await openCommute();
const commutesBefore = await pp.$$eval("#commute-body .commute-tabs button", (b) => b.length).catch(() => 0);
await pp.click("#commute-add-btn");
await pp.fill("#commute-add-from", "calatay");
await pp.click("#commute-add-from-sugg button >> nth=0").catch(() => fail("no origin suggestions"));
if (!(await pp.isDisabled("#commute-add-save"))) await fail("save enabled with one end");
await pp.fill("#commute-add-to", "zaragoza deli");
await pp.click("#commute-add-to-sugg button >> nth=0").catch(() => fail("no destination suggestions"));
await pp.click("#commute-add-save");
await pp.waitForFunction(() => /Calatayud → Zaragoza-Delicias/.test(document.getElementById("commute-body").textContent), null, { timeout: 5000 }).catch(async () =>
  fail(`commute not added: ${await pp.textContent("#commute-body")}`),
);
console.log("commute added:", commutesBefore, "→", await pp.$$eval("#commute-body .commute-tabs button", (b) => b.length));
await pp.screenshot({ path: `${out}/app-commute-added.png` });
await pp.click("#commute-close");

// Journeys with changes (plan journeys): Zaragoza → Pinto needs the AVE
// and a Cercanías at Atocha; "Guardar" (Pro) keeps those trains on the
// commute, with days and alerts that survive a reload.
await pp.fill("#search-q", "zaragoza a pinto");
await pp.click("#search-route-go").catch(() => fail("no origin → destination row for Zaragoza → Pinto"));
await pp.waitForSelector('#route:not([hidden]) .journey-row[data-changes="1"]', { timeout: 10000 }).catch(async () => fail(`no journey with a change: ${await pp.textContent("#route-body")}`));
await pp.click('#route .journey-row[data-changes="1"] >> nth=0');
await pp.waitForSelector("#route .journey[open] .journey-change");
await pp.screenshot({ path: `${out}/app-journey.png` });
await pp.click("#route .journey[open] .journey-save");
await pp.waitForSelector("#commute:not([hidden]) #journey-saved", { timeout: 5000 }).catch(async () => fail(`journey not saved: ${await pp.textContent("#commute-body").catch(() => "")}`));
const savedLegs = await pp.$$eval("#journey-saved .journey-leg", (l) => l.length);
if (savedLegs !== 2) await fail(`saved journey legs: ${savedLegs}`);
if (!/Guardado en tus trayectos/.test(await pp.textContent("#commute-body"))) await fail("no saved note");
// A day it doesn't run yet (its default depends on the day the test runs).
const offDay = await pp.$eval("#journey-saved .journey-days", (g) => g.querySelector('button[aria-pressed="false"]')?.dataset.day);
await pp.click(`#journey-saved .journey-days button[data-day="${offDay}"]`);
await pp.click('#journey-saved input[data-kind="platform"]');
await pp.selectOption("#journey-remind", "45");
await pp.reload();
await pp.waitForFunction(() => window.__trainradar?.engine, null, { timeout: 30000 });
const keptJourney = await pp.evaluate(() => {
  const s = JSON.parse(localStorage.getItem("commute"));
  return s.list[s.active].journey;
});
console.log("journey saved:", JSON.stringify({ legs: keptJourney?.legs.map((l) => `${l.route} ${l.number} ${l.dep}`), days: keptJourney?.days, remind: keptJourney?.remind, notify: keptJourney?.notify }));
if (!keptJourney || keptJourney.legs.length !== 2 || !keptJourney.days.includes(Number(offDay)) || keptJourney.remind !== 45 || keptJourney.notify.platform !== false || keptJourney.notify.delay !== true)
  await fail("saved journey settings not kept");
await pp.waitForSelector("#commute:not([hidden]) #journey-saved", { timeout: 30000 }).catch(() => fail("saved journey not shown at start"));
await pp.$eval("#journey-saved", (e) => e.scrollIntoView());
await pp.screenshot({ path: `${out}/app-journey-saved.png` });
await pp.click("#journey-forget");
await pp.waitForFunction(() => !document.getElementById("journey-saved"), null, { timeout: 5000 }).catch(() => fail("forgetting the trains didn't"));
await pp.click("#commute-close");

// Notices history (Pro): a past day's notices from the recorder's file.
await pp.route("**/notices/**", (route) => {
  const url = route.request().url();
  if (url.endsWith("/notices/first.json")) return route.fulfill({ contentType: "application/json", body: JSON.stringify({ day: "2026-11-05" }) });
  const m = url.match(/notices\/(\d{4}-\d\d-\d\d)\.json/);
  if (!m || m[1] === "2026-11-06") return route.fulfill({ status: 404, body: "" });
  const s = Date.parse(`${m[1]}T08:00:00Z`) / 1000;
  const notices = [{ id: "n1", text: `Obras en Atocha (${m[1]})`, kind: "works", tags: [], lines: ["C3"], nucleos: [], stops: [{ id: "18000", name: "Madrid-Atocha", lat: 40.406, lon: -3.69 }], from: s, until: null, seen: [s, s + 3600] }];
  return route.fulfill({ contentType: "application/json", body: JSON.stringify({ v: 1, day: m[1], notices }) });
});
await pp.click("#tab-incidents");
await pp.click("#notices-history-btn", { timeout: 5000 }).catch(() => fail("no notices history button"));
await pp.waitForFunction(() => /Obras en Atocha/.test(document.getElementById("inc-body").textContent), null, { timeout: 5000 }).catch(async () => fail(`notices history: ${await pp.textContent("#inc-body")}`));
if ((await pp.getAttribute("#notices-day", "min")) !== "2026-11-05") await fail("notices history: first day not used");
await pp.fill("#notices-day", "2026-11-06");
await pp.waitForFunction(() => /No hay avisos registrados ese día/.test(document.getElementById("inc-body").textContent), null, { timeout: 5000 }).catch(() => fail("empty day not explained"));
await pp.fill("#notices-day", "2026-11-07");
await pp.waitForFunction(() => /Obras en Atocha \(2026-11-07\)/.test(document.getElementById("inc-body").textContent), null, { timeout: 5000 }).catch(() => fail("day change didn't load"));
console.log("notices history:", (await pp.textContent("#inc-body")).replace(/\s+/g, " ").slice(0, 160));
await pp.screenshot({ path: `${out}/app-notices-history.png` });
await pp.click("#notices-live");
await pp.waitForSelector("#notices-history-btn");
await pp.click("#tab-incidents"); // back to the map

// Search (Pro): a train number not on the map offers its history.
await pp.click("#commute-close", { timeout: 2000 }).catch(() => {});
await pp.fill("#search-q", "99999");
await pp.waitForSelector("#search-history", { timeout: 5000 }).catch(() => fail("no history row for a train not on the map"));
console.log("search off map:", (await pp.textContent("#search-history")).replace(/\s+/g, " "));
await pp.click("#search-history");
await pp.waitForSelector("#history:not([hidden]) #hist-since", { timeout: 10000 }).catch(() => fail("history of a train not on the map didn't open"));
await pp.click("#history-close");

// Saved / recording buttons: readable (not coloured text on the pressed blue).
const pressedBg = await pp.evaluate(() => {
  const b = Object.assign(document.createElement("button"), { className: "pill small fav-btn", type: "button" });
  b.setAttribute("aria-pressed", "true");
  const wrap = Object.assign(document.createElement("div"), { className: "popup-actions" });
  wrap.append(b);
  document.body.append(wrap);
  const cs = getComputedStyle(b);
  const out = [cs.backgroundColor, cs.color];
  wrap.remove();
  return out;
});
if (pressedBg[0] !== "rgb(240, 253, 244)" || pressedBg[1] !== "rgb(22, 101, 52)") await fail(`saved button colours: ${pressedBg}`);

// Delays list (Pro): "All" or one commute's trains only, remembered.
await pp.click("#commute-close", { timeout: 2000 }).catch(() => {});
await pp.click("#tab-map"); // phone: back to the map, then expand the home sheet
// "All" lists the delayed trains on screen: the whole country in view, so a
// commute's delayed trains (wherever they are) are among them. (Zoomed in,
// one near Córdoba wasn't in "All" at some hours and the check below failed.)
await pp.evaluate(() => window.__trainradar.map.jumpTo({ center: [-3.7, 40.2], zoom: 4.5 }));
await pp.waitForTimeout(1500);
  await pp.click(".bucket-major");
  await pp.waitForTimeout(400);
await pp.waitForSelector("#delayed-filter:not([hidden]) button", { timeout: 5000 }).catch(() => fail("delays filter didn't show"));
const chips = await pp.$$eval("#delayed-filter button", (b) => b.map((x) => x.textContent));
console.log("delays filter:", chips.join(" | "));
// "Todos" + each saved commute (two seeded, one added above, one saved
// from a journey).
const savedCommutes = await pp.evaluate(() => (JSON.parse(localStorage.getItem("commute") || "{}").list || []).length);
if (chips.length !== savedCommutes + 1 || savedCommutes !== 4 || chips[0] !== "Todos") await fail(`delays filter: ${JSON.stringify(chips)} (${savedCommutes} commutes saved)`);
const allLate = await pp.$$eval("#delayed-list li", (l) => l.map((x) => x.textContent));
await pp.click("#delayed-filter button >> nth=1");
const onlyLate = await pp.$$eval("#delayed-list li", (l) => l.map((x) => x.textContent));
if (!onlyLate.length || !onlyLate.every((x) => allLate.includes(x) || /Ningún tren de/.test(x))) await fail(`commute delays: ${JSON.stringify(onlyLate)}`);
if ((await pp.evaluate(() => localStorage.getItem("delayed-filter"))) !== `${pair.from.id}>${pair.to.id}`) await fail("delays filter not remembered");
console.log("delays:", allLate.length, "all,", onlyLate.length, "on", chips[1]);
await pp.screenshot({ path: `${out}/app-delays-commute.png` });
await pp.click("#delayed-filter button >> nth=0");
await pp.click("#tab-map");

// Notices: "All", "My favourites and commutes", or one commute (Pro), remembered.
await pp.click("#tab-incidents");
await pp.waitForSelector("#inc-commutes button", { timeout: 5000 }).catch(() => fail("notices filter didn't show"));
const allNotices = await pp.$$eval("#inc-body ul.incidents > li", (l) => l.length);
await pp.click("#inc-mine");
const mineNotices = await pp.$$eval("#inc-body ul.incidents > li", (l) => l.length);
const mineMsg = await pp.$$eval("#inc-body p.muted", (p) => p.some((x) => /favoritos ni trayectos/.test(x.textContent)));
if (mineNotices > allNotices || (!mineNotices && !mineMsg)) await fail(`my notices: ${mineNotices} of ${allNotices}`);
await pp.click("#inc-commutes button >> nth=2");
const commuteNotices = await pp.$$eval("#inc-body ul.incidents > li", (l) => l.length);
const noneMsg = await pp.$$eval("#inc-body p.muted", (p) => p.some((x) => /Ningún aviso de Renfe en/.test(x.textContent)));
if (commuteNotices > allNotices || (!commuteNotices && !noneMsg)) await fail(`commute notices: ${commuteNotices} of ${allNotices}`);
await pp.click("#inc-close");
await pp.click("#tab-incidents");
const pressed = await pp.$eval("#inc-commutes button >> nth=2", (b) => b.getAttribute("aria-pressed")).catch(() => null);
if (pressed !== "true") await fail("notices filter not remembered");
console.log("notices:", allNotices, "all,", mineNotices, "mine,", commuteNotices, "on the commute");
await pp.click("#inc-commutes button >> nth=0");

if (errors.length) await fail(`page errors: ${errors.join("; ")}`);
console.log("OK");
await browser.close();
