//! The TrainRadar engine for the native Android app (docs/plan-native-android.md,
//! step N1), through UniFFI: the same [`Engine`] the browser runs as
//! WebAssembly, with the same JSON out, so the web app's parsing (and its
//! tests) carry over to Kotlin.
//!
//! One [`NativeEngine`] holds one engine behind a lock; Kotlin calls it from
//! one background thread. Times are passed in (milliseconds since the Unix
//! epoch), as in the browser: the engine reads no clock, no files and no
//! network, and nothing here does either.

use std::sync::{Mutex, MutexGuard};
use trainradar_engine::{Engine, EngineError};

uniffi::setup_scaffolding!();

/// Why a call failed: data that doesn't parse, an unknown country or feed.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Error)]
pub enum NativeEngineError {
    Failed { reason: String },
}

impl std::fmt::Display for NativeEngineError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Failed { reason } => f.write_str(reason),
        }
    }
}

impl std::error::Error for NativeEngineError {}

impl From<EngineError> for NativeEngineError {
    fn from(e: EngineError) -> Self {
        Self::Failed { reason: e.0 }
    }
}

type Res<T> = Result<T, NativeEngineError>;

/// The engine's version (the crate's), as `version()` in the browser.
#[uniffi::export]
pub fn engine_version() -> String {
    trainradar_engine::version()
}

/// One engine, as `new Engine()` in the browser. Method names follow
/// `crates/engine/src/lib.rs` (snake case here, camel case in Kotlin).
#[derive(Debug, Default, uniffi::Object)]
pub struct NativeEngine {
    inner: Mutex<Engine>,
}

impl NativeEngine {
    fn engine(&self) -> MutexGuard<'_, Engine> {
        // A panic aborts (the release profile), so a poisoned lock can't be
        // seen; if it were, the engine's state is still whole.
        self.inner.lock().unwrap_or_else(|e| e.into_inner())
    }
}

#[uniffi::export]
impl NativeEngine {
    #[uniffi::constructor]
    pub fn new() -> Self {
        Self::default()
    }

    /// `"es"`, `"uk"`, … (see `Engine::set_country`). Before any ingest.
    pub fn set_country(&self, code: String) -> Res<()> {
        Ok(self.engine().set_country(&code)?)
    }

    /// `stations.<hash>.bin`; returns the number of stations.
    pub fn load_stations(&self, bytes: Vec<u8>) -> Res<u32> {
        Ok(self.engine().load_stations(&bytes)?)
    }

    /// A `tt-<region>.<hash>.bin`; returns the region code.
    pub fn load_timetable(&self, bytes: Vec<u8>, now_ms: f64) -> Res<String> {
        Ok(self.engine().load_timetable(&bytes, now_ms)?)
    }

    /// Region `code`'s time zone (the manifest's `tz`).
    pub fn set_region_zone(&self, code: String, tz: String, now_ms: f64) -> Res<()> {
        Ok(self.engine().set_region_zone(&code, &tz, now_ms)?)
    }

    pub fn set_region_hidden(&self, code: String, hidden: bool, now_ms: f64) {
        self.engine().set_region_hidden(&code, hidden, now_ms);
    }

    /// A `geo-<region>.<hash>.bin`, after its timetable; returns the region code.
    pub fn load_geometry(&self, bytes: Vec<u8>) -> Res<String> {
        Ok(self.engine().load_geometry(&bytes)?)
    }

    /// The rail network (`rail.<hash>.bin`); returns its section count.
    pub fn load_network(&self, bytes: Vec<u8>) -> Res<u64> {
        Ok(self.engine().load_network(&bytes)? as u64)
    }

    /// The feeds to poll: `[{key, path, interval, commuter}]`.
    pub fn feeds_json(&self) -> String {
        self.engine().feeds_json()
    }

    /// One feed's bytes, by its key in [`Self::feeds_json`]; returns the records read.
    pub fn ingest(&self, key: String, bytes: Vec<u8>, now_ms: f64) -> Res<u32> {
        Ok(self.engine().ingest(&key, &bytes, now_ms)?)
    }

    /// The bucket's `fixes.tsv`: since when each frozen GPS fix has stayed put.
    pub fn apply_fix_since(&self, text: String, now_ms: f64) -> u64 {
        self.engine().apply_fix_since(&text, now_ms) as u64
    }

    /// Six numbers a train: lon, lat, delay class, bearing (NaN unknown),
    /// fix age (s), flags. As `positions` in the browser.
    pub fn positions(&self, now_ms: f64) -> Vec<f64> {
        self.engine().positions(now_ms)
    }

    /// `{trains, scheduled, delayed, median_delay}`.
    pub fn stats_json(&self, now_ms: f64) -> String {
        self.engine().stats_json(now_ms)
    }

    /// The train at `index` in [`Self::positions`], as the browser's popup reads it.
    pub fn train_json(&self, index: u64, now_ms: f64) -> String {
        self.engine().train_json(index as usize, now_ms)
    }

    /// The index of a train by trip id or number, or -1.
    pub fn find_train(&self, trip_id: String, number: String) -> i32 {
        self.engine().find_train(&trip_id, &number)
    }

    pub fn search_json(&self, query: String, limit: u32) -> String {
        self.engine().search_json(&query, limit as usize)
    }

    /// Train `index`'s route and stops with their expected times
    /// (`{line, stops: [{name, lon, lat, time}], same_line}`), or `null`.
    pub fn trip_json(&self, index: u64) -> String {
        self.engine().trip_json(index as usize)
    }

    /// Train `index`'s track height profile (`{km, h, at}`), or `null`.
    pub fn profile_json(&self, index: u64, now_ms: f64) -> String {
        self.engine().profile_json(index as usize, now_ms)
    }

    /// A station's next departures (and trains ending there), in timetable
    /// order: `[{trip_id, route, number, other_end, terminates, sched, delay,
    /// expected, canceled, live, region}]`.
    pub fn station_board_json(
        &self,
        station_id: String,
        now_ms: f64,
        horizon_secs: i32,
        limit: u32,
    ) -> String {
        self.engine()
            .station_board_json(&station_id, now_ms, horizon_secs, limit as usize)
    }

    /// A station's next arrivals, the same rows as [`Self::station_board_json`].
    pub fn station_arrivals_json(
        &self,
        station_id: String,
        now_ms: f64,
        horizon_secs: i32,
        limit: u32,
    ) -> String {
        self.engine()
            .station_arrivals_json(&station_id, now_ms, horizon_secs, limit as usize)
    }

    /// Journeys with changes from any station in `from` to any in `to`
    /// (comma-separated ids), leaving after `now_ms`, as the browser's
    /// `journeysJson`: `[{dep, arr, changes, tightest_change, steps}]`.
    pub fn journeys_json(
        &self,
        from: String,
        to: String,
        now_ms: f64,
        max_changes: u32,
        limit: u32,
        window_secs: i32,
    ) -> String {
        self.engine().journeys_json(
            &from,
            &to,
            now_ms,
            max_changes as usize,
            limit as usize,
            window_secs,
        )
    }

    /// [`Self::journeys_json`] with rides from outside the timetables (a
    /// bus between two stations), as the browser's `journeysLinksJson`.
    /// `links`: one per line, tab-separated: station from, station to,
    /// leave (unix seconds), arrive.
    #[allow(clippy::too_many_arguments)]
    pub fn journeys_links_json(
        &self,
        from: String,
        to: String,
        now_ms: f64,
        max_changes: u32,
        limit: u32,
        window_secs: i32,
        links: String,
    ) -> String {
        self.engine().journeys_links_json(
            &from,
            &to,
            now_ms,
            max_changes as usize,
            limit as usize,
            window_secs,
            &links,
        )
    }

    /// Pairs of stations a bus between might shorten the journey by, as
    /// the browser's `bridgesJson`: `[{from, from_name, to, to_name, ready}]`.
    pub fn bridges_json(&self, from: String, to: String, now_ms: f64, max: u32) -> String {
        self.engine().bridges_json(&from, &to, now_ms, max as usize)
    }

    /// Train `number`'s runs on the day of `at_ms`, by the timetable only
    /// (plan ahead): `[{trip_id, route, number, operator, stops: [{id, name,
    /// arr, dep}]}]` (unix seconds); `[]` when it doesn't run that day.
    pub fn train_on_date_json(&self, number: String, at_ms: f64) -> String {
        self.engine().train_on_date_json(&number, at_ms)
    }

    /// Trains on the map heading for a station: each train's JSON plus
    /// `eta` and `distance_m`.
    pub fn approaching_json(&self, station_id: String, now_ms: f64, horizon_secs: i32) -> String {
        self.engine()
            .approaching_json(&station_id, now_ms, horizon_secs)
    }

    pub fn delayed_json(&self, now_ms: f64, limit: u32) -> String {
        self.engine().delayed_json(now_ms, limit as usize)
    }

    /// The delayed trains that run between two stations (a commute's), most
    /// delayed first: the Delays list's "only my commute".
    pub fn delayed_between_json(
        &self,
        now_ms: f64,
        limit: u32,
        from: String,
        to: String,
    ) -> String {
        self.engine()
            .delayed_between_json(now_ms, limit as usize, &from, &to)
    }

    /// Commute mode: the next trains from `from` to `to` within
    /// `horizon_secs`, each with its `route` (the notices' filter reads the
    /// lines a commute's trains run on).
    pub fn commute_json(
        &self,
        from: String,
        to: String,
        now_ms: f64,
        horizon_secs: i32,
        limit: u32,
    ) -> String {
        self.engine()
            .commute_json(&from, &to, now_ms, horizon_secs, limit as usize)
    }

    /// The stations between two stations, both included: `[{id}]`.
    pub fn between_stations_json(&self, from: String, to: String) -> String {
        self.engine().between_stations_json(&from, &to)
    }

    pub fn incidents_json(&self, now_ms: f64) -> String {
        self.engine().incidents_json(now_ms)
    }

    /// Notices that haven't started yet ("Próximas obras"), soonest first,
    /// in the same shape as [`Self::incidents_json`].
    pub fn upcoming_incidents_json(&self, now_ms: f64) -> String {
        self.engine().upcoming_incidents_json(now_ms)
    }

    /// Trains stopped between stations, longest first (the notices panel's
    /// "stopped trains"): each train's view with its `stopped` section.
    pub fn stopped_json(&self, now_ms: f64) -> String {
        self.engine().stopped_json(now_ms)
    }

    pub fn stations_geojson(&self) -> String {
        self.engine().stations_geojson()
    }

    /// Each train in [`Self::positions`] order: `[key, route, number,
    /// destination, lon, lat, bearing, delay, flags]` (the map's labels).
    pub fn replay_frame_json(&self, now_ms: f64) -> String {
        self.engine().replay_frame_json(now_ms)
    }

    /// The `k` nearest stations within `max_m` metres of a point:
    /// `[{id, name, lat, lon, distance_m, services}]`. The point is the
    /// user's own fix: it stays in this call, as in the browser.
    pub fn nearest_stations_json(&self, lat: f64, lon: f64, k: u32, max_m: f64) -> String {
        self.engine()
            .nearest_stations_json(lat, lon, k as usize, max_m)
    }

    /// One of the user's fixes for "Am I on this train?" (kept in the engine
    /// only, for the minutes the match needs).
    pub fn onboard_add(&self, lat: f64, lon: f64, accuracy_m: f64, now_ms: f64) {
        self.engine().onboard_add(lat, lon, accuracy_m, now_ms);
    }

    /// Forget every fix.
    pub fn onboard_clear(&self) {
        self.engine().onboard_clear();
    }

    /// The match: `{status, samples, span_secs, user_speed, candidates}`.
    pub fn onboard_json(&self) -> String {
        self.engine().onboard_json()
    }

    /// The lines in their colours (Cercanías), as GeoJSON.
    pub fn lines_geojson(&self, now_ms: f64) -> String {
        self.engine().lines_geojson(now_ms)
    }

    /// The rail network by kind of track (`av`, `ld`, `md`), as GeoJSON;
    /// the trains' legs until the network is loaded.
    pub fn track_geojson(&self) -> String {
        self.engine().track_geojson()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn errors_are_native_not_javascript() {
        let e = NativeEngine::new();
        assert!(e.set_country("es".into()).is_ok());
        let err = e.set_country("xx".into()).unwrap_err();
        assert_eq!(err.to_string(), "unknown country xx");
        let err = e.ingest("nope".into(), vec![], 0.0).unwrap_err();
        assert_eq!(err.to_string(), "unknown feed nope");
        assert!(e.load_stations(vec![1, 2, 3]).is_err());
        assert!(e.load_timetable(vec![], 0.0).is_err());
    }

    #[test]
    fn spain_reads_renfes_four_train_feeds_and_alerts() {
        let e = NativeEngine::new();
        e.set_country("es".into()).unwrap();
        let feeds = e.feeds_json();
        for path in [
            "vehicle_positions_LD.pb",
            "trip_updates_LD.pb",
            "vehicle_positions.pb",
            "trip_updates.pb",
            "alerts.pb",
        ] {
            assert!(feeds.contains(path), "{path} in {feeds}");
        }
    }

    #[test]
    fn an_empty_engine_draws_nothing() {
        let e = NativeEngine::new();
        assert!(e.positions(1_765_222_800_000.0).is_empty());
        assert!(e.stats_json(1_765_222_800_000.0).contains("\"trains\":0"));
        assert_eq!(e.find_train("t".into(), "1".into()), -1);
        assert!(!engine_version().is_empty());
        assert_eq!(e.replay_frame_json(0.0), "[]");
        assert!(e.track_geojson().contains("FeatureCollection"));
        assert!(e.lines_geojson(0.0).contains("FeatureCollection"));
        assert!(e.stations_geojson().contains("FeatureCollection"));
        assert_eq!(e.nearest_stations_json(40.4, -3.7, 3, 30_000.0), "[]");
        e.onboard_add(40.4, -3.7, 10.0, 1_000.0);
        assert!(e.onboard_json().contains("\"samples\":1"));
        e.onboard_clear();
        assert!(e.onboard_json().contains("\"samples\":0"));
        assert_eq!(e.search_json("C5".into(), 8), "[]");
        assert_eq!(e.trip_json(0), "null");
        assert_eq!(e.profile_json(0, 0.0), "null");
        assert_eq!(e.station_board_json("17000".into(), 0.0, 3600, 10), "[]");
        assert_eq!(e.station_arrivals_json("17000".into(), 0.0, 3600, 10), "[]");
        assert_eq!(e.approaching_json("17000".into(), 0.0, 3600), "[]");
        assert_eq!(e.incidents_json(0.0), "[]");
        assert_eq!(e.upcoming_incidents_json(0.0), "[]");
        assert_eq!(e.stopped_json(0.0), "[]");
        assert_eq!(e.delayed_json(0.0, 50), "[]");
        assert_eq!(e.train_on_date_json("3045".into(), 0.0), "[]");
        assert_eq!(
            e.journeys_links_json("a".into(), "b".into(), 0.0, 3, 6, 14_400, String::new()),
            "[]"
        );
        assert_eq!(e.bridges_json("a".into(), "b".into(), 0.0, 3), "[]");
        assert_eq!(
            e.journeys_json("17000".into(), "71801".into(), 0.0, 3, 10, 21_600),
            "[]"
        );
    }
}
