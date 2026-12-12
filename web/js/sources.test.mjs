import test from "node:test";
import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";

// ui.js needs a page to load, so its rule is read from the source: an operator
// that isn't listed is credited by its own name, never Renfe's or Network Rail's.
test("a train's sources never fall back to another operator", async () => {
  const src = await readFile(new URL("./ui.js", import.meta.url), "utf8");
  assert.doesNotMatch(src, /\|\| PLACED_SOURCES\["National Rail"\]/);
  assert.match(src, /publisher = \(op\) => PLACED_SOURCES\[op\]\?\.by \|\| OPERATOR_NAMES\[op\] \|\| op/);
  const main = await readFile(new URL("../main.js", import.meta.url), "utf8");
  assert.match(main, /networkName = \(name\) => \(ES && name/);
});
