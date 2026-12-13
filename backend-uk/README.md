# UK ingest Worker (plan 3, phase 3c)

Network Rail's live train movements (TRUST) for the app's United Kingdom view, kept apart
from `backend/` (Spain) so a UK problem never touches Renfe's poller or recorder.

Every minute a Durable Object alarm:

1. **Takes TRUST's messages** from the durable subscription `trainradar-uk-2` on
   `TRAIN_MVT_ALL_TOC`, over one connection kept open between the minutes (`link.js`):
   `publicdatafeeds.networkrail.co.uk:61618` (STOMP, ActiveMQ Artemis), logged in with
   `client-id: trainradar-uk-2` and `heart-beat: 10000,10000` (a newline every 4 s from us).
   It logs in only when there is no connection: after a redeploy, or when it was cut. The
   broker keeps queueing meanwhile; what is lost is at most the last minute's messages
   that had arrived and weren't saved when the Worker stopped.
2. **Updates the trains** (`trust.js`): an activation links TRUST's `train_id` to its schedule
   (UID, start date, STP indicator, service date); each movement sets the delay
   (actual − planned); cancellations at origin cancel the run; trains are forgotten 4 h
   after their last news or 30 min after they terminate.
3. **Writes** to the live bucket (`cycle.js`), served from the same live domain as Spain's:
   - `uk/rt/trip_updates.pb`: GTFS-Realtime TripUpdates (`gtfsrt.js`), one per running
     train, trip id `UID:start date:STP` as in the timetable built by `refdata-build`
     (`--uk-schedule`), so the app's engine matches them like Renfe's. TRUST is reported
     to swap the P and O indicators, so both ids are published; only one exists.
   - `uk/rt/status.json`: what the last minute brought (frames, messages, bytes, time), trains, delays,
     cancellations, errors. Never the login.

4. **National Rail incidents** (`kb.js`), every 5 minutes when `NATIONAL_RAIL_KB_KEY` is set:
   the Knowledgebase incidents XML (Rail Data Marketplace, NRE incident schema v5) →
   `uk/rt/incidents.json` `{ updatedAt, source, notice, incidents: [{ id, summary, text,
   routes, operators, planned, priority, from, until, updated, url }] }`: incidents not
   cleared and not over, unplanned first. HTML is reduced to plain text; only links to
   `www.nationalrail.co.uk` are kept. The licence (docs/licenses/) asks for a credit, without
   implying endorsement ("National Rail", per the Rail Data Marketplace), and an accuracy notice: both are in
   the file (`source`, `notice`) for the app to show. A failed fetch keeps the last file.

A failed login (or a cut connection) keeps the last `trip_updates.pb` and says why in
`status.json`: `error`, `failures`, `nextLoginAt`, and `connection` (`since` when it has been
connected, today's `logins`, and the `lastFailure`, kept after it recovers). The National
Rail notices and London keep updating meanwhile. Measured volumes: about 424 TRUST messages
and 300 KB a minute at peak (docs/data-sources-uk.md).

What it remembers between minutes is the whole state (`persist.js`), so a job with its own
interval can't forget when it last ran. Until 13 December 2026 the fields were listed by
hand and four were missing: the speed restrictions' capture logged in every minute instead
of every six hours, and London's docks, lifts and step-free stations were asked every minute.

## Refused logins (AMQ339009)

The broker answers `AMQ339009 Exception getting session` to an account that connects too
often. CACI, who run the feeds, as quoted on
[openraildata-talk](https://groups.google.com/g/openraildata-talk/c/Pg0c6CkVBdY) (May 2025):
some 100 connections in 15 minutes block the account for about 20 minutes, and a try during
them starts the 20 minutes again; users there report it at far lower rates, and the advice
is one lasting connection. Until 13 December 2026 the Worker logged in every minute, and
retried after 1, 2, 4… minutes: 17 of the 40 scheduled Live checks from 25 November found it refused.

So now: one connection; after a refusal one more try in 2 minutes (after a redeploy it may
only be our cut connection still holding the client-id), then none for 25 minutes at a time.
Other failures wait 1, 2, 4… minutes, at most an hour. A connection that lasts less than 5
minutes also waits before the next. Don't add another login on a timer.

## Settings

- `UK_ENABLED` (wrangler var): the kill switch; the deploy job sets it `true`.
- `NETWORK_RAIL_USERNAME`, `NETWORK_RAIL_PASSWORD`, `NATIONAL_RAIL_KB_KEY`: Worker secrets,
  put by the deploy job from the GitHub Actions secrets of the same names (stdin, never the
  command line). Without the KB key there are no incidents; everything else runs.
- Deploy: the `uk` job in `.github/workflows/deploy.yml`, only when the repository (or
  production environment) variable `UK_ENABLED` is `true`.

## Tests

`node --test backend-uk/test/*.test.mjs`: the STOMP client against a fake broker, TRUST
messages in their real shape, the GTFS-Realtime encoding (decoded back), a drain on a fake
broker (durable headers, never unsubscribes), and a full cycle writing to a fake bucket,
including a refused login; the lasting connection over many minutes, cut, silent and refused
(`link.test.mjs`).

## Heart-beats and the old subscription

The first version connected without heart-beats. A redeploy that stopped the Worker in the
middle of a drain left its connection open on the broker, which then kept the client-id
`trainradar-uk` taken: every login after it failed with `AMQ339009 Exception getting
session` (2026-11-12, 21:08 onwards). Now the Worker promises heart-beats and
sends them, so the broker drops a lost connection within seconds. The subscription moved to
`trainradar-uk-2`; the cycle tries (at most every 10 minutes) to remove the old one
(`OLD_SUBSCRIPTIONS`), so the broker stops queueing for it, and records when it has
(`oldSubscriptionsRemoved` in `status.json`).
