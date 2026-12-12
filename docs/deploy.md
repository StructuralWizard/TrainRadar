# Deployment (Cloudflare, free tier)

The **Deploy** workflow (`.github/workflows/deploy.yml`) publishes:

| What | Where | Notes |
|---|---|---|
| Static site + reference data | Cloudflare Pages project `trainradar` → `https://trainradar.pages.dev` (or the subdomain Cloudflare assigns) | Created automatically on first deploy |
| CORS pass-through Worker | `https://trainradar-proxy.<your-subdomain>.workers.dev/` | Only the 5 Renfe feed paths, CORS only for the site's own URL |

It runs on every merge to `main`, nightly at 04:23 UTC (only if Renfe's
timetables changed or the data window needs moving), and manually from the
Actions tab. It never runs on pull requests, so PR code never sees the secrets.

## One-time setup

### 1. Cloudflare account

Free plan is enough. In the dashboard, open **Workers & Pages** once: that
creates your `*.workers.dev` subdomain, which the Worker needs.

### 2. API token (minimal permissions)

Cloudflare dashboard → **My Profile → API Tokens → Create Token → Create Custom Token**:

- **Token name:** `trainradar-deploy`
- **Permissions** (both *Account* level, nothing else):
  - `Account` · `Cloudflare Pages` · `Edit`
  - `Account` · `Workers Scripts` · `Edit`
- **Account Resources:** Include → *your account only*
- **Zone Resources:** none needed
- Optional: Client IP filtering (leave empty: GitHub runners have changing IPs),
  and a TTL if you want it to expire.

Copy the token once; Cloudflare won't show it again.

### 3. Account ID

Cloudflare dashboard → **Workers & Pages** → the right-hand panel shows
**Account ID**. (It's not secret, but keeping it as a secret keeps the
workflow simple.)

### 4. GitHub secrets

GitHub repo → **Settings → Secrets and variables → Actions → New repository secret**:

| Name | Value |
|---|---|
| `CLOUDFLARE_API_TOKEN` | the token from step 2 |
| `CLOUDFLARE_ACCOUNT_ID` | the ID from step 3 |

Never paste these anywhere else (chat, issues, code).

Optional hardening: the jobs use the GitHub environment **production** (created
automatically). In **Settings → Environments → production** you can limit it
to the `main` branch, or require your approval before each deploy.

### 5. First deploy

Merge the A7 PR, or run **Actions → Deploy → Run workflow**. The run summary
shows the live URL and a smoke test of the live site.

## What gets cached

| Path | Cache |
|---|---|
| `data/*.bin.gz` (content-hashed) | 1 year, immutable |
| `data/manifest.json` | 5 min |
| `vendor/`, `icons/` | 1 day |
| everything else | `no-cache` (revalidated every load, cheap 304s) |

The data files are gzip-compressed at build time and decompressed in the
browser, so phones download the small size however they're served.

## When a country's build fails

The site is published whole, and each country's data step may fail without stopping the deploy (an
outside download, a bad feed). A country that is switched on but wasn't built keeps the data deployed
before: `tools/keep-previous-data.py` downloads it back from the live site, by the list
(`data/<code>/files.txt`) the deploy before wrote, all files or none. A country switched off
(`XX_ENABLED` not `true`) is never brought back. The maintainer gets a Telegram message
(`ALERTS_TELEGRAM_*`) naming the countries kept, and any that couldn't be and are gone from the site.

## Free-tier limits

- **Pages:** unlimited requests and bandwidth for static assets; 500 builds a
  month (we deploy from GitHub Actions, so builds aren't used).
- **Workers:** 100,000 requests a day. Each open tab polls about 4 feeds every
  30 s plus alerts every 2 min, ≈ 510 requests an hour, so the free tier covers
  roughly 195 viewing hours a day. Polling pauses in hidden tabs. If that's
  ever not enough, the paid Workers plan starts at $5/month.

## Central live poller (phase C1)

`backend/` fetches Renfe's feeds once for everyone and stores them in the R2 bucket
`trainradar-live`. It's deployed by `deploy.yml` (job "deploy the live poller") only
when the repository variable `LIVE_ENABLED` is `true`. Steps, in order:

1. **API token rights.** Cloudflare dashboard → My Profile → API Tokens → edit the
   token used for `CLOUDFLARE_API_TOKEN` and add:
   - `Account` · `Workers R2 Storage` · `Edit` (create the bucket, set its CORS rules)
   - `Account` · `Workers Scripts` · `Edit` is already there (it also covers the
     Durable Object).
   The secret's value doesn't change.
2. **R2.** Dashboard → R2 → enable R2 once (the free tier needs a card on file; usage
   stays inside the free tier, see [costs.md](costs.md)).
3. **Turn it on.** GitHub → Settings → Secrets and variables → Actions → Variables →
   New repository variable `LIVE_ENABLED` = `true` (a variable on the `production`
   environment works too), then run Actions → Deploy → Run
   workflow. The job creates the bucket, sets its CORS rules from
   `backend/r2-cors.json` and deploys the `trainradar-live` Worker.
4. **Check.** Open `https://trainradar-live.<your-subdomain>.workers.dev/rt/status.json`:
   every feed should show `"ok": true` and a `fetchedAt` from the last minute.
5. **Monitoring.** Add the repository variable `LIVE_BASE` with that URL (later the
   custom domain). The "Live check" workflow then runs every 30 min and fails (GitHub
   emails you) if a feed hasn't been fetched for 5 minutes.
6. **Custom domain (needs a domain, ~£10/year).** Once you've bought one and added it
   to Cloudflare: R2 → `trainradar-live` → Settings → Custom Domains → Connect domain →
   `live.<your-domain>`. Clients then read `https://live.<your-domain>/rt/...` from the
   CDN; cached reads don't count as Worker requests or R2 operations. Don't use the
   rate-limited `r2.dev` URL in production. Then set `LIVE_BASE` to the custom domain.
7. **Usage alerts.** Billing → Notifications: alerts at 50 % and 80 % of the included
   limits.

**Kill switch:** set `POLLER_ENABLED = "false"` in `backend/wrangler.toml` and deploy,
or delete the `LIVE_ENABLED` variable and remove the Worker in the dashboard. The site
keeps using the old pass-through Worker until phase C2 switches it, and it stays
deployed as the fallback.

## Site reads the live poller (phase C2)

The site reads the central poller's bucket only once it has a public, CDN-cached URL:
set the repository variable **`LIVE_PUBLIC_URL`** to the bucket's custom domain
(e.g. `https://live.<your-domain>`, step 6 above) and run Deploy. The site then:

- reads `rt/status.json` every 10 s and downloads a feed only when Renfe changed it;
- falls back to the pass-through Worker after 3 failures in a row, for 10 minutes;
- allows exactly those two origins in its Content-Security-Policy (the build checks).

Without `LIVE_PUBLIC_URL` the site keeps using the pass-through, as before. Don't point
it at the `workers.dev` address: every client read there is a Worker request (more than
the pass-through uses today), while reads through the custom domain come from the CDN.

**Kill switch:** delete `LIVE_PUBLIC_URL` and run Deploy: the site goes back to the
pass-through.

## Delay history (phase C3)

The same Worker also runs the **history recorder** (a second Durable Object running the
app's engine), the D1 database `trainradar-history` and the public, read-only API
`/v1/history/*` ([backend/README.md](../backend/README.md#delay-history-phase-c3)). It
stays off until you turn it on, because it needs a paid plan:

1. **Workers Paid ($5/month).** A recording cycle takes ~30–70 ms of CPU, over the free
   plan's 10 ms. Dashboard → Workers & Pages → Plans → Workers Paid. It also includes
   5 GB of D1, enough for the 12 months kept in the database.
2. **API token rights.** Add `Account` · `D1` · `Edit` to the deploy token (the secret's
   value doesn't change). R2 rights from C1 also cover the second, private bucket
   `trainradar-history` (backups and archives).
3. **Turn it on.** Repository variable `RECORDER_ENABLED` = `true`, then Actions →
   Deploy → Run workflow. The job creates the database (once), applies
   `backend/migrations/`, creates the private bucket with a 90-day expiry for
   `backups/` and a 14-day one for `gps/`, and deploys with the recorder on.
4. **Check.** `https://live.<your-domain>/rt/recorder.json` shows `"ok": true` and an
   `updatedAt` from the last 5 minutes; `rt/summary.json` lists every live train;
   `replay/<date>/<hour>.json.gz` (UTC) holds a frame a minute of every train as the map
   showed it, for the app's replay (TrainRadar Pro), and `replay/first.json` the first
   hour. About 3–10 MB a day gzipped (1–4 GB a year) in the live bucket: inside R2's
   free 10 GB for the first years, then about $0.015 per GB-month; one write every 5
   minutes. Repository variable `REPLAY_ENABLED` = `false` stops it.
   `notices/<date>.json` (Madrid date) lists every Renfe notice seen active that day,
   with when it was first and last seen, for the app's notices history (TrainRadar Pro),
   and `notices/first.json` the first day: a few KB a day, rewritten when a notice
   appears or changes and otherwise every 10 minutes.
   `rt/fixes.tsv` says since when each AV/LD/MD GPS position has stayed put (that feed
   gives positions no time: apps use it so a frozen position isn't taken as fresh). The
   "Live check" workflow also checks the recorder (stale over 15 min, an error, or the
   database over 4 GB) once `RECORDER_ENABLED` is set.
   `trainradar-history/gps/<date>/<hour>.ndjson.gz` (private) logs every train's raw
   GPS fix, at most one a minute per train, to check the track network later; kept 14
   days. `rt/recorder.json` shows how many fixes the current hour holds (`last.gps`).
5. **API domain (optional).** Workers & Pages → `trainradar-live` → Settings → Domains &
   Routes → Add → Custom domain → `api.<your-domain>`. The API then answers at
   `https://api.<your-domain>/v1/history/lines?days=7` (also on the `workers.dev` URL).
6. **Site domain (optional).** Workers & Pages → `trainradar` (the Pages project) → Custom
   domains → Set up a custom domain → `mytrainradar.com` (and again for
   `www.mytrainradar.com`). Cloudflare adds the DNS records itself when the domain is on
   Cloudflare. Both addresses are already allowed by the live bucket's CORS
   (`backend/r2-cors.json`), the poller and API (`backend/wrangler.toml`) and the
   pass-through (`deploy.yml`). The site also stays on `trainradar.pages.dev`.

**Data kept:** every finished run in `trips` for 12 months (then moved to the archive),
daily per-line and per-station figures forever. Daily backups in
`trainradar-history/backups/days/` (kept 90 days), one archive file per month in
`trainradar-history/archive/` (never deleted). Raw GPS fixes in
`trainradar-history/gps/` (kept 14 days). D1 Time Travel restores the last 30 days.

**Kill switch:** delete `RECORDER_ENABLED` (or set it to anything else) and run Deploy:
the recorder stops after its next cycle; the API keeps serving what's stored.

### History teaser on the site (phase C2b)

Train popups show the line's punctuality over the last 7 days (share on time, 5+ min
late, median delay, runs recorded), read from the history API. Set the repository
variable **`API_PUBLIC_URL`** = `https://api.<your-domain>` (step 5 of "Delay history")
and run Deploy; the build adds that origin to the CSP. Without it the teaser stays
hidden. It's also hidden for a line with fewer than 5 recorded runs, and when the API
doesn't answer. One request per line per page load, cached for an hour at the edge.

### App and coffee links

`web/js/config.js` has `playUrl` (Google Play listing) and `coffeeUrl` ("Invítame a un
café", web only). Both are empty, which hides every link, the app banner and the
"delay alerts → Android app" link in train popups. Fill them in once the listing / page
exists.

### Legal pages

`web/legal/` holds the privacy policy, terms, provider identification and data licences
(ES + EN), linked from the About panel (ⓘ), with Metranos Ltd's details (company
16886706, 128 City Road, London EC1V 2NX; support@metranos.com; English law). They were
reviewed and approved by Metranos Ltd's legal advisers in November 2026 (see
[legal-review.md](legal-review.md)); update the "last updated" dates when they change, and have
material changes reviewed again.

## Ireland (docs/europe/ie.md)

- **Turning it on:** set the repository (or production environment) variable **`IE_ENABLED`** =
  `true`.
- **What the deploy then builds:**
  - `data/ie/` from Irish Rail's timetable (the NTA's GTFS, no key) and Ireland's OpenStreetMap
    track;
  - `data/ie/plan/`, as far as the NTA publishes (about 3 weeks).
- **Daily rebuild:** with Ireland on, the deploy rebuilds daily, because the live feed only matches
  the same day's file.
- **If Ireland's build fails,** the rest of the site still deploys.
- **Live data:** once the GitHub secret `IE_NTA_API_KEY` exists, the `eu` job deploys
  `backend-eu/`, which writes `ie/rt/` on the live domain ([backend-eu/README.md](../backend-eu/README.md)).
  Check `ie/rt/status.json` there.
- **The UK ingest** redeploys only when `backend-uk/` changed, or from Run workflow. Each restart
  risked Network Rail refusing its login for a while (AMQ339009).
- **Where it shows:**
  - while it's being built, Ireland is a hidden country (`hiddenCountries` in `web/js/config.js`);
  - the site opens it only from `?country=ie`, and the Android app not at all;
  - to offer it to everyone, move `"ie"` into `countries`.

## France and Luxembourg (docs/europe/fr.md, docs/europe/west-central.md)

- **Turning them on:** set the variables **`FR_ENABLED`** = `true` and **`LU_ENABLED`** = `true`.
  Neither needs a key.
- **What the deploy then builds:**
  - `data/fr/`: SNCF's timetable, one national region (TGV INOUI, OUIGO, Intercités, Lyria, ICE)
    and one per TER area, on France's OpenStreetMap track; and `data/fr/plan/`, 9 weeks ahead;
  - `data/lu/`: CFL's trains from Luxembourg's national GTFS, by timetable.
- **The first France build is slow:** Geofabrik's France extract is about 5 GB. The filtered track
  is then cached for the week.
- **Daily rebuild** with either on: SNCF publishes changes (strikes, works) the evening before.
- **Live data (France):** with `FR_ENABLED`, the `eu` job deploys `backend-eu/`, which writes
  `fr/rt/` every minute. Check `fr/rt/status.json` on the live domain.
- **Where they show:** hidden countries, opened only with `?country=fr` or `?country=lu`.
- **Testers:** once a device has opened any hidden country from its link, "Ir a…" and the network
  picker list every hidden country, marked *en pruebas* / *testing*.
- **Each deploy checks them:** the live smoke test opens every deployed country's `?country=` link
  and reports `country xx: OK, N trains` (or `FAIL`) in the run summary, without failing the deploy.
- **OpenStreetMap down:** if Geofabrik can't be reached after retries, a country is built without
  its track (trains drawn on straight lines between stations) instead of being left out.

## Switzerland, Sweden and Poland (M3, M5)

- **Turning them on:** **`CH_ENABLED`**, **`SE_ENABLED`**, **`PL_ENABLED`** = `true`, with their
  keys in GitHub (docs/europe/registrations.md). Each builds `data/ch/`, `data/se/`, `data/pl/`
  daily; a failure leaves that country out of the deploy and never stops the rest.
- **Live data:** Switzerland's trip updates and alerts (`ch/rt/`) and Poland's live running
  (`pl/rt/`, PKP PLK's JSON turned into GTFS-Realtime by the Worker) come from the `eu` job's
  Worker, which gets the keys as Worker secrets. Sweden's live delays (`se/rt/`) come from
  Trafiklab's regional feeds, one call every 8 s, kept to the trains in our timetable (the
  deploy publishes their trip ids as `data/se/rail-trips.txt`), and from Trafikverket's open
  API (`SE_TRAFIKVERKET_KEY`, optional: every train's delay by train number, every 24 s;
  its TrainMessage notices no longer exist in the API); needs `SE_TRAFIKLAB_RT_KEY` at the Silver
  level (about 7,700 calls a day) and its own switch, **`SE_LIVE_ENABLED`** = `true`;
  `SE_ENABLED` alone gives Sweden by timetable. Poland's disruptions become alerts every
  30 minutes (`pl/rt/alerts.pb`).
- **GTFS Sweden 3's quota:** its key allows 50 downloads a month. The deploy downloads it at
  most once a day and keeps it in the Actions cache (`se-gtfs-v1-<date>`); a failed download
  uses the latest earlier copy, and the Refdata workflow uses the cached copy whenever there
  is one. No retries: a refusal (HTTP 429) is the month's quota.
- **Tested on pull requests:** the Refdata workflow builds the three countries and calls each
  live source once through the Worker's own code (`tools/feed-check/eu-probe.mjs`), reporting
  how many live trips match the timetable. Approved by the maintainer (AGENTS.md).
- **Where they show:** hidden countries, `?country=ch`, `?country=se`, `?country=pl`.

## Austria (M4)

- **Turning it on:** **`AT_ENABLED`** = `true`, with `AT_MVO_USERNAME` and `AT_MVO_PASSWORD`
  (the data portal's login). By timetable only; `?country=at`.

## Czechia (M6)

- **Turning it on:** **`CZ_ENABLED`** = `true` (the timetable), `?country=cz`. No key.
- **Live data:** **`CZ_LIVE_ENABLED`** = `true` deploys Golemio's feeds to the `eu` Worker
  (`cz/rt/`): PID's trains in Prague and Central Bohemia, with GPS and delays, matched to the
  timetable by train number; the rest of the country stays by timetable. Golemio's GTFS-Realtime
  needs no key (`CZ_GOLEMIO_KEY` isn't used). Read Golemio's terms of use before turning it on.
- **What the deploy builds:** `data/cz/` (`cz` long distance, `cz-r` regional) and its `plan/`, from
  CIS JŘ's national timetable (`tools/cisjr-gtfs.py`): the NeTEx trains minus the CZPTT
  cancellations of the next nine days. CIS JŘ has no coordinates, so stations are placed from
  OpenStreetMap (weekly, with the track); the build's report says how many were found.
- **Rebuilt daily** (cancellations change every day). The portal's files are cached between runs, so
  a day's run downloads only the new ones; the first run fetches a few thousand small files.

## Italy (M7)

- **Turning it on:** **`IT_ENABLED`** = `true`. No key. Trenitalia's timetable from the national
  access point (CCISS) and Trenord's for Lombardy (when its portal serves it); by timetable;
  `?country=it`. See [europe/it.md](europe/it.md).

## Hungary (M4)

- **Turning it on:** **`HU_ENABLED`** = `true`, with `HU_MAV_USERNAME` and `HU_MAV_PASSWORD` (the
  login MÁV sends after its GTFS form). By timetable only; `?country=hu`.
- **What the deploy builds:** `data/hu/` (`hu` InterCity, EuroCity, railjet xpress and fast trains;
  `hu-r` stopping trains and Budapest's suburban lines) and its `plan/`, from MÁV Group's daily GTFS
  (MÁV-START, GYSEV and the Children's Railway). Replacement buses are left out.

## Germany

- **Turning it on:** **`DE_ENABLED`** = `true`. No key: DELFI's national GTFS downloads without a
  login; `?country=de`.
- **Live data:** **`DE_LIVE_ENABLED`** = `true`, with `DE_DB_CLIENT_ID` and `DE_DB_API_KEY`, deploys
  DB's OpenBoards to the `eu` Worker (`de/rt/`): the 2,000 busiest stations' departure boards
  (`data/de/boards.txt`, published by the Germany step) merged into trip updates by train number.
- **What the deploy builds:** `data/de/` (`de` long distance; one region per Land, some joined) and
  its `plan/`. The OpenStreetMap extract for the track is Geofabrik's Germany (about 4.5 GB),
  cached for the week; the first run takes longer.

## Belgium

- **Turning it on:** **`BE_ENABLED`** = `true` (the timetable) and **`BE_LIVE_ENABLED`** = `true`
  (SNCB's trip updates and alerts in the `eu` Worker), with `BE_SNCB_KEY`; `?country=be`.
- **Terms:** SNCB's feeds are marked non-commercial; the maintainer has SNCB's written permission
  (confirmed 12 December 2026, docs/europe/west-central.md).
- **Quota:** the gateway allows 100 live calls a day, so the Worker calls every 15 minutes (96 a
  day): delays every 15 minutes, alerts every 3 hours.

## New South Wales (Australia)

- **Turning it on:** **`AU_NSW_ENABLED`** = `true` (the timetable) and **`AU_NSW_LIVE_ENABLED`** =
  `true` (GPS, delays and alerts in the `eu` Worker), with `AU_NSW_API_KEY`; `?country=au`.
- **Victoria:** **`AU_VIC_ENABLED`** = `true` adds it to the same Australia build
  ([world/au-vic.md](world/au-vic.md)); **`AU_VIC_LIVE_ENABLED`** = `true` adds its live data to the
  Australia Worker part (with `AU_VIC_API_KEY`, and New South Wales' live data on). See [world/au-nsw.md](world/au-nsw.md).

## New Zealand (Wellington, Auckland)

- **Turning it on:** **`NZ_WLG_ENABLED`** = `true` (Metlink, Wellington) and/or
  **`NZ_AKL_ENABLED`** = `true` (Auckland Transport) build their timetables (no key) into one
  `data/nz/`; `?country=nz`. **`NZ_LIVE_ENABLED`** = `true` adds both regions' GPS, delays and
  alerts in the `eu` Worker, with `NZ_METLINK_API_KEY` and `NZ_AT_API_KEY`. See [world/nz-wlg.md](world/nz-wlg.md) and
  [world/nz-akl.md](world/nz-akl.md).

## Singapore (estimated)

- **Turning it on:** **`SG_ENABLED`** = `true` builds an estimated MRT/LRT timetable (OpenStreetMap
  and `tools/sg/lines.tsv`; LTA publishes none) into `data/sg/`; `?country=sg`.
  **`SG_LIVE_ENABLED`** = `true` adds LTA DataMall's train service alerts in the `eu` Worker, with
  `SG_LTA_ACCOUNT_KEY`. See [world/sg.md](world/sg.md).

## Cab-ride videos

- **Nothing to turn on:** every deploy writes each country's `cabrides.json` next to its data
  from `refdata/cabrides/` (`tools/cabrides/build.py`), no key ([plan-cab-rides.md](plan-cab-rides.md)).
- **Weekly check:** the "Cab-ride videos check" workflow (Mondays) asks YouTube's public oEmbed
  address about each video, one request every half second, and caches the ones gone; the next
  deploy leaves them out. A list hiding more than a third of the videos is ignored.
- **Adding videos:** rows in the CSVs, by pull request.

## Portugal

- **Turning it on:** **`PT_ENABLED`** = `true` builds Portugal into `data/pt/`, by timetable
  (Portugal publishes no live data), no key: Lisbon (Fertagus, CC BY 4.0, and Lisbon Metro from
  dados.gov.pt, CC BY) and CP's national timetable.
- **CP:** built by default since 2026-11-26. CP publishes its GTFS for anyone at
  publico.cp.pt but states no licence; it is credited ("CP – Comboios de Portugal"), without
  CP's logo or any suggestion of endorsement, while CP's reply to our letter is pending
  ([europe/pt.md](europe/pt.md)). **`PT_CP_ENABLED`** = `false` leaves CP out at the next
  deploy (Lisbon only), if CP objects.

## Japan (Tokyo, Kōchi)

- **Turning it on:** **`JP_ENABLED`** = `true` builds Tokyo (Toei's subway, Toden Arakawa tram and
  Nippori-Toneri Liner) and Kōchi (Tosaden's trams) from ODPT's public API (CC BY 4.0, no key)
  into `data/jp/`. **`JP_LIVE_ENABLED`** = `true` adds Toei's GTFS-Realtime (positions, delays,
  alerts) in the `eu` Worker: one call every 15 s, 5,760 a day of ODPT's 24,000.
- Still hidden in the app (`hiddenCountries`); `?country=jp` opens it. See [world/jp.md](world/jp.md).

## Travellers' reports (UK, docs/plan-crowd-reports.md)

`backend-reports/` (Worker `trainradar-reports`, at `reports.mytrainradar.com`) takes reports
from the Android app and writes the counts above the threshold to `uk/rt/reports.json` in the
live bucket every 30 s when something changed (and every 5 minutes anyway), and every 5
minutes `uk/rt/reports-stats.json`, how often those counts were later confirmed by the official
feeds. Off until set up:

1. **Play Integrity.** Play Console → *Test and release → App integrity → Play Integrity API*:
   link a Google Cloud project. In that project, enable the *Google Play Integrity API*, create a
   service account with no roles, make a JSON key, and save it as the GitHub secret
   `PLAY_INTEGRITY_CREDENTIALS`. It's used only with the `playintegrity` scope, to decode the
   app's tokens.
2. **Repository variable `REPORTS_ENABLED`**: `true` deploys the Worker and takes reports;
   `false` keeps it deployed but refuses every report and publishes `{"on": false}`, which hides
   the app's button at once (no release needed). Unset: not deployed.
3. Before turning it on for users: the privacy policy and terms (done, reviewed), the short DPIA,
   and the Play data safety form ([play-store.md](play-store.md#once-travellers-reports-are-on-uk-docsplan-crowd-reportsmd)).

The Android build points at `https://reports.mytrainradar.com/` (repository variable
`REPORTS_PUBLIC_URL` overrides it); the button shows only while `reports.json` says
`{"on": true}`. No coordinates, IP addresses or request logs: observability is off for the
Worker, and it never reads the client's address.

## The world view (website and app)

- **`data/world.json`**, built by the deploy (`tools/world/build.mjs`) from each country's
  `summary.json` (refdata-build): stations, lines, trains running each half hour of the window,
  and a coarse network (stop-to-stop segments on a 0.02° grid).
- **`world/live.json`** on the live domain, written every 10 minutes by the `eu` Worker's cron
  from the status files already in the bucket (no provider calls): live trains per country.
- Zoomed out below 3.5 the page draws the networks and each country's summary, not trains.
- The Android app shows it too: it fetches the site's `data/world.json` (bundled copy for
  offline starts, `tools/build-app.sh`).

## Calls to providers (all countries)

The `eu` Worker's planned rates are within each provider's published quota (the comment at the
top of each `backend-eu/src/<country>.js`). Three guards in `backend-eu/src/cycle.js` keep a fault
from turning into a ban:
- a **429 or 503** pauses the whole country for as long as Retry-After asks (at least the
  backoff), rotating countries included;
- a **401, 403 or 404** rests that one feed for 30 minutes while the country's other feeds go on;
- a **daily cap** per country (its planned calls and a quarter more, UTC day) stops calls if a
  scheduling fault ever doubles the rate. `status.json` shows `callsToday` and `dailyCap`.

## Slovakia and Estonia (M4)

- **Turning them on:** **`SK_ENABLED`** and **`EE_ENABLED`** = `true`. No keys, no live data: trains
  go by timetable, and nothing is deployed to the live Worker.

## Finland, Norway and the Netherlands (M2)

- **Turning them on:** the variables **`FI_ENABLED`**, **`NO_ENABLED`** and **`NL_ENABLED`** = `true`.
  No keys.
- **What the deploy then builds:** `data/fi/`, `data/no/` and `data/nl/`, each with its `plan/`, on
  the country's OpenStreetMap track. `tools/fetch-eu.sh` downloads each country's timetable and,
  for Norway and the Netherlands, cuts it to trains with `tools/gtfs-rail.py`.
- **Live data:** the `eu` job deploys `backend-eu/` with each switch; check `fi/rt/status.json`,
  `no/rt/status.json` and `nl/rt/status.json` on the live domain.
- **Set the variables before merging** (or run the Deploy workflow afterwards): the live Worker
  only reads them when it's deployed.
