# UK buses Worker (`trainradar-bus`)

Phase B1 of [docs/plan-buses.md](../docs/plan-buses.md): England's live bus positions from the
Bus Open Data Service (BODS), polled once for everyone and served by map tile.

```
BODS (England's box, every 20 s) ──> BusLive Durable Object (memory: buses by z11 tile)
                                              │  asked only on a cache miss
phone ──> bus.mytrainradar.com/v1/tile/11/<x>/<y> ──> Worker ──> edge cache (15 s)
```

- `src/bods.js`: the request (England's bounding box; the key in `api_key=`, the only way BODS
  takes it, never logged) and the GTFS-Realtime parser.
- `src/tiles.js`: the zoom-11 index and the tile document:
  `{ at, z, x, y, b: [[id, route number, lon, lat, bearing, seen, trip id, route id, operator]] }`.
- `src/live.js`: one poll; 20 s by day, 60 s from 01:00 to 05:00 in London and while the feed
  doesn't change, back-off on errors (20 s doubling to 15 min), at most 6,000 calls a day.
- `src/index.js`: the Durable Object (positions in memory only: no R2 writes for them) and the
  Worker: `/v1/tile/11/<x>/<y>`, `/v1/status`; `bus/rt/status.json` in the live bucket every 5
  minutes for ops.
- Route numbers and operators: `data/uk/bus-routes.json` on the site, built weekly by the deploy
  (`tools/uk/bus-routes.py`) and read by the object once a day. Without it, buses have no numbers.
- Routes' lines: `/v1/lines/11/<x>/<y>`, one tile by byte range from `bus/lines/` in the live
  bucket (a file and its index, built on Sunday nights by the Bus lines workflow,
  `tools/uk/bus-lines.py`), cached at the edge for a day. Before the first build: 404.
- A stop's next departures: `/v1/stop/11/<x>/<y>/<stop id>`, and a trip's stops: `/v1/trip/<id>`,
  from `bus/times/` in the live bucket (built after the lines, `tools/uk/bus-times.py`); cached
  at the edge for a minute (stops) and an hour (trips). Before the first build: 404.

## Switching it on

1. The GitHub secret `UK_BODS_API_KEY` (set on 2026-12-01).
2. The repository variable `BUS_ENABLED=true`. The deploy's `bus` job then deploys the Worker
   with its custom domain `bus.mytrainradar.com` and sets the key as a Worker secret; the next
   site deploy builds the route numbers. `BUS_ENABLED` unset or anything but `true`: no calls to
   BODS (the deployed Worker answers 503 to tiles).
3. Check `https://bus.mytrainradar.com/v1/status` (and the ops dashboard's `bus` row).

Tests: `node --test backend-bus/test/*.test.mjs` (in CI's worker tests).
