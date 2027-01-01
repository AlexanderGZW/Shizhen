// Read only the bundled sample identifiers. Do not reuse the precomputed
// faces, embeddings, sharpness, predictions or labels in sample.json.
(async () => {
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
  window.chrome.webview.postMessage('PASS | vision CPU inference on ' + photos.length +
    ' bundled photos, ' + faces.length + ' face detections (smoke test only)');
})().catch(e => window.chrome.webview.postMessage('FAIL | vision ' + e.message));
