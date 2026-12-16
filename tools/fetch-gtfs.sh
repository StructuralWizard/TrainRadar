#!/usr/bin/env bash
# Download Renfe static data into ./gtfs (gitignored). URLs are the ones
# approved in docs/data-sources.md. Writes gtfs/sources.tsv (name, url, ETag,
# Last-Modified) for the manifest and for change detection.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p gtfs
: >gtfs/sources.tsv
fetch() {
  local name=$1 url=$2 out=$3
  curl -fsSL --retry 4 --retry-delay 5 -D "gtfs/$out.headers" -o "gtfs/$out" "$url"
  local etag lm
  etag=$(grep -i '^etag:' "gtfs/$out.headers" | tail -1 | cut -d' ' -f2- | tr -d '\r"' || true)
  lm=$(grep -i '^last-modified:' "gtfs/$out.headers" | tail -1 | cut -d' ' -f2- | tr -d '\r' || true)
  printf '%s\t%s\t%s\t%s\n' "$name" "$url" "$etag" "$lm" >>gtfs/sources.tsv
  printf -- '- %s: %s bytes, ETag %s, Last-Modified %s\n' "$name" "$(wc -c <"gtfs/$out")" "$etag" "$lm"
}
fetch "Renfe AV/LD/MD GTFS" https://ssl.renfe.com/gtransit/Fichero_AV_LD/google_transit.zip ld.zip
fetch "Renfe Cercanías GTFS" https://ssl.renfe.com/ftransit/Fichero_CER_FOMENTO/fomento_transit.zip cercanias.zip
# Station points of Renfe's long-distance live map: the track network anchors
# each one onto the right kind of track (AV, Iberian or metre gauge).
fetch "Renfe estaciones (visor LD)" https://tiempo-real.largorecorrido.renfe.com/data/estaciones.geojson estaciones.geojson

# OUIGO publishes only its timetable, on the National Access Point (NAP,
# MITRAMS). Needs a free NAP API key in $NAP_API_KEY; skipped without it.
# Licence: https://nap.transportes.gob.es/licencia-datos ("Powered by MITRAMS").
if [ -n "${NAP_API_KEY:-}" ]; then
  nap=https://nap.transportes.gob.es/api
  if curl -fsSL --retry 3 -H "ApiKey: $NAP_API_KEY" -o gtfs/ouigo.zip "$nap/Fichero/download/1766"; then
    updated=$(curl -fsSL --retry 3 -H "ApiKey: $NAP_API_KEY" -H "Accept: application/json" "$nap/Fichero/1515" \
      | python3 -c "import json,sys;d=json.load(sys.stdin);print(next((f.get('fechaActualizacion') or '' for f in d.get('ficherosDto',[]) if f.get('ficheroId')==1766),''))" || true)
    printf '%s\t%s\t%s\t%s\n' "OUIGO GTFS (NAP, Powered by MITRAMS)" \
      "https://nap.transportes.gob.es/ConjuntoDato/Detail/1515" "" "$updated" >>gtfs/sources.tsv
    printf -- '- OUIGO (NAP): %s bytes, updated %s\n' "$(wc -c <gtfs/ouigo.zip)" "$updated"
    # The download is pinned to file 1766 (the one approved, valid to 12 Dec
    # 2026). If OUIGO uploads a new timetable as another file of dataset 1515,
    # say so in the build summary so the pinned id gets reviewed.
    curl -fsSL --retry 3 -H "ApiKey: $NAP_API_KEY" -H "Accept: application/json" "$nap/Fichero/1515" \
      | python3 -c "
import json, sys
files = [f for f in json.load(sys.stdin).get('ficherosDto', []) if f.get('ficheroId') != 1766]
for f in files:
    print('  - warning: OUIGO dataset 1515 also has file %s (%s), updated %s; the build uses 1766'
          % (f.get('ficheroId'), f.get('nombre') or '?', f.get('fechaActualizacion') or '?'))
" || true
    # File 1766 ended on 12 Dec 2026 and nothing newer came: built from it,
    # OUIGO is an empty region (no trains, an empty box, Dec 2026), so once
    # its last day has passed Spain is built without it, as when the
    # download fails.
    last=$(python3 -I -c '
import csv, io, sys, zipfile
z = zipfile.ZipFile(sys.argv[1])
days = []
for name, col in (("calendar.txt", "end_date"), ("calendar_dates.txt", "date")):
    if name in z.namelist():
        for d in csv.DictReader(io.TextIOWrapper(z.open(name), "utf-8-sig")):
            if name == "calendar.txt" or d.get("exception_type", "").strip() == "1":
                days.append(d[col].strip())
print(max(days, default=""))' gtfs/ouigo.zip || true)
    if [ -z "$last" ] || [ "$last" -lt "$(TZ=Europe/Madrid date +%Y%m%d)" ]; then
      echo "  - warning: OUIGO's timetable ends on ${last:-no day}: building without it"
      rm -f gtfs/ouigo.zip
      grep -v '^OUIGO GTFS' gtfs/sources.tsv >gtfs/sources.tsv.new || true
      mv gtfs/sources.tsv.new gtfs/sources.tsv
    fi
  else
    echo "- OUIGO (NAP): download failed, building without it"
    rm -f gtfs/ouigo.zip
  fi
else
  echo "- OUIGO (NAP): no NAP_API_KEY, skipped"
fi
