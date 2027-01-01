import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { windowBounds } from './web/virtual.js';
import { analyse, exactCopies } from './web/engine.js';
// The bridge must distinguish a stale source, a bad file and an offline
// share without the catalog interpreting translated error strings.
{
  const savedFetch = globalThis.fetch, savedBitmap = globalThis.createImageBitmap;
  const photo = { id: 'scan', name: 'sample.jpg', size: 8 };
  try {
    for (const [status, invalid, changed] of [[409,true,true],[422,true,false],[503,false,false],[404,false,false]]) {
      globalThis.fetch = async () => new Response(null, { status });
      await assert.rejects(analyse(photo), e => !!e.invalid === invalid && !!e.changed === changed);
    }
    globalThis.fetch = async () => new Response(new Uint8Array(8), {headers:{'X-Source-Hash':'a'.repeat(64)}});
    globalThis.createImageBitmap = async () => { throw new DOMException('decode failed','InvalidStateError'); };
    await assert.rejects(analyse(photo), e => e.invalid && !e.changed);
    await assert.rejects(analyse(photo, true), e => e.invalid && !e.changed);
  } finally {
    globalThis.fetch = savedFetch;
    if (savedBitmap) globalThis.createImageBitmap = savedBitmap;
    else delete globalThis.createImageBitmap;
  }
  console.log('PASS | browser source changes, invalid images and offline classification');
}
const identical = { verified:true, hash:'a'.repeat(64), size:100, album:'one' };
const duplicateIndex = exactCopies([identical, {...identical,album:'two'}, {...identical,preview:true},
  {...identical,verified:false}, {...identical,fail:'bad'}, {...identical,hash:'b'.repeat(64)}]);
assert.deepEqual([duplicateIndex.count,duplicateIndex.cross,duplicateIndex.bytes,duplicateIndex.photos.length],[1,1,100,2]);
for (const cols of [2,3,4,5,7]) {
  const count=50003;
  const top = windowBounds(count,cols,960,10,0,700);
  const bottom = windowBounds(count,cols,960,10,top.total-700,700);
  assert.equal(top.start,0);
  assert.ok(top.end<140 && bottom.start>count-140);
  assert.equal(bottom.end,count);
  assert.ok(bottom.start%cols===0 && bottom.y < top.total-700);
}
console.log('PASS | exact copies and virtual album boundaries');
import { photoFilter } from './web/engine.js';
const testPhoto = {name:'雪山_42.NEF', time:1, day:20250503};
for (const q of ['雪山 raw', '2025-05 .nef', '20250503 42','2025/05/03'])
  assert.ok(photoFilter(q)(testPhoto));
for (const q of ['.raw','2025-05-04','jpg','雪山 heic'])
  assert.ok(!photoFilter(q)(testPhoto));
assert.ok(!photoFilter('raw')({name:'raw.JPG'}));
assert.ok(photoFilter('2025-05 heic')({name:'IMG_20250506.HEIC'}));
console.log('PASS | photo name, date and format filters');
import { organize, feature, status, nameTime } from './web/engine.js';

const rows = JSON.parse(readFileSync(new URL('./web/sample.json', import.meta.url)));
const { scenes, bursts } = organize(rows);
assert.equal(scenes.length, 6);
assert.equal(bursts.length, 2);
assert.deepEqual(
  ['keep', 'review', 'reject'].map((k) => rows.filter((p) => status(p) === k).length),
  [14, 4, 2],
);
assert.equal(rows.filter((p) => p.blink).length, 2);
assert.equal(rows.filter((p) => p.eyeCheck && status(p) === 'review').length, 1);
for (const pair of bursts) {
  assert.equal(pair.filter((p) => p.best).length, 1);
  assert.equal(pair.filter((p) => p.auto === 'reject').length, 1);
}
for (const g of scenes) assert.ok(g.filter((p) => p.feature).length <= 2);
const chosen = rows.find((p) => p.feature);
chosen.mark = 'reject';
feature(scenes);
assert.equal(chosen.feature, false);
organize(rows);
assert.equal(status(chosen), 'reject');

const original = rows[0];
const a = { ...original, mark: null, loc: [30, 120], hash: 'a', time: 1_000_000 };
const b = { ...a, hash: 'b', time: a.time + 3000 };
assert.equal(organize([a, b]).bursts.length, 1);
assert.equal(organize([a, { ...b, loc: [30.03, 120] }]).scenes.length, 2);
assert.equal(organize([a, { ...b, time: a.time + 3600000 }]).scenes.length, 2);
assert.equal(organize([a, { ...b, time: a.time + 3600000 }]).bursts.length, 0);
const noPreview = { ...a, fail: '缺失预览' };
organize([noPreview]);
assert.equal(status(noPreview), 'review');
assert.equal(noPreview.feature, false);
const pairedRaw = { ...a, raw: true, hash: 'rawA', id: 'rawA' };
const pairedJpeg = { ...a, raw: false, hash: 'jpegA', id: 'jpegA' };
organize([pairedJpeg, pairedRaw]);
assert.deepEqual([pairedJpeg, pairedRaw].map(status).sort(), ['keep', 'review']);
const rawCopy = { ...pairedRaw, id: 'rawB' };
organize([pairedRaw, rawCopy]);
assert.deepEqual([pairedRaw, rawCopy].map(status).sort(), ['keep', 'reject']);
const embedded = { ...pairedRaw, id: 'embedded', preview: true, embedded: true };
organize([pairedRaw, embedded]);
assert.equal(status(embedded), 'review');
console.log('PASS | statuses, scenes, time, GPS, bursts, manual marks, missing previews and picks');

const t = +new Date(2024, 1, 29, 12, 34, 56);
assert.equal(nameTime('IMG_20240229_123456.jpg'), t);
assert.equal(nameTime('camera-2024-02-29-12-34-56-000.jpg'), t);
assert.equal(nameTime('wx_' + t + '.png'), t);
assert.equal(nameTime('a_20240230_123456.jpg'), 0);
assert.equal(nameTime('a_20240229_256789.jpg'), 0);
assert.equal(nameTime('x_' + (t + 86400001) + '.jpg', t), 0);
const make = (id, extra = {}) => ({
  id: String(id),
  name: id + '.jpg',
  hash: String(id),
  time: t,
  modified: t,
  exif: true,
  faces: [],
  width: 2000,
  height: 1500,
  sharp: 21,
  light: 126,
  emb: [1, 0],
  pixels: [12, 12, 12, 200, 200, 200],
  ...extra,
});
const named = make('n', { name: 'IMG_20240229_123456.jpg', exif: false, modified: t + 90000000 });
const copy = make('c', { exif: false, modified: t });
assert.equal(organize([named, copy]).scenes.length, 2);
assert.equal(named.time, t);
assert.equal(named.clock, '文件名推测');
assert.equal(copy.uncertain, true);
const sameDay = [make('a'), make('b', { time: t + 50 * 60000 })];
assert.equal(organize(sameDay, 2, 10, 'balanced').scenes.length, 1);
assert.equal(organize(sameDay, 2, 10, 'fine').scenes.length, 1);
const split = [make('a'), make('b', { time: t + 90 * 60000 })];
assert.equal(organize(split, 2, 10, 'fine').scenes.length, 2);
assert.equal(organize(split, 2, 10, 'wide').scenes.length, 1);
assert.equal(organize([make(1, { loc: [31, 120] }), make(2), make(3, { loc: [31.1, 120] })]).scenes.length, 2);
assert.equal(
  organize([make(1, { time: +new Date(2024, 1, 29, 23, 59) }), make(2, { time: +new Date(2024, 2, 1, 0, 1) })])
    .scenes.length,
  2,
);
const burst = [make(1), make(2, { sharp: 8 })];
organize(burst);
assert.equal(status(burst[1]), 'review');
assert.equal(burst.filter((x) => x.feature).length, 1);
const control = [
  make(1, { faces: [{ w: 0.4, h: 0.5, l: 0.8, rr: 0.28, closed: true }] }),
  make(2, { faces: [{ w: 0.4, h: 0.5, l: 0.76, rr: 0.68, closed: true }] }),
  make(3, { sharp: 2, lowRes: true }),
  make(4, { sharp: 2 }),
  make(5, { sharp: 24, pixels: [248, 248, 248] }),
];
control.forEach((x) => organize([x]));
assert.equal(control[0].blink, false);
assert.equal(control[0].eyeCheck, true);
assert.equal(control[1].blink, true);
assert.equal(control[2].blur, false);
assert.equal(control[3].blur, true);
assert.equal(status(control[4]), 'keep');
const big = Array.from({ length: 100 }, (_, i) => make(i, { time: t + i * 86400000 }));
const many = organize(big);
for (const ratio of [5, 10, 20, 100]) {
  feature(many.scenes, 2, ratio);
  assert.equal(big.filter((p) => p.feature).length, ratio);
}
big[91].mark = 'keep';
big[0].mark = 'reject';
feature(many.scenes, 2, 5);
assert.equal(big[91].feature, true);
assert.equal(big[0].feature, false);
console.log('PASS | 0.4 time inference, boundaries, review safeguards, selection budgets and manual priority');

const travel = [make('morning'), make('second', { sharp: 7 })];
const trip = organize(travel);
const automatic = travel.map(x => x.feature);
travel[1].favorite = true;
feature(trip.scenes);
assert.deepEqual(travel.map(x => x.feature), automatic);
travel[1].pinned = true;
feature(trip.scenes);
assert.equal(travel[1].pickReason, '手动固定代表照');
assert.equal(travel[0].feature, false);
assert.ok(travel[0].aiReason);
travel[1].pinned = false;
feature(trip.scenes);
assert.deepEqual(travel.map(x => x.feature), automatic);
console.log('PASS | favorite independence, representative replacement and release');

for (const delta of [25, 26, 27]) {
  const pair = [make(1, { pixels: [80, 80, 80] }), make(2, { pixels: Array(3).fill(80 + delta) })];
  assert.equal(organize(pair).bursts.length, delta < 26 ? 1 : 0);
}
for (const first of [true, false]) {
  const checked = make('complete', { verified: true, hash: 'a'.repeat(64) });
  const partial = make('partial', { verified: false, noFace: true, hash: checked.hash, time: t + (first ? -1 : 1) });
  const list = [checked, partial];
  assert.equal(organize(list).bursts.length, 0);
  assert.equal(status(checked), 'keep');
  assert.equal(status(partial), 'review');
  assert.equal(partial.feature, false);
  assert.equal(exactCopies(list).count, 0);
}
console.log('PASS | burst thresholds and incomplete analysis safeguards');
await import('./tests/albums.mjs');
await import('./tests/bursts.mjs');
await import('./tests/copies.mjs');
await import('./tests/assessment.mjs');
