import assert from 'node:assert/strict';
import { assessmentSet, assessmentReport } from '../web/assessment.js';
import { inspectOriginal, viewOriginal } from '../web/original.js';

const make = (i, extra = {}) => ({
  id: 'local-personal-' + i, name: 'private.jpg', path: 'private/folder',
  hash: String(i).padStart(64, 'a'), verified: true, blink: i < 2, blur: i === 0 || i === 2,
  auto: 'review', mark: 'keep', ...extra,
});
const photos = Array.from({ length: 5 }, (_, i) => make(i));
const labels = new Map(photos.map((p, i) => [p.hash, {
  blink: ['yes','no','yes','no','unknown'][i],
  blur: ['yes','unknown','yes','no','no'][i],
}]));
const rows = [...photos, make(0, { id: 'duplicate', auto: 'reject', mark: 'reject' }),
  ...['needsCheck','preview','fail','embedded','noFace','noScene'].map(key => make(5, { [key]: true })),
  make(6, { verified: false }), make(7, { hash: 'invalid' }), make(8, { blink: undefined })];
photos[2].eyeCheck = true;
const set = assessmentSet(rows.reverse());
const report = assessmentReport(set, labels);
assert.deepEqual(set.hashes, photos.map(p => p.hash));
assert.deepEqual([report.originals, report.labeled, report.excludedFiles, report.duplicateFiles], [5,5,9,1]);
assert.deepEqual(report.blink, { evaluated: 4, unknown: 1, tp: 1, fp: 1, fn: 1, tn: 1, precision: 0.5, recall: 0.5 });
assert.deepEqual(report.blur, { evaluated: 4, unknown: 1, tp: 2, fp: 0, fn: 0, tn: 2, precision: 1, recall: 1 });
assert.doesNotMatch(JSON.stringify(report), /private|personal|[a-f0-9]{64}/);
const none = assessmentReport(set, new Map());
assert.equal(none.blink.precision, null);
assert.equal(none.blur.recall, null);
const partial = assessmentReport(assessmentSet([make(2)]), labels);
assert.equal(partial.blink.precision, null);
assert.equal(partial.blink.recall, 0);
assert.equal(partial.labeled, 1);
const saved = globalThis.fetch;
try {
  const p = make(0, { raw: true });
  function mock(hash, info, status = 200, query = 'inspect=1') {
    const headers = { 'X-Source-Hash': hash };
    if (info) headers['X-Frame-Info'] = btoa(JSON.stringify(info));
    globalThis.fetch = async (url, options) => {
      assert.equal(url, './media/' + p.id + '?' + query);
      assert.equal(options.cache, 'no-store');
      return new Response('data', { status, headers });
    };
  }
  mock(p.hash, { integrity: 'checked', preview: false });
  assert.equal((await inspectOriginal(p)).size, 4);
  mock(p.hash, { integrity: 'preview', preview: true });
  await assert.rejects(inspectOriginal(p));
  mock(p.hash);
  await assert.rejects(inspectOriginal(p));
  mock(make(1).hash, { integrity: 'checked' });
  await assert.rejects(inspectOriginal(p));
  for (const status of [404, 409, 422, 503]) {
    mock(p.hash, { integrity: 'checked' }, status);
    await assert.rejects(inspectOriginal(p));
  }
  const preview = { ...p, preview: true, embedded: true };
  mock(p.hash, { integrity: 'preview', preview: true }, 200, 'left=12');
  await assert.rejects(viewOriginal(p, 'left', 12), /预览/);
  assert.equal((await viewOriginal(preview, 'left', 12)).size, 4);
  mock(p.hash, { integrity: 'preview', preview: true });
  await assert.rejects(inspectOriginal(preview), /预览/);
  mock(make(1).hash, null, 200, 'right=13');
  await assert.rejects(viewOriginal(make(0), 'right', 13), { recheck: true });
  mock(p.hash, null, 409, 'right=13');
  await assert.rejects(viewOriginal(p, 'right', 13), { recheck: false });
  mock(p.hash, null, 412, 'right=13');
  await assert.rejects(viewOriginal(p, 'right', 13), { recheck: true });
  mock(p.hash, null, 503, 'right=13');
  await assert.rejects(viewOriginal(p, 'right', 13), { recheck: false });
  mock(p.hash, null, 422, 'right=13');
  await assert.rejects(viewOriginal(p, 'right', 13), { recheck: true });
  mock(p.hash, null, 200, 'right=14');
  await assert.rejects(viewOriginal(p, 'right', 14), /解码/);
  assert.equal((await viewOriginal(make(0), 'right', 14)).size, 4);
} finally { globalThis.fetch = saved; }
console.log('PASS | independent blink/focus labels, duplicate and unknown filtering, aggregate privacy, stale/preview refusal');
