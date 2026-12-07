#!/usr/bin/env bash
# Builds Great Britain's places index (tools/uk/places.py) into ./places-out:
# downloads Code-Point Open (Ordnance Survey, OGL) and Geofabrik's extract of
# OpenStreetMap for Great Britain (ODbL), keeps the named places, streets and
# points of interest, and writes the lists and their index. No secrets.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
work="${1:-places-work}"
out="${2:-places-out}"
mkdir -p "$work" "$out"

curl -fsSL --retry 5 --retry-all-errors --retry-delay 30 -o "$work/codepo_gb.zip" \
  "https://api.os.uk/downloads/v1/products/CodePointOpen/downloads?area=GB&format=CSV&redirect"
echo "Code-Point Open: $(du -h "$work/codepo_gb.zip" | cut -f1)"

# (Geofabrik refuses connections for minutes at a time: a longer wait between tries.)
curl -fsSL --retry 8 --retry-all-errors --retry-delay 90 -o "$work/gb.osm.pbf" \
  https://download.geofabrik.de/europe/great-britain-latest.osm.pbf
echo "OpenStreetMap, Great Britain: $(du -h "$work/gb.osm.pbf" | cut -f1)"
command -v osmium >/dev/null || { sudo apt-get update -q && sudo apt-get install -y -q osmium-tool; }

# Named things only: settlements, the roads people live and travel on, and
# the kinds of place a journey is planned to (places.py POI).
osmium tags-filter --overwrite -o "$work/kinds.osm.pbf" "$work/gb.osm.pbf" \
  n/place=city,town,village,suburb,hamlet,neighbourhood,quarter,borough,island \
  w/highway=residential,unclassified,tertiary,secondary,primary,trunk,living_street,pedestrian,road \
  nwr/amenity=hospital,university,college,theatre,library,townhall,courthouse,ferry_terminal \
  nwr/tourism=attraction,museum,gallery,zoo,theme_park \
  nwr/leisure=stadium,park,sports_centre,nature_reserve \
  nwr/aeroway=aerodrome,terminal nwr/shop=mall nwr/historic=castle,monument
rm -f "$work/gb.osm.pbf"
osmium tags-filter --overwrite -o "$work/named.osm.pbf" "$work/kinds.osm.pbf" nwr/name
rm -f "$work/kinds.osm.pbf"
osmium export --overwrite -f geojsonseq -o "$work/names.geojsonseq" "$work/named.osm.pbf"
rm -f "$work/named.osm.pbf"
echo "Named features: $(wc -l < "$work/names.geojsonseq") ($(du -h "$work/names.geojsonseq" | cut -f1))"

python3 -I "$here/places.py" "$out" --codepoint "$work/codepo_gb.zip" --osm "$work/names.geojsonseq"
