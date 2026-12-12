//! Loaded reference data: stations, region timetables, pattern geometry and
//! the indexes used to match realtime records to scheduled trips.

use std::collections::HashMap;
use trainradar_proto::LatLon;
use trainradar_proto::geo::Polyline;
use trainradar_proto::refdata::{
    FormatError, GeometryFile, NO_LEG, StationsFile, StopTime, TimetableFile, TripRec, decode_file,
};
use trainradar_proto::time::Zone;
use trainradar_proto::time::madrid_day;

/// A trip on a specific service day.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct TripRef {
    pub region: u16,
    pub trip: u32,
}

/// A realtime record matched to a scheduled trip run.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Match {
    pub trip: TripRef,
    /// Service date (days since 1970-01-01).
    pub day: i64,
    /// UTC instant of the trip's first scheduled arrival.
    pub start_utc: i64,
    /// Matched by exact trip id (true) or only by train number (false).
    pub exact: bool,
}

#[derive(Debug)]
pub struct Region {
    pub tt: TimetableFile,
    /// The region's time zone: in Europe a fixed distance from Madrid
    /// (London, Dublin and Lisbon an hour behind, Helsinki or Athens an hour
    /// ahead); elsewhere its own clock rules (Sydney, Auckland, Singapore).
    /// From the manifest's `tz` ([`Network::set_region_zone`]), else by
    /// region code.
    pub zone: Zone,
    /// Decoded stop times per pattern.
    pub sched: Vec<Vec<StopTime>>,
    /// Geometry per pattern: the shape (with an offset) or straight segments.
    pub geom: Vec<PatternGeom>,
    /// Global station id per timetable stop (for cross-region spacing).
    pub stop_gid: Vec<u32>,
    /// Stop id → (pattern, position in pattern) for every call there.
    pub calls: HashMap<String, Vec<(u32, u16)>>,
    /// Trips using each pattern.
    pub pattern_trips: Vec<Vec<u32>>,
}

impl Region {
    /// Seconds the region's clock is behind Madrid's at a UTC instant.
    pub fn behind_at(&self, utc: i64) -> i64 {
        self.zone.behind_madrid(utc)
    }

    /// UTC instant that GTFS time 0 refers to on the region's service day
    /// `day` (local noon minus 12 hours).
    pub fn day_base(&self, day: i64) -> i64 {
        let base = trainradar_proto::time::service_day_base(day);
        base + self.behind_at(base + 12 * 3_600)
    }
}

#[derive(Debug)]
pub enum PatternGeom {
    Shape {
        shape: u32,
        start_m: f64,
    },
    Straight(Polyline),
    /// One section per stop pair: a shared OSM leg or a straight line.
    Legs(Vec<Leg>),
}

#[derive(Debug)]
pub struct Leg {
    /// Metres along the trip where this section starts (its first stop).
    pub start_m: f64,
    /// Section length along the track, from the timetable.
    pub len_m: f64,
    /// Index into the region's OSM legs, if this section has track geometry.
    pub shared: Option<u32>,
    /// Straight line between the two stops: used for straight sections, and
    /// for track sections until the region's geometry file has loaded.
    pub straight: Polyline,
}

#[derive(Debug, Default)]
pub struct Network {
    pub stations: Option<StationsFile>,
    pub regions: Vec<Region>,
    pub shapes: Vec<Vec<Polyline>>,
    pub legs: Vec<Vec<Polyline>>,
    /// Track facts per OSM leg, per region (from the geometry file).
    pub leg_info: Vec<Vec<trainradar_proto::refdata::LegInfo>>,
    /// Track heights per OSM leg, per region: evenly spaced samples from the
    /// leg's start to its end (empty when unknown).
    pub profiles: Vec<Vec<Vec<f32>>>,
    /// The rail network drawn on the map (`rail.<hash>.bin`), by kind of
    /// track; empty until loaded (the map then draws the trains' legs).
    pub sections: Vec<(
        Vec<trainradar_proto::LatLon>,
        trainradar_proto::refdata::SectionInfo,
    )>,
    station_gid: HashMap<String, u32>,
    by_trip_id: HashMap<String, TripRef>,
    by_number: HashMap<String, Vec<TripRef>>,
    /// Sydney's trips by id without its timetable version ([`unversioned`]).
    by_unversioned: HashMap<String, Vec<TripRef>>,
    /// Region code → time zone, from the manifests' `tz`.
    zones: HashMap<String, Zone>,
    /// Regions the user chose not to see on the map (the layers sheet, e.g.
    /// London's Underground, DLR and Trams): their trains and lines are
    /// left out. By code, so it holds before the region loads.
    hidden: std::collections::HashSet<String>,
}

/// New South Wales' region code (tools/au).
const SYDNEY: &str = "au-nsw";

/// Sydney Trains' trip id without its timetable version, the third part:
/// "308A.1478.144.2.H.8.93724998" → "308A.1478.2.H.8.93724998". The live
/// feed moves to a new version before the published timetable does (143 and
/// 144 on 13 Dec 2026), everything else the same. `None` for other ids.
fn unversioned(trip_id: &str) -> Option<String> {
    let p: Vec<&str> = trip_id.split('.').collect();
    let digits = |s: &str| !s.is_empty() && s.bytes().all(|b| b.is_ascii_digit());
    (p.len() == 7 && digits(p[1]) && digits(p[2]) && digits(p[3]) && digits(p[6]))
        .then(|| [p[0], p[1], p[3], p[4], p[5], p[6]].join("."))
}

/// Seconds a time zone's clock is behind Madrid's, for the zones that keep
/// the EU's summer-time dates (every country in scope, docs/plan-europe.md
/// A2), so the difference holds all year; `None` for any other zone.
pub fn zone_behind_madrid(tz: &str) -> Option<i64> {
    const WEST: &[&str] = &[
        "Europe/London",
        "Europe/Dublin",
        "Europe/Lisbon",
        "Europe/Belfast",
        "Europe/Guernsey",
        "Europe/Isle_of_Man",
        "Europe/Jersey",
        "Atlantic/Canary",
        "Atlantic/Madeira",
        "Atlantic/Faroe",
    ];
    const CENTRAL: &[&str] = &[
        "Europe/Madrid",
        "Europe/Paris",
        "Europe/Brussels",
        "Europe/Amsterdam",
        "Europe/Luxembourg",
        "Europe/Monaco",
        "Europe/Andorra",
        "Europe/Berlin",
        "Europe/Busingen",
        "Europe/Zurich",
        "Europe/Vaduz",
        "Europe/Vienna",
        "Europe/Rome",
        "Europe/San_Marino",
        "Europe/Vatican",
        "Europe/Malta",
        "Europe/Gibraltar",
        "Europe/Copenhagen",
        "Europe/Oslo",
        "Europe/Stockholm",
        "Europe/Warsaw",
        "Europe/Prague",
        "Europe/Bratislava",
        "Europe/Budapest",
        "Europe/Ljubljana",
        "Europe/Zagreb",
        "Europe/Belgrade",
        "Europe/Sarajevo",
        "Europe/Podgorica",
        "Europe/Skopje",
        "Europe/Tirane",
        "Africa/Ceuta",
    ];
    const EAST: &[&str] = &[
        "Europe/Helsinki",
        "Europe/Mariehamn",
        "Europe/Tallinn",
        "Europe/Riga",
        "Europe/Vilnius",
        "Europe/Bucharest",
        "Europe/Sofia",
        "Europe/Athens",
        "Europe/Kyiv",
        "Europe/Kiev",
    ];
    if WEST.contains(&tz) {
        Some(3_600)
    } else if CENTRAL.contains(&tz) {
        Some(0)
    } else if EAST.contains(&tz) {
        Some(-3_600)
    } else {
        None
    }
}

/// Whether a trip runs on Madrid service day `day`, by its timetable
/// file's window (up to 64 days).
pub fn runs_on(
    header: &trainradar_proto::refdata::Header,
    trip: &trainradar_proto::refdata::TripRec,
    day: i64,
) -> bool {
    let bit = day - i64::from(header.window_start_day);
    (0..i64::from(header.window_days).min(64)).contains(&bit) && trip.days & (1u64 << bit) != 0
}

/// Commercial train number of a trip: `short_name`, or the leading digits of
/// the id after its service prefix (Cercanías `1004D` + `19799` + `C1`).
/// Distance over which gradients are measured: long enough to average out
/// DEM noise, short enough to show a ramp.
pub const GRADE_WINDOW_M: f64 = 800.0;

/// Height at fraction `f` (0..=1) of evenly spaced samples `h` (≥ 2).
fn height_in(h: &[f32], f: f64) -> f32 {
    let x = f.clamp(0.0, 1.0) * (h.len() - 1) as f64;
    let i = (x.floor() as usize).min(h.len() - 2);
    let w = (x - i as f64) as f32;
    h[i] + (h[i + 1] - h[i]) * w
}

/// The longest run of digits at a trip id's start that is a train's number;
/// longer ones are the data's own keys (Sweden's "400000000000015036").
const NUMBER_MAX: usize = 8;

/// A trip's train number: its short name, else the number its id starts
/// with; empty when it has none.
pub fn train_number(t: &TripRec) -> String {
    if !t.short_name.is_empty() {
        return t.short_name.trim_start_matches('0').to_owned();
    }
    let digits: String = t.id_rest.chars().take_while(char::is_ascii_digit).collect();
    if digits.len() > NUMBER_MAX {
        return String::new();
    }
    digits.trim_start_matches('0').to_owned()
}

impl Network {
    /// Hide (or show again) region `code`'s trains and lines. Returns whether
    /// that changed anything.
    pub fn set_region_hidden(&mut self, code: &str, hidden: bool) -> bool {
        if hidden {
            self.hidden.insert(code.to_owned())
        } else {
            self.hidden.remove(code)
        }
    }

    /// Is region number `region` (a [`TripRef::region`]) hidden?
    pub fn region_hidden(&self, region: u16) -> bool {
        !self.hidden.is_empty()
            && self
                .regions
                .get(region as usize)
                .is_some_and(|r| self.hidden.contains(&r.tt.region))
    }

    /// Region `code`'s timetable is in time zone `tz` (IANA, from the
    /// manifest). Applies to it now if it's loaded, and whenever it loads.
    pub fn set_region_zone(&mut self, code: &str, tz: &str) -> Result<(), String> {
        let zone = zone_behind_madrid(tz)
            .map(Zone::Eu)
            .or_else(|| Zone::from_iana(tz))
            .ok_or_else(|| format!("time zone {tz} isn't supported"))?;
        self.zones.insert(code.to_owned(), zone);
        for r in self.regions.iter_mut().filter(|r| r.tt.region == code) {
            r.zone = zone;
        }
        Ok(())
    }

    pub fn load_stations(&mut self, bytes: &[u8]) -> Result<usize, FormatError> {
        let st: StationsFile = decode_file(bytes)?;
        let n = st.stations.len();
        for s in &st.stations {
            self.gid(&s.id);
        }
        self.stations = Some(st);
        Ok(n)
    }

    fn gid(&mut self, id: &str) -> u32 {
        let next = self.station_gid.len() as u32;
        *self.station_gid.entry(id.to_owned()).or_insert(next)
    }

    /// Load a region timetable; returns its region code. Reloading a region
    /// (e.g. after a daily rebuild) replaces the old one.
    pub fn load_timetable(&mut self, bytes: &[u8]) -> Result<String, FormatError> {
        let tt: TimetableFile = decode_file(bytes)?;
        let code = tt.region.clone();
        if let Some(i) = self.regions.iter().position(|r| r.tt.region == code) {
            self.regions.remove(i);
            self.shapes.remove(i);
            self.legs.remove(i);
            self.leg_info.remove(i);
            self.profiles.remove(i);
            self.rebuild_indexes();
        }
        let shapes: Vec<Polyline> = tt.shapes.iter().map(|s| s.polyline()).collect();
        let sched: Vec<Vec<StopTime>> = tt.patterns.iter().map(|p| p.stop_times()).collect();
        let geom = tt
            .patterns
            .iter()
            .zip(&sched)
            .map(|(p, st)| {
                let coord = |i: usize| tt.stops[p.stops[i] as usize].coord();
                match p.shape {
                    Some(s) => PatternGeom::Shape {
                        shape: s,
                        start_m: f64::from(p.shape_start_m),
                    },
                    None if !p.legs.is_empty() => PatternGeom::Legs(
                        p.legs
                            .iter()
                            .enumerate()
                            .map(|(i, &l)| Leg {
                                start_m: f64::from(st[i].dist_m),
                                len_m: f64::from(st[i + 1].dist_m - st[i].dist_m),
                                shared: (l != NO_LEG).then_some(l),
                                straight: Polyline::new(vec![coord(i), coord(i + 1)]),
                            })
                            .collect(),
                    ),
                    None => PatternGeom::Straight(Polyline::new(
                        (0..p.stops.len()).map(coord).collect(),
                    )),
                }
            })
            .collect();
        let stop_gid = tt.stops.iter().map(|s| s.id.clone()).collect::<Vec<_>>();
        let stop_gid = stop_gid.iter().map(|id| self.gid(id)).collect();
        let mut calls: HashMap<String, Vec<(u32, u16)>> = HashMap::new();
        for (pi, p) in tt.patterns.iter().enumerate() {
            for (pos, &s) in p.stops.iter().enumerate() {
                calls
                    .entry(tt.stops[s as usize].id.clone())
                    .or_default()
                    .push((pi as u32, pos as u16));
            }
        }
        let mut pattern_trips = vec![Vec::new(); tt.patterns.len()];
        for (ti, t) in tt.trips.iter().enumerate() {
            pattern_trips[t.pattern as usize].push(ti as u32);
        }
        let zone = self
            .zones
            .get(&code)
            .copied()
            .unwrap_or_else(|| Zone::Eu(crate::networkrail::behind_madrid_secs(&code)));
        self.regions.push(Region {
            tt,
            zone,
            sched,
            geom,
            stop_gid,
            calls,
            pattern_trips,
        });
        self.shapes.push(shapes);
        self.legs.push(Vec::new()); // until load_geometry
        self.leg_info.push(Vec::new());
        self.profiles.push(Vec::new());
        self.index_region(self.regions.len() - 1);
        Ok(code)
    }

    fn rebuild_indexes(&mut self) {
        self.by_trip_id.clear();
        self.by_number.clear();
        self.by_unversioned.clear();
        for i in 0..self.regions.len() {
            self.index_region(i);
        }
    }

    fn index_region(&mut self, ri: usize) {
        let r = &self.regions[ri];
        for (ti, t) in r.tt.trips.iter().enumerate() {
            let tref = TripRef {
                region: ri as u16,
                trip: ti as u32,
            };
            let id = r.tt.trip_id(t);
            if r.tt.region == SYDNEY
                && let Some(k) = unversioned(&id)
            {
                self.by_unversioned.entry(k).or_default().push(tref);
            }
            self.by_trip_id.insert(id, tref);
            let n = train_number(t);
            if !n.is_empty() {
                self.by_number.entry(n).or_default().push(tref);
            }
        }
    }

    /// Runs of train `number` (leading zeros ignored) starting on Madrid
    /// service day `day` or the day before (night trains still running), as
    /// (trip, unix start): the timetable's, no live data (plan future).
    pub fn runs_of_number(&self, number: &str, day: i64) -> Vec<(TripRef, i64)> {
        let n = number.trim_start_matches('0');
        let mut out = Vec::new();
        for &t in self.by_number.get(n).map_or(&[][..], Vec::as_slice) {
            let r = &self.regions[t.region as usize];
            let trip = &r.tt.trips[t.trip as usize];
            for d in [day - 1, day] {
                if runs_on(&r.tt.header, trip, d) {
                    out.push((t, r.day_base(d) + i64::from(trip.start)));
                }
            }
        }
        out.sort_by_key(|&(_, s)| s);
        out
    }

    pub fn trip(&self, t: TripRef) -> &TripRec {
        &self.regions[t.region as usize].tt.trips[t.trip as usize]
    }

    pub fn schedule(&self, t: TripRef) -> &[StopTime] {
        let r = &self.regions[t.region as usize];
        &r.sched[r.tt.trips[t.trip as usize].pattern as usize]
    }

    /// Point at `d` metres along the trip, and the bearing there.
    pub fn point_at(&self, t: TripRef, d: f64) -> Option<(LatLon, Option<f32>)> {
        let r = &self.regions[t.region as usize];
        match &r.geom[r.tt.trips[t.trip as usize].pattern as usize] {
            PatternGeom::Shape { shape, start_m } => {
                let line = &self.shapes[t.region as usize][*shape as usize];
                Some((line.point_at(start_m + d)?, line.bearing_at(start_m + d)))
            }
            PatternGeom::Straight(line) => Some((line.point_at(d)?, line.bearing_at(d))),
            PatternGeom::Legs(legs) => {
                let i = legs.partition_point(|l| l.start_m <= d).saturating_sub(1);
                let leg = legs.get(i)?;
                let (line, scale) = self.leg_line(t.region, leg);
                let local = (d - leg.start_m) * scale;
                Some((line.point_at(local)?, line.bearing_at(local)))
            }
        }
    }

    /// The line to draw a section on, and the factor from trip metres to
    /// metres along that line (the straight stand-in is shorter than track).
    fn leg_line<'a>(&'a self, region: u16, leg: &'a Leg) -> (&'a Polyline, f64) {
        if let Some(line) = leg
            .shared
            .and_then(|l| self.legs[region as usize].get(l as usize))
        {
            return (line, 1.0);
        }
        let straight = leg.straight.length_m();
        let scale = if leg.len_m > 0.0 {
            straight / leg.len_m
        } else {
            1.0
        };
        (&leg.straight, scale)
    }

    /// Load a region's `geo-<region>.<hash>.bin` (OpenStreetMap track).
    /// Returns the region code. Trains already on the map switch from
    /// straight lines to track on the next frame.
    pub fn load_geometry(&mut self, bytes: &[u8]) -> Result<String, FormatError> {
        let g: GeometryFile = decode_file(bytes)?;
        let ri = self
            .regions
            .iter()
            .position(|r| r.tt.region == g.region)
            .ok_or_else(|| FormatError::Decode(format!("load timetable {} first", g.region)))?;
        self.legs[ri] = g.legs.iter().map(|s| s.polyline()).collect();
        self.leg_info[ri] = g.info;
        self.profiles[ri] = g.profiles.iter().map(|p| p.heights_m()).collect();
        Ok(g.region)
    }

    /// Load `rail.<hash>.bin`: the whole network by kind of track. Returns
    /// the number of sections.
    pub fn load_network(&mut self, bytes: &[u8]) -> Result<usize, FormatError> {
        let n: trainradar_proto::refdata::NetworkFile = decode_file(bytes)?;
        if n.sections.len() != n.info.len() {
            return Err(FormatError::Decode(
                "network: sections and info differ".into(),
            ));
        }
        self.sections = n
            .sections
            .iter()
            .map(|s| s.points())
            .zip(n.info)
            .filter(|(p, _)| p.len() >= 2)
            .collect();
        Ok(self.sections.len())
    }

    /// Gauge and line speed of the track at `d` metres along the trip, when
    /// it runs on OpenStreetMap legs and their facts are known.
    pub fn track_info(&self, t: TripRef, d: f64) -> Option<trainradar_proto::refdata::LegInfo> {
        let r = &self.regions[t.region as usize];
        let PatternGeom::Legs(legs) = &r.geom[r.tt.trips[t.trip as usize].pattern as usize] else {
            return None;
        };
        let i = legs.partition_point(|l| l.start_m <= d).saturating_sub(1);
        let shared = legs.get(i)?.shared?;
        self.leg_info[t.region as usize]
            .get(shared as usize)
            .copied()
    }

    /// The OSM leg under `d` metres along the trip: (its heights, metres
    /// into the leg, leg length), when the leg has a height profile.
    fn leg_profile_at(&self, t: TripRef, d: f64) -> Option<(&[f32], f64, f64)> {
        let r = &self.regions[t.region as usize];
        let PatternGeom::Legs(legs) = &r.geom[r.tt.trips[t.trip as usize].pattern as usize] else {
            return None;
        };
        let i = legs.partition_point(|l| l.start_m <= d).saturating_sub(1);
        let leg = legs.get(i)?;
        let h = self.profiles[t.region as usize].get(leg.shared? as usize)?;
        (h.len() >= 2 && leg.len_m > 0.0).then(|| (&h[..], d - leg.start_m, leg.len_m))
    }

    /// Track height (m) and gradient (‰, positive uphill in the direction of
    /// travel) at `d` metres along the trip. The gradient is measured over
    /// [`GRADE_WINDOW_M`] centred on the train, within its leg.
    pub fn slope_at(&self, t: TripRef, d: f64) -> Option<(f32, f32)> {
        let (h, x, len) = self.leg_profile_at(t, d)?;
        let x = x.clamp(0.0, len);
        let (a, b) = (
            (x - GRADE_WINDOW_M / 2.0).max(0.0),
            (x + GRADE_WINDOW_M / 2.0).min(len),
        );
        let alt = height_in(h, x / len);
        let grade = if b - a >= GRADE_WINDOW_M / 4.0 {
            (height_in(h, b / len) - height_in(h, a / len)) / (b - a) as f32 * 1000.0
        } else {
            0.0
        };
        Some((alt, grade))
    }

    /// Height profile of a whole trip as (metres along trip, height m), with
    /// `None` heights where a section has no profile, at most every `step_m`.
    pub fn trip_profile(&self, t: TripRef, step_m: f64) -> Vec<(f64, Option<f32>)> {
        let r = &self.regions[t.region as usize];
        let PatternGeom::Legs(legs) = &r.geom[r.tt.trips[t.trip as usize].pattern as usize] else {
            return Vec::new();
        };
        let mut out = Vec::new();
        for leg in legs {
            let h = leg
                .shared
                .and_then(|l| self.profiles[t.region as usize].get(l as usize))
                .filter(|h| h.len() >= 2);
            let n = ((leg.len_m / step_m).ceil() as usize).max(1);
            for i in 0..=n {
                let f = i as f64 / n as f64;
                out.push((leg.start_m + f * leg.len_m, h.map(|h| height_in(h, f))));
            }
        }
        if out.iter().all(|p| p.1.is_none()) {
            out.clear();
        }
        out
    }

    /// The track of a whole trip, first stop to last.
    pub fn trip_line(&self, t: TripRef) -> Vec<LatLon> {
        let r = &self.regions[t.region as usize];
        let total = self.schedule(t).last().map_or(0.0, |s| f64::from(s.dist_m));
        match &r.geom[r.tt.trips[t.trip as usize].pattern as usize] {
            PatternGeom::Shape { shape, start_m } => {
                self.shapes[t.region as usize][*shape as usize].slice(*start_m, start_m + total)
            }
            PatternGeom::Straight(line) => line.points().to_vec(),
            PatternGeom::Legs(legs) => {
                let mut out: Vec<LatLon> = Vec::new();
                for leg in legs {
                    let (line, _) = self.leg_line(t.region, leg);
                    for &p in line.points() {
                        if out.last() != Some(&p) {
                            out.push(p);
                        }
                    }
                }
                out
            }
        }
    }

    /// Stops of a trip: (name, coordinate, scheduled arrival offset s).
    pub fn trip_stops(&self, t: TripRef) -> Vec<(String, LatLon, u32)> {
        let r = &self.regions[t.region as usize];
        let p = &r.tt.patterns[r.tt.trips[t.trip as usize].pattern as usize];
        p.stops
            .iter()
            .zip(self.schedule(t))
            .map(|(&s, st)| {
                let s = &r.tt.stops[s as usize];
                (s.name.clone(), s.coord(), st.arrival)
            })
            .collect()
    }

    /// Key grouping trips of the same line: Cercanías by line name within
    /// the núcleo; others by line name and the pair of terminal stations
    /// (either direction).
    pub fn line_key(&self, t: TripRef) -> (u16, String, u32, u32) {
        let r = &self.regions[t.region as usize];
        let trip = &r.tt.trips[t.trip as usize];
        let name = r.tt.routes[trip.route as usize].short_name.clone();
        if r.tt.live && r.tt.region != "ld" {
            return (t.region, name, 0, 0);
        }
        let g: Vec<u32> = self.stop_gids(t).collect();
        let (a, b) = (g[0], g[g.len() - 1]);
        (t.region, name, a.min(b), a.max(b))
    }

    /// Project a GPS point onto the trip: (metres along trip, metres off line).
    pub fn project(&self, t: TripRef, p: LatLon) -> Option<(f64, f64)> {
        let r = &self.regions[t.region as usize];
        let total = self.schedule(t).last().map_or(0.0, |s| f64::from(s.dist_m));
        match &r.geom[r.tt.trips[t.trip as usize].pattern as usize] {
            PatternGeom::Shape { shape, start_m } => {
                let line = &self.shapes[t.region as usize][*shape as usize];
                // Only the section this trip runs on: a shape covers the whole
                // line, and a fix elsewhere on it must not snap to this trip.
                let pr = line.project_range(p, *start_m, start_m + total)?;
                Some(((pr.along_m - start_m).clamp(0.0, total), pr.offset_m))
            }
            PatternGeom::Straight(line) => {
                let pr = line.project(p)?;
                Some((pr.along_m.clamp(0.0, total), pr.offset_m))
            }
            PatternGeom::Legs(legs) => legs
                .iter()
                .filter_map(|leg| {
                    let (line, scale) = self.leg_line(t.region, leg);
                    let pr = line.project(p)?;
                    let along = leg.start_m + pr.along_m / scale;
                    Some((along.clamp(0.0, total), pr.offset_m))
                })
                .min_by(|a, b| a.1.total_cmp(&b.1)),
        }
    }

    /// Global station ids of a trip's stops, in order.
    pub fn stop_gids(&self, t: TripRef) -> impl Iterator<Item = u32> + '_ {
        let r = &self.regions[t.region as usize];
        r.tt.patterns[r.tt.trips[t.trip as usize].pattern as usize]
            .stops
            .iter()
            .map(|&s| r.stop_gid[s as usize])
    }

    pub fn stop_name(&self, t: TripRef, index: usize) -> &str {
        let r = &self.regions[t.region as usize];
        let p = &r.tt.patterns[r.tt.trips[t.trip as usize].pattern as usize];
        p.stops
            .get(index)
            .map_or("", |&s| r.tt.stops[s as usize].name.as_str())
    }

    /// GTFS id of the trip's stop number `index` ("" if out of range).
    pub fn stop_id(&self, t: TripRef, index: usize) -> &str {
        let r = &self.regions[t.region as usize];
        let p = &r.tt.patterns[r.tt.trips[t.trip as usize].pattern as usize];
        p.stops
            .get(index)
            .map_or("", |&s| r.tt.stops[s as usize].id.as_str())
    }

    /// Look up a trip by its GTFS id, ignoring dates.
    pub fn find_trip(&self, trip_id: &str) -> Option<TripRef> {
        self.by_trip_id.get(trip_id).copied()
    }

    /// The timetable's own id for a live trip id it lists under another
    /// timetable version (Sydney's, [`unversioned`]); `None` when the id is
    /// the timetable's already, or isn't in it. Of two versions of one trip,
    /// the one running around `now`, else running today.
    pub fn timetable_id(&self, trip_id: &str, now: i64) -> Option<String> {
        if self.by_unversioned.is_empty() || self.by_trip_id.contains_key(trip_id) {
            return None;
        }
        let same = self.by_unversioned.get(&unversioned(trip_id)?)?;
        let runs_today = |t: &&TripRef| {
            let r = &self.regions[t.region as usize];
            // The day by the region's own clock.
            let today = madrid_day(now - r.behind_at(now));
            runs_on(&r.tt.header, &r.tt.trips[t.trip as usize], today)
        };
        let t = self
            .best_run(same.iter().map(|&t| (t, true)), now)
            .map(|m| m.trip)
            .or_else(|| same.iter().find(runs_today).copied())
            .or_else(|| same.first().copied())?;
        let r = &self.regions[t.region as usize];
        Some(r.tt.trip_id(&r.tt.trips[t.trip as usize]))
    }

    /// Why a record doesn't match (for diagnostics).
    pub fn explain_no_match(&self, trip_id: &str, number: &str) -> &'static str {
        let n = number.trim_start_matches('0');
        match (
            self.by_trip_id.contains_key(trip_id),
            self.by_number.contains_key(n),
        ) {
            (true, _) => "trip id known, but not scheduled around now",
            (false, true) => "number known, but no run around now",
            (false, false) => "trip id and number not in timetable",
        }
    }

    /// Find the scheduled run a realtime record belongs to. Tries the exact
    /// trip id, then the train number. Among service days, picks the run
    /// whose scheduled span (with slack for delays) contains `now`.
    pub fn match_trip(&self, trip_id: &str, number: &str, now: i64) -> Option<Match> {
        let exact = self.by_trip_id.get(trip_id).map(|&t| (t, true));
        let by_number = || {
            let n = number.trim_start_matches('0');
            self.by_number
                .get(n)
                .into_iter()
                .flatten()
                .map(|&t| (t, false))
                .collect::<Vec<_>>()
        };
        let candidates: Vec<(TripRef, bool)> = match exact {
            Some(e) => vec![e],
            None => by_number(),
        };
        self.best_run(candidates, now)
    }

    /// Of these trips' runs, the one whose span contains `now`, its middle
    /// closest to it.
    fn best_run(
        &self,
        candidates: impl IntoIterator<Item = (TripRef, bool)>,
        now: i64,
    ) -> Option<Match> {
        let today = madrid_day(now);
        let mut best: Option<(i64, Match)> = None;
        for (tref, exact) in candidates {
            let r = &self.regions[tref.region as usize];
            let trip = &r.tt.trips[tref.trip as usize];
            let dur = self
                .schedule(tref)
                .last()
                .map_or(0, |s| i64::from(s.arrival));
            for day in [today - 1, today, today + 1] {
                if !runs_on(&r.tt.header, trip, day) {
                    continue;
                }
                // In the region's own time: Tokyo's 08:00 is not Madrid's.
                let start = r.day_base(day) + i64::from(trip.start);
                // Trains report positions up to ~50 min before departure while
                // waiting at the origin; allow 60 min early to 6 h late.
                let (lo, hi) = (start - 3_600, start + dur + 6 * 3_600);
                if !(lo..=hi).contains(&now) {
                    continue;
                }
                // Prefer the run whose middle is closest to now.
                let score = (now - (start + dur / 2)).abs();
                if best.is_none_or(|b| score < b.0) {
                    best = Some((
                        score,
                        Match {
                            trip: tref,
                            day,
                            start_utc: start,
                            exact,
                        },
                    ));
                }
            }
        }
        best.map(|b| b.1)
    }
}

#[cfg(test)]
pub mod tests {
    use super::*;
    use trainradar_proto::encode;
    use trainradar_proto::refdata::{
        Header, PatternRec, RouteRec, ShapeRec, StopRec, TimetableFile, to_e5,
    };
    use trainradar_proto::time::days_from_civil;

    pub fn stop(id: &str, lat: f64, lon: f64) -> StopRec {
        StopRec {
            id: id.into(),
            name: format!("Stop {id}"),
            lat_e5: to_e5(lat),
            lon_e5: to_e5(lon),
        }
    }

    /// Region "10": stops A–B–C on a straight north–south line ~11 km apart,
    /// one pattern A→B→C (10 min, 1 min dwell, 10 min), trips at 08:00 and
    /// 08:10 on 1 Nov 2026, and an id-less AV/LD-style trip with a number.
    pub fn sample_timetable() -> TimetableFile {
        let day = days_from_civil(2026, 11, 1);
        let stops = vec![
            stop("A", 40.40, -3.70),
            stop("B", 40.30, -3.70),
            stop("C", 40.20, -3.70),
        ];
        let pts: Vec<LatLon> = stops.iter().map(StopRec::coord).collect();
        let line = Polyline::new(pts.clone());
        let d1 = line.project(pts[1]).unwrap().along_m.round() as u32;
        let d2 = line.length_m().round() as u32;
        let pattern = PatternRec::from_absolute(
            vec![0, 1, 2],
            &[(0, 0), (600, 660), (1260, 1260)],
            &[0, d1, d2],
            Some(0),
            0,
        );
        let trip = |start: u32, rest: &str, short: &str| TripRec {
            route: 0,
            pattern: 0,
            start,
            days: 0b10, // window starts 31 Oct; bit 1 = 1 Nov
            service: if short.is_empty() { Some(0) } else { None },
            id_rest: rest.into(),
            headsign: String::new(),
            short_name: short.into(),
        };
        TimetableFile {
            header: Header::new((day - 1) as u32, 8, 0),
            region: "10".into(),
            operator: "Renfe".into(),
            live: true,
            stops,
            routes: vec![RouteRec {
                id: "10T0001C3".into(),
                short_name: "C3".into(),
                long_name: String::new(),
                color: None,
                text_color: None,
            }],
            shapes: vec![ShapeRec::encode("10_C3".into(), &pts)],
            patterns: vec![pattern],
            services: vec!["1004D".into()],
            trips: vec![
                trip(8 * 3600, "100C3", ""),
                trip(8 * 3600 + 600, "102C3", ""),
                trip(9 * 3600, "0019012026-10-31", "00190"),
            ],
        }
    }

    pub fn sample_network() -> Network {
        let mut n = Network::default();
        n.load_timetable(&encode(&sample_timetable()).unwrap())
            .unwrap();
        n
    }

    /// UTC for a Madrid local time on 1 Nov 2026 (CET, UTC+1).
    pub fn local(h: i64, m: i64) -> i64 {
        days_from_civil(2026, 11, 1) * 86_400 + (h - 1) * 3_600 + m * 60
    }

    #[test]
    fn runs_of_a_number_on_a_day() {
        let n = sample_network();
        // Train 190 runs on 1 Nov only (bit 1): 09:00 Madrid.
        let day = days_from_civil(2026, 11, 1);
        let runs = n.runs_of_number("00190", day);
        assert_eq!(runs.len(), 1);
        assert_eq!(runs[0].1, local(9, 0));
        assert!(n.runs_of_number("190", day + 2).is_empty());
        assert!(n.runs_of_number("999", day).is_empty());
    }

    #[test]
    fn matches_by_trip_id_and_by_number() {
        let n = sample_network();
        let m = n.match_trip("1004D100C3", "", local(8, 5)).unwrap();
        assert!(m.exact);
        assert_eq!(m.trip.trip, 0);
        assert_eq!(m.start_utc, local(8, 0));

        // Unknown id, but train number 190 (leading zeros ignored).
        let m = n
            .match_trip("0019012026-11-01", "00190", local(9, 10))
            .unwrap();
        assert!(!m.exact);
        assert_eq!(m.trip.trip, 2);

        // Waiting at the origin 45 min before departure still matches.
        assert!(n.match_trip("1004D100C3", "", local(7, 15)).is_some());
        assert!(n.match_trip("1004D100C3", "", local(6, 50)).is_none());

        // Outside the trip's span (8:00 run, at 20:00 even with slack): no match.
        assert!(n.match_trip("1004D100C3", "", local(20, 0)).is_none());
        assert!(n.match_trip("nope", "999", local(8, 5)).is_none());
    }

    #[test]
    fn sydney_ids_match_across_timetable_versions() {
        let mut tt = sample_timetable();
        tt.region = SYDNEY.into();
        let id = |v: &str| format!("308A.1478.{v}.2.H.8.93724998");
        (tt.trips[0].service, tt.trips[0].id_rest) = (None, id("143"));
        let mut n = Network::default();
        n.load_timetable(&encode(&tt).unwrap()).unwrap();
        let now = local(8, 5);
        assert_eq!(n.timetable_id(&id("144"), now), Some(id("143")));
        // Hours before it leaves, too: its delay shows in the planner.
        assert_eq!(n.timetable_id(&id("144"), local(3, 0)), Some(id("143")));
        // Already the timetable's, another run, or another kind of id.
        assert_eq!(n.timetable_id(&id("143"), now), None);
        let other = "308A.1478.144.2.H.8.93724999";
        assert_eq!(n.timetable_id(other, now), None);
        assert_eq!(n.timetable_id("1004D100C3", now), None);
        // Only Sydney's timetable.
        tt.region = "10".into();
        let mut n = Network::default();
        n.load_timetable(&encode(&tt).unwrap()).unwrap();
        assert_eq!(n.timetable_id(&id("144"), now), None);
    }

    #[test]
    fn projects_and_places_along_trip() {
        let n = sample_network();
        let t = TripRef { region: 0, trip: 0 };
        let (d, off) = n.project(t, LatLon::new(40.35, -3.7005)).unwrap();
        assert!((d - 5_560.0).abs() < 20.0, "{d}");
        assert!(off < 50.0);
        let (p, bearing) = n.point_at(t, d).unwrap();
        assert!((p.lat - 40.35).abs() < 1e-3);
        assert!((bearing.unwrap() - 180.0).abs() < 1.0, "heading south");
        assert_eq!(n.stop_name(t, 1), "Stop B");
        assert_eq!(n.stop_gids(t).count(), 3);
    }

    #[test]
    fn follows_shared_legs_and_straight_sections() {
        let mut tt = sample_timetable();
        // Same stops, no GTFS shape: leg A→B bends east via (40.35, -3.65);
        // B→C is straight.
        let bend = vec![
            LatLon::new(40.40, -3.70),
            LatLon::new(40.35, -3.65),
            LatLon::new(40.30, -3.70),
        ];
        let leg = ShapeRec::encode("A>B".into(), &bend);
        let ab = leg.polyline().length_m().round() as u32;
        let bc = Polyline::new(vec![bend[2], LatLon::new(40.20, -3.70)])
            .length_m()
            .round() as u32;
        let mut p = PatternRec::from_absolute(
            vec![0, 1, 2],
            &[(0, 0), (600, 660), (1260, 1260)],
            &[0, ab, ab + bc],
            None,
            0,
        );
        p.legs = vec![0, NO_LEG];
        tt.patterns = vec![p];
        tt.shapes.clear();
        let mut n = Network::default();
        n.load_timetable(&encode(&tt).unwrap()).unwrap();
        let t = TripRef { region: 0, trip: 0 };

        // Before the geometry file: straight stand-in, scaled to track length.
        let (mid, _) = n.point_at(t, f64::from(ab) / 2.0).unwrap();
        assert!(
            (mid.lon + 3.70).abs() < 1e-6 && (mid.lat - 40.35).abs() < 1e-3,
            "{mid:?}"
        );

        let geo = GeometryFile {
            header: tt.header.clone(),
            region: "10".into(),
            legs: vec![leg],
            profiles: vec![trainradar_proto::refdata::Profile::encode(&[
                600.0, 650.0, 700.0,
            ])],
            info: vec![trainradar_proto::refdata::LegInfo {
                gauge_mm: 1435,
                max_kmh: 300,
                tracks: 2,
                electrified: 2,
            }],
        };
        assert_eq!(n.load_geometry(&encode(&geo).unwrap()).unwrap(), "10");
        let (mid, _) = n.point_at(t, f64::from(ab) / 2.0).unwrap();
        assert!((mid.lon + 3.65).abs() < 1e-3, "follows the bend: {mid:?}");
        assert_eq!(n.track_info(t, 100.0).unwrap().max_kmh, 300);
        assert!(
            n.track_info(t, f64::from(ab) + 100.0).is_none(),
            "straight section"
        );
        // Climbing 100 m over the bent leg; nothing known on the straight one.
        let (alt, grade) = n.slope_at(t, f64::from(ab) / 2.0).unwrap();
        assert!((alt - 650.0).abs() < 0.01, "{alt}");
        let expect = 100_000.0 / ab as f32;
        assert!((grade - expect).abs() < 0.01, "{grade} vs {expect}");
        assert!(n.slope_at(t, f64::from(ab) + 100.0).is_none());
        let prof = n.trip_profile(t, 1_000.0);
        assert_eq!(prof.first().unwrap().1, Some(600.0));
        assert_eq!(prof.last().unwrap().1, None);
        let (d, off) = n.project(t, LatLon::new(40.25, -3.70)).unwrap();
        assert!(off < 5.0);
        assert!(
            (d - f64::from(ab) - f64::from(bc) / 2.0).abs() < 20.0,
            "{d}"
        );
    }

    #[test]
    fn train_numbers() {
        let tt = sample_timetable();
        assert_eq!(train_number(&tt.trips[0]), "100");
        assert_eq!(train_number(&tt.trips[2]), "190");
        // The data's own key is not a train's number.
        let mut t = tt.trips[0].clone();
        t.short_name = String::new();
        t.id_rest = "400000000000015036".into();
        assert_eq!(train_number(&t), "");
        t.short_name = "51093".into();
        assert_eq!(train_number(&t), "51093");
    }

    #[test]
    fn zones_are_a_fixed_distance_from_madrid() {
        for tz in ["Europe/London", "Europe/Dublin", "Europe/Lisbon"] {
            assert_eq!(zone_behind_madrid(tz), Some(3_600), "{tz}");
        }
        for tz in [
            "Europe/Madrid",
            "Europe/Paris",
            "Europe/Berlin",
            "Europe/Warsaw",
        ] {
            assert_eq!(zone_behind_madrid(tz), Some(0), "{tz}");
        }
        for tz in ["Europe/Helsinki", "Europe/Athens", "Europe/Bucharest"] {
            assert_eq!(zone_behind_madrid(tz), Some(-3_600), "{tz}");
        }
        // Different summer-time dates, or none: not supported.
        assert_eq!(zone_behind_madrid("Europe/Chisinau"), None);
        assert_eq!(zone_behind_madrid("Europe/Istanbul"), None);
        assert_eq!(zone_behind_madrid("America/New_York"), None);
    }

    #[test]
    fn a_region_zone_moves_its_times() {
        let day = days_from_civil(2026, 11, 1);
        // Set after loading: train 190's 09:00 becomes Dublin's, 10:00 Madrid's.
        let mut n = sample_network();
        n.set_region_zone("10", "Europe/Dublin").unwrap();
        assert_eq!(n.regions[0].behind_at(0), 3_600);
        assert_eq!(n.runs_of_number("190", day)[0].1, local(10, 0));
        // Set before loading: applied when the region loads.
        let mut n = Network::default();
        n.set_region_zone("10", "Europe/Helsinki").unwrap();
        n.load_timetable(&encode(&sample_timetable()).unwrap())
            .unwrap();
        assert_eq!(n.regions[0].behind_at(0), -3_600);
        assert_eq!(n.runs_of_number("190", day)[0].1, local(8, 0));
        // An unknown zone is refused and changes nothing.
        assert!(n.set_region_zone("10", "Mars/Olympus").is_err());
        assert_eq!(n.regions[0].behind_at(0), -3_600);
    }

    #[test]
    fn a_region_far_from_madrid_keeps_its_own_clock() {
        // Train 190 leaves at 09:00 local. In Sydney on 1 November 2026
        // (summer time, UTC+11) that is 22:00 UTC the day before (the
        // winter offset is checked in trainradar_proto::time).
        let mut n = sample_network();
        n.set_region_zone("10", "Australia/Sydney").unwrap();
        let nov = days_from_civil(2026, 11, 1);
        assert_eq!(
            n.runs_of_number("190", nov)[0].1,
            nov * 86_400 + 9 * 3_600 - 11 * 3_600
        );
    }

    #[test]
    fn live_records_match_runs_in_the_regions_time() {
        // Trip 100 leaves at 08:00 in Tokyo: midnight in Madrid (8 h behind
        // in winter).
        let mut n = sample_network();
        n.set_region_zone("10", "Asia/Tokyo").unwrap();
        let m = n.match_trip("1004D100C3", "", local(0, 5)).unwrap();
        assert_eq!(m.start_utc, local(0, 0));
        assert!(n.match_trip("1004D100C3", "", local(8, 5)).is_none());
    }

    #[test]
    fn ireland_is_on_dublin_time_by_default() {
        let mut tt = sample_timetable();
        tt.region = crate::networkrail::IE_REGION.into();
        let mut n = Network::default();
        n.load_timetable(&encode(&tt).unwrap()).unwrap();
        assert_eq!(n.regions[0].behind_at(0), 3_600);
    }

    #[test]
    fn ireland_and_the_uk_are_placed_by_timetable_plus_delay() {
        use crate::networkrail::placed_by_timetable;
        assert!(placed_by_timetable("ie", true));
        assert!(placed_by_timetable("fr", true));
        assert!(placed_by_timetable("fr-ara", true));
        assert!(placed_by_timetable("uk", true));
        assert!(placed_by_timetable("nl", true));
        assert!(
            placed_by_timetable("no", true),
            "for its trains without GPS"
        );
        assert!(placed_by_timetable("ouigo", false));
        assert!(!placed_by_timetable("ld", true));
        assert!(!placed_by_timetable("10", true));
    }
}
