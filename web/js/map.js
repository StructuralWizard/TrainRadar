// MapLibre map with the train and station layers.
import * as maplibregl from "../vendor/maplibre/maplibre-gl.mjs";

export const COLORS = ["#15803d", "#b45309", "#b91c1c", "#64748b"]; // on time, 5–14, 15+, no data (the design tokens)
export const SCHEDULED_COLOR = "#7c3aed"; // timetable-only trains (OUIGO)
export const STRIDE = 6; // engine.positions(): lon, lat, class, bearing, fix age, flags
export const FLAG = { stopped: 1, likely: 2, scheduled: 4, commuter: 8, highSpeed: 16, medium: 32 };
/** Track colour per kind of train using it. */
// Colour per kind of service, shared by track, train rings and the legend:
// high speed purple, conventional (long and medium distance) dark teal.
// Cercanías lines keep their official colours.
export const SERVICE_COLORS = { av: "#6d28d9", conv: "#0f766e", cer: "#dc2626" };
export const TRACK_COLORS = { av: SERVICE_COLORS.av, ld: SERVICE_COLORS.conv, md: SERVICE_COLORS.conv };
/** Metre-gauge track (ex-FEVE and regional narrow-gauge lines). */
export const METRIC_COLOR = "#b45309";
/** The cab-ride videos layer: fuchsia, apart from the delay colours, the
 * timetable violet and the track colours. */
export const CAB_COLOR = "#c026d3";
/** Track out of use (closed for works) is faded. */
export const TRACK_OPACITY = ["case", ["==", ["get", "disused"], true], 0.4, 0.95];
/** Line widths (px by zoom), thicker for readability on a phone; a white
 * casing 3 px wider goes under each line. */
const TRACK_W = [5, 2.5, 6, 4, 9, 5.5, 11, 7, 13, 10, 16, 13];
const CER_W = [6, 4, 9, 5.5, 11, 8, 13, 12, 16, 14];
const width = (stops, extra = 0) => ["interpolate", ["linear"], ["zoom"], ...stops.map((v, i) => (i % 2 ? v + extra : v))];
/** Marker colour per kind of Renfe notice (engine incidents::Kind). */
export const KIND_COLORS = {
  disruption: "#dc2626",
  strike: "#7c3aed",
  works: "#f59e0b",
  accessibility: "#2563eb",
  other: "#64748b",
};

const empty = () => ({ type: "FeatureCollection", features: [] });

const STYLE_TIMEOUT_MS = 15_000;
const BLANK_STYLE = {
  version: 8,
  sources: {},
  layers: [{ id: "background", type: "background", paint: { "background-color": "#e5e3df" } }],
};

export function createMap(container, config, attribution) {
  const map = new maplibregl.Map({
    container,
    style: config.style,
    center: config.center,
    zoom: config.zoom,
    // The website zooms out to every country (its overview); the app doesn't.
    minZoom: config.minZoom ?? 4,
    maxZoom: 17,
    attributionControl: false,
    dragRotate: false,
    pitchWithRotate: false,
    touchPitch: false,
  });
  map.touchZoomRotate.disableRotation();
  // If the tile server is unreachable, carry on with a plain background:
  // the trains matter more than the base map.
  let fellBack = false;
  // Set once the first style is in. (map.isStyleLoaded() is also false
  // while tiles load, so it can't tell a dead style from a busy map.)
  let styled = false;
  map.once("style.load", () => (styled = true));
  const fallBack = (why) => {
    if (fellBack || styled) return;
    fellBack = true;
    console.warn(`Base map ${why}, using a blank background`);
    map.setStyle(BLANK_STYLE);
  };
  map.on("error", (e) => {
    if (String(e?.error?.message || "").includes(config.style)) fallBack("unavailable");
  });
  // A style request that neither loads nor fails (a weak mobile connection)
  // must not hold the trains back: they need no base map.
  setTimeout(() => fallBack("too slow"), STYLE_TIMEOUT_MS);
  const attr = new maplibregl.AttributionControl({ compact: false, customAttribution: attribution });
  map.addControl(attr, "bottom-right");
  map.addControl(new maplibregl.NavigationControl({ showCompass: false }), "top-right");
  return { map, attr };
}

/** Turn a drawn shape into a signed distance field, the format MapLibre's
 * SDF icons expect (edge at alpha 192, about 24 per pixel), so the halo
 * (the train-kind border) can be several pixels wide instead of the
 * one-pixel fringe a hard-edged image allows. */
function toSdf(img) {
  const { width: w, height: h, data } = img;
  const inside = new Uint8Array(w * h);
  for (let i = 0; i < w * h; i++) inside[i] = data[i * 4 + 3] > 127 ? 1 : 0;
  // Edge pixels: inside pixels next to an outside one, and vice versa.
  const edges = [];
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      const v = inside[y * w + x];
      if ((x > 0 && inside[y * w + x - 1] !== v) || (x < w - 1 && inside[y * w + x + 1] !== v) ||
          (y > 0 && inside[(y - 1) * w + x] !== v) || (y < h - 1 && inside[(y + 1) * w + x] !== v)) {
        edges.push(x, y);
      }
    }
  }
  const out = new ImageData(w, h);
  for (let y = 0; y < h; y++) {
    for (let x = 0; x < w; x++) {
      let best = Infinity;
      for (let k = 0; k < edges.length; k += 2) {
        const dx = edges[k] - x, dy = edges[k + 1] - y;
        const d = dx * dx + dy * dy;
        if (d < best) best = d;
      }
      const dist = Math.sqrt(best) * (inside[y * w + x] ? 1 : -1);
      const o = (y * w + x) * 4;
      out.data[o] = out.data[o + 1] = out.data[o + 2] = 0;
      out.data[o + 3] = Math.max(0, Math.min(255, Math.round(192 + dist * 24)));
    }
  }
  return out;
}

/** Draw the train icons once (SDF, so the colour comes from the data).
 * Names start with "tr-": the base map's own sprite has images called
 * "dot" and "arrow", and ours would replace them (big black town dots). */
function addIcons(map) {
  // Shapes are drawn on a 48 px design grid inside a 64 px image: the
  // margin leaves room for the border (halo) around them.
  const PAD = 8;
  const size = 48 + 2 * PAD;
  const make = (draw) => {
    const c = document.createElement("canvas");
    c.width = c.height = size;
    const g = c.getContext("2d");
    g.fillStyle = "#000";
    g.strokeStyle = "#000";
    g.translate(PAD, PAD);
    draw(g);
    return toSdf(g.getImageData(0, 0, size, size));
  };
  const arrow = (g) => {
    g.beginPath();
    g.moveTo(24, 4);
    g.lineTo(42, 42);
    g.lineTo(24, 33);
    g.lineTo(6, 42);
    g.closePath();
  };
  map.addImage("tr-arrow", make((g) => (arrow(g), g.fill())), { sdf: true, pixelRatio: 2 });
  // Trains from ARROW_ZOOM: a drop pointing where they're heading, in two
  // pieces drawn on the same centre: the outer drop (its colour = kind of
  // service) and a smaller one inside (its colour = delay), so the ring is a
  // crisp 3 px band at any size. Zoomed out, the same as two dots.
  const drop = (r, tipY) => (g) => {
    const cy = 30;
    const a = Math.asin(r / (cy - tipY));
    g.beginPath();
    g.moveTo(24, tipY);
    g.arc(24, cy, r, -a, Math.PI + a);
    g.closePath();
    g.fill();
  };
  const dot = (r) => (g) => {
    g.beginPath();
    g.arc(24, 30, r, 0, 2 * Math.PI);
    g.fill();
  };
  map.addImage("tr-drop-out", make(drop(16, 0)), { sdf: true, pixelRatio: 2 });
  map.addImage("tr-drop-in", make(drop(10, 10)), { sdf: true, pixelRatio: 2 });
  map.addImage("tr-dot-out", make(dot(16)), { sdf: true, pixelRatio: 2 });
  map.addImage("tr-dot-in", make(dot(10.5)), { sdf: true, pixelRatio: 2 });
  // High speed: slimmer and more pointed. Medium distance: flat tip.
  map.addImage(
    "tr-arrow-av",
    make((g) => {
      g.beginPath();
      g.moveTo(24, 1);
      g.lineTo(38, 46);
      g.lineTo(24, 37);
      g.lineTo(10, 46);
      g.closePath();
      g.fill();
    }),
    { sdf: true, pixelRatio: 2 },
  );
  map.addImage(
    "tr-arrow-md",
    make((g) => {
      g.beginPath();
      g.moveTo(17, 6);
      g.lineTo(31, 6);
      g.lineTo(43, 42);
      g.lineTo(24, 33);
      g.lineTo(5, 42);
      g.closePath();
      g.fill();
    }),
    { sdf: true, pixelRatio: 2 },
  );
  map.addImage(
    "tr-arrow-hollow",
    make((g) => {
      arrow(g);
      g.lineWidth = 6;
      g.lineJoin = "round";
      g.stroke();
    }),
    { sdf: true, pixelRatio: 2 },
  );
  map.addImage(
    "tr-dot-hollow",
    make((g) => {
      g.beginPath();
      g.arc(24, 24, 13, 0, 2 * Math.PI);
      g.lineWidth = 6;
      g.stroke();
    }),
    { sdf: true, pixelRatio: 2 },
  );
  map.addImage(
    "tr-dot",
    make((g) => {
      g.beginPath();
      g.arc(24, 24, 15, 0, 2 * Math.PI);
      g.fill();
    }),
    { sdf: true, pixelRatio: 2 },
  );
  // The heading on a train's disc (step 7 of docs/design/ui-redesign/PLAN.md):
  // a small white arrow, rotated to the bearing.
  map.addImage(
    "tr-head",
    make((g) => {
      g.beginPath();
      g.moveTo(24, 12);
      g.lineTo(32, 32);
      g.lineTo(24, 27.5);
      g.lineTo(16, 32);
      g.closePath();
      g.fill();
    }),
    { sdf: true, pixelRatio: 2 },
  );
  // A dark rounded chip behind a train's label ("C10 · +3"), stretched to
  // the text (not SDF: it keeps its own colour).
  map.addImage(
    "tr-label",
    (() => {
      const c = document.createElement("canvas");
      c.width = c.height = 32;
      const g = c.getContext("2d");
      g.fillStyle = "#0f172a";
      g.beginPath();
      g.roundRect(0, 0, 32, 32, 12);
      g.fill();
      return g.getImageData(0, 0, 32, 32);
    })(),
    { pixelRatio: 2, stretchX: [[12, 20]], stretchY: [[12, 20]], content: [6, 6, 26, 26] },
  );
  // Stations: white squares with a dark border (not SDF: two colours).
  map.addImage(
    "tr-station",
    (() => {
      const c = document.createElement("canvas");
      c.width = c.height = 24;
      const g = c.getContext("2d");
      g.fillStyle = "#334155";
      g.fillRect(2, 2, 20, 20);
      g.fillStyle = "#ffffff";
      g.fillRect(6, 6, 12, 12);
      return g.getImageData(0, 0, 24, 24);
    })(),
    { pixelRatio: 2 },
  );
}

/** Zoom from which trains are arrows (below: dots). */
export const ARROW_ZOOM = 9;
/** From here a train's label shows even when it only names its line. */
export const LINE_ONLY_LABEL_ZOOM = 13.5;

/** IGN orthophoto (PNOA, CC BY 4.0): the "satellite" base map. */
export const SATELLITE_TILES = "https://tms-pnoa-ma.idee.es/1.0.0/pnoa-ma/{z}/{x}/{y}.jpeg";

/** Show the satellite imagery over the vector base map, or hide it. It
 * sits under all of TrainRadar's own layers. */
export function setBasemap(map, kind) {
  if (!map.getSource("satellite")) {
    map.addSource("satellite", {
      type: "raster",
      tiles: [SATELLITE_TILES],
      scheme: "tms",
      tileSize: 256,
      maxzoom: 19,
      attribution: 'Ortofoto: <a href="https://pnoa.ign.es/" target="_blank" rel="noopener">PNOA</a> © IGN (CC BY 4.0)',
    });
    map.addLayer({ id: "satellite", type: "raster", source: "satellite", layout: { visibility: "none" } }, "track-md-casing");
  }
  map.setLayoutProperty("satellite", "visibility", kind === "satellite" ? "visible" : "none");
}

/** The other countries TrainRadar shows, faintly outlined (Natural Earth,
 * public domain: tools/outlines/build.py): tapping one offers to go there.
 * `current` (the country shown) gets neither outline nor tap target. Drawn
 * under the track; `url` is countries.geojson next to the page. */
export function addCountries(map, current, url = "countries.geojson") {
  if (map.getSource("countries")) return;
  map.addSource("countries", { type: "geojson", data: url });
  const other = ["!=", ["get", "code"], current];
  const below = map.getLayer("track-md-casing") ? "track-md-casing" : undefined;
  // An invisible fill: the tap target.
  map.addLayer({ id: "countries-other", type: "fill", source: "countries", filter: other, paint: { "fill-color": "#000000", "fill-opacity": 0.01 } }, below);
  map.addLayer(
    {
      id: "countries-line",
      type: "line",
      source: "countries",
      filter: other,
      layout: { "line-join": "round" },
      paint: { "line-color": "#6b7280", "line-width": 1, "line-opacity": 0.45, "line-dasharray": [3, 2] },
    },
    below,
  );
}

/** The overview of every country (the website, zoomed out below
 * OVERVIEW_ZOOM): each country outlined, with its name and how many of its
 * trains have live data; a click goes there. Points: `overview` source,
 * features with `code` and `label`. */
export const OVERVIEW_ZOOM = 3.5;
export function addOverview(map) {
  if (map.getSource("overview")) return;
  map.addSource("overview", { type: "geojson", data: empty() });
  // Every country's network, coarse (data/world.json; overviewNetwork).
  map.addSource("overview-net", { type: "geojson", data: empty() });
  map.addLayer({ id: "countries-all", type: "fill", source: "countries", maxzoom: OVERVIEW_ZOOM, paint: { "fill-color": "#166534", "fill-opacity": 0.08 } });
  map.addLayer({ id: "countries-all-line", type: "line", source: "countries", maxzoom: OVERVIEW_ZOOM, paint: { "line-color": "#166534", "line-width": 1, "line-opacity": 0.6 } });
  map.addLayer({
    id: "overview-net",
    type: "line",
    source: "overview-net",
    maxzoom: OVERVIEW_ZOOM,
    layout: { "line-cap": "round", "line-join": "round" },
    paint: { "line-color": "#b91c1c", "line-width": ["interpolate", ["linear"], ["zoom"], 1, 0.4, 3.5, 1.2], "line-opacity": 0.7 },
  });
  // The trains themselves aren't drawn this far out: the summary says how
  // many run (too many to draw, and the page loads one country's feeds).
  // A layer that starts further in (the arrows, the labels) keeps its start.
  for (const id of ["trains-ring", "trains", "train-labels"]) {
    const L = map.getLayer(id);
    if (L) map.setLayerZoomRange(id, Math.max(L.minzoom ?? 0, OVERVIEW_ZOOM), L.maxzoom ?? 24);
  }
  map.addLayer({
    id: "overview-labels",
    type: "symbol",
    source: "overview",
    maxzoom: OVERVIEW_ZOOM,
    layout: { "text-field": ["get", "label"], "text-size": 12, "text-anchor": "center", "text-allow-overlap": false, "text-optional": true },
    paint: { "text-color": "#14532d", "text-halo-color": "#fff", "text-halo-width": 1.6 },
  });
}

/** data/world.json's networks (flat lists of segments in hundredths of a
 * degree) as one GeoJSON MultiLineString per country. */
export function overviewNetwork(world) {
  const features = [];
  for (const [code, c] of Object.entries(world?.countries || {})) {
    const n = c.net || [];
    const lines = [];
    for (let i = 0; i + 3 < n.length; i += 4) lines.push([[n[i] / 100, n[i + 1] / 100], [n[i + 2] / 100, n[i + 3] / 100]]);
    if (lines.length) features.push({ type: "Feature", properties: { code }, geometry: { type: "MultiLineString", coordinates: lines } });
  }
  return { type: "FeatureCollection", features };
}

/** Trains a country's timetable has running now: its summary's half hour
 * for the country's local date and time, or null outside its window. */
export function scheduledNow(summary, zone, now = Date.now()) {
  if (!summary?.running?.length || !summary.window_start) return null;
  const parts = Object.fromEntries(
    new Intl.DateTimeFormat("en-GB", { timeZone: zone, year: "numeric", month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit", hourCycle: "h23" })
      .formatToParts(new Date(now))
      .map((p) => [p.type, p.value]),
  );
  const day = Math.round((Date.UTC(+parts.year, +parts.month - 1, +parts.day) - Date.parse(`${summary.window_start}T00:00:00Z`)) / 86_400_000);
  const row = summary.running[day];
  if (!row) return null;
  return row[Math.floor((+parts.hour * 60 + +parts.minute) / 30)] ?? null;
}

export function addLayers(map) {
  addIcons(map);
  // The rail network from OpenStreetMap, by kind of track: `av` high speed,
  // `ld` conventional, `md` metre gauge (engine.trackGeoJson). Until the
  // network file loads, the trains' legs by kind of train instead.
  map.addSource("track", { type: "geojson", data: empty() });
  // One layer per kind (the high-speed one drawn on top). Track out of use
  // (closed for works) is faded.
  const trackOpacity = TRACK_OPACITY;
  for (const [kind, prop] of [["md", "md"], ["ld", "ld"], ["av", "av"]]) {
    const color = kind === "md" ? ["match", ["get", "kind"], "metric", METRIC_COLOR, TRACK_COLORS.md] : TRACK_COLORS[kind];
    map.addLayer({
      id: `track-${kind}-casing`,
      type: "line",
      source: "track",
      filter: ["==", ["get", prop], true],
      layout: { "line-cap": "round", "line-join": "round" },
      paint: { "line-color": "#ffffff", "line-width": width(TRACK_W, 3), "line-opacity": 0.9 },
    });
    map.addLayer({
      id: `track-${kind}`,
      type: "line",
      source: "track",
      filter: ["==", ["get", prop], true],
      layout: { "line-cap": "round", "line-join": "round" },
      paint: { "line-color": color, "line-width": width(TRACK_W), "line-opacity": trackOpacity },
    });
  }
  // Cercanías lines in their colours (dashed orange when a notice names them),
  // and the selected train's route.
  map.addSource("lines", { type: "geojson", data: empty() });
  map.addSource("route", { type: "geojson", data: empty() });
  // Cercanías over conventional and high speed where they share a corridor.
  map.addLayer({
    id: "lines-casing",
    type: "line",
    source: "lines",
    layout: { "line-cap": "round", "line-join": "round" },
    paint: { "line-color": "#ffffff", "line-width": width(CER_W, 3), "line-opacity": 0.9 },
  });
  map.addLayer({
    id: "lines",
    type: "line",
    source: "lines",
    layout: { "line-cap": "round", "line-join": "round" },
    paint: { "line-color": ["get", "color"], "line-width": width(CER_W), "line-opacity": 0.95 },
  });
  map.addLayer({
    id: "lines-notice",
    type: "line",
    source: "lines",
    filter: ["==", ["get", "notice"], true],
    paint: {
      "line-color": "#ea580c",
      "line-width": width(CER_W),
      "line-dasharray": [1.5, 1.5],
      "line-opacity": 0.85,
    },
  });
  // Cab-ride videos (the "Videos from the cab" layer, off by default): the
  // stretches filmed from the cab, station to station (cabrides.js
  // ridesGeoJson), over the network, which is faded while it shows.
  map.addSource("cab", { type: "geojson", data: empty() });
  map.addLayer({
    id: "cab-casing",
    type: "line",
    source: "cab",
    filter: ["==", ["geometry-type"], "LineString"],
    layout: { visibility: "none", "line-cap": "round", "line-join": "round" },
    paint: { "line-color": "#ffffff", "line-width": width(CER_W, 4), "line-opacity": 0.95 },
  });
  map.addLayer({
    id: "cab-line",
    type: "line",
    source: "cab",
    filter: ["==", ["geometry-type"], "LineString"],
    layout: { visibility: "none", "line-cap": "round", "line-join": "round" },
    paint: { "line-color": CAB_COLOR, "line-width": width(CER_W, 1), "line-opacity": 0.95 },
  });
  map.addLayer({
    id: "route",
    type: "line",
    source: "route",
    filter: ["==", ["geometry-type"], "LineString"],
    layout: { "line-cap": "round", "line-join": "round" },
    paint: { "line-color": "#1d4ed8", "line-width": ["interpolate", ["linear"], ["zoom"], 5, 6, 12, 12], "line-opacity": 0.6 },
  });
  map.addLayer({
    id: "route-stops",
    type: "circle",
    source: "route",
    filter: ["==", ["geometry-type"], "Point"],
    paint: {
      "circle-radius": ["interpolate", ["linear"], ["zoom"], 5, 3, 12, 6],
      "circle-color": "#ffffff",
      "circle-stroke-color": "#1d4ed8",
      "circle-stroke-width": 2,
    },
  });
  map.addLayer({
    id: "route-labels",
    type: "symbol",
    source: "route",
    filter: ["==", ["geometry-type"], "Point"],
    minzoom: 7,
    layout: {
      "text-field": ["concat", ["get", "name"], " ", ["get", "time"]],
      "text-size": 11,
      "text-offset": [0, 1.1],
      "text-anchor": "top",
      "text-optional": true,
    },
    paint: { "text-color": "#1e3a8a", "text-halo-color": "#fff", "text-halo-width": 1.4 },
  });

  map.addSource("stations", { type: "geojson", data: empty() });
  map.addSource("trains", { type: "geojson", data: empty() });
  map.addSource("selected", { type: "geojson", data: empty() });

  // Stations: white circles with a thick border in the colour of their
  // service (teal long distance, red Cercanías); interchanges (both) are
  // bigger, dark-bordered and named sooner. Long-distance ones from zoom 6,
  // all from zoom 9. An invisible 22 px circle makes each easy to tap.
  const big = ["==", ["get", "services"], 3];
  const stationPaint = {
    "circle-color": "#ffffff",
    "circle-radius": ["interpolate", ["linear"], ["zoom"], 6, ["case", big, 3, 2.5], 8, ["case", big, 4, 3], 11, ["case", big, 7, 5], 14, ["case", big, 10, 7]],
    "circle-stroke-width": ["interpolate", ["linear"], ["zoom"], 6, 1.5, 11, ["case", big, 3.5, 2.5], 14, ["case", big, 4, 3]],
    "circle-stroke-color": ["match", ["get", "services"], 3, "#1f2937", 2, SERVICE_COLORS.cer, SERVICE_COLORS.conv],
  };
  const longDistance = ["==", ["%", ["get", "services"], 2], 1]; // SERVICE_LONG_DISTANCE bit
  // A filmed station: a violet ring around its dot (under the stations, so a
  // tap still opens the station and its videos).
  map.addLayer({
    id: "cab-stops",
    type: "circle",
    source: "cab",
    minzoom: 7,
    filter: ["==", ["geometry-type"], "Point"],
    layout: { visibility: "none" },
    paint: {
      "circle-radius": ["interpolate", ["linear"], ["zoom"], 7, 4, 12, 8],
      "circle-color": "rgba(0,0,0,0)",
      "circle-stroke-color": CAB_COLOR,
      "circle-stroke-width": 2.5,
    },
  });
  map.addLayer({ id: "stations-ld", type: "circle", source: "stations", minzoom: 6, maxzoom: 9, filter: longDistance, paint: stationPaint });
  map.addLayer({ id: "stations", type: "circle", source: "stations", minzoom: 9, paint: stationPaint });
  const hit = { "circle-radius": 22, "circle-color": "#000000", "circle-opacity": 0 };
  map.addLayer({ id: "stations-ld-hit", type: "circle", source: "stations", minzoom: 6, maxzoom: 9, filter: longDistance, paint: hit });
  map.addLayer({ id: "stations-hit", type: "circle", source: "stations", minzoom: 9, paint: hit });
  const label = (minzoom, size) => ({
    "text-field": ["get", "name"],
    "text-size": size,
    "text-offset": [0, 1.1],
    "text-anchor": "top",
    "text-optional": true,
  });
  const labelPaint = { "text-color": "#1f2937", "text-halo-color": "#fff", "text-halo-width": 1.5 };
  map.addLayer({ id: "station-labels-big", type: "symbol", source: "stations", minzoom: 8, filter: big, layout: label(8, 12.5), paint: labelPaint });
  map.addLayer({ id: "station-labels", type: "symbol", source: "stations", minzoom: 11, filter: ["!", big], layout: label(11, 11.5), paint: labelPaint });
  // Stations named in Renfe notices.
  map.addSource("incidents", { type: "geojson", data: empty() });
  map.addLayer({
    id: "incidents",
    type: "circle",
    source: "incidents",
    minzoom: 6,
    paint: {
      "circle-radius": ["interpolate", ["linear"], ["zoom"], 6, 5, 12, 9],
      "circle-color": ["match", ["get", "kind"], ...Object.entries(KIND_COLORS).flat(), KIND_COLORS.other],
      "circle-stroke-color": "#ffffff",
      "circle-stroke-width": 1.5,
      "circle-opacity": 0.9,
    },
  });

  // The user's position (only when they turn location on).
  map.addSource("user", { type: "geojson", data: empty() });
  map.addSource("user-accuracy", { type: "geojson", data: empty() });
  map.addLayer({
    id: "user-accuracy",
    type: "fill",
    source: "user-accuracy",
    paint: { "fill-color": "#2563eb", "fill-opacity": 0.12, "fill-outline-color": "#2563eb" },
  });
  map.addLayer({
    id: "user",
    type: "circle",
    source: "user",
    paint: {
      "circle-radius": 7,
      "circle-color": "#2563eb",
      "circle-stroke-color": "#ffffff",
      "circle-stroke-width": 2.5,
    },
  });
  // The selected train: a soft brand halo around it.
  map.addLayer({
    id: "selected-ring",
    type: "circle",
    source: "selected",
    paint: {
      "circle-radius": ["interpolate", ["linear"], ["zoom"], 4, 9, 8, 13, 9, 15, 12, 20, 15, 24],
      "circle-color": "rgba(29, 78, 216, 0.18)",
      "circle-stroke-color": "#1d4ed8",
      "circle-stroke-width": 2,
    },
  });
  // Trains stopped between stations get a red ring.
  map.addLayer({
    id: "stopped-ring",
    type: "circle",
    source: "trains",
    filter: ["==", ["get", "s"], 1],
    paint: {
      "circle-radius": ["interpolate", ["linear"], ["zoom"], 4, 7, 8, 12, 9, 14, 12, 18, 15, 21],
      "circle-color": "rgba(0,0,0,0)",
      "circle-stroke-color": "#b91c1c",
      "circle-stroke-width": ["case", ["==", ["get", "l"], 1], 1.5, 2.5],
      "circle-stroke-opacity": ["case", ["==", ["get", "dim"], 1], 0.25, 1],
    },
  });
  // Trains (step 7 of docs/design/ui-redesign/PLAN.md): a disc in the
  // delay's colour with a white rim, growing with the zoom; trains placed
  // by timetable only (no live delay) in the "no data" grey, as in the key.
  // From ARROW_ZOOM, a white arrow on the disc shows where it's heading.
  const size = ["interpolate", ["linear"], ["zoom"], 4, 0.55, 6, 0.75, ARROW_ZOOM, 1.15, 12, 1.6, 15, 1.9];
  const opacity = ["case", ["==", ["get", "dim"], 1], 0.18, [">", ["get", "a"], 600], 0.65, 1];
  map.addLayer({
    id: "trains",
    type: "symbol",
    source: "trains",
    layout: {
      "icon-image": "tr-dot",
      // Every train is drawn, and each keeps its place: a label never
      // sits on another train's marker.
      "icon-allow-overlap": true,
      "icon-ignore-placement": false,
      "icon-size": size,
      "symbol-sort-key": ["get", "c"],
    },
    paint: {
      "icon-color": [
        "case",
        ["==", ["get", "sch"], 1],
        COLORS[3],
        ["match", ["get", "c"], 0, COLORS[0], 1, COLORS[1], 2, COLORS[2], COLORS[3]],
      ],
      "icon-halo-color": "#ffffff",
      "icon-halo-width": 1.6,
      "icon-opacity": opacity,
    },
  });
  // The heading arrow (its id is the old ring's: taps and the cursor look
  // at "trains" and "trains-ring").
  map.addLayer({
    id: "trains-ring",
    type: "symbol",
    source: "trains",
    minzoom: ARROW_ZOOM,
    filter: ["has", "b"],
    layout: {
      "icon-image": "tr-head",
      "icon-rotate": ["get", "b"],
      "icon-rotation-alignment": "map",
      "icon-allow-overlap": true,
      "icon-ignore-placement": true,
      "icon-size": size,
      "symbol-sort-key": ["get", "c"],
    },
    paint: { "icon-color": "#ffffff", "icon-opacity": opacity },
  });
  // "C10 · +3" in a dark chip beside each train, zoomed in to a city.
  map.addLayer({
    id: "train-labels",
    type: "symbol",
    source: "trains",
    minzoom: 11,
    // A label that only names the line (London's Underground trains: no
    // number, no delay) waits until the map is closer: at city zoom dozens
    // of "Piccadilly" chips covered the lines they named.
    filter: ["all", ["has", "lb"], ["!=", ["get", "dim"], 1], ["any", ["!=", ["get", "lz"], 1], [">=", ["zoom"], LINE_ONLY_LABEL_ZOOM]]],
    layout: {
      "text-field": ["get", "lb"],
      "text-size": 11.5,
      "text-anchor": "left",
      "text-offset": [2.3, 0],
      // Labels give way to each other and to the trains' markers (at city
      // zoom they piled up): where two would overlap, the later train's
      // shows and the other waits for room.
      "text-allow-overlap": false,
      "icon-allow-overlap": false,
      "text-optional": true,
      "text-padding": 3,
      "icon-padding": 3,
      "icon-image": "tr-label",
      "icon-text-fit": "both",
      "icon-text-fit-padding": [3, 7, 3, 7],
      "icon-optional": false,
      "symbol-sort-key": ["-", 3, ["get", "c"]],
    },
    paint: { "text-color": "#ffffff" },
  });
}

/** The size of trains and train lines (More → "Train and line size"):
 * a factor on the markers' and lines' sizes. Labels keep their text size. */
export const TRAIN_SIZES = { small: 0.5, medium: 0.75, large: 1 };
export const DEFAULT_TRAIN_SIZE = "small";
/** The layers and properties the factor applies to. */
const SIZED = [
  ["trains", "layout", "icon-size"],
  ["trains-ring", "layout", "icon-size"],
  ["stopped-ring", "paint", "circle-radius"],
  ["selected-ring", "paint", "circle-radius"],
  ...["md", "ld", "av"].flatMap((k) => [
    [`track-${k}-casing`, "paint", "line-width"],
    [`track-${k}`, "paint", "line-width"],
  ]),
  ["lines-casing", "paint", "line-width"],
  ["lines", "paint", "line-width"],
  ["lines-notice", "paint", "line-width"],
  ["route", "paint", "line-width"],
];

/** `expr` (a style value) times `k`. A zoom curve must stay at the top of
 * the expression, so its outputs are scaled instead of the whole. */
export function scaleExpr(expr, k) {
  if (typeof expr === "number") return Math.round(expr * k * 1000) / 1000;
  if (!Array.isArray(expr)) return expr;
  const [op] = expr;
  const outs = (from, step, last) => expr.map((v, i) => (i >= from && ((i - from) % step === 0 || (last && i === expr.length - 1)) ? scaleExpr(v, k) : v));
  switch (op) {
    case "interpolate":
      return outs(4, 2);
    case "step":
      return outs(2, 2);
    case "case":
      return outs(2, 2, true);
    case "match":
      return outs(3, 2, true);
    default:
      return ["*", expr, k];
  }
}

const sizeBase = new WeakMap();
/** Apply the size `name` (a TRAIN_SIZES key) to the train layers. */
export function setTrainSize(map, name) {
  const k = TRAIN_SIZES[name] ?? TRAIN_SIZES[DEFAULT_TRAIN_SIZE];
  let base = sizeBase.get(map);
  if (!base) {
    base = {};
    for (const [id, kind, prop] of SIZED) {
      if (!map.getLayer(id)) continue;
      base[`${id}|${prop}`] = kind === "layout" ? map.getLayoutProperty(id, prop) : map.getPaintProperty(id, prop);
    }
    base.labelOffset = map.getLayer("train-labels") ? map.getLayoutProperty("train-labels", "text-offset") : null;
    sizeBase.set(map, base);
  }
  for (const [id, kind, prop] of SIZED) {
    const v = base[`${id}|${prop}`];
    if (v === undefined || !map.getLayer(id)) continue;
    const scaled = k === 1 ? v : scaleExpr(v, k);
    if (kind === "layout") map.setLayoutProperty(id, prop, scaled);
    else map.setPaintProperty(id, prop, scaled);
  }
  // The label sits beside the marker: closer when the marker is smaller.
  if (base.labelOffset) map.setLayoutProperty("train-labels", "text-offset", [Math.round((0.6 + (base.labelOffset[0] - 0.6) * k) * 100) / 100, base.labelOffset[1]]);
}

/** Turn engine.positions() into GeoJSON. `highlight` (a Set of indexes) dims
 * every other train; `hidden(flags)` filters trains out entirely; `meta(i)`
 * may give `{ lc, lb }`: the Cercanías line colour and the "C5 +12" label. */
export function trainsGeoJson(flat, highlight = null, hidden = () => false, meta = () => null) {
  const features = [];
  for (let i = 0; i * STRIDE < flat.length; i++) {
    const o = i * STRIDE;
    const flags = flat[o + 5];
    if (hidden(flags, i)) continue;
    const props = {
      i,
      c: flat[o + 2],
      a: flat[o + 4],
      s: flags & FLAG.stopped ? 1 : 0,
      l: flags & FLAG.likely ? 1 : 0,
      sch: flags & FLAG.scheduled ? 1 : 0,
      // Kind of train, for the border colour.
      t: flags & FLAG.scheduled ? "ouigo" : flags & FLAG.commuter ? "cer" : flags & FLAG.highSpeed ? "av" : flags & FLAG.medium ? "md" : "ld",
      dim: highlight && !highlight.has(i) ? 1 : 0,
    };
    if (!Number.isNaN(flat[o + 3])) props.b = flat[o + 3];
    const m = meta(i);
    if (m?.lc) props.lc = m.lc;
    if (m?.lb) props.lb = m.lb;
    if (m?.lz) props.lz = 1;
    features.push({ type: "Feature", id: i, geometry: { type: "Point", coordinates: [flat[o], flat[o + 1]] }, properties: props });
  }
  return { type: "FeatureCollection", features };
}

/** Show base-map place names in the app's language (OpenMapTiles has
 * `name:es`, `name:en` and the local `name`). */
export function setMapLanguage(map, lang) {
  const field = ["coalesce", ["get", `name:${lang}`], ["get", "name"]];
  for (const layer of map.getStyle()?.layers || []) {
    if (layer.type !== "symbol" || layer.source === "stations") continue;
    const tf = map.getLayoutProperty(layer.id, "text-field");
    if (tf && JSON.stringify(tf).includes("name")) map.setLayoutProperty(layer.id, "text-field", field);
  }
}

export function pointGeoJson(lon, lat) {
  return {
    type: "FeatureCollection",
    features: [{ type: "Feature", geometry: { type: "Point", coordinates: [lon, lat] }, properties: {} }],
  };
}

export { empty as emptyGeoJson, maplibregl };

/** Layers that draw trains (hidden in Buses mode, docs/plan-buses.md 5). */
/** The bus routes' lines and their numbers. */
// London's bus red by default (the maintainer's choice): buses, their lines,
// the stops' plates and the shade where they run.
// The buses' colour: red, the maintainer's rule for buses. What keeps them
// apart from a train 15+ min late (also red) and from each other is the
// shape: a bus is a filled badge with its route number, a stop a white
// square with a red border, a route a thin, light line.
export const BUS_LINE_COLOR = "#dc2626";
export const BUS_LAYERS = ["bus-coverage", "bus-lines", "bus-line-labels", "bus-stops", "bus-stop-labels", "bus-stop-halo", "bus-halo", "buses", "bus-heading", "bus-labels"];
/** The halo around what is selected: the brand's blue. */
const BRAND_HALO = "#1d4ed8";
export const TRAIN_LAYERS = ["trains", "trains-ring", "train-labels", "stopped-ring", "selected-ring"];

/**
 * UK buses (docs/plan-buses.md, B1): a source "buses" (js/buses.js
 * busesGeoJson) drawn from zoom 12 as small grey dots (no delay colour
 * until buses are matched to their trips, B3), with the route number in a
 * dark chip from zoom 15. Hidden until Buses mode.
 */
/** From here a bus's badge also has a small bus on it (below: its number only). */
export const BUS_CHIP_ZOOM = 14;
/** From here the stops' names show. */
export const STOP_NAME_ZOOM = 16;

/** A canvas image for the map, `size` CSS px square at 2×. */
function busImage(size, draw) {
  const c = document.createElement("canvas");
  c.width = c.height = size * 2;
  const g = c.getContext("2d");
  g.scale(2, 2);
  draw(g, size);
  const { data } = g.getImageData(0, 0, c.width, c.height);
  return { width: c.width, height: c.height, data };
}

function roundRect(g, x, y, w, h, r) {
  g.beginPath();
  g.moveTo(x + r, y);
  g.arcTo(x + w, y, x + w, y + h, r);
  g.arcTo(x + w, y + h, x, y + h, r);
  g.arcTo(x, y + h, x, y, r);
  g.arcTo(x, y, x + w, y, r);
  g.closePath();
}

/** The buses' and stops' pictures. A bus: a plate per colour with a small
 * white bus at its left and room for the route number at its right
 * (stretched to the text, a white edge around it). A stop: a small square
 * plate in the buses' colour, as a bus-stop flag; its letter goes on it
 * when the stop has one. */
function addBusImages(map, colors) {
  for (const color of colors) {
    const id = `bus-chip-${color}`;
    if (map.hasImage(id)) continue;
    const [w, h] = [36, 20];
    const c = document.createElement("canvas");
    c.width = w * 2;
    c.height = h * 2;
    const g = c.getContext("2d");
    g.scale(2, 2);
    g.fillStyle = "#ffffff";
    roundRect(g, 0, 0, w, h, 7);
    g.fill();
    g.fillStyle = color;
    roundRect(g, 1.5, 1.5, w - 3, h - 3, 5.5);
    g.fill();
    // The bus, front on: body, windscreen, lights, wheels.
    g.fillStyle = "#ffffff";
    roundRect(g, 4.6, 4.2, 9.4, 10, 1.7);
    g.fill();
    g.fillRect(5.5, 14.2, 2.1, 1.8);
    g.fillRect(11, 14.2, 2.1, 1.8);
    g.fillStyle = color;
    roundRect(g, 5.9, 5.7, 6.8, 3.9, 0.8);
    g.fill();
    g.fillRect(6, 11.4, 1.6, 1.3);
    g.fillRect(11, 11.4, 1.6, 1.3);
    const { data } = g.getImageData(0, 0, c.width, c.height);
    // Only the part right of the bus stretches, to fit the number.
    map.addImage(id, { width: c.width, height: c.height, data }, { pixelRatio: 2, stretchX: [[40, 56]], stretchY: [[16, 24]], content: [32, 6, 62, 34] });
  }
  // The same badge without the bus, for the zooms before it: the number only.
  for (const color of colors) {
    const id = `bus-badge-${color}`;
    if (map.hasImage(id)) continue;
    map.addImage(
      id,
      busImage(20, (g, n) => {
        g.fillStyle = "#ffffff";
        roundRect(g, 0, 0, n, n, 7);
        g.fill();
        g.fillStyle = color;
        roundRect(g, 1.5, 1.5, n - 3, n - 3, 5.5);
        g.fill();
      }),
      { pixelRatio: 2, stretchX: [[16, 24]], stretchY: [[16, 24]], content: [10, 6, 30, 34] },
    );
  }
  // A stop: a small white square with a border in the buses' colour (a bus
  // is a filled badge: the two differ in greyscale too).
  if (!map.hasImage("bus-stop")) {
    map.addImage(
      "bus-stop",
      busImage(16, (g, n) => {
        g.fillStyle = BUS_LINE_COLOR;
        roundRect(g, 0, 0, n, n, 3.5);
        g.fill();
        g.fillStyle = "#ffffff";
        roundRect(g, 2.2, 2.2, n - 4.4, n - 4.4, 1.8);
        g.fill();
      }),
      { pixelRatio: 2 },
    );
  }
}

/**
 * UK buses (docs/plan-buses.md): the routes' lines, the stops and the live
 * buses, hidden until Buses mode. A bus is a dot from `busZoom` and, from
 * BUS_CHIP_ZOOM, its route number on a chip in the buses' blue (a chosen
 * route's: its colour), with a small pointer the way it is heading. A stop
 * is a small plate with a bus from `labelZoom`, its name from
 * STOP_NAME_ZOOM. With routes chosen (`c` on their features), their lines
 * and buses show from `routesZoom` already, to follow a route across town.
 */
export const BIKE_LAYERS = ["bike-area", "bike-area-line", "bike-docks", "bike-docks-n"];
/** London's cycle hire docks: a green disc with the bikes to take (grey
 * when there are none), from `minZoom`; further out, a shade over the area
 * they cover, under the track. Hidden until switched on. */
export function addBikeLayers(map, minZoom) {
  if (map.getSource("bike-docks")) return;
  const below = map.getLayer("track-md-casing") ? "track-md-casing" : undefined;
  const area = { source: "bike-area", maxzoom: minZoom, layout: { visibility: "none" } };
  map.addSource("bike-area", { type: "geojson", data: empty() });
  map.addLayer({ id: "bike-area", type: "fill", ...area, paint: { "fill-color": "#15803d", "fill-opacity": 0.18 } }, below);
  map.addLayer({ id: "bike-area-line", type: "line", ...area, paint: { "line-color": "#15803d", "line-width": 1.5, "line-opacity": 0.6 } }, below);
  map.addSource("bike-docks", { type: "geojson", data: empty() });
  map.addLayer({
    id: "bike-docks",
    type: "circle",
    source: "bike-docks",
    minzoom: minZoom,
    layout: { visibility: "none" },
    paint: {
      "circle-radius": ["interpolate", ["linear"], ["zoom"], minZoom, 3, 15, 10],
      "circle-color": ["case", [">", ["get", "bikes"], 0], "#15803d", "#6b7280"],
      "circle-stroke-color": "#ffffff",
      "circle-stroke-width": 1.5,
    },
  });
  map.addLayer({
    id: "bike-docks-n",
    type: "symbol",
    source: "bike-docks",
    minzoom: 14.5,
    layout: { visibility: "none", "text-field": ["get", "n"], "text-size": 11, "text-allow-overlap": true },
    paint: { "text-color": "#ffffff" },
  });
}

export function addBusLayers(map, busZoom, labelZoom, routesZoom = busZoom, routeColors = []) {
  if (map.getSource("buses")) return;
  addBusImages(map, [BUS_LINE_COLOR, ...routeColors]);
  map.addSource("buses", { type: "geojson", data: empty() });
  // A chosen route's colour (js/buses.js ROUTE_COLORS); none chosen: blue.
  const chosen = ["has", "c"];
  const lineColor = ["coalesce", ["get", "c"], BUS_LINE_COLOR];
  // Everything from busZoom; a chosen route's from routesZoom.
  const inReach = ["any", chosen, [">=", ["zoom"], busZoom]];
  // The routes' lines (js/buses.js linesGeoJson), under the buses: thin,
  // their route numbers along them from labelZoom; with routes chosen,
  // only theirs, bolder, each in its colour.
  // Zoomed out past the lines: a shade where the routes are, darker where
  // there are more (js/buses.js coverageGeoJson), so the map isn't blank
  // and says where zooming in will find buses.
  map.addSource("bus-coverage", { type: "geojson", data: empty() });
  map.addLayer({
    id: "bus-coverage",
    // A soft, light blue shade (points blurred into each other): where
    // zooming in will find buses, without the look of a warning.
    type: "heatmap",
    source: "bus-coverage",
    maxzoom: busZoom,
    layout: { visibility: "none" },
    paint: {
      "heatmap-weight": ["interpolate", ["linear"], ["get", "w"], 1, 0.15, 5, 0.5, 9, 1],
      // About a zoom-11 tile across at each zoom, so neighbours blend.
      "heatmap-radius": ["interpolate", ["exponential", 2], ["zoom"], 4, 3, 6, 10, 8, 38, 10, 150, 12, 600],
      "heatmap-intensity": 0.9,
      "heatmap-color": ["interpolate", ["linear"], ["heatmap-density"], 0, "rgba(29,78,216,0)", 0.15, "rgba(29,78,216,0.10)", 0.5, "rgba(29,78,216,0.22)", 1, "rgba(29,78,216,0.36)"],
      "heatmap-opacity": 0.9,
    },
  });
  map.addSource("bus-lines", { type: "geojson", data: empty() });
  map.addLayer({
    id: "bus-lines",
    type: "line",
    source: "bus-lines",
    minzoom: routesZoom,
    filter: inReach,
    layout: { visibility: "none", "line-cap": "round", "line-join": "round" },
    paint: {
      "line-color": lineColor,
      // Thin and light (about 40%), so the buses stand out on them; a
      // chosen route's bolder.
      "line-width": ["interpolate", ["linear"], ["zoom"], routesZoom, ["case", chosen, 2, 0.8], busZoom, ["case", chosen, 2.5, 0.8], labelZoom, ["case", chosen, 4, 1.6], 18, ["case", chosen, 6, 3]],
      // Every route's line overlaps others on the main roads: fainter at
      // city zoom, where they added up to a solid web, and as before from
      // the zoom where their numbers show.
      "line-opacity": ["interpolate", ["linear"], ["zoom"], busZoom, ["case", chosen, 0.85, 0.2], labelZoom, ["case", chosen, 0.85, 0.4]],
    },
  });
  map.addLayer({
    id: "bus-line-labels",
    type: "symbol",
    source: "bus-lines",
    minzoom: labelZoom,
    filter: ["!=", ["get", "r"], ""],
    layout: {
      visibility: "none",
      "symbol-placement": "line",
      "symbol-spacing": 320,
      "text-field": ["get", "r"],
      "text-size": 12,
      "text-keep-upright": true,
    },
    paint: { "text-color": lineColor, "text-halo-color": "#ffffff", "text-halo-width": 1.6 },
  });
  map.addSource("bus-stops", { type: "geojson", data: empty() });
  map.addLayer({
    id: "bus-stops",
    type: "symbol",
    source: "bus-stops",
    minzoom: labelZoom,
    layout: {
      visibility: "none",
      "icon-image": "bus-stop",
      "icon-size": ["interpolate", ["linear"], ["zoom"], labelZoom, 0.7, 17, 1, 19, 1.25],
      "icon-allow-overlap": true,
      "icon-ignore-placement": true,
      // The stop's letter on the plate ("S" of "Stop S"), when it has one.
      "text-field": ["step", ["zoom"], "", 15.5, ["coalesce", ["get", "l"], ""]],
      "text-size": ["interpolate", ["linear"], ["zoom"], 15.5, 8, 19, 11],
      "text-allow-overlap": true,
      "text-ignore-placement": true,
    },
    paint: { "text-color": BUS_LINE_COLOR },
  });
  map.addLayer({
    id: "bus-stop-labels",
    type: "symbol",
    source: "bus-stops",
    minzoom: STOP_NAME_ZOOM,
    layout: {
      visibility: "none",
      "text-field": ["get", "n"],
      "text-size": ["interpolate", ["linear"], ["zoom"], STOP_NAME_ZOOM, 10.5, 18, 12],
      "text-anchor": "top",
      "text-offset": [0, 0.9],
      "text-max-width": 9,
      "text-optional": true,
    },
    paint: { "text-color": "#1e293b", "text-halo-color": "#ffffff", "text-halo-width": 1.6 },
  });
  // The stop and the bus whose card is open: a halo around it (main.js
  // markBusSelection sets which).
  map.addLayer({
    id: "bus-stop-halo",
    type: "circle",
    source: "bus-stops",
    filter: ["==", ["get", "id"], ""],
    layout: { visibility: "none" },
    paint: { "circle-radius": 17, "circle-color": BRAND_HALO, "circle-opacity": 0.22, "circle-stroke-color": BRAND_HALO, "circle-stroke-width": 2, "circle-stroke-opacity": 0.9 },
  });
  map.addLayer({
    id: "bus-halo",
    type: "circle",
    source: "buses",
    filter: ["==", ["get", "id"], ""],
    layout: { visibility: "none" },
    paint: { "circle-radius": 22, "circle-color": BRAND_HALO, "circle-opacity": 0.22, "circle-stroke-color": BRAND_HALO, "circle-stroke-width": 2.5, "circle-stroke-opacity": 0.9 },
  });
  // The bus itself: a dot (the tap target at every zoom), under its chip.
  map.addLayer({
    id: "buses",
    type: "circle",
    source: "buses",
    minzoom: routesZoom,
    filter: inReach,
    layout: { visibility: "none" },
    paint: {
      "circle-radius": ["interpolate", ["linear"], ["zoom"], routesZoom, 3, busZoom, 3.5, BUS_CHIP_ZOOM, 5.5, 17, 8],
      "circle-color": lineColor,
      "circle-stroke-color": "#ffffff",
      "circle-stroke-width": 1.4,
      // Another route's bus while routes are chosen: faint, to tap and add.
      "circle-opacity": ["case", ["has", "dim"], 0.3, 1],
      "circle-stroke-opacity": ["case", ["has", "dim"], 0.3, 1],
    },
  });
  // The way it is heading: a small pointer off the chip's edge.
  map.addLayer({
    id: "bus-heading",
    type: "symbol",
    source: "buses",
    minzoom: busZoom,
    filter: ["all", ["has", "b"], ["!", ["has", "dim"]]],
    layout: {
      visibility: "none",
      "icon-image": "tr-arrow",
      "icon-size": ["interpolate", ["linear"], ["zoom"], busZoom, 0.3, BUS_CHIP_ZOOM, 0.42],
      "icon-rotate": ["get", "b"],
      "icon-rotation-alignment": "map",
      "icon-offset": [0, -42],
      "icon-allow-overlap": true,
      "icon-ignore-placement": true,
    },
    paint: { "icon-color": lineColor, "icon-halo-color": "#ffffff", "icon-halo-width": 1.5 },
  });
  // Its route number on a chip, on the bus.
  map.addLayer({
    id: "bus-labels",
    type: "symbol",
    source: "buses",
    // The route number on a badge from the buses' own zoom (where two
    // would overlap, one keeps its badge and the other its dot).
    minzoom: busZoom,
    filter: ["all", ["!=", ["get", "r"], ""], ["!", ["has", "dim"]]],
    layout: {
      visibility: "none",
      "text-field": ["get", "r"],
      "text-size": ["interpolate", ["linear"], ["zoom"], busZoom, 9.5, BUS_CHIP_ZOOM, 10.5, 17, 12.5],
      "text-allow-overlap": false,
      "icon-image": ["step", ["zoom"], ["concat", "bus-badge-", lineColor], BUS_CHIP_ZOOM, ["concat", "bus-chip-", lineColor]],
      "icon-text-fit": "both",
      "icon-text-fit-padding": [2, 4, 2, 4],
      "symbol-sort-key": ["case", chosen, 0, 1],
    },
    paint: { "text-color": "#ffffff" },
  });
}
