//! Live state: realtime records matched to trips, with delays and positions
//! interpolated between (possibly sparse) GPS fixes.

use crate::network::{Match, Network, TripRef};
use crate::schedule::{advance_from_fix, delay_at, next_stop};
use crate::source::{FeedData, RtTripUpdate, RtVehicle};
use std::collections::HashMap;
use trainradar_proto::geo::haversine_m;
use trainradar_proto::{Delay, Gap, Incident, LatLon, PositionSource};

/// A GPS fix this far from the matched trip's line means the match or the
/// fix is wrong; show the raw fix and don't interpolate.
const MAX_OFF_LINE_M: f64 = 1_500.0;
/// A fix younger than this is shown as-is (labelled GPS).
const FRESH_FIX_SECS: i64 = 45;
/// Feed timestamps further than this from "now" are ignored as implausible.
const MAX_CLOCK_SKEW_SECS: i64 = 3 * 3_600;

/// Where a delay figure came from.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum DelaySource {
    /// Renfe's trip update.
    TripUpdate,
    /// Our estimate from the GPS fix versus the timetable.
    Gps,
}

/// One train as the engine sees it after the last feed update.
#[derive(Debug, Clone)]
pub struct LiveTrain {
    pub rt: RtVehicle,
    pub feed: &'static str,
    pub matched: Option<Match>,
    /// Unix seconds of the GPS fix (feed timestamp, or when we first saw it).
    pub fix_time: i64,
    /// Metres along the trip at the fix, if the fix fits the trip's line.
    pub fix_along: Option<f64>,
    pub delay: Option<i32>,
    pub delay_source: Option<DelaySource>,
    pub canceled: bool,
    /// Since when (unix s) the GPS position hasn't changed.
    pub still_since: i64,
    /// Latest fix time at the current position (feed timestamps only).
    pub last_fix: i64,
    /// Speed measured between the last two different fixes, m/s.
    pub measured_speed: Option<f32>,
    /// Direction of travel from the last two different GPS fixes (degrees),
    /// for trains we can't place on a timetabled route.
    pub moved_heading: Option<f32>,
    /// Wheelchair accessible, if Renfe says.
    pub accessible: Option<bool>,
    /// No live data: placed by timetable (operators that publish none).
    pub scheduled: bool,
}

/// Same train listed more than once (the AV/LD/MD feed lists some trains
/// once per timetable variant): same number, within this distance.
const DUPLICATE_RADIUS_M: f64 = 500.0;

/// Keep one entry per physical train: the best-matched one.
fn dedupe(mut trains: Vec<LiveTrain>) -> Vec<LiveTrain> {
    let rank = |t: &LiveTrain| {
        (
            t.matched.is_some_and(|m| m.exact),
            t.matched.is_some(),
            t.delay_source == Some(DelaySource::TripUpdate),
            t.fix_along.is_some(),
        )
    };
    // Best first within each number, so the first kept wins.
    trains.sort_by(|a, b| {
        (a.feed, &a.rt.train_number)
            .cmp(&(b.feed, &b.rt.train_number))
            .then_with(|| rank(b).cmp(&rank(a)))
    });
    let mut kept: Vec<LiveTrain> = Vec::with_capacity(trains.len());
    for t in trains {
        let dup = !t.rt.train_number.is_empty()
            && kept
                .iter()
                .rev()
                .take_while(|k| k.feed == t.feed && k.rt.train_number == t.rt.train_number)
                .any(|k| {
                    haversine_m(
                        LatLon::new(k.rt.lat, k.rt.lon),
                        LatLon::new(t.rt.lat, t.rt.lon),
                    ) <= DUPLICATE_RADIUS_M
                });
        if !dup {
            kept.push(t);
        }
    }
    // Stable order (by train number) so indexes don't jump between updates.
    kept.sort_by(|a, b| {
        a.rt.train_number
            .cmp(&b.rt.train_number)
            .then(a.feed.cmp(b.feed))
    });
    kept
}

/// A train's state at a given instant, ready to draw.
#[derive(Debug, Clone, PartialEq)]
pub struct TrainView {
    pub index: usize,
    pub coord: LatLon,
    pub bearing: Option<f32>,
    pub delay: Option<Delay>,
    /// Metres along the trip now (for spacing), when matched.
    pub along: Option<f64>,
    pub fix_age_secs: i64,
    pub source: PositionSource,
    pub next_stop: Option<usize>,
    /// Expected arrival (unix seconds) at `next_stop`.
    pub next_arrival: Option<i64>,
    pub ahead: Option<Gap>,
    pub behind: Option<Gap>,
    /// Stopped between stations: since when (unix s), and whether that's
    /// confirmed by fresh timestamped fixes (Cercanías) or only likely.
    pub stopped: Option<Stopped>,
    /// Speed in km/h, and whether measured from GPS (else from the timetable).
    pub speed: Option<(f32, bool)>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Stopped {
    pub since: i64,
    pub confirmed: bool,
    /// Index of the last stop passed (the train is between it and the next).
    pub after_stop: usize,
}

/// Stopped this long away from a station counts as "stopped between stations".
pub const STOPPED_CONFIRMED_SECS: i64 = 180;
/// Without timestamps (AV/LD/MD), require longer: the GPS may just be silent.
pub const STOPPED_LIKELY_SECS: i64 = 300;
/// Further than this from any stop counts as "between stations".
pub const AWAY_FROM_STOP_M: f64 = 400.0;
/// An untimestamped fix (AV/LD/MD) that hasn't moved for this long at a
/// station holds the train there: it hasn't left, whatever the timetable
/// and its delay say. (Between stations the wait is STOPPED_LIKELY_SECS:
/// the GPS may only be silent in a tunnel.)
pub const HELD_AT_STATION_SECS: i64 = 90;
/// A fix this near the last one is the same spot (GPS jitter while standing).
pub const STILL_RADIUS_M: f64 = 60.0;

#[derive(Debug, Default)]
pub struct Live {
    vehicles: HashMap<&'static str, Vec<RtVehicle>>,
    updates: HashMap<&'static str, Vec<RtTripUpdate>>,
    pub incidents: Vec<Incident>,
    /// Vehicle key → position history (for fix age, stops and speed).
    seen: HashMap<String, Seen>,
    pub trains: Vec<LiveTrain>,
    /// Time of the last ingest/rebuild (unix seconds).
    pub now: i64,
    /// Since when untimestamped fixes have stayed put, as seen by an observer
    /// that watches the feed all the time (the server's recorder): vehicle key
    /// → (lat, lon in 1e-5 degrees, since). See [`Live::apply_fix_since`].
    known_since: HashMap<String, (i32, i32, i64)>,
}

/// The AV/LD/MD feed keeps listing a train at its last GPS position long
/// after it has gone (seen: trains due at midnight still "on the way" at
/// 03:20). A fix without a timestamp that hasn't moved for this long...
pub const GHOST_FROZEN_SECS: i64 = 3_600;
/// ...when its trip should have ended this long ago is left off the map.
pub const GHOST_AFTER_END_SECS: i64 = 1_800;

/// Trains placed by their timetable that should be running now: those of
/// operators with no live feed (OUIGO), and the UK's, which have a live
/// delay (`updates`, by trip id) but no position. A delay shifts the run;
/// a run cancelled in its trip update is left off the map.
fn scheduled_trains(
    net: &Network,
    now: i64,
    updates: &HashMap<&str, &RtTripUpdate>,
    gps: &std::collections::HashSet<(u16, u32, i64)>,
) -> Vec<LiveTrain> {
    use crate::networkrail::placed_by_timetable;
    use trainradar_proto::time::madrid_day;
    let mut out = Vec::new();
    for (ri, r) in net.regions.iter().enumerate() {
        if !placed_by_timetable(&r.tt.region, r.tt.live) {
            continue;
        }
        // Timetable times are local: an hour behind Madrid in the UK.
        let behind = r.behind_at(now);
        let today = madrid_day(now - behind);
        for (ti, trip) in r.tt.trips.iter().enumerate() {
            let tref = TripRef {
                region: ri as u16,
                trip: ti as u32,
            };
            let st = net.schedule(tref);
            let dur = st.last().map_or(0, |s| i64::from(s.arrival));
            let trip_id = r.tt.trip_id(trip);
            // A feed whose trip ids aren't the timetable's (Denmark's SIRI-ET)
            // keys its updates by train number: "#4402".
            let tu =
                r.tt.live
                    .then(|| {
                        updates.get(trip_id.as_str()).or_else(|| {
                            let n = crate::network::train_number(trip);
                            (!n.is_empty())
                                .then(|| updates.get(format!("#{n}").as_str()))
                                .flatten()
                        })
                    })
                    .flatten();
            if tu.is_some_and(|u| u.canceled) {
                continue;
            }
            for day in [today - 1, today] {
                if !crate::network::runs_on(&r.tt.header, trip, day) {
                    continue;
                }
                // Already on the map from its GPS (Finland, Norway).
                if gps.contains(&(tref.region, tref.trip, day)) {
                    continue;
                }
                let start = r.day_base(day) + i64::from(trip.start);
                // The run's delay: the feed's, else from its times.
                let delay = tu.and_then(|u| {
                    u.delay
                        .or_else(|| delay_from_times(net, tref, start, u, now))
                });
                let late = i64::from(delay.unwrap_or(0).max(0));
                if now < start || now > start + dur + late {
                    continue;
                }
                let first =
                    r.tt.stops[r.tt.patterns[trip.pattern as usize].stops[0] as usize].coord();
                out.push(LiveTrain {
                    rt: RtVehicle {
                        trip_id: trip_id.clone(),
                        train_number: crate::network::train_number(trip),
                        line: r.tt.routes[trip.route as usize].short_name.clone(),
                        platform: None,
                        lat: first.lat,
                        lon: first.lon,
                        bearing: None,
                        speed: None,
                        timestamp: None,
                        stop_id: None,
                        status: None,
                    },
                    feed: "timetable",
                    matched: Some(Match {
                        trip: tref,
                        day,
                        start_utc: start,
                        exact: true,
                    }),
                    fix_time: now,
                    fix_along: Some(0.0),
                    delay,
                    delay_source: delay.map(|_| DelaySource::TripUpdate),
                    canceled: false,
                    still_since: now,
                    last_fix: now,
                    measured_speed: None,
                    moved_heading: None,
                    accessible: None,
                    scheduled: true,
                });
            }
        }
    }
    out
}

/// A time this far from the timetable's is a wrong run or stop, not a delay.
const MAX_DELAY_FROM_TIMES_SECS: i64 = 6 * 3_600;

/// Delay of a trip update that gives times but no delays (Toei, Tokyo): the
/// time it gives at a stop minus the timetable's there, for the run of
/// `trip` that starts at `start_utc`. At the next stop the train reaches
/// (the first time not yet past), else at the last one with a time.
fn delay_from_times(
    net: &Network,
    trip: TripRef,
    start_utc: i64,
    u: &RtTripUpdate,
    now: i64,
) -> Option<i32> {
    let st = net.schedule(trip);
    let timed = || u.stops.iter().filter_map(|s| Some((s, s.2?)));
    let (stop, time) = timed()
        .find(|&(_, t)| t >= now)
        .or_else(|| timed().next_back())?;
    let planned = |i: usize| start_utc + i64::from(st[i].arrival);
    let pos = if stop.0.is_empty() {
        // No stop id (Toei): stop_sequence, which counts from 1 there as in
        // its timetable.
        (stop.3? as usize)
            .checked_sub(1)
            .filter(|&i| i < st.len())?
    } else {
        // A stop the trip calls at twice: the call nearest the time given.
        (0..st.len())
            .filter(|&i| net.stop_id(trip, i) == stop.0)
            .min_by_key(|&i| (time - planned(i)).abs())?
    };
    let delay = time - planned(pos);
    (delay.abs() <= MAX_DELAY_FROM_TIMES_SECS).then_some(delay as i32)
}

/// What we remember about one vehicle's recent positions.
#[derive(Debug, Clone, PartialEq)]
struct Seen {
    lat: i32,
    lon: i32,
    /// First fix time at this position.
    since: i64,
    /// Latest fix time at this position.
    last: i64,
    /// Whether the feed timestamps its fixes (Cercanías) or we only know
    /// when we saw them (AV/LD/MD).
    timed: bool,
    /// Earlier different positions with their last fix time, oldest first
    /// (at most [`SPEED_HISTORY`]).
    hist: Vec<(i32, i32, i64)>,
}

/// Positions kept per vehicle for measuring speed.
const SPEED_HISTORY: usize = 6;
/// Speed is measured over at least this span of fixes: a timestamped fix is
/// accurate to a second or two, but untimestamped AV/LD/MD fixes only to
/// our polling interval (~30 s), so they need a longer baseline.
const MIN_SPAN_TIMED_S: i64 = 45;
const MIN_SPAN_UNTIMED_S: i64 = 120;
/// ...and at most this span, so it's still the current speed.
const MAX_SPAN_S: i64 = 360;
/// Faster than any train in Spain (AVE max 310 km/h, plus GPS error): a
/// measurement above this is wrong and is dropped.
pub const MAX_PLAUSIBLE_MS: f32 = 340.0 / 3.6;

impl Seen {
    /// Heading from the previous different position to this one, when the
    /// train moved far enough for GPS noise not to decide it (≥ 40 m) and
    /// recently (≤ 10 min).
    fn heading(&self) -> Option<f32> {
        let &(plat, plon, pt) = self.hist.last()?;
        if self.since - pt > 600 {
            return None;
        }
        let a = LatLon::new(f64::from(plat) / 1e5, f64::from(plon) / 1e5);
        let b = LatLon::new(f64::from(self.lat) / 1e5, f64::from(self.lon) / 1e5);
        if haversine_m(a, b) < 40.0 {
            return None;
        }
        let (x, y) = ((b.lon - a.lon) * a.lat.to_radians().cos(), b.lat - a.lat);
        Some(x.atan2(y).to_degrees().rem_euclid(360.0) as f32)
    }

    /// Average speed (m/s) from the oldest usable earlier position to this
    /// one: the distance between several fixes over 45 s–6 min, so one
    /// jittery GPS fix or a late poll barely changes the result.
    fn speed(&self) -> Option<f32> {
        let min_span = if self.timed {
            MIN_SPAN_TIMED_S
        } else {
            MIN_SPAN_UNTIMED_S
        };
        let &(_, _, pt) = self.hist.iter().find(|h| self.since - h.2 <= MAX_SPAN_S)?;
        let dt = self.since - pt;
        if dt < min_span {
            return None;
        }
        // Sum the hops so curves count (a chord would read slow).
        let mut pts: Vec<(i32, i32)> = self
            .hist
            .iter()
            .filter(|h| h.2 >= pt)
            .map(|h| (h.0, h.1))
            .collect();
        pts.push((self.lat, self.lon));
        let ll = |p: (i32, i32)| LatLon::new(f64::from(p.0) / 1e5, f64::from(p.1) / 1e5);
        let dist: f64 = pts
            .windows(2)
            .map(|w| haversine_m(ll(w[0]), ll(w[1])))
            .sum();
        let v = (dist / dt as f64) as f32;
        (v <= MAX_PLAUSIBLE_MS).then_some(v)
    }
}

/// An untimestamped fix that has stayed put for [`GHOST_FROZEN_SECS`] while
/// its trip, even moving on from there with the timetable, should have ended
/// [`GHOST_AFTER_END_SECS`] ago: the feed's leftover, not a train.
fn is_ghost(
    net: &Network,
    v: &RtVehicle,
    seen: Option<&Seen>,
    matched: Option<Match>,
    delay: Option<i32>,
    now: i64,
) -> bool {
    let (Some(s), Some(m)) = (seen, matched) else {
        return false;
    };
    if v.timestamp.is_some() || now - s.since < GHOST_FROZEN_SECS {
        return false;
    }
    let st = net.schedule(m.trip);
    let Some(last) = st.last() else {
        return false;
    };
    // Expected end: the timetable's, shifted by the delay at the fix.
    let late = i64::from(delay.unwrap_or(0).max(0));
    let end = m.start_utc + i64::from(last.arrival) + late;
    now - end >= GHOST_AFTER_END_SECS
}

fn key(v: &RtVehicle) -> String {
    format!("{}|{}", v.trip_id, v.train_number)
}

impl Live {
    /// Give every live record the timetable's id for its trip, where the feed
    /// uses another version's (Sydney, [`Network::timetable_id`]), so its
    /// train isn't drawn twice and its delay reaches the boards.
    fn adopt_timetable_ids(&mut self, net: &Network, now: i64) {
        for v in self.vehicles.values_mut().flatten() {
            if let Some(id) = net.timetable_id(&v.trip_id, now) {
                let seen = self.seen.remove(&key(v));
                v.trip_id = id;
                if let Some(s) = seen {
                    self.seen.insert(key(v), s);
                }
            }
        }
        for u in self.updates.values_mut().flatten() {
            if let Some(id) = net.timetable_id(&u.trip_id, now) {
                u.trip_id = id;
            }
        }
    }

    /// Store a decoded feed and rebuild the train list.
    pub fn ingest(&mut self, net: &Network, feed: &'static str, data: FeedData, now: i64) {
        match data {
            FeedData::Vehicles(mut v) => {
                for x in &mut v {
                    if let Some(id) = net.timetable_id(&x.trip_id, now) {
                        x.trip_id = id;
                    }
                }
                for x in &v {
                    let (lat, lon) = ((x.lat * 1e5) as i32, (x.lon * 1e5) as i32);
                    let ft = x
                        .timestamp
                        .filter(|t| (t - now).abs() <= MAX_CLOCK_SKEW_SECS)
                        .unwrap_or(now);
                    // Untimestamped and new to us: the server may know since
                    // when it has been at this spot.
                    let since = match self.known_since.get(&key(x)) {
                        Some(&(klat, klon, ks))
                            if x.timestamp.is_none() && (klat, klon) == (lat, lon) =>
                        {
                            ks.min(ft)
                        }
                        _ => ft,
                    };
                    let fresh = Seen {
                        lat,
                        lon,
                        since,
                        last: ft,
                        timed: x.timestamp.is_some(),
                        hist: Vec::new(),
                    };
                    let e = self.seen.entry(key(x)).or_insert(fresh.clone());
                    // The same spot, give or take the GPS's jitter (measured
                    // from where it stopped, so a creeping train still moves).
                    let at =
                        |la: i32, lo: i32| LatLon::new(f64::from(la) / 1e5, f64::from(lo) / 1e5);
                    if haversine_m(at(e.lat, e.lon), at(lat, lon)) <= STILL_RADIUS_M {
                        e.last = e.last.max(ft);
                    } else {
                        let mut hist = std::mem::take(&mut e.hist);
                        hist.push((e.lat, e.lon, e.last));
                        if hist.len() > SPEED_HISTORY {
                            hist.remove(0);
                        }
                        *e = Seen { hist, ..fresh };
                    }
                }
                self.vehicles.insert(feed, v);
            }
            FeedData::TripUpdates(u) => {
                self.updates.insert(feed, u);
            }
            FeedData::Alerts(a) => self.incidents = a,
        }
        self.rebuild(net, now);
    }

    /// Untimestamped fixes and since when each has stayed at its position,
    /// one per line: `key\tlat_e5\tlon_e5\tsince` (the server publishes this
    /// so that apps opened later know how old a frozen position is).
    pub fn fix_since_text(&self) -> String {
        let mut rows: Vec<String> = self
            .seen
            .iter()
            .filter(|(_, s)| !s.timed)
            .map(|(k, s)| format!("{k}\t{}\t{}\t{}", s.lat, s.lon, s.since))
            .collect();
        rows.sort();
        rows.join("\n")
    }

    /// Take in [`Live::fix_since_text`] from an observer that has watched the
    /// feed longer than us: a vehicle still at the same position has been
    /// there since the earlier time. Returns how many fixes got older.
    pub fn apply_fix_since(&mut self, net: &Network, text: &str, now: i64) -> usize {
        self.known_since = text
            .lines()
            .filter_map(|l| {
                let mut f = l.split('\t');
                let k = f.next()?.to_owned();
                let lat = f.next()?.parse().ok()?;
                let lon = f.next()?.parse().ok()?;
                let since = f.next()?.parse().ok()?;
                Some((k, (lat, lon, since)))
            })
            .collect();
        let mut n = 0;
        for (k, s) in &mut self.seen {
            if let Some(&(lat, lon, since)) = self.known_since.get(k)
                && !s.timed
                && (s.lat, s.lon) == (lat, lon)
                && since < s.since
            {
                s.since = since;
                n += 1;
            }
        }
        if n > 0 {
            self.rebuild(net, now);
        }
        n
    }

    /// Renfe's latest trip update for a GTFS trip id, if any.
    pub fn trip_update(&self, trip_id: &str) -> Option<&RtTripUpdate> {
        self.updates
            .values()
            .flatten()
            .find(|u| u.trip_id == trip_id)
    }

    /// Trips Renfe lists as cancelled, matched to the timetable.
    pub fn canceled_trips(&self, net: &Network, now: i64) -> Vec<Match> {
        self.updates
            .values()
            .flatten()
            .filter(|u| u.canceled)
            .filter_map(|u| net.match_trip(&u.trip_id, "", now))
            .collect()
    }

    /// Re-match every vehicle (also call after loading a timetable).
    pub fn rebuild(&mut self, net: &Network, now: i64) {
        self.now = now;
        self.adopt_timetable_ids(net, now);
        let updates: HashMap<&str, &RtTripUpdate> = self
            .updates
            .values()
            .flatten()
            .map(|u| (u.trip_id.as_str(), u))
            .collect();
        let live_keys: std::collections::HashSet<String> =
            self.vehicles.values().flatten().map(key).collect();
        self.seen.retain(|k, _| live_keys.contains(k));

        let mut trains = Vec::new();
        for (&feed, list) in &self.vehicles {
            for v in list {
                let seen = self.seen.get(&key(v));
                let fix_time = v
                    .timestamp
                    .filter(|t| (t - now).abs() <= MAX_CLOCK_SKEW_SECS)
                    .unwrap_or_else(|| seen.map_or(now, |s| s.since));
                let matched = net.match_trip(&v.trip_id, &v.train_number, now);
                let gps = LatLon::new(v.lat, v.lon);
                let fix_along = matched.and_then(|m| {
                    let (d, off) = net.project(m.trip, gps)?;
                    (off <= MAX_OFF_LINE_M).then_some(d)
                });
                let tu = updates.get(v.trip_id.as_str()).copied().or_else(|| {
                    let m = matched?;
                    let r = &net.regions[m.trip.region as usize];
                    updates
                        .get(r.tt.trip_id(net.trip(m.trip)).as_str())
                        .copied()
                });
                // The feed's delay, else from the times it gives (not for a
                // cancelled trip: it has none).
                let tu_delay = tu.and_then(|u| {
                    u.delay.or_else(|| {
                        let m = matched.filter(|_| !u.canceled)?;
                        delay_from_times(net, m.trip, m.start_utc, u, now)
                    })
                });
                let (delay, delay_source) = match (tu_delay, matched, fix_along) {
                    (Some(d), _, _) => (Some(d), Some(DelaySource::TripUpdate)),
                    (None, Some(m), Some(d)) => {
                        let t = (fix_time - m.start_utc) as f64;
                        let est = delay_at(net.schedule(m.trip), d, t).round() as i32;
                        (Some(est), Some(DelaySource::Gps))
                    }
                    _ => (None, None),
                };
                if is_ghost(net, v, seen, matched, delay, now) {
                    continue;
                }
                let mut rt = v.clone();
                // Australia's feed has no train numbers: the timetable's.
                if feed == "vp_au"
                    && let Some(m) = matched
                {
                    rt.train_number = crate::network::train_number(net.trip(m.trip));
                }
                trains.push(LiveTrain {
                    rt,
                    feed,
                    matched,
                    fix_time,
                    fix_along,
                    delay,
                    delay_source,
                    canceled: tu.is_some_and(|u| u.canceled),
                    still_since: seen.map_or(fix_time, |s| s.since),
                    last_fix: seen.map_or(fix_time, |s| s.last),
                    measured_speed: seen.and_then(|s| s.speed()),
                    moved_heading: seen.and_then(|s| s.heading()),
                    accessible: tu.and_then(|u| u.accessible),
                    scheduled: false,
                });
            }
        }
        let mut trains = dedupe(trains);
        let gps: std::collections::HashSet<(u16, u32, i64)> = trains
            .iter()
            .filter_map(|t| t.matched)
            .map(|m| (m.trip.region, m.trip.trip, m.day))
            .collect();
        trains.extend(scheduled_trains(net, now, &updates, &gps));
        // Regions hidden in the layers sheet: off the map, the counts and
        // the delays list alike.
        trains.retain(|t| !t.matched.is_some_and(|m| net.region_hidden(m.trip.region)));
        self.trains = trains;
    }

    /// Positions of all trains at `now`. Spacing to neighbours is optional
    /// because the map redraws every frame but only the popup needs it.
    pub fn views(&self, net: &Network, now: i64, with_spacing: bool) -> Vec<TrainView> {
        let mut out: Vec<TrainView> = self
            .trains
            .iter()
            .enumerate()
            .map(|(i, t)| view(net, i, t, now))
            .collect();
        if with_spacing {
            crate::spacing::fill(net, &self.trains, &mut out, now);
        }
        out
    }
}

fn view(net: &Network, index: usize, t: &LiveTrain, now: i64) -> TrainView {
    let gps = LatLon::new(t.rt.lat, t.rt.lon);
    let fix_age = (now - t.fix_time).max(0);
    let raw = TrainView {
        index,
        coord: gps,
        bearing: t.rt.bearing.or(t.moved_heading),
        delay: t.delay.map(Delay),
        along: None,
        fix_age_secs: fix_age,
        source: PositionSource::Gps,
        next_stop: None,
        next_arrival: None,
        ahead: None,
        behind: None,
        stopped: None,
        speed: None,
    };
    let (Some(m), Some(fix_d)) = (t.matched, t.fix_along) else {
        return raw;
    };
    let st = net.schedule(m.trip);
    let delay = f64::from(t.delay.unwrap_or(0));
    let rel = |x: i64| (x - m.start_utc) as f64;
    if t.scheduled {
        // Where the timetable puts it, shifted by its live delay (UK).
        let along = crate::schedule::dist_at(st, rel(now) - delay);
        let Some((coord, bearing)) = net.point_at(m.trip, along) else {
            return raw;
        };
        let next = next_stop(st, along);
        return TrainView {
            coord,
            bearing,
            along: Some(along),
            fix_age_secs: 0,
            source: PositionSource::Scheduled,
            next_stop: next,
            next_arrival: next.map(|i| m.start_utc + i64::from(st[i].arrival) + delay as i64),
            speed: crate::schedule::scheduled_speed(st, rel(now) - delay)
                .map(|ms| (ms as f32 * 3.6, false)),
            ..raw
        };
    }

    // Stopped between stations? Confirmed when fresh timestamped fixes keep
    // reporting the same spot; likely when an untimestamped one hasn't moved.
    let total = st.last().map_or(0.0, |s| f64::from(s.dist_m));
    let between = fix_d > AWAY_FROM_STOP_M
        && fix_d < total - AWAY_FROM_STOP_M
        && st
            .iter()
            .all(|s| (f64::from(s.dist_m) - fix_d).abs() > AWAY_FROM_STOP_M);
    let timestamped = t.rt.timestamp.is_some();
    let confirmed = timestamped
        && now - t.last_fix <= 90
        && t.last_fix - t.still_since >= STOPPED_CONFIRMED_SECS;
    let likely = !timestamped && now - t.still_since >= STOPPED_LIKELY_SECS;
    // Without timestamps a standing train is never "confirmed": hold it
    // anyway once its fix has stayed put, sooner at a station (where it is
    // simply still there) than between two (where the GPS may be silent).
    // Otherwise a train held at a platform past its departure time ran on
    // down the line with the timetable and jumped back at every new fix.
    let at_station = st
        .iter()
        .any(|s| (f64::from(s.dist_m) - fix_d).abs() <= AWAY_FROM_STOP_M);
    let held = confirmed
        || likely
        || (!timestamped && at_station && now - t.still_since >= HELD_AT_STATION_SECS);
    let stopped = (between && (confirmed || likely)).then(|| Stopped {
        since: t.still_since,
        confirmed,
        after_stop: crate::schedule::prev_stop(st, fix_d),
    });

    // A confirmed stop holds the train where it is; otherwise it moves on
    // with the timetable from the last fix.
    let along = if held {
        fix_d
    } else {
        advance_from_fix(st, fix_d, rel(t.fix_time), rel(now), delay)
    };
    let speed = if confirmed {
        Some((0.0, true))
    } else if held {
        Some((0.0, false))
    } else if let Some(ms) = t.measured_speed.filter(|_| now - t.still_since <= 120) {
        Some((ms * 3.6, true))
    } else {
        crate::schedule::scheduled_speed(st, rel(now) - delay).map(|ms| (ms as f32 * 3.6, false))
    };
    let Some((coord, bearing)) = net.point_at(m.trip, along) else {
        return raw;
    };
    let next = next_stop(st, along);
    // Show the GPS fix itself while it's fresh and the train hasn't moved on.
    let fresh = fix_age <= FRESH_FIX_SECS && (along - fix_d).abs() < 50.0;
    TrainView {
        coord: if fresh && haversine_m(gps, coord) < 200.0 {
            gps
        } else {
            coord
        },
        bearing: t.rt.bearing.or(bearing),
        along: Some(along),
        source: if fresh {
            PositionSource::Gps
        } else {
            PositionSource::Interpolated
        },
        next_stop: next,
        next_arrival: next.map(|i| m.start_utc + i64::from(st[i].arrival) + delay as i64),
        stopped,
        speed,
        ..raw
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::network::tests::{local, sample_network};

    fn vehicle(trip: &str, lat: f64, ts: Option<i64>) -> RtVehicle {
        RtVehicle {
            trip_id: trip.into(),
            train_number: trip.chars().filter(char::is_ascii_digit).collect(),
            line: "C3".into(),
            platform: None,
            lat,
            lon: -3.70,
            bearing: None,
            speed: None,
            timestamp: ts,
            stop_id: None,
            status: None,
        }
    }

    #[test]
    fn gps_delay_and_interpolation_between_fixes() {
        let net = sample_network();
        let mut live = Live::default();
        // 08:07: train 100 is only halfway A→B (~5.6 km): scheduled for 08:05,
        // so 2 min late.
        let fix = local(8, 7);
        live.ingest(
            &net,
            "vp_cer",
            FeedData::Vehicles(vec![vehicle("1004D100C3", 40.35, Some(fix))]),
            fix,
        );
        let t = &live.trains[0];
        assert_eq!(t.delay_source, Some(DelaySource::Gps));
        assert!((t.delay.unwrap() - 120).abs() <= 5, "{:?}", t.delay);

        // 08:13 with no new fix: interpolated to B (scheduled 08:10–08:11
        // +2 min = dwelling at B until 08:13).
        let v = &live.views(&net, local(8, 13), false)[0];
        assert_eq!(v.source, PositionSource::Interpolated);
        assert_eq!(v.fix_age_secs, 360);
        assert!((v.coord.lat - 40.30).abs() < 2e-3, "{:?}", v.coord);
        assert_eq!(v.next_stop, Some(2));
        assert_eq!(v.next_arrival, Some(local(8, 21) + 120));
    }

    #[test]
    fn trip_update_delay_wins_and_fix_age_from_first_sight() {
        let net = sample_network();
        let mut live = Live::default();
        let now = local(8, 5);
        live.ingest(
            &net,
            "tu_cer",
            FeedData::TripUpdates(vec![RtTripUpdate {
                updated: None,
                trip_id: "1004D100C3".into(),
                accessible: None,
                delay: Some(300),
                canceled: false,
                stops: vec![],
            }]),
            now,
        );
        // No timestamp in the feed (like AV/LD/MD): age counts from first sight.
        let vp = || FeedData::Vehicles(vec![vehicle("1004D100C3", 40.38, None)]);
        live.ingest(&net, "vp_cer", vp(), now);
        live.ingest(&net, "vp_cer", vp(), now + 60);
        let t = &live.trains[0];
        assert_eq!(t.delay, Some(300));
        assert_eq!(t.delay_source, Some(DelaySource::TripUpdate));
        assert_eq!(t.fix_time, now, "same position: still the old fix");
        assert_eq!(live.views(&net, now + 90, false)[0].fix_age_secs, 90);
    }

    /// A trip update for trip 100 with stop times only, as (stop id,
    /// stop_sequence, arrival time).
    fn times_only(stops: &[(&str, Option<u32>, i64)]) -> FeedData {
        FeedData::TripUpdates(vec![RtTripUpdate {
            updated: None,
            trip_id: "1004D100C3".into(),
            accessible: None,
            delay: None,
            canceled: false,
            stops: stops
                .iter()
                .map(|&(id, seq, t)| (id.to_owned(), None, Some(t), seq))
                .collect(),
        }])
    }

    #[test]
    fn a_trip_update_with_times_only_gives_the_delay() {
        let net = sample_network();
        let now = local(8, 5);
        let vp = || FeedData::Vehicles(vec![vehicle("1004D100C3", 40.38, Some(now))]);
        // Left A on time (past), due at B (08:10) and C (08:21) 3 min late:
        // the delay at the next stop, B.
        let mut live = Live::default();
        live.ingest(
            &net,
            "tu_jp",
            times_only(&[
                ("A", None, local(8, 0)),
                ("B", None, local(8, 13)),
                ("C", None, local(8, 25)),
            ]),
            now,
        );
        live.ingest(&net, "vp_jp", vp(), now);
        assert_eq!(live.trains[0].delay, Some(180));
        assert_eq!(live.trains[0].delay_source, Some(DelaySource::TripUpdate));

        // Toei's: no stop ids, stop_sequence from 1. All its times past:
        // the last one (C, 08:21, a minute early).
        let mut live = Live::default();
        live.ingest(
            &net,
            "tu_jp",
            times_only(&[("", Some(2), local(8, 4)), ("", Some(3), local(8, 20))]),
            local(8, 30),
        );
        live.ingest(&net, "vp_jp", vp(), local(8, 30));
        assert_eq!(live.trains[0].delay, Some(-60));
        assert_eq!(live.trains[0].delay_source, Some(DelaySource::TripUpdate));

        // A delay in the feed wins over its times.
        let mut live = Live::default();
        let FeedData::TripUpdates(mut us) = times_only(&[("B", None, local(8, 13))]) else {
            unreachable!()
        };
        us[0].delay = Some(300);
        live.ingest(&net, "tu_jp", FeedData::TripUpdates(us), now);
        live.ingest(&net, "vp_jp", vp(), now);
        assert_eq!(live.trains[0].delay, Some(300));

        // A stop the trip doesn't call at, a sequence past its end, or a
        // time hours from the timetable's: as before, the GPS estimate.
        for stop in [
            ("Z", None, local(8, 13)),
            ("", Some(4), local(8, 13)),
            ("", None, local(8, 13)),
            ("B", None, local(15, 0)),
        ] {
            let mut live = Live::default();
            live.ingest(&net, "tu_jp", times_only(&[stop]), now);
            live.ingest(&net, "vp_jp", vp(), now);
            assert_eq!(
                live.trains[0].delay_source,
                Some(DelaySource::Gps),
                "{stop:?}"
            );
        }
    }

    #[test]
    fn a_train_placed_by_timetable_takes_its_delay_from_times() {
        use crate::network::tests::sample_timetable;
        let mut tt = sample_timetable();
        tt.region = "nl".into();
        let mut net = crate::network::Network::default();
        net.load_timetable(&trainradar_proto::encode(&tt).unwrap())
            .unwrap();
        // 08:05, due at B (08:10) at 08:14: 4 min late, so still at A.
        let now = local(8, 5);
        let mut live = Live::default();
        live.ingest(&net, "tu_nl", times_only(&[("B", None, local(8, 14))]), now);
        assert_eq!(live.trains.len(), 1);
        assert!(live.trains[0].scheduled);
        assert_eq!(live.trains[0].delay, Some(240));
        assert_eq!(live.trains[0].delay_source, Some(DelaySource::TripUpdate));
        let v = &live.views(&net, now, false)[0];
        assert!((v.coord.lat - 40.39).abs() < 2e-3, "{:?}", v.coord);
    }

    #[test]
    fn sydney_trains_show_once_when_the_feed_is_a_version_ahead() {
        use crate::network::tests::sample_timetable;
        let mut tt = sample_timetable();
        tt.region = "au-nsw".into();
        (tt.trips[0].service, tt.trips[0].id_rest) = (None, "308A.1478.143.2.H.8.93724998".into());
        let mut net = crate::network::Network::default();
        let now = local(8, 5);
        let mut live = Live::default();
        let feeds = |live: &mut Live, net: &Network, at: i64, lat: f64| {
            let id = "308A.1478.144.2.H.8.93724998";
            let u = RtTripUpdate {
                updated: None,
                trip_id: id.into(),
                accessible: None,
                delay: Some(240),
                canceled: false,
                stops: vec![],
            };
            live.ingest(net, "tu_au", FeedData::TripUpdates(vec![u]), at);
            let v = FeedData::Vehicles(vec![vehicle(id, lat, Some(at))]);
            live.ingest(net, "vp_au", v, at);
        };
        // The feeds may arrive before the timetable.
        feeds(&mut live, &net, now, 40.38);
        net.load_timetable(&trainradar_proto::encode(&tt).unwrap())
            .unwrap();
        live.rebuild(&net, now);
        let check = |live: &Live| {
            let own: Vec<_> = live
                .trains
                .iter()
                .filter(|t| t.matched.is_some_and(|m| m.trip.trip == 0))
                .collect();
            assert_eq!(own.len(), 1);
            assert!(!own[0].scheduled && own[0].matched.unwrap().exact);
            assert_eq!(own[0].delay, Some(240));
            assert_eq!(own[0].rt.train_number, "308");
            assert!(live.trains.iter().all(|t| t.matched.is_some()));
            assert!(live.trip_update("308A.1478.143.2.H.8.93724998").is_some());
        };
        check(&live);
        // The next fix keeps what the first one taught us: its speed.
        feeds(&mut live, &net, now + 60, 40.375);
        check(&live);
        assert!(live.trains.iter().any(|t| t.measured_speed.is_some()));
    }

    #[test]
    fn merges_duplicate_listings_of_one_train() {
        let net = sample_network();
        let mut live = Live::default();
        let now = local(8, 5);
        let mut a = vehicle("0019052026-11-01", 40.38, Some(now)); // unknown variant id
        a.train_number = "00190".into();
        let mut b = vehicle("1004D100C3", 40.3801, Some(now)); // exact id, same number
        b.train_number = "00190".into();
        let mut far = vehicle("x", 41.5, Some(now)); // same number, elsewhere
        far.train_number = "00190".into();
        live.ingest(&net, "vp_ld", FeedData::Vehicles(vec![a, b, far]), now);
        assert_eq!(live.trains.len(), 2);
        assert!(live.trains.iter().any(|t| t.rt.trip_id == "1004D100C3"));
        assert!(
            live.trains
                .iter()
                .all(|t| t.rt.trip_id != "0019052026-11-01")
        );
    }

    #[test]
    fn detects_trains_stopped_between_stations() {
        let net = sample_network();
        let t0 = local(8, 5);
        // Cercanías (timestamped): same spot between A and B for 4 minutes.
        let mut live = Live::default();
        for k in 0..=4 {
            let t = t0 + k * 60;
            live.ingest(
                &net,
                "vp_cer",
                FeedData::Vehicles(vec![vehicle("1004D100C3", 40.35, Some(t))]),
                t,
            );
        }
        let v = &live.views(&net, t0 + 240, false)[0];
        let s = v.stopped.expect("stopped");
        assert!(s.confirmed);
        assert_eq!(s.since, t0);
        assert_eq!(s.after_stop, 0, "between A and B");
        assert_eq!(v.speed, Some((0.0, true)));
        assert!(
            (v.coord.lat - 40.35).abs() < 1e-3,
            "held at the fix, not moved on"
        );

        // At a station it's a normal stop, not "between stations".
        let mut live = Live::default();
        for k in 0..=4 {
            let t = t0 + k * 60;
            live.ingest(
                &net,
                "vp_cer",
                FeedData::Vehicles(vec![vehicle("1004D100C3", 40.30, Some(t))]),
                t,
            );
        }
        assert!(live.views(&net, t0 + 240, false)[0].stopped.is_none());

        // AV/LD/MD-style (no timestamps): likely after 5 minutes unchanged.
        let mut live = Live::default();
        for k in 0..=6 {
            let t = t0 + k * 60;
            live.ingest(
                &net,
                "vp_ld",
                FeedData::Vehicles(vec![vehicle("1004D100C3", 40.35, None)]),
                t,
            );
        }
        let s = live.views(&net, t0 + 360, false)[0]
            .stopped
            .expect("likely stopped");
        assert!(!s.confirmed);
    }

    #[test]
    fn an_untimestamped_train_standing_at_a_station_stays_there() {
        // AVE 04254 on 3 December 2026: 80 minutes at Ourense's platform,
        // its fix unchanged but for GPS jitter, while the map ran it up to
        // 11 km down the line (the timetable, shifted by its delay, said it
        // had left) and back at each new fix.
        let net = sample_network();
        let mut live = Live::default();
        let t0 = local(8, 10);
        // At B (40.30; timetable 08:10–08:11) for 20 minutes, jittering ~20 m.
        for k in 0..=20 {
            let t = t0 + k * 60;
            let lat = 40.30 + if k % 3 == 0 { 0.0002 } else { 0.0 };
            live.ingest(
                &net,
                "vp_ld",
                FeedData::Vehicles(vec![vehicle("1004D100C3", lat, None)]),
                t,
            );
            if k >= 2 {
                let v = &live.views(&net, t + 30, false)[0];
                assert!(
                    (v.coord.lat - 40.30).abs() < 5e-4,
                    "minute {k}: still at B, not {:?}",
                    v.coord
                );
                assert_eq!(v.speed, Some((0.0, false)), "minute {k}");
                assert!(
                    v.stopped.is_none(),
                    "at a station: not \"between stations\""
                );
            }
        }
        assert_eq!(
            live.trains[0].still_since, t0,
            "jitter doesn't restart the wait"
        );
        // It leaves: the next fix is 1 km on, and the train moves again.
        let t = t0 + 21 * 60;
        live.ingest(
            &net,
            "vp_ld",
            FeedData::Vehicles(vec![vehicle("1004D100C3", 40.29, None)]),
            t,
        );
        let v = &live.views(&net, t + 30, false)[0];
        assert!(v.coord.lat < 40.2905, "{:?}", v.coord);
        assert_ne!(v.speed, Some((0.0, false)));
    }

    #[test]
    fn measures_speed_between_fixes() {
        let net = sample_network();
        let mut live = Live::default();
        let t0 = local(8, 3);
        live.ingest(
            &net,
            "vp_cer",
            FeedData::Vehicles(vec![vehicle("1004D100C3", 40.38, Some(t0))]),
            t0,
        );
        // 0.01° of latitude (~1112 m) in 60 s ≈ 66.7 km/h.
        live.ingest(
            &net,
            "vp_cer",
            FeedData::Vehicles(vec![vehicle("1004D100C3", 40.37, Some(t0 + 60))]),
            t0 + 60,
        );
        let (kmh, measured) = live.views(&net, t0 + 70, false)[0].speed.unwrap();
        assert!(measured);
        assert!((kmh - 66.7).abs() < 1.0, "{kmh}");
    }

    #[test]
    fn unplaced_trains_point_where_their_gps_moved() {
        let net = sample_network();
        let mut live = Live::default();
        let t0 = local(8, 3);
        let feed = |lat| FeedData::Vehicles(vec![vehicle("NOT_IN_TIMETABLE", lat, Some(t0))]);
        live.ingest(&net, "vp_cer", feed(40.500), t0);
        assert_eq!(
            live.views(&net, t0, false)[0].bearing,
            None,
            "one fix: no direction"
        );
        live.ingest(&net, "vp_cer", feed(40.502), t0 + 30); // 220 m north
        let b = live.views(&net, t0 + 31, false)[0]
            .bearing
            .expect("heading from GPS");
        assert!(!(1.0..359.0).contains(&b), "{b}");
    }

    #[test]
    fn untimestamped_speed_needs_a_long_baseline_and_drops_the_implausible() {
        let net = sample_network();
        let mut live = Live::default();
        let t0 = local(8, 3);
        let feed = |lat| FeedData::Vehicles(vec![vehicle("1004D100C3", lat, None)]);
        // AV/LD-style fixes (no timestamps), seen at each 30 s poll.
        live.ingest(&net, "vp_ld", feed(40.380), t0);
        live.ingest(&net, "vp_ld", feed(40.375), t0 + 30);
        assert!(
            !live.views(&net, t0 + 31, false)[0].speed.unwrap().1,
            "30 s isn't enough: timetabled speed instead"
        );
        // A jump of 0.03° (3.3 km) in 30 s would read 400 km/h; over the
        // whole 2 min baseline it's (0.005+0.03+0.005+0.005)° ≈ 5 km / 120 s.
        live.ingest(&net, "vp_ld", feed(40.345), t0 + 60);
        live.ingest(&net, "vp_ld", feed(40.340), t0 + 90);
        live.ingest(&net, "vp_ld", feed(40.335), t0 + 120);
        let (kmh, measured) = live.views(&net, t0 + 121, false)[0].speed.unwrap();
        assert!(measured);
        assert!((kmh - 150.1).abs() < 2.0, "{kmh}");
        // A 20 km jump in the next poll is impossible: not measured.
        live.ingest(&net, "vp_ld", feed(40.155), t0 + 150);
        let v = &live.views(&net, t0 + 151, false)[0];
        assert!(v.speed.is_none_or(|s| !s.1), "{:?}", v.speed);
    }

    #[test]
    fn frozen_untimestamped_fix_uses_the_servers_since_and_ghosts_go() {
        let net = sample_network();
        let feed = || FeedData::Vehicles(vec![vehicle("1004D100C3", 40.35, None)]);
        // The server has watched this AV/LD-style fix (no timestamp) since
        // 08:07, halfway A→B (scheduled 08:05): 2 min late.
        let mut server = Live::default();
        server.ingest(&net, "vp_ld", feed(), local(8, 7));
        server.ingest(&net, "vp_ld", feed(), local(8, 30));
        let text = server.fix_since_text();
        assert!(
            text.starts_with("1004D100C3|") && text.contains("\t4035000\t"),
            "{text}"
        );
        assert_eq!(
            server.trains[0].delay,
            Some(120),
            "the server knows the fix's age"
        );

        // An app opened at 08:40 sees the same frozen fix: on its own it
        // would take it as fresh (35 min late)...
        let at = local(8, 40);
        let mut app = Live::default();
        app.ingest(&net, "vp_ld", feed(), at);
        assert!(app.trains[0].delay.unwrap() > 30 * 60);
        // ...with the server's since it's 2 min late, as it was.
        assert_eq!(app.apply_fix_since(&net, &text, at), 1);
        assert_eq!(app.trains[0].delay, Some(120));
        // Known before the first feed works too.
        let mut early = Live::default();
        early.apply_fix_since(&net, &text, at);
        early.ingest(&net, "vp_ld", feed(), at);
        assert_eq!(early.trains[0].delay, Some(120));

        // Still frozen over an hour later, with its trip due to have ended
        // 30+ min ago: the feed's leftover, off the map.
        let late = local(9, 10);
        app.ingest(&net, "vp_ld", feed(), late);
        assert!(
            app.trains.is_empty(),
            "{:?}",
            app.trains.first().map(|t| t.delay)
        );
        // A fix that moved again is a train.
        app.ingest(
            &net,
            "vp_ld",
            FeedData::Vehicles(vec![vehicle("1004D100C3", 40.34, None)]),
            late + 30,
        );
        assert_eq!(app.trains.len(), 1);
    }

    #[test]
    fn timetable_only_operators_are_placed_by_timetable() {
        use crate::network::tests::sample_timetable;
        let mut tt = sample_timetable();
        tt.live = false;
        tt.operator = "OUIGO".into();
        let mut net = crate::network::Network::default();
        net.load_timetable(&trainradar_proto::encode(&tt).unwrap())
            .unwrap();
        let mut live = Live::default();
        let now = local(8, 5); // trip 100 halfway A→B, trip 102 not started
        live.rebuild(&net, now);
        let views = live.views(&net, now, false);
        assert_eq!(views.len(), 1);
        let v = &views[0];
        assert_eq!(v.source, PositionSource::Scheduled);
        assert_eq!(v.delay, None);
        assert!((v.coord.lat - 40.35).abs() < 2e-3, "{:?}", v.coord);
        assert_eq!(live.trains[0].rt.trip_id, "1004D100C3");
    }

    #[test]
    fn norway_draws_gps_trains_once_and_the_rest_by_timetable() {
        use crate::network::tests::sample_timetable;
        let mut tt = sample_timetable();
        tt.region = "no".into();
        tt.operator = "Entur".into();
        let mut net = crate::network::Network::default();
        net.load_timetable(&trainradar_proto::encode(&tt).unwrap())
            .unwrap();
        let now = local(8, 5);
        let mut live = Live::default();
        // No GPS yet: trip 100 by its timetable.
        live.rebuild(&net, now);
        assert_eq!(live.trains.len(), 1);
        assert!(live.trains[0].scheduled);
        // With its GPS: once, from the GPS.
        live.ingest(
            &net,
            "vp_no",
            FeedData::Vehicles(vec![vehicle("1004D100C3", 40.35, Some(now))]),
            now,
        );
        assert_eq!(live.trains.len(), 1, "not drawn twice");
        assert!(!live.trains[0].scheduled);
        assert_eq!(live.trains[0].feed, "vp_no");
    }

    #[test]
    fn uk_trains_run_on_london_time_shifted_by_their_trust_delay() {
        use crate::network::tests::sample_timetable;
        use crate::source::RtTripUpdate;
        let mut tt = sample_timetable();
        tt.region = "uk".into();
        tt.operator = "National Rail".into();
        // Trip ids as refdata-build writes them for Network Rail.
        for (t, id) in tt.trips.iter_mut().zip([
            "C15016:2026-05-17:P",
            "C15017:2026-05-17:P",
            "C15018:2026-05-17:O",
        ]) {
            t.service = None;
            t.id_rest = id.into();
        }
        let mut net = crate::network::Network::default();
        net.load_timetable(&trainradar_proto::encode(&tt).unwrap())
            .unwrap();
        // 08:05 in London is 09:05 in Madrid: C15016 (08:00) is halfway A→B,
        // C15017 (08:10) hasn't started.
        let now = local(9, 5);
        let mut live = Live::default();
        live.rebuild(&net, now);
        let views = live.views(&net, now, false);
        assert_eq!(views.len(), 1, "London time, not Madrid's");
        assert_eq!(live.trains[0].rt.trip_id, "C15016:2026-05-17:P");
        assert!(
            (views[0].coord.lat - 40.35).abs() < 2e-3,
            "{:?}",
            views[0].coord
        );
        assert_eq!(views[0].delay, None);

        // TRUST says 5 minutes late: it's still at A; the next train is
        // cancelled; a delay for a trip we don't have is ignored.
        let tu = |id: &str, delay: Option<i32>, canceled: bool| RtTripUpdate {
            updated: None,
            trip_id: id.into(),
            delay,
            canceled,
            accessible: None,
            stops: vec![],
        };
        live.ingest(
            &net,
            "tu_uk",
            FeedData::TripUpdates(vec![
                tu("C15016:2026-05-17:P", Some(300), false),
                tu("C15017:2026-05-17:P", None, true),
                tu("X99999:2026-05-17:O", Some(60), false),
            ]),
            now,
        );
        let views = live.views(&net, now, false);
        assert_eq!(views.len(), 1);
        assert_eq!(views[0].delay, Some(Delay(300)));
        assert!(
            (views[0].coord.lat - 40.40).abs() < 2e-3,
            "at A: {:?}",
            views[0].coord
        );
        assert_eq!(views[0].source, PositionSource::Scheduled);
        assert_eq!(live.trains[0].delay_source, Some(DelaySource::TripUpdate));
        // At 08:15 London C15017 would be running, but it's cancelled; and
        // C15016, due at C at 08:21, is kept 5 minutes longer than planned.
        let later = local(9, 25);
        live.rebuild(&net, later);
        let ids: Vec<_> = live.trains.iter().map(|t| t.rt.trip_id.as_str()).collect();
        assert_eq!(ids, ["C15016:2026-05-17:P"], "{ids:?}");
    }

    #[test]
    fn unmatched_trains_stay_at_raw_gps() {
        let net = sample_network();
        let mut live = Live::default();
        let now = local(8, 5);
        live.ingest(
            &net,
            "vp_ld",
            FeedData::Vehicles(vec![vehicle("unknown", 41.0, Some(now - 30))]),
            now,
        );
        let v = &live.views(&net, now, false)[0];
        assert!(live.trains[0].matched.is_none());
        assert_eq!(v.coord, LatLon::new(41.0, -3.70));
        assert_eq!(v.delay, None);
        assert_eq!(v.fix_age_secs, 30);
    }
}
