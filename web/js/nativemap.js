// Google's map under the page in the Android app: the one-day trial of
// docs/plan-google-map.md (step 1). The native side is NativeMapPlugin.java.
//
// The page keeps its MapLibre map, hidden: main.js goes on asking it for the
// camera, the bounds and the features under a tap, and setting its sources.
// Here that map is tied to Google's:
// - the camera both ways: Google's gestures land in MapLibre when they stop;
//   the page's own moves (fly to a bus, my location) are animated natively;
// - touches: native code asks which element is under each new gesture; the
//   map's area gets it whole, the page's controls the rest;
// - what is drawn natively in the trial: the buses, the chosen routes' lines
//   and the user's position (only drawn, from the page's own fix).
// On the website, without a Maps key in the build, or without Google Play
// services, nothing here runs and MapLibre draws as before.

import { MapView } from "./mapview.js";

/** A style with nothing to download: MapLibre only keeps the page's layers. */
export const HIDDEN_STYLE = {
  version: 8,
  sources: {},
  layers: [{ id: "background", type: "background", paint: { "background-color": "rgba(0,0,0,0)" } }],
};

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

/**
 * The buses (js/buses.js busesGeoJson) for the native side: ids and route
 * numbers one per line, and per bus lon, lat, bearing (NaN unknown) and
 * style: the index of its colour in `palette` (0 the buses' red, then a
 * chosen route's), +100 when faint (another route's while routes are chosen).
 */
export function busesPayload(geojson, palette) {
  const features = geojson?.features || [];
  const f = new Float32Array(features.length * 4);
  const ids = [];
  const routes = [];
  let n = 0;
  for (const ft of features) {
    const [lon, lat] = ft.geometry?.coordinates || [];
    if (!Number.isFinite(lon) || !Number.isFinite(lat)) continue;
    const p = ft.properties || {};
    const c = p.c ? palette.indexOf(p.c) : 0;
    f[n * 4] = lon;
    f[n * 4 + 1] = lat;
    f[n * 4 + 2] = Number.isFinite(p.b) ? p.b : NaN;
    f[n * 4 + 3] = Math.max(0, c) + (p.dim ? 100 : 0);
    ids.push(String(p.id ?? "").replace(/\n/g, " "));
    routes.push(String(p.r ?? "").replace(/\n/g, " "));
    n++;
  }
  return { ids: ids.join("\n"), routes: routes.join("\n"), data: floatsToBase64(f.subarray(0, n * 4)), palette };
}

/** The chosen routes' lines (js/buses.js linesGeoJson: those with a colour `c`). */
export function linesPayload(geojson) {
  const out = [];
  for (const ft of geojson?.features || []) {
    const c = ft.properties?.c;
    const coords = ft.geometry?.type === "LineString" ? ft.geometry.coordinates : null;
    if (!c || !coords || coords.length < 2) continue;
    const f = new Float32Array(coords.length * 2);
    coords.forEach(([lon, lat], i) => {
      f[2 * i] = lon;
      f[2 * i + 1] = lat;
    });
    out.push({ color: c, data: floatsToBase64(f) });
  }
  return out;
}

/** Metres between two points (the accuracy circle's radius). */
export function metresBetween([lon1, lat1], [lon2, lat2]) {
  const r = Math.PI / 180;
  const dLat = (lat2 - lat1) * r;
  const dLon = (lon2 - lon1) * r;
  const a = Math.sin(dLat / 2) ** 2 + Math.cos(lat1 * r) * Math.cos(lat2 * r) * Math.sin(dLon / 2) ** 2;
  return 6371008.8 * 2 * Math.asin(Math.min(1, Math.sqrt(a)));
}

/** Whether a touch on `el` belongs to the map (not to a control drawn over it). */
export function onMapArea(el, mapEl) {
  if (!el || !mapEl) return false;
  if (el === mapEl) return true;
  if (!mapEl.contains(el)) return false;
  return !el.closest?.(".maplibregl-ctrl, .maplibregl-popup, .maplibregl-marker");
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
 * Put Google's map under the page and tie the MapLibre map to it. `opts`:
 * busZoom, labelZoom, palette (the buses' colour, then the routes').
 * Resolves false if the native map couldn't start (the page then reloads
 * once with its own map).
 */
export async function attachNativeMap(map, opts) {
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
  // Every call waits for the map, in order.
  let queue = ready;
  const send = (fn) => (queue = queue.then(fn).catch((e) => console.warn("native map", e)));

  // Camera: the page's moves happen at once in MapLibre (so main.js sees
  // where they end) and are animated by Google's map.
  const cam = map._camera || map;
  const orig = { jumpTo: cam.jumpTo.bind(cam), easeTo: cam.easeTo.bind(cam), flyTo: cam.flyTo.bind(cam) };
  let depth = 0;
  let applying = false;
  let lastSent = null;
  const sendCamera = (duration) => {
    const c = { ...cameraOf(map), duration };
    lastSent = c;
    send(() => p.camera(c));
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
  // Google's camera stopped: MapLibre follows (main.js hears "moveend").
  p.addListener("camera", (e) => {
    const c = map.getCenter();
    if (near(c.lng, e.lng, 1e-7) && near(c.lat, e.lat, 1e-7) && near(map.getZoom(), e.zoom, 1e-3) && near(map.getBearing(), e.bearing, 0.01) && near(map.getPitch(), e.pitch, 0.01)) return;
    applying = true;
    try {
      orig.jumpTo({ center: [e.lng, e.lat], zoom: e.zoom, bearing: e.bearing, pitch: e.pitch });
    } finally {
      applying = false;
    }
  });
  // A drag on Google's map, as MapLibre would say it (stops "Follow").
  p.addListener("moveStart", () => map.fire("dragstart", { originalEvent: { type: "native" } }));
  // A tap: MapLibre's "click" where MapLibre draws it (a bus: where the bus is).
  p.addListener("tap", (e) => {
    const at = e.bus ? [e.busLng, e.busLat] : [e.lng, e.lat];
    const point = map.project(at);
    map.fire("click", { point, lngLat: map.unproject(point), originalEvent: { type: "native" } });
  });
  // A new gesture: on the map, or on something of the page's?
  const mapEl = map.getContainer();
  p.addListener("hit", (e) => {
    p.hitResult({ seq: e.seq, map: onMapArea(document.elementFromPoint(e.x, e.y), mapEl) });
  });

  // Sources drawn natively: their data also goes to Google's map.
  let userAt = null;
  const hooks = {
    buses: (d) => send(() => p.buses({ ...busesPayload(d, opts.palette), busZoom: opts.busZoom, labelZoom: opts.labelZoom })),
    "bus-lines": (d) => send(() => p.lines({ lines: linesPayload(d) })),
    user: (d) => {
      userAt = d?.features?.[0]?.geometry?.coordinates || null;
      if (!userAt) send(() => p.position({}));
    },
    "user-accuracy": (d) => {
      const ring = d?.features?.[0]?.geometry?.coordinates?.[0];
      if (!userAt) return;
      const [lng, lat] = userAt;
      const accuracy = ring?.length ? metresBetween(userAt, ring[0]) : 0;
      send(() => p.position({ lng, lat, accuracy }));
    },
  };
  const getSource = map.getSource.bind(map);
  map.getSource = (id) => {
    const s = getSource(id);
    if (s && hooks[id] && !s.__native) {
      const setData = s.setData.bind(s);
      s.setData = (d, ...rest) => {
        hooks[id](d);
        return setData(d, ...rest);
      };
      s.__native = true;
    }
    return s;
  };
  try {
    await ready;
    // Moves made while the map started.
    if (lastSent) send(() => p.camera({ ...cameraOf(map), duration: 0 }));
    return true;
  } catch {
    return false;
  }
}

/**
 * The map interface (js/mapview.js) on Google's map: MapLibre, hidden, is
 * the model; what it would draw is drawn natively.
 */
export class GoogleMapView extends MapView {
  constructor(ml, opts = {}) {
    super(ml, opts);
    this.ready = attachNativeMap(ml, opts);
  }
}
