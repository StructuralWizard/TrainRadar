//! `refdata-build`: Renfe static GTFS → compact pre-indexed `.bin` files.
//!
//! Runs natively in CI, never in the browser.

mod build;
mod calendar;
mod dem;
mod france;
mod gtfs_io;
mod igr;
mod inspect;
mod load;
mod netcheck;
mod nordic;
mod nrsched;
mod osm;
mod profile;
mod railnet;
mod summary;
mod txc;
mod verify;

use build::{
    ATTRIBUTION, FileEntry, LONG_DISTANCE, Manifest, RegionEntry, Source, bbox_e5, build_stations,
    build_timetable, content_hash, region_name, split_regions, window_header,
};
use calendar::{Window, format_date, parse_date};
use gtfs_io::{Gtfs, Result};
use std::collections::BTreeMap;
use std::path::{Path, PathBuf};
use std::process::ExitCode;
use std::time::{SystemTime, UNIX_EPOCH};
use trainradar_proto::encode;
use trainradar_proto::refdata::{
    GeometryFile, LegInfo, NetworkFile, Profile, RegionRec, SectionInfo, ShapeRec, TimetableFile,
    from_e5,
};

/// Ways kept by kind and left out by reason, for the build report.
fn network_note(g: &osm::RailGraph) -> String {
    let mut kept: Vec<_> = g.kept.iter().collect();
    kept.sort();
    let mut skipped: Vec<_> = g.skipped.iter().collect();
    skipped.sort();
    format!(
        "- OpenStreetMap ways kept: {}; left out: {}\n",
        kept.iter()
            .map(|(k, n)| format!("{} {n}", k.name()))
            .collect::<Vec<_>>()
            .join(", "),
        skipped
            .iter()
            .map(|(k, n)| format!("{} {n}", k.label()))
            .collect::<Vec<_>>()
            .join(", ")
    )
}

const USAGE: &str = "\
usage:
  refdata-build inspect <file.zip|file.csv>...
  refdata-build verify DIR
  refdata-build dem-tiles --rail FILE.geojsonseq
  refdata-build dem-sample --rail FILE.geojsonseq --dem DIR --out FILE
  refdata-build build --out DIR [--ld ZIP] [--cercanias ZIP] [--ouigo ZIP]
                      [--rail FILE.geojsonseq] [--date YYYY-MM-DD] [--days N]
                      [--rail-heights FILE] [--rail-attrs FILE]
                      [--stations FILE.geojson] [--network-geojson FILE]
                      [--sources FILE.tsv] [--report FILE.md]
                      [--gzip]
                      (the UK: --uk-schedule FILE --naptan FILE [--corpus FILE]
                       [--ni-txc ZIP])
                      (Ireland: --ie-gtfs ZIP; France: --fr-gtfs ZIP;
                       Luxembourg: --lu-gtfs ZIP; Finland: --fi-gtfs ZIP;
                       Norway: --no-gtfs ZIP; Netherlands: --nl-gtfs ZIP,
                       the last two cut to trains by tools/gtfs-rail.py;
                       Slovakia: --sk-gtfs ZIP; Estonia: --ee-gtfs ZIP;
                       Switzerland: --ch-gtfs ZIP; Sweden: --se-gtfs ZIP;
                       Poland: --pl-gtfs ZIP; Austria: --at-gtfs ZIP;
                       Czechia: --cz-gtfs ZIP; Italy: --it-gtfs ZIP (Trenitalia),
                       --it-lom-gtfs ZIP (Trenord, Lombardy);
                       Denmark: --dk-gtfs ZIP; Hungary: --hu-gtfs ZIP;
                       Germany: --de-gtfs ZIP; Belgium: --be-gtfs ZIP;
                       New South Wales: --au-nsw-gtfs ZIP; Victoria: --au-vic-gtfs ZIP;
                       Wellington: --nz-wlg-gtfs ZIP; Auckland: --nz-akl-gtfs ZIP;
                       Singapore: --sg-gtfs ZIP, estimated by tools/sg/osm-gtfs.py;
                       Portugal: --pt-gtfs ZIP (CP), --pt-lis-gtfs ZIP (Lisbon);
                       Japan: --jp-tyo-gtfs ZIP (Tokyo, Toei), --jp-kch-gtfs ZIP (Kōchi),
                       --jp-gtfs CODE=ZIP (repeated: gtfs-data.jp's regional lines, jp-aom…);
                       Taiwan: --tw-gtfs ZIP (TDX, cut by tools/fetch-eu.sh tw);
                       London: --uk-tfl-gtfs ZIP (Underground, DLR, Trams: tools/uk/tfl-gtfs.py),
                       --uk-tfl-rail FILE.geojsonseq (London's track with subway, light rail
                       and tram, used for these trains instead of --rail))
  refdata-build validate-net --rail FILE.geojsonseq --stations FILE.geojson
                      [--pairs FILE.tsv]... [--ld ZIP] [--date YYYY-MM-DD]
                      [--report FILE.md] [--csv FILE.csv]

build: writes stations.<hash>.bin, <region>.<hash>.bin and manifest.json to DIR.
  --date     service date the window is centred on (default: today, Madrid)
  --days     window length in days starting the day before --date (default 8,
             up to 64: the plan-ahead files, plan future timetables)
  --sources  tab-separated name, url, etag, last-modified (from tools/fetch-gtfs.sh)
  --gzip     write gzip-compressed .bin.gz files (for deployment)
  --rail     OpenStreetMap railway=rail ways (from tools/fetch-osm-rail.sh), used to
             draw trips that have no usable GTFS shape (all of AV/LD/MD)
  --rail-heights  terrain heights of the --rail nodes (from dem-sample): adds a
             height profile to every OpenStreetMap leg, for gradients
  --rail-attrs  IGN railway links (from tools/fetch-igr-rail.py): adds the
             number of tracks and electrification to every OpenStreetMap leg
  --stations Renfe's estaciones.geojson (from tools/fetch-gtfs.sh): each station is
             anchored on the track (AV, conventional, metre gauge) and the network
             file rail.<hash>.bin is cut there; trains start and stop at the anchors
  --network-geojson  also write the network and the anchors as GeoJSON (to check)

validate-net: for every pair of consecutive stops (live trains collected by
  tools/collect-renfe-ld.py, and the AV/LD/MD timetable with --ld), checks there
  is a track path no longer than 1.5 x the straight distance; lists the failures.

dem-tiles: prints the URLs of the Copernicus DEM tiles covering the rail nodes.
dem-sample: looks up every rail node in the tiles in DIR (<name>.tif) and writes
  lines of \"lat_e7 lon_e7 height_dm\".
";

struct BuildArgs {
    out: PathBuf,
    ld: Option<PathBuf>,
    cercanias: Option<PathBuf>,
    ouigo: Option<PathBuf>,
    /// Network Rail SCHEDULE (JSON lines, .gz or plain) and NaPTAN CSV: the UK.
    uk_schedule: Option<PathBuf>,
    naptan: Option<PathBuf>,
    /// Network Rail CORPUS (JSON, .gz or plain): sibling TIPLOCs of a station.
    corpus: Option<PathBuf>,
    /// Translink's NI Railways timetable (TransXChange, .zip or .xml): plan 4.
    ni_txc: Option<PathBuf>,
    /// Iarnród Éireann's GTFS (the NTA's GTFS_Irish_Rail.zip): Ireland.
    ie_gtfs: Option<PathBuf>,
    /// SNCF's combined GTFS (Export_OpenData_SNCF_GTFS_NewTripId.zip): France.
    fr_gtfs: Option<PathBuf>,
    /// The Administration des transports publics' GTFS: Luxembourg (CFL).
    lu_gtfs: Option<PathBuf>,
    /// Digitraffic's GTFS (gtfs-passenger.zip): Finland.
    fi_gtfs: Option<PathBuf>,
    /// Entur's rail operators, merged by tools/gtfs-rail.py: Norway.
    no_gtfs: Option<PathBuf>,
    /// OVapi's national GTFS, cut to trains by tools/gtfs-rail.py.
    nl_gtfs: Option<PathBuf>,
    /// ŽSR's GTFS (data.slovensko.sk): Slovakia, by timetable.
    sk_gtfs: Option<PathBuf>,
    /// Elron's GTFS (the public transport register): Estonia, by timetable.
    ee_gtfs: Option<PathBuf>,
    /// opentransportdata.swiss's GTFS, cut to trains: Switzerland.
    ch_gtfs: Option<PathBuf>,
    /// Trafiklab's GTFS Sweden 3, cut to trains: Sweden.
    se_gtfs: Option<PathBuf>,
    /// PKP PLK's schedules as GTFS (tools/plk-gtfs.py): Poland.
    pl_gtfs: Option<PathBuf>,
    /// Mobilitätsverbünde Österreich's rail GTFS: Austria, by timetable.
    at_gtfs: Option<PathBuf>,
    /// CIS JŘ's trains as GTFS (tools/cisjr-gtfs.py): Czechia, by timetable.
    cz_gtfs: Option<PathBuf>,
    /// Trenitalia's NeTEx as GTFS (tools/netex-gtfs.py --profile it): Italy.
    it_gtfs: Option<PathBuf>,
    /// Trenord's GTFS, cut to trains: Italy (Lombardy).
    it_lom_gtfs: Option<PathBuf>,
    /// Rejseplanen's NeTEx as GTFS (tools/dk/netex-gtfs.py): Denmark.
    dk_gtfs: Option<PathBuf>,
    /// MÁV's GTFS (mavcsoport.hu, with a login): Hungary, by timetable.
    hu_gtfs: Option<PathBuf>,
    /// DELFI's national GTFS cut to trains (tools/delfi-fetch.py): Germany.
    de_gtfs: Option<PathBuf>,
    /// SNCB's GTFS cut to trains: Belgium.
    be_gtfs: Option<PathBuf>,
    /// Transport for NSW's GTFS cut to trains: New South Wales.
    au_nsw_gtfs: Option<PathBuf>,
    /// Transport Victoria's GTFS cut to trains: Victoria.
    au_vic_gtfs: Option<PathBuf>,
    /// Metlink's GTFS cut to trains: Wellington.
    nz_wlg_gtfs: Option<PathBuf>,
    /// Auckland Transport's GTFS cut to trains: Auckland.
    nz_akl_gtfs: Option<PathBuf>,
    /// Singapore's MRT and LRT, an estimated timetable (tools/sg/osm-gtfs.py).
    sg_gtfs: Option<PathBuf>,
    /// CP's national timetable (only with CP's permission: PT_CP=1).
    pt_gtfs: Option<PathBuf>,
    /// Lisbon: Fertagus and Lisbon Metro, merged (fetch-eu.sh pt-lis).
    pt_lis_gtfs: Option<PathBuf>,
    /// Tokyo: Toei's subway, tram and Nippori-Toneri Liner (ODPT).
    jp_tyo_gtfs: Option<PathBuf>,
    /// Kōchi: Tosaden's trams (ODPT).
    jp_kch_gtfs: Option<PathBuf>,
    /// Japan's regional railways and trams (gtfs-data.jp), by region code
    /// (`jp-aom`…, nordic::JP_REGIONS).
    jp_gtfs: Vec<(String, PathBuf)>,
    /// Taiwan: TDX's national GTFS, kept to TRA, THSR and the metros.
    tw_gtfs: Option<PathBuf>,
    /// London Underground, DLR and Trams (TfL's Unified API → GTFS).
    uk_tfl_gtfs: Option<PathBuf>,
    /// London's track with the Underground, DLR and trams, for uk-tfl only.
    uk_tfl_rail: Option<PathBuf>,
    rail: Option<PathBuf>,
    rail_heights: Option<PathBuf>,
    rail_attrs: Option<PathBuf>,
    stations: Option<PathBuf>,
    network_geojson: Option<PathBuf>,
    date: Option<String>,
    days: u8,
    sources: Option<PathBuf>,
    report: Option<PathBuf>,
    gzip: bool,
}

fn parse_build_args(args: &[String]) -> std::result::Result<BuildArgs, String> {
    let mut a = BuildArgs {
        out: PathBuf::new(),
        ld: None,
        cercanias: None,
        ouigo: None,
        uk_schedule: None,
        naptan: None,
        corpus: None,
        ni_txc: None,
        ie_gtfs: None,
        fr_gtfs: None,
        lu_gtfs: None,
        fi_gtfs: None,
        no_gtfs: None,
        nl_gtfs: None,
        sk_gtfs: None,
        ee_gtfs: None,
        ch_gtfs: None,
        se_gtfs: None,
        pl_gtfs: None,
        at_gtfs: None,
        cz_gtfs: None,
        it_gtfs: None,
        it_lom_gtfs: None,
        dk_gtfs: None,
        hu_gtfs: None,
        de_gtfs: None,
        be_gtfs: None,
        au_nsw_gtfs: None,
        au_vic_gtfs: None,
        nz_wlg_gtfs: None,
        nz_akl_gtfs: None,
        sg_gtfs: None,
        pt_gtfs: None,
        pt_lis_gtfs: None,
        jp_tyo_gtfs: None,
        jp_kch_gtfs: None,
        jp_gtfs: Vec::new(),
        tw_gtfs: None,
        uk_tfl_gtfs: None,
        uk_tfl_rail: None,
        rail: None,
        rail_heights: None,
        rail_attrs: None,
        stations: None,
        network_geojson: None,
        date: None,
        days: 8,
        sources: None,
        report: None,
        gzip: false,
    };
    let mut it = args.iter();
    while let Some(flag) = it.next() {
        let mut val = || {
            it.next()
                .cloned()
                .ok_or_else(|| format!("{flag} needs a value"))
        };
        match flag.as_str() {
            "--out" => a.out = val()?.into(),
            "--ld" => a.ld = Some(val()?.into()),
            "--cercanias" => a.cercanias = Some(val()?.into()),
            "--rail" => a.rail = Some(val()?.into()),
            "--rail-heights" => a.rail_heights = Some(val()?.into()),
            "--rail-attrs" => a.rail_attrs = Some(val()?.into()),
            "--stations" => a.stations = Some(val()?.into()),
            "--network-geojson" => a.network_geojson = Some(val()?.into()),
            "--ouigo" => a.ouigo = Some(val()?.into()),
            "--uk-schedule" => a.uk_schedule = Some(val()?.into()),
            "--naptan" => a.naptan = Some(val()?.into()),
            "--corpus" => a.corpus = Some(val()?.into()),
            "--ni-txc" => a.ni_txc = Some(val()?.into()),
            "--ie-gtfs" => a.ie_gtfs = Some(val()?.into()),
            "--fr-gtfs" => a.fr_gtfs = Some(val()?.into()),
            "--lu-gtfs" => a.lu_gtfs = Some(val()?.into()),
            "--fi-gtfs" => a.fi_gtfs = Some(val()?.into()),
            "--no-gtfs" => a.no_gtfs = Some(val()?.into()),
            "--nl-gtfs" => a.nl_gtfs = Some(val()?.into()),
            "--sk-gtfs" => a.sk_gtfs = Some(val()?.into()),
            "--ee-gtfs" => a.ee_gtfs = Some(val()?.into()),
            "--ch-gtfs" => a.ch_gtfs = Some(val()?.into()),
            "--se-gtfs" => a.se_gtfs = Some(val()?.into()),
            "--pl-gtfs" => a.pl_gtfs = Some(val()?.into()),
            "--at-gtfs" => a.at_gtfs = Some(val()?.into()),
            "--cz-gtfs" => a.cz_gtfs = Some(val()?.into()),
            "--it-gtfs" => a.it_gtfs = Some(val()?.into()),
            "--it-lom-gtfs" => a.it_lom_gtfs = Some(val()?.into()),
            "--dk-gtfs" => a.dk_gtfs = Some(val()?.into()),
            "--hu-gtfs" => a.hu_gtfs = Some(val()?.into()),
            "--de-gtfs" => a.de_gtfs = Some(val()?.into()),
            "--be-gtfs" => a.be_gtfs = Some(val()?.into()),
            "--au-nsw-gtfs" => a.au_nsw_gtfs = Some(val()?.into()),
            "--au-vic-gtfs" => a.au_vic_gtfs = Some(val()?.into()),
            "--nz-wlg-gtfs" => a.nz_wlg_gtfs = Some(val()?.into()),
            "--nz-akl-gtfs" => a.nz_akl_gtfs = Some(val()?.into()),
            "--sg-gtfs" => a.sg_gtfs = Some(val()?.into()),
            "--pt-gtfs" => a.pt_gtfs = Some(val()?.into()),
            "--pt-lis-gtfs" => a.pt_lis_gtfs = Some(val()?.into()),
            "--jp-tyo-gtfs" => a.jp_tyo_gtfs = Some(val()?.into()),
            "--jp-kch-gtfs" => a.jp_kch_gtfs = Some(val()?.into()),
            "--tw-gtfs" => a.tw_gtfs = Some(val()?.into()),
            "--uk-tfl-gtfs" => a.uk_tfl_gtfs = Some(val()?.into()),
            "--uk-tfl-rail" => a.uk_tfl_rail = Some(val()?.into()),
            "--jp-gtfs" => {
                let v = val()?;
                let (code, path) = v
                    .split_once('=')
                    .ok_or_else(|| "--jp-gtfs takes CODE=ZIP".to_owned())?;
                if !nordic::JP_REGIONS.iter().any(|r| r.0 == code) {
                    return Err(format!("--jp-gtfs: unknown region {code}"));
                }
                a.jp_gtfs.push((code.to_owned(), path.into()));
            }
            "--date" => a.date = Some(val()?),
            "--days" => {
                a.days = val()?
                    .parse()
                    .ok()
                    .filter(|d| (1..=64).contains(d))
                    .ok_or("--days must be 1..=64")?;
            }
            "--sources" => a.sources = Some(val()?.into()),
            "--report" => a.report = Some(val()?.into()),
            "--gzip" => a.gzip = true,
            other => return Err(format!("unknown option {other}")),
        }
    }
    if a.out.as_os_str().is_empty() {
        return Err("--out is required".into());
    }
    if a.ld.is_none()
        && a.cercanias.is_none()
        && a.ouigo.is_none()
        && a.uk_schedule.is_none()
        && a.ni_txc.is_none()
        && a.ie_gtfs.is_none()
        && a.fr_gtfs.is_none()
        && a.lu_gtfs.is_none()
        && a.fi_gtfs.is_none()
        && a.no_gtfs.is_none()
        && a.nl_gtfs.is_none()
        && a.sk_gtfs.is_none()
        && a.ee_gtfs.is_none()
        && a.ch_gtfs.is_none()
        && a.se_gtfs.is_none()
        && a.pl_gtfs.is_none()
        && a.at_gtfs.is_none()
        && a.cz_gtfs.is_none()
        && a.it_gtfs.is_none()
        && a.it_lom_gtfs.is_none()
        && a.dk_gtfs.is_none()
        && a.hu_gtfs.is_none()
        && a.de_gtfs.is_none()
        && a.be_gtfs.is_none()
        && a.au_nsw_gtfs.is_none()
        && a.au_vic_gtfs.is_none()
        && a.nz_wlg_gtfs.is_none()
        && a.nz_akl_gtfs.is_none()
        && a.sg_gtfs.is_none()
        && a.pt_gtfs.is_none()
        && a.pt_lis_gtfs.is_none()
        && a.jp_tyo_gtfs.is_none()
        && a.jp_kch_gtfs.is_none()
        && a.jp_gtfs.is_empty()
        && a.tw_gtfs.is_none()
        && a.uk_tfl_gtfs.is_none()
    {
        return Err(
            "give --ld, --cercanias and/or --ouigo, or --uk-schedule and/or --ni-txc, or --ie-gtfs, \
             --fr-gtfs, --lu-gtfs, --fi-gtfs, --no-gtfs, --nl-gtfs, --sk-gtfs, --ee-gtfs, --ch-gtfs, --se-gtfs, --pl-gtfs, --at-gtfs, --cz-gtfs, --it-gtfs, --dk-gtfs, --hu-gtfs, --de-gtfs, --be-gtfs, --au-nsw-gtfs, --au-vic-gtfs, --nz-wlg-gtfs, --nz-akl-gtfs, --sg-gtfs, --pt-gtfs, --pt-lis-gtfs, --jp-tyo-gtfs, --jp-kch-gtfs, --jp-gtfs, --tw-gtfs or --uk-tfl-gtfs"
                .into(),
        );
    }
    if a.uk_schedule.is_some() != a.naptan.is_some() {
        return Err("--uk-schedule and --naptan go together".into());
    }
    Ok(a)
}

fn now_unix() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_secs() as i64)
}

fn read_sources(path: &Path) -> Result<Vec<Source>> {
    let text = std::fs::read_to_string(path)?;
    Ok(text
        .lines()
        .filter(|l| !l.trim().is_empty())
        .map(|l| {
            let f: Vec<&str> = l.split('\t').collect();
            let g = |i: usize| f.get(i).copied().unwrap_or("").trim().to_owned();
            Source {
                name: g(0),
                url: g(1),
                etag: g(2),
                last_modified: g(3),
            }
        })
        .collect())
}

/// Write `<stem>.<hash>.bin`, or `.bin.gz` gzip-compressed. Pre-compressing
/// means phones get the small size whatever the host does with `.bin`; the
/// browser decompresses with the built-in DecompressionStream.
fn write_hashed(out: &Path, stem: &str, bytes: &[u8], gzip: bool) -> Result<String> {
    let hash = content_hash(bytes);
    if gzip {
        use std::io::Write;
        let name = format!("{stem}.{hash}.bin.gz");
        let mut enc = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::best());
        enc.write_all(bytes)?;
        std::fs::write(out.join(&name), enc.finish()?)?;
        Ok(name)
    } else {
        let name = format!("{stem}.{hash}.bin");
        std::fs::write(out.join(&name), bytes)?;
        Ok(name)
    }
}

fn run_build(a: BuildArgs) -> Result<()> {
    let generated_at = now_unix();
    // Madrid is UTC+1/+2; +1 h is close enough to pick the service date, and
    // the window starts a day early anyway.
    let today = match &a.date {
        Some(d) => parse_date(d).ok_or("bad --date")?,
        None => (generated_at + 3600).div_euclid(86_400),
    };
    let window = Window {
        start: today - 1,
        days: a.days,
    };
    let header = window_header(&window, generated_at);
    eprintln!(
        "window: {} + {} days",
        format_date(window.start),
        window.days
    );

    std::fs::create_dir_all(&a.out)?;
    for e in std::fs::read_dir(&a.out)? {
        let p = e?.path();
        if p.extension().is_some_and(|x| x == "bin" || x == "gz") || p.ends_with("manifest.json") {
            std::fs::remove_file(p)?;
        }
    }

    let mut heights_note = None;
    let graph = match &a.rail {
        Some(p) => {
            let mut g = read_graph(p)?;
            if let Some(h) = &a.rail_heights {
                let f = std::fs::File::open(h).map_err(|e| format!("{}: {e}", h.display()))?;
                let terrain = dem::read_heights(std::io::BufReader::new(f))?;
                let (known, filled) = g.set_heights(&terrain);
                let note = format!(
                    "{known} of {} rail nodes have a terrain height (Copernicus DEM); \
                     {filled} in tunnels or on bridges interpolated between their ends",
                    g.node_count()
                );
                eprintln!("{note}");
                heights_note = Some(note);
            } else {
                eprintln!("no --rail-heights: legs get no height profile");
            }
            Some(g)
        }
        None => None,
    };
    // Anchor the Renfe stations on the track (cutting it there) before any
    // routing, so trains start and stop at the anchors.
    let mut net_report = String::new();
    let mut anchored = None;
    let mut graph = graph;
    if let Some(g) = graph.as_mut() {
        net_report.push_str(&network_note(g));
        if let Some(p) = &a.stations {
            let stations = railnet::read_stations(&std::fs::read_to_string(p)?)?;
            let r = g.anchor_stations(&stations);
            net_report.push_str(&r.markdown(stations.len()));
            anchored = Some((stations, r));
        }
    }
    let graph = graph;
    // The UK: from and to any track near each station, the shortest way
    // winning, not from the nearest track alone. In London several lines
    // pass a station (the Elizabeth line's tunnel under Whitechapel and
    // Liverpool Street, the Overground beside it), and from the nearest
    // one its trains were drawn along another line: Stratford to
    // Whitechapel by Hackney and Dalston.
    let mut router = graph.as_ref().map(|g| {
        let r = osm::Router::new(g);
        if a.uk_schedule.is_some() {
            r.near(UK_NEAR_M)
        } else {
            r
        }
    });
    // TfL's trains on their own track (railway=subway, light_rail and tram
    // in London, which the national extract leaves out); without it they'd
    // be routed along National Rail's.
    let tfl_graph = match (&a.uk_tfl_gtfs, &a.uk_tfl_rail) {
        (Some(_), Some(p)) => Some(read_graph(p)?),
        _ => None,
    };
    let mut tfl_router = tfl_graph
        .as_ref()
        .map(|g| osm::Router::new(g).near(TFL_NEAR_M));

    type Built = (
        RegionRec,
        TimetableFile,
        Vec<(ShapeRec, LegInfo, Profile)>,
        build::RegionStats,
    );
    let mut built: Vec<Built> = Vec::new();
    let mut report = String::new();
    let fixed = [
        (&a.ld, "ld"),
        (&a.cercanias, "cercanias"),
        (&a.ouigo, "ouigo"),
        (&a.uk_schedule, "uk"),
        (&a.ni_txc, "ni"),
        (&a.ie_gtfs, "ie"),
        (&a.fr_gtfs, "fr"),
        (&a.lu_gtfs, "lu"),
        (&a.fi_gtfs, "fi"),
        (&a.no_gtfs, "no"),
        (&a.nl_gtfs, "nl"),
        (&a.sk_gtfs, "sk"),
        (&a.ee_gtfs, "ee"),
        (&a.ch_gtfs, "ch"),
        (&a.se_gtfs, "se"),
        (&a.pl_gtfs, "pl"),
        (&a.at_gtfs, "at"),
        (&a.cz_gtfs, "cz"),
        (&a.it_gtfs, "it"),
        (&a.it_lom_gtfs, "it-lom"),
        (&a.dk_gtfs, "dk"),
        (&a.hu_gtfs, "hu"),
        (&a.de_gtfs, "de"),
        (&a.be_gtfs, "be"),
        (&a.au_nsw_gtfs, "au-nsw"),
        (&a.au_vic_gtfs, "au-vic"),
        (&a.nz_wlg_gtfs, "nz-wlg"),
        (&a.nz_akl_gtfs, "nz-akl"),
        (&a.sg_gtfs, "sg"),
        (&a.pt_gtfs, "pt"),
        (&a.pt_lis_gtfs, "pt-lis"),
        (&a.jp_tyo_gtfs, "jp-tyo"),
        (&a.jp_kch_gtfs, "jp-kch"),
        (&a.tw_gtfs, "tw"),
        (&a.uk_tfl_gtfs, "uk-tfl"),
    ];
    // Then Japan's regional lines (--jp-gtfs CODE=ZIP), each its own region.
    let inputs: Vec<(&PathBuf, &str)> = fixed
        .iter()
        .filter_map(|(p, k)| p.as_ref().map(|p| (p, *k)))
        .chain(a.jp_gtfs.iter().map(|(k, p)| (p, k.as_str())))
        .collect();
    for (path, kind) in inputs {
        if matches!(
            kind,
            "fi" | "no"
                | "nl"
                | "sk"
                | "ee"
                | "ch"
                | "se"
                | "pl"
                | "at"
                | "cz"
                | "it"
                | "it-lom"
                | "dk"
                | "hu"
                | "de"
                | "be"
                | "au-nsw"
                | "au-vic"
                | "nz-wlg"
                | "nz-akl"
                | "sg"
                | "pt"
                | "pt-lis"
                | "jp-tyo"
                | "jp-kch"
                | "tw"
                | "uk-tfl"
        ) || nordic::is_jp_regional(kind)
        {
            // M2 (docs/europe/registrations.md): Finland and Norway with GPS,
            // the Netherlands placed by timetable plus delay.
            let mut g = Gtfs::open(path)?;
            let mut feed = load::load(&mut g, &window)?;
            // Already cut to trains (fetch-eu.sh); New South Wales and
            // Victoria keep their metro route types (Sydney Metro, Metro
            // Trains Melbourne) too.
            // Lisbon and Japan keep their metros and trams too.
            if !matches!(
                kind,
                "fi" | "au-nsw"
                    | "au-vic"
                    | "sg"
                    | "pt-lis"
                    | "jp-tyo"
                    | "jp-kch"
                    | "tw"
                    | "uk-tfl"
            ) && !nordic::is_jp_regional(kind)
            {
                build::keep_rail(&mut feed);
            }
            let (st, operator) = match kind {
                "fi" => (nordic::normalise_finland(&mut feed), "VR"),
                "no" => (nordic::normalise_norway(&mut feed), "Entur"),
                "sk" => (nordic::normalise_simple(&mut feed), "ZSSK"),
                "ee" => (nordic::normalise_simple(&mut feed), "Elron"),
                "ch" => (nordic::normalise_swiss(&mut feed), "SBB"),
                "se" => (nordic::normalise_sweden(&mut feed), "Trafiklab"),
                "pl" => (nordic::normalise_simple(&mut feed), "PKP PLK"),
                "at" => (nordic::normalise_simple(&mut feed), "ÖBB"),
                "cz" => (nordic::normalise_simple(&mut feed), "ČD"),
                "it" => (nordic::normalise_simple(&mut feed), "Trenitalia"),
                "it-lom" => (nordic::normalise_italy(&mut feed), "Trenord"),
                "dk" => (nordic::normalise_simple(&mut feed), "DSB"),
                "hu" => (nordic::normalise_hungary(&mut feed), "MÁV"),
                "de" => (nordic::normalise_germany(&mut feed), "DB"),
                "be" => (nordic::normalise_sweden(&mut feed), "SNCB"),
                "au-nsw" => (nordic::normalise_sweden(&mut feed), "TfNSW"),
                "au-vic" => (nordic::normalise_victoria(&mut feed), "PTV"),
                "nz-wlg" => (nordic::normalise_sweden(&mut feed), "Metlink"),
                "nz-akl" => (nordic::normalise_sweden(&mut feed), "AT"),
                "sg" => (nordic::normalise_simple(&mut feed), "SMRT / SBS Transit"),
                "pt" => (nordic::normalise_simple(&mut feed), "CP"),
                "pt-lis" => (nordic::normalise_sweden(&mut feed), "Fertagus / Metro"),
                "jp-tyo" => (nordic::normalise_sweden(&mut feed), "Toei"),
                "jp-kch" => (nordic::normalise_sweden(&mut feed), "Tosaden"),
                "tw" => (nordic::normalise_sweden(&mut feed), "TDX"),
                "uk-tfl" => (nordic::normalise_sweden(&mut feed), "TfL"),
                k if nordic::is_jp_regional(k) => (
                    nordic::normalise_sweden(&mut feed),
                    nordic::JP_REGIONS
                        .iter()
                        .find(|r| r.0 == k)
                        .map_or("", |r| r.2),
                ),
                _ => (nordic::normalise_netherlands(&mut feed), "NS"),
            };
            // M4 countries have no open live data yet: by timetable.
            // Singapore: every train estimated from frequencies (no live
            // positions or delays; its alerts are notices only).
            // Portugal: no live data published (docs/europe/pt.md); Kōchi:
            // Tosaden's timetable only. Tokyo: Toei's GTFS-Realtime. London (TfL):
            // live, TfL's arrivals matched to the timetable (backend-uk).
            let live = !matches!(
                kind,
                "sk" | "ee"
                    | "at"
                    | "it"
                    | "it-lom"
                    | "hu"
                    | "sg"
                    | "pt"
                    | "pt-lis"
                    | "jp-kch"
                    | "tw"
            ) && !nordic::is_jp_regional(kind);
            report.push_str(&format!(
                "- `{}` ({operator}): {} trips in feed, {} in window ({}), {} dropped, {} outside \
                 window, {} too short; {} stop_times rows\n",
                path.display(),
                feed.stats.trips_total,
                feed.trips.len(),
                st.by_product
                    .iter()
                    .map(|(p, n)| format!("{p} {n}"))
                    .collect::<Vec<_>>()
                    .join(", "),
                st.dropped,
                feed.stats.trips_outside_window,
                feed.stats.trips_too_short,
                feed.stats.stop_time_rows
            ));
            if feed.trips.is_empty() {
                return Err(format!("{}: no trains in the window", path.display()).into());
            }
            let regions: BTreeMap<String, Vec<&load::Trip>> = if kind == "fi" {
                nordic::split_finland(&feed)
            } else if kind == "ch" {
                nordic::split_swiss(&feed)
            } else if kind == "pl" {
                nordic::split_poland(&feed)
            } else if kind == "cz" {
                nordic::split_czechia(&feed)
            } else if kind == "it" {
                nordic::split_italy(&feed)
            } else if kind == "hu" {
                nordic::split_hungary(&feed)
            } else if kind == "de" {
                nordic::split_germany(&feed)
            } else {
                std::iter::once((kind.to_owned(), feed.trips.iter().collect())).collect()
            };
            for (code, trips) in regions {
                let r = if code == "uk-tfl" && tfl_router.is_some() {
                    tfl_router.as_mut()
                } else {
                    router.as_mut()
                };
                let (mut tt, legs, rs) = build_timetable(&feed, &trips, &code, header.clone(), r);
                tt.operator = operator.into();
                tt.live = live;
                let rec = RegionRec {
                    name: nordic::region_name(&code).into(),
                    bbox_e5: bbox_e5(&tt),
                    code,
                };
                built.push((rec, tt, legs, rs));
            }
            continue;
        }
        if kind == "fr" {
            // SNCF (docs/europe/fr.md): TGV, OUIGO, Intercités, Lyria and
            // ICE in one national region, TER by area; Paris time (the same
            // as Madrid's); live delays from SNCF's GTFS-RT (backend-eu).
            let mut g = Gtfs::open(path)?;
            let mut feed = load::load(&mut g, &window)?;
            let st = france::normalise(&mut feed);
            report.push_str(&format!(
                "- `{}` (SNCF): {} trips in feed, {} in window ({}), {} coach trips dropped, {} buses \
                 skipped, {} outside window, {} too short; {} stations; {} stop_times rows\n",
                path.display(),
                feed.stats.trips_total,
                feed.trips.len(),
                st.by_product
                    .iter()
                    .map(|(p, n)| format!("{p} {n}"))
                    .collect::<Vec<_>>()
                    .join(", "),
                st.coaches_dropped,
                feed.stats.trips_skipped_bus,
                feed.stats.trips_outside_window,
                feed.stats.trips_too_short,
                st.stations,
                feed.stats.stop_time_rows
            ));
            for (code, trips) in france::split(&feed) {
                let (mut tt, legs, rs) =
                    build_timetable(&feed, &trips, &code, header.clone(), router.as_mut());
                tt.operator = "SNCF".into();
                tt.live = true;
                let rec = RegionRec {
                    name: france::region_name(&code),
                    bbox_e5: bbox_e5(&tt),
                    code,
                };
                built.push((rec, tt, legs, rs));
            }
            continue;
        }
        if kind == "lu" {
            // CFL (docs/europe/west-central.md): Luxembourg's national
            // GTFS, every mode; its trains only, by timetable (no open live
            // data yet).
            let mut g = Gtfs::open(path)?;
            let mut feed = load::load(&mut g, &window)?;
            let kept = build::keep_rail(&mut feed);
            report.push_str(&format!(
                "- `{}` (Luxembourg): {} trips in feed, {} rail trips in window ({} other modes \
                 dropped), {} outside window; {} stop_times rows\n",
                path.display(),
                feed.stats.trips_total,
                feed.trips.len(),
                kept,
                feed.stats.trips_outside_window,
                feed.stats.stop_time_rows
            ));
            if feed.trips.is_empty() {
                return Err("Luxembourg's GTFS has no rail trips in the window".into());
            }
            let trips: Vec<&load::Trip> = feed.trips.iter().collect();
            let (mut tt, legs, rs) =
                build_timetable(&feed, &trips, build::LU, header.clone(), router.as_mut());
            tt.operator = "CFL".into();
            tt.live = false;
            let rec = RegionRec {
                code: build::LU.into(),
                name: "Luxembourg".into(),
                bbox_e5: bbox_e5(&tt),
            };
            built.push((rec, tt, legs, rs));
            continue;
        }
        if kind == "ie" {
            // Iarnród Éireann (docs/europe/ie.md): one region, Dublin time,
            // live delays from the NTA (backend-eu), placed by timetable.
            let mut g = Gtfs::open(path)?;
            let mut feed = load::load(&mut g, &window)?;
            let buses = build::drop_replacement_buses(&mut feed);
            for r in &mut feed.routes {
                r.short_name = build::irish_product(&r.id, &r.short_name).to_owned();
            }
            report.push_str(&format!(
                "- `{}` (Iarnród Éireann): {} trips in feed, {} in window, {} replacement-bus trips \
                 dropped, {} outside window, {} too short; {} stop_times rows\n",
                path.display(),
                feed.stats.trips_total,
                feed.trips.len(),
                buses,
                feed.stats.trips_outside_window,
                feed.stats.trips_too_short,
                feed.stats.stop_time_rows
            ));
            let trips: Vec<&load::Trip> = feed.trips.iter().collect();
            let (mut tt, legs, rs) =
                build_timetable(&feed, &trips, build::IE, header.clone(), router.as_mut());
            tt.operator = "Iarnród Éireann".into();
            tt.live = true;
            let rec = RegionRec {
                code: build::IE.into(),
                name: "Ireland".into(),
                bbox_e5: bbox_e5(&tt),
            };
            built.push((rec, tt, legs, rs));
            continue;
        }
        if kind == "ni" {
            // NI Railways (Translink): by timetable only, like OUIGO (plan 4b).
            let xml = read_txc(path)?;
            let (feed, st) = txc::load(&xml, &window)?;
            report.push_str(&format!(
                "- `{}` (Translink, NI Railways): {} stop points → {} stations; {} journeys,                  {} in window, {} unusable; lines: {}; services run until {}\n",
                path.display(),
                st.stop_points,
                st.stations,
                st.journeys,
                st.in_window,
                st.unusable,
                st.lines.join(", "),
                st.last_day.map_or_else(|| "?".into(), calendar::format_date)
            ));
            // Translink publishes a file per timetable period: warn (GitHub
            // annotation) two weeks before the last day any service runs.
            if let Some(last) = st.last_day
                && last - window.start < 14
            {
                println!(
                    "::warning::NI Railways' timetable ends on {}: Translink's next file isn't out yet",
                    calendar::format_date(last)
                );
                report.push_str("  - ⚠ ends within two weeks: watch for Translink's next file\n");
            }
            // Once it has ended (Dec 2026, until Translink's next file), no
            // region rather than an empty one: the app fails on an empty
            // region's box.
            if feed.trips.is_empty() {
                println!(
                    "::warning::NI Railways has no trains in the window: built without Northern Ireland"
                );
                report.push_str("  - no trains in the window: left out\n");
                continue;
            }
            let trips: Vec<&load::Trip> = feed.trips.iter().collect();
            let (mut tt, legs, rs) =
                build_timetable(&feed, &trips, build::NI, header.clone(), router.as_mut());
            tt.operator = "NI Railways".into();
            tt.live = false;
            let rec = RegionRec {
                code: build::NI.into(),
                name: "Northern Ireland".into(),
                bbox_e5: bbox_e5(&tt),
            };
            built.push((rec, tt, legs, rs));
            continue;
        }
        let commuter = kind == "cercanias";
        if kind == "uk" {
            // Network Rail: one region for Great Britain (plan 3, phase 3b).
            let naptan_path = a.naptan.as_ref().ok_or("--naptan missing")?;
            let naptan = nrsched::read_naptan(
                std::fs::File::open(naptan_path)
                    .map_err(|e| format!("{}: {e}", naptan_path.display()))?,
            )?;
            let file = std::fs::File::open(path).map_err(|e| format!("{}: {e}", path.display()))?;
            let reader: Box<dyn std::io::BufRead> = if path.extension().is_some_and(|x| x == "gz") {
                Box::new(std::io::BufReader::with_capacity(
                    1 << 20,
                    flate2::read::MultiGzDecoder::new(file),
                ))
            } else {
                Box::new(std::io::BufReader::with_capacity(1 << 20, file))
            };
            let corpus = match &a.corpus {
                Some(p) => {
                    let f = std::fs::File::open(p).map_err(|e| format!("{}: {e}", p.display()))?;
                    let r: Box<dyn std::io::Read> = if p.extension().is_some_and(|x| x == "gz") {
                        Box::new(flate2::read::MultiGzDecoder::new(f))
                    } else {
                        Box::new(f)
                    };
                    Some(nrsched::read_corpus(std::io::BufReader::new(r))?)
                }
                None => None,
            };
            let (feed, st) = nrsched::load(reader, &naptan, corpus.as_ref(), &window)?;
            report.push_str(&format!(
                "- `{}` (Network Rail): {} schedules, {} in window, {} passenger trips; {} cancelled \
                 train-days; {} public calls, {} at {} TIPLOCs without NaPTAN coordinates; {} stations \
                 ({} NaPTAN rail stations)\n",
                path.display(),
                st.schedules,
                st.in_window,
                st.passenger_trips,
                st.cancelled_days,
                st.calls,
                st.calls_unplaced,
                st.unplaced_tiplocs,
                st.stations,
                naptan.stations.len()
            ));
            report.push_str(&format!(
                "  - {} calls placed at a sibling TIPLOC (same STANOX in CORPUS), {} by station name. Unplaced, most calls first: {}\n",
                st.calls_via_corpus,
                st.calls_via_name,
                st.top_unplaced
                    .iter()
                    .map(|(t, n, c)| format!("`{t}` {n} ({c})"))
                    .collect::<Vec<_>>()
                    .join(", ")
            ));
            eprintln!("{report}");
            let trips: Vec<&load::Trip> = feed.trips.iter().collect();
            let (mut tt, legs, rs) =
                build_timetable(&feed, &trips, build::UK, header.clone(), router.as_mut());
            tt.operator = "National Rail".into();
            let rec = RegionRec {
                code: build::UK.into(),
                name: "Great Britain".into(),
                bbox_e5: bbox_e5(&tt),
            };
            built.push((rec, tt, legs, rs));
            continue;
        }
        let mut g = Gtfs::open(path)?;
        let mut feed = load::load(&mut g, &window)?;
        if kind == "ouigo" {
            build::normalise_ouigo(&mut feed);
        }
        report.push_str(&format!(
            "- `{}`: {} trips in feed, {} in window, {} outside window, {} buses skipped, \
             {} too short; {} stop_times rows\n",
            path.display(),
            feed.stats.trips_total,
            feed.trips.len(),
            feed.stats.trips_outside_window,
            feed.stats.trips_skipped_bus,
            feed.stats.trips_too_short,
            feed.stats.stop_time_rows
        ));
        let regions = if kind == "ouigo" {
            std::iter::once((build::OUIGO.to_owned(), feed.trips.iter().collect())).collect()
        } else {
            split_regions(&feed, commuter)
        };
        for (code, trips) in regions {
            let (mut tt, legs, st) =
                build_timetable(&feed, &trips, &code, header.clone(), router.as_mut());
            if kind == "ouigo" {
                tt.operator = "OUIGO".into();
                tt.live = false;
            }
            let rec = RegionRec {
                code: code.clone(),
                name: region_name(&code),
                bbox_e5: bbox_e5(&tt),
            };
            built.push((rec, tt, legs, st));
        }
    }
    if let Some(r) = &router {
        report.push_str(&format!(
            "- OpenStreetMap track: {} graph nodes; {} stop pairs routed, {} not routable \
             (drawn straight)\n",
            graph.as_ref().map_or(0, osm::RailGraph::node_count),
            r.stats.pairs_routed,
            r.stats.pairs_failed
        ));
    }
    if let Some(p) = &a.rail_attrs {
        let f = std::fs::File::open(p).map_err(|e| format!("{}: {e}", p.display()))?;
        let attrs = igr::TrackAttrs::from_lines(std::io::BufReader::new(f))?;
        let (mut legs, mut tracks, mut elec, mut single) = (0, 0, 0, 0);
        for b in &mut built {
            for (shape, info, _) in &mut b.2 {
                (info.tracks, info.electrified) = attrs.along(&shape.points());
                legs += 1;
                tracks += usize::from(info.tracks > 0);
                single += usize::from(info.tracks == 1);
                elec += usize::from(info.electrified > 0);
            }
        }
        let note = format!(
            "- IGN network (IGR-RT): {} link segments; of {legs} legs, {tracks} have a track \
             count ({single} single track) and {elec} know their electrification\n",
            attrs.len()
        );
        eprint!("{note}");
        report.push_str(&note);
    }
    for b in &built {
        if b.0.code == LONG_DISTANCE || b.1.operator != "Renfe" || b.3.jumps.is_empty() {
            continue;
        }
        report.push_str(&format!(
            "- ⚠ {}: stops or shape points far apart (bad data?), over {} km:\n",
            b.0.code,
            build::JUMP_M / 1000.0
        ));
        for j in &b.3.jumps {
            report.push_str(&format!("  - {j}\n"));
        }
    }
    if let Some(n) = &heights_note {
        let with: usize = built.iter().map(|b| b.3.legs_with_profile).sum();
        report.push_str(&format!(
            "- Heights: {n}; {with} legs have a height profile\n"
        ));
    }
    // AV/LD/MD first, then núcleos by code.
    built.sort_by(|a, b| {
        (a.0.code != LONG_DISTANCE, &a.0.code).cmp(&(b.0.code != LONG_DISTANCE, &b.0.code))
    });

    let pairs: Vec<(RegionRec, &TimetableFile)> =
        built.iter().map(|(r, t, _, _)| (r.clone(), t)).collect();
    let stations = build_stations(&pairs, header);
    // The world view's figures for this country (tools/world/build.mjs).
    let world = summary::summarise(
        &pairs.iter().map(|(_, t)| *t).collect::<Vec<_>>(),
        stations.stations.len(),
        format_date(window.start),
        usize::from(window.days),
    );
    std::fs::write(a.out.join("summary.json"), serde_json::to_string(&world)?)?;
    let st_bytes = encode(&stations)?;
    let st_file = write_hashed(&a.out, "stations", &st_bytes, a.gzip)?;

    let mut regions = Vec::new();
    for (rec, tt, legs, stats) in built {
        let bytes = encode(&tt)?;
        let file = write_hashed(&a.out, &format!("tt-{}", rec.code), &bytes, a.gzip)?;
        let geometry = if legs.is_empty() {
            None
        } else {
            let (mut shapes, mut info, mut profiles) = (Vec::new(), Vec::new(), Vec::new());
            for (s, i, p) in legs {
                shapes.push(s);
                info.push(i);
                profiles.push(p);
            }
            let g = GeometryFile {
                header: tt.header.clone(),
                region: rec.code.clone(),
                legs: shapes,
                info,
                profiles,
            };
            let gb = encode(&g)?;
            Some(FileEntry {
                file: write_hashed(&a.out, &format!("geo-{}", rec.code), &gb, a.gzip)?,
                bytes: gb.len(),
            })
        };
        let b = rec.bbox_e5;
        // The last day any of its trains runs in the window.
        let last = tt
            .trips
            .iter()
            .map(|t| 63 - t.days.leading_zeros() as i64)
            .max()
            .filter(|&n| n >= 0);
        let until = last.map(|n| format_date(window.start + n));
        regions.push(RegionEntry {
            until,
            operator: tt.operator.clone(),
            live: tt.live,
            tz: build::region_tz(&rec.code),
            code: rec.code,
            name: rec.name,
            bbox: [from_e5(b[0]), from_e5(b[1]), from_e5(b[2]), from_e5(b[3])],
            file,
            bytes: bytes.len(),
            geometry,
            stats,
        });
    }

    let network = match &graph {
        Some(g) => {
            let sections = g.sections(railnet::NET_SIMPLIFY_M);
            let (shapes, info): (Vec<ShapeRec>, Vec<SectionInfo>) = sections
                .iter()
                .map(|s| {
                    (
                        ShapeRec::encode(String::new(), &s.pts),
                        SectionInfo {
                            kind: s.kind.code(),
                            mixed: s.mixed,
                            disused: s.disused,
                            gauge_mm: s.gauge_mm,
                            max_kmh: s.max_kmh,
                        },
                    )
                })
                .unzip();
            let nf = NetworkFile {
                header: window_header(&window, generated_at),
                sections: shapes,
                info,
            };
            let nb = encode(&nf)?;
            let km = |k: railnet::Kind| -> f64 {
                sections
                    .iter()
                    .filter(|s| s.kind == k)
                    .map(|s| trainradar_proto::geo::Polyline::new(s.pts.clone()).length_m())
                    .sum::<f64>()
                    / 1000.0
            };
            net_report.push_str(&format!(
                "- Network: {} sections, {:.0} km AV, {:.0} km conventional, {:.0} km metre gauge \
                 (each track counted), {} points\n",
                sections.len(),
                km(railnet::Kind::Av),
                km(railnet::Kind::Conv),
                km(railnet::Kind::Metric),
                sections.iter().map(|s| s.pts.len()).sum::<usize>()
            ));
            if let Some(p) = &a.network_geojson {
                let empty = (Vec::new(), railnet::AnchorReport::default());
                let (st, r) = anchored.as_ref().unwrap_or(&empty);
                std::fs::write(p, railnet::debug_geojson(&sections, st, r, g))?;
            }
            Some(FileEntry {
                file: write_hashed(&a.out, "rail", &nb, a.gzip)?,
                bytes: nb.len(),
            })
        }
        None => None,
    };
    report.push_str(&net_report);

    build::fill_empty_boxes(&mut regions);

    let manifest = Manifest {
        format: trainradar_proto::FORMAT_VERSION,
        generated_at,
        window_start: format_date(window.start),
        window_days: window.days,
        sources: match &a.sources {
            Some(p) => read_sources(p)?,
            None => vec![],
        },
        stations: FileEntry {
            file: st_file,
            bytes: st_bytes.len(),
        },
        regions,
        network,
        attribution: if a.ie_gtfs.is_some() {
            build::ATTRIBUTION_IE
        } else if a.fr_gtfs.is_some() {
            france::ATTRIBUTION_FR
        } else if a.lu_gtfs.is_some() {
            build::ATTRIBUTION_LU
        } else if a.fi_gtfs.is_some() {
            nordic::ATTRIBUTION_FI
        } else if a.no_gtfs.is_some() {
            nordic::ATTRIBUTION_NO
        } else if a.nl_gtfs.is_some() {
            nordic::ATTRIBUTION_NL
        } else if a.sk_gtfs.is_some() {
            nordic::ATTRIBUTION_SK
        } else if a.ee_gtfs.is_some() {
            nordic::ATTRIBUTION_EE
        } else if a.ch_gtfs.is_some() {
            nordic::ATTRIBUTION_CH
        } else if a.se_gtfs.is_some() {
            nordic::ATTRIBUTION_SE
        } else if a.pl_gtfs.is_some() {
            nordic::ATTRIBUTION_PL
        } else if a.at_gtfs.is_some() {
            nordic::ATTRIBUTION_AT
        } else if a.cz_gtfs.is_some() {
            nordic::ATTRIBUTION_CZ
        } else if a.it_gtfs.is_some() || a.it_lom_gtfs.is_some() {
            nordic::ATTRIBUTION_IT
        } else if a.dk_gtfs.is_some() {
            nordic::ATTRIBUTION_DK
        } else if a.hu_gtfs.is_some() {
            nordic::ATTRIBUTION_HU
        } else if a.de_gtfs.is_some() {
            nordic::ATTRIBUTION_DE
        } else if a.be_gtfs.is_some() {
            nordic::ATTRIBUTION_BE
        } else if a.au_nsw_gtfs.is_some() && a.au_vic_gtfs.is_some() {
            nordic::ATTRIBUTION_AU
        } else if a.au_nsw_gtfs.is_some() {
            nordic::ATTRIBUTION_AU_NSW
        } else if a.au_vic_gtfs.is_some() {
            nordic::ATTRIBUTION_AU_VIC
        } else if a.nz_wlg_gtfs.is_some() && a.nz_akl_gtfs.is_some() {
            nordic::ATTRIBUTION_NZ
        } else if a.nz_wlg_gtfs.is_some() {
            nordic::ATTRIBUTION_NZ_WLG
        } else if a.nz_akl_gtfs.is_some() {
            nordic::ATTRIBUTION_NZ_AKL
        } else if a.sg_gtfs.is_some() {
            nordic::ATTRIBUTION_SG
        } else if a.pt_gtfs.is_some() || a.pt_lis_gtfs.is_some() {
            nordic::ATTRIBUTION_PT
        } else if a.jp_tyo_gtfs.is_some() || a.jp_kch_gtfs.is_some() || !a.jp_gtfs.is_empty() {
            nordic::ATTRIBUTION_JP
        } else if a.tw_gtfs.is_some() {
            nordic::ATTRIBUTION_TW
        } else {
            ATTRIBUTION
        },
    };
    std::fs::write(
        a.out.join("manifest.json"),
        serde_json::to_string_pretty(&manifest)?,
    )?;

    let md = size_report(&manifest, stations.stations.len(), &report);
    print!("{md}");
    if let Some(p) = &a.report {
        std::fs::write(p, &md)?;
    }
    Ok(())
}

fn size_report(m: &Manifest, n_stations: usize, load_report: &str) -> String {
    let kb = |b: usize| format!("{:.1} KB", b as f64 / 1024.0);
    let mut s = String::new();
    s.push_str(&format!(
        "### Refdata build\n\nWindow: {} + {} days. Format v{}.\n\n{load_report}\n",
        m.window_start, m.window_days, m.format
    ));
    s.push_str("| File | Region | Raw | Trips | Patterns | Stops | Shapes | GTFS shape / OSM / straight | Shape pts in → out |\n");
    s.push_str("|---|---|---:|---:|---:|---:|---:|---:|---:|\n");
    s.push_str(&format!(
        "| `{}` | all stations ({n_stations}) + index | {} | | | | | | |\n",
        m.stations.file,
        kb(m.stations.bytes)
    ));
    let mut total = m.stations.bytes;
    for r in &m.regions {
        total += r.bytes + r.geometry.as_ref().map_or(0, |g| g.bytes);
        let st = &r.stats;
        s.push_str(&format!(
            "| `{}` | {} ({}) | {} | {} | {} | {} | {} | {} / {} / {} | {} → {} |\n",
            r.file,
            r.name,
            r.code,
            kb(r.bytes),
            st.trips,
            st.patterns,
            st.stops,
            st.shapes,
            st.patterns_on_shape,
            st.patterns_on_osm,
            st.patterns_straight,
            st.shape_points_in,
            st.shape_points_out
        ));
        if let Some(g) = &r.geometry {
            s.push_str(&format!(
                "| `{}` | {} track (OpenStreetMap) | {} | | | | | | |\n",
                g.file,
                r.code,
                kb(g.bytes)
            ));
        }
    }
    s.push_str(&format!("\nTotal raw: {}\n", kb(total)));
    s
}

/// A TfL station's platforms are within this of its position (metres).
const TFL_NEAR_M: f64 = 200.0;
/// The same for National Rail's stations: the Elizabeth line's platforms at
/// Liverpool Street are some 250 m from the main-line station's point.
const UK_NEAR_M: f64 = 300.0;

fn read_graph(p: &Path) -> Result<osm::RailGraph> {
    let f = std::fs::File::open(p).map_err(|e| format!("{}: {e}", p.display()))?;
    let g = osm::RailGraph::from_geojsonseq(std::io::BufReader::new(f))?;
    eprintln!("rail graph: {} nodes", g.node_count());
    Ok(g)
}

/// `--name value` pairs for the small subcommands.
fn flags<'a>(args: &'a [String], names: &[&str]) -> Result<Vec<&'a str>> {
    let mut out = vec![None; names.len()];
    for pair in args.chunks(2) {
        let i = names
            .iter()
            .position(|n| *n == pair[0])
            .ok_or_else(|| format!("unknown option {}", pair[0]))?;
        out[i] = Some(pair.get(1).ok_or("missing value")?.as_str());
    }
    out.into_iter()
        .zip(names)
        .map(|(v, n)| v.ok_or_else(|| format!("missing {n}").into()))
        .collect()
}

fn dem_tiles(args: &[String]) -> Result<()> {
    let f = flags(args, &["--rail"])?;
    let g = read_graph(Path::new(f[0]))?;
    for (lat, lon) in dem::tiles_for(g.nodes().iter().copied()) {
        let name = dem::tile_name(lat, lon);
        println!("{}/{name}/{name}.tif", dem::BASE_URL);
    }
    Ok(())
}

fn dem_sample(args: &[String]) -> Result<()> {
    let f = flags(args, &["--rail", "--dem", "--out"])?;
    let g = read_graph(Path::new(f[0]))?;
    let (done, missing) = dem::sample(g.nodes(), Path::new(f[1]), Path::new(f[2]))?;
    eprintln!("heights: {done} nodes, {missing} without a tile or with no data");
    Ok(())
}

/// `validate-net`: check the track network against real pairs of stops.
fn validate_net(args: &[String]) -> Result<()> {
    use std::collections::{BTreeMap, HashMap};
    let (mut rail, mut stations, mut ld, mut date, mut report, mut csv) =
        (None, None, None, None, None, None);
    let mut pair_files = Vec::new();
    for pair in args.chunks(2) {
        let v = pair.get(1).ok_or("missing value")?.clone();
        match pair[0].as_str() {
            "--rail" => rail = Some(v),
            "--stations" => stations = Some(v),
            "--pairs" => pair_files.push(v),
            "--ld" => ld = Some(v),
            "--date" => date = Some(v),
            "--report" => report = Some(v),
            "--csv" => csv = Some(v),
            other => return Err(format!("unknown option {other}").into()),
        }
    }
    let mut g = read_graph(Path::new(&rail.ok_or("missing --rail")?))?;
    let st = railnet::read_stations(&std::fs::read_to_string(
        stations.ok_or("missing --stations")?,
    )?)?;
    let anchors = g.anchor_stations(&st);
    let mut names: HashMap<String, String> = st
        .iter()
        .map(|s| (s.code.clone(), s.name.clone()))
        .collect();
    let mut pairs = BTreeMap::new();
    for p in &pair_files {
        netcheck::read_pairs(&std::fs::read_to_string(p)?, &mut pairs);
    }
    let mut extra = HashMap::new();
    if let Some(z) = ld {
        let today = match &date {
            Some(d) => parse_date(d).ok_or("bad --date")?,
            None => (now_unix() + 3600).div_euclid(86_400),
        };
        let window = Window {
            start: today - 1,
            days: 8,
        };
        let feed = load::load(&mut Gtfs::open(Path::new(&z))?, &window)?;
        for s in &feed.stops {
            extra.insert(s.id.clone(), s.coord);
            names.entry(s.id.clone()).or_insert_with(|| s.name.clone());
        }
        for t in &feed.trips {
            for w in t.stop_times.windows(2) {
                let (a, b) = (&feed.stops[w[0].0].id, &feed.stops[w[1].0].id);
                if a == b {
                    continue;
                }
                let s = pairs.entry(netcheck::key(a, b)).or_default();
                s.timetable = true;
                if s.trains.len() < 5
                    && !t.short_name.is_empty()
                    && !s.trains.contains(&t.short_name)
                {
                    s.trains.push(t.short_name.clone());
                }
            }
        }
    }
    let checked = netcheck::check(&g, &st, &extra, &pairs);
    let md = netcheck::markdown(&checked, &names);
    let md = md.replacen(
        "\n\n| Pairs",
        &format!(
            "\n\n{}{}\n| Pairs",
            network_note(&g),
            anchors.markdown(st.len())
        ),
        1,
    );
    let summary_end = md.find("## Failing").unwrap_or(md.len());
    print!("{}", &md[..summary_end]);
    if let Some(p) = report {
        std::fs::write(p, &md)?;
    }
    if let Some(p) = csv {
        std::fs::write(p, netcheck::csv(&checked, &names))?;
    }
    Ok(())
}

fn main() -> ExitCode {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let result = match args.first().map(String::as_str) {
        Some("validate-net") => validate_net(&args[1..]),
        Some("inspect") if args.len() > 1 => args[1..]
            .iter()
            .try_for_each(|p| inspect::run(&PathBuf::from(p))),
        Some("verify") if args.len() == 2 => verify::run(Path::new(&args[1])),
        Some("dem-tiles") => dem_tiles(&args[1..]),
        Some("dem-sample") => dem_sample(&args[1..]),
        Some("build") => match parse_build_args(&args[1..]) {
            Ok(a) => run_build(a),
            Err(e) => {
                eprintln!("error: {e}\n\n{USAGE}");
                return ExitCode::from(2);
            }
        },
        _ => {
            eprint!("{USAGE}");
            return ExitCode::from(2);
        }
    };
    match result {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("error: {e}");
            ExitCode::FAILURE
        }
    }
}

/// Translink's TransXChange: the .xml inside the .zip (or a bare .xml),
/// decoded from windows-1252.
fn read_txc(path: &std::path::Path) -> std::result::Result<String, String> {
    let bytes = std::fs::read(path).map_err(|e| format!("{}: {e}", path.display()))?;
    if !bytes.starts_with(b"PK") {
        return Ok(txc::decode_cp1252(&bytes));
    }
    let mut z = zip::ZipArchive::new(std::io::Cursor::new(bytes))
        .map_err(|e| format!("{}: {e}", path.display()))?;
    for i in 0..z.len() {
        let mut f = z.by_index(i).map_err(|e| e.to_string())?;
        if f.name()
            .map_err(|e| e.to_string())?
            .to_ascii_lowercase()
            .ends_with(".xml")
        {
            let mut buf = Vec::new();
            std::io::Read::read_to_end(&mut f, &mut buf).map_err(|e| e.to_string())?;
            return Ok(txc::decode_cp1252(&buf));
        }
    }
    Err(format!("{}: no .xml inside", path.display()))
}
