// The administrator dashboard's page (backend-ops): one HTML file, no
// external scripts or fonts, that reads /api/summary and draws it. Light
// and dark, readable on a phone. Behind Cloudflare Access (access.js).

export const PAGE = `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow">
<title>TrainRadar ops</title>
<style>
:root { --bg:#f6f7f9; --card:#fff; --ink:#111827; --muted:#6b7280; --line:#e5e7eb; --ok:#15803d; --warn:#b45309; --bad:#b91c1c; --stale:#7c3aed; --refused:#db2777; --partial:#d97706; --brand:#1d4ed8; color-scheme: light dark; }
@media (prefers-color-scheme: dark) { :root { --bg:#0b1020; --card:#131a2e; --ink:#e5e7eb; --muted:#9ca3af; --line:#243049; --ok:#4ade80; --warn:#fbbf24; --bad:#f87171; --stale:#c4b5fd; --refused:#f472b6; --partial:#fbbf24; --brand:#93c5fd; } }
* { box-sizing: border-box; }
body { margin: 0; background: var(--bg); color: var(--ink); font: 14px/1.45 system-ui, -apple-system, "Segoe UI", sans-serif; }
header { display: flex; align-items: baseline; gap: 12px; flex-wrap: wrap; padding: 16px; }
h1 { font-size: 20px; margin: 0; } h2 { font-size: 15px; margin: 0 0 8px; }
main { display: grid; gap: 12px; padding: 0 16px 24px; grid-template-columns: repeat(auto-fit, minmax(320px, 1fr)); }
section { background: var(--card); border: 1px solid var(--line); border-radius: 12px; padding: 14px; overflow-x: auto; }
section.wide { grid-column: 1 / -1; }
table { width: 100%; border-collapse: collapse; font-variant-numeric: tabular-nums; }
th, td { text-align: left; padding: 5px 8px 5px 0; border-bottom: 1px solid var(--line); vertical-align: top; white-space: nowrap; }
td.wrap { white-space: normal; } th { color: var(--muted); font-weight: 600; font-size: 12px; }
.muted { color: var(--muted); } .ok { color: var(--ok); } .warn { color: var(--warn); } .bad { color: var(--bad); }
.pill { display: inline-block; padding: 1px 8px; border-radius: 999px; font-size: 12px; border: 1px solid currentColor; }
.err { color: var(--bad); font-size: 12px; white-space: normal; }
.bar { height: 6px; background: var(--brand); border-radius: 3px; }
/* The uptime timeline: a track per country (and per feed that failed). */
.tl { display: grid; grid-template-columns: minmax(64px, max-content) minmax(240px, 1fr) max-content; gap: 3px 10px; align-items: center; font-variant-numeric: tabular-nums; }
.tl .name { white-space: nowrap; } .tl .name.feed { padding-left: 12px; color: var(--muted); font-size: 12px; }
.tl .track { position: relative; height: 16px; background: var(--bg); border-radius: 3px; overflow: hidden; }
.tl .track.feed { height: 9px; }
.tl .seg { position: absolute; top: 0; bottom: 0; min-width: 2px; }
.tl .s-ok { background: var(--ok); opacity: .28; } .tl .s-fail { background: var(--bad); } .tl .s-stale { background: var(--stale); }
.tl .s-refused { background: var(--refused); } .tl .s-partial { background: var(--partial); opacity: .75; }
.tl .s-unknown { background: repeating-linear-gradient(45deg, var(--line) 0 3px, transparent 3px 6px); }
.tl .sum { font-size: 12px; white-space: nowrap; }
.tl .axis { position: relative; height: 16px; font-size: 11px; color: var(--muted); }
.tl .axis span { position: absolute; transform: translateX(-50%); white-space: nowrap; }
.tl .tick { position: absolute; top: 0; bottom: 0; border-left: 1px dashed var(--line); }
.tl .name.feed { max-width: 140px; overflow: hidden; text-overflow: ellipsis; }
@media (max-width: 640px) { .tl { grid-template-columns: minmax(48px, max-content) 1fr; } .tl .sum { grid-column: 2; margin: -2px 0 4px; } .tl .axis-end { display: none; } }
.legend { display: flex; flex-wrap: wrap; gap: 12px; font-size: 12px; color: var(--muted); margin: 8px 0 0; }
.legend i { display: inline-block; width: 12px; height: 10px; border-radius: 2px; vertical-align: -1px; margin-right: 4px; }
.range button[aria-pressed="true"] { background: var(--brand); color: var(--card); border-color: var(--brand); }
button { font: inherit; padding: 6px 12px; border-radius: 8px; border: 1px solid var(--line); background: var(--card); color: var(--ink); cursor: pointer; }
</style>
</head>
<body>
<header><h1>TrainRadar ops</h1><span id="who" class="muted"></span><span id="at" class="muted"></span>
<button id="reload" type="button">Refresh</button> <button id="testmail" type="button">Send a test alert</button></header>
<main id="main"><section class="wide muted">Loading…</section></main>
<script>
const $ = (s) => document.querySelector(s);
const esc = (s) => String(s ?? "").replace(/[&<>"]/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;" })[c]);
const ago = (iso) => { const t = Date.parse(iso); if (!t) return "—"; const m = Math.round((Date.now() - t) / 60000); return m < 60 ? m + " min" : m < 2880 ? Math.round(m / 60) + " h" : Math.round(m / 1440) + " d"; };
const num = (n) => n == null || Number.isNaN(n) ? "—" : Number(n).toLocaleString("en-GB");
const bytes = (n) => n == null ? "—" : n > 1e9 ? (n / 1e9).toFixed(2) + " GB" : n > 1e6 ? (n / 1e6).toFixed(1) + " MB" : Math.round(n / 1e3) + " KB";
const pct = (x) => x == null || Number.isNaN(x) ? "—" : (100 * x).toFixed(2) + " %";
const err = (o) => o && o.error ? '<p class="err">' + esc(o.error) + "</p>" : "";
const table = (head, rows) => "<table><tr>" + head.map((h) => "<th>" + h + "</th>").join("") + "</tr>" + rows.map((r) => "<tr>" + r.map((c) => "<td>" + c + "</td>").join("") + "</tr>").join("") + "</table>";
let RANGE = 24; // hours shown in the uptime timeline: 24 or 168
const dur = (ms) => ms < 3600e3 ? Math.round(ms / 60e3) + " min" : ms < 48 * 3600e3 ? (ms / 3600e3).toFixed(1) + " h" : (ms / 86400e3).toFixed(1) + " d";
const when = (t) => new Date(t).toLocaleString("en-GB", { weekday: "short", day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" });
const LABEL = { ok: "ok", partial: "partly working (notices, a region or TfL failing; trains fine)", fail: "failing (the source errors or data not fetched)", refused: "refused by the provider (key, subscription or quota)", stale: "no contact (ingest stopped)", unknown: "unknown (ops not checking)", off: "off" };
const DOWN = ["fail", "refused", "stale"];
function uptime(u) {
  if (!u || !Array.isArray(u.rows)) return "";
  const to = Date.parse(u.to) || u.to, from = to - RANGE * 3600e3, span = to - from;
  const pos = (t) => (100 * (Math.max(from, Math.min(to, t)) - from)) / span;
  const clip = (segs) => segs.map((g) => ({ ...g, from: Math.max(from, g.from), to: Math.min(to, g.to) })).filter((g) => g.to > g.from);
  const down = (segs) => { let d = 0, n = 0, p = 0, run = 0; for (const g of segs) { if (DOWN.includes(g.s)) { d += g.to - g.from; if (!run) n++; run = 1; } else { if (g.s === "partial") p += g.to - g.from; run = 0; } } return { d, n, p }; };
  // Day (or 4-hour) ticks in the viewer's time zone.
  const step = RANGE > 48 ? 24 : 4, ticks = [];
  const t0 = new Date(from); t0.setMinutes(0, 0, 0); t0.setHours(Math.ceil(t0.getHours() / step) * step);
  for (let t = t0.getTime(); t < to; t += step * 3600e3) ticks.push(t);
  const tickLines = ticks.map((t) => '<div class="tick" style="left:' + pos(t).toFixed(2) + '%"></div>').join("");
  const axis = '<div></div><div class="axis">' + ticks.map((t) => '<span style="left:' + pos(t).toFixed(2) + '%">' + esc(step === 24 ? new Date(t).toLocaleDateString("en-GB", { weekday: "short", day: "numeric" }) : new Date(t).toLocaleTimeString("en-GB", { hour: "2-digit", minute: "2-digit" })) + "</span>").join("") + '</div><div class="axis-end"></div>';
  const rows = u.rows.map((r) => ({ ...r, segs: clip(r.segments || []) })).map((r) => ({ ...r, ...down(r.segs) })).filter((r) => !r.feed || r.d > 0);
  const part = (r) => (r.p ? ' · <span class="warn">' + dur(r.p) + " partly</span>" : "");
  const known = (segs) => segs.filter((g) => g.s !== "unknown" && g.s !== "off").reduce((a, g) => a + g.to - g.from, 0);
  const body = rows.map((r) => {
    const segs = r.segs.map((g) => '<div class="seg s-' + esc(g.s) + '" style="left:' + pos(g.from).toFixed(2) + "%;width:" + (pos(g.to) - pos(g.from)).toFixed(2) + '%" title="' + esc(LABEL[g.s] || g.s) + " · " + esc(when(g.from)) + " → " + esc(when(g.to)) + " (" + dur(g.to - g.from) + ")" + (g.why ? ": " + esc(g.why) : "") + '"></div>').join("");
    const k = known(r.segs);
    const sum = r.d ? '<span class="bad">' + dur(r.d) + " down</span> · " + r.n + (r.n === 1 ? " outage" : " outages") + (k ? ' · <span class="muted">' + ((100 * (k - r.d)) / k).toFixed(1) + " % up</span>" : "") : k ? '<span class="ok">100 % up</span>' : '<span class="muted">no data</span>';
    const sumAll = sum + part(r);
    return '<div class="name' + (r.feed ? " feed" : "") + '">' + (r.feed ? esc(r.feed) : "<b>" + esc(r.country.toUpperCase()) + "</b>") + '</div><div class="track' + (r.feed ? " feed" : "") + '">' + tickLines + segs + '</div><div class="sum">' + sumAll + "</div>";
  }).join("");
  const since = u.since && u.since > from ? '<p class="muted">Recorded since ' + esc(when(u.since)) + ": earlier is blank.</p>" : "";
  const btn = (h, label) => '<button type="button" data-range="' + h + '" aria-pressed="' + (RANGE === h) + '">' + label + "</button>";
  return '<p class="range">' + btn(24, "24 hours") + " " + btn(168, "7 days") + '</p><div class="tl">' + body + axis + "</div>" +
    '<p class="legend">' + [["ok", "background:var(--ok);opacity:.28"], ["partial", "background:var(--partial)"], ["fail", "background:var(--bad)"], ["refused", "background:var(--refused)"], ["stale", "background:var(--stale)"], ["unknown", "background:repeating-linear-gradient(45deg,var(--line) 0 3px,transparent 3px 6px)"]].map(([k, css]) => '<span><i style="' + css + '"></i>' + esc(LABEL[k]) + '</span>').join('') + '</p>' + since +
    '<p class="muted">Every 5 minutes, from the status files; a failure is dated from its last good fetch, and counts only after 10 minutes (one failed fetch the next one mends is a blip). Down = failing, refused or no contact; "partly" is not counted as down. Hover a stretch for when and why. Feeds are listed only when they failed in this range.</p>';
}
function section(title, body, wide) { return '<section class="' + (wide ? "wide" : "") + '"><h2>' + title + "</h2>" + body + "</section>"; }
function render(d) {
  $("#who").textContent = d.user ? "signed in as " + d.user : "";
  $("#at").textContent = "updated " + new Date(d.at).toLocaleTimeString();
  const out = [];
  const open = Object.values(d.alerts || {});
  out.push(section("Open alerts", open.length ? table(["Country", "Problem", "Since"], open.map((a) => [esc(a.country.toUpperCase()), '<span class="bad">' + esc(a.text) + "</span>", ago(new Date(a.since).toISOString())])) : '<p class="ok">None. Every live feed and data set is fine.</p>', true));
  out.push(section("Live feeds", table(["Country", "Status", "Updated", "Calls today", "Feeds", ""], (d.feeds || []).map((f) => [
    "<b>" + esc(f.country.toUpperCase()) + "</b>",
    f.off ? '<span class="muted">off</span>' : f.ok ? '<span class="pill ok">ok</span>' : '<span class="pill bad">failing</span>',
    ago(f.updatedAt),
    f.dailyCap ? num(f.callsToday) + " / " + num(f.dailyCap) + '<div class="bar" style="width:' + Math.min(100, (100 * f.callsToday) / f.dailyCap).toFixed(0) + '%"></div>' : "",
    (f.feeds || []).map((x) => esc(x.name) + ' <span class="' + (x.ok === false ? "bad" : "muted") + '">' + ago(x.fetchedAt) + (x.kept != null ? " · " + num(x.kept) : "") + "</span>").join("<br>"),
    f.error ? '<span class="err">' + esc(f.error) + "</span>" : "",
  ])), true));
  out.push(section("Live feeds: when contact was lost", uptime(d.uptime), true));
  out.push(section("Reference data", table(["Country", "Built", "Age"], (d.data || []).map((x) => ["<b>" + esc(x.country.toUpperCase()) + "</b>", x.generatedAt ? esc(x.generatedAt.slice(0, 16).replace("T", " ")) : '<span class="muted">not deployed</span>', x.generatedAt ? '<span class="' + (Date.now() - Date.parse(x.generatedAt) > 36 * 3600e3 ? "bad" : "ok") + '">' + ago(x.generatedAt) + "</span>" : ""]))));
  const cf = d.cloudflare || {};
  out.push(section("Workers, last 24 h", err(cf) + err(cf.workers) + (Array.isArray(cf.workers) ? table(["Worker", "Requests", "Errors", "Subrequests"], cf.workers.map((w) => [esc(w.script), num(w.requests), '<span class="' + (w.errors ? "warn" : "") + '">' + num(w.errors) + "</span>", num(w.subrequests)])) : "")));
  out.push(section("Storage", err(cf.r2) + (Array.isArray(cf.r2) ? table(["R2 bucket", "Size", "Objects", "Reads / writes (24 h)"], cf.r2.map((b) => [esc(b.bucket), bytes(b.bytes), num(b.objects), Object.entries(b.ops).map(([k, v]) => esc(k) + " " + num(v)).join("<br>")])) : "") + err(cf.d1) + (Array.isArray(cf.d1) ? table(["D1 database", "Size", "Rows read", "Rows written"], cf.d1.map((x) => [esc(String(x.database).slice(0, 8)), bytes(x.bytes), num(x.rowsRead), num(x.rowsWritten)])) : "")));
  out.push(section("Website, last 7 days", err(cf.site) + (cf.site && cf.site.days ? table(["Day", "Visitors", "Page views", "Requests"], cf.site.days.map((x) => [esc(x.date), num(x.visitors), num(x.pageViews), num(x.requests)])) + "<h2 style='margin-top:12px'>Requests by country</h2>" + table(["Country", "Requests"], cf.site.countries.map(([c, n]) => [esc(c), num(n)])) : "")));
  const c = d.costs || {};
  const usd = (n) => n == null || Number.isNaN(n) ? "—" : "$" + (n < 10 ? Number(n).toFixed(2) : Number(n).toFixed(0));
  const amt = (n, unit) => unit === "GB" ? Number(n).toFixed(2) + " GB" : unit === "GB-s" ? num(Math.round(n)) + " GB-s" : unit === "ms" ? num(Math.round(n / 1000)) + " s" : num(Math.round(n));
  const svcNames = (c.services || []).map((s) => s.name);
  const costErrors = Object.entries(c.errors || {}).map(([k, v]) => '<p class="err">' + esc(k) + ": " + esc(v) + "</p>").join("");
  out.push(section("Costs this month (estimate, USD)", err(c) + (c.days ? "<p><b>" + usd(c.monthToDate) + "</b> so far in " + esc(c.month) + " · about <b>" + usd(c.projected) + "</b> for the whole month · plan: " + esc(c.plan) + ". <span class='muted'>Cloudflare's usage at its list prices, after what the plan includes; the invoice (Cloudflare → Billing) is the real figure. Pages, GitHub Actions and Google's APIs cost nothing today.</span></p>" +
    "<h2>By service</h2>" + table(["Service", "Use this month", "Included", "So far", "Month (projected)"], (c.services || []).flatMap((s) => s.lines.map((l, i) => [i ? "" : "<b>" + esc(s.name) + "</b>", esc(l.label) + ": " + amt(l.amount, l.unit), amt(l.included, l.unit), usd(l.usd), usd(l.projected)])).concat((c.fixed || []).map((f) => ["<b>Fixed</b>", esc(f.name), "", usd((f.monthly * (c.days || []).length) / c.daysInMonth), usd(f.monthly)]))) +
    "<h2 style='margin-top:12px'>By day</h2>" + table(["Day", ...svcNames.map(esc), "Fixed", "Total"], c.days.map((r) => [esc(r.date), ...svcNames.map((n) => usd(r[n])), usd(r.fixed), "<b>" + usd(r.total) + "</b>"])) +
    "<h2 style='margin-top:12px'>By Worker</h2>" + table(["Worker", "Requests", "CPU", "Durable Object requests", "Share of cost"], (c.perWorker || []).map((w) => [esc(w.script), num(w.requests), num(Math.round(w.cpuMs / 1000)) + " s", num(w.doRequests), usd(w.usd)])) +
    "<h2 style='margin-top:12px'>By storage</h2>" + table(["Store", "Size", "Operations", "Share of cost"], (c.storage || []).map((x) => [esc(x.kind) + " " + esc(String(x.name).slice(0, 24)), bytes(x.bytes), x.kind === "R2" ? "writes " + num(x.classA) + "<br>reads " + num(x.classB) : "rows read " + num(x.rowsRead) + "<br>rows written " + num(x.rowsWritten), usd(x.usd)])) : "") + costErrors, true));
  const p = d.play || {};
  out.push(section("Google Play: ratings", err(p) + err(p.reviews) + (p.reviews && p.reviews.recent ? "<p>" + num(p.reviews.count) + " reviews in the last 7 days, average " + (p.reviews.average ? p.reviews.average.toFixed(2) + " ★" : "—") + "</p>" + table(["★", "Lang", "Version", "Review"], p.reviews.recent.map((r) => [num(r.stars), esc(r.lang), esc(r.version), '<span class="wrap">' + esc(r.text) + "</span>"])) : "")));
  const vit = (rows, k1, k2) => Array.isArray(rows) ? table(["Day", "Rate", "User-perceived", "Users"], rows.map((r) => [esc(r.date), pct(r[k1]), pct(r[k2]), num(r.distinctUsers)])) : "";
  out.push(section("Google Play: crashes and ANRs", "<h2>Crashes</h2>" + err(p.crashes) + vit(p.crashes, "crashRate", "userPerceivedCrashRate") + "<h2 style='margin-top:12px'>Not responding</h2>" + err(p.anrs) + vit(p.anrs, "anrRate", "userPerceivedAnrRate")));
  const byCountry = (x) => x && x.countries ? "<p class='muted'>" + esc(x.file) + ", " + esc(x.date) + "</p>" + table(["Country", ...Object.keys(Object.values(x.countries)[0] || {})], Object.entries(x.countries).sort((a, b) => (Object.values(b[1])[0] || 0) - (Object.values(a[1])[0] || 0)).slice(0, 25).map(([c, v]) => [esc(c), ...Object.values(v).map(num)])) : (x === null ? "<p class='muted'>No report this month yet.</p>" : "");
  out.push(section("Google Play: installs by country", err(p.installs) + byCountry(p.installs)));
  out.push(section("Google Play: subscriptions by country", err(p.subscriptions) + byCountry(p.subscriptions)));
  $("#main").innerHTML = out.join("");
}
async function load() {
  try {
    const r = await fetch("api/summary", { credentials: "same-origin" });
    if (!r.ok) throw new Error("HTTP " + r.status);
    last = await r.json();
    render(last);
  } catch (e) { $("#main").innerHTML = '<section class="wide err">Could not load: ' + esc(e.message) + "</section>"; }
}
$("#reload").onclick = load;
let last = null;
$("#main").addEventListener("click", (e) => {
  const b = e.target.closest("[data-range]");
  if (!b || !last) return;
  RANGE = Number(b.dataset.range);
  render(last);
});
$("#testmail").onclick = async () => {
  const r = await fetch("api/test-mail", { method: "POST", credentials: "same-origin" });
  alert(r.ok ? "Test alert sent." : "Test alert failed: " + (await r.text()));
};
load();
setInterval(load, 5 * 60000);
</script>
</body>
</html>`;
