// TrainRadar UK ingest Worker (plan 3, phase 3c). Separate from Spain's
// backend/ so a UK problem never touches Renfe's poller or recorder.
//
// One connection to Network Rail's durable TRUST subscription, kept open
// (link.js). A Durable Object alarm, every minute: take what arrived, update
// each train's delay (trust.js), and write to the shared live bucket, served
// from the same live domain as Spain's:
//   uk/rt/trip_updates.pb   GTFS-Realtime TripUpdates (gtfsrt.js)
//   uk/rt/tfl_updates.pb    London Underground, DLR and Trams: TfL's arrivals
//                           matched to the timetable (tfl.js), with UK_TFL_APP_KEY
//   uk/rt/status.json       health: last drain, counts, errors
// A cron (every minute) re-arms the alarm if it ever died. UK_ENABLED is
// the kill switch. The login comes from Worker secrets.

import { connect } from "cloudflare:sockets";
import { HOST, PORT } from "./drain.js";
import { CYCLE_MS, runCycle } from "./cycle.js";
import { Link } from "./link.js";
import { pack, unpack } from "./persist.js";

function workersOpen() {
  const s = connect({ hostname: HOST, port: PORT });
  const writer = s.writable.getWriter();
  const reader = s.readable.getReader();
  return {
    write: (b) => writer.write(b),
    read: () => reader.read(),
    close: () => {
      writer.close().catch(() => {});
      s.close().catch(() => {});
    },
    closed: s.closed.catch(() => {}),
  };
}

export class UkIngest {
  constructor(ctx, env) {
    this.ctx = ctx;
    this.env = env;
    this.link = new Link();
  }

  enabled() {
    return this.env.UK_ENABLED === "true" && !!this.env.NETWORK_RAIL_USERNAME && !!this.env.NETWORK_RAIL_PASSWORD;
  }

  async save(state, before) {
    const { puts, chunks } = pack(state);
    await this.ctx.storage.put(puts);
    for (let i = chunks; i < before; i++) await this.ctx.storage.delete(`trains:${i}`);
  }

  async fetch(request) {
    const path = new URL(request.url).pathname;
    if (path === "/ensure") {
      if (this.enabled() && (await this.ctx.storage.getAlarm()) === null) {
        await this.ctx.storage.setAlarm(Date.now() + 1000);
        return new Response("armed");
      }
      return new Response(this.enabled() ? "running" : "disabled");
    }
    return new Response("not found", { status: 404 });
  }

  async alarm() {
    if (!this.enabled()) return this.link.close();
    const started = Date.now();
    const { state, chunks } = await unpack((k) => this.ctx.storage.get(k));
    await runCycle({ state, env: this.env, open: workersOpen, link: this.link, now: started });
    await this.save(state, chunks);
    await this.ctx.storage.setAlarm(started + CYCLE_MS);
  }
}

export default {
  async fetch() {
    // Data is read from the bucket's live domain, not through this Worker.
    return new Response("TrainRadar UK ingest", { status: 404 });
  },
  async scheduled(event, env, ctx) {
    ctx.waitUntil(env.UK_INGEST.get(env.UK_INGEST.idFromName("main")).fetch("https://uk/ensure"));
  },
};
