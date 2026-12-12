import test from "node:test";
import assert from "node:assert/strict";
import { canSave, parseFavourites, toggleFavourite } from "./favourites.js";
import { trainUrl } from "./format.js";

test("a train with no number can't be saved: the list keeps trains by it", () => {
  const none = { type: "train", number: "", label: "Az → Reboleira" };
  const train = { type: "train", number: "2C65", label: "GW 2C65" };
  const station = { type: "station", id: "RDNGSTN", name: "Reading", lon: -0.97, lat: 51.46 };
  assert.equal(canSave(none), false);
  assert.equal(canSave({ type: "train" }), false);
  assert.ok(canSave(train) && canSave(station));
  // Not added, and not taking one of the two free places.
  assert.deepEqual(toggleFavourite([], none), { list: [], added: false, full: false });
  assert.equal(toggleFavourite([], train).added, true);
  // What canSave refuses is what would be dropped on the next read.
  for (const f of [none, train, station]) assert.equal(parseFavourites(JSON.stringify([f])).length === 1, canSave(f));
});

test("a train's link names it, or is the site's when it has no number", () => {
  assert.equal(trainUrl("https://mytrainradar.com/", "2C65"), "https://mytrainradar.com/?train=2C65");
  assert.equal(trainUrl("https://mytrainradar.com/", ""), "https://mytrainradar.com/");
});
