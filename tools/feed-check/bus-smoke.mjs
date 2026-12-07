// Browser test of UK buses, Buses mode (docs/plan-buses.md B1), on the UK
// demo (tools/demo-uk.sh) with a stand-in for the buses Worker: the page's
// config is served with busBase pointing at /bus-stub/, whose tiles this
// script answers (two buses at Trafalgar Square, route 38 and 73).
// - Spain: no Trains / Buses switch;
// - the UK: the switch, Trains first, and a one-time tip;
// - Buses: the trains' markers, railway lines, stations and notices
//   hidden; zoomed out, "zoom in" and no tiles
//   asked; zoomed in, the tiles around the view asked and the buses drawn,
//   with route numbers from zoom 15, and the routes' lines under them;
// - tapping a bus opens its card (route, operator, "only this route"),
//   which dims the other route and shows "Route 38 ✕";
// - the choice is kept; Trains brings the trains back.
//
//   tools/demo-uk.sh
//   DATA=demo/data FIXTURES=demo/rt node tools/dev-server.mjs &
//   node tools/feed-check/bus-smoke.mjs http://localhost:8080/ OUT_DIR
import { chromium } from "playwright";

const [url, out = "."] = process.argv.slice(2);
const browser = await chromium.launch();
const page = await browser.newPage({ locale: "es-ES", viewport: { width: 390, height: 780 } });
const errors = [];
page.on("pageerror", (e) => errors.push(e.message));
const fail = async (msg) => {
  console.error(`FAIL: ${msg}`);
  await page.screenshot({ path: `${out}/bus-failure.png` }).catch(() => {});
  await browser.close();
  process.exit(1);
};
const check = (ok, msg) => (ok ? console.log(`ok: ${msg}`) : fail(msg));

const asked = [];
const NOW_S = () => Math.round(Date.now() / 1000);
await page.route("**/js/config.js*", async (route) => {
  const r = await route.fetch();
  const body = (await r.text()).replace('busBase: ""', 'busBase: "/bus-stub/"');
  await route.fulfill({ response: r, body });
});
await page.route("**/bus-stub/v1/tile/**", (route) => {
  const [x, y] = new URL(route.request().url()).pathname.split("/").slice(-2).map(Number);
  asked.push(`${x}/${y}`);
  const b =
    x === 1023 && y === 681
      ? [
          ["V1", "38", -0.1281, 51.508, 90, NOW_S() - 20, "VJ1", "R38", "Arriva London"],
          ["V2", "73", -0.1275, 51.5083, 180, NOW_S() - 40, "VJ2", "R73", "Stagecoach"],
          // In the same tile but two kilometres off, out of the view: not counted as on the map.
          ["V3", "25", -0.1, 51.5, 0, NOW_S() - 30, "", "R25", "Stagecoach"],
        ]
      : [];
  route.fulfill({ contentType: "application/json", body: JSON.stringify({ at: NOW_S(), z: 11, x, y, b }) });
});

// The routes' lines (weekly): the 38 and the 73 across Trafalgar Square.
await page.route("**/bus-stub/v1/lines/**", (route) => {
  const [x, y] = new URL(route.request().url()).pathname.split("/").slice(-2).map(Number);
  const l = x === 1023 && y === 681 ? [[0, -12900, 5150800, 200, 0, 200, 10], [1, -12750, 5150700, 0, 200, 0, 200]] : [];
  // A stop both routes call at, west of the buses; one only the 38's.
  const st = x === 1023 && y === 681 ? [["490S1", "Trafalgar Square (Stop S)", -12900, 5150760, 0, 1], ["490S2", "Pall Mall", -12950, 5150650, 0], ["490S3", "Victoria Street", -13600, 5150350, 0]] : [];
  route.fulfill({ contentType: "application/json", body: JSON.stringify({ z: 11, x, y, r: [["38", "Arriva London"], ["73", "Stagecoach"]], l, s: st }) });
});

// The stop's next departures (weekly timetable): a 38 in 5 minutes, a 73 in 12.
const stopAsked = [];
await page.route("**/bus-stub/v1/stop/**", (route) => {
  stopAsked.push(new URL(route.request().url()).pathname);
  const now = NOW_S();
  // The 38's is the trip bus V1 is running (VJ1, below): a live estimate.
  const d = [[now + 300, 0, 0, "VJ1"], [now + 720, 1, 1, "T73"]];
  route.fulfill({ contentType: "application/json", body: JSON.stringify({ id: "490S1", at: now, r: [["38", "Arriva London"], ["73", "Stagecoach"]], h: ["Victoria", "Oxford Circus"], d }) });
});

// Bus V1's trip (VJ1): from the east to the stop (2 minutes), then Pall
// Mall (2 more), timetabled so that V1, 70 % of the way to the stop, is
// 4 minutes late. Seconds after today's midnight in London (GMT or BST).
const tripAsked = [];
await page.route("**/bus-stub/v1/trip/**", (route) => {
  const id = decodeURIComponent(new URL(route.request().url()).pathname.split("/").pop());
  tripAsked.push(id);
  if (id !== "VJ1") return route.fulfill({ status: 404, contentType: "application/json", body: '{"error":"no such trip"}' });
  const today = new Date().toLocaleDateString("en-CA", { timeZone: "Europe/London" });
  const noon = Date.parse(`${today}T12:00:00Z`);
  const offset = (Date.parse(new Date(noon).toLocaleString("sv-SE", { timeZone: "Europe/London" }).replace(" ", "T") + "Z") - noon) / 1000;
  const midnight = noon / 1000 - offset - 12 * 3600;
  const t0 = NOW_S() - 20 - 240 - 84 - midnight; // V1's fix, less its 4 minutes, less 70 % of the first 2 minutes
  const s = [["490S0", t0, -12600, 5150800], ["490S1", t0 + 120, -12900, 5150760], ["490S2", t0 + 240, -12950, 5150650], ["490S3", t0 + 480, -13600, 5150350]];
  route.fulfill({ contentType: "application/json", body: JSON.stringify({ id, r: ["38", "Arriva London"], h: "Victoria", m: 1, base: today, s }) });
});

// Places by name (backend-bus/src/places.js): a postcode and a street.
const placesAsked = [];
await page.route("**/bus-stub/v1/places*", (route) => {
  const u = new URL(route.request().url());
  placesAsked.push(u.search);
  const q = (u.searchParams.get("q") || "").toLowerCase();
  const p = q.startsWith("sw1e") ? [["SW1E 5", 4, "", -0.136, 51.5035]] : q.startsWith("vict") ? [["Victoria Street", 3, "London", -0.1362, 51.5034]] : [];
  route.fulfill({ contentType: "application/json", body: JSON.stringify({ q, p }) });
});
// Where the routes are, for the map zoomed out: London's tile, busy.
// London's notices: the 73 is on diversion (TfL's words stay in English).
await page.route("**/bus-stub/v1/notices", (route) =>
  route.fulfill({ contentType: "application/json", body: JSON.stringify({ at: Math.floor(Date.now() / 1000), r: { 73: [["diversion", "OXFORD STREET, W1: ROUTE 73 is on diversion via Wigmore Street due to works.", Math.floor(Date.now() / 1000) + 5 * 86400]] } }) }),
);
// The search: stops by name and routes by number (backend-bus/src/search.js).
const searchAsked = [];
await page.route("**/bus-stub/v1/search*", (route) => {
  const u = new URL(route.request().url());
  searchAsked.push(u.search);
  const q = (u.searchParams.get("q") || "").toLowerCase();
  const body = q.startsWith("traf") ? { q, s: [["490S1", "Trafalgar Square (Stop S)", -0.129, 51.5076]], r: [] } : q.startsWith("vict") ? { q, s: [["490S3", "Victoria Street", -0.136, 51.5035]], r: [] } : q === "38" ? { q, s: [], r: [["38", "Arriva London", -0.128, 51.508], ["38", "Go North West", -2.24, 53.48]] } : { q, s: [], r: [] };
  route.fulfill({ contentType: "application/json", body: JSON.stringify(body) });
});
await page.route("**/bus-stub/v1/coverage", (route) => route.fulfill({ contentType: "application/json", body: JSON.stringify({ z: 11, t: "1023/681:9 1024/681:4" }) }));

// Spain: no switch.
await page.goto(url);
await page.waitForFunction(() => window.__trainradar?.map, null, { timeout: 30000 }).catch(() => fail("no map"));
check(await page.locator("#mode-switch").isHidden(), "Spain: no Trains / Buses switch");

// The UK: the switch, Trains first, the tip once.
await page.evaluate(() => localStorage.clear());
await page.goto(`${url}?country=uk`);
await page.waitForFunction(() => window.__trainradar?.engine?.positions(Date.now()).length > 0, null, { timeout: 30000 }).catch(() => fail("no UK trains"));
await page.waitForFunction(() => !document.getElementById("mode-switch").hidden, null, { timeout: 10000 }).catch(() => fail("the UK: no switch"));
check((await page.getAttribute("#mode-trains", "aria-pressed")) === "true", "Trains first");
check(await page.locator("#bus-hint").isVisible(), `the one-time tip: ${await page.textContent("#bus-hint")}`);
await page.screenshot({ path: `${out}/bus-1-switch.png` });

// Buses, zoomed out: the hint, no tiles.
await page.evaluate(() => window.__trainradar.map.jumpTo({ center: [-1.5, 52.5], zoom: 7 }));
await page.click("#mode-buses");
await page.waitForTimeout(800);
check((await page.getAttribute("#mode-buses", "aria-pressed")) === "true", "Buses chosen");
const vis = (id) => page.evaluate((i) => window.__trainradar.map.getLayoutProperty(i, "visibility"), id);
check((await vis("trains")) === "none" && (await vis("buses")) === "visible", "the trains' markers hidden, the buses' shown");
const RAIL = ["stations", "station-labels", "lines", "track-md", "incidents"];
const railHidden = async () => (await Promise.all(RAIL.map(vis))).every((v) => v === "none");
check(await railHidden(), "Buses only: railway lines, stations and notices hidden");
const COUNTS = ["#stats", "#live-chip", "#median-chip", "#delayed-list", "#delayed-summary", "#delayed-show", "#delayed-btn"];
const countsHidden = async () => (await Promise.all(COUNTS.map((c) => page.locator(c).isHidden()))).every(Boolean);
check(await countsHidden(), "Buses only: the trains' counts and delays hidden");
check(/zoom|acerca/i.test(await page.textContent("#bus-hint")), `zoomed out: ${await page.textContent("#bus-hint")}`);
check(asked.length === 0, "zoomed out: no tiles asked");
await page.waitForFunction(() => window.__trainradar.map.querySourceFeatures("bus-coverage").length > 0, null, { timeout: 10000 }).catch(() => fail("no shade where the buses are"));
check((await vis("bus-coverage")) === "visible", "zoomed out: a shade where the buses are");
// "Zoom in to see buses" is a button: it zooms to where they show, on the
// map's centre (the message used to appear twice, with nothing to press).
const before = await page.evaluate(() => { const { map } = window.__trainradar; const c = map.getCenter(); return { zoom: map.getZoom(), lon: c.lng, lat: c.lat }; });
await page.click("#bus-zoom-chip");
await page.waitForFunction(() => window.__trainradar.map.getZoom() >= 12 && !window.__trainradar.map.isMoving(), null, { timeout: 8000 }).catch(() => fail("the zoom-in button didn't zoom to the buses"));
const after = await page.evaluate(() => { const { map } = window.__trainradar; const c = map.getCenter(); return { zoom: map.getZoom(), lon: c.lng, lat: c.lat }; });
check(before.zoom < 12 && Math.abs(after.lon - before.lon) < 0.01 && Math.abs(after.lat - before.lat) < 0.01, `zoomed in on the map's centre: ${JSON.stringify(before)} → ${JSON.stringify(after)}`);
await page.waitForTimeout(500);
asked.length = 0;

// Zoomed in on Trafalgar Square: tiles asked, buses drawn.
await page.evaluate(() => window.__trainradar.map.jumpTo({ center: [-0.1278, 51.5081], zoom: 16 }));
await page.waitForFunction(() => (window.__trainradar.map.querySourceFeatures("buses") || []).length >= 2, null, { timeout: 15000 }).catch(() => fail(`no buses drawn; asked ${asked.join(" ")}`));
check(asked.includes("1023/681"), `the tile around the view asked (${[...new Set(asked)].join(" ")})`);
await page.waitForFunction(() => (window.__trainradar.map.querySourceFeatures("bus-lines") || []).length >= 2, null, { timeout: 15000 }).catch(() => fail("no bus lines drawn"));
check((await vis("bus-lines")) === "visible", "the routes' lines drawn under the buses");
check(await page.locator("#bus-hint").isHidden(), "zoomed in: no hint");
// Phone: the home sheet holds the buses' panel (there was none): how many
// buses are on screen, and the routes on screen as chips.
check(await page.locator("#delayed-bus").isVisible(), "phone: a sheet for Buses mode");
await page.waitForFunction(() => document.querySelectorAll("#bus-panel-routes button").length === 2, null, { timeout: 8000 }).catch(async () => fail(`phone: no route chips in the buses' sheet: ${(await page.textContent("#delayed-bus")).slice(0, 200)}`));
const phonePanel = await page.evaluate(() => ({ count: document.querySelector("#delayed-bus .bus-panel-count")?.textContent, routes: [...document.querySelectorAll("#bus-panel-routes button")].map((b) => b.textContent) }));
check(/\b2\b/.test(phonePanel.count || "") && phonePanel.routes.join() === "38,73", `phone: the buses' sheet (${JSON.stringify(phonePanel)})`);
// A route's chip shows only that route; again, every route.
await page.click("#bus-panel-routes button >> nth=1");
await page.waitForTimeout(400);
check((await page.getAttribute("#bus-panel-routes button >> nth=1", "aria-pressed")) === "true" && (await page.locator("#bus-route-chips .bus-route-chip").count()) === 1, "phone: a route's chip in the sheet chooses that route");
await page.click("#bus-panel-routes button >> nth=1");
await page.waitForTimeout(400);
check((await page.locator("#bus-route-chips .bus-route-chip").count()) === 0, "phone: the chip again drops the route");
// Desktop: the buses' panel in place of the delays, and the buses' key.
await page.setViewportSize({ width: 1100, height: 800 });
await page.waitForTimeout(500);
check(await page.locator("#delayed-bus").isVisible(), "desktop: the buses' panel shown");
check(await page.locator("#delayed-list").isHidden(), "desktop: the delays' list hidden");
const panel = await page.textContent("#delayed-bus");
// Only the buses in view are counted (the tile holds a third, two kilometres away).
check(/\b2\b/.test(await page.textContent("#delayed-bus .bus-panel-count")), `the panel counts the buses on screen: ${await page.textContent("#delayed-bus .bus-panel-count")}`);
check(/\d+ (autobuses|buses)/i.test(panel), `desktop: buses counted (${panel.slice(0, 60)})`);
const key = await page.textContent("#legend");
check(/autobús|bus/i.test(key) && !/min/.test(key), `desktop: the buses' key, no delays (${key.slice(0, 80)})`);
await page.screenshot({ path: `${out}/bus-3-desktop.png` });
await page.setViewportSize({ width: 390, height: 780 });
await page.waitForTimeout(300);
await page.waitForTimeout(500);
await page.screenshot({ path: `${out}/bus-2-map.png` });

// Tap the 38.
const at = await page.evaluate(() => {
  const p = window.__trainradar.map.project([-0.1281, 51.508]);
  const r = window.__trainradar.map.getCanvas().getBoundingClientRect();
  return { x: r.left + p.x, y: r.top + p.y };
});
await page.mouse.click(at.x, at.y);
await page.waitForSelector("#detail:not([hidden]) .sheet-bus", { timeout: 10000 }).catch(() => fail("no bus card"));
const card = await page.textContent("#detail .sheet-bus");
check(card.includes("38") && card.includes("Arriva London") && /Bus Open Data Service/.test(card), `the bus card: ${card.slice(0, 120)}`);
// Its trip's timetable gives how late it is and its next stops.
await page.waitForSelector("#detail .sheet-bus .bus-next-list .bus-dep", { timeout: 10000 }).catch(() => fail("no next stops on the bus card"));
await page.waitForFunction(() => /Trafalgar Square/.test(document.querySelector("#detail .bus-next-list")?.textContent || ""), null, { timeout: 10000 }).catch(() => fail("the next stops have no names"));
const pill = (await page.textContent("#detail .sheet-bus .ts-pill")).trim();
const nextStops = await page.$$eval("#detail .sheet-bus .bus-next-list .bus-dep", (r) => r.map((x) => x.textContent));
check(/^\+[345]$/.test(pill), `the bus is about 4 minutes late: ${pill}`);
check(nextStops.length === 3 && nextStops[2].includes("Victoria Street") && nextStops[0].includes("Trafalgar Square (Stop S)") && nextStops[1].includes("Pall Mall"), `its next stops: ${nextStops.join(" | ")}`);
check((await page.textContent("#detail .sheet-bus")).includes("Victoria"), "its destination");
check(tripAsked.includes("VJ1"), `the trip asked: ${tripAsked}`);
// The card's fields: the route's badge, the operator, "towards …", and the
// bus marked on the map and clear of the sheet.
const fields = await page.evaluate(() => {
  const { map } = window.__trainradar;
  const sheet = document.getElementById("detail").getBoundingClientRect();
  const p = map.project([-0.1281, 51.508]);
  const canvas = map.getCanvas().getBoundingClientRect();
  return {
    badge: document.querySelector("#bus-title .line-badge, #bus-title [class*=badge]")?.textContent.trim(),
    meta: document.getElementById("bus-meta")?.textContent,
    towards: document.getElementById("bus-towards")?.textContent,
    halo: JSON.stringify(map.getFilter("bus-halo")),
    busY: Math.round(canvas.top + p.y),
    sheetTop: Math.round(sheet.top),
  };
});
check(fields.badge === "38" && /Arriva London/.test(fields.meta || ""), `the card's route badge and operator: ${JSON.stringify(fields)}`);
check(/Victoria/.test(fields.towards || ""), `the card says where it is going: ${fields.towards}`);
check(/"V1"/.test(fields.halo), `the selected bus has its halo: ${fields.halo}`);
await page.waitForTimeout(1200); // the map settles with the bus above the sheet
const clear = await page.evaluate(() => {
  const { map } = window.__trainradar;
  const p = map.project([-0.1281, 51.508]);
  return map.getCanvas().getBoundingClientRect().top + p.y < document.getElementById("detail").getBoundingClientRect().top;
});
check(clear, "the selected bus stays visible above the sheet");
// A bus whose feed gives no route says so, not a bare "Bus".
const bare = await page.evaluate(async () => {
  const { busSheet } = await import("/js/sheetui.js");
  return busSheet("en", { id: "X", route: "", operator: "", lon: 0, lat: 0, bearing: null, seen: 0 }, {}).querySelector("#bus-title").textContent;
});
check(bare === "Route not given by the operator", `a bus without a route: ${bare}`);
await page.screenshot({ path: `${out}/bus-3-card.png` });
await page.click("#bus-route-btn");
await page.waitForTimeout(300);
const shown = (src) => page.evaluate((s) => [...new Set(window.__trainradar.map.querySourceFeatures(s).map((f) => `${f.properties.r}:${f.properties.c || ""}`))].sort(), src);
const busesShown = await shown("buses");
check(busesShown.length === 2 && busesShown[0].startsWith("38:#") && busesShown[1] === "73:", `route 38's buses in its colour, the 73 faint: ${busesShown}`);
const faint = await page.evaluate(() => window.__trainradar.map.querySourceFeatures("buses").filter((f) => f.properties.dim).map((f) => f.properties.r));
check([...new Set(faint)].join() === "73", `the other route's bus faint: ${faint}`);
const linesShown = await shown("bus-lines");
check(linesShown.length === 1 && linesShown[0].startsWith("38:#"), `only route 38's line, in its colour: ${linesShown}`);
// Tap the faint 73: "Also route 73", then both routes in their own colours.
const at73 = await page.evaluate(() => {
  const p = window.__trainradar.map.project([-0.1275, 51.5083]);
  const r = window.__trainradar.map.getCanvas().getBoundingClientRect();
  return { x: r.left + p.x, y: r.top + p.y };
});
await page.click("#detail .ts-head button >> nth=-1"); // the card's ✕: it covers the 73
await page.waitForTimeout(300);
await page.mouse.click(at73.x, at73.y);
await page.waitForFunction(() => document.querySelector("#detail .sheet-bus")?.textContent.includes("Stagecoach"), null, { timeout: 10000 }).catch(() => fail("no card for the 73"));
check(/73/.test(await page.textContent("#bus-route-btn")) && (await page.getAttribute("#bus-route-btn", "aria-pressed")) === "false", `the 73's card offers to add it: ${await page.textContent("#bus-route-btn")}`);
await page.click("#bus-route-btn");
await page.waitForTimeout(300);
const both = (await shown("bus-lines")).map((x) => x.split(":")[1]);
check(both.length === 2 && both[0] !== both[1] && both.every(Boolean), `two routes, two colours: ${await shown("bus-lines")}`);
check((await page.locator("#bus-route-chips .bus-route-chip").count()) === 2, "a chip per route");
check((await page.getAttribute("#bus-route-btn", "aria-pressed")) === "true" && /73/.test(await page.textContent("#bus-route-btn")) && !/^(Solo|Only)/.test(await page.textContent("#bus-route-btn")), `the 73's card: added, not "only": ${await page.textContent("#bus-route-btn")}`);
await page.screenshot({ path: `${out}/bus-4-two-routes.png` });
await page.click("#bus-route-chips .bus-route-chip >> nth=1");
await page.waitForTimeout(300);
const chip = "#bus-route-chips .bus-route-chip";
check(await page.locator(chip).isVisible(), `the route chip: ${await page.textContent(chip)}`);
await page.click(chip);
await page.waitForTimeout(300);
check(await page.locator("#bus-route-chips").isHidden(), "the route chip clears the filter");
check((await shown("buses")).join() === "38:,73:" && (await shown("bus-lines")).join() === "38:,73:", "every route back, in the buses' red");

// A bus stop: its card, its routes, the buses on their way; a route from it.
if (!(await page.locator("#detail").isHidden())) await page.click("#detail .ts-head button >> nth=-1");
await page.waitForTimeout(300);
const stopsDrawn = await page.evaluate(() => [...new Set(window.__trainradar.map.querySourceFeatures("bus-stops").map((f) => f.properties.id))].sort());
check(stopsDrawn.join() === "490S1,490S2" && (await vis("bus-stops")) === "visible", `the stops drawn: ${stopsDrawn}`);
const atStop = await page.evaluate(() => {
  const p = window.__trainradar.map.project([-0.129, 51.5076]);
  const r = window.__trainradar.map.getCanvas().getBoundingClientRect();
  return { x: r.left + p.x, y: r.top + p.y };
});
await page.mouse.click(atStop.x, atStop.y);
await page.waitForSelector("#detail:not([hidden]) .sheet-bus-stop", { timeout: 10000 }).catch(() => fail("no stop card"));
const stopCard = await page.textContent("#detail .sheet-bus-stop");
check(stopCard.includes("Trafalgar Square (Stop S)"), `the stop card: ${stopCard.slice(0, 80)}`);
const stopRoutes = await page.$$eval("#detail .bus-stop-route", (b) => b.map((x) => x.textContent));
check(stopRoutes.join() === "38,73⚠", `its routes, the diverted one marked: ${stopRoutes}`);
// London's notices: the 73's diversion on the stop's card, TfL's words.
const notice = (await page.textContent("#detail .bus-notice-list").catch(() => "")) || "";
check(/73/.test(notice) && /Wigmore Street/.test(notice) && (await page.$$("#detail .bus-notice-diversion")).length === 1, `the 73's diversion on the card: ${notice.slice(0, 120)}`);
const comingIds = await page.$$eval("#detail .bus-coming", (b) => b.map((x) => x.textContent));
check(comingIds.length === 2, `the buses on their way: ${comingIds.join(" | ")}`);
await page.waitForSelector("#detail .bus-dep", { timeout: 10000 }).catch(() => fail("no departures on the stop card"));
const deps = await page.$$eval("#detail .bus-dep", (b) => b.map((x) => x.textContent));
check(deps.length === 2 && deps[0].includes("Victoria") && deps[1].includes("Oxford Circus"), `the next departures: ${deps.join(" | ")}`);
// The 38's departure has its bus: the estimated time and "+4"; the row opens the bus.
const liveTag = await page.textContent("#detail .bus-dep-btn .bus-dep-live").catch(() => null);
check(/^\+[345]$/.test((liveTag || "").trim()), `the 38's departure is live, about 4 minutes late: ${liveTag}`);
check((await page.$$("#detail .bus-dep-btn")).length === 1, "only the departure with a bus opens one");
check(stopAsked.some((p) => p.endsWith("/v1/stop/11/1023/681/490S1")), `the stop asked by its tile: ${stopAsked}`);
// The sentence about blue and grey rows is gone: a row with a tracked bus has its pill.
check(!/Azul|Blue:/.test(await page.textContent("#detail .sheet-bus-stop")), "no colour legend sentence on the stop card");
// The stop is marked on the map and sits above the sheet.
await page.waitForTimeout(1200);
const stopSeen = await page.evaluate(() => {
  const { map } = window.__trainradar;
  const s = map.querySourceFeatures("bus-stops").find((f) => f.properties.id === "490S1");
  const p = map.project(s.geometry.coordinates);
  return { above: map.getCanvas().getBoundingClientRect().top + p.y < document.getElementById("detail").getBoundingClientRect().top, halo: JSON.stringify(map.getFilter("bus-stop-halo")) };
});
check(stopSeen.above && /490S1/.test(stopSeen.halo), `the open stop is marked and above the sheet: ${JSON.stringify(stopSeen)}`);
// Save: the stop is kept on the device and listed in the buses' panel.
await page.click("#bus-stop-save");
check((await page.getAttribute("#bus-stop-save", "aria-pressed")) === "true" && /490S1/.test((await page.evaluate(() => localStorage.getItem("bus-stop-favs"))) || ""), "the stop saved");
check((await page.locator("#bus-panel-saved button").count()) === 1, "the saved stop listed in the buses' panel");
await page.screenshot({ path: `${out}/bus-5-stop.png` });
await page.click("#detail .bus-stop-route >> nth=1"); // the 73
await page.waitForTimeout(300);
// The chip filters the departures too: only the 73's.
const only73 = await page.$$eval("#detail .bus-dep", (b) => b.map((x) => x.textContent));
check(only73.length === 1 && only73[0].includes("Oxford Circus"), `the 73's chip: only its departures (${only73.join(" | ")})`);
check((await shown("bus-lines")).map((x) => x.split(":")[0]).join() === "73", "the 73 from the stop: only its line");
const stopsNow = await page.evaluate(() => [...new Set(window.__trainradar.map.querySourceFeatures("bus-stops").map((f) => f.properties.id))]);
check(stopsNow.join() === "490S1", `only the 73's stops: ${stopsNow}`);
check((await page.getAttribute("#detail .bus-stop-route >> nth=1", "aria-pressed")) === "true", "the 73 shown as chosen on the card");
check(/⚠/.test(await page.textContent("#bus-route-chips .bus-route-chip")), "the 73's chip on the map marked as diverted");
await page.click("#bus-route-chips .bus-route-chip");
await page.waitForTimeout(300);
// The layers sheet's switch turns the notices off (kept on the device) and on.
await page.evaluate(() => (document.getElementById("detail").hidden = true));
await page.click("#fab-layers");
await page.waitForSelector("#layers-panel:not([hidden]) #sw-bus-notices", { timeout: 5000 }).catch(() => fail("no bus notices switch in Buses mode"));
check(await page.isChecked("#sw-bus-notices"), "bus notices on by default");
await page.uncheck("#sw-bus-notices");
check((await page.evaluate(() => localStorage.getItem("bus-notices"))) === "0", "the notices' choice kept");
await page.check("#sw-bus-notices");
await page.click("#layers-panel-close");
await page.waitForTimeout(300);

// The search box in Buses mode finds bus stops and routes, not trains.
check(/autobús/.test(await page.getAttribute("#search-q", "placeholder")), "the search box says it finds buses");
await page.fill("#search-q", "a");
check(/línea|parada/.test(await page.textContent("#search-results")) && !searchAsked.length, "one letter: a hint, nothing asked");
await page.fill("#search-q", "traf");
await page.waitForSelector("#search-results .search-busstop", { timeout: 5000 }).catch(() => fail("no stop found by name"));
check(/q=traf&near=-0\.1,51\.5$/.test(searchAsked.at(-1)), `asked with the map's centre to a tenth of a degree: ${searchAsked.at(-1)}`);
check(/Trafalgar Square \(Stop S\)/.test(await page.textContent("#search-results .search-busstop")), "the stop listed by name");
check((await page.getAttribute("#search-results .search-star", "aria-pressed")) === "true", "a saved stop's star is on");
await page.screenshot({ path: `${out}/bus-6-search.png` });
await page.click("#search-results .search-busstop");
await page.waitForSelector("#detail:not([hidden]) #bus-stop-save", { timeout: 5000 }).catch(() => fail("the found stop's card didn't open"));
check((await page.inputValue("#search-q")) === "" && (await page.locator("#search-results").isHidden()), "the search put away");
await page.evaluate(() => (document.getElementById("detail").hidden = true));
await page.fill("#search-q", "38");
await page.waitForSelector("#search-results .search-busroute", { timeout: 5000 }).catch(() => fail("no route found by number"));
check((await page.locator("#search-results .search-busroute").count()) === 2 && /Arriva London/.test(await page.textContent("#search-results .search-busroute >> nth=0")), "the 38s listed, each with its operator");
await page.click("#search-results .search-bus-row >> nth=0 >> .search-star");
check(/"route":"38","operator":"Arriva London"/.test((await page.evaluate(() => localStorage.getItem("bus-route-favs"))) || ""), "the route saved from the search");
await page.click("#search-results .search-busroute >> nth=0");
await page.waitForTimeout(600);
check((await shown("bus-lines")).map((x) => x.split(":")[0]).join() === "38", "the found route: only its line on the map");
// Saved: the stop and the route, after the trains.
await page.click("#tab-favs");
await page.waitForSelector("#favs-busstops li", { timeout: 5000 }).catch(() => fail("no saved bus stops in Saved"));
check((await page.locator("#favs-busstops li").count()) === 1 && (await page.locator("#favs-busroutes li").count()) === 1, "Saved lists the stop and the route");
await page.screenshot({ path: `${out}/bus-7-saved.png` });
await page.click("#favs-busstops li .link");
await page.waitForSelector("#detail:not([hidden]) #bus-stop-save", { timeout: 5000 }).catch(() => fail("the saved stop didn't open from Saved"));
check(await page.locator("#favs").isHidden(), "Saved put away");
await page.evaluate(() => (document.getElementById("detail").hidden = true));
await page.click("#tab-favs");
await page.click("#favs-busroutes li .pill");
check((await page.locator("#favs-busroutes").count()) === 0 && (await page.evaluate(() => localStorage.getItem("bus-route-favs"))) === "[]", "the route removed from Saved");
await page.click("#favs-close");
await page.click("#bus-route-chips .bus-route-chip").catch(() => {});
await page.waitForTimeout(300);

// Kept on reload; Trains brings the trains back.
// Kept, and on the page from its first moment: the data held back, the
// page must already be in Buses mode (it opened on the trains' chips and
// delays, then switched).
let letData;
const dataHeld = new Promise((r) => (letData = r));
const holdData = async (route) => {
  await dataHeld;
  route.continue();
};
await page.route(/\/data\//, holdData);
await page.reload({ waitUntil: "domcontentloaded" });
await page.waitForSelector("#mode-switch:not([hidden])", { timeout: 10000 }).catch(() => fail("no mode switch before the data"));
const early = await page.evaluate(() => ({
  mode: document.body.classList.contains("bus-mode"),
  pressed: document.getElementById("mode-buses").getAttribute("aria-pressed"),
  trainsChip: !!document.getElementById("live-chip").getClientRects().length,
}));
check(early.mode && early.pressed === "true" && !early.trainsChip, `Buses kept: on the page before the data, no trains' chip (${JSON.stringify(early)})`);
letData();
await page.unroute(/\/data\//, holdData);
await page.waitForFunction(() => document.getElementById("mode-buses")?.getAttribute("aria-pressed") === "true", null, { timeout: 30000 }).catch(() => fail("Buses not kept"));
await page.waitForFunction(() => window.__trainradar?.map?.getLayer("buses"), null, { timeout: 30000 });
await page.click("#mode-trains");
await page.waitForTimeout(300);
check((await vis("trains")) === "visible" && (await vis("buses")) === "none", "Trains again: trains shown, buses hidden");
check((await vis("stations")) === "visible" && (await vis("incidents")) === "visible", "Trains again: stations and notices back");
check(await page.locator("#live-chip").isVisible(), "Trains again: the trains' count back");
await page.setViewportSize({ width: 1100, height: 800 });
await page.waitForTimeout(300);
check(/min/.test(await page.textContent("#legend")) && (await page.locator("#delayed-bus").isHidden()), "Trains again (desktop): the delays' key, no buses' panel");
await page.setViewportSize({ width: 390, height: 780 });
check(await page.locator("#bus-hint").isHidden(), "the tip isn't shown again");

// A link to a saved stop (a home-screen shortcut, a widget): Buses mode, its card.
await page.goto(`${url}?country=uk&busstop=${encodeURIComponent("490S1@-0.12900,51.50760")}`, { waitUntil: "domcontentloaded" });
await page.waitForSelector("#detail:not([hidden]) #bus-stop-save", { timeout: 40000 }).catch(() => fail("the link to a bus stop didn't open its card"));
check((await page.getAttribute("#mode-buses", "aria-pressed")) === "true" && /Trafalgar Square/.test(await page.textContent("#detail")), "a bus stop's link: Buses mode and the stop's card");

// A bus journey from this stop to another, planned on the device: the
// 38 (trip VJ1) goes on from Trafalgar Square to Victoria Street.
await page.click("#bus-stop-from");
await page.waitForSelector("#busj:not([hidden]) #busj-help", { timeout: 5000 }).catch(() => fail("the bus journey sheet didn't open from the stop"));
check(/Trafalgar Square/.test(await page.inputValue("#busj-from")), "the journey starts at the stop it was asked from");
await page.fill("#busj-to", "vict");
await page.waitForSelector('#busj-sugg:not([hidden]) .route-sugg-row[data-kind="stop"]', { timeout: 5000 }).catch(() => fail("no stop offered for the journey's end"));
// The street of that name is offered too (a place by name, with its town).
await page.waitForSelector('#busj-sugg .route-sugg-row[data-kind="place"]', { timeout: 5000 }).catch(() => fail("no place by name offered"));
check(/Victoria Street, London/.test(await page.textContent('#busj-sugg .route-sugg-row[data-kind="place"]')), "a street offered with its town");
check(/q=vict&near=-0\.1,51\.5$/.test(placesAsked.at(-1)), `places asked by the words typed and the map's middle, coarse: ${placesAsked.at(-1)}`);
await page.click('#busj-sugg .route-sugg-row[data-kind="stop"]');
await page.waitForSelector("#busj-list li", { timeout: 15000 }).catch(() => fail("no bus journey found"));
const jr = await page.textContent("#busj-list");
check((await page.locator("#busj-list > li").count()) >= 1 && /38/.test(jr) && /Victoria Street/.test(jr) && /hacia Victoria/.test(jr), `the journey: the 38 towards Victoria to Victoria Street (${jr.slice(0, 200)})`);
// The ways of ordering: fewest changes, least walking; bus only where a bus journey is.
check((await page.locator("#busj-options .chip-btn").count()) >= 4 && (await page.getAttribute('#busj-options [data-option="fastest"]', "aria-pressed")) === "true", "the options, the fastest first");
await page.click('#busj-options [data-option="bus"]');
check((await page.locator("#busj-list > li").count()) >= 1 && (await page.locator('#busj-list .journey-row[data-modes="bus"]').count()) === (await page.locator("#busj-list > li").count()), "bus only: bus journeys alone");
await page.screenshot({ path: `${out}/bus-8-journey.png` });
// "Start": the step in hand by the clock (wait for the 38, or walk to it), then back.
await page.click("#busj-list .busj-start >> nth=0");
await page.waitForSelector("#busj-go #go-now", { timeout: 5000 }).catch(() => fail("the journey didn't start"));
const goNow = await page.textContent("#go-now");
check(/38|Camina/.test(goNow) && (await page.locator("#busj-go .go-leg-now").count()) === 1, `on the way: what to do now, its step marked (${goNow})`);
await page.screenshot({ path: `${out}/bus-10-go.png` });
await page.click("#go-stop");
await page.waitForSelector("#busj-list li", { timeout: 5000 }).catch(() => fail("the journeys didn't come back after stopping"));
await page.click("#busj-list .busj-show >> nth=0");
await page.waitForTimeout(800);
check((await page.locator("#busj").isHidden()) && (await shown("bus-lines")).map((x) => x.split(":")[0]).join() === "38", "the journey on the map: only its route");
// The buses' panel opens it again with the same ends.
await page.click("#bus-journey-btn").catch(() => fail("no journey button in the buses' panel"));
await page.waitForSelector("#busj-list li", { timeout: 15000 }).catch(() => fail("the journey not kept"));
await page.click("#busj-swap");
await page.waitForTimeout(500);
check(/Victoria Street/.test(await page.inputValue("#busj-from")) && /Trafalgar/.test(await page.inputValue("#busj-to")), "the ends swapped");
// A postcode as an end: its point, a walk to the stops around it, then the bus.
await page.fill("#busj-from", "sw1e 5");
await page.waitForSelector('#busj-sugg .route-sugg-row[data-kind="place"]', { timeout: 5000 }).catch(() => fail("no postcode offered"));
// Its star keeps the place on the device, for next time.
await page.click('#busj-sugg .journey-sugg:has(.route-sugg-row[data-kind="place"]) .search-star');
check(/SW1E 5/.test((await page.evaluate(() => localStorage.getItem("journey-places"))) || ""), "the postcode saved for journeys");
await page.click('#busj-sugg .route-sugg-row[data-kind="place"]');
await page.waitForSelector("#busj-list li, #busj-none", { timeout: 20000 }).catch(() => fail("no answer for a journey from a postcode"));
// Nothing typed: the saved place is offered first, after the map's middle.
await page.fill("#busj-to", "");
await page.waitForSelector("#busj-sugg:not([hidden]) .route-sugg-row", { timeout: 5000 }).catch(() => fail("nothing offered for an empty end"));
check(/SW1E 5/.test(await page.textContent("#busj-sugg")), "the saved place offered when nothing is typed");
await page.fill("#busj-to", "traf");
await page.waitForSelector('#busj-sugg .route-sugg-row[data-kind="stop"]', { timeout: 5000 }).catch(() => fail("no stop offered again"));
await page.click('#busj-sugg .route-sugg-row[data-kind="stop"]');
await page.waitForSelector("#busj-list li, #busj-none", { timeout: 20000 }).catch(() => fail("no answer after choosing the end again"));
check(/SW1E 5/.test(await page.inputValue("#busj-from")), "the postcode kept as the journey's start");
check(/OpenStreetMap/.test(await page.textContent("#busj-credits")) && /OS data/.test(await page.textContent("#busj-credits")), "the places' credits shown");
await page.screenshot({ path: `${out}/bus-9-journey-postcode.png` });
await page.click("#busj-close");

if (errors.length) await fail(`page errors: ${errors.join(" | ")}`);
await browser.close();
console.log("bus smoke: all good");
