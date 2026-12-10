// Run with: node --test web/js/seen.test.mjs
import { test } from "node:test";
import assert from "node:assert/strict";
import { reconcileSeen, seenKey } from "./seen.js";

test("the key the native app reads too", () => {
  assert.equal(seenKey("es"), "trainradar.noticesSeen.es");
});

test("the shared copy wins; a local one alone is mirrored", () => {
  assert.deepEqual(reconcileSeen('["1"]', '["1","2"]'), { adopt: '["1","2"]' });
  assert.deepEqual(reconcileSeen(null, '["3"]'), { adopt: '["3"]' });
  assert.deepEqual(reconcileSeen('["1"]', null), { mirror: '["1"]' });
  assert.deepEqual(reconcileSeen('["1"]', '["1"]'), {});
  assert.deepEqual(reconcileSeen(null, null), {});
});
