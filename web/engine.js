import { FaceLandmarker, FilesetResolver, ImageEmbedder } from './lib/vision_bundle.mjs';
import { parse, thumbnail } from './lib/exifr.mjs';

const clamp = (v, lo, hi) => Math.min(hi, Math.max(lo, v));
let loading;
export const models = {};
export function ready() {
  if (!loading)
    loading = (async () => {
      const vision = await FilesetResolver.forVisionTasks(new URL('./lib', location.href).href);
      const opts = (file) => ({
        baseOptions: { modelAssetPath: './models/' + file, delegate: 'CPU' },
        runningMode: 'IMAGE',
      });
      try {
        models.face = await FaceLandmarker.createFromOptions(vision, {
          ...opts('face.task'),
          numFaces: 6,
          minFaceDetectionConfidence: 0.44,
          outputFaceBlendshapes: true,
        });
      } catch (e) {
        console.error('Face', e);
      }
      try {
        models.scene = await ImageEmbedder.createFromOptions(vision, {
          ...opts('scene.tflite'),
          l2Normalize: true,
        });
      } catch (e) {
        console.error('Scene', e);
      }
    })().catch((e) => console.error(e));
  return loading;
}
function buffer(w, h = w) {
  let c = document.createElement('canvas');
  c.width = w;
  c.height = h;
  return c.getContext('2d', { willReadFrequently: true, alpha: false });
}
function scaled(image, max) {
  const q = Math.min(1, max / Math.max(image.width, image.height));
  const ctx = buffer(Math.max(1, Math.round(image.width * q)), Math.max(1, Math.round(image.height * q)));
  ctx.imageSmoothingQuality = 'high';
  ctx.drawImage(image, 0, 0, ctx.canvas.width, ctx.canvas.height);
  return ctx.canvas;
}
// Only blink weights, eyelid ratio and a bounding box are retained per face.
function detect(img) {
  const r = models.face.detect(img);
  return r.faceLandmarks
    .map((pts, i) => {
      const values = r.faceBlendshapes[i].categories;
      const blink = (side) => values.find((v) => v.categoryName === 'eyeBlink' + side)?.score || 0;
      const x = pts.map((v) => v.x),
        y = pts.map((v) => v.y);
      const left = clamp(Math.min(...x), 0, 1),
        top = clamp(Math.min(...y), 0, 1);
      const w = clamp(Math.max(...x), 0, 1) - left,
        h = clamp(Math.max(...y), 0, 1) - top;
      const dist = (a, b) => Math.hypot((x[a] - x[b]) * img.width, (y[a] - y[b]) * img.height);
      const ear = (dist(159, 145) / Math.max(1, dist(33, 133)) + dist(386, 374) / Math.max(1, dist(362, 263))) / 2;
      const l = blink('Left'),
        rr = blink('Right');
      const closed =
        (Math.max(l, rr) > 0.69 && Math.min(l, rr) > 0.18) ||
        (Math.min(l, rr) > 0.45 && (l + rr) / 2 > 0.57) ||
        (ear < 0.135 && Math.max(l, rr) > 0.42);
      return { x: left, y: top, w, h, l, rr, ear, closed };
    })
    .filter((v) => v.w > 0 && v.h > 0)
    .sort((a, b) => Number(b.closed) - Number(a.closed) || b.w * b.h - a.w * a.h);
}
// Edge energy relative to first differences at a common scale. With a face,
// measure the face crop. Otherwise use a high percentile of central tiles.
function sharpness(img, face) {
  const W = img.width,
    H = img.height;
  let x = 0,
    y = 0,
    w = W,
    h = H;
  if (face) {
    x = face.x * W;
    y = face.y * H;
    w = face.w * W;
    h = face.h * H;
  }
  const scale = Math.min(1, (face ? 260 : 768) / Math.max(w, h));
  const ctx = buffer(Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)));
  const a = ctx.canvas.width,
    b = ctx.canvas.height;
  ctx.imageSmoothingQuality = 'high';
  ctx.drawImage(img, x, y, w, h, 0, 0, a, b);
  const rgba = ctx.getImageData(0, 0, a, b).data,
    g = new Uint8Array(a * b);
  let lum = 0;
  for (let p = 0; p < g.length; p++) {
    g[p] = (rgba[p * 4] * 77 + rgba[p * 4 + 1] * 150 + rgba[p * 4 + 2] * 29) >> 8;
    lum += g[p];
  }
  let tiles = [];
  const cols = face ? 3 : 6,
    rows = face ? 3 : 5;
  for (let j = 0; j < rows; j++)
    for (let i = 0; i < cols; i++) {
      if (!face && (i === 0 || i === cols - 1) && (j === 0 || j === rows - 1)) continue;
      let e = 0,
        d = 0,
        n = 0;
      for (let yy = Math.floor((b * j) / rows) + 1; yy < Math.floor((b * (j + 1)) / rows) - 1; yy++)
        for (let xx = Math.floor((a * i) / cols) + 1; xx < Math.floor((a * (i + 1)) / cols) - 1; xx++) {
          let k = yy * a + xx;
          e += (4 * g[k] - g[k - 1] - g[k + 1] - g[k - a] - g[k + a]) ** 2;
          d += (g[k] - g[k + 1]) ** 2 + (g[k] - g[k + a]) ** 2;
          n++;
        }
      tiles.push(Math.sqrt(e / (n || 1)) * Math.min(1, Math.sqrt(e / (d + 1))));
    }
  tiles.sort((u, v) => u - v);
  return { sharp: tiles[Math.floor(tiles.length * (face ? 0.72 : 0.83))], light: lum / g.length };
}
function spatial(img) {
  const ctx = buffer(12, 10);
  ctx.imageSmoothingQuality = 'high';
  ctx.drawImage(img, 0, 0, 12, 10);
  const px = ctx.getImageData(0, 0, 12, 10).data,
    out = new Uint8Array(360);
  for (let i = 0; i < 120; i++) out.set(px.subarray(i * 4, i * 4 + 3), i * 3);
  return out;
}
export function source(p, peek = false) {
  return p.sample != null ? './sample/' + p.sample + '.jpg' : './media/' + p.id + (peek ? '?head=1' : '');
}
const rawTypes = new Set('dng cr2 cr3 crw nef nrw arw sr2 srf raf rw2 orf pef srw 3fr fff iiq rwl mrw erf kdc dcr raw'.split(' '));
const photoTypes = new Set([...rawTypes, ...'jpg jpeg jfif png webp bmp avif heic heif hif'.split(' ')]);
export function photoFilter(query) {
  const terms = query.trim().toLowerCase().split(/\s+/).map((term) => {
    const type = term.replace(/^\./, '');
    if (term === 'raw') return (_, ext) => rawTypes.has(ext);
    if (photoTypes.has(type)) return (_, ext) => type === ext;
    const digits = /^\d{4}([./-]\d{2}){1,2}$/.test(term) ? term.replace(/\D/g, '') : term;
    return (name, _, day) => name.includes(term) || name.includes(digits) || (digits.length >= 4 && day.startsWith(digits));
  });
  return (photo) => {
    const name = photo.name.toLowerCase(), ext = name.slice(name.lastIndexOf('.') + 1);
    const day = photo.time && photo.day ? String(photo.day) : '';
    return terms.every((term) => term(name, ext, day));
  };
}

// A RAW file can carry a JPEG outside the standard EXIF thumbnail directory.
// Only inspect bytes already read by the capped preview request.
async function embeddedJpeg(file) {
  const b = new Uint8Array(await file.arrayBuffer());
  let start = -1,
    best = null;
  for (let j = 0; j < b.length - 2; j++) {
    if (b[j] !== 255) continue;
    if (b[j + 1] === 216 && b[j + 2] === 255 && start < 0) start = j;
    if (b[j + 1] === 217 && start >= 0) {
      const n = j + 2 - start;
      if (n > 1024 && n > (best?.length || 0)) best = b.slice(start, j + 2);
      start = -1;
    }
  }
  return best;
}
function nativeTime(value) {
  if (!value) return 0;
  const normalized = value.replace(/^(\d{4}):(\d{2}):(\d{2}) /, '$1-$2-$3T');
  const stamp = Date.parse(normalized);
  return stamp > 0 ? stamp : 0;
}
export async function analyse(input, peek = false, fresh = false) {
  let p = {
    ...input,
    preview: peek,
    faces: [],
    fail: null,
    noFace: false,
    noScene: false,
    emb: null,
    hash: null,
    thumb: null,
    pixels: null,
    embedded: false,
    blink: false,
    blur: false,
    lowRes: false,
    width: 0,
    height: 0,
  };
  const url = source(input, peek) + (input.sample == null && !peek ? (fresh ? '?fresh=1' : '?scan=1') : '');
  const res = await fetch(url, { cache: 'no-store', signal: AbortSignal.timeout(150000) });
  if (res.status === 503) throw Error('源文件离线');
  const nativeHash = res.headers.get('X-Source-Hash');
  if (res.headers.get('X-Reuse')) return { id: p.id, reuse: true, hash: nativeHash };
  if (res.status === 409)
    throw Object.assign(Error('文件已更改，请重新导入'), { invalid: true, changed: true });
  if (res.status === 422)
    throw Object.assign(Error('文件可能不完整或无法解码'), { invalid: true });
  if (!res.ok) throw Error('无法读取文件');
  const header = res.headers.get('X-Frame-Info');
  const decoded =
    header && JSON.parse(new TextDecoder().decode(Uint8Array.from(atob(header), (ch) => ch.charCodeAt(0))));
  const file = await res.blob();
  const info = decoded
    ? null
    : await parse(file, {
        pick: [
          'Model',
          'DateTimeOriginal',
          'CreateDate',
          'GPSLatitude',
          'GPSLongitude',
          'GPSLatitudeRef',
          'GPSLongitudeRef',
          'Orientation',
        ],
        gps: true,
        translateValues: false,
      }).catch(() => null);
  const t = nativeTime(decoded?.captured) || +(info?.DateTimeOriginal || info?.CreateDate);
  p.camera = decoded?.camera || info?.Model || '';
  p.raw = !!decoded?.raw;
  if (decoded && !p.raw && !/\.(heif|heic|hif)$/i.test(p.name)) p.detectedFormat = 'HEIC';
  if (Number.isFinite(decoded?.lat) && Number.isFinite(decoded?.lon) && (decoded.lat !== 0 || decoded.lon !== 0))
    p.loc = [decoded.lat, decoded.lon];
  p.time = input.sample != null ? input.time : t > 0 ? t : input.modified || 0;
  p.exif = t > 0;
  if (Number.isFinite(info?.latitude) && Number.isFinite(info?.longitude)) p.loc = [info.latitude, info.longitude];
  let data = file,
    orientation = 'from-image';
  if (decoded) {
    p.preview = p.embedded = !!decoded.preview || decoded.integrity !== 'checked';
    p.invalid = p.preview;
    p.hash = res.headers.get('X-Source-Hash');
  } else if (peek && file.size < p.size) {
    const tiny = (await thumbnail(file).catch(() => null)) || (await embeddedJpeg(file));
    if (!tiny?.byteLength) return { ...p, fail: '没有内嵌预览' };
    data = new Blob([tiny], { type: 'image/jpeg' });
  } else {
    p.preview = false;
    if (nativeHash) p.hash = nativeHash;
    else {
      const digest = await crypto.subtle.digest('SHA-256', await file.arrayBuffer());
      p.hash = Array.from(new Uint8Array(digest), (v) => v.toString(16).padStart(2, '0')).join('');
    }
  }
  let original;
  try {
    original = await createImageBitmap(data, { imageOrientation: orientation });
  } catch {
    // Corrupt embedded thumbnails do not establish that the original is bad.
    throw Object.assign(Error('格式不支持或照片损坏'), { invalid: !p.preview || !!decoded });
  }
  p.width = decoded?.width || original.width;
  p.height = decoded?.height || original.height;
  let img = scaled(original, 1280);
  original.close();
  if (p.preview && info?.Orientation >= 2 && info.Orientation <= 8) {
    const o = info.Orientation,
      w = img.width,
      h = img.height,
      ctx = buffer(o >= 5 ? h : w, o >= 5 ? w : h);
    ctx.setTransform(
      ...[
        null,
        null,
        [-1, 0, 0, 1, w, 0],
        [-1, 0, 0, -1, w, h],
        [1, 0, 0, -1, 0, h],
        [0, 1, 1, 0, 0, 0],
        [0, 1, -1, 0, h, 0],
        [0, -1, -1, 0, h, w],
        [0, -1, 1, 0, 0, w],
      ][o],
    );
    ctx.drawImage(img, 0, 0);
    img = ctx.canvas;
    p.width = img.width;
    p.height = img.height;
  }
  p.thumb = scaled(img, 448).toDataURL('image/webp', 0.83);
  p.pixels = spatial(img);
  await ready();
  try {
    p.faces = detect(img);
  } catch {
    p.noFace = true;
  }
  try {
    const vec = models.scene.embed(img).embeddings[0].floatEmbedding;
    p.emb = Int8Array.from(vec, (n) => clamp(Math.round(n * 384), -127, 127));
  } catch {
    p.noScene = true;
  }
  // Measure focus on the largest subject even if a background blink was
  // sorted first for the review panel.
  const subject = p.faces.reduce((a, b) => (!a || b.w * b.h > a.w * a.h ? b : a), null);
  Object.assign(p, sharpness(img, subject));
  p.focusLargest = true;
  p.blink = p.faces.some((f) => f.closed);
  p.blur = p.sharp < (p.faces.length ? 3.6 : 4.3);
  p.lowRes = Math.max(p.width, p.height) < 480;
  p.score = Math.round(
    52 +
      Math.min(38, Math.log(1 + p.sharp) * 11) -
      Math.abs(p.light - 128) / 9 -
      (p.blur ? 26 : 0) -
      (p.blink ? 32 : 0) -
      (p.lowRes ? 17 : 0) -
      (p.preview ? 10 : 0),
  );
  return p;
}
export function status(p) {
  return p.mark || p.auto;
}
export function similar(a, b, norms) {
  if (!a || !b || a.length !== b.length) return 0;
  let ab = 0, aa = norms?.get(a), bb = norms?.get(b);
  if (aa !== undefined && bb !== undefined) {
    for (let i = 0; i < a.length; i++) ab += a[i] * b[i];
    return ab / Math.sqrt(aa * bb || 1);
  }
  aa = bb = 0;
  for (let i = 0; i < a.length; i++) {
    ab += a[i] * b[i];
    aa += a[i] * a[i];
    bb += b[i] * b[i];
  }
  norms?.set(a, aa);
  norms?.set(b, bb);
  return ab / Math.sqrt(aa * bb || 1);
}
function diff(a, b) {
  if (!a || !b) return 255;
  let sum = 0;
  for (let i = 0; i < a.length; i++) sum += Math.abs(a[i] - b[i]);
  return sum / a.length;
}
function km(a, b) {
  if (!a || !b) return null;
  const f = Math.PI / 180;
  return (
    12742 *
    Math.asin(
      Math.sqrt(
        clamp(
          Math.sin(((a[0] - b[0]) * f) / 2) ** 2 +
            Math.cos(a[0] * f) * Math.cos(b[0] * f) * Math.sin(((a[1] - b[1]) * f) / 2) ** 2,
          0,
          1,
        ),
      ),
    )
  );
}
// File-name dates are estimates only. Never write them to EXIF or mistake
// a batch copy time for the moment a shutter was pressed.
export function nameTime(name, now = Date.now()) {
  const stem = (name || '').replace(/\.[^.]+$/, '');
  const valid = (t) => t >= Date.UTC(1990, 0, 1) && t <= now + 86400000;
  const d = stem.match(
    /(?:^|[^\d])((?:19|20)\d{2})[-_.]?([01]\d)[-_.]?([0-3]\d)[T _.-]?([0-2]\d)[:_.-]?([0-5]\d)[:_.-]?([0-5]\d)(?!\d)/,
  );
  if (d) {
    const [y, m, day, h, min, s] = d.slice(1).map(Number);
    const date = new Date(y, m - 1, day, h, min, s);
    if (valid(+date) && date.getMonth() === m - 1 && date.getDate() === day && date.getHours() === h) return +date;
  }
  const match = stem.match(/(?:^|[^\d])(1\d{12})(?!\d)/);
  return match && valid(+match[1]) ? +match[1] : 0;
}
const naturalOrder = new Intl.Collator('zh-CN', { numeric: true });
const compareTime = (a, b) =>
  a.time - b.time || naturalOrder.compare(a.name, b.name) || String(a.id).localeCompare(String(b.id));
function clock(p, now) {
  if (p.sample != null) p.clock = '示例时间';
  else if (p.exif && p.time > 0) p.clock = '拍摄时间';
  else {
    const guess = nameTime(p.name, now);
    p.clock = guess ? '文件名推测' : '修改时间';
    p.time = guess || p.modified || p.time || 0;
  }
  const d = new Date(p.time);
  p.day = d.getFullYear() * 10000 + (d.getMonth() + 1) * 100 + d.getDate();
  p.uncertain = p.clock === '修改时间';
}
function compatibleContext(a, b) {
  return a.uncertain === b.uncertain && (!a.uncertain || a.folder === b.folder) &&
    (!a.loc || !b.loc || km(a.loc, b.loc) <= 0.2);
}
function near(a, b, cosine) {
  return compatibleContext(a, b) && diff(a.pixels, b.pixels) < 35 && (cosine ?? similar(a.emb, b.emb)) > 0.76;
}
function splitScene(g, p, mode) {
  const prev = g.at(-1),
    first = g[0];
  if (prev.day !== p.day || p.uncertain !== prev.uncertain) return true;
  const dt = (p.time - prev.time) / 60000;
  const span = (p.time - first.time) / 60000;
  const distance = km(g.lastLoc, p.loc),
    radius = km(g.anchor, p.loc);
  if (distance > 1.6 || radius > 2.5) return true;
  if (p.uncertain) {
    // Imported pictures without a reliable time use small visual neighborhoods.
    if (p.folder !== prev.folder || dt > 90 || g.length >= 36) return true;
    const sim = Math.max(similar(p.emb, prev.emb), similar(p.emb, first.emb));
    return sim < 0.41 && diff(p.pixels, prev.pixels) > 36;
  }
  if (p.sample != null) return dt >= 55;
  const factor = mode === 'fine' ? 0.48 : mode === 'wide' ? 1.6 : 1;
  if (dt > 160 * factor || span > 300 * factor || g.length >= 100) return true;
  if (
    (p.clock === '文件名推测' || prev.clock === '文件名推测') &&
    dt > 20 * factor &&
    similar(p.emb, prev.emb) < 0.24 &&
    similar(p.emb, first.emb) < 0.28 &&
    diff(p.pixels, prev.pixels) > 45
  )
    return true;
  if (dt <= 18 * factor) return false;
  const visual = Math.max(similar(p.emb, prev.emb), similar(p.emb, first.emb));
  const located = distance != null && distance < 0.35;
  if (distance > 0.75 && dt > 30 * factor) return true;
  if (visual > 0.64 || located) return false;
  if (dt > 85 * factor) return true;
  return dt > 42 * factor && visual < 0.32 && diff(p.pixels, prev.pixels) > 43;
}
function appendScene(scenes, p, mode) {
  let g = scenes.at(-1);
  if (!g || splitScene(g, p, mode)) {
    g = [];
    scenes.push(g);
  }
  if (p.loc) {
    g.anchor ??= p.loc;
    g.lastLoc = p.loc;
  }
  p.scene = scenes.length;
  g.push(p);
}
function quality(p) {
  p.auto = 'keep';
  p.feature = false;
  p.burst = 0;
  p.best = false;
  p.reasons = [];
  if (p.fail || p.needsCheck) {
    p.auto = 'review';
    p.score = 0;
    p.reasons.push(p.fail || (p.reimport ? '原片信息已变化，请重新导入' : '原片待核验 · 暂停精选和共享'));
    return;
  }
  const faces = p.faces || [];
  for (const f of faces) {
    const lo = Math.min(f.l, f.rr),
      hi = Math.max(f.l, f.rr);
    const scale = Math.min(1, 1280 / Math.max(p.width, p.height));
    const small = Math.min(f.w * p.width, f.h * p.height) * scale < 52;
    // Both eyes should agree. Geometry can corroborate a softer blink score.
    const both = (lo >= 0.45 && lo + hi >= 1.14) || (lo >= 0.36 && hi > 0.68 && f.ear < 0.155);
    const strong = lo > 0.6 && hi > 0.7;
    const candidate = f.closed || both || strong;
    f.suspect = !!(candidate && (strong || (both && !small && !(f.ear > 0.24))));
    f.ambiguous = !!(candidate && !f.suspect);
  }
  p.blink = faces.some((f) => f.suspect);
  p.eyeCheck = !p.blink && faces.some((f) => f.ambiguous);
  const face = p.focusLargest ? faces.reduce((a, b) => (!a || b.w * b.h > a.w * a.h ? b : a), null) : faces[0];
  const tiny =
    face && Math.min(face.w * p.width, face.h * p.height) * Math.min(1, 1280 / Math.max(p.width, p.height)) < 64;
  const sharp = p.sharp ?? 10,
    light = p.light ?? 128;
  const px = p.pixels;
  let contrast = 0,
    avg = 0;
  if (px?.length) {
    for (let i = 0; i < px.length; i += 3) {
      const y = 0.299 * px[i] + 0.587 * px[i + 1] + 0.114 * px[i + 2];
      avg += y;
      contrast += y * y;
    }
    avg /= px.length / 3;
    contrast = Math.sqrt(Math.max(0, contrast / (px.length / 3) - avg * avg));
  }
  const flat = px?.length && contrast < 8;
  // A white document can have a high average but plenty of crisp detail.
  const dark = px?.length && avg < 16 && contrast < 17 && sharp < 10,
    bright = px?.length && avg > 242 && contrast < 17 && sharp < 10;
  p.extreme = !!(px?.length && (avg < 16 || avg > 242));
  const soft = sharp < (face ? 3.6 : 4.3);
  p.blur = !!(soft && !p.preview && !p.lowRes && !tiny && !flat && !dark && !bright);
  if (p.blink) p.reasons.push('疑似闭眼');
  if (p.eyeCheck) p.reasons.push('眼部状态不确定');
  if (p.blur) p.reasons.push(face ? '面部可能失焦' : '主体可能失焦');
  else if (soft && tiny && !p.preview && !p.lowRes) p.reasons.push('人脸较小，清晰度待确认');
  if (dark || bright) p.reasons.push(dark ? '画面过暗' : '画面过亮');
  else if (flat && soft) p.reasons.push('画面细节较少');
  if (p.preview) p.reasons.push(p.embedded ? '仅能解码内嵌预览' : '仅分析预览');
  else if (p.lowRes) p.reasons.push('分辨率较低');
  if (p.noFace) p.reasons.push('人脸模型未运行');
  if (p.noScene) p.reasons.push('场景模型未运行');
  if (p.verified === false && !p.reasons.length) p.reasons.push('原片分析未完成');
  if (p.reasons.length) p.auto = 'review';
  p.score = Math.round(
    48 +
      Math.min(35, 10 * Math.log1p(sharp)) -
      Math.abs(light - 128) / 10 +
      Math.min(8, Math.log2(1 + ((p.width || 0) * (p.height || 0)) / 250000) * 2) +
      (face && !tiny && !p.blink ? 4 : 0) -
      (p.blur ? 26 : 0) -
      (p.blink ? 32 : 0) -
      (p.reasons.length ? 10 : 0) -
      (p.extreme ? 20 : 0),
  );
}
function comparable(p) {
  // Example photos have no catalog quality. A partial catalog analysis,
  // even one with a known digest, must not cause automatic rejection.
  return !p.fail && !p.preview && !p.needsCheck && p.verified !== false;
}
function twinOf(p, q, norms) {
  if (!comparable(q) || p.scene !== q.scene || !compatibleContext(p, q)) return false;
  const delta = diff(p.pixels, q.pixels);
  // Test inexpensive pixel thresholds before comparing 1024-component vectors.
  if (p.uncertain) return delta < 6 && similar(p.emb, q.emb, norms) > 0.955;
  if (p.clock === '文件名推测' || q.clock === '文件名推测') return delta < 18 && similar(p.emb, q.emb, norms) > 0.87;
  if (delta >= 26) return false;
  const sim = similar(p.emb, q.emb, norms);
  return (sim > 0.8 && delta < 26) || (sim > 0.68 && delta < 12) || (sim > 0.48 && delta < 4);
}
function sameView(p, q) {
  return p.scene === q.scene && compatibleContext(p, q) &&
    Math.abs((q.width * p.height) / (p.width * q.height) - 1) < 0.02 &&
    diff(q.pixels, p.pixels) < 3.5 && similar(q.emb, p.emb) > 0.965;
}
// Three 24-bit horizontal-gradient bands find likely re-encodes within a
// scene, including those outside the short capture window. Check the first
// image too so a sequence of tiny changes can't bridge unrelated locations.
function visualTwin(p, index, bursts) {
  if (!p.pixels || !p.emb || p.preview || !p.width || !p.height) return;
  const px = p.pixels,
    keys = [];
  let details = 0;
  for (let band = 0; band < 3; band++) {
    let key = band + 1;
    for (let y = band; y < 9; y += 3)
      for (let x = 1; x < 9; x++) {
        const i = (y * 12 + x) * 3;
        const d = px[i] + 2 * px[i + 1] + px[i + 2] - px[i + 3] - 2 * px[i + 4] - px[i + 5];
        if (Math.abs(d) > 16) details++;
        key = key * 2 + Number(d > 0);
      }
    keys.push(key);
  }
  if (details < 10) return;
  for (const key of keys) {
    const bucket = index.get(key);
    if (!bucket) continue;
    for (const q of bucket) {
      if (q.id === p.id || !sameView(p, q)) continue;
      const anchor = q.burst ? bursts[q.burst - 1][0] : q;
      if (anchor === q || sameView(p, anchor)) return q;
    }
  }
  for (const key of keys) {
    const bucket = index.get(key) || [];
    if (bucket.length >= 10) bucket.shift();
    bucket.push(p);
    index.set(key, bucket);
  }
}
// Exact content groups are independent of scene heuristics and mark edits.
// Never count preview hashes, unreadable rows, or unverified legacy entries.
export function exactCopies(rows, demo = false) {
  const byHash = new Map(), photos = [], group = new Map(), members = new Map();
  let bytes = 0, cross = 0;
  for (const p of rows) {
    // Only the built-in album uses the bundled sample manifest instead of a
    // catalog verification flag. Never promote its rows to verified originals.
    const sample = demo && Number.isInteger(p.sample) && p.verified == null;
    if ((!sample && !p.verified) || p.needsCheck || p.preview || p.fail || !/^[0-9a-f]{64}$/.test(p.hash)) continue;
    if (!byHash.has(p.hash)) byHash.set(p.hash, []);
    byHash.get(p.hash).push(p);
  }
  for (const [hash, matches] of byHash) {
    if (matches.length < 2) continue;
    group.set(hash, group.size + 1);
    members.set(hash, matches);
    if (matches.some(p => p.album !== matches[0].album)) cross++;
    bytes += (matches.length - 1) * matches[0].size;
    for (const p of matches) photos.push(p);
  }
  return { photos, count: group.size, group, members, bytes, cross };
}
// Use the entire open album, never the current search results or phone share.
// The warning reflects manual decisions without changing the original auto
// values shared with the phone. Clearing a mark must remain reversible.
export function rejectedCopies(copies) {
  const groups = new Map(), photos = [];
  for (const [hash, matches] of copies.members) {
    if (!matches.every(p => status(p) === 'reject')) continue;
    groups.set(hash, matches.length);
    for (const p of matches) photos.push(p);
  }
  return { groups, photos };
}
export function organize(rows, limit = 2, density = 10, mode = 'balanced') {
  const now = Date.now();
  // Reuse vector norms only within one pass over the current album.
  const norms = new WeakMap();
  for (const p of rows) {
    clock(p, now);
    quality(p);
  }
  rows.sort(compareTime);
  const scenes = [],
    bursts = [],
    exact = new Map(),
    visual = new Map();
  for (let i = 0; i < rows.length; i++) {
    const p = rows[i];
    appendScene(scenes, p, mode);
    // Only byte-identical copies can be linked across scenes.
    if (scenes.at(-1).length === 1) visual.clear();
    if (!comparable(p)) continue;
    let twin = p.hash && exact.get(p.hash);
    if (p.hash && !twin) exact.set(p.hash, p);
    if (!twin) twin = visualTwin(p, visual, bursts);
    if (!twin && p.time)
      for (let j = i - 1; j >= Math.max(0, i - 20); j--) {
        const q = rows[j];
        if (p.scene !== q.scene || p.time - q.time > 12000) break;
        if (!twinOf(p, q, norms)) continue;
        // A slow pan must not turn a long series into one chain.
        const anchor = q.burst ? bursts[q.burst - 1][0] : q;
        if (anchor !== q && (p.time - anchor.time > 20000 || !twinOf(p, anchor, norms))) continue;
        twin = q;
        break;
      }
    if (twin) {
      if (!twin.burst) twin.burst = bursts.push([twin]);
      p.burst = twin.burst;
      bursts[p.burst - 1].push(p);
    }
  }
  for (const g of bursts) {
    const ranked = g
      .slice()
      .sort((a, b) => Number(b.auto === 'keep') - Number(a.auto === 'keep') || b.score - a.score);
    const best = ranked[0];
    best.best = true;
    const seen = new Set();
    for (const p of ranked) {
      if (p.hash && seen.has(p.hash)) {
        p.auto = p.preview ? 'review' : 'reject';
        p.reasons.unshift('完全重复');
      } else if (p !== best) {
        p.auto = 'review';
        const close = diff(p.pixels, best.pixels) < 8 && similar(p.emb, best.emb) > 0.94;
        p.reasons.unshift(!!p.raw !== !!best.raw ? '跨格式相似照' : close ? '高度相似' : '相似连拍');
      }
      if (p.hash) seen.add(p.hash);
    }
  }
  feature(scenes, limit, density);
  return { scenes, bursts };
}
function eligiblePick(p) {
  return !p.fail && !p.needsCheck && !p.preview;
}
function distinctnessPenalty(p, chosen) {
  let strongest = 0;
  for (const q of chosen) {
    if (p === q || (p.burst && q.burst === p.burst) || (p.hash && p.hash === q.hash)) return Infinity;
    // Reuse this cosine for both the composition check and the ranking.
    const similarity = similar(p.emb, q.emb);
    if (near(p, q, similarity)) return Infinity;
    strongest = Math.max(strongest, similarity);
  }
  return strongest * 23;
}
// Rank representatives within each scene. Use a day-first pass across
// scenes so a single long shoot cannot consume the entire album budget.
export function feature(scenes, limit = 2, density = 10) {
  let total = 0;
  const candidates = [];
  for (const g of scenes) {
    total += g.length;
    for (const p of g) {
      p.feature = false;
      p.pickReason = '';
    }
    const valid = g.filter((p) => eligiblePick(p) && status(p) === 'keep');
    const chosen = [];
    for (let k = 0; k < Math.min(limit, Math.ceil(valid.length / 6)); k++) {
      let best = null,
        top = -Infinity;
      for (const p of valid) {
        // Give explicit inclusion precedence even with a low quality score.
        const manual = p.mark === 'keep', previousManual = best?.mark === 'keep';
        if (previousManual && !manual) continue;
        const penalty = distinctnessPenalty(p, chosen);
        if (penalty === Infinity) continue;
        const rank = p.score + (p.best ? 4 : 0) - penalty;
        if ((manual && !previousManual) || rank > top) {
          best = p;
          top = rank;
        }
      }
      if (!best) break;
      candidates.push({
        p: best,
        value: top + Math.min(12, Math.log2(valid.length) * 4) - (best.uncertain ? 6 : 0) - k * 17,
        k,
      });
      chosen.push(best);
    }
  }
  const cap = density >= 100 || total <= 30 ? total : Math.ceil((total * density) / 100);
  const days = new Map(),
    used = new Set(),
    hashes = new Set(),
    picked = [];
  candidates.sort((a, b) => b.value - a.value || compareTime(a.p, b.p));
  const take = ({ p, k }, reason) => {
    if (picked.length >= cap || p.feature || used.has(p.burst) || hashes.has(p.hash)) return;
    const day = days.get(p.day) || [];
    if (p.mark !== 'keep' && day.slice(-32).some((q) => near(q, p))) return;
    p.feature = true;
    p.pickReason = p.mark === 'keep' ? '手动入选优先' : k ? '补充不同构图' : reason;
    day.push(p);
    days.set(p.day, day);
    picked.push(p);
    if (p.burst) used.add(p.burst);
    if (p.hash) hashes.add(p.hash);
  };
  for (const c of candidates) if (c.p.mark === 'keep') take(c, '手动入选优先');
  // Reserve room for other exceptional scenes from a busy day.
  for (const c of candidates) {
    if (picked.length >= Math.ceil(cap * 0.72)) break;
    if (!days.has(c.p.day)) take(c, '优先覆盖不同日期');
  }
  for (const c of candidates) take(c, c.p.best ? '连拍优选' : '场景代表照');
  // Keep the automatic choice available when a scene override is released.
  for (const group of scenes) {
    const fixed = group.some((p) => p.pinned && eligiblePick(p));
    for (const p of group) {
      p.aiReason = p.pickReason;
      if (fixed) {
        p.feature = !!p.pinned && eligiblePick(p);
        p.pickReason = p.feature ? '手动固定代表照' : '';
      }
    }
  }
}
