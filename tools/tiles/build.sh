#!/usr/bin/env bash
# Builds TrainRadar's own map tiles of Great Britain (docs/uk-multimodal/
# PLAN.md, M6) into ./tiles-out: vector tiles from OpenStreetMap by
# Planetiler (its OpenMapTiles profile, the schema the app's map style
# already reads), cut into an overview and regions by tools/tiles/pmtiles.py.
# Sources Planetiler downloads: Geofabrik's extract of OpenStreetMap for
# Great Britain (ODbL), OpenStreetMap's water polygons and lake centre
# lines (ODbL), and Natural Earth for the lowest zooms (public domain).
# No secrets. Needs Java 21 and about 30 GB of disk in the work folder.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
work="${1:-tiles-work}"
out="${2:-tiles-out}"
PLANETILER_VERSION="${PLANETILER_VERSION:-0.11.1}"
# The jar's SHA-256: set once read from a first run's log (below).
PLANETILER_SHA256="${PLANETILER_SHA256:-}"
mkdir -p "$work" "$out"
out="$(cd "$out" && pwd)"

jar="$work/planetiler-$PLANETILER_VERSION.jar"
[ -s "$jar" ] || curl -fsSL --retry 5 --retry-all-errors --retry-delay 30 -o "$jar" \
  "https://github.com/onthegomap/planetiler/releases/download/v$PLANETILER_VERSION/planetiler.jar"
got="$(sha256sum "$jar" | cut -d' ' -f1)"
echo "Planetiler $PLANETILER_VERSION: sha256 $got"
if [ -n "$PLANETILER_SHA256" ]; then
  [ "$got" = "$PLANETILER_SHA256" ] || { echo "Planetiler's jar isn't the one expected"; exit 1; }
else
  echo "(not pinned yet: nothing built from this jar may be published)"
fi

# Names in English, Welsh and Gaelic only (the others make the tiles bigger).
start=$(date +%s)
(cd "$work" && java "-Xmx${TILES_HEAP:-6g}" -jar "planetiler-$PLANETILER_VERSION.jar" \
  --download --area=great-britain --output=gb.pmtiles --force \
  --maxzoom=14 --languages=en,cy,gd --nodemap-type=sparsearray --storage=mmap)
echo "Planetiler: $(( ($(date +%s) - start) / 60 )) min; Great Britain: $(du -h "$work/gb.pmtiles" | cut -f1)"
rm -rf "$work/data/tmp"

python3 -I "$here/pmtiles.py" info "$work/gb.pmtiles"
start=$(date +%s)
python3 -I "$here/pmtiles.py" regions "$work/gb.pmtiles" "$out" "$here/regions.json"
echo "Regions: $(( $(date +%s) - start )) s; in all $(du -sh "$out" | cut -f1)"
