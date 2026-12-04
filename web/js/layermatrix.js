// The layers sheet's matrix: one row per kind of service (Cercanías, high
// speed…; in the UK: National Rail, Overground, Elizabeth line, Underground,
// DLR, Trams), one column each for its lines, stations and trains. Pure
// functions: which row a line, a station or a train belongs to, and the
// choices kept on the device.

/** The columns: lines, stations, trains. */
export const COLS = ["l", "s", "t"];

/** The rows of a country's matrix. `tfl`: the UK with TfL's data loaded. */
export function rowsFor(country, tfl = false) {
  if (country === "uk") return tfl ? ["nr", "lo", "xr", "tube", "dlr", "tram"] : ["nr", "lo", "xr"];
  return ["commuter", "av", "ld", "md"];
}
/** TfL's own rows (region uk-tfl). */
export const TFL_ROWS = ["tube", "dlr", "tram"];

/** Every cell on. */
export function fullMatrix(rows) {
  return Object.fromEntries(rows.map((r) => [r, { l: true, s: true, t: true }]));
}

/** The matrix kept on the device (JSON of the cells turned off: {"tube":"lt"}),
 * every other cell on. `tflOff`: the old single switch was off. */
export function loadMatrix(stored, rows, tflOff = false) {
  const m = fullMatrix(rows);
  let off = null;
  try {
    off = stored ? JSON.parse(stored) : null;
  } catch {
    off = null;
  }
  if (off && typeof off === "object") {
    for (const r of rows) for (const c of COLS) if (typeof off[r] === "string" && off[r].includes(c)) m[r][c] = false;
  } else if (tflOff) {
    for (const r of TFL_ROWS) if (m[r]) m[r] = { l: false, s: false, t: false };
  }
  return m;
}

/** What to keep: only the cells turned off. */
export function storeMatrix(m) {
  const off = {};
  for (const [r, cells] of Object.entries(m)) {
    const s = COLS.filter((c) => !cells[c]).join("");
    if (s) off[r] = s;
  }
  return JSON.stringify(off);
}

/** Is any cell of the column on (among `rows`, default all)? */
export const anyOn = (m, col, rows = Object.keys(m)) => rows.some((r) => m[r]?.[col]);

/** Train flags' bits (engine FLAG_*; 64 only in a station's kinds). */
const COMMUTER = 8;
const HIGH_SPEED = 16;
const MEDIUM = 32;
const LONG = 64;

/** The row of a train by its flags (Spain and the countries by kind). */
export function classRow(flags) {
  return flags & COMMUTER ? "commuter" : flags & HIGH_SPEED ? "av" : flags & MEDIUM ? "md" : "ld";
}

/** The rows of a station by kind: what calls there (the engine's `kinds`),
 * and in Spain its Cercanías bit (`services` 2: known before any network's
 * timetable is loaded). A station nothing is known about goes with the
 * first row, so it can still be shown and hidden. */
export function classStationRows(kinds, services, spain) {
  const rows = [];
  if (kinds & COMMUTER || (spain && services & 2)) rows.push("commuter");
  if (kinds & HIGH_SPEED) rows.push("av");
  if (kinds & LONG) rows.push("ld");
  if (kinds & MEDIUM) rows.push("md");
  // Spain, before the national timetable says which: its long-distance bit.
  if (spain && !(kinds & (HIGH_SPEED | LONG | MEDIUM)) && services & 1) rows.push("av", "ld", "md");
  return rows.length ? rows : ["commuter"];
}

/** The UK row of a line: TfL's region by its name, National Rail's by its
 * operator (LO the Overground, XR the Elizabeth line). */
export function ukLineRow(region, line) {
  if (region === "uk-tfl") return line === "DLR" ? "dlr" : line === "Trams" ? "tram" : "tube";
  return line === "LO" ? "lo" : line === "XR" ? "xr" : "nr";
}

/** The UK row of a train: TfL's trip ids start "tfl:". */
export function ukTrainRow(key, route) {
  return ukLineRow(typeof key === "string" && key.startsWith("tfl:") ? "uk-tfl" : "uk", route);
}

/** The UK rows of a station: TfL's own by their NaPTAN ids (940GZZDL the
 * DLR, 940GZZCR the trams, any other 940G the Underground); National Rail's
 * by the lines that call there ("uk|LO,uk|SW": the engine's `lines`). */
export function ukStationRows(id, lines) {
  if (typeof id === "string" && id.startsWith("940G")) return [id.startsWith("940GZZDL") ? "dlr" : id.startsWith("940GZZCR") ? "tram" : "tube"];
  const rows = new Set();
  for (const l of String(lines || "").split(",")) {
    const i = l.indexOf("|");
    if (i > 0 && l.slice(0, i) !== "uk-tfl") rows.add(ukLineRow(l.slice(0, i), l.slice(i + 1)));
  }
  return rows.size ? [...rows] : ["nr"];
}
