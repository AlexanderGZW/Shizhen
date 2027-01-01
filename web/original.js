// Match the bytes to the photo the user opened, even if the file's name,
// size and timestamp are unchanged. Only an explicitly labelled preview
// may use a decoder's fallback image.
export class OriginalError extends Error {
  constructor(message, recheck = false) {
    super(message);
    this.recheck = recheck;
  }
}

async function read(photo, query, signal, allowPreview) {
  const response = await fetch('./media/' + encodeURIComponent(photo.id) + '?' + query, { cache: 'no-store', signal });
  if (response.status === 409) throw new OriginalError('原片已变化，请重新导入');
  if (response.status === 412) throw new OriginalError('原片内容已变化，已列入待核验', true);
  if (response.status === 422) throw new OriginalError('原片可能不完整或无法解码', true);
  if (!response.ok) throw new OriginalError('无法读取原片，请检查文件和连接');
  if (!/^[0-9a-f]{64}$/.test(photo.hash) || response.headers.get('X-Source-Hash') !== photo.hash)
    throw new OriginalError(query === 'inspect=1' ? '原片内容已变化，请在大图中重新核验' : '原片内容已变化', true);
  const header = response.headers.get('X-Frame-Info');
  if (header) {
    const info = JSON.parse(new TextDecoder().decode(Uint8Array.from(atob(header), c => c.charCodeAt(0))));
    if (!allowPreview && (info.preview !== false || info.integrity !== 'checked'))
      throw new OriginalError('只能解码预览，无法确认完整原片', true);
  } else if (photo.raw || photo.detectedFormat === 'HEIC' || /\.(heic|heif|hif)$/i.test(photo.name)) {
    throw new OriginalError('缺少完整解码记录', true);
  }
  return response.blob();
}

export function inspectOriginal(photo, signal) {
  return read(photo, 'inspect=1', signal, false);
}

export function viewOriginal(photo, pane, sequence, signal) {
  return read(photo, pane + '=' + sequence, signal, photo.preview && photo.embedded);
}
