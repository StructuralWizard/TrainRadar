// What TrainRadar costs to run, for the dashboard (backend-ops): this month's
// usage from Cloudflare's GraphQL Analytics API (the same read-only token as
// cf.js), day by day, priced at Cloudflare's list prices after what the plan
// includes. An estimate: Cloudflare's invoice is the real figure (Billing in
// its dashboard), but the usage behind it is the same. Each query on its own:
// one that fails shows its error, the rest still count.
//
// Not here because they cost nothing today: Cloudflare Pages (the site),
// GitHub Actions (public repository), Google Play Integrity and the Play
// Developer API. Google Play's fee on Pro sales comes out of revenue. Fixed
// costs (the domain, say) come from FIXED_COSTS.

const GQL = "https://api.cloudflare.com/client/v4/graphql";
const DAY_MS = 86_400_000;
const GB = 1e9;

/** Cloudflare's list prices in USD and what Workers Paid includes each month
 * (developers.cloudflare.com → Workers, Durable Objects, R2, D1 → Pricing;
 * checked 2026-11). One place to change them. */
export const PRICES = {
  base: 5, // Workers Paid, per month
  workerRequests: { included: 10e6, per: 1e6, usd: 0.3 },
  workerCpuMs: { included: 30e6, per: 1e6, usd: 0.02 },
  doRequests: { included: 1e6, per: 1e6, usd: 0.15 },
  doGbSeconds: { included: 400e3, per: 1e6, usd: 12.5 },
  doStorageGb: { included: 5, per: 1, usd: 0.2 }, // per GB-month
  r2StorageGb: { included: 10, per: 1, usd: 0.015 }, // per GB-month
  r2ClassA: { included: 1e6, per: 1e6, usd: 4.5 },
  r2ClassB: { included: 10e6, per: 1e6, usd: 0.36 },
  d1RowsRead: { included: 25e9, per: 1e6, usd: 0.001 },
  d1RowsWritten: { included: 50e6, per: 1e6, usd: 1.0 },
  d1StorageGb: { included: 5, per: 1, usd: 0.75 }, // per GB-month
};

/** R2 operation classes: reads are Class B, deletes and aborts are free,
 * everything else (writes, lists, multipart) is Class A. */
export function r2Class(action) {
  if (/^(Delete|Abort)/.test(action)) return "free";
  if (/^(Get|Head)/.test(action) || action === "UsageSummary") return "B";
  return "A";
}

/** Each day's share of a monthly metered charge: the month's running total
 * passes the included amount on some day, and from then on each day pays for
 * its own use. `daily` is [[date, amount], …] in date order. */
export function allocate(daily, { included, per, usd }) {
  let before = 0;
  return daily.map(([date, amount]) => {
    const after = before + amount;
    const cost = ((Math.max(0, after - included) - Math.max(0, before - included)) / per) * usd;
    before = after;
    return [date, cost];
  });
}

/** Storage is billed on the month's average: each day pays a day's share of
 * what it holds above the included amount. */
export function storageDaily(daily, { included, usd }, daysInMonth) {
  return daily.map(([date, gb]) => [date, (Math.max(0, gb - included) * usd) / daysInMonth]);
}

/** FIXED_COSTS: "Domain mytrainradar.com: 12/year; Something else: 3/month". */
export function parseFixed(text = "") {
  return String(text)
    .split(";")
    .map((s) => s.trim().match(/^(.+?):\s*([\d.]+)\s*\/\s*(year|month)$/i))
    .filter(Boolean)
    .map((m) => ({ name: m[1].trim(), monthly: m[3].toLowerCase() === "year" ? Number(m[2]) / 12 : Number(m[2]) }));
}

const sumBy = (rows, key, val) => {
  const out = {};
  for (const r of rows) out[r[key]] = (out[r[key]] || 0) + r[val];
  return out;
};
const series = (byDate, dates) => dates.map((d) => [d, byDate[d] || 0]);

/** The month so far, from usage rows ({ date, … }), priced. `free`: the free
 * plan, which charges nothing (usage still shows). */
export function estimate(usage, { now = Date.now(), plan = "paid", fixed = [] } = {}) {
  const t = new Date(now);
  const daysInMonth = new Date(Date.UTC(t.getUTCFullYear(), t.getUTCMonth() + 1, 0)).getUTCDate();
  const today = t.getUTCDate();
  const dates = Array.from({ length: today }, (_, i) => new Date(Date.UTC(t.getUTCFullYear(), t.getUTCMonth(), i + 1)).toISOString().slice(0, 10));
  const paid = plan !== "free";
  const P = paid ? PRICES : Object.fromEntries(Object.entries(PRICES).map(([k, v]) => [k, typeof v === "number" ? 0 : { ...v, usd: 0 }]));
  const u = usage;
  const services = {}; // name → { usage: [{label, amount, included, unit}], daily: {date: usd} }
  const add = (service, label, unit, rows, price, kind = "metered") => {
    if (!rows) return;
    const s = (services[service] ||= { lines: [], daily: {} });
    const byDate = series(rows, dates);
    const priced = kind === "storage" ? storageDaily(byDate, price, daysInMonth) : allocate(byDate, price);
    for (const [d, c] of priced) s.daily[d] = (s.daily[d] || 0) + c;
    const amount = kind === "storage" ? byDate[byDate.length - 1]?.[1] || 0 : byDate.reduce((a, [, v]) => a + v, 0);
    s.lines.push({ label, unit, amount, included: price.included, usd: priced.reduce((a, [, c]) => a + c, 0), price, kind });
  };
  if (Array.isArray(u.workers)) {
    add("Workers", "Requests", "", sumBy(u.workers, "date", "requests"), P.workerRequests);
    add("Workers", "CPU time", "ms", sumBy(u.workers.map((r) => ({ ...r, ms: r.cpuTimeUs / 1000 })), "date", "ms"), P.workerCpuMs);
  }
  if (Array.isArray(u.doRequests)) add("Durable Objects", "Requests", "", sumBy(u.doRequests, "date", "requests"), P.doRequests);
  if (Array.isArray(u.doDuration)) add("Durable Objects", "Duration", "GB-s", sumBy(u.doDuration.map((r) => ({ ...r, gbs: (r.activeTime / 1e6) * 0.125 })), "date", "gbs"), P.doGbSeconds);
  if (Array.isArray(u.doStorage)) add("Durable Objects", "Stored", "GB", sumBy(u.doStorage.map((r) => ({ ...r, gb: r.storedBytes / GB })), "date", "gb"), P.doStorageGb, "storage");
  if (Array.isArray(u.r2Ops)) {
    const cls = u.r2Ops.map((r) => ({ ...r, cls: r2Class(r.action) }));
    add("R2", "Class A (writes, lists)", "", sumBy(cls.filter((r) => r.cls === "A"), "date", "requests"), P.r2ClassA);
    add("R2", "Class B (reads)", "", sumBy(cls.filter((r) => r.cls === "B"), "date", "requests"), P.r2ClassB);
  }
  if (Array.isArray(u.r2Storage)) add("R2", "Stored", "GB", sumBy(u.r2Storage.map((r) => ({ ...r, gb: r.bytes / GB })), "date", "gb"), P.r2StorageGb, "storage");
  if (Array.isArray(u.d1)) {
    add("D1", "Rows read", "", sumBy(u.d1, "date", "rowsRead"), P.d1RowsRead);
    add("D1", "Rows written", "", sumBy(u.d1, "date", "rowsWritten"), P.d1RowsWritten);
  }
  if (Array.isArray(u.d1Storage)) add("D1", "Stored", "GB", sumBy(u.d1Storage.map((r) => ({ ...r, gb: r.bytes / GB })), "date", "gb"), P.d1StorageGb, "storage");
  const fixedAll = [...(paid ? [{ name: "Workers Paid plan", monthly: PRICES.base }] : []), ...fixed];
  const fixedDay = fixedAll.reduce((a, f) => a + f.monthly, 0) / daysInMonth;

  const days = dates.map((d) => {
    const row = { date: d, fixed: fixedDay };
    for (const [name, s] of Object.entries(services)) row[name] = s.daily[d] || 0;
    row.total = Object.entries(row).reduce((a, [k, v]) => (k === "date" ? a : a + v), 0);
    return row;
  });
  const monthToDate = days.reduce((a, r) => a + r.total, 0);
  // Projection: metered use goes on at this month's daily rate; storage stays
  // where it is today. Both priced for the whole month.
  const scale = daysInMonth / today;
  const lineMonth = (l) =>
    l.kind === "storage" ? Math.max(0, l.amount - l.price.included) * l.price.usd : (Math.max(0, l.amount * scale - l.price.included) / l.price.per) * l.price.usd;
  const projected = fixedAll.reduce((a, f) => a + f.monthly, 0) + Object.values(services).reduce((a, s) => a + s.lines.reduce((b, l) => b + lineMonth(l), 0), 0);
  return {
    plan: paid ? "Workers Paid" : "Free",
    currency: "USD",
    month: dates[0]?.slice(0, 7),
    daysInMonth,
    monthToDate,
    projected,
    fixed: fixedAll,
    services: Object.entries(services).map(([name, s]) => ({
      name,
      lines: s.lines.map(({ label, unit, amount, included, usd, kind, ...rest }) => ({ label, unit, amount, included, usd, projected: lineMonth({ kind, amount, ...rest }) })),
      usd: s.lines.reduce((a, l) => a + l.usd, 0),
      projected: s.lines.reduce((a, l) => a + lineMonth(l), 0),
    })),
    days: days.reverse(),
  };
}

/** Who uses what: each Worker's requests, CPU and Durable Object requests,
 * with its share of the Workers and Durable Objects charges; each bucket and
 * database with its size and operations. */
export function breakdown(usage, est) {
  const svc = Object.fromEntries((est.services || []).map((s) => [s.name, s.usd]));
  const workers = {};
  for (const r of usage.workers || []) {
    const w = (workers[r.script] ||= { script: r.script, requests: 0, cpuMs: 0, doRequests: 0 });
    w.requests += r.requests;
    w.cpuMs += r.cpuTimeUs / 1000;
  }
  for (const r of usage.doRequests || []) (workers[r.script] ||= { script: r.script, requests: 0, cpuMs: 0, doRequests: 0 }).doRequests += r.requests;
  const totReq = Object.values(workers).reduce((a, w) => a + w.requests, 0) || 1;
  const totDo = Object.values(workers).reduce((a, w) => a + w.doRequests, 0) || 1;
  const perWorker = Object.values(workers)
    .map((w) => ({ ...w, usd: ((svc.Workers || 0) * w.requests) / totReq + ((svc["Durable Objects"] || 0) * w.doRequests) / totDo }))
    .sort((a, b) => b.usd - a.usd || b.requests - a.requests);
  const buckets = {};
  for (const r of usage.r2Storage || []) {
    const b = (buckets[r.bucket] ||= { name: r.bucket, kind: "R2", bytes: 0, classA: 0, classB: 0 });
    b.bytes = Math.max(b.bytes, r.bytes);
  }
  for (const r of usage.r2Ops || []) {
    const b = (buckets[r.bucket] ||= { name: r.bucket, kind: "R2", bytes: 0, classA: 0, classB: 0 });
    const c = r2Class(r.action);
    if (c === "A") b.classA += r.requests;
    if (c === "B") b.classB += r.requests;
  }
  const dbs = {};
  for (const r of usage.d1 || []) {
    const d = (dbs[r.database] ||= { name: r.database, kind: "D1", bytes: 0, rowsRead: 0, rowsWritten: 0 });
    d.rowsRead += r.rowsRead;
    d.rowsWritten += r.rowsWritten;
  }
  for (const r of usage.d1Storage || []) {
    const d = (dbs[r.database] ||= { name: r.database, kind: "D1", bytes: 0, rowsRead: 0, rowsWritten: 0 });
    d.bytes = Math.max(d.bytes, r.bytes);
  }
  // Each store's share of its service's charge, by what drives it (operations, else size).
  // (weights: list prices per operation, per row and per GB-month).
  const P = PRICES;
  const r2Weight = (b) => (b.classA * P.r2ClassA.usd) / P.r2ClassA.per + (b.classB * P.r2ClassB.usd) / P.r2ClassB.per + (b.bytes / GB) * P.r2StorageGb.usd;
  const d1Weight = (d) => (d.rowsWritten * P.d1RowsWritten.usd) / P.d1RowsWritten.per + (d.rowsRead * P.d1RowsRead.usd) / P.d1RowsRead.per + (d.bytes / GB) * P.d1StorageGb.usd;
  const r2Tot = Object.values(buckets).reduce((a, b) => a + r2Weight(b), 0) || 1;
  const d1Tot = Object.values(dbs).reduce((a, d) => a + d1Weight(d), 0) || 1;
  const storage = [
    ...Object.values(buckets).map((b) => ({ ...b, usd: ((svc.R2 || 0) * r2Weight(b)) / r2Tot })),
    ...Object.values(dbs).map((d) => ({ ...d, usd: ((svc.D1 || 0) * d1Weight(d)) / d1Tot })),
  ].sort((a, b) => b.usd - a.usd || b.bytes - a.bytes);
  return { perWorker, storage };
}

// ---- Cloudflare's usage, this month, by day ----

export const COST_QUERIES = {
  workers: `query($a: String!, $since: Time!) { viewer { accounts(filter: { accountTag: $a }) {
    rows: workersInvocationsAdaptive(limit: 2000, filter: { datetime_geq: $since }) { sum { requests cpuTimeUs } dimensions { date scriptName } } } } }`,
  doRequests: `query($a: String!, $since: Time!) { viewer { accounts(filter: { accountTag: $a }) {
    rows: durableObjectsInvocationsAdaptiveGroups(limit: 2000, filter: { datetime_geq: $since }) { sum { requests } dimensions { date scriptName } } } } }`,
  doDuration: `query($a: String!, $since: Time!) { viewer { accounts(filter: { accountTag: $a }) {
    rows: durableObjectsPeriodicGroups(limit: 2000, filter: { datetime_geq: $since }) { sum { activeTime } dimensions { date } } } } }`,
  doStorage: `query($a: String!, $since: Time!) { viewer { accounts(filter: { accountTag: $a }) {
    rows: durableObjectsStorageGroups(limit: 2000, filter: { datetime_geq: $since }) { max { storedBytes } dimensions { date } } } } }`,
  r2Ops: `query($a: String!, $since: Time!) { viewer { accounts(filter: { accountTag: $a }) {
    rows: r2OperationsAdaptiveGroups(limit: 5000, filter: { datetime_geq: $since }) { sum { requests } dimensions { date bucketName actionType } } } } }`,
  r2Storage: `query($a: String!, $since: Time!) { viewer { accounts(filter: { accountTag: $a }) {
    rows: r2StorageAdaptiveGroups(limit: 2000, filter: { datetime_geq: $since }) { max { payloadSize metadataSize } dimensions { date bucketName } } } } }`,
  d1: `query($a: String!, $d: Date!) { viewer { accounts(filter: { accountTag: $a }) {
    rows: d1AnalyticsAdaptiveGroups(limit: 2000, filter: { date_geq: $d }) { sum { rowsRead rowsWritten } dimensions { date databaseId } } } } }`,
  d1Storage: `query($a: String!, $d: Date!) { viewer { accounts(filter: { accountTag: $a }) {
    rows: d1StorageAdaptiveGroups(limit: 2000, filter: { date_geq: $d }) { max { databaseSizeBytes } dimensions { date databaseId } } } } }`,
};

/** Each query's rows, flattened: { name: [rows] | { error } }. */
export const SHAPE = {
  workers: (x) => ({ date: x.dimensions.date, script: x.dimensions.scriptName, requests: x.sum.requests, cpuTimeUs: x.sum.cpuTimeUs || 0 }),
  doRequests: (x) => ({ date: x.dimensions.date, script: x.dimensions.scriptName, requests: x.sum.requests }),
  doDuration: (x) => ({ date: x.dimensions.date, activeTime: x.sum.activeTime || 0 }),
  doStorage: (x) => ({ date: x.dimensions.date, storedBytes: x.max.storedBytes || 0 }),
  r2Ops: (x) => ({ date: x.dimensions.date, bucket: x.dimensions.bucketName, action: x.dimensions.actionType, requests: x.sum.requests }),
  r2Storage: (x) => ({ date: x.dimensions.date, bucket: x.dimensions.bucketName, bytes: (x.max.payloadSize || 0) + (x.max.metadataSize || 0) }),
  d1: (x) => ({ date: x.dimensions.date, database: x.dimensions.databaseId, rowsRead: x.sum.rowsRead, rowsWritten: x.sum.rowsWritten }),
  d1Storage: (x) => ({ date: x.dimensions.date, database: x.dimensions.databaseId, bytes: x.max.databaseSizeBytes || 0 }),
};

/** The costs panel: this month's estimate, by day, service, Worker and store. */
export async function costs(env, fetchFn = fetch, now = Date.now()) {
  if (!env.CLOUDFLARE_ANALYTICS_TOKEN || !env.CLOUDFLARE_ACCOUNT_ID) return { error: "CLOUDFLARE_ANALYTICS_TOKEN or CLOUDFLARE_ACCOUNT_ID not set" };
  const t = new Date(now);
  const first = new Date(Date.UTC(t.getUTCFullYear(), t.getUTCMonth(), 1));
  const vars = { a: env.CLOUDFLARE_ACCOUNT_ID, since: first.toISOString(), d: first.toISOString().slice(0, 10) };
  const usage = {};
  const errors = {};
  await Promise.all(
    Object.entries(COST_QUERIES).map(async ([name, query]) => {
      try {
        const r = await fetchFn(GQL, {
          method: "POST",
          headers: { Authorization: `Bearer ${env.CLOUDFLARE_ANALYTICS_TOKEN}`, "Content-Type": "application/json" },
          body: JSON.stringify({ query, variables: vars }),
        });
        const j = await r.json().catch(() => ({}));
        if (!r.ok || j.errors?.length) throw new Error((j.errors || []).map((e) => e.message).join("; ") || `HTTP ${r.status}`);
        usage[name] = (j.data?.viewer?.accounts?.[0]?.rows || []).map(SHAPE[name]);
      } catch (e) {
        errors[name] = String(e?.message || e).slice(0, 200);
      }
    }),
  );
  const est = estimate(usage, { now, plan: env.WORKERS_PLAN || "paid", fixed: parseFixed(env.FIXED_COSTS) });
  return { ...est, ...breakdown(usage, est), errors, asOf: new Date(now - (now % DAY_MS)).toISOString().slice(0, 10) };
}
