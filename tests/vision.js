// Read only the bundled sample identifiers. Do not reuse the precomputed
// faces, embeddings, sharpness, predictions or labels in sample.json.
(async () => {
  await checkReviewUI();
  const engine = await import('./engine.js');
  const manifest = await (await fetch('./sample.json')).json();
  const photos = [];
  for (const sample of new Set(manifest.map(p => p.sample))) {
    const p = await engine.analyse({ sample, id: String(sample), name: 'sample.jpg', time: 1700000000000 });
    if (p.noScene || p.noFace || p.preview || p.fail || p.emb?.length !== 1024 ||
        !p.emb.some(n => n !== 0) || p.pixels?.length !== 360 || !Number.isFinite(p.sharp) ||
        !/^[0-9a-f]{64}$/.test(p.hash)) throw Error('Incomplete inference in sample ' + sample);
    photos.push(p);
  }
  engine.organize(photos);
  const faces = photos.flatMap(p => p.faces);
  if (!engine.models.face || !engine.models.scene || photos.length < 2 || !faces.length ||
      faces.some(f => ![f.l, f.rr, f.ear].every(Number.isFinite)))
    throw Error('Face landmarks unavailable');
  if (photos.some(p => typeof p.blur !== 'boolean' || typeof p.blink !== 'boolean'))
    throw Error('Missing classifications');
  // Use freshly inferred pixels and vectors. Remove the digest and vary
  // only the synthetic capture metadata to isolate visual matching.
  const base = +new Date(2025, 4, 16, 10);
  let local = 0;
  for (const photo of photos) {
    const frame = { ...photo, sample: null, hash: null, exif: true, time: base, loc: [30, 120] };
    const pair = [{ ...frame, id: 'a' }, { ...frame, id: 'b', time: base + 60000 }];
    local += engine.organize(pair).bursts.length;
    pair[1].loc = [31, 120];
    if (engine.organize(pair).bursts.length) throw Error('Visual grouping ignored GPS');
    pair[1].loc = frame.loc;
    pair[1].time += 86400000;
    if (engine.organize(pair).bursts.length) throw Error('Visual grouping ignored date');
  }
  if (!local) throw Error('No within-scene visual matches');
  window.chrome.webview.postMessage('PASS | vision CPU inference on ' + photos.length +
    ' bundled photos, ' + faces.length + ' face detections, ' + local +
    ' local matches, GPS and date separation (smoke test only)\n' +
    'PASS | WebView2 exact pair, group warning, simulated phone conflict, unrelated undo and reset\n' +
    'PASS | WebView2 search and keyboard isolation, share, gallery, restore, export and equal-count membership change\n' +
    'PASS | WebView2 pin, split, pin, preview guard, source change, scene anchor and confirmation invalidation');
})().catch(e => window.chrome.webview.postMessage('FAIL | vision ' + e.message));
