const bridge = window.chrome?.webview;
const calls = new Map();
let serial = 0;
bridge?.addEventListener('message', ({ data }) => {
  if (data.type !== 'db') return;
  const item = calls.get(data.seq);
  if (!item) return;
  calls.delete(data.seq);
  if (data.error) item.reject(Error(data.error));
  else item.resolve(data.result);
});
export function db(op, params = {}) {
  if (!bridge) {
    if (op === 'info') return Promise.resolve({ legacy: true, albums: [], stats: [0, 0] });
    throw Error('请在 Windows 版中打开图库');
  }
  return new Promise((resolve, reject) => {
    const seq = String(++serial);
    calls.set(seq, { resolve, reject });
    bridge.postMessage({ cmd: 'db', seq, op, ...params });
  });
}
function pack(a) {
  return a ? btoa(String.fromCharCode(...new Uint8Array(a))) : null;
}
function unpack(s, T) {
  return s ? T.from(atob(s), (c) => c.charCodeAt(0)) : null;
}
export function encode(p) {
  if (p.reuse) return { id: p.id, hash: p.hash, reuse: true };
  const {
    id,
    path,
    name,
    folder,
    size,
    modified,
    version,
    album,
    albumTitle,
    thumb,
    mark,
    feature,
    scene,
    burst,
    best,
    auto,
    reasons,
    emb,
    pixels,
    ...m
  } = p;
  m.emb = pack(emb);
  m.pixels = pack(pixels);
  m.rev = Date.now();
  return {
    id,
    album,
    albumTitle,
    mark,
    meta: JSON.stringify(m),
    thumb: thumb?.split(',')[1],
    hash: p.hash,
    failed: !!p.fail,
    invalid: !!p.invalid,
    changed: !!p.changed,
    preview: !!p.preview,
    miss: !!(p.noFace || p.noScene),
  };
}
export async function loadAlbum(key) {
  let list = [],
    after = '';
  for (;;) {
    const chunk = await db('list', { key, after });
    for (const [src, meta, album, albumTitle, mark, f, fv, pin, pv, quality] of chunk) {
      const p = { ...JSON.parse(meta), ...JSON.parse(src), album, albumTitle, mark, favorite: +f === 1, fv: +fv || 0, pinned: +pin === 1, pv: +pv || 0 };
      p.needsCheck = quality === '-1';
      p.verified = quality === '2';
      if (p.needsCheck) {
        p.preview = true;
        p.embedded = false;
        p.faces = [];
        p.emb = p.pixels = p.hash = null;
        p.blink = p.blur = false;
      }
      if (!p.exif) p.time = p.modified || 0;
      p.emb = unpack(p.emb, Int8Array);
      p.pixels = unpack(p.pixels, Uint8Array);
      list.push(p);
      after = p.id;
    }
    if (chunk.length < 384) return list;
  }
}
function req(r) {
  return new Promise((res, rej) => {
    r.onsuccess = () => res(r.result);
    r.onerror = () => rej(r.error);
  });
}
// Copy the legacy database in small transactions. Never upgrade or mutate it.
// If interrupted, the native INSERT is idempotent and the next launch retries.
export async function migrate(progress) {
  if ((await db('info')).legacy) return;
  if ((await indexedDB.databases()).some((x) => x.name === 'shizhen')) {
    const old = await req(indexedDB.open('shizhen'));
    try {
      if (old.objectStoreNames.contains('photos')) {
        const source = () => old.transaction('photos').objectStore('photos');
        const count = await req(source().count());
        let from,
          n = 0;
        while (n < count) {
          const chunk = await req(source().getAll(from, 32));
          if (!chunk.length) break;
          await db('legacy', { batch: JSON.stringify(chunk.map(encode)) });
          from = IDBKeyRange.lowerBound(chunk.at(-1).id, true);
          n += chunk.length;
          progress(n, count);
        }
      }
    } finally {
      old.close();
    }
  }
  await db('migrated');
}
