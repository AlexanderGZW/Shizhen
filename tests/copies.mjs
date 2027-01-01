import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { exactCopies, organize, rejectedCopies, status } from '../web/engine.js';

const sample = path => readFileSync(new URL('../web/' + path, import.meta.url));
const demo = JSON.parse(sample('sample.json'));
for (const photo of demo) {
  const digest = createHash('sha256').update(sample('sample/' + photo.sample + '.jpg')).digest('hex');
  assert.equal(photo.hash, digest);
}
organize(demo);
assert.equal(exactCopies(demo).count, 0);
const examples = exactCopies(demo, true);
assert.equal(examples.count, 2);
for (const group of examples.members.values()) {
  const original = group.find(p => status(p) === 'keep');
  original.mark = 'reject';
  assert.deepEqual(rejectedCopies(examples).photos, group);
  original.mark = '';
  assert.equal(rejectedCopies(examples).groups.size, 0);
}

const copy = (n, extra = {}) => ({
  id: String(n), hash: 'a'.repeat(64), album: 'A', verified: true, auto: 'reject', size: 123, ...extra,
});
const rows = [copy(1, { auto: 'keep' }), copy(2), copy(3, { album: 'B', mark: 'review' })];
const excluded = [
  { preview: true }, { needsCheck: true }, { verified: false, sample: 4 },
  { fail: 'unreadable' }, { hash: 'invalid' },
].map((flags, i) => copy(i + 10, { ...flags, auto: 'keep' }));
const index = exactCopies(rows.concat(excluded));
assert.equal(index.bytes, 246);
assert.equal(index.cross, 1);
assert.deepEqual(index.photos, rows);
rows[0].mark = 'reject';
assert.equal(rejectedCopies(index).groups.size, 0);
rows[2].mark = '';
assert.equal(rejectedCopies(index).groups.get(rows[0].hash), 3);
assert.deepEqual(rejectedCopies(index).photos, rows);
assert.equal(rows[0].auto, 'keep');
rows[1].mark = 'keep';
assert.equal(rejectedCopies(index).photos.length, 0);
rows[1].mark = '';
rows[0].needsCheck = true;
rows[1].verified = false;
assert.equal(rejectedCopies(exactCopies(rows)).groups.size, 0);
console.log('PASS | exact copy warnings, sample digests, cross-album decisions, undo and verification exclusions');
