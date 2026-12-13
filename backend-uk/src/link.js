// The lasting connection to Network Rail's broker: logged in once, its
// durable subscription open, and kept open between the minutes' cycles, which
// take what arrived meanwhile. Until December 2026 the Worker logged in again
// every minute; the broker refuses an account that connects too often (error
// AMQ339009) for some 20 minutes, and each try during that time starts the 20
// minutes again (README.md, "Refused logins").
//
// It lives in the Durable Object's memory. A redeploy or a move loses it: the
// next cycle logs in again, and the broker has kept the messages meanwhile.

import { HOST, SUBSCRIPTION, TOPIC } from "./drain.js";
import { StompSession } from "./stomp.js";

/** We promise the broker a heart-beat this often (it drops us after about
 * twice that, freeing our client-id), and send one well within it. */
export const PROMISE_MS = 10_000;
export const BEAT_MS = 4_000;
/** The broker's own heart-beats, as often as we ask for them; nothing at all
 * from it for SILENT_MS: the connection is dead, though nobody said so. */
export const ASK_MS = 10_000;
export const SILENT_MS = 90_000;
const LF = new Uint8Array([10]);

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

export class Link {
  constructor() {
    this.reset();
  }

  reset() {
    this.sock = null;
    this.session = null;
    this.beat = null;
    /** When it connected (the cycle's clock, ms); null: not connected. */
    this.since = null;
    /** Why it ended, once it has. */
    this.ended = null;
    this.beats = false;
    this.lastByte = 0;
    this.got = { frames: 0, messages: 0, bytes: 0, list: [] };
  }

  /** Connected, as far as anyone can tell. */
  alive() {
    if (this.since === null || this.ended) return false;
    if (this.beats && Date.now() - this.lastByte > SILENT_MS) this.ended = "the broker went silent";
    return !this.ended;
  }

  /** Was connected, and no longer is. */
  lost() {
    return this.since !== null && !this.alive();
  }

  /**
   * Log in, subscribe, and wait until what the broker had queued is in (no
   * frame for `idleMs`, or none at all for `firstMs`; at most `maxMs`: the
   * rest comes with the next cycle). Throws if the broker refuses or hangs up.
   */
  async connect({ open, login, passcode, now = Date.now(), name = SUBSCRIPTION, topic = TOPIC, idleMs = 2_500, firstMs = 6_000, maxMs = 25_000 }) {
    this.close();
    const sock = await open();
    this.sock = sock;
    this.lastByte = Date.now();
    let lastFrame = 0;
    const session = new StompSession(
      { write: (b) => this.write(sock, b), close: () => sock.close() },
      {
        onMessage: (f) => {
          lastFrame = Date.now();
          this.got.frames += 1;
          this.got.bytes += f.body.length;
          let list;
          try {
            list = JSON.parse(new TextDecoder().decode(f.body));
          } catch {
            return;
          }
          if (!Array.isArray(list)) list = [list];
          this.got.messages += list.length;
          for (const m of list) this.got.list.push(m);
        },
        // An error after the login (the subscription refused, say).
        onError: (e) => this.end(sock, e.message),
      },
    );
    this.session = session;
    this.pump(sock, session);
    try {
      let timer;
      const answer = await Promise.race([
        session.connect({ host: HOST, login, passcode, heartbeat: `${PROMISE_MS},${ASK_MS}`, extra: { "client-id": name } }),
        this.hungUp(sock),
        new Promise((_, no) => (timer = setTimeout(() => no(new Error("STOMP login timed out")), 15_000))),
      ]).finally(() => clearTimeout(timer));
      // "sx,sy": the broker sends heart-beats if its sx isn't 0.
      this.beats = Number(String(answer?.["heart-beat"] || "0").split(",")[0]) > 0;
      this.since = now;
      this.beat = setInterval(() => this.write(sock, LF), BEAT_MS);
      session.subscribe(topic, { "durable-subscription-name": name, "activemq.subscriptionName": name });
      const t0 = Date.now();
      for (;;) {
        await sleep(Math.min(250, idleMs));
        const t = Date.now();
        if (this.ended || t - t0 > maxMs) break;
        if (lastFrame ? t - lastFrame > idleMs : t - t0 > firstMs) break;
      }
      if (this.ended) throw new Error(this.ended);
    } catch (e) {
      const { got } = this;
      this.close();
      this.got = got; // whatever did arrive still counts
      throw e;
    }
  }

  /** Read for as long as it lasts. */
  async pump(sock, session) {
    let why = "the broker closed the connection";
    try {
      for (;;) {
        const { value, done } = await sock.read();
        if (done) break;
        this.lastByte = Date.now();
        session.receive(value instanceof Uint8Array ? value : new Uint8Array(value));
      }
    } catch (e) {
      why = `connection lost: ${String(e?.message || e).slice(0, 120)}`;
    }
    this.end(sock, why);
  }

  write(sock, bytes) {
    try {
      Promise.resolve(sock.write(bytes)).catch((e) => this.end(sock, `connection lost: ${String(e?.message || e).slice(0, 120)}`));
    } catch (e) {
      this.end(sock, `connection lost: ${String(e?.message || e).slice(0, 120)}`);
    }
  }

  /** This socket is over (one we already replaced says nothing). */
  end(sock, why) {
    if (sock !== this.sock || this.ended) return;
    this.ended = why;
    clearInterval(this.beat);
    this.failed?.(new Error(why));
  }

  /** Rejects when the socket ends before the broker has answered. */
  hungUp(sock) {
    return new Promise((_, no) => {
      this.failed = no;
      if (this.ended && sock === this.sock) no(new Error(this.ended));
    });
  }

  /** What arrived since last time: { frames, messages, bytes, list }. */
  take() {
    const { got } = this;
    this.got = { frames: 0, messages: 0, bytes: 0, list: [] };
    return got;
  }

  /** Log out (the subscription stays: the broker keeps queueing). */
  close() {
    const { session } = this;
    clearInterval(this.beat);
    this.failed = null;
    this.reset();
    try {
      session?.disconnect();
    } catch {
      // already gone
    }
  }
}
