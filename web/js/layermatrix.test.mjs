import { test } from "node:test";
import assert from "node:assert/strict";
import { anyOn, classRow, classStationRows, fullMatrix, loadMatrix, rowsFor, storeMatrix, ukLineRow, ukStationRows, ukTrainRow } from "./layermatrix.js";

test("the rows: by kind of service; the UK's own, TfL's once loaded", () => {
  assert.deepEqual(rowsFor("es"), ["commuter", "av", "ld", "md"]);
  assert.deepEqual(rowsFor("fr"), ["commuter", "av", "ld", "md"]);
  assert.deepEqual(rowsFor("uk"), ["nr", "lo", "xr"]);
  assert.deepEqual(rowsFor("uk", true), ["nr", "lo", "xr", "tube", "dlr", "tram"]);
});

test("the choices kept on the device: only the cells turned off", () => {
  const rows = rowsFor("uk", true);
  const m = fullMatrix(rows);
  assert.equal(storeMatrix(m), "{}");
  m.tube.l = false;
  m.tube.t = false;
  m.nr.s = false;
  const kept = storeMatrix(m);
  assert.equal(kept, '{"nr":"s","tube":"lt"}');
  assert.deepEqual(loadMatrix(kept, rows), m);
  assert.deepEqual(loadMatrix(null, rows), fullMatrix(rows));
  assert.deepEqual(loadMatrix("not json", rows), fullMatrix(rows));
  // A row kept from another country is ignored.
  assert.deepEqual(loadMatrix('{"av":"l"}', rows), fullMatrix(rows));
});

test("the old Underground switch, off: TfL's three rows start off", () => {
  const m = loadMatrix(null, rowsFor("uk", true), true);
  assert.deepEqual(m.tube, { l: false, s: false, t: false });
  assert.deepEqual(m.dlr, { l: false, s: false, t: false });
  assert.deepEqual(m.tram, { l: false, s: false, t: false });
  assert.deepEqual(m.nr, { l: true, s: true, t: true });
  // A matrix already kept wins over the old switch.
  assert.ok(loadMatrix("{}", rowsFor("uk", true), true).tube.l);
});

test("any cell of a column on", () => {
  const m = fullMatrix(["a", "b"]);
  m.a.s = false;
  assert.ok(anyOn(m, "s"));
  assert.ok(!anyOn(m, "s", ["a"]));
  m.b.s = false;
  assert.ok(!anyOn(m, "s"));
});

test("a train's row by its flags", () => {
  assert.equal(classRow(8), "commuter");
  assert.equal(classRow(16 | 1), "av");
  assert.equal(classRow(32), "md");
  assert.equal(classRow(0), "ld");
});

test("a station's rows by what calls there", () => {
  assert.deepEqual(classStationRows(16 | 64, 1, true), ["av", "ld"]);
  assert.deepEqual(classStationRows(8 | 32, 3, true), ["commuter", "md"]);
  assert.deepEqual(classStationRows(0, 2, true), ["commuter"], "Cercanías, its network not loaded yet");
  assert.deepEqual(classStationRows(0, 1, true), ["av", "ld", "md"], "long distance, kind not known yet");
  assert.deepEqual(classStationRows(0, 3, true), ["commuter", "av", "ld", "md"]);
  assert.deepEqual(classStationRows(64, 2, false), ["ld"], "outside Spain the Cercanías bit means nothing");
  assert.deepEqual(classStationRows(0, 2, false), ["commuter"], "nothing known: the first row");
});

test("the UK: lines, trains and stations by row", () => {
  assert.equal(ukLineRow("uk-tfl", "Bakerloo"), "tube");
  assert.equal(ukLineRow("uk-tfl", "DLR"), "dlr");
  assert.equal(ukLineRow("uk-tfl", "Trams"), "tram");
  assert.equal(ukLineRow("uk", "LO"), "lo");
  assert.equal(ukLineRow("uk", "XR"), "xr");
  assert.equal(ukLineRow("uk", "SW"), "nr");
  assert.equal(ukLineRow("ni", "Bangor"), "nr");
  assert.equal(ukTrainRow("tfl:123", "Victoria"), "tube");
  assert.equal(ukTrainRow("tfl:9", "DLR"), "dlr");
  assert.equal(ukTrainRow("W33939:2026-05-18:P", "LO"), "lo");
  assert.equal(ukTrainRow("W33939:2026-05-18:P", "VT"), "nr");
  assert.deepEqual(ukStationRows("940GZZLUOXC", ""), ["tube"]);
  assert.deepEqual(ukStationRows("940GZZDLBNK", ""), ["dlr"]);
  assert.deepEqual(ukStationRows("940GZZCRWIM", ""), ["tram"]);
  assert.deepEqual(ukStationRows("STFD", "uk|LE,uk|LO,uk|XR"), ["nr", "lo", "xr"]);
  assert.deepEqual(ukStationRows("HKNYCEN", "uk|LO"), ["lo"]);
  assert.deepEqual(ukStationRows("PENZNCE", ""), ["nr"], "nothing known: National Rail");
});
