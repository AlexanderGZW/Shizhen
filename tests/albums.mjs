import assert from 'node:assert/strict';

// Exercise the real loadAlbum/db path with a deterministic WebView response.
// The native tests independently check how SQLite rows are compacted.
const metadata = JSON.stringify({
  hash: 'a'.repeat(64), exif: false, emb: 'AH+A/w==', pixels: 'AP+A',
  faces: [{ l: 0.5, rr: 0.8 }], blink: true,
});
const changed = JSON.stringify({ ...JSON.parse(metadata), emb: 'AQI=', pixels: null });
function row(i, ref, quality = '2') {
  return [
    JSON.stringify({ id: String(i), modified: 1000 + i, name: i + '.jpg' }),
    ref, 'T', 'Trip', i === 1 ? 'keep' : '', String(i % 2), String(i), '0', '4', quality,
  ];
}
const first = { rows: Array.from({ length: 384 }, (_, i) => row(i, '0')), metadata: [metadata] };
const last = { rows: [row(384, '1'), row(385, '0'), row(386, '1', '-1')], metadata: [changed, metadata] };
const pages = new Map([['', first], ['383', last]]);
const previous = globalThis.window;
let receive;
globalThis.window = { chrome: { webview: {
  addEventListener(type, handler) {
    assert.equal(type, 'message');
    receive = handler;
  },
  postMessage({ seq, op, key, after, compact }) {
    assert.equal(op, 'list');
    assert.equal(compact, '1');
    const result = key === 'legacy' ? [row(0, metadata)] : pages.get(after);
    assert.ok(result);
    receive({ data: { seq, type: 'db', result } });
  },
} } };
try {
  const { loadAlbum, requireVerification, canSharePhoto } = await import('../web/library.js');
  const photos = await loadAlbum('T');
  assert.equal(photos.length, 387);
  assert.deepEqual([...photos[0].emb], [0, 127, -128, -1]);
  assert.deepEqual([...photos[0].pixels], [0, 255, 128]);
  assert.equal(photos[0].emb, photos[384].emb);
  assert.equal(photos[0].pixels, photos[384].pixels);
  assert.equal(photos[0].time, 1000);
  assert.equal(photos[384].time, 1384);
  assert.equal(photos[0].favorite, false);
  assert.equal(photos[1].favorite, true);
  assert.equal(photos[1].fv, 1);
  assert.equal(photos[1].mark, 'keep');
  assert.equal(photos[0].mark, '');
  photos[0].faces[0].suspect = true;
  assert.equal(photos[1].faces[0].suspect, undefined);
  assert.deepEqual([...photos[385].emb], [1, 2]);
  assert.equal(photos[385].pixels, null);
  const pending = photos[386];
  assert.ok(pending.needsCheck && pending.preview && !pending.verified);
  assert.deepEqual([pending.hash, pending.emb, pending.pixels, pending.faces, pending.blink], [null, null, null, [], false]);
  const [legacy] = await loadAlbum('legacy');
  assert.deepEqual(legacy.emb, photos[0].emb);
  assert.notEqual(legacy.emb, photos[0].emb);
  const p = photos[1], change = { id: p.id, digest: p.hash };
  assert.ok(canSharePhoto(p) && !canSharePhoto(pending) && canSharePhoto({ preview: true }));
  assert.equal(requireVerification(p, { ...change, digest: 'b'.repeat(64) }), false);
  assert.equal(requireVerification(photos[0], change), false);
  assert.equal(requireVerification(p, change), true);
  assert.equal(requireVerification(p, change), false);
  assert.ok(!p.verified && p.needsCheck && !canSharePhoto(p) && p.preview && !p.embedded);
  assert.deepEqual([p.hash, p.emb, p.pixels, p.faces, p.blink], [null, null, null, [], false]);
  assert.ok(p.favorite && p.mark === 'keep' && photos[0].verified && photos[0].emb && photos[0].hash);
  console.log('PASS | WebView pages, signed vectors, per-file edits, pending and legacy records');
} finally {
  if (previous === undefined) delete globalThis.window;
  else globalThis.window = previous;
}
