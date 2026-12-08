// MapLibre's styles for Google's map (docs/plan-google-map.md, step 2).
//
// The page's layers are defined once, for MapLibre (js/map.js). To draw them
// on Google's map, each layer's style expressions are evaluated here, per
// feature, and sent to the native side as compact arrays (js/nativemap.js,
// NativeMapPlugin.java). Only what js/map.js uses is supported.
//
// Values that depend on the zoom are sent for every whole zoom 0–22
// (MapLibre's zoom), so the native side can interpolate while the map is
// pinched without asking again. Features are grouped by the values of the
// properties their style reads, so a style is evaluated once per group, not
// once per feature.

/** MapLibre zooms sampled for zoom-dependent values (0–22). */
export const ZOOMS = 23;

const warned = new Set();
const warn = (what) => {
  if (warned.has(what)) return;
  warned.add(what);
  console.warn(`Google map: ${what} not supported`);
};

// ---------------------------------------------------------------------------
// Colours

const NAMED = { black: [0, 0, 0, 1], white: [255, 255, 255, 1], transparent: [0, 0, 0, 0], red: [255, 0, 0, 1], blue: [0, 0, 255, 1], green: [0, 128, 0, 1] };

/** A CSS colour as [r, g, b, a] (0–255, alpha 0–1), or null. */
export function parseColor(css) {
  if (Array.isArray(css)) return css;
  if (typeof css !== "string") return null;
  const s = css.trim().toLowerCase();
  if (NAMED[s]) return NAMED[s];
  let m = s.match(/^#([0-9a-f]{3,8})$/);
  if (m) {
    let h = m[1];
    if (h.length === 3 || h.length === 4) h = [...h].map((c) => c + c).join("");
    const n = parseInt(h.slice(0, 6), 16);
    const a = h.length === 8 ? parseInt(h.slice(6, 8), 16) / 255 : 1;
    return [(n >> 16) & 255, (n >> 8) & 255, n & 255, a];
  }
  m = s.match(/^rgba?\(([^)]+)\)$/);
  if (m) {
    const p = m[1].split(/[\s,/]+/).filter(Boolean).map(Number);
    return [p[0], p[1], p[2], p.length > 3 ? p[3] : 1];
  }
  m = s.match(/^hsla?\(([^)]+)\)$/);
  if (m) {
    const p = m[1].split(/[\s,/]+/).filter(Boolean).map((x) => parseFloat(x));
    const [h, sat, l] = [p[0] / 360, p[1] / 100, p[2] / 100];
    const q = l < 0.5 ? l * (1 + sat) : l + sat - l * sat;
    const pp = 2 * l - q;
    const f = (t) => {
      t = ((t % 1) + 1) % 1;
      return t < 1 / 6 ? pp + (q - pp) * 6 * t : t < 1 / 2 ? q : t < 2 / 3 ? pp + (q - pp) * (2 / 3 - t) * 6 : pp;
    };
    return [Math.round(f(h + 1 / 3) * 255), Math.round(f(h) * 255), Math.round(f(h - 1 / 3) * 255), p.length > 3 ? p[3] : 1];
  }
  warn(`colour ${css}`);
  return null;
}

/** A colour (and an opacity to multiply in) as a signed 32-bit ARGB int. */
export function argb(css, opacity = 1) {
  const c = parseColor(css);
  if (!c) return 0;
  const a = Math.max(0, Math.min(255, Math.round(c[3] * opacity * 255)));
  return ((a << 24) | ((c[0] & 255) << 16) | ((c[1] & 255) << 8) | (c[2] & 255)) | 0;
}

// ---------------------------------------------------------------------------
// Expressions

/**
 * Compile a MapLibre expression (or a legacy filter) into a function of
 * { p: properties, z: zoom, g: geometry type, id }. `info` collects what it
 * reads: info.props (Set of property names), info.zoom, info.geom, info.id.
 */
export function compile(expr, info = newInfo()) {
  return { fn: c(expr, info), info };
}

export const newInfo = () => ({ props: new Set(), zoom: false, geom: false, id: false });

const num = (v) => (typeof v === "number" ? v : Number(v));
const eq = (a, b) => a === b || (a == null && b == null);

function lerp(a, b, t) {
  if (typeof a === "number" && typeof b === "number") return a + (b - a) * t;
  const ca = typeof a === "string" ? parseColor(a) : null;
  const cb = typeof b === "string" ? parseColor(b) : null;
  if (ca && cb) return `rgba(${[0, 1, 2].map((i) => Math.round(ca[i] + (cb[i] - ca[i]) * t)).join(",")},${ca[3] + (cb[3] - ca[3]) * t})`;
  if (Array.isArray(a) && Array.isArray(b)) return a.map((x, i) => lerp(x, b[i], t));
  return t < 0.5 ? a : b;
}

function c(e, info) {
  if (e === null || e === undefined || typeof e !== "object") return () => e ?? null;
  if (!Array.isArray(e) || e.length === 0 || typeof e[0] !== "string") return () => e;
  const [op, ...a] = e;
  const legacyKey = (k) => {
    if (k === "$type") {
      info.geom = true;
      return (x) => x.g;
    }
    if (k === "$id") {
      info.id = true;
      return (x) => x.id ?? null;
    }
    info.props.add(k);
    return (x) => x.p[k] ?? null;
  };
  // Legacy filters: [op, "key", value…]
  const legacy = typeof a[0] === "string" && ["==", "!=", ">", ">=", "<", "<=", "in", "!in", "has", "!has"].includes(op) && !(op === "in" && a.length === 2 && Array.isArray(a[1]));
  switch (op) {
    case "literal":
      return () => a[0];
    case "get": {
      if (a.length > 1) warn("get from an object");
      info.props.add(a[0]);
      const k = a[0];
      return (x) => x.p[k] ?? null;
    }
    case "has": {
      info.props.add(a[0]);
      const k = a[0];
      return (x) => x.p[k] !== undefined;
    }
    case "!has": {
      info.props.add(a[0]);
      const k = a[0];
      return (x) => x.p[k] === undefined;
    }
    case "id":
      info.id = true;
      return (x) => x.id ?? null;
    case "zoom":
      info.zoom = true;
      return (x) => x.z;
    case "geometry-type":
      info.geom = true;
      return (x) => x.g;
    case "!": {
      const f = c(a[0], info);
      return (x) => !f(x);
    }
    case "==":
    case "!=":
    case ">":
    case ">=":
    case "<":
    case "<=": {
      const l = legacy ? legacyKey(a[0]) : c(a[0], info);
      const r = legacy ? () => a[1] : c(a[1], info);
      const cmp = {
        "==": (u, v) => eq(u, v),
        "!=": (u, v) => !eq(u, v),
        ">": (u, v) => u > v,
        ">=": (u, v) => u >= v,
        "<": (u, v) => u < v,
        "<=": (u, v) => u <= v,
      }[op];
      return (x) => cmp(l(x), r(x));
    }
    case "in":
    case "!in": {
      if (legacy) {
        const k = legacyKey(a[0]);
        const set = new Set(a.slice(1));
        return op === "in" ? (x) => set.has(k(x)) : (x) => !set.has(k(x));
      }
      const n = c(a[0], info);
      const h = c(a[1], info);
      return (x) => {
        const hay = h(x);
        const v = n(x);
        return typeof hay === "string" ? hay.includes(v) : Array.isArray(hay) ? hay.includes(v) : false;
      };
    }
    case "all": {
      const fs = a.map((y) => c(y, info));
      return (x) => fs.every((f) => f(x));
    }
    case "any": {
      const fs = a.map((y) => c(y, info));
      return (x) => fs.some((f) => f(x));
    }
    case "none": {
      const fs = a.map((y) => c(y, info));
      return (x) => !fs.some((f) => f(x));
    }
    case "case": {
      const conds = [];
      for (let i = 0; i + 1 < a.length; i += 2) conds.push([c(a[i], info), c(a[i + 1], info)]);
      const other = c(a[a.length - 1], info);
      return (x) => {
        for (const [k, v] of conds) if (k(x)) return v(x);
        return other(x);
      };
    }
    case "match": {
      const input = c(a[0], info);
      const arms = [];
      for (let i = 1; i + 1 < a.length; i += 2) arms.push([Array.isArray(a[i]) ? a[i] : [a[i]], c(a[i + 1], info)]);
      const other = c(a[a.length - 1], info);
      return (x) => {
        const v = input(x);
        for (const [labels, out] of arms) if (labels.includes(v)) return out(x);
        return other(x);
      };
    }
    case "coalesce": {
      const fs = a.map((y) => c(y, info));
      return (x) => {
        for (const f of fs) {
          const v = f(x);
          if (v !== null && v !== undefined) return v;
        }
        return null;
      };
    }
    case "concat": {
      const fs = a.map((y) => c(y, info));
      return (x) => fs.map((f) => String(f(x) ?? "")).join("");
    }
    case "format": {
      const fs = [];
      for (const y of a) if (!(y && typeof y === "object" && !Array.isArray(y))) fs.push(c(y, info));
      return (x) => fs.map((f) => String(f(x) ?? "")).join("");
    }
    case "to-string": {
      const f = c(a[0], info);
      return (x) => {
        const v = f(x);
        return v === null || v === undefined ? "" : String(v);
      };
    }
    case "to-number": {
      const fs = a.map((y) => c(y, info));
      return (x) => {
        for (const f of fs) {
          const v = Number(f(x));
          if (!Number.isNaN(v)) return v;
        }
        return 0;
      };
    }
    case "to-boolean": {
      const f = c(a[0], info);
      return (x) => !!f(x);
    }
    case "to-color":
    case "number":
    case "string":
    case "boolean":
    case "image": {
      const f = c(a[0], info);
      return (x) => f(x);
    }
    case "upcase":
    case "downcase": {
      const f = c(a[0], info);
      return op === "upcase" ? (x) => String(f(x) ?? "").toUpperCase() : (x) => String(f(x) ?? "").toLowerCase();
    }
    case "+":
    case "*":
    case "min":
    case "max": {
      const fs = a.map((y) => c(y, info));
      const red = { "+": (u, v) => u + v, "*": (u, v) => u * v, min: Math.min, max: Math.max }[op];
      return (x) => fs.map((f) => num(f(x))).reduce(red);
    }
    case "-":
    case "/":
    case "%": {
      const l = c(a[0], info);
      const r = a.length > 1 ? c(a[1], info) : null;
      if (op === "-" && !r) return (x) => -num(l(x));
      const f = { "-": (u, v) => u - v, "/": (u, v) => u / v, "%": (u, v) => u % v }[op];
      return (x) => f(num(l(x)), num(r(x)));
    }
    case "round":
    case "floor":
    case "ceil":
    case "abs":
    case "sqrt": {
      const f = c(a[0], info);
      const m = Math[op];
      return (x) => m(num(f(x)));
    }
    case "rgb":
    case "rgba": {
      const fs = a.map((y) => c(y, info));
      return (x) => {
        const v = fs.map((f) => num(f(x)));
        return `rgba(${v[0]},${v[1]},${v[2]},${v.length > 3 ? v[3] : 1})`;
      };
    }
    case "interpolate":
    case "interpolate-hcl":
    case "interpolate-lab": {
      const [type, input, ...stops] = a;
      const base = type?.[0] === "exponential" ? num(type[1]) : 1;
      const inp = c(input, info);
      const keys = [];
      const vals = [];
      for (let i = 0; i + 1 < stops.length; i += 2) {
        keys.push(num(stops[i]));
        vals.push(c(stops[i + 1], info));
      }
      return (x) => {
        const v = num(inp(x));
        if (!(v > keys[0])) return vals[0](x);
        const n = keys.length;
        if (v >= keys[n - 1]) return vals[n - 1](x);
        let i = 1;
        while (keys[i] < v) i++;
        const span = keys[i] - keys[i - 1];
        const d = v - keys[i - 1];
        const t = span === 0 ? 0 : base === 1 ? d / span : (base ** d - 1) / (base ** span - 1);
        return lerp(vals[i - 1](x), vals[i](x), t);
      };
    }
    case "step": {
      const inp = c(a[0], info);
      const first = c(a[1], info);
      const keys = [];
      const vals = [];
      for (let i = 2; i + 1 < a.length; i += 2) {
        keys.push(num(a[i]));
        vals.push(c(a[i + 1], info));
      }
      return (x) => {
        const v = num(inp(x));
        let out = first;
        for (let i = 0; i < keys.length; i++) if (v >= keys[i]) out = vals[i];
        return out(x);
      };
    }
    case "feature-state":
    case "heatmap-density":
    case "line-progress":
      return () => null;
    default:
      warn(`expression "${op}"`);
      return () => null;
  }
}

// ---------------------------------------------------------------------------
// Layers

/** Defaults of the properties read (MapLibre's). */
const DEFAULTS = {
  "circle-radius": 5,
  "circle-color": "#000000",
  "circle-opacity": 1,
  "circle-stroke-width": 0,
  "circle-stroke-color": "#000000",
  "circle-stroke-opacity": 1,
  "line-width": 1,
  "line-color": "#000000",
  "line-opacity": 1,
  "line-dasharray": null,
  "line-cap": "butt",
  "fill-color": "#000000",
  "fill-opacity": 1,
  "fill-outline-color": null,
  "icon-image": null,
  "icon-size": 1,
  "icon-rotate": 0,
  "icon-opacity": 1,
  "icon-offset": [0, 0],
  "icon-color": "#000000",
  "icon-halo-color": "rgba(0,0,0,0)",
  "icon-halo-width": 0,
  "icon-rotation-alignment": "auto",
  "icon-allow-overlap": false,
  "icon-ignore-placement": false,
  "icon-optional": false,
  "icon-text-fit": "none",
  "icon-text-fit-padding": [0, 0, 0, 0],
  "text-field": null,
  "text-size": 16,
  "text-color": "#000000",
  "text-halo-color": "rgba(0,0,0,0)",
  "text-halo-width": 0,
  "text-anchor": "center",
  "text-offset": [0, 0],
  "text-allow-overlap": false,
  "text-ignore-placement": false,
  "text-optional": false,
  "text-max-width": 10,
  "text-opacity": 1,
  "symbol-sort-key": null,
  "symbol-placement": "point",
  "symbol-spacing": 250,
  "heatmap-radius": 30,
  "heatmap-weight": 1,
  "heatmap-intensity": 1,
  "heatmap-opacity": 1,
  "heatmap-color": null,
};
export const LAYOUT = new Set(["line-cap", "icon-image", "icon-size", "icon-rotate", "icon-offset", "icon-rotation-alignment", "icon-allow-overlap", "icon-ignore-placement", "icon-optional", "icon-text-fit", "icon-text-fit-padding", "text-field", "text-size", "text-anchor", "text-offset", "text-allow-overlap", "text-ignore-placement", "text-optional", "text-max-width", "symbol-sort-key", "symbol-placement", "symbol-spacing"]);

/**
 * A layer as the native side draws it. `layer`: { id, type, minzoom,
 * maxzoom, get(name) → the property's value as set (expression, value or
 * undefined), filter }. `features`: GeoJSON features. `zoom`: MapLibre's
 * zoom now (for values sent once). Returns null when there is nothing to
 * draw, else { payload, index } where index[i] is the feature drawn as the
 * i-th item (for taps).
 */
export function translate(layer, features, zoom) {
  const kind = KINDS[layer.type];
  if (!kind) return null;
  const filter = layer.filter ? compile(layer.filter).fn : null;
  return kind(layer, features.filter((f) => f?.geometry), zoom, filter);
}

/** The compiled properties of a layer, and the property names they read. */
function props(layer, names) {
  const info = newInfo();
  const out = {};
  for (const n of names) {
    const v = layer.get(n);
    out[n] = c(v === undefined ? DEFAULTS[n] : v, info);
    out[n].zoom = depends(v, "zoom");
  }
  return { p: out, info };
}

/** Whether an expression contains an operator. */
function depends(v, op) {
  if (!Array.isArray(v)) return false;
  if (v[0] === op) return true;
  return v.some((y) => depends(y, op));
}

const baseType = (t) => (t || "").replace(/^Multi/, "");
const ctxOf = (f, z) => ({ p: f.properties || {}, z, g: baseType(f.geometry.type), id: f.id ?? null });

/** A value for every zoom when it depends on the zoom, else once. */
function sampled(fn, ctx, map = (v) => v) {
  if (!fn.zoom) return map(fn(ctx));
  const out = new Array(ZOOMS);
  for (let z = 0; z < ZOOMS; z++) out[z] = map(fn({ ...ctx, z }));
  return out;
}

/** A colour value for every zoom (or once), times an opacity property. */
function colourSampled(colorFn, opacityFn, ctx) {
  if (!colorFn.zoom && !opacityFn?.zoom) return argb(colorFn(ctx), opacityFn ? num(opacityFn(ctx)) : 1);
  const out = new Array(ZOOMS);
  for (let z = 0; z < ZOOMS; z++) {
    const x = { ...ctx, z };
    out[z] = argb(colorFn(x), opacityFn ? num(opacityFn(x)) : 1);
  }
  return out;
}

/** Group features by what their style reads: one style per group. */
function styler(info, make) {
  const styles = [];
  const byKey = new Map();
  const keys = [...info.props];
  return (f, ctx) => {
    let k = keys.map((n) => JSON.stringify(ctx.p[n] ?? null)).join("|");
    if (info.geom) k += `|${ctx.g}`;
    if (info.id) k += `|${ctx.id}`;
    let i = byKey.get(k);
    if (i === undefined) {
      i = styles.length;
      styles.push(make(ctx));
      byKey.set(k, i);
    }
    return { i, styles };
  };
}

/** Each point of a feature (a line's or polygon's middle for points layers). */
function pointsOf(g) {
  switch (g.type) {
    case "Point":
      return [g.coordinates];
    case "MultiPoint":
      return g.coordinates;
    case "LineString":
      return g.coordinates.length ? [g.coordinates[Math.floor(g.coordinates.length / 2)]] : [];
    case "Polygon":
      return g.coordinates[0]?.length ? [centroid(g.coordinates[0])] : [];
    default:
      return [];
  }
}
const centroid = (ring) => {
  let x = 0;
  let y = 0;
  for (const [a, b] of ring) (x += a), (y += b);
  return [x / ring.length, y / ring.length];
};

/** Each line of a feature (polygon rings too). */
function linesOf(g) {
  switch (g.type) {
    case "LineString":
      return [g.coordinates];
    case "MultiLineString":
    case "Polygon":
      return g.coordinates;
    case "MultiPolygon":
      return g.coordinates.flat();
    default:
      return [];
  }
}

/** Each polygon of a feature, as rings. */
function polygonsOf(g) {
  if (g.type === "Polygon") return [g.coordinates];
  if (g.type === "MultiPolygon") return g.coordinates;
  return [];
}

/** Grows a Float32Array as numbers are pushed. */
class Floats {
  constructor(n = 1024) {
    this.a = new Float32Array(n);
    this.n = 0;
  }
  push(...v) {
    if (this.n + v.length > this.a.length) {
      const b = new Float32Array(Math.max(this.a.length * 2, this.n + v.length));
      b.set(this.a);
      this.a = b;
    }
    for (const x of v) this.a[this.n++] = x;
  }
  done() {
    return this.a.subarray(0, this.n);
  }
}

const zoomRange = (layer) => ({ minzoom: layer.minzoom ?? 0, maxzoom: layer.maxzoom ?? 24 });

const CIRCLE = ["circle-radius", "circle-color", "circle-opacity", "circle-stroke-width", "circle-stroke-color", "circle-stroke-opacity"];
const SYMBOL = ["icon-image", "icon-size", "icon-opacity", "icon-offset", "icon-color", "icon-halo-color", "icon-halo-width", "icon-rotation-alignment", "icon-allow-overlap", "icon-ignore-placement", "icon-optional", "icon-text-fit", "icon-text-fit-padding", "text-size", "text-color", "text-halo-color", "text-halo-width", "text-anchor", "text-offset", "text-allow-overlap", "text-ignore-placement", "text-optional", "text-max-width", "text-opacity"];

function circles(layer, features, zoom, filter) {
  const { p, info } = props(layer, CIRCLE);
  const style = styler(info, (x) => ({
    t: "c",
    r: sampled(p["circle-radius"], x, num),
    fill: colourSampled(p["circle-color"], p["circle-opacity"], x),
    sw: sampled(p["circle-stroke-width"], x, num),
    stroke: colourSampled(p["circle-stroke-color"], p["circle-stroke-opacity"], x),
  }));
  const data = new Floats();
  const keys = [];
  const index = [];
  let styles = [];
  features.forEach((f, fi) => {
    const x = ctxOf(f, zoom);
    if (filter && !filter(x)) return;
    const s = style(f, x);
    styles = s.styles;
    for (const [lon, lat] of pointsOf(f.geometry)) {
      data.push(lon, lat, s.i, NaN, 0);
      keys.push(keyOf(f, fi));
      index.push(fi);
    }
  });
  if (!index.length) return null;
  return { payload: { kind: "points", ...zoomRange(layer), styles, data: data.done(), keys: keys.join("\n"), texts: "" }, index };
}

const keyOf = (f, i) => String(f.id ?? f.properties?.id ?? f.properties?.i ?? i).replace(/\n/g, " ");

function symbols(layer, features, zoom, filter) {
  if ((layer.get("symbol-placement") ?? "point") !== "point") return lineLabels(layer, features, zoom, filter);
  const { p, info } = props(layer, SYMBOL);
  const textInfo = newInfo();
  const text = c(layer.get("text-field") ?? null, textInfo);
  const iconInfo = newInfo();
  const iconName = c(layer.get("icon-image") ?? null, iconInfo);
  const rotInfo = newInfo();
  const rot = c(layer.get("icon-rotate") ?? 0, rotInfo);
  const sortV = layer.get("symbol-sort-key");
  const sort = sortV === undefined ? null : c(sortV, newInfo());
  // The icon's name is part of the style.
  for (const n of iconInfo.props) info.props.add(n);
  info.geom ||= iconInfo.geom;
  const style = styler(info, (x) => ({
    t: "s",
    icon: iconName(x) || "",
    isz: sampled(p["icon-size"], x, num),
    iop: sampled(p["icon-opacity"], x, num),
    ioff: p["icon-offset"](x) || [0, 0],
    icol: colourSampled(p["icon-color"], null, x),
    ihalo: colourSampled(p["icon-halo-color"], null, x),
    ihw: sampled(p["icon-halo-width"], x, num),
    ialign: p["icon-rotation-alignment"](x) || "auto",
    iallow: !!p["icon-allow-overlap"](x),
    iignore: !!p["icon-ignore-placement"](x),
    iopt: !!p["icon-optional"](x),
    fit: p["icon-text-fit"](x) || "none",
    fitpad: p["icon-text-fit-padding"](x) || [0, 0, 0, 0],
    tsz: sampled(p["text-size"], x, num),
    tcol: colourSampled(p["text-color"], p["text-opacity"], x),
    thalo: colourSampled(p["text-halo-color"], p["text-opacity"], x),
    thw: sampled(p["text-halo-width"], x, num),
    anchor: p["text-anchor"](x) || "center",
    toff: p["text-offset"](x) || [0, 0],
    tallow: !!p["text-allow-overlap"](x),
    tignore: !!p["text-ignore-placement"](x),
    topt: !!p["text-optional"](x),
    tmaxw: num(p["text-max-width"](x)),
  }));
  const data = new Floats();
  const keys = [];
  const texts = [];
  const index = [];
  let styles = [];
  features.forEach((f, fi) => {
    const x = ctxOf(f, zoom);
    if (filter && !filter(x)) return;
    const s = style(f, x);
    styles = s.styles;
    const tx = text(x);
    // Line breaks in a label travel as U+2029 (texts go one per line).
    const label = tx === null || tx === undefined ? "" : String(tx).replace(/\n/g, " ");
    const r = num(rot(x));
    const k = sort ? num(sort(x)) : 0;
    if (!label && !styles[s.i].icon) return;
    for (const [lon, lat] of pointsOf(f.geometry)) {
      data.push(lon, lat, s.i, Number.isFinite(r) ? r : 0, Number.isFinite(k) ? k : 0);
      keys.push(keyOf(f, fi));
      texts.push(label);
      index.push(fi);
    }
  });
  if (!index.length) return null;
  return {
    payload: { kind: "points", ...zoomRange(layer), styles, data: data.done(), keys: keys.join("\n"), texts: texts.join("\n"), zoomText: textInfo.zoom || iconInfo.zoom },
    index,
  };
}

function lineLabels(layer, features, zoom, filter) {
  const { p, info } = props(layer, ["text-size", "text-color", "text-halo-color", "text-halo-width", "text-opacity"]);
  const text = c(layer.get("text-field") ?? null, newInfo());
  const style = styler(info, (x) => ({
    t: "l",
    tsz: sampled(p["text-size"], x, num),
    tcol: colourSampled(p["text-color"], p["text-opacity"], x),
    thalo: colourSampled(p["text-halo-color"], p["text-opacity"], x),
    thw: sampled(p["text-halo-width"], x, num),
  }));
  const data = new Floats();
  const texts = [];
  const index = [];
  let styles = [];
  features.forEach((f, fi) => {
    const x = ctxOf(f, zoom);
    if (filter && !filter(x)) return;
    const label = String(text(x) ?? "").replace(/\n/g, " ");
    if (!label) return;
    const parts = linesOf(f.geometry).filter((l) => l.length > 1);
    if (!parts.length) return;
    const s = style(f, x);
    styles = s.styles;
    data.push(s.i, parts.length);
    for (const l of parts) {
      data.push(l.length);
      for (const [lon, lat] of l) data.push(lon, lat);
    }
    texts.push(label);
    index.push(fi);
  });
  if (!index.length) return null;
  return { payload: { kind: "lineLabels", ...zoomRange(layer), spacing: num(layer.get("symbol-spacing") ?? 250), styles, data: data.done(), texts: texts.join("\n") }, index };
}

function lines(layer, features, zoom, filter) {
  const { p, info } = props(layer, ["line-width", "line-color", "line-opacity", "line-dasharray", "line-cap"]);
  const style = styler(info, (x) => ({
    t: "ln",
    w: sampled(p["line-width"], x, num),
    col: colourSampled(p["line-color"], p["line-opacity"], x),
    dash: p["line-dasharray"](x) || null,
    cap: p["line-cap"](x) || "butt",
  }));
  const data = new Floats();
  const index = [];
  let styles = [];
  let vertices = 0;
  features.forEach((f, fi) => {
    const x = ctxOf(f, zoom);
    if (filter && !filter(x)) return;
    const parts = linesOf(f.geometry).filter((l) => l.length > 1);
    if (!parts.length) return;
    const s = style(f, x);
    styles = s.styles;
    data.push(s.i, parts.length);
    for (const l of parts) {
      data.push(l.length);
      for (const [lon, lat] of l) data.push(lon, lat);
      vertices += l.length;
    }
    index.push(fi);
  });
  if (!index.length) return null;
  return { payload: { kind: "lines", ...zoomRange(layer), styles, data: data.done(), vertices }, index };
}

function fills(layer, features, zoom, filter) {
  const { p, info } = props(layer, ["fill-color", "fill-opacity", "fill-outline-color"]);
  const style = styler(info, (x) => ({
    t: "f",
    col: colourSampled(p["fill-color"], p["fill-opacity"], x),
    out: p["fill-outline-color"](x) ? colourSampled(p["fill-outline-color"], p["fill-opacity"], x) : 0,
  }));
  const data = new Floats();
  const index = [];
  let styles = [];
  let vertices = 0;
  features.forEach((f, fi) => {
    const x = ctxOf(f, zoom);
    if (filter && !filter(x)) return;
    for (const rings of polygonsOf(f.geometry)) {
      const s = style(f, x);
      styles = s.styles;
      data.push(s.i, rings.length);
      for (const r of rings) {
        data.push(r.length);
        for (const [lon, lat] of r) data.push(lon, lat);
        vertices += r.length;
      }
      index.push(fi);
    }
  });
  if (!index.length) return null;
  return { payload: { kind: "fills", ...zoomRange(layer), styles, data: data.done(), vertices }, index };
}

function heatmap(layer, features, zoom, filter) {
  const { p } = props(layer, ["heatmap-radius", "heatmap-weight", "heatmap-intensity", "heatmap-opacity"]);
  const colorExpr = layer.get("heatmap-color");
  const ramp = [];
  if (Array.isArray(colorExpr)) {
    const f = compile(colorExpr).fn;
    // heatmap-density is the input: sample it by replacing the operator.
    const g = compile(JSON.parse(JSON.stringify(colorExpr).replace('["heatmap-density"]', '["get","__d"]'))).fn;
    for (let i = 0; i <= 16; i++) ramp.push(argb(g({ p: { __d: i / 16 }, z: zoom, g: "Point" }) ?? f({ p: {}, z: zoom })));
  }
  const data = new Floats();
  const index = [];
  const x0 = { p: {}, z: zoom, g: "Point", id: null };
  features.forEach((f, fi) => {
    const x = ctxOf(f, zoom);
    if (filter && !filter(x)) return;
    const w = num(p["heatmap-weight"](x));
    for (const [lon, lat] of pointsOf(f.geometry)) {
      data.push(lon, lat, Number.isFinite(w) ? w : 1);
      index.push(fi);
    }
  });
  if (!index.length) return null;
  return {
    payload: {
      kind: "heat",
      ...zoomRange(layer),
      styles: [{ t: "h", r: sampled(p["heatmap-radius"], x0, num), k: sampled(p["heatmap-intensity"], x0, num), op: sampled(p["heatmap-opacity"], x0, num), ramp }],
      data: data.done(),
      vertices: index.length,
    },
    index,
  };
}

const KINDS = { circle: circles, symbol: symbols, line: lines, fill: fills, heatmap };
