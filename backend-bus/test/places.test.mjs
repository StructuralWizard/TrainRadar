import { test } from "node:test";
import assert from "node:assert/strict";
import { matchNames, matchPostcode, nameKeyOf, nameKeysOf, placeWords, postcodeOf, searchPlaces } from "../src/places.js";

test("a postcode typed, whole or in part", () => {
  assert.deepEqual(postcodeOf("sw1a 1aa"), { outward: "SW1A", inward: "1AA" });
  assert.deepEqual(postcodeOf("SW1A1AA"), { outward: "SW1A", inward: "1AA" });
  assert.deepEqual(postcodeOf("m1 1ae"), { outward: "M1", inward: "1AE" });
  assert.deepEqual(postcodeOf("M11AE"), { outward: "M1", inward: "1AE" }, "split three from the end");
  assert.deepEqual(postcodeOf("s6 3"), { outward: "S6", inward: "3" });
  assert.deepEqual(postcodeOf("EC1A"), { outward: "EC1A", inward: "" });
  assert.equal(postcodeOf("High Street"), null);
  assert.equal(postcodeOf("A1 road"), null);
});

test("the list a name is looked up in", () => {
  assert.deepEqual(placeWords("St John's Road, Sheffield"), ["st", "johns", "road", "sheffield"]);
  assert.equal(nameKeyOf(["high", "street"]), "hig");
  assert.equal(nameKeyOf(["the", "avenue"]), "ave", "common words only: the longest");
  assert.deepEqual(nameKeysOf(["meadow", "street", "sheffield"]), ["mea", "she"], "as typed: the name first, then its town");
  assert.deepEqual(nameKeysOf(["sheffield", "meadow", "st"]), ["she", "mea"]);
  assert.equal(nameKeyOf(["a1"]), null);
});

const PC = [["", -14100, 5150100], ["1AA", -14159, 5150101], ["1AB", -14170, 5150110], ["2AA", -12760, 5150350]];
const NAMES = [
  ["Meadow Street", 3, "Sheffield", -147900, 5338700],
  ["Meadow Street", 3, "Bristol", -258500, 5145800],
  ["Meadowhall", 1, "Sheffield", -141200, 5341400],
  ["Meadow", 0, "", -10000, 5200000],
  ["Royal Meadow Hospital", 2, "Leeds", -154000, 5380000],
];

test("postcodes: the unit, the units that start as typed, the outward code", () => {
  assert.deepEqual(matchPostcode(PC, { outward: "SW1A", inward: "1AA" }), [["SW1A 1AA", 4, "", -0.14159, 51.50101]]);
  assert.deepEqual(matchPostcode(PC, { outward: "SW1A", inward: "1" }).map((p) => p[0]), ["SW1A 1AA", "SW1A 1AB"]);
  assert.deepEqual(matchPostcode(PC, { outward: "SW1A", inward: "" }), [["SW1A", 4, "", -0.141, 51.501]]);
  assert.deepEqual(matchPostcode(PC, { outward: "SW1A", inward: "9ZZ" }).map((p) => p[0]), ["SW1A"], "an unknown unit: the outward code");
});

test("names: every word typed starts a word of the name or its town", () => {
  const got = (q, near) => matchNames(NAMES, placeWords(q), near).map((p) => `${p[0]}${p[2] ? `, ${p[2]}` : ""}`);
  assert.deepEqual(got("meadow street sheffield"), ["Meadow Street, Sheffield"]);
  assert.deepEqual(got("meadow st"), ["Meadow Street, Bristol", "Meadow Street, Sheffield"]);
  assert.equal(got("meadow")[0], "Meadow", "a town typed in full comes first");
  assert.equal(got("meadow", [-2.58, 51.45])[1], "Meadow Street, Bristol", "then the nearest");
  assert.equal(got("meadow", [-1.47, 53.38])[1], "Meadow Street, Sheffield");
  assert.deepEqual(got("sheffield"), [], "a town's name alone doesn't list its streets");
  assert.deepEqual(got("hospital meadow"), ["Royal Meadow Hospital, Leeds"]);
  assert.deepEqual(matchNames(NAMES, ["meadow", "street", "sheffield"])[0], ["Meadow Street", 3, "Sheffield", -1.479, 53.387]);
});

test("/v1/places: one list read; a postcode by its outward code; no file yet", async () => {
  const idx = { file: "places-x.json", postcodes: { SW1A: [0, 10] }, names: { mea: [10, 20] } };
  const asked = [];
  const read = async (file, off, len) => (asked.push([file, off, len]), JSON.stringify(off === 0 ? PC : NAMES));
  const a = await (await searchPlaces(idx, read, "sw1a 1aa")).json();
  assert.deepEqual(a.p, [["SW1A 1AA", 4, "", -0.14159, 51.50101]]);
  const b = await (await searchPlaces(idx, read, "Meadow Street", "-1.5,53.4")).json();
  assert.equal(b.p[0][2], "Sheffield");
  assert.deepEqual(asked, [["places-x.json", 0, 10], ["places-x.json", 10, 20]]);
  assert.deepEqual((await (await searchPlaces(idx, read, "zz")).json()).p, [], "too short");
  assert.deepEqual((await (await searchPlaces(idx, read, "zzzzz")).json()).p, [], "no such list");
  assert.deepEqual((await (await searchPlaces(idx, read, "ZZ9 9ZZ")).json()).p, [], "no such outward code");
  assert.equal((await searchPlaces(null, read, "meadow")).status, 404);
  assert.equal((await searchPlaces(idx, async () => null, "meadow")).status, 503);
});

test("a street with its town, whichever comes first: the list that has it is found", async () => {
  const lists = { mea: [["Meadow Street", 3, "Upperthorpe, Sheffield", -147900, 5338700], ["Meadow Street", 3, "Bristol", -258500, 5145800]], she: [["Sheffield", 0, "", -147020, 5338070]] };
  const idx = { file: "f", postcodes: {}, names: { mea: [0, 1], she: [1, 1] } };
  const asked = [];
  const read = async (file, off) => (asked.push(off), JSON.stringify(off === 0 ? lists.mea : lists.she));
  const a = await (await searchPlaces(idx, read, "meadow street sheffield")).json();
  assert.deepEqual(a.p.map((r) => r[2]), ["Upperthorpe, Sheffield"], "the city matches through the suburb's town");
  assert.deepEqual(asked, [0], "found in the first list: no second read");
  const b = await (await searchPlaces(idx, read, "sheffield meadow street")).json();
  assert.deepEqual(b.p.map((r) => r[0]), ["Meadow Street"]);
  assert.deepEqual(asked, [0, 1, 0], "the town's list had no such street: the next was tried");
  const c = await (await searchPlaces(idx, read, "sheffield")).json();
  assert.deepEqual(c.p.map((r) => r[0]), ["Sheffield"]);
});

test("with its town typed too, the street of that very name comes before longer ones", () => {
  const rows = [["New Oxford Street", 3, "St Giles, London", -12866, 5151665], ["Oxford Street", 3, "Marylebone, London", -15774, 5151352], ["Oxford Street", 3, "Manchester", -224000, 5347500]];
  assert.deepEqual(matchNames(rows, placeWords("oxford street london")).map((r) => r[0]), ["Oxford Street", "New Oxford Street"]);
  assert.deepEqual(matchNames(rows, placeWords("oxford st manchester")).map((r) => r[2]), ["Manchester"]);
});
