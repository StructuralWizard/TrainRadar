// Google's map under the page in the Android app (docs/plan-google-map.md).
// The native side is NativeMapPlugin.java.
//
// GoogleMapView implements the map interface (js/mapview.js) on Google's
// native map. The page keeps its MapLibre map, hidden, as the model: main.js
// and js/map.js define and change the layers there as before, and what the
// model would draw is mirrored natively:
// - the camera both ways: Google's gestures land in MapLibre when they stop;
//   the page's own moves (fly to, follow, fit) are animated natively;
// - touches: native code asks which element is under each new gesture; the
//   map's area gets it whole, the page's controls the rest;
// - layers: each mirrored layer's style is evaluated per feature
//   (js/mapstyle.js) and sent as compact arrays; native code draws points,
//   icons and labels on a canvas over the map and big line layers into
//   Google tile overlays;
// - taps: native code says which drawn features are under the finger; the
//   page hears MapLibre's "click" and its queries get those features.
// On the website, without a Maps key, without Google Play services, or with
// the switch off, nothing here runs and MapLibre draws as before.

import { MapView } from "./mapview.js";
import { LAYOUT, translate } from "./mapstyle.js";

/** A style with nothing to download: MapLibre only keeps the page's layers. */
export const HIDDEN_STYLE = {
  version: 8,
  sources: {},
  layers: [{ id: "background", type: "background", paint: { "background-color": "rgba(0,0,0,0)" } }],
};

/**
 * The layers drawn on Google's map so far (docs/plan-google-map.md step 2
 * moves them across group by group); a trailing * matches a prefix. The
 * others stay in the hidden model only.
 */
export const MIRRORED = [
  // 1. trains, their labels and arrows, the selection ring
  "trains",
  "trains-ring",
  "stopped-ring",
  "selected-ring",
  "train-labels",
  // 2. the network: track, lines (the Underground's too), the chosen
  // train's route, stations, their names, and Renfe's notices on them
  "track-*",
  "lines-casing",
  "lines",
  "lines-notice",
  "route",
  "route-stops",
  "route-labels",
  "stations-ld",
  "stations",
  "stations-ld-hit",
  "stations-hit",
  "station-labels-big",
  "station-labels",
  "incidents",
  // 3. buses: the buses, every route's line (a chosen route's in its
  // colour), route numbers along them, stops and their names, the open
  // bus's and stop's halo, and the shade where the routes are
  "bus-coverage",
  "bus-lines",
  "bus-line-labels",
  "bus-stops",
  "bus-stop-labels",
  "bus-stop-halo",
  "bus-halo",
  "buses",
  "bus-heading",
  "bus-labels",
  // 4. bike docks and their counts, and cab-ride routes (planned journeys
  // and the journey followed are drawn by "route" and the chosen bus routes)
  "bike-docks",
  "bike-docks-n",
  "cab-casing",
  "cab-line",
  "cab-stops",
  // 5. the other countries' outlines, and the overview of every country
  // zoomed out (outlines, networks, labels)
  "countries-other",
  "countries-line",
  "countries-all",
  "countries-all-line",
  "overview-net",
  "overview-labels",
  // From the trial: my position.
  "user",
  "user-accuracy",
];
export const isMirrored = (id, list = MIRRORED) => list.some((m) => (m.endsWith("*") ? id.startsWith(m.slice(0, -1)) : id === m));

/** Lines and fills with more vertices than this go to tile overlays. */
export const TILE_VERTICES = 3000;

const plugin = () => (typeof window !== "undefined" ? window.Capacitor?.Plugins?.NativeMap : undefined);
const FAILED = "native-map-failed";

/** Whether Google's map can be shown (Android, a key, Play services). */
export async function nativeMapAvailable() {
  const p = plugin();
  if (!p || !window.Capacitor?.isNativePlatform?.()) return false;
  try {
    if (sessionStorage.getItem(FAILED)) return false;
  } catch {
    // no session storage: try
  }
  try {
    return (await p.available()).available === true;
  } catch {
    return false;
  }
}

/** Little-endian float32s as base64: the compact form the bridge carries. */
export function floatsToBase64(floats) {
  const bytes = new Uint8Array(floats.buffer, floats.byteOffset, floats.byteLength);
  let s = "";
  for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000));
  return btoa(s);
}

/** Whether a touch on `el` belongs to the map (not to a control drawn over it). */
export function onMapArea(el, mapEl) {
  if (!el || !mapEl) return false;
  if (el === mapEl) return true;
  if (!mapEl.contains(el)) return false;
  return !el.closest?.(".maplibregl-ctrl, .maplibregl-popup, .maplibregl-marker");
}

/** GeoJSON (a collection, a feature or a geometry) as a list of features. */
export function featuresOf(data) {
  if (!data || typeof data !== "object") return [];
  if (data.type === "FeatureCollection") return data.features || [];
  if (data.type === "Feature") return [data];
  if (data.type) return [{ type: "Feature", properties: {}, geometry: data }];
  return [];
}

/** How a layer goes natively: on the canvas, or in tile overlays. */
export function modeOf(payload, sourceVertices = 0) {
  if (payload.kind === "heat" || payload.kind === "lineLabels") return "tile";
  // Decided per source: the canvas is drawn above every tile, so one small
  // layer of a big source (the high-speed track) on the canvas would cover
  // the layers MapLibre draws over it.
  if ((payload.kind === "lines" || payload.kind === "fills") && Math.max(payload.vertices, sourceVertices) > TILE_VERTICES) return "tile";
  return "canvas";
}

/** The vertices of a source's lines and shapes. */
export function vertexCount(features) {
  let n = 0;
  const walk = (c) => {
    if (typeof c[0] === "number") n++;
    else for (const x of c) walk(x);
  };
  for (const f of features) {
    const g = f?.geometry;
    if (g && g.type !== "Point" && g.type !== "MultiPoint" && g.coordinates) walk(g.coordinates);
  }
  return n;
}

/** The camera to send: MapLibre's, with its padding. Google's map fills the
 * screen; MapLibre's area may not (from 768 px it starts after the side
 * panel), so where that area begins is added to the padding: both maps
 * then centre on the same point. */
function cameraOf(map) {
  const c = map.getCenter();
  const p = map.getPadding();
  const r = map.getContainer().getBoundingClientRect();
  const padding = {
    left: p.left + r.left,
    top: p.top + r.top,
    right: p.right + Math.max(0, window.innerWidth - r.right),
    bottom: p.bottom + Math.max(0, window.innerHeight - r.bottom),
  };
  return { lng: c.lng, lat: c.lat, zoom: map.getZoom(), bearing: map.getBearing(), pitch: map.getPitch(), padding };
}

const near = (a, b, eps) => Math.abs(a - b) <= eps;

/**
 * The map interface on Google's map. `opts`: as MapView's (setBasemap,
 * setLanguage), and `mirrored` (layer ids, MIRRORED by default).
 */
export class GoogleMapView extends MapView {
  constructor(ml, opts = {}) {
    super(ml, opts);
    this._tap = null;
    this._moving = false;
    this._mirrored = opts.mirrored || MIRRORED;
    this.ready = attach(this, ml);
  }

  /** "standard" or "satellite": Google's normal map or its satellite one
   * (with labels). The model's own imagery isn't loaded: nobody sees it. */
  setBasemap(kind) {
    this._basemap = kind;
    this.ready.then(() => plugin()?.mapType({ type: kind === "satellite" ? "satellite" : "normal" })).catch(() => {});
  }

  /** Moving while Google's camera is (a gesture, a fly-to). */
  isMoving() {
    return !!this._moving || this.model.isMoving();
  }

  /** During a tap on Google's map, the features native code found under it
   * (for mirrored layers), and MapLibre's answer for the others. */
  queryRenderedFeatures(geometry, options) {
    const tap = this._tap;
    if (!tap) return this.model.queryRenderedFeatures(geometry, options);
    const layers = options?.layers;
    const native = tap.features.filter((f) => !layers || layers.includes(f.layer.id));
    const others = layers ? layers.filter((l) => !isMirrored(l, this._mirrored) && this.model.getLayer(l)) : null;
    const model = !layers ? [] : others.length ? this.model.queryRenderedFeatures(geometry, { ...options, layers: others }) : [];
    return [...native, ...model];
  }
}

async function attach(view, map) {
  const p = plugin();
  if (!p) return false;
  document.documentElement.classList.add("native-map");
  map.setMaxZoom(20);
  map.setMaxPitch(85);
  const ready = p.show({ ...cameraOf(map), minZoom: map.getMinZoom() });
  ready.catch(() => {
    try {
      sessionStorage.setItem(FAILED, "1");
    } catch {
      // reload anyway
    }
    location.reload();
  });

  // Calls to the native side wait for the map; a layer sent again before
  // its last version went replaces it (trains are redrawn 4 times a second).
  const pending = new Map();
  let draining = false;
  const drain = async () => {
    if (draining) return;
    draining = true;
    try {
      await ready;
      while (pending.size) {
        const [key, fn] = pending.entries().next().value;
        pending.delete(key);
        try {
          await fn();
        } catch (e) {
          console.warn("native map", key, e);
        }
      }
    } catch {
      // the map didn't start: the page reloads
    } finally {
      draining = false;
    }
  };
  const send = (key, fn) => {
    pending.delete(key);
    pending.set(key, fn);
    drain();
  };

  // ---- Camera: the page's moves happen at once in MapLibre (so main.js
  // sees where they end) and are animated by Google's map.
  const cam = map._camera || map;
  const orig = { jumpTo: cam.jumpTo.bind(cam), easeTo: cam.easeTo.bind(cam), flyTo: cam.flyTo.bind(cam) };
  let depth = 0;
  let applying = false;
  const sendCamera = (duration) => {
    const c = { ...cameraOf(map), duration };
    send("camera", () => p.camera(c));
  };
  for (const name of ["jumpTo", "easeTo", "flyTo"]) {
    cam[name] = (options = {}, eventData) => {
      if (applying || depth) return orig[name](options, eventData);
      depth++;
      let ms = 0;
      try {
        if (name === "jumpTo") orig.jumpTo(options, eventData);
        else {
          ms = options.animate === false ? 0 : Math.min(options.duration ?? (name === "flyTo" ? 1200 : 500), 2500);
          // easeTo, not flyTo: MapLibre's flyTo without animation drops `offset`.
          orig.easeTo({ ...options, animate: false }, eventData);
        }
      } finally {
        depth--;
      }
      sendCamera(ms);
      return cam;
    };
  }
  // While popups are open, MapLibre's camera follows every frame, quietly
  // (only "move", which popups listen to); the gesture's end still gives
  // main.js its "moveend".
  let quiet = false;
  let lastZoom = map.getZoom();
  p.addListener("move", (e) => {
    const tr = map._camera?.transform;
    if (!tr?.setCenter) return;
    try {
      tr.setCenter(new (map.getCenter().constructor)(e.lng, e.lat));
      tr.setZoom(e.zoom);
      tr.setBearing(e.bearing);
      tr.setPitch(e.pitch);
      quiet = true;
      map.fire("move", { originalEvent: { type: "native" } });
    } catch {
      // popups then catch up when the camera stops
    }
  });
  const popupWatch = new MutationObserver(() => {
    const on = !!mapEl.querySelector(".maplibregl-popup");
    if (on !== popupWatch.on) {
      popupWatch.on = on;
      p.trackMoves({ on }).catch(() => {});
    }
  });
  // Google's camera stopped: MapLibre follows (main.js hears "moveend").
  p.addListener("camera", (e) => {
    view._moving = false;
    const c = map.getCenter();
    const zoomed = !near(lastZoom, e.zoom, 1e-3);
    lastZoom = e.zoom;
    const moved = quiet;
    quiet = false;
    if (!moved && near(c.lng, e.lng, 1e-7) && near(c.lat, e.lat, 1e-7) && !zoomed && near(map.getBearing(), e.bearing, 0.01) && near(map.getPitch(), e.pitch, 0.01)) return;
    applying = true;
    try {
      orig.jumpTo({ center: [e.lng, e.lat], zoom: e.zoom, bearing: e.bearing, pitch: e.pitch });
    } finally {
      applying = false;
    }
    // Labels or icons that change with the zoom.
    if (zoomed) for (const [id, s] of sent) if (s.zoomText) mark(id);
  });
  // Google's camera moving (for isMoving); a drag, as MapLibre would say it
  // (it stops "Follow").
  p.addListener("moveStart", (e) => {
    view._moving = true;
    if (e.gesture) map.fire("dragstart", { originalEvent: { type: "native" } });
  });
  // A new gesture: on the map, or on something of the page's?
  const mapEl = map.getContainer();
  popupWatch.observe(mapEl, { childList: true, subtree: true });
  p.addListener("hit", (e) => {
    p.hitResult({ seq: e.seq, map: onMapArea(document.elementFromPoint(e.x, e.y), mapEl) });
  });

  // ---- Layers: the model's sources and layers, mirrored.
  const sources = new Map(); // source id → features
  const sent = new Map(); // layer id → { index, features, source, zoomText }
  const dirty = new Set();
  let order = null;
  let flushTimer = 0;
  const layerOrder = () => (order ??= map.getLayersOrder ? map.getLayersOrder() : map.getStyle().layers.map((l) => l.id));
  const mirrored = (id) => isMirrored(id, view._mirrored);
  const schedule = () => {
    if (!flushTimer) flushTimer = setTimeout(flush, 0);
  };
  const mark = (id) => {
    if (!mirrored(id)) return;
    dirty.add(id);
    schedule();
  };
  const markSource = (src) => {
    for (const id of layerOrder()) if (mirrored(id) && map.getLayer(id)?.source === src) dirty.add(id);
    schedule();
  };
  const remove = (id) => {
    if (!sent.has(id)) return;
    sent.delete(id);
    send(`layer:${id}`, () => p.removeLayer({ id }));
  };
  function flush() {
    flushTimer = 0;
    const ord = layerOrder();
    const zoom = map.getZoom();
    const vertices = new Map(); // per source, counted once a flush
    const verticesOf = (src, features) => {
      if (!vertices.has(src)) vertices.set(src, vertexCount(features));
      return vertices.get(src);
    };
    for (const id of dirty) {
      const L = map.getLayer(id);
      if (!L || map.getLayoutProperty(id, "visibility") === "none") {
        remove(id);
        continue;
      }
      const features = sources.get(L.source) || [];
      const spec = {
        type: L.type,
        minzoom: L.minzoom,
        maxzoom: L.maxzoom,
        filter: map.getFilter(id),
        get: (n) => (LAYOUT.has(n) ? map.getLayoutProperty(id, n) : map.getPaintProperty(id, n)),
      };
      let r = null;
      try {
        r = translate(spec, features, zoom);
      } catch (e) {
        console.warn("native map layer", id, e);
      }
      if (!r) {
        remove(id);
        continue;
      }
      const pl = r.payload;
      const payload = { ...pl, id, z: Math.max(0, ord.indexOf(id)), group: L.source, mode: modeOf(pl, pl.kind === "lines" || pl.kind === "fills" ? verticesOf(L.source, features) : 0), data: floatsToBase64(pl.data) };
      sent.set(id, { index: r.index, features, source: L.source, zoomText: !!pl.zoomText, type: L.type });
      send(`layer:${id}`, () => p.layer(payload));
    }
    dirty.clear();
  }
  const after = (name, fn) => {
    const o = map[name].bind(map);
    map[name] = (...a) => {
      const r = o(...a);
      try {
        fn(...a);
      } catch (e) {
        console.warn("native map", name, e);
      }
      return r;
    };
  };
  const setSourceData = (id, data) => {
    sources.set(id, featuresOf(data));
    markSource(id);
  };
  after("addSource", (id, spec) => {
    if (spec?.type !== "geojson") return;
    if (typeof spec.data === "string") {
      fetch(spec.data)
        .then((r) => r.json())
        .then((j) => setSourceData(id, j))
        .catch(() => {});
    } else setSourceData(id, spec.data);
  });
  after("addLayer", (spec) => {
    order = null;
    // Every layer's z changes with an insertion.
    for (const id of sent.keys()) dirty.add(id);
    mark(spec.id);
  });
  after("removeLayer", (id) => {
    order = null;
    remove(id);
  });
  after("moveLayer", () => {
    order = null;
    for (const id of sent.keys()) dirty.add(id);
    schedule();
  });
  after("setLayoutProperty", (id) => mark(id));
  after("setPaintProperty", (id) => mark(id));
  after("setFilter", (id) => mark(id));
  after("setLayerZoomRange", (id) => mark(id));
  const image = (name, img, opts = {}) => {
    const w = img.width;
    const h = img.height;
    const cv = document.createElement("canvas");
    cv.width = w;
    cv.height = h;
    const g = cv.getContext("2d");
    if (img.data) g.putImageData(new ImageData(new Uint8ClampedArray(img.data), w, h), 0, 0);
    else g.drawImage(img, 0, 0);
    const png = cv.toDataURL("image/png").split(",")[1];
    send(`image:${name}`, () => p.image({ name, png, sdf: !!opts.sdf, ratio: opts.pixelRatio || 1 }));
  };
  after("addImage", image);
  after("updateImage", (name, img) => image(name, img, { sdf: map.style?.getImage?.(name)?.sdf, pixelRatio: map.style?.getImage?.(name)?.pixelRatio }));
  // setData on any source the model holds.
  const getSource = map.getSource.bind(map);
  map.getSource = (id) => {
    const s = getSource(id);
    if (s && s.type === "geojson" && !s.__native) {
      const setData = s.setData.bind(s);
      s.setData = (d, ...rest) => {
        setSourceData(id, d);
        return setData(d, ...rest);
      };
      s.__native = true;
    }
    return s;
  };

  // ---- Taps: MapLibre's "click", with the features native code found.
  const Point = map.project([0, 0]).constructor;
  p.addListener("tap", (e) => {
    const features = [];
    for (const h of e.hits || []) {
      const s = sent.get(h.l);
      const f = s?.features[s.index[h.i]];
      if (!f) continue;
      features.push({ type: "Feature", id: f.id, properties: f.properties || {}, geometry: f.geometry, layer: { id: h.l, type: s.type }, source: s.source });
    }
    const r = mapEl.getBoundingClientRect();
    const point = new Point(e.x - r.left, e.y - r.top);
    view._tap = { features };
    try {
      // Where Google's map was tapped (MapLibre's own camera can differ when tilted).
      const lngLat = map.unproject(point);
      lngLat.lng = e.lng;
      lngLat.lat = e.lat;
      map.fire("click", { point, lngLat, originalEvent: { type: "native" } });
    } finally {
      view._tap = null;
    }
  });

  // Room for the page's controls: Google's logo above the credits strip,
  // and right of the map's buttons in left-handed mode.
  let insets = "";
  const sendInsets = () => {
    const strip = mapEl.querySelector(".maplibregl-ctrl-attrib")?.getBoundingClientRect();
    const fabs = document.getElementById("fabs")?.getBoundingClientRect();
    // The "Follow" chip sits bottom left, where the logo goes: above it then.
    const chip = document.getElementById("follow-chip");
    const chipTop = chip && !chip.hidden ? chip.getBoundingClientRect().top : Infinity;
    const top = Math.min(strip?.height ? strip.top : Infinity, chipTop);
    const bottom = Number.isFinite(top) ? Math.max(0, Math.round(window.innerHeight - top)) : 0;
    const left = document.body.classList.contains("lefty") && fabs?.width ? Math.round(fabs.right + 4) : 0;
    const key = `${left}|${bottom}`;
    if (key === insets) return;
    insets = key;
    send("ui", () => p.ui({ left, top: 0, right: 0, bottom }));
  };
  // Again once a sheet has finished sliding (the strip moves with it).
  const remeasure = () => {
    sendInsets();
    setTimeout(sendInsets, 400);
  };
  window.addEventListener("resize", remeasure);
  new MutationObserver(remeasure).observe(document.body, { attributes: true, attributeFilter: ["class", "data-sheet"] });
  const chipEl = document.getElementById("follow-chip");
  if (chipEl) new MutationObserver(remeasure).observe(chipEl, { attributes: true, attributeFilter: ["hidden"] });
  const stripEl = mapEl.querySelector(".maplibregl-ctrl-attrib");
  if (stripEl && window.ResizeObserver) new ResizeObserver(sendInsets).observe(stripEl);

  try {
    await ready;
    sendCamera(0);
    sendInsets();
    return true;
  } catch {
    return false;
  }
}
