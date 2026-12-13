# Costs

Monthly running costs of TrainRadar, kept by the maintainer.

**Live estimate:** the ops dashboard (https://ops.mytrainradar.com/) has a "Costs this
month" panel: Cloudflare's usage this month (Workers, Durable Objects, R2, D1), day by
day, priced at Cloudflare's list prices after what the plan includes, by service, by
day, by Worker and by bucket or database, with a projection for the whole month
(`backend-ops/src/costs.js`; the prices are in `PRICES` there). Two repository
variables set it up: `WORKERS_PLAN` (`paid`, the default, or `free`) and
`FIXED_COSTS` for what Cloudflare doesn't see, e.g.
`Domain mytrainradar.com: 12/year; Something: 3/month`. Cloudflare's invoice
(Billing) stays the real figure. Pages, GitHub Actions (public repository) and Google's
APIs cost nothing today; Google Play's fee on Pro sales comes out of revenue.

**R2 writes** (Class A, $4.50 a million past the first million) were most of the bill:
every live country wrote its feed and its `status.json` on every poll. Since Dec 2026
the live-countries Worker (`backend-eu`) writes a feed only when its entities change,
`status.json` when a feed changed or a country starts or stops failing (else at most
every 30 s), and each saved state file (Germany, Denmark, Poland) at most every 2
minutes; a country whose data stops changing (at night) polls 2×, then 4×, less often
until something changes; Australia, New Zealand and Sweden poll every 10, 15 and 12 s.

The table below is for the actuals. Estimates come from
the plan ([plan-c.md](plan-c.md), section 8). Fill in the actuals from the Cloudflare
dashboard (Workers & Pages → Usage; R2 → Metrics; Billing) once a month.

| Month | Workers plan | Worker requests | DO requests | R2 Class A (writes) | R2 Class B (reads) | R2 storage | D1 storage | Domain | Total | Notes |
|---|---|---:|---:|---:|---:|---:|---:|---|---:|---|
| 2026-11 | Free / Paid ($5) | | | | | | | | | C1 poller started |

## Expected usage of the central poller (C1)

- **Renfe requests**: about 14 a minute in total (4 feeds every 15–20 s, alerts every
  2–5 min): ~20,000 a day, the same as one open browser tab used to make.
- **R2 writes (Class A)**: one per changed feed (~14/min) plus `status.json` (at
  most every 30 s unless something changed): roughly 600–700k a month, inside the
  free 1M.
- **Durable Object**: one alarm every ~5–15 s plus one cron call a minute:
  ~15,000 requests a day.
- **The UK's connection** to Network Rail stays open ([backend-uk/README.md](../backend-uk/README.md)),
  so its Durable Object is in memory all day: up to 128 MB × 86,400 s ≈ 11,000 GB-s a day, some
  330,000 a month of the 400,000 Workers Paid includes; about $4 a month if all of it were on top.
- **Client reads**: through the bucket's custom domain, cached reads are free and
  don't invoke a Worker. Through the `workers.dev` staging URL, every read is a
  Worker request (100,000/day on the free plan).

## Alerts to set (dashboard)

- Billing → Notifications: usage alerts at 50 % and 80 % of the included Workers,
  R2 and D1 limits.
