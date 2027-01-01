import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { organize, feature, status, exactCopies, similar } from '../web/engine.js';

// Hold the visual evidence constant while varying the clock and location.
// Use the full-size feature arrays so the gradient index can also find a hit.
const sample = JSON.parse(readFileSync(new URL('../web/sample.json', import.meta.url)))[0];
const t = +new Date(2025, 5, 16, 10);
const frame = (n, extra = {}) => ({
  id: String(n), name: n + '.jpg', time: t + n * 1000, exif: true, folder: 'A', modified: t,
  width: 2400, height: 1600, sharp: 39, light: 128, verified: true, faces: [],
  loc: [30, 120], hash: String(n).padStart(64, '0'),
  emb: Int8Array.from(sample.emb), pixels: Uint8Array.from(sample.pixels), ...extra,
});
assert.equal(frame(0).pixels.length, 360);
assert.equal(frame(0).emb.length, 1024);
const vectors = [frame(0).emb, new Int8Array(1024), Int8Array.from(frame(1).emb, v => -v)];
const norms = new WeakMap();
for (const a of vectors) for (const b of vectors) {
  assert.equal(similar(a, b, norms), similar(a, b));
  assert.equal(similar(b, a, norms), similar(a, b));
}
assert.equal(similar([1], [1, 1]), 0);
for (const [label, first, second] of [
  ['different day', {}, { time: t + 86400000 }],
  ['distant GPS', {}, { loc: [34, 120] }],
  ['GPS conflict inside one scene', {}, { loc: [30.008, 120] }],
  ['unrelated folders', { exif: false }, { exif: false, folder: 'B' }],
  ['different clock confidence', {}, { exif: false }],
]) {
  for (const mode of ['fine', 'balanced', 'wide']) {
    const pair = [frame(1, first), frame(2, second)];
    const { bursts, scenes } = organize(pair, 2, 100, mode);
    assert.equal(bursts.length, 0, label);
    assert.deepEqual(pair.map(status), ['keep', 'keep'], label);
    if (scenes.length === 2) assert.ok(pair.every(p => p.feature), label);
  }
}
// No gradient details. The short time window must obey the same boundaries.
const plain = { pixels: [20, 20, 20, 180, 180, 180], exif: false };
assert.equal(organize([frame(1, plain), frame(2, { ...plain, folder: 'B' })]).bursts.length, 0);
const reencoded = [frame(1), frame(2, { time: t + 60000 })];
assert.equal(organize(reencoded).bursts.length, 1);
assert.equal(status(reencoded[1]), 'review');
const copies = [frame(1), frame(2, { hash: frame(1).hash, loc: [34, 120] })];
assert.equal(organize(copies).bursts.length, 1);
assert.equal(exactCopies(copies).count, 1);
assert.equal(status(copies[1]), 'reject');
copies[0].needsCheck = true;
assert.equal(exactCopies(copies).count, 0);
const moving = [frame(1), frame(2, { loc: [30.0015, 120] }), frame(3, { loc: [30.003, 120] })];
organize(moving);
assert.ok(moving[0].burst && moving[0].burst === moving[1].burst);
assert.equal(moving[2].burst, 0);
console.log('PASS | scene, GPS, day, folder and clock boundaries, local re-encodes and global exact matches');

const manual = [frame(1), frame(2, { sharp: 0, light: 253, faces: [{ w: .4, h: .4, l: .94, rr: .94 }] })];
const { scenes } = organize(manual);
assert.deepEqual(manual.map(p => p.feature), [true, false]);
manual[1].mark = 'keep';
feature(scenes);
assert.deepEqual(manual.map(p => p.feature), [false, true]);
assert.equal(manual[1].aiReason, '手动入选优先');
manual[1].mark = '';
feature(scenes);
assert.deepEqual(manual.map(p => p.feature), [true, false]);
manual[1].mark = 'keep';
manual[1].pinned = manual[1].needsCheck = true;
organize(manual);
assert.deepEqual(manual.map(p => p.feature), [true, false]);
assert.ok(manual[1].pinned && manual[1].mark === 'keep');
console.log('PASS | manual pick outranks automatic score, undo and pending verification');

// An interrupted full analysis may have a digest and a manual choice, but
// cannot yet be exported or restored. Keep the decision for the next scan.
for (const pinned of [false, true]) {
  const valid = frame(1);
  const partial = frame(2, { verified: false, mark: 'keep', noScene: true, pinned });
  const { scenes } = organize([valid, partial]);
  assert.deepEqual([valid.feature, partial.feature], [true, false], 'incomplete analysis displaced valid pick');
  assert.ok(partial.mark === 'keep' && partial.pinned === pinned && !partial.aiReason);
  partial.verified = true;
  partial.noScene = false;
  feature(scenes);
  assert.deepEqual([valid.feature, partial.feature], [false, true]);
}
console.log('PASS | incomplete manual and pinned selections deferred until verification');

// Five hundred separate visits to the same view. Identical feature vectors
// do not establish byte identity. The timeline should keep one pick per day.
const view = frame(1);
const visits = Array.from({ length: 50000 }, (_, n) => ({
  id: String(n), name: n + '.jpg', hash: String(n).padStart(64, '0'),
  exif: true, verified: true, time: t + Math.floor(n / 100) * 86400000 + (n % 100) * 100,
  width: view.width, height: view.height, pixels: view.pixels, emb: view.emb,
}));
const timeline = organize(visits);
assert.equal(timeline.scenes.length, 500);
assert.equal(timeline.bursts.length, 500);
assert.ok(timeline.bursts.every(g => g.length === 100 && g.every(p => p.day === g[0].day)));
feature(timeline.scenes, 4, 5);
assert.ok(timeline.scenes.every(g => g.filter(p => p.feature).length === 1));
assert.equal(visits.filter(p => status(p) === 'reject').length, 0);
console.log('PASS | 50,000 synthetic frames, 500 visits, independent bursts and daily picks');
