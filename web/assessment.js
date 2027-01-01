// Ground truth is independent of keep/reject decisions and of the model.
// Use a stable digest order so a review session does not start with alerts.
export function assessmentSet(rows) {
  const copies = new Map();
  let excluded = 0;
  for (const p of rows) {
    if (!p.verified || p.fail || p.preview || p.embedded || p.needsCheck || p.noFace || p.noScene ||
        typeof p.blink !== 'boolean' || typeof p.blur !== 'boolean' || !/^[0-9a-f]{64}$/.test(p.hash)) {
      excluded++;
      continue;
    }
    if (!copies.has(p.hash)) copies.set(p.hash, []);
    copies.get(p.hash).push(p);
  }
  const hashes = [...copies.keys()].sort();
  return { copies, hashes, excluded, duplicates: rows.length - excluded - hashes.length };
}

export function assessmentReport(set, labels) {
  function measure(field) {
    let tp = 0, fp = 0, fn = 0, tn = 0, unknown = 0;
    for (const hash of set.hashes) {
      const answer = labels.get(hash)?.[field];
      if (answer === 'unknown') { unknown++; continue; }
      if (answer !== 'yes' && answer !== 'no') continue;
      const predicted = set.copies.get(hash)[0][field];
      if (answer === 'yes') predicted ? tp++ : fn++;
      else predicted ? fp++ : tn++;
    }
    return {
      evaluated: tp + fp + fn + tn, unknown, tp, fp, fn, tn,
      precision: tp + fp ? tp / (tp + fp) : null,
      recall: tp + fn ? tp / (tp + fn) : null,
    };
  }
  // Explicit allowlist. No per-photo data, timestamps or identifiers.
  return {
    schema: 'shizhen-assessment-1', version: '0.9.6-r5',
    originals: set.hashes.length, duplicateFiles: set.duplicates, excludedFiles: set.excluded,
    labeled: set.hashes.reduce((n, hash) => n + Number(labels.has(hash)), 0),
    blink: measure('blink'), blur: measure('blur'),
  };
}

export async function inspectOriginal(photo, signal) {
  const response = await fetch('./media/' + encodeURIComponent(photo.id) + '?inspect=1', { cache: 'no-store', signal });
  if (response.status === 409) throw Error('原片已变化，请重新导入');
  if (!response.ok) throw Error('无法读取完整原片，请检查文件和连接');
  if (response.headers.get('X-Source-Hash') !== photo.hash) throw Error('原片内容与上次分析不一致，请重新导入');
  const header = response.headers.get('X-Frame-Info');
  if (header) {
    const info = JSON.parse(new TextDecoder().decode(Uint8Array.from(atob(header), c => c.charCodeAt(0))));
    if (info.preview || info.integrity !== 'checked') throw Error('仅有预览，无法标注');
  } else if (photo.raw || photo.detectedFormat === 'HEIC' || /\.(heic|heif|hif)$/i.test(photo.name)) {
    throw Error('缺少完整解码记录，无法标注');
  }
  return response.blob();
}
