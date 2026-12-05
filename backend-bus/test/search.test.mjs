import { test } from "node:test";
import assert from "node:assert/strict";
import { matchRoutes, matchStops, routeShardOf, searchStops, searchWords, shardOf } from "../src/search.js";

const ROWS = [
  ["490S1", "Trafalgar Square (Stop S)", -12810, 5150800],
  ["490S2", "Trafalgar Square (Stop K)", -12700, 5150790],
  ["1800T", "Trafalgar Road", -224000, 5348000], // Manchester
  ["490X", "Charing Cross / Trafalgar Square", -12600, 5150850],
];

test("a query's words and the list it reads", () => {
  assert.deepEqual(searchWords("St. Paul's  ROAD"), ["st", "paul", "s", "road"]);
  assert.equal(shardOf(["st", "paul"]), "pau", "the longest word");
  assert.equal(shardOf(["tr"]), null, "too short");
  assert.equal(shardOf([]), null);
});

test("every word of the query starts a word of the name; ranked", () => {
  const names = (q, near) => matchStops(ROWS, searchWords(q), near).map((r) => r[0]);
  assert.deepEqual(names("trafalgar sq"), ["490S2", "490S1", "490X"], "names that start with the query first, then by name");
  assert.deepEqual(names("trafalgar"), ["1800T", "490S2", "490S1", "490X"]);
  assert.deepEqual(names("square traf stop k"), ["490S2"]);
  assert.equal(names("trafalgar", [-2.24, 53.48])[0], "1800T", "near Manchester: its own first");
  assert.equal(names("trafalgar", [-0.1281, 51.508])[0], "490S1", "near Trafalgar Square: Stop S first");
  assert.deepEqual(names("piccadilly"), []);
  assert.deepEqual(matchStops(ROWS, ["trafalgar"])[0], ["1800T", "Trafalgar Road", -2.24, 53.48], "degrees");
});

test("/v1/search: one range read; short or unknown queries; no index yet", async () => {
  const idx = { file: "lines-x.json", search: { tra: [100, 50] } };
  const asked = [];
  const read = async (file, off, len) => (asked.push([file, off, len]), JSON.stringify(ROWS));
  const res = await searchStops(idx, read, "Trafalgar Sq", "-0.128,51.508");
  assert.equal(res.status, 200);
  const body = await res.json();
  assert.equal(body.s.length, 3);
  assert.equal(body.s[0][0], "490S1", "the nearest first");
  assert.deepEqual(asked, [["lines-x.json", 100, 50]]);
  assert.deepEqual((await (await searchStops(idx, read, "a b")).json()).s, [], "too short: nothing read");
  assert.deepEqual((await (await searchStops(idx, read, "zzzzz")).json()).s, []);
  assert.equal(asked.length, 1);
  assert.equal((await searchStops({ file: "x" }, read, "trafalgar")).status, 404);
  assert.equal((await searchStops(idx, async () => null, "trafalgar")).status, 503);
});

test("routes by number: the exact one first, then the nearest", async () => {
  const R = [
    ["38", "Arriva London", -10000, 5153000],
    ["38", "Go North West", -224000, 5348000],
    ["380", "Stagecoach", -5000, 5148000],
    ["38A", "First", -150000, 5338000],
  ];
  assert.equal(routeShardOf(["38"]), "38");
  assert.equal(routeShardOf(["n29"]), "n2");
  assert.equal(routeShardOf(["oxford", "st"]), null);
  assert.deepEqual(matchRoutes(R, "38", [-0.1, 51.5]).map((r) => r[1]), ["Arriva London", "Go North West", "Stagecoach", "First"]);
  assert.deepEqual(matchRoutes(R, "38", [-2.2, 53.5]).map((r) => r[1]), ["Go North West", "Arriva London", "First", "Stagecoach"]);
  assert.deepEqual(matchRoutes(R, "38a")[0], ["38A", "First", -1.5, 53.38]);
  const idx = { file: "f", search: {}, route_search: { 38: [7, 9] } };
  const asked = [];
  const body = await (await searchStops(idx, async (f, o, n) => (asked.push([o, n]), JSON.stringify(R)), "38", "-0.1,51.5")).json();
  assert.deepEqual(asked, [[7, 9]]);
  assert.equal(body.r[0][1], "Arriva London");
  assert.deepEqual(body.s, []);
});
