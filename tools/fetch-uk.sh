#!/usr/bin/env bash
# Download the UK sources for the reference data (plan 3, phase 3b) into
# gtfs/uk/ (gitignored):
#   schedule.json.gz  Network Rail SCHEDULE, full daily extract (needs the
#                     login: NETWORK_RAIL_USERNAME / NETWORK_RAIL_PASSWORD)
#   corpus.json.gz    Network Rail CORPUS (location codes; same login)
#   naptan.csv        NaPTAN stops (public; rail stations give coordinates)
#   ni-txc.zip        NI Railways' timetable, TransXChange (Translink on
#                     OpenDataNI; public; plan 4), found through the CKAN API
#   rail.geojsonseq   OpenStreetMap track in the United Kingdom (Great
#                     Britain and Northern Ireland) (needs osmium-tool; skipped with --no-osm)
#   tfl-rail.geojsonseq  the same around London with the Underground, DLR and
#                     tram track, for TfL's trains (refdata-build --uk-tfl-rail)
# Network Rail, NaPTAN and Translink data: Open Government Licence v3.0.
# OSM: ODbL 1.0.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p gtfs/uk
osm=1
[ "${1:-}" = "--no-osm" ] && osm=0

: "${NETWORK_RAIL_USERNAME:?set NETWORK_RAIL_USERNAME (a secret)}"
: "${NETWORK_RAIL_PASSWORD:?set NETWORK_RAIL_PASSWORD (a secret)}"

start=$SECONDS
# The login goes to curl on stdin (--config -), never on the command line or
# in a URL. Network Rail answers with a redirect to a signed download URL;
# curl doesn't send the login to the other host.
esc() { local s=${1//\\/\\\\}; printf '%s' "${s//\"/\\\"}"; } # for curl's config syntax
printf 'user = "%s:%s"\n' "$(esc "$NETWORK_RAIL_USERNAME")" "$(esc "$NETWORK_RAIL_PASSWORD")" |
  curl -fsSL --retry 4 --retry-delay 15 --config - -o gtfs/uk/schedule.json.gz.part \
    "https://publicdatafeeds.networkrail.co.uk/ntrod/CifFileAuthenticate?type=CIF_ALL_FULL_DAILY&day=toc-full"
mv gtfs/uk/schedule.json.gz.part gtfs/uk/schedule.json.gz
echo "schedule.json.gz: $(du -h gtfs/uk/schedule.json.gz | cut -f1) in $((SECONDS - start)) s"

# CORPUS: the TIPLOCs of each STANOX, to place calls at a station's other TIPLOCs.
printf 'user = "%s:%s"\n' "$(esc "$NETWORK_RAIL_USERNAME")" "$(esc "$NETWORK_RAIL_PASSWORD")" |
  curl -fsSL --retry 4 --retry-delay 15 --config - -o gtfs/uk/corpus.json.gz.part \
    "https://publicdatafeeds.networkrail.co.uk/ntrod/SupportingFileAuthenticate?type=CORPUS"
mv gtfs/uk/corpus.json.gz.part gtfs/uk/corpus.json.gz
echo "corpus.json.gz: $(du -h gtfs/uk/corpus.json.gz | cut -f1)"

start=$SECONDS
curl -fsSL --retry 4 --retry-delay 15 -o gtfs/uk/naptan.csv.part \
  "https://naptan.api.dft.gov.uk/v1/access-nodes?dataFormat=csv"
mv gtfs/uk/naptan.csv.part gtfs/uk/naptan.csv
echo "naptan.csv: $(du -h gtfs/uk/naptan.csv | cut -f1), $(grep -c ',RLY,' gtfs/uk/naptan.csv || true) rail rows, in $((SECONDS - start)) s"

# NI Railways (Translink): the dataset's ZIP resource, wherever it now lives.
# Optional: without it the UK has no Northern Ireland, nothing else changes.
# OpenDataNI refuses curl's default user agent on some hosts, so name ours.
ua="TrainRadar refdata (https://www.mytrainradar.com)"
ni_url=""
for ckan in https://admin.opendatani.gov.uk https://www.opendatani.gov.uk; do
  ni_url=$(curl -fsSL --retry 3 -A "$ua" "$ckan/api/3/action/package_show?id=nir20160126v2" |
    jq -r '[.result.resources[] | select((.format | ascii_upcase) == "ZIP")][0].url // empty' || true)
  [ -n "$ni_url" ] && break
  echo "ni-txc.zip: no answer from $ckan"
done
if [ -n "$ni_url" ] && curl -fsSL --retry 3 -A "$ua" -o gtfs/uk/ni-txc.zip.part "$ni_url"; then
  mv gtfs/uk/ni-txc.zip.part gtfs/uk/ni-txc.zip
  echo "ni-txc.zip: $(du -h gtfs/uk/ni-txc.zip | cut -f1)"
else
  rm -f gtfs/uk/ni-txc.zip.part
  echo "ni-txc.zip: not available (no Northern Ireland this time)"
fi

if [ "$osm" = 1 ] && { [ ! -s gtfs/uk/rail.geojsonseq ] || [ ! -s gtfs/uk/tfl-rail.geojsonseq ]; }; then
  start=$SECONDS
  parts=()
  # One extract for Great Britain and Northern Ireland. (Since November 2026
  # Geofabrik's England, Scotland and Wales links redirect to a 404.)
  for region in united-kingdom; do
    out="gtfs/uk/$region.osm.pbf"
    url="https://download.geofabrik.de/europe/$region-latest.osm.pbf"
    if ! curl -fsSL --retry 6 --retry-delay 20 --retry-all-errors --speed-limit 100000 --speed-time 60 -o "$out" "$url"; then
      rm -f "$out"
      # Geofabrik out of reach: with last week's track (from the cache) the
      # UK is still built, only without London's own track for TfL's trains.
      if [ -s gtfs/uk/rail.geojsonseq ]; then
        echo "OSM: $url failed: using the track downloaded before$([ -s gtfs/uk/tfl-rail.geojsonseq ] || echo ', without London'"'"'s Underground track')" >&2
        exit 0
      fi
      echo "OSM: $url failed" >&2
      exit 1
    fi
    osmium tags-filter --overwrite -o "gtfs/uk/$region-rail.osm.pbf" "$out" w/railway=rail,narrow_gauge,disused
    # London's track with the Underground, the DLR and the trams
    # (railway=subway, light_rail, tram), for TfL's trains only
    # (refdata-build --uk-tfl-rail): Amersham to Upminster, Epping to Croydon.
    osmium tags-filter --overwrite -o gtfs/uk/tfl-all.osm.pbf "$out" w/railway=rail,narrow_gauge,subway,light_rail,tram
    osmium extract --overwrite -b -0.75,51.25,0.45,51.80 -o gtfs/uk/tfl-rail.osm.pbf gtfs/uk/tfl-all.osm.pbf
    osmium export --overwrite -f geojsonseq --geometry-types=linestring \
      -o gtfs/uk/tfl-rail.geojsonseq.part gtfs/uk/tfl-rail.osm.pbf
    mv gtfs/uk/tfl-rail.geojsonseq.part gtfs/uk/tfl-rail.geojsonseq
    rm -f gtfs/uk/tfl-all.osm.pbf gtfs/uk/tfl-rail.osm.pbf
    echo "tfl-rail.geojsonseq: $(wc -l <gtfs/uk/tfl-rail.geojsonseq) ways in London, $(du -h gtfs/uk/tfl-rail.geojsonseq | cut -f1)"
    rm "$out"
    parts+=("gtfs/uk/$region-rail.osm.pbf")
  done
  osmium merge --overwrite -o gtfs/uk/rail.osm.pbf "${parts[@]}"
  osmium export --overwrite -f geojsonseq --geometry-types=linestring \
    -o gtfs/uk/rail.geojsonseq.part gtfs/uk/rail.osm.pbf
  mv gtfs/uk/rail.geojsonseq.part gtfs/uk/rail.geojsonseq
  echo "rail.geojsonseq: $(wc -l <gtfs/uk/rail.geojsonseq) ways, $(du -h gtfs/uk/rail.geojsonseq | cut -f1), in $((SECONDS - start)) s"
fi
