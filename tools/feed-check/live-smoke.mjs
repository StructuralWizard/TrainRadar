// Browser test of phase C2 on demo data:
// - live mode: the app reads rt/status.json every 10 s and downloads a feed
//   only when its Last-Modified changes (the fixtures don't change, so each
//   feed is downloaded once);
// - the About panel (legal pages, guides, data source; no coffee link without a URL);
// - the guide pages without JavaScript, and robots.txt, sitemap.xml, llms.txt;
// - the "get the app" banner: on a computer from the 3rd visit, on an Android
//   phone from the 2nd, closed for 30 days; never on an iPhone (no app links).
//   Needs the dev server started with TEST_PLAY_URL set.
//
//   TEST_PLAY_URL=https://play.example/app DATA=… FIXTURES=… node tools/dev-server.mjs &
//   node tools/feed-check/live-smoke.mjs http://localhost:8080/ OUT_DIR
import { chromium } from "playwright";

const [url, out = "."] = process.argv.slice(2);
const browser = await chromium.launch();
const context = await browser.newContext({ locale: "es-ES", viewport: { width: 390, height: 780 } });
const page = await context.newPage({ locale: "es-ES" });
const errors = [];
page.on("pageerror", (e) => errors.push(e.message));
const requests = [];
page.on("request", (r) => requests.push(new URL(r.url()).pathname));
const fail = async (msg) => {
  console.error(`FAIL: ${msg}`);
  await page.screenshot({ path: `${out}/live-failure.png` }).catch(() => {});
  await browser.close();
  process.exit(1);
};

// Visits 1 and 2: no banner.
for (const visit of [1, 2]) {
  await page.goto(url);
  await page.waitForFunction(() => window.__trainradar?.engine, null, { timeout: 30000 });
  if (await page.isVisible("#app-banner")) await fail(`banner on visit ${visit}`);
}

// Visit 3: live mode and banner.
requests.length = 0;
await page.goto(url);
await page.waitForFunction(() => window.__trainradar?.engine?.positions(Date.now()).length > 0, null, { timeout: 30000 });
await page.waitForTimeout(25_000); // two or three status.json reads
const count = (p) => requests.filter((r) => r === p).length;
console.log("requests in 25 s:", { status: count("/rt/status.json"), vp: count("/rt/vehicle_positions.pb"), vpLd: count("/rt/vehicle_positions_LD.pb") });
if (count("/rt/status.json") < 2) await fail("status.json isn't polled");
if (count("/rt/vehicle_positions.pb") !== 1) await fail("an unchanged feed was downloaded more than once");
const mode = await page.evaluate(() => window.__trainradar.feeds.mode());
if (mode !== "live") await fail(`feed mode ${mode}, expected live`);

if (!(await page.isVisible("#app-banner"))) await fail("no app banner on visit 3");
const href = await page.getAttribute("#app-banner-link", "href");
if (!href?.startsWith("https://play.example")) await fail(`banner links to ${href}`);
await page.click("#app-banner-close");
await page.reload();
await page.waitForFunction(() => window.__trainradar?.engine, null, { timeout: 30000 });
if (await page.isVisible("#app-banner")) await fail("banner back after dismissing");
const desktopText = await page.textContent("#app-banner-link");
if (!/Android/.test(desktopText)) await fail(`banner text: ${desktopText}`);

// Android phone: from the 2nd visit. iPhone: never, and no app links at all.
const UA = {
  android: "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36",
  iphone: "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1",
};
for (const [kind, userAgent] of Object.entries(UA)) {
  const ctx = await browser.newContext({ locale: "es-ES", viewport: { width: 390, height: 780 }, userAgent, serviceWorkers: "block" });
  const p = await ctx.newPage({ locale: "es-ES" });
  p.on("pageerror", (e) => errors.push(`${kind}: ${e.message}`));
  const seen = [];
  for (let v = 1; v <= 3; v++) {
    await p.goto(url);
    await p.waitForFunction(() => window.__trainradar?.engine, null, { timeout: 30000 });
    seen.push(await p.isVisible("#app-banner"));
  }
  const want = kind === "android" ? [false, true, true] : [false, false, false];
  if (seen.join() !== want.join()) await fail(`${kind} banner on visits 1-3: ${seen}`);
  await p.click("#tab-more");
  await p.click("#more-about");
  await p.waitForSelector("#about-body a[href='legal/privacy.html']");
  const hasApp = (await p.$$("#about-body a[href^='https://play.example']")).length > 0;
  if (hasApp !== (kind === "android")) await fail(`${kind}: app link in About = ${hasApp}`);
  await ctx.close();
}

// About panel.
await page.click("#tab-more");
await page.click("#more-about");
await page.waitForSelector("#about-body a[href='legal/privacy.html']");
const about = (await page.textContent("#about")).replace(/\s+/g, " ");
console.log("about:", about.slice(0, 300));
for (const want of ["Privacidad", "Términos de uso", "Aviso legal", "Licencias y atribución", "servidor central"]) {
  if (!about.includes(want)) await fail(`about lacks "${want}"`);
}
if (about.includes("café")) await fail("coffee link shown without a URL");
if (!(await page.$("#about-body a.play-badge[href^='https://play.example'] img[src='icons/play/es.png']"))) await fail("about lacks the Google Play badge");
if (!(await page.evaluate(() => document.querySelector("#about-body a.play-badge img").naturalWidth > 0))) await fail("the badge image didn't load");
// Guides: linked from About on the web, and readable without JavaScript.
if (!(await page.$("#about-body a[href='indemnizacion-retrasos-renfe/']"))) await fail("about lacks the compensation guide");
await page.screenshot({ path: `${out}/about.png` });
for (const [path, want] of [["indemnizacion-retrasos-renfe/", "Compromiso de puntualidad"], ["en/spain-train-delays/", "Live Spanish train delays"]]) {
  const guide = await browser.newPage({ locale: "es-ES", javaScriptEnabled: false });
  const g = await guide.goto(new URL(path, url).href);
  if (!g.ok() || !(await guide.textContent("main")).includes(want)) await fail(`guide ${path}`);
  await guide.close();
}
for (const path of ["robots.txt", "sitemap.xml", "llms.txt"]) {
  const r = await page.request.get(new URL(path, url).href);
  if (!r.ok()) await fail(`${path}: ${r.status()}`);
}

// A legal page loads (static, no scripts).
const legal = await context.newPage({ locale: "es-ES" });
const r = await legal.goto(new URL("legal/licences.html", url).href);
if (!r.ok() || !(await legal.textContent("body")).includes("CC BY 4.0")) await fail("legal page");

if (errors.length) await fail(`page errors: ${errors.join("; ")}`);
console.log("OK");
await browser.close();
