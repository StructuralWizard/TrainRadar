// One journey search for rail, the Underground and buses, with walks, on the
// device (docs/uk-multimodal/PLAN.md, M1). It doesn't search timetables
// itself: it puts together what the two searches the app has can answer,
//   - `rail(fromIds, toIds, departS, links)`: the engine's journeys between
//     stations (trains, Underground, DLR, trams; engine.journeysLinksJson),
//     which can take a bus between two stations handed in as a link;
//   - `bridges(fromIds, toIds, departS)`: the pairs of stations the engine
//     thinks a bus between could help with (engine.bridgesJson);
//   - `bus(fromStop, toStop, departS)`: journeys between two bus stops
//     (js/busjourney.js, from the buses Worker's boards and trips);
// with a walk at each end, or a bus to and from the railway where no
// station is within a walk. The two ends are places: {name, lon, lat} and,
// for a station or a stop, `kind` ("station", "stop") and `id`. Where the
// user is, or is going, stays on the device: only stops and stations are
// ever asked about.

const WALK_MPS = 1.2;
/** A walk is this much longer than the straight line. */
const DETOUR = 1.3;
/** A station this near is walked to; further, a bus is looked for. */
export const STATION_WALK_M = 1000;
/** Stations this near can be the railway's end of a bus ride. */
export const HUB_M = 8000;
export const STOP_WALK_M = 500;
/** Ends this near are simply walked. */
export const WALK_ONLY_M = 1500;
/** No bus journey is looked for between ends further apart than this. */
const BUS_ONLY_M = 40_000;
/** Time to get from a street to a platform, or off a bus to one. */
const STATION_S = 120;

const rad = Math.PI / 180;
export function metres(a, b) {
  const x = (b.lon - a.lon) * Math.cos(((a.lat + b.lat) / 2) * rad);
  return Math.hypot(x, b.lat - a.lat) * 111_320;
}
export const walkSecs = (m) => Math.round((m * DETOUR) / WALK_MPS);
const place = (p) => ({ id: p.id ?? null, name: p.name || "", lon: p.lon, lat: p.lat });
const walk = (from, to) => {
  const m = metres(from, to);
  return { walk: true, from: place(from), to: place(to), secs: walkSecs(m), m: Math.round(m * DETOUR) };
};
/** A walk worth showing (the stop or station isn't the place itself). */
const walkIf = (from, to) => (metres(from, to) > 40 ? [walk(from, to)] : []);

/** The engine's journey → legs as the buses' ({mode: "rail", route, number,
 * head, trip, from, to, dep, arr, delay} and walks). */
export function railLegs(j, stationById, links = []) {
  const at = (id, name) => {
    const s = stationById.get(id);
    return { id, name: s?.name || name || "", lon: s?.lon ?? NaN, lat: s?.lat ?? NaN };
  };
  return (j?.steps || []).flatMap((s) =>
    // A bus between two stations: its own legs (walks and rides).
    s.kind === "link"
      ? links[s.index]?.legs || []
      : s.kind === "walk"
      ? { walk: true, from: at(s.from, s.from_name), to: at(s.to, s.to_name), secs: s.secs, m: Math.round(s.secs * WALK_MPS) }
      : { mode: "rail", route: s.route || "", number: s.number || "", head: s.headsign || "", trip: s.trip_id || "", from: at(s.from, s.from_name), to: at(s.to, s.to_name), dep: s.expected_dep, arr: s.expected_arr, delay: s.delay ?? null },
  );
}

/** Legs → a journey: when it leaves (the first ride less the walk to it)
 * and arrives, its changes, its minutes on foot and its modes. */
export function journeyOf(legs, nowS) {
  const rides = legs.filter((l) => !l.walk);
  const walkS = legs.reduce((a, l) => a + (l.walk ? l.secs : 0), 0);
  if (!rides.length) return { dep: nowS, arr: nowS + walkS, changes: 0, walkS, modes: [], legs };
  const before = legs.slice(0, legs.indexOf(rides[0])).reduce((a, l) => a + l.secs, 0);
  const after = legs.slice(legs.lastIndexOf(rides.at(-1)) + 1).reduce((a, l) => a + l.secs, 0);
  return { dep: rides[0].dep - before, arr: rides.at(-1).arr + after, changes: rides.length - 1, walkS, modes: [...new Set(rides.map((r) => r.mode || "bus"))], legs };
}

const keyOf = (j) => j.legs.map((l) => (l.walk ? "w" : `${l.mode || "bus"}:${l.trip || `${l.route}@${l.dep}`}`)).join(">");

/** The best of some journeys: each set of rides once; none that leaves no
 * later, arrives no sooner and has no fewer changes than another. */
export function bestOf(list, limit = 8) {
  const byKey = new Map();
  for (const j of list) {
    const k = keyOf(j);
    const had = byKey.get(k);
    if (!had || j.arr < had.arr) byKey.set(k, j);
  }
  const all = [...byKey.values()].sort((a, b) => a.arr - b.arr || a.changes - b.changes);
  return all.filter((j) => !all.some((o) => o !== j && o.arr <= j.arr && o.dep >= j.dep && o.changes <= j.changes && o.walkS <= j.walkS && (o.arr < j.arr || o.dep > j.dep || o.changes < j.changes || o.walkS < j.walkS))).slice(0, limit);
}

/** The ways of ordering and keeping journeys the sheet offers. */
export const OPTIONS = ["fastest", "fewest", "walkless", "stepfree", "bus", "rail"];

/** Whether a journey is step-free as far as is known: `stepFree(station
 * id)` → 1, 0 or undefined (not known: National Rail's stations). Every
 * station a train is boarded or left at must not be a known 0, and at
 * least one must be a known 1 (else nothing is known of it at all). Buses
 * and walks don't count against it (Britain's buses are low-floor). */
export function isStepFree(j, stepFree) {
  let known = 0;
  for (const l of j.legs) {
    if (l.walk || l.mode !== "rail") continue;
    for (const id of [l.from?.id, l.to?.id]) {
      const v = stepFree(id);
      if (v === 0) return false;
      if (v === 1) known += 1;
    }
  }
  return known > 0 || j.legs.every((l) => l.walk || l.mode !== "rail");
}

export function rankJourneys(list, option = "fastest", { stepFree = () => undefined } = {}) {
  if (option === "stepfree") return list.filter((j) => j.legs.some((l) => !l.walk) && isStepFree(j, stepFree)).sort((a, b) => a.arr - b.arr);
  const only = (mode) => list.filter((j) => j.modes.length && j.modes.every((m) => m === mode));
  if (option === "bus") return only("bus").sort((a, b) => a.arr - b.arr);
  if (option === "rail") return only("rail").sort((a, b) => a.arr - b.arr);
  if (option === "fewest") return [...list].sort((a, b) => a.changes - b.changes || a.arr - b.arr);
  if (option === "walkless") return [...list].sort((a, b) => Math.round(a.walkS / 120) - Math.round(b.walkS / 120) || a.arr - b.arr);
  return [...list].sort((a, b) => a.arr - b.arr || a.changes - b.changes);
}

/** No bus between two trains is looked for on journeys shorter than this. */
const BRIDGE_MIN_M = 5000;
/** Station pairs asked of the bus planner, and buses kept for each. */
const BRIDGES = 3;
const BRIDGE_BUSES = 3;

/**
 * The buses between the pairs of stations the engine proposes, as links
 * for its search: [{ from, to (station ids), dep (leaving the station),
 * arr (on the other's platform), legs }].
 */
export async function bridgeLinks({ io, stationById, fromIds, toIds, depart, onStage = null }) {
  const pairs = ((await Promise.resolve(io.bridges(fromIds, toIds, depart)).catch(() => [])) || []).slice(0, BRIDGES);
  if (!pairs.length) return [];
  onStage?.("railToBus");
  const out = [];
  await Promise.all(
    pairs.map(async (p) => {
      const [x, y] = [stationById.get(p.from), stationById.get(p.to)];
      if (!x || !y) return;
      const [a, b] = await Promise.all([io.stopsNear(x, 300).catch(() => []), io.stopsNear(y, 300).catch(() => [])]);
      if (!a[0] || !b[0] || a[0].id === b[0].id) return;
      const off = p.ready + walkSecs(metres(x, a[0])) + STATION_S;
      const list = ((await Promise.resolve(io.bus(a[0], b[0], off)).catch(() => [])) || []).filter((j) => j.legs.some((l) => !l.walk));
      for (const j of list.sort((m, n) => m.arr - n.arr).slice(0, BRIDGE_BUSES)) {
        const legs = [...walkIf(x, a[0]), ...j.legs.map((l) => (l.walk ? l : { mode: "bus", ...l })), ...walkIf(b[0], y)];
        const whole = journeyOf(legs, p.ready);
        out.push({ from: x.id, to: y.id, dep: whole.dep - STATION_S, arr: whole.arr + STATION_S, legs });
      }
    }),
  );
  return out;
}

/**
 * Journeys from `from` to `to`, leaving from `nowS` (unix seconds).
 * `io`: { stations: [{id, name, lon, lat}], stopsNear(place, m) → Promise of
 * [{id, key, name, lon, lat}] nearest first, rail(fromIds, toIds, departS,
 * links) → the engine's journeys (or a Promise of them), bridges(fromIds,
 * toIds, departS) → the engine's station pairs (optional), bus(fromStop, toStop,
 * departS) → Promise of the bus planner's journeys }. `onStage(text key)`
 * says what is being looked for. → journeys ({dep, arr, changes, walkS,
 * modes, legs}), the soonest arrival first.
 */
export async function planMixed({ from, to, nowS, io, onStage = null }) {
  const found = [];
  const add = (legs) => {
    if (legs.some((l) => !l.walk)) found.push(journeyOf(legs, nowS));
  };
  const straight = metres(from, to);
  if (straight <= WALK_ONLY_M) found.push(journeyOf([walk(from, to)], nowS));

  const stationById = new Map(io.stations.map((s) => [s.id, s]));
  const side = async (end) => {
    const byDistance = io.stations.map((s) => ({ s, m: metres(end, s) })).sort((a, b) => a.m - b.m);
    const near = end.kind === "station" && stationById.has(end.id) ? [stationById.get(end.id)] : byDistance.filter((x) => x.m <= STATION_WALK_M).slice(0, 3).map((x) => x.s);
    const hubs = near.length ? [] : byDistance.filter((x) => x.m <= HUB_M).slice(0, 2).map((x) => x.s);
    const stops = end.kind === "stop" ? [end] : (await io.stopsNear(end, STOP_WALK_M).catch(() => [])).slice(0, 2);
    return { end, near, hubs, stops };
  };
  const [A, B] = await Promise.all([side(from), side(to)]);
  const busJourneys = async (a, b, departS) => (a && b && a.id !== b.id ? (await Promise.resolve(io.bus(a, b, departS)).catch(() => [])) || [] : []);
  // The legs of the soonest bus journey (walks within it kept).
  const soonest = (list) => list.reduce((best, j) => (!best || j.arr < best.arr ? j : best), null);
  const busLegs = (j) => j.legs.map((l) => (l.walk ? l : { mode: "bus", ...l }));

  // By bus all the way.
  const busDirect = (async () => {
    if (!A.stops.length || !B.stops.length || straight > BUS_ONLY_M) return;
    onStage?.("bus");
    const t0 = nowS + walkSecs(metres(from, A.stops[0]));
    for (const j of await busJourneys(A.stops[0], B.stops[0], t0)) {
      if (!j.legs.some((l) => !l.walk)) continue;
      add([...walkIf(from, A.stops[0]), ...busLegs(j), ...walkIf(B.stops[0], to)]);
    }
  })();

  // By rail, with a walk or a bus at each end.
  const byRail = (async () => {
    // How to reach the railway from the origin: on foot, or by bus to a hub.
    const access = new Map(); // station id → { legs, t }
    for (const s of A.near) access.set(s.id, { legs: walkIf(from, s), t: nowS + (metres(from, s) > 40 ? walkSecs(metres(from, s)) + STATION_S : 0) });
    if (!A.near.length && A.stops.length) {
      onStage?.("busToRail");
      await Promise.all(
        A.hubs.map(async (hub) => {
          const stop = (await io.stopsNear(hub, 300).catch(() => []))[0];
          const j = soonest(await busJourneys(A.stops[0], stop, nowS + walkSecs(metres(from, A.stops[0]))));
          if (!j || !j.legs.some((l) => !l.walk)) return;
          access.set(hub.id, { legs: [...walkIf(from, A.stops[0]), ...busLegs(j), ...walkIf(stop, hub)], t: j.arr + walkSecs(metres(stop, hub)) + STATION_S });
        }),
      );
    }
    const ends = B.near.length ? B.near : B.hubs;
    if (!access.size || !ends.length) return;
    onStage?.("rail");
    const depart = Math.min(...[...access.values()].map((a) => a.t));
    const endIds = ends.map((s) => s.id);
    const railJourneys = (await Promise.resolve(io.rail([...access.keys()], endIds, depart)).catch(() => [])) || [];
    // A bus between two trains: the pairs of stations the engine proposes,
    // asked of the bus planner, and the search again with those rides.
    const links = straight > BRIDGE_MIN_M && io.bridges ? await bridgeLinks({ io, stationById, fromIds: [...access.keys()], toIds: endIds, depart, onStage }) : [];
    if (links.length) {
      const text = links.map((l) => [l.from, l.to, l.dep, l.arr].join("\t")).join("\n");
      const more = (await Promise.resolve(io.rail([...access.keys()], endIds, depart, text)).catch(() => [])) || [];
      railJourneys.push(...more.filter((j) => j.steps.some((s) => s.kind === "link")));
    }
    let egressAsked = 0;
    for (const rj of railJourneys) {
      const legs = railLegs(rj, stationById, links);
      const rides = legs.filter((l) => !l.walk);
      if (!rides.length) continue;
      const first = legs[0].from.id;
      const a = access.get(first);
      // The first train must leave after one can be on its platform.
      if (!a || rides[0].dep < a.t) continue;
      const last = legs.at(-1).to;
      if (B.near.some((s) => s.id === last.id)) {
        add([...a.legs, ...legs, ...walkIf(last, to)]);
      } else if (B.stops.length && egressAsked < 3) {
        // The rest by bus from the station (a few answers at most).
        egressAsked += 1;
        onStage?.("railToBus");
        const stop = (await io.stopsNear(last, 300).catch(() => []))[0];
        const off = legs.at(-1).arr + (stop ? walkSecs(metres(last, stop)) : 0) + STATION_S;
        const j = soonest(await busJourneys(stop, B.stops[0], off));
        if (j && j.legs.some((l) => !l.walk)) add([...a.legs, ...legs, ...walkIf(last, stop), ...busLegs(j), ...walkIf(B.stops[0], to)]);
      }
    }
  })();

  await Promise.all([busDirect, byRail]);
  return bestOf(found);
}

/**
 * Where one is in a journey under way (M3, "on the way"), by the clock:
 * { phase, leg, i, at } with phase
 *   "walk": walking to `leg.to`, there at `at`;
 *   "wait": at `leg.from`, the ride leaves at `at`;
 *   "ride": on `leg`, off at `leg.to` at `at`;
 *   "done": arrived.
 * A walk's times come from the rides around it (it ends when the next ride
 * leaves less nothing, or starts when the last one arrived).
 */
export function journeyStep(j, nowS) {
  const legs = j?.legs || [];
  // Each leg's start and end.
  const span = legs.map((l) => (l.walk ? null : [l.dep, l.arr]));
  for (let i = 0; i < legs.length; i++) {
    if (span[i]) continue;
    const prev = span.slice(0, i).reverse().find(Boolean);
    const nextRide = legs.slice(i + 1).find((l) => !l.walk);
    const start = prev ? prev[1] : nextRide ? nextRide.dep - legs.slice(i, legs.indexOf(nextRide)).reduce((a, l) => a + l.secs, 0) : j.dep;
    span[i] = [start, start + legs[i].secs];
  }
  for (let i = 0; i < legs.length; i++) {
    const l = legs[i];
    const [start, end] = span[i];
    if (l.walk) {
      if (nowS < end) return { phase: "walk", leg: l, i, at: end };
    } else {
      if (nowS < start) return { phase: "wait", leg: l, i, at: start };
      if (nowS < end) return { phase: "ride", leg: l, i, at: end };
    }
  }
  return { phase: "done", leg: legs.at(-1) || null, i: legs.length, at: j?.arr ?? nowS };
}

/**
 * Taxis and ride-hailing for a journey's two ends (M7): links that open the
 * operator's app or site, nothing more (no prices, no data from them).
 * Uber's and Gett's documented links carry the two places, which that
 * operator then receives; Bolt and FREENOW publish no such link, so theirs
 * only opens the app or site. Nothing is sent until one is tapped.
 * `app`: inside the Android app (Gett's link is its app's own scheme).
 * → [{ name, href, places: whether the link carries the two places }].
 */
export function taxiLinks(from, to, { app = false } = {}) {
  const f = (v) => Number(v).toFixed(6);
  const ok = [from, to].every((p) => p && Number.isFinite(p.lon) && Number.isFinite(p.lat));
  if (!ok) return [];
  const q = (pairs) => pairs.map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(v)}`).join("&");
  const uber = `https://m.uber.com/ul/?${q([
    ["action", "setPickup"],
    ["pickup[latitude]", f(from.lat)],
    ["pickup[longitude]", f(from.lon)],
    ["pickup[nickname]", (from.name || "").slice(0, 60)],
    ["dropoff[latitude]", f(to.lat)],
    ["dropoff[longitude]", f(to.lon)],
    ["dropoff[nickname]", (to.name || "").slice(0, 60)],
  ])}`;
  const gett = `gett://order?${q([
    ["pickup_latitude", f(from.lat)],
    ["pickup_longitude", f(from.lon)],
    ["dropoff_latitude", f(to.lat)],
    ["dropoff_longitude", f(to.lon)],
  ])}`;
  return [
    { name: "Uber", href: uber, places: true },
    { name: "Bolt", href: "https://bolt.eu/", places: false },
    { name: "FREENOW", href: "https://www.free-now.com/uk/", places: false },
    app ? { name: "Gett", href: gett, places: true } : { name: "Gett", href: "https://www.gett.com/uk/", places: false },
  ];
}

/** A journey as the Android app's get-off service takes it (TripRules.java):
 * a leg per ride, the stop to get off at, when, and how near to say it (a
 * bus stop 350 m before, a station 1.2 km: trains are faster). `text(leg)`
 * → {title, text} in the user's language. */
export function tripForAlerts(j, ongoing, text) {
  const legs = (j?.legs || [])
    .filter((l) => !l.walk && Number.isFinite(l.to?.lat) && Number.isFinite(l.to?.lon) && Number.isFinite(l.arr))
    .map((l) => ({ name: l.to.name || "", lat: l.to.lat, lon: l.to.lon, arr: Math.round(l.arr), near: l.mode === "rail" ? 1200 : 350, ...text(l) }));
  return legs.length ? { ongoing, legs } : null;
}
