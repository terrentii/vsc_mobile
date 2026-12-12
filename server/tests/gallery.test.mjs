// node --test tests/gallery.test.mjs
import assert from 'node:assert/strict';
import test from 'node:test';
import { arrange } from '../web/static/js/gallery.js';

const W = 1.5, T = 0.67, Q = 1;
test('раскладка альбомов', () => {
  assert.deepEqual(arrange([T, T]), [[0, 1]]);
  assert.deepEqual(arrange([T, T, T]), [[0, 1, 2]]);
  assert.deepEqual(arrange([W, W, W]), [[0], [1, 2]]);
  assert.deepEqual(arrange([Q, Q, Q, Q]), [[0, 1], [2, 3]]);
  assert.deepEqual(arrange([T, W, W]), [[0, 1], [2]]);
});
test('любой альбом: все фото по порядку, высота в разумных пределах', () => {
  for (let k = 0; k < 2000; k++) {
    const r = Array.from({ length: 2 + (k % 9) }, () => 0.6 + Math.random() * 1.3), plan = arrange(r);
    assert.deepEqual(plan.flat(), r.map((_, i) => i));
    assert.ok(plan.reduce((s, row) => s + 1 / row.reduce((x, i) => x + r[i], 0), 0) < 1.75);
  }
});
