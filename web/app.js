import { virtualAlbum } from './virtual.js';
import { checkPanel } from './checkPanel.js';
import { viewOriginal, OriginalError } from './original.js';
let virtualGrid;
import qrcode from './lib/qrcode.js';
import glyphs from './icons.js';
import { exactCopies, rejectedCopies, photoFilter, analyse, source, organize, status, feature, eligiblePick, ready, models } from './engine.js';
import { db, loadAlbum, encode, migrate, canSharePhoto, requireVerification } from './library.js';

const $ = (id) => document.getElementById(id),
  icon = (name, size = 18) =>
    `<svg width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${glyphs[name] || ''}</svg>`;
const esc = (v) =>
  String(v ?? '').replace(
    /[&<>"']/g,
    (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c],
  );
const label = { keep: '已入选', review: '待复核', reject: '已剔除' },
  sym = { keep: 'Check', review: 'Clock3', reject: 'X' };
const pad = (n) => String(n).padStart(2, '0');
function date(t, year = true) {
  if (!t) return '未知时间';
  let d = new Date(t);
  return (year ? d.getFullYear() + ' 年 ' : '') + (d.getMonth() + 1) + ' 月 ' + d.getDate() + ' 日';
}
function time(t) {
  let d = new Date(t);
  return pad(d.getHours()) + ':' + pad(d.getMinutes());
}
function span(list) {
  const a = list[0]?.time,
    b = list.at(-1)?.time;
  if (!list.length) return '还没有照片';
  return (
    date(a) + (date(a) !== date(b) ? ' – ' + date(b, new Date(a).getFullYear() !== new Date(b).getFullYear()) : '')
  );
}
const tag = (p) => (p.sample != null ? source(p) : p.fail ? null : './thumb/' + p.id + '?rev=' + (p.rev || 0));
const badge = (p, big = false) =>
  `<span class="badge ${status(p)}" title="${label[status(p)]}">${icon(sym[status(p)], big ? 16 : 13)}</span>`;
const navs = {
  all: ['Images', '全部照片'],
  scenes: ['LayoutGrid', '场景分组'],
  picks: ['Sparkles', '旅行精选'],
  favorites: ['Heart', '我的收藏'],
  burst: ['Layers', '连拍对比'],
  eyes: ['EyeClosed', '疑似闭眼'],
  blur: ['Focus', '疑似失焦'],
  duplicate: ['Copy', '相似与重复'],
  copies: ['Layers', '相同原片'],
  rejected: ['TriangleAlert', '整组已剔除'],
  verify: ['ShieldCheck', '原片待核验'],
};
const bridge = window.chrome?.webview;
function send(cmd, extra = {}) {
  bridge?.postMessage({ cmd, ...extra });
}
const dialog = $('dialog'),
  content = $('content'),
  viewer = $('viewer');
let all = [],
  copies = exactCopies([]),
  rejected = rejectedCopies(copies),
  examples = [],
  rows = [],
  scenes = [],
  bursts = [],
  subset = [],
  page = 'all',
  tab = 'all',
  album = 'demo',
  group = 0,
  sort = 'time',
  history = [];
let focus = null,
  mode = '',
  queue = [],
  pair = [],
  faceIdx = 0,
  zoom = 1,
  dx = 0,
  dy = 0,
  position = 0,
  limit = +localStorage.limit || 2,
  density = +localStorage.pickDensity || 10,
  grouping = localStorage.sceneMode || 'balanced';
const densityNames = { 5: '精简 · 5%', 10: '均衡 · 10%', 20: '丰富 · 20%', 100: '不限总量' };
const groupNames = { fine: '细分场景', balanced: '均衡分组', wide: '宽松分组' };
function choices(names, value) {
  return Object.entries(names)
    .map(([k, v]) => `<option value="${k}" ${String(value) === k ? 'selected' : ''}>${v}</option>`)
    .join('');
}
let columns = +localStorage.columns || 4,
  busy = false,
  stop = false,
  hold = false,
  staged = null,
  timer,
  watcher;
const sleep = (ms) => new Promise((y) => setTimeout(y, ms));
const byId = new Map();
const lookup = (id) => byId.get(id);
const titleOf = (key) =>
  key === 'demo'
    ? '山野漫游'
    : key === '*'
      ? '我的照片'
      : all.find((p) => p.album === key)?.albumTitle || '本地相册';
const notify = (text, undo = false) => {
  clearTimeout(timer);
  $('toast').innerHTML =
    `${icon('Check', 16)}<span>${esc(text)}</span>${undo ? '<button data-a="undo">撤销</button>' : ''}`;
  $('toast').hidden = false;
  timer = setTimeout(() => ($('toast').hidden = true), undo ? 3500 : 2700);
};
function modal(title, body, foot = '', fixed = false) {
  dialog.innerHTML = `<div class="dlghead"><h2>${title}</h2>${fixed ? '' : `<button class="square" data-a="close" title="关闭">${icon('X', 20)}</button>`}</div>${body}${foot ? `<div class="foot">${foot}</div>` : ''}`;
  if (!dialog.open) dialog.showModal();
}
const btn = (a, s, ic = '', style = 'btn', attr = '') =>
  `<button class="${style}" data-a="${a}" ${attr}>${ic ? icon(ic, 17) : ''}${s}</button>`;
const sq = (a, ic, t) => btn(a, '', ic, 'square', `title="${t}" aria-label="${t}"`);
function refresh(sceneAnchor = null) {
  ({ scenes, bursts } = organize(rows, limit, density, grouping));
  if (sceneAnchor) group = sceneAnchor.scene;
  copies = exactCopies(rows, album === 'demo');
  render();
}
// A pick quota never changes the scene boundaries, quality or copy index.
function refreshPicks() {
  feature(scenes, limit, density);
  render();
}
const changesWhileLoading = new Map();
async function switchAlbum(key) {
  if (session) await db('stopSharing');
  if (loading) return;
  if (focus) closeViewer();
  loading = true;
  try {
    if (key !== 'demo') content.innerHTML = '<div class="empty">正在读取相册索引…</div>';
    rows = key === 'demo' ? examples.slice() : await loadAlbum(key);
    byId.clear();
    for (const p of rows) byId.set(p.id, p);
    for (const change of changesWhileLoading.values()) requireVerification(lookup(change.id), change);
  } finally {
    changesWhileLoading.clear();
    loading = false;
  }
  resetFind();
  album = key;
  paging = 0;
  localStorage.album = key;
  page = 'all';
  tab = 'all';
  group = 0;
  history = [];
  refresh();
  content.scrollTop = 0;
}
const byName = new Intl.Collator('zh-CN', { numeric: true });
const findInput = $('findPhoto');
function canFind() {
  return page !== 'burst' && page !== 'picks' && (page !== 'scenes' || group);
}
function resetFind() {
  findInput.value = '';
  $('findBar').hidden = true;
}
function beginFind() {
  if (focus) closeViewer();
  $('findBar').hidden = false;
  findInput.focus();
  findInput.select();
}
function applyFind() {
  paging = 0;
  render();
  content.scrollTop = 0;
}
findInput.addEventListener('input', applyFind);
function changePage(id, g = 0) {
  resetFind();
  paging = 0;
  page = id;
  group = g;
  tab = 'all';
  render();
  content.scrollTop = 0;
}
function listFor(id) {
  switch (id) {
    case 'favorites':
      return rows.filter((p) => p.favorite);
    case 'picks':
      return rows.filter((p) => p.feature);
    case 'eyes':
      return rows.filter((p) => p.blink);
    case 'blur':
      return rows.filter((p) => p.blur);
    case 'verify':
      return rows.filter(p => p.needsCheck || p.fail || p.embedded || p.verified === false);
    case 'copies':
      return copies.photos;
    case 'rejected':
      return rejected.photos;
    case 'duplicate':
      return rows.filter((p) => p.reasons.some((t) => t === '完全重复' || t === '高度相似'));
    case 'burst':
      return rows.filter((p) => p.burst);
    case 'scenes':
      return group ? scenes[group - 1] || [] : rows;
    default:
      return rows;
  }
}
function side() {
  const nav = (id) => {
    const n = id === 'rejected' ? rejected.groups.size + ' 组' :
      id === 'scenes' ? scenes.length : id === 'burst' ? bursts.length : listFor(id).length;
    return `<button data-a="page" data-id="${id}" class="row ${page === id ? 'active' : ''}">${icon(navs[id][0], 19)}<span>${navs[id][1]}</span><small>${n}</small></button>`;
  };
  const albums = [...new Set(all.map((p) => p.album))].sort().reverse();
  const lib = (key) =>
    `<button class="row lib ${album === key ? 'chosen' : ''}" data-a="album" data-id="${key}" title="${esc(titleOf(key))}">${icon(key === 'demo' ? 'Image' : 'Folder', 17)}<span>${esc(titleOf(key))}</span>${key === 'demo' ? '<em>示例</em>' : ''}</button>`;
  $('side').innerHTML = `<div class="brand"><div class="mark">${icon('Aperture', 32)}</div>拾帧</div>
    ${btn('import', '导入照片', 'Plus', 'btn prime import')}
    ${pending ? btn('task', '继续扫描 · ' + pending.done + '/' + pending.total, 'Play', 'btn resume') : ''}
    <div class="sidenav">
    <h4>照片库</h4>${['all', 'scenes', 'picks', 'favorites', 'burst'].map(nav).join('')}
    <h4>智能筛查</h4>${['eyes', 'blur', 'duplicate', 'copies'].map(nav).join('')}
    ${rejected.groups.size || page === 'rejected' ? nav('rejected') : ''}${nav('verify')}
    <h4>相册</h4>${all.length ? lib('*') : ''}${albums.map(lib).join('')}${lib('demo')}
    </div>
    <div class="asidefoot">
    ${btn('nas', '网盘与 NAS', 'Cloud', 'row nas')}
    <div class="private">${icon('ShieldCheck', 18)} <span>${session?.inbox ? '正在接收原片' : session ? '局域网共享中' : home.active ? '家庭备份接收中' : home.paired ? '家庭备份已暂停' : '仅在本机处理'}</span> ${sq('settings', 'Settings2', '偏好设置')}</div></div>`;
}
const copyPage = () => page === 'copies' || page === 'rejected';
function copyAlert() {
  return `${icon('TriangleAlert', 17)}<span>本相册有 ${rejected.groups.size} 组相同原片全部标为剔除，原片仍保留。</span>
    ${btn('checkRejected', '查看这些组', '', 'link')}`;
}
function updateCopyAlerts() {
  const banner = $('copyAlert');
  banner.hidden = !rejected.groups.size || !['all', 'copies', 'duplicate'].includes(page);
  banner.innerHTML = banner.hidden ? '' : copyAlert();
  const notice = $('exportCopyAlert');
  if (notice) {
    notice.hidden = !rejected.groups.size;
    notice.innerHTML = notice.hidden ? '' : copyAlert();
  }
}
function header() {
  const outdated = rows.filter(p => p.needsCheck).length;
  const info = page === 'rejected'
    ? `${rejected.groups.size} 组 · ${rejected.photos.length} 张 · 改为已入选或待复核后，本组移出此页`
    : page === 'copies'
    ? `${copies.count} 组 · 跨相册 ${copies.cross} 组 · 多余副本约 ${(copies.bytes / 1048576).toFixed(1)} MB · 仅作对比`
    : page === 'verify' || outdated
      ? `${outdated ? outdated + ' 张原片待核验' : '仅预览或未读取'} · 原片核验后可导出和恢复`
      : '';
  let title = page === 'all' ? titleOf(album) : navs[page][1];
  if (group) title = '场景 ' + pad(group);
  $('header').innerHTML =
    `<div class="heading"><div class="line">${group ? sq('scenes', 'ArrowLeft', '返回全部场景') : ''}<h1 title="${esc(title)}">${esc(title)}</h1>
  ${album === 'demo' ? '<button class="example" data-a="about">示例相册</button>' : ''}
  ${page === 'verify' && album !== 'demo' && listFor('verify').length ? btn('checkFiles', '核验原片', 'Scan', 'btn prime') : ''}</div>
  <div class="meta">${info || (page !== 'all' ? esc(titleOf(album)) + '<i></i>' : '') + span(rows) + '<i></i>' + rows.length + ' 张照片<i></i>' + scenes.length + ' 个场景'}</div></div>
  <div class="tools">${canFind() ? sq('find', 'Search', '查找照片 (Ctrl+F)') : ''}${sq('undo', 'Undo2', '撤销上次标记 (Ctrl+Z)').replace('<button', '<button ' + (history.length ? '' : 'disabled'))}
  ${btn('mobile', session?.inbox ? '手机接收中' : session ? (session.online ? '手机已连接' : '共享中') : '手机互联', 'Link2', session ? 'btn prime' : 'btn')}${btn('export', '导出', 'Download')}${sq('more', 'MoreHorizontal', '相册操作')}</div>`;
}
function render() {
  virtualGrid?.close();
  virtualGrid = null;
  const scroll = content.scrollTop;
  rejected = rejectedCopies(copies);
  updateCopyAlerts();
  side();
  header();
  let base = listFor(page);
  if (canFind() && findInput.value.trim()) base = base.filter(photoFilter(findInput.value));
  let groups = (page === 'scenes' && !group) || page === 'burst' || page === 'picks';
  const tabs = page === 'rejected'
    ? btn('page', '查看所有相同原片', 'Layers', 'link', 'data-id="copies"')
    : ['all', 'keep', 'review', 'reject']
    .map((key) => {
      const n = key === 'all' ? base.length : base.filter((p) => status(p) === key).length;
      return `<button data-a="tab" class="tab ${tab === key ? 'on' : ''}" data-id="${key}">${key === 'all' ? '' : `<b class="dot ${key}"></b>`}${label[key] || '全部'}<small>${n}</small></button>`;
    })
    .join('');
  let summary =
    page === 'burst'
      ? `${bursts.length} 组连拍 · ${base.length} 张照片`
      : page === 'picks'
        ? `${base.length} 张精选 · 覆盖 ${new Set(base.map((p) => p.day)).size} 天`
        : `共 ${scenes.length} 组 · ${rows.filter((p) => p.uncertain).length} 张时间待确认`;
  const tuning =
    page === 'picks'
      ? `<label class="sort">${icon('Sparkles', 15)}<select id="pickMode" aria-label="精选比例">${choices(densityNames, density)}</select>${icon('ChevronDown', 13)}</label>`
      : page === 'scenes' && !group
        ? `<label class="sort">${icon('LayoutGrid', 15)}<select id="sceneMode" aria-label="分组粒度">${choices(groupNames, grouping)}</select>${icon('ChevronDown', 13)}</label>`
        : '';
  $('toolbar').innerHTML =
    `<div class="tabs">${groups ? '<strong>' + summary + '</strong>' : tabs}</div><div class="tools viewtools">
  ${
    groups
      ? tuning
      : copyPage() ? '<span>按内容分组</span>' : `<label class="sort">${icon(sort === 'reverse' ? 'ArrowUpWideNarrow' : 'ArrowDownWideNarrow', 16)}<select id="sort" aria-label="照片排序">
    ${Object.entries({ time: '时间正序', reverse: '时间倒序', name: '文件名', quality: '清晰度' })
      .map(([k, v]) => `<option value="${k}" ${k === sort ? 'selected' : ''}>${v}</option>`)
      .join('')}</select>${icon('ChevronDown', 13)}</label><span class="divider"></span>`
  }
  <label class="slider" title="调整缩略图大小">${icon('LayoutGrid', 15)}<input type="range" min="2" max="7" value="${9 - columns}" id="size" aria-label="缩略图大小">${icon('Grid2X2', 20)}</label></div>`;
  subset = base.filter((p) => groups || tab === 'all' || status(p) === tab);
  if (!groups) {
    $('findCount').textContent = '当前筛选 ' + subset.length + ' 张';
    if (!copyPage() && sort === 'reverse') subset.reverse();
    if (!copyPage() && sort === 'name') subset.sort((a, b) => byName.compare(a.name, b.name));
    if (!copyPage() && sort === 'quality') subset.sort((a, b) => (b.sharp || 0) - (a.sharp || 0));
  }
  content.style.setProperty('--cols', columns);
  $('pages')?.remove();
  if (!subset.length) {
    const msg =
      page === 'rejected' && !rejected.groups.size
        ? '暂无整组被剔除的相同原片'
        : page === 'picks'
          ? '有照片入选后，这里会自动生成精选'
          : page === 'burst'
            ? '还没有找到相似连拍'
            : tab !== 'all'
              ? '这个分类下暂无照片'
              : '没有符合条件的照片';
    content.innerHTML = `<div class="empty">${icon('Images', 42)}<h3>${msg}</h3>${btn('backall', '查看全部照片', 'ArrowLeft')}</div>`;
  } else if (page === 'scenes' && !group) {
    mount(
      scenes,
      (g, i) => `<button class="scene" data-a="scene" data-id="${i + 1}">
    <div class="cover">${pic(g.find((p) => p.feature) || g.find((p) => !p.fail) || g[0])}<span>${g.length} 张</span></div>
    <div class="scenemeta"><strong>${g[0].uncertain ? '时间待确认' : '场景'} ${pad(i + 1)}</strong><small>${date(g[0].time)}${g[0].uncertain ? ' · 修改' : ' · ' + time(g[0].time) + (g.length > 1 ? ' – ' + time(g.at(-1).time) : '')}</small></div>
    <div class="scenefoot">${icon('Sparkles', 14)} ${g.filter((p) => p.feature).length} 张精选 ${g.some((p) => p.clock === '文件名推测') ? ' · 含推测时间' : ''}</div></button>`,
    );
  } else if (page === 'burst') {
    mount(
      bursts,
      (g, i) =>
        `<button class="scene" data-a="compare" data-id="${g[0].id}"><div class="cover pair">${pic(g[0])}${pic(g[1])}<span>${g.length} 张</span></div><div class="scenemeta"><strong>连拍 ${pad(i + 1)}</strong><small>${time(g[0].time)}</small></div><div class="scenefoot">${icon('Columns2', 15)} 同步对比</div></button>`,
    );
  } else if (subset.length > 96) {
    virtualGrid = virtualAlbum(content, subset, p => card(p, page === 'picks'), p => date(p.time));
  } else if (page === 'picks') {
    mount(subset, (p) => card(p, true));
  } else mount(subset, (p) => card(p));
  content.scrollTop = scroll;
  virtualGrid?.schedule();
}
function mount(items, fn) {
  const perPage = 96,
    pages = Math.ceil(items.length / perPage);
  paging = Math.min(paging, pages - 1);
  const from = paging * perPage;
  content.innerHTML =
    '<div id="grid">' +
    items
      .slice(from, from + perPage)
      .map((item, i) => fn(item, from + i))
      .join('') +
    '</div>';
  if (pages > 1) {
    const pg = document.createElement('div');
    pg.id = 'pages';
    pg.innerHTML =
      btn('backpage', '上一页', 'ChevronLeft', 'btn', paging === 0 ? 'disabled' : '') +
      '<span>第 <input id="jump" aria-label="页码" type="number" min="1" max="' +
      pages +
      '" value="' +
      (paging + 1) +
      '"> / ' +
      pages +
      ' 页</span>' +
      btn('forwardpage', '下一页', 'ChevronRight', 'btn', paging === pages - 1 ? 'disabled' : '');
    content.after(pg);
  }
}
function pic(p) {
  return tag(p)
    ? `<img loading="lazy" src="${tag(p)}" alt="${esc(p.name)}" draggable="false">`
    : `<div class="missing">${icon('ImageOff', 25)}${esc(p.fail)}</div>`;
}
function card(p, story = false) {
  const reason = p.needsCheck ? '待核验' : p.fail
    ? '未读取'
    : p.blink
      ? '疑似闭眼'
      : p.blur
        ? '疑似失焦'
        : p.preview
          ? '预览'
          : p.burst
            ? ''
            : p.reasons.length
              ? '复核'
              : '';
  return `<article class="photo" tabindex="0" role="button" data-a="open" data-id="${p.id}" title="${esc((p.path || p.name) + ' · ' + label[status(p)] + ' ' + p.reasons.join('、'))}">
    ${pic(p)}<div class="shade"></div>
    ${p.favorite ? '<span style="position:absolute;left:12px;bottom:36px;color:#ff9b9b;text-shadow:0 1px 4px #111;font-size:21px">♥</span>' : ''}
    <div class="flags">${badge(p)}${reason ? `<span>${reason}</span>` : ''}</div>
    ${p.feature ? `<div class="star" title="旅行精选">${icon('Sparkles', 18)}</div>` : ''}
    <div class="caption"><span>${copyPage() ? '第 ' + copies.group.get(p.hash) + ' 组 · ' + esc(p.name) + ' · ' + esc(p.albumTitle || p.folder) : story ? (p.uncertain ? '时间待确认' : date(p.time, false)) + ' · ' + esc(p.pickReason) : esc(p.name)}</span>
    ${copyPage() ? `<button data-a="compareCopies" data-id="${p.id}" title="只对比这组相同原片">${icon('Layers', 14)} ${copies.members.get(p.hash).length}</button>` :
      p.burst ? `<button data-a="compare" data-id="${p.id}" title="展开同步对比">${icon('Layers', 14)} ${bursts[p.burst - 1].length}</button>` : ''}</div>
  </article>`;
}
function applyStory(change) {
  for (const [i, id] of change.members.entries()) {
    const p = lookup(id);
    if (!p) continue;
    // The scene's revision is a maximum. Untouched photos can belong to
    // another scene after regrouping and must retain their own revisions.
    const revision = change.pinVersions?.[i] ?? change.rev;
    if (change.field === 'F' && change.rev >= p.fv) {
      p.favorite = change.value === '1';
      p.fv = change.rev;
    } else if (change.field === 'P' && revision >= p.pv) {
      p.pinned = p.id === change.id && change.value === '1';
      p.pv = revision;
    }
  }
  if (change.field === 'P') feature(scenes, limit, density);
  render();
  refreshMarks();
}
async function storyEdit(p, pin) {
  if (!p || lookup(p.id) !== p || !canSharePhoto(p) || album === 'demo') return;
  if (pin && !p.pinned && !eligiblePick(p)) return notify('请先核验原片，再设为代表');
  const members = pin ? scenes[p.scene - 1].filter(canSharePhoto) : [p];
  try {
    const result = await db('storyEdit', {
      id: p.id, field: pin ? 'P' : 'F',
      value: (pin ? p.pinned : p.favorite) ? '0' : '1',
      rev: String(pin ? members.reduce((v, q) => Math.max(v, q.pv), 0) : p.fv),
      members: members.map((q) => q.id).join(','),
    });
    if (result.ok) applyStory(result);
    else if (result.blocked) notify('这张照片需要重新核验，请在核验后再设为代表');
    else notify('另一端已更新，请重新打开相册确认');
  } catch (e) { notify(e.message); }
}
function remember() {
  if (album === 'demo') {
    localStorage.exampleMarks = JSON.stringify(Object.fromEntries(examples.map((p) => [p.id, p.mark || ''])));
  }
}
const pendingMarks = new WeakMap();
function rejectedCount(p) {
  return rejected.groups.has(p.hash) && copies.members.get(p.hash).includes(p) ? rejected.groups.get(p.hash) : 0;
}
function markMessage(p, message) {
  const n = rejectedCount(p);
  return n ? `${message} · 本组 ${n} 份均已剔除，原片仍保留` : message;
}
async function setMark(p, value, undo = false) {
  if (!p || lookup(p.id) !== p || (status(p) === value && !undo && p.mark)) return;
  const entry = { p, mark: p.mark, after: value || '' };
  if (!undo) {
    history.push(entry);
    if (history.length > 100) history.shift();
  }
  p.mark = entry.after;
  feature(scenes, limit, density);
  remember();
  if (album !== 'demo') {
    pendingMarks.set(p, entry);
    const current = () => pendingMarks.get(p) === entry && lookup(p.id) === p;
    try {
      await db('mark', { id: p.id, value: p.mark, before: entry.mark || '' });
      if (!current()) return;
    } catch (e) {
      // The phone may already have removed this entry from history. A pop
      // here could discard a successful edit to an unrelated photo.
      history = history.filter(h => h !== entry);
      if (!current()) return;
      const saved = await db('markOf', { id: p.id }).catch(() => entry.mark);
      if (!current()) return;
      p.mark = saved;
      if (saved !== entry.mark) history = history.filter(h => h.p !== p);
      feature(scenes, limit, density);
      render();
      if (focus) refreshMarks();
      notify(e.message || '无法保存到本机，请检查可用空间');
      return;
    } finally {
      if (pendingMarks.get(p) === entry) pendingMarks.delete(p);
    }
  }
  render();
  if (focus) refreshMarks();
  notify(markMessage(p, undo ? '已撤销上次标记' : label[status(p)] + ' · ' + p.name), history.at(-1) === entry);
}
function undo() {
  const h = history.pop();
  if (!h) return;
  if (lookup(h.p.id) !== h.p || h.p.mark !== h.after) {
    history = history.filter(item => item.p !== h.p);
    render();
    if (focus) refreshMarks();
    return notify('标记已变化，未覆盖新选择');
  }
  setMark(h.p, h.mark, true);
}

function show(p, compare = false, preserve = false) {
  if (!p || lookup(p.id) !== p) return;
  const opening = viewer.hidden;
  const exact = compare === 'copies';
  const matches = exact ? copies.members.get(p.hash) : bursts[p.burst - 1];
  if (compare && !matches?.includes(p)) return;
  if (!preserve) queue = compare ? matches.slice() : subset.slice();
  focus = p;
  mode = compare ? 'pair' : 'one';
  faceIdx = Math.max(
    0,
    p.faces.findIndex((f) => f.suspect),
  );
  if (compare) pair = [p, queue.find((q) => q !== p)];
  $('app').inert = true;
  viewer.hidden = false;
  zoom = 1;
  dx = dy = 0;
  position = queue.indexOf(p);
  drawViewer(exact);
  if (opening) viewer.querySelector('[data-a=exit]').focus({ preventScroll: true });
}
function closeViewer() {
  releasePanes();
  $('app').inert = false;
  focus = null;
  queue = [];
  pair = [];
  drag = null;
  viewer.hidden = true;
  viewer.innerHTML = '';
  mode = '';
}
function film() {
  const idx = Math.max(0, Math.min(position - 12, queue.length - 27));
  return queue
    .slice(idx, idx + 27)
    .map(
      (p) =>
        `<button data-a="film" class="${focus === p ? 'selected' : mode === 'pair' && pair.includes(p) ? 'paired' : ''}" data-id="${p.id}" title="${esc(p.name)}">${pic(p)}${badge(p)}</button>`,
    )
    .join('');
}
function markRow(p) {
  return Object.entries(label)
    .map(
      ([key, name], i) =>
        `<button data-a="mark" data-id="${p.id}" data-state="${key}" class="markbtn ${key} ${status(p) === key ? 'current' : ''}" title="${name}（${i + 1}）">${icon(sym[key], 18)}${name}<kbd>${i + 1}</kbd></button>`,
    )
    .join('');
}
function faceCrop(p) {
  const f = p.faces[faceIdx];
  if (!f) return '';
  const side = Math.max(f.w * p.width, f.h * p.height) * 1.34;
  const x = (f.x + f.w / 2) * p.width,
    y = (f.y + f.h / 2) * p.height;
  return `<div class="facehead">面部放大 ${p.faces.length > 1 ? btn('face', faceIdx + 1 + ' / ' + p.faces.length + ' ›', '', 'link') : ''}</div><div class="crop"><img src="${tag(p)}" style="width:${(p.width / side) * 100}%;left:${50 - (x / side) * 100}%;top:${50 - (y / side) * 100}%"></div>
  <div class="eyeline">${icon('ScanEye', 16)}${f.suspect ? '疑似闭眼，请确认' : f.ambiguous ? '眼部状态不确定，请确认' : '未见明显闭眼'}</div>`;
}
function details(p) {
  return `<div id="face">${faceCrop(p)}</div>
    <div id="storyButtons"></div>
    <h3>初筛结果</h3>
    <div class="reason">${badge({ auto: p.auto }, true)}${label[p.auto]}</div>
    <p>${esc(p.reasons.join(' · ') || (p.best ? '组内建议保留' : '未发现明显问题'))}</p>
    <div class="details">
    <span>场景</span><b id="sceneNumber">${pad(p.scene)}</b>
    <span>旅行精选</span><b id="pickWhy">${esc(p.pickReason || '未选为代表照')}</b>
    <span>原片格式</span><b>${esc(p.detectedFormat || p.name.split('.').pop().toUpperCase())}${p.raw ? ' · RAW' : ''}</b>
    ${p.camera ? `<span>拍摄设备</span><b>${esc(p.camera)}</b>` : ''}
    <span>${esc(p.clock)}</span><b>${p.time ? date(p.time) + ' ' + time(p.time) : '未知'}</b>
    ${p.width ? `<span>${p.preview ? '预览尺寸' : '照片尺寸'}</span><b>${p.width} × ${p.height}</b>` : ''}
    <span>文件大小</span><b>${(p.size / 1048576).toFixed(2)} MB</b>
    ${p.loc ? '<span>位置</span><b>已用于场景分组</b>' : ''}
    </div>
    ${p.path ? `<div class="filepath" title="${esc(p.path)}">${esc(p.path)}</div>` : ''}
    ${p.burst ? btn('compare', '连拍对比 · ' + bursts[p.burst - 1].length + ' 张', 'Columns2', 'btn wide', `data-id="${p.id}"`) : ''}
    ${p.needsCheck && !p.reimport ? '<p>内容相同时保留标记和收藏。若文件大小或修改时间有变，请重新导入。</p>' : ''}
    ${p.reimport ? '<p>文件大小或修改时间已变化。请返回相册，重新导入原文件。</p>' :
      (!p.embedded && (p.preview || p.verified === false)) || p.fail ? btn('full', p.needsCheck ? '重新核验这张' : '读取原图并分析', 'Scan', 'btn prime wide') : ''}
    <div class="hint">${icon('ShieldCheck', 15)} 剔除只做标记，原片始终保留</div>`;
}
function pane(p) {
  return `<div class="pane ${focus === p ? 'focus' : ''}" data-pane="${p.id}">
    <div class="canvas">${p.fail ? pic(p) : '<img class="full" draggable="false">'}</div>
    ${mode === 'pair' ? `<div class="paneinfo">${badge(p)}${esc(p.name)} ${p.best ? '<em>建议保留</em>' : ''}</div>` : ''}
    ${p.preview ? '<span class="preview">' + (p.needsCheck ? '原片待核验 · 缓存缩略图' : '预览图') + '</span>' : ''}
  </div>`;
}
function drawViewer(exact) {
  releasePanes();
  let p = focus,
    dual = mode === 'pair';
  viewer.innerHTML = `<div class="viewhead"><div class="line">${btn('exit', '返回', 'ArrowLeft', 'btn ghost')}<span class="divider"></span>
    <strong title="${esc(p.name)}">${exact ? '相同原片对比' : dual ? '连拍对比' : esc(p.name)}</strong>
    <small>${position + 1} / ${queue.length}</small></div>
    <div class="tools">${dual ? `<span class="sync">${icon('Link2', 15)} 同步缩放</span>` : ''}
      ${sq('minus', 'ZoomOut', '缩小')}<button data-a="reset" id="ratio" title="恢复适应窗口">适应</button>${sq('plus', 'ZoomIn', '放大')}<span class="divider"></span>
      ${sq('prev', 'ChevronLeft', '上一张 (←)')}${sq('next', 'ChevronRight', '下一张 (→)')}${sq('exit', 'X', '退出 (Esc)')}</div></div>
    <div class="workspace ${dual ? 'dual' : ''}${exact ? ' copyPair' : ''}">
      ${dual ? pair.map(pane).join('') : `<div class="inspect">${details(p)}</div>${pane(p)}`}
    </div>
    <div class="markbar"><span id="selection"></span><div id="markrow"></div>
    <div class="tools">${canFind() ? sq('find', 'Search', '查找照片 (Ctrl+F)') : ''}${sq('undo', 'Undo2', '撤销上次标记 (Ctrl+Z)')}${btn('restore', '恢复初筛', 'RotateCcw', 'link')}</div></div>
    <div id="film"></div>`;
  viewer.querySelectorAll('.pane').forEach(bindOriginal);
  sync();
  refreshMarks();
}
const paneRequests = [null, null];
let viewSequence = 0;
function releasePane(slot) {
  const active = paneRequests[slot];
  if (!active) return;
  paneRequests[slot] = null;
  active.controller.abort();
  if (active.url) URL.revokeObjectURL(active.url);
}
function releasePanes() {
  releasePane(0);
  releasePane(1);
}
async function bindOriginal(el, slot) {
  const img = el.querySelector('.full');
  if (!img) return;
  const q = lookup(el.dataset.pane);
  const thumbnail = tag(q);
  const label = (message, recheck = false) => {
    if (!el.querySelector('.preview')) el.insertAdjacentHTML('beforeend', '<span class="preview"></span>');
    const badge = el.querySelector('.preview');
    badge.textContent = message;
    if (recheck && !(q.needsCheck && mode === 'one')) badge.insertAdjacentHTML('beforeend', btn('full', '重新核验这张', '', 'link',
      `data-id="${q.id}" title="重新读取并分析这张原片，内容变更时会重置原来的选片标记"`));
  };
  const fallback = (message, recheck) => {
    if (!el.isConnected) return;
    img.parentElement?.querySelector('.decoding')?.remove();
    label(message + ' · 仅显示缓存缩略图', recheck);
    img.onerror = () => label(message + ' · 缩略图不可用', recheck);
    img.src = thumbnail;
  };
  img.onerror = () => fallback('原图不可用');
  img.onload = () => {
    if (!el.isConnected) return;
    img.parentElement?.querySelector('.decoding')?.remove();
    if (q === focus && $('face')?.querySelector('img')) $('face').querySelector('img').src = img.src;
  };
  if (q.sample != null || (q.preview && !q.embedded)) {
    img.onerror = () => label('预览图不可用');
    img.src = thumbnail;
    return;
  }
  // A single object URL serves both the zoom pane and the face crop.
  // Moving one side of a comparison leaves the other side's request alive.
  const pane = slot ? 'right' : 'left', sequence = ++viewSequence;
  const controller = new AbortController();
  const active = paneRequests[slot] = { controller };
  const current = () => paneRequests[slot] === active && el.isConnected;
  const stop = () => send('viewStop', { pane, sequence: String(sequence) });
  controller.signal.addEventListener('abort', stop);
  const timer = setTimeout(() => controller.abort(), 150000);
  img.parentElement.insertAdjacentHTML('beforeend', '<div class="decoding">正在核对原片…</div>');
  try {
    const blob = await viewOriginal(q, pane, sequence, controller.signal);
    if (current()) img.src = active.url = URL.createObjectURL(blob);
  } catch (error) {
    if (current()) {
      if (error instanceof OriginalError) fallback(error.message, error.recheck);
      else fallback('原片读取失败，请重试');
    }
  } finally {
    clearTimeout(timer);
    controller.signal.removeEventListener('abort', stop);
  }
}
function refreshMarks() {
  const p = focus;
  if (!p) return;
  if ($('sceneNumber')) $('sceneNumber').textContent = pad(p.scene);
  if ($('storyButtons')) $('storyButtons').innerHTML = album === 'demo' || !canSharePhoto(p) ? '' :
    btn('favorite', p.favorite ? '取消收藏' : '收藏', 'Heart', p.favorite ? 'btn prime' : 'btn') +
    (album === '*' || (!p.pinned && !eligiblePick(p)) ? '' :
      btn('pin', p.pinned ? '解除固定' : '设为代表', 'Star', p.pinned ? 'btn prime' : 'btn'));
  if ($('pickWhy')) $('pickWhy').textContent = eligiblePick(p)
    ? p.pickReason || '未选为代表照' : p.pinned ? '固定已保留，等待原片核验' : '原片核验后可参与精选';
  const n = rejectedCount(p), exact = viewer.querySelector('.copyPair');
  let selection = `<span>${esc(p.name)}</span>${p.mark ? '<em>手动</em>' : ''}`;
  if (n) selection = exact
    ? `<span class="copyWarning">${n} 份全剔除 · 原片仍保留</span>`
    : `<button class="copyWarning" data-a="compareCopies" data-id="${p.id}" title="原片仍保留。点击对比同组文件">${n} 份全剔除 · 对比</button>`;
  $('selection').innerHTML = badge(p) + selection;
  viewer.querySelector('[data-a="undo"]').disabled = !history.length;
  $('markrow').innerHTML = markRow(p);
  $('film').innerHTML = film();
  $('film').querySelector('.selected')?.scrollIntoView({ block: 'nearest', inline: 'center' });
  viewer.querySelectorAll('.pane').forEach((el) => {
    el.classList.toggle('focus', el.dataset.pane === p.id);
    const photo = lookup(el.dataset.pane);
    if (exact) {
      const folder = photo.folder || photo.albumTitle || '';
      const name = photo.name + (folder ? ' · ' + folder : '');
      el.title = photo.path || name;
      const origin = photo.needsCheck ? '待核验' : photo.mark ? '手动' : '初筛';
      el.querySelector('.paneinfo').innerHTML = badge(photo) + '<span>' + esc(name) + '</span><em>' + origin + '</em>';
      return;
    }
    const b = el.querySelector('.badge');
    if (b) b.outerHTML = badge(photo);
  });
}
function moveTo(p) {
  if (!p || p === focus) return;
  if (mode === 'one') show(p, false, true);
  else {
    const slot = pair.indexOf(focus);
    focus = p;
    position = queue.indexOf(p);
    if (!pair.includes(p)) {
      // Keep the other pane mounted, including any in-flight RAW decode.
      pair[slot] = p;
      const workspace = viewer.querySelector('.dual');
      releasePane(slot);
      workspace.children[slot].outerHTML = pane(p);
      bindOriginal(workspace.children[slot], slot);
      sync();
    }
    refreshMarks();
    viewer.querySelector('.viewhead small').textContent = position + 1 + ' / ' + queue.length;
  }
}
function next(step) {
  moveTo(queue[(position + queue.length + step) % queue.length]);
}
function sync() {
  const max = (zoom - 1) / 2;
  dx = Math.max(-max, Math.min(max, dx));
  dy = Math.max(-max, Math.min(max, dy));
  viewer
    .querySelectorAll('.full')
    .forEach((i) => (i.style.transform = `translate(${dx * 100}%,${dy * 100}%) scale(${zoom})`));
  $('ratio').textContent = zoom === 1 ? '适应' : zoom.toFixed(1) + '×';
}
function magnify(z, x = 0, y = 0) {
  let v = Math.max(1, Math.min(14, z));
  dx = x - ((x - dx) * v) / zoom;
  dy = y - ((y - dy) * v) / zoom;
  zoom = v;
  sync();
}
let drag = null;
viewer.addEventListener(
  'wheel',
  (e) => {
    let c = e.target.closest('.canvas');
    if (!c) return;
    e.preventDefault();
    let r = c.getBoundingClientRect();
    magnify(
      zoom * (e.deltaY > 0 ? 0.82 : 1.22),
      (e.clientX - r.left) / r.width - 0.5,
      (e.clientY - r.top) / r.height - 0.5,
    );
  },
  { passive: false },
);
viewer.onpointerdown = (e) => {
  let c = e.target.closest('.canvas');
  if (!c) return;
  if (mode === 'pair') moveTo(lookup(c.parentElement.dataset.pane));
  drag = { x: e.clientX, y: e.clientY, w: c.clientWidth, h: c.clientHeight, dx, dy };
  c.setPointerCapture(e.pointerId);
};
viewer.onpointermove = (e) => {
  if (drag) {
    dx = drag.dx + (e.clientX - drag.x) / drag.w;
    dy = drag.dy + (e.clientY - drag.y) / drag.h;
    sync();
  }
};
viewer.onpointerup = viewer.onpointercancel = () => (drag = null);
viewer.ondblclick = (e) => {
  if (e.target.closest('.canvas')) magnify(zoom === 1 ? 2.5 : 1);
};

function pickPanel(remote = false) {
  if (pending) return resumePrompt();
  staged = null;
  const pick = (a, ic, title, hint) =>
    `<button class="option" data-a="${a}">${icon(ic, 23)}<div><strong>${title}</strong><p>${hint}</p></div>${icon('ChevronRight', 17)}</button>`;
  modal(
    remote ? '网盘与 NAS' : '导入照片',
    `<p>${remote ? '先在文件资源管理器中挂载网盘或映射网络驱动器，也可在文件夹窗口粘贴共享路径。' : '将文件或整个文件夹拖入窗口，也可以从下方选择。'}</p>
    ${remote ? '' : pick('mobile', 'Link2', '手机无线导入', 'Android · 扫码发送原片，自动去重与初筛')}
    ${pick('folder', 'FolderPlus', '选择文件夹', '包含子文件夹，支持本地和已挂载的网络盘')}
    ${pick('pick', 'ImagePlus', '选择照片', 'HEIC / HEIF、相机 RAW、DNG、JPEG、PNG、WebP、AVIF、BMP')}
    <label class="check"><input id="quick" type="checkbox" ${remote || localStorage.peek === '1' ? 'checked' : ''}><strong>仅读取预览</strong></label>
    <p>每张最多读取前 256 KB，优先使用 EXIF 缩略图。仅有预览或预览缺失时均需复核，网盘客户端可能自行下载完整文件。</p>
    <div class="tip">${icon('Lock', 16)} 原片只读 · 不传云端 · 缩略图和标记保存在本机</div>`,
  );
}
let wantPreview = false;
function confirmFiles(data) {
  if (!data.list.length) {
    dialog.close();
    notify('未找到支持的照片' + (data.misses ? '，部分位置无法访问' : ''));
    return;
  }
  staged = data;
  modal(
    '准备导入',
    `<p>找到 ${data.list.length} 张照片${data.misses ? '，另有 ' + data.misses + ' 个路径未能读取或已跳过' : ''}。重复导入同一文件会沿用已有标记。</p>
    <label class="inputlabel">相册名称<input type="text" id="albumName" maxlength="80" value="${esc(data.title || '新相册')}"></label>
    <label class="check"><input id="quick" type="checkbox" ${wantPreview || data.remote ? 'checked' : ''}><strong>仅读取预览</strong></label>
    <p>适合网盘与 NAS，每张最多读取前 256 KB。没有内嵌预览时标为待复核。网盘客户端可能自行缓存整张照片。</p>
    <p>不勾选时会逐张读取原图进行本地分析，原片不会被移动或修改。测试 HEIC 和 RAW 原片时建议关闭此选项。</p>`,
    btn('close', '取消') + btn('begin', '开始分析', 'Scan', 'btn prime'),
  );
}
let pending = null,
  stats = [0, 0],
  lastReport = null,
  loading = false,
  paging = 0;
async function inventory() {
  const info = await db('info');
  pending = info.job;
  stats = info.stats;
  all = info.albums.map(([album, albumTitle, count]) => ({ album, albumTitle, count: Number(count) }));
}
function fmt(ms) {
  if (ms < 1000) return '不到 1 秒';
  const sec = Math.max(0, Math.round(ms / 1000));
  return sec >= 3600
    ? Math.floor(sec / 3600) + ' 时 ' + Math.floor((sec % 3600) / 60) + ' 分'
    : sec >= 60
      ? Math.floor(sec / 60) + ' 分 ' + (sec % 60) + ' 秒'
      : sec + ' 秒';
}
function progress() {
  busy = true;
  stop = hold = false;
  modal(
    '本地分析',
    '<div class="scanTop"><strong id="pct">0%</strong><span id="counts">正在准备任务</span></div><progress max="1" value="0" id="bar"></progress><div id="scanStats"></div><p id="progressText">正在检查图库缓存…</p><div class="tip">' +
      icon('ShieldCheck', 16) +
      '自动保存进度，退出后可继续扫描</div>',
    btn('stop', '稍后继续', 'Clock3') + btn('pause', '暂停', 'Pause', 'btn prime'),
    true,
  );
}
function report(j, text) {
  const fraction = j.done / j.total;
  $('pct').textContent = Math.floor(fraction * 100) + '%';
  $('bar').value = fraction;
  $('counts').textContent = j.done.toLocaleString() + ' / ' + j.total.toLocaleString() + ' 张';
  const actual = j.done - (j.unchanged || 0);
  const eta = actual > 1 && j.done < j.total ? '约 ' + fmt((j.elapsed / actual) * (j.total - j.done)) : '—';
  $('scanStats').innerHTML =
    '<span>复用缓存<strong>' +
    j.cached +
    ' 张</strong></span><span>已用时<strong>' +
    fmt(j.elapsed) +
    '</strong></span><span>剩余时间<strong>' +
    eta +
    '</strong></span>';
  $('progressText').textContent = text;
}
function resumePrompt() {
  if (!pending) return;
  const j = pending;
  modal(
    '继续上次扫描',
    '<p class="taskName">' +
      esc(j.title) +
      '</p><progress max="' +
      j.total +
      '" value="' +
      j.done +
      '"></progress><p>已保存 ' +
      j.done +
      ' / ' +
      j.total +
      ' 张，剩余 ' +
      (j.total - j.done) +
      ' 张。' +
      (j.peek ? '仅读取预览。' : '读取原图分析。') +
      '</p><p>请先连接源磁盘或网络盘。可以先浏览已完成的照片。</p>',
    btn('abandon', '放弃剩余任务', '', 'link') +
      btn('close', '稍后') +
      btn('resume', '继续扫描', 'Play', 'btn prime'),
  );
}
async function analyseOne(input, j, allowMissing) {
  try {
    return await analyse(input, j.peek, j.recheck);
  } catch (e) {
    if (!allowMissing && (e.message === '源文件离线' || e.name === 'TimeoutError' || e.name === 'TypeError'))
      return { offline: true, name: input.name };
    return {
      ...input,
      invalid: !!e.invalid,
      changed: !!e.changed,
      faces: [],
      time: input.modified || 0,
      fail:
        input.size > 209715200
          ? '超过 200 MB'
          : e.invalid || e.message === '源文件离线'
            ? e.message
            : '文件不可读或格式不支持',
    };
  }
}
async function runAnalysis(list, peek, key, title, recheck = false, resume = false, allowMissing = false) {
  if (pending && !resume) return resumePrompt();
  const demo = key === 'demo';
  progress();
  let j = { key, title, peek, recheck, total: list.length, done: 0, cached: 0, elapsed: 0, miss: 0, errors: 0 };
  let offline = '',
    failed = '',
    target = key;
  const sessionStart = performance.now();
  const concurrency = localStorage.workers === '1' ? 1 : 2;
  try {
    if (!demo) {
      j = resume
        ? pending
        : await db('begin', {
            job: JSON.stringify(j),
            ids: list.map((x) => (typeof x === 'string' ? x : x.id)).join(','),
          });
      pending = j;
      target = j.key;
    }
    let started = sessionStart - j.elapsed;
    report(j, '已检查文件索引');
    let buffer = [];
    while (j.done < j.total && !stop) {
      if (hold) {
        const paused = performance.now();
        report(j, '已暂停 · 当前进度已保存');
        while (hold && !stop) await sleep(120);
        started += performance.now() - paused;
        continue;
      }
      if (!buffer.length) {
        buffer = demo ? list.slice(j.done) : (await db('next')).map((x) => JSON.parse(x));
        if (!buffer.length) throw Error('任务清单与进度不一致');
      }
      // Issue bounded concurrent reads. Commit the completed batch and its
      // cursor together, even when the user pauses during a decoder call.
      const batch = buffer.splice(
        0,
        buffer.slice(0, 2).some((item) => item.size > 64 * 1024 * 1024) ? 1 : concurrency,
      );
      report(j, batch.map((p) => p.name).join('  ·  '));
      const results = await Promise.all(batch.map((p) => analyseOne(p, j, allowMissing)));
      const ok = results.filter((p) => !p.offline);
      const elapsed = Math.round(performance.now() - started);
      if (demo) {
        for (const p of ok) {
          if (!p.fail) Object.assign(list[j.done], p);
          else j.errors++;
          j.done++;
        }
        j.elapsed = elapsed;
      } else if (ok.length) {
        j = await db('commit', { key: j.key, elapsed: String(elapsed), batch: JSON.stringify(ok.map(encode)) });
        pending = j;
      }
      report(j, '已保存本批结果');
      if (ok.length !== results.length) {
        offline = results.find((p) => p.offline).name;
        break;
      }
      if (demo) await sleep(5);
    }
    if (!demo && j.done === j.total) {
      await db('finish');
      pending = null;
      j.elapsed = Math.round(performance.now() - started);
    }
  } catch (e) {
    failed = e.message;
    console.error(e);
  }
  busy = false;
  dialog.close();
  staged = null;
  closeViewer();
  if (demo) {
    history = [];
    refresh();
  } else {
    await inventory();
    if (!all.some((a) => a.album === target) && target !== '*') {
      target = all.length ? '*' : 'demo';
    }
    await switchAlbum(target);
  }
  if (failed)
    return modal(
      '扫描中断',
      '<p>' + esc(failed) + '</p><p>请检查磁盘和可用空间。已提交的批次会保留。</p>',
      btn('close', '知道了'),
    );
  if (offline)
    return modal(
      '暂时无法读取源文件',
      '<p>' +
        esc(offline) +
        '</p><p>已保存进度。请检查磁盘或网络连接后重试。选择跳过时，本轮无法读取的文件会标为待复核。</p>',
      btn('close', '稍后') + btn('skipOffline', '跳过离线文件') + btn('resume', '重试', 'Play', 'btn prime'),
    );
  if (pending) return notify('已保存 ' + j.done + ' / ' + j.total + ' 张，侧栏可继续扫描');
  lastReport = j;
  const summary = '已处理 ' + j.total + ' 张 · 复用 ' + j.cached + ' 张 · 用时 ' + fmt(j.elapsed);
  if (j.errors || j.miss)
    modal(
      '分析结果',
      '<p>' +
        summary +
        '</p>' +
        (j.errors ? '<p>' + j.errors + ' 张未取得可用图像。可通过「待复核」检查或重新读取。</p>' : '') +
        (j.miss ? '<p>' + j.miss + ' 张有模型未运行，建议人工复核。</p>' : ''),
      btn('close', '知道了', '', 'btn prime'),
    );
  else notify(summary);
  return true;
}

function more() {
  modal(
    '相册操作',
    `<p>${esc(titleOf(album))} · ${rows.length} 张照片</p>
    ${album !== 'demo' ? btn('assess', '初筛抽检', 'ScanEye', 'btn wide') +
      '<p>独立标注闭眼与失焦，查看本相册的精确率和召回率。</p>' : ''}
    ${btn('reanalyze', '逐张读取原图，重新分析', 'Scan', 'btn wide')}
    <p>这会读取当前相册的全部原图，包括网盘文件。内容相同时保留手动标记。</p>
    ${album === 'demo' ? btn('resetDemo', '重置示例标记', 'RotateCcw', 'btn wide') : btn('forget', '移除本机相册记录', 'Trash2', 'btn danger wide')}
    <p>只清除拾帧在本机保存的缩略图和标记，不影响原片。</p>`,
  );
}
let session = null,
  connecting = false,
  restoring = null,
  copyActive = false;
function chosen(key) {
  if (key === 'scope') return subset;
  if (key === 'favorites') return rows.filter((p) => p.favorite);
  if (key === 'picks') return rows.filter((p) => p.feature);
  if (key === 'review') return rows.filter((p) => status(p) === 'review');
  if (key === 'manual') return rows.filter((p) => p.mark === 'keep');
  if (key === 'keep') return rows.filter((p) => status(p) === 'keep');
  return key === 'all' ? rows : [];
}
const scopeNames = {
  scope: '当前筛选', favorites: '我的收藏', picks: '旅行精选', review: '待复核',
  manual: '手动入选', keep: '全部入选', all: '整本相册',
};
const scopeSelect = (restore = false) =>
  '<label class="inputlabel">' + (restore ? '原片来源<select id="restoreScope">' : '照片范围<select id="batchScope">') +
  '</select></label><p id="scopeNote" role="status" hidden></p>';
// Store the exact ordered membership that produced each displayed count.
// A phone edit can replace one member with another without changing the count.
const scopePlans = new WeakMap();
const verificationPlans = new WeakMap();
function prepareScope(kind) {
  const phone = kind === 'phone', restore = kind === 'restore';
  const select = $(restore ? 'restoreScope' : 'batchScope');
  if (!select) return;
  const eligible = phone ? canSharePhoto : p => p.verified;
  const groups = new Map();
  scopePlans.set(select, { groups, eligible });
  if (album !== 'demo') {
    for (const [key, label] of Object.entries(scopeNames)) {
      if (restore && (key === 'manual' || key === 'review')) continue;
      const photos = chosen(key).filter(eligible);
      groups.set(key, photos);
      select.add(new Option(label + ' · ' + photos.length + ' 张', key));
    }
  }
  if (restore && home.paired) select.add(new Option('家庭备份 · 当前接收目录全部有摘要的记录', 'home'));
  const filtered = page !== 'all' || tab !== 'all' || !!findInput.value.trim();
  const preferred = phone ? 'review' : 'picks';
  if (!filtered && !restore && groups.get(preferred)?.length) select.value = preferred;
  const actions = phone ? ['pair', 'gallery'] : [restore ? 'grantRestore' : 'copyOriginals'];
  const trip = dialog.querySelector('[data-a=trip]');
  if (trip) trip.disabled = !groups.get('all')?.length;
  const visible = new Set(groups.get('scope'));
  const update = () => {
    const files = groups.get(select.value);
    const blocked = select.value !== 'home' && !files?.length;
    for (const action of actions) dialog.querySelector('[data-a="' + action + '"]').disabled = blocked;
    const extra = files && select.value !== 'scope' ? files.reduce((n, p) => visible.has(p) ? n : n + 1, 0) : 0;
    const note = $('scopeNote');
    note.textContent = blocked ? (phone ? '此范围暂无可共享的照片。' : '此范围暂无已核验的原片。') :
      extra ? '所选范围包含当前筛选以外的 ' + extra + ' 张照片。' : '';
    if (restore && select.value === 'home') {
      note.textContent = '家庭备份按内容匹配下载断点。要匹配手机旅行相册的待授权清单，请选择对应的相册范围。';
    } else if (restore && files?.length) {
      const digests = new Set();
      let known = true;
      for (const p of files) {
        if (!/^[a-f0-9]{64}$/i.test(p.hash)) { known = false; break; }
        digests.add(p.hash.toLowerCase());
      }
      if (known && digests.size < files.length) {
        note.textContent += '所选 ' + files.length + ' 张照片包含 ' + digests.size +
          ' 份不同内容。每张都在授权范围内，手机按内容匹配断点。';
      }
    }
    note.hidden = !note.textContent;
  };
  select.onchange = update;
  update();
}
function confirmMembership(before, current) {
  if (before && before.length === current.length && current.every((p, i) => p === before[i])) return true;
  dialog.close();
  notify('照片范围已变化，操作未执行。请核对筛选结果后重试');
  return false;
}
function confirmedPhotos(select, key = select.value) {
  const plan = scopePlans.get(select);
  if (!plan?.groups.has(key)) return null;
  const current = chosen(key).filter(plan.eligible);
  return confirmMembership(plan.groups.get(key), current) && current.length ? current : null;
}
function liveState() {
  if (session?.inbox) return inboxPanel();
  if (!session) return;
  const connected = session.paired;
  modal(
    session.restore ? '恢复原片到手机' : session.trip ? '旅行同步 · 整本相册' : session.gallery ? '离线相册 · 只读分享' : connected ? '手机互联 · 已配对' : '使用拾帧安卓版扫码',
    '<div id="liveCard">' +
      (connected
        ? '<div class="linkStatus">' +
          icon('CheckCheck', 32) +
          '<strong>' +
          (session.online ? '手机已连接' : '等待原手机重新连接') +
          '</strong></div>'
        : '<div id="pairQR"></div>') +
      '<p>' +
      session.count +
      ' 张 · ' +
      esc(session.ip) +
      ' · ' +
      (connected ? '仅此手机可重连' : '二维码仅供本人使用，2 分钟内有效') +
      '</p></div>' +
      (session.restore ? '<p>已授权的手机可以保存这些原片，包含可能存在的位置和拍摄信息。停止共享将阻止继续读取，不会删除已保存的副本。</p>' : '') +
      (connected
        ? session.restore ? '<p>在手机上选择照片并确认恢复目录，完成后请停止共享。</p>' : session.trip ? '<p>手机可保存整本相册的缩略图、日期和场景结果，也可同步收藏和代表照。完成后停止共享。已保存的副本由手机管理。</p>' : session.gallery ? '<p>手机可保存这批照片的缩略图和日期。停止共享后不能继续下载，已保存的副本需在手机移除。</p>' : '<p>电脑和手机可以同时选片。手机显示缩略图，手动标记保存在电脑。结束共享后需重新配对。</p>'
        : '<p>请将手机和电脑接入同一可信局域网。在手机上打开拾帧，点「扫码连接电脑」。如防火墙询问，仅允许专用网络。</p><details><summary>相机不可用时查看配对串</summary><p>此串含临时凭据，仅通过可信方式交给自己的设备。</p><input readonly id="pairText" type="text" aria-label="临时配对串"></details>'),
    btn('unlink', '停止共享', 'CircleStop', 'btn danger') +
      btn('close', session.restore || session.trip ? '返回相册' : session.gallery ? '后台等待' : connected ? '开始选片' : '后台等待', '', 'btn prime'),
  );
  if (connected) return;
  const code = qrcode(0, 'M');
  code.addData(session.code);
  code.make();
  $('pairQR').innerHTML = code.createSvgTag(5, 20);
  $('pairText').value = session.code;
  $('pairText').onclick = (e) => e.target.select();
}
let home = {}, importingHome = false, homeTimer, lastInput = Date.now();
for (const ev of ['pointerdown','keydown','wheel']) window.addEventListener(ev, () => lastInput = Date.now(), {passive:true});
function homeButton() {
  return btn('homePanel', home.paired ? (home.paused ? '家庭备份已暂停 · 管理' : '管理家庭自动备份') : '家庭自动备份', 'HardDrive', 'btn wide');
}
async function refreshHome() {
  const next = await db('homeInfo');
  const changed = home.active !== next.active || home.paused !== next.paused || home.paired !== next.paired;
  home = next;
  if (changed) side();
  if (dialog.open && $('homeCard')) { if (home.paired || home.code || home.reserving) homePanel(); else {dialog.close();notify(home.note);} }
  clearTimeout(homeTimer);
  if (home.waiting && !home.receiving && !home.paused) homeTimer = setTimeout(organizeHome, 3500);
}
async function organizeHome() {
  if (!home.waiting || home.receiving || home.paused || importingHome) return;
  if (Date.now()-lastInput < 8000 || busy || pending || focus || loading || copyActive || dialog.open || session || staged) {
    homeTimer = setTimeout(organizeHome, 8000); return;
  }
  importingHome = true;
  try { if (!(await db('homeImport'))) {notify('有备份等待整理，请检查接收目录');homeTimer=setTimeout(organizeHome,120000);} }
  finally { importingHome = false; }
}
function homePanel() {
  const code = home.code;
  const badge = home.reserving?'等待手机确认':home.paired ? (home.paused ? '已暂停' : home.active ? '已配对' : '等待恢复') : '一次设置';
  modal('家庭自动备份',
    '<div id="homeCard" class="linkStatus">'+icon('HardDrive',23)+'<strong>'+badge+' · '+esc(home.ip || '仅在家庭 Wi-Fi')+'</strong></div>'+
    (code ? '<div id="pairQR"></div><p>手机连接家庭 Wi-Fi 后，用拾帧 0.9.6-r18 扫码。两分钟内有效，请勿分享。</p><details><summary>查看临时配对串</summary><input id="pairText" type="text" readonly></details>' :
      home.reserving ? '<p>'+esc(home.note)+'</p>' : home.paired ? '<p>'+esc(home.note)+'</p><p>等待初筛 '+home.waiting+' 项 · 空闲时自动整理</p>' :
      '<p>选择电脑保存位置后，用手机扫码并确认家庭 Wi-Fi 和相机文件夹。首次会备份已有照片，之后只补传新增和变更的照片。</p>')+
    (home.root ? '<div class="filepath">'+esc(home.root)+'</div>' : '')+
    '<p>开启后，每次打开拾帧时恢复接收。请保持电脑开机并运行拾帧。地址变化后自动尝试重新发现。支持一部手机，手机与电脑的删除操作互不影响。</p>'+
    (home.warning ? '<p>'+esc(home.warning)+'</p>' : '')+
    (home.paired ? btn('homeVerify','核对电脑副本','ShieldCheck','btn wide')+
      btn('homeRecover','恢复已记录原片到新目录','Download','btn wide')+
      btn('tray','关闭窗口后驻留托盘 · '+(home.tray?'开':'关'),'Settings2','btn wide')+
      btn('startup','登录时自动启动 · '+(home.startup?'开':'关'),'Settings2','btn wide') : '')+
    (!home.paired && !code && !home.reserving ? '<label class="inputlabel">电脑网络<select id="homeIp">'+home.networks.map(n=>'<option value="'+esc(n.ip)+'">'+esc(n.label)+'</option>').join('')+'</select></label>' : ''),
    home.paired ? btn('homeForget','解除配对','','btn danger')+btn(home.paused?'homeResume':'homePause',home.paused?'继续接收':'暂停接收')+btn('close','完成','','btn prime') :
    code || home.reserving ? btn('homeOff','取消配对') : btn('close','取消')+btn('homeStart','选择位置并配对','Link2','btn prime'), !!code || home.reserving);
  if (code) {
    const qr=qrcode(0,'M');qr.addData(code);qr.make();
    $('pairQR').innerHTML=qr.createSvgTag(5,20);
    $('pairText').value=code;$('pairText').onclick=e=>e.target.select();
  }
}
async function changeHome(a) {
  try {
    const params=a==='homeStart'?{ip:$('homeIp').value}:{};
    let value=await db(a==='homePanel'?'homeInfo':a,params);
    if (!value) return;
    home=value;side();
    if (a==='homeOff') { dialog.close();notify(home.note);return; }
    if (!home.paired && !home.code && !home.reserving) {
      home.networks=await db('nets');
      if (!home.networks.length) return notify('请先连接家庭网络');
    }
    homePanel();
  } catch (e) {notify(e.message);}
}

async function mobilePanel() {
  await refreshHome();
  if (session) return liveState();
  if (pending && home.paired) return homePanel();
  if (pending) return notify('请先完成当前扫描，再开启共享');
  const networks = await db('nets');
  if (!networks.length && home.paired) return homePanel();
  if (!networks.length)
    return modal(
      '尚未连接局域网',
      '<p>请将电脑连接到带有私网 IPv4 地址的 Wi-Fi 或有线网络。</p>',
      btn('close', '知道了'),
    );

  modal(
    '手机互联',
    '<label class="inputlabel">电脑网络<select id="lanIp">' +
      networks.map((n) => '<option value="' + esc(n.ip) + '">' + esc(n.label) + '</option>').join('') +
      '</select></label>' +
      homeButton() +
      (home.paired || album !== 'demo' ? btn('restorePanel', '恢复原片到手机', 'Download', 'btn wide') : '') +
      (album !== '*' && album !== 'demo' ? '<h3>旅行同步</h3><p>「' + esc(titleOf(album)) + '」可共享 ' + rows.filter(canSharePhoto).length +
        ' 张。手机可保存离线缩略图、日期、格式、RAW 摘要和场景精选。仅预览的照片可以收藏，核验后才能设为代表。不会传输电脑原片。</p>' +
        btn('trip', '同步整本旅行相册', 'Sparkles', 'btn prime wide') : '<p>请打开具体相册，再使用旅行同步。</p>') +
      '<h3>单次导入</h3><p>选择本地保存位置，自动创建「拾帧手机原片」目录。按内容去重，支持续传，同名不同内容自动编号。单张上限 200 MiB。</p>' +
      btn('receive', '接收手机原片', 'Download', 'btn prime wide') +
      '<h3>选片与离线相册</h3>' +
      (album === 'demo'
        ? '<p>导入自己的照片后即可开放缩略图与标记同步。</p>'
        : scopeSelect() +
          '<p>仅向已配对手机共享缩略图和标记，不接收原片。</p>' +
          btn('pair', '开启选片共享', 'Link2', 'btn wide') +
          '<p>离线相册允许手机保存所选范围的缩略图、相册名、日期、格式和 RAW 内容摘要。停止共享不会远程删除副本。无原片和改标权限。</p>' +
          btn('gallery', '生成离线相册码', 'Images', 'btn wide')) +
      '<div class="tip">仅在可信局域网使用，临时共享最长两小时。</div>',
    btn('close', '取消'),
  );
  prepareScope('phone');
}
function restorePanel() {
  const ip = $('lanIp').value;
  modal('授权手机恢复原片',
    '<p>仅对本次配对的手机开放以下范围。允许获取文件名、相册日期、内容摘要和完整原片，原片可能含有 GPS 和拍摄信息。</p>' +
    scopeSelect(true) +
    '<p>相册仅开放完整分析且已有校验值的照片。家庭备份可以找回尚未完成分析的原片。每张上限 200 MiB，缺失或变更的文件无法恢复。</p>' +
    '<p>请确认手机待恢复的照片包含在本次授权中。未授权的请求会留在手机清单中。二维码仅供本人使用，电脑原片会保留。</p>',
    btn('mobile', '返回') + btn('grantRestore', '生成原片恢复码', 'Download', 'btn prime'));
  prepareScope('restore');
  $('restoreScope').dataset.ip = ip;
}
async function grantRestore() {
  if (connecting || session) return;
  const source = $('restoreScope').value, ip = $('restoreScope').dataset.ip;
  const photos = source === 'home' ? [] : confirmedPhotos($('restoreScope'));
  if (!photos) return;
  const ids = photos.map(p => p.id).join(',');
  const days = photos.map(p => p.time && p.day ? p.day : 0).join(',');
  connecting = true;
  try {
    modal('正在核对授权范围', '<p>正在准备原片清单，关闭此窗口可取消授权。</p>', btn('close','取消授权'));
    const prompt = dialog.firstElementChild;
    const {code,count} = await db('restorePhone',{source,ip,ids,days});
    if (!dialog.open || prompt !== dialog.firstElementChild) {
      await db('stopSharing',{});
      return;
    }
    session = {code,ip,count,restore:true,paired:false,online:false};
    liveState();side();header();
  } catch (e) {
    modal('无法授权原片', '<p>'+esc(e.message)+'</p>',btn('mobile','返回'));
  } finally { connecting = false; }
}
function statsText(s = {}) {
  return '新增 ' + (s.saved || 0) + ' 张 · 已有 ' + (s.skipped || 0) + ' 张 · 异常 ' + (s.errors || 0) + ' 次';
}
function inboxPanel() {
  const paired = session.paired;
  modal(
    paired ? '接收手机原片' : '扫码发送原片',
    '<div id="liveCard">' +
      (paired
        ? '<div class="linkStatus">' +
          icon('CheckCheck', 26) +
          '<strong id="phoneState">已配对，等待手机发送</strong></div>' +
          '<progress id="phoneBar" value="0" max="1"></progress><p id="phoneStats">' +
          statsText(session.stats) +
          '</p>'
        : '<div id="pairQR"></div>') +
      '<p>' +
      esc(session.ip) +
      ' · ' +
      (paired ? '一次接收，完成后自动初筛' : '两分钟内有效 · 仅供本人扫码') +
      '</p></div>' +
      '<div class="filepath">' +
      esc(session.root) +
      '</div>' +
      (paired
        ? '<p>保持手机应用在前台。断线时可重新连接。提前结束会导入已完成的文件，未完成部分可下次续传。</p>'
        : '<p>在同一可信局域网打开拾帧安卓版 0.9.6-r18，扫码后在手机上选择照片或相机目录。手机无法查看电脑图库。</p><details><summary>查看临时配对串</summary><p>请勿向他人发送此串。</p><input readonly id="pairText" type="text" aria-label="配对串"></details>'),
    btn('finishPhone', paired ? '结束接收并整理' : '取消接收', 'CircleStop', 'btn danger'),
    true,
  );
  if (paired) return;
  const qr = qrcode(0, 'M');
  qr.addData(session.code);
  qr.make();
  $('pairQR').innerHTML = qr.createSvgTag(5, 20);
  $('pairText').value = session.code;
  $('pairText').onclick = (e) => e.target.select();
}
async function receivePhone() {
  if (connecting || busy || session || pending) return;
  const ip = $('lanIp').value;
  connecting = true;
  try {
    const state = await db('receive', { ip });
    if (!state) return;
    session = { ...state, ip, inbox: true, paired: false, stats: {} };
    inboxPanel();
    side();
    header();
  } catch (e) {
    await db('stopSharing').catch(() => {});
    modal('无法开启接收', '<p>' + esc(e.message) + '</p>', btn('close', '关闭'));
  } finally {
    connecting = false;
  }
}
async function wireless(m) {
  const stats = statsText(m.stats);
  if (!m.list.length) {
    if (m.stats.saved || m.stats.errors || m.stats.skipped)
      modal(
        '接收已结束',
        '<p>' + stats + '</p><p>没有可自动入库的文件。可检查目标目录后重新发送。</p>',
        btn('close', '知道了'),
      );
    else if (dialog.open) dialog.close();
    return;
  }
  const completed = await runAnalysis(m.list, false, m.key, '手机原片');
  if (m.automatic) {
    if (completed && !m.misses) {
      await db('homeAck');
      await refreshHome();
    } else notify('原片已保存，仍有备份待整理');
    return;
  }
  if (!dialog.open && !pending)
    modal(
      '手机原片已整理',
      '<div class="linkStatus">' +
        icon('CheckCheck', 24) +
        '<strong>' +
        stats +
        '</strong></div><p>本批核对 ' +
        m.list.length +
        ' 个文件，已完成本地分析。' +
        (m.misses ? '另有 ' + m.misses + ' 项未能读取。' : '') +
        '</p><div class="filepath">' +
        esc(m.root) +
        '</div><p>请在「手机互联」重新开启同步选片，即可在手机上复核。</p>',
      btn('close', '查看照片', 'Images', 'btn prime'),
    );
}
function galleryDate(p) {
  const d = new Date(p.time);
  const known = p.time > 0 && d.getFullYear() <= 9999;
  const stamp = known ? String(p.day) + pad(d.getHours()) + pad(d.getMinutes()) + pad(d.getSeconds()) : '00000000000000';
  const kind = !known ? 0 : p.clock === '拍摄时间' ? 1 : p.clock === '文件名推测' ? 2 : 3;
  const ext = p.name.match(/\.([a-z0-9]{1,8})$/i)?.[1].toUpperCase() || 'IMG';
  const match = p.raw && !p.preview && /^[a-f0-9]{64}$/i.test(p.hash) ? ':' + p.hash.toLowerCase() : '';
  return [stamp, kind, ext].join(':') + match;
}
const reasons = ['', '手动入选优先', '补充不同构图', '优先覆盖不同日期', '连拍优选', '场景代表照'];
async function startPairing(gallery = false, trip = false) {
  if (connecting || session) return;
  const select = $('batchScope');
  const photos = confirmedPhotos(select, trip ? 'all' : select.value);
  if (!photos) return;
  const ip = $('lanIp').value;
  connecting = true;
  try {
    if (gallery) photos.sort((a, b) => b.time - a.time || a.id.localeCompare(b.id));
    const code = await db(trip ? 'journey' : gallery ? 'gallery' : 'share', {
      key: album,
      albumName: titleOf(album),
      ip,
      ids: photos.map((p) => p.id).join(','),
      labels: photos.map((p) => trip ? [galleryDate(p), p.scene, Math.max(0, reasons.indexOf(p.aiReason))].join('/') : gallery ? galleryDate(p) : p.auto).join(','),
    });
    if (!dialog.open || !select.isConnected) {
      await db('stopSharing');
      return;
    }
    session = { code, ip, gallery, trip, count: photos.length, paired: false, online: false };
    liveState();
    side();
    header();
  } catch (e) {
    if (dialog.open && select.isConnected)
      modal('无法开始共享', '<p>' + esc(e.message) + '</p>', btn('close', '关闭'));
  } finally {
    connecting = false;
  }
}
function syncEvent(m) {
  if (m.action === 'story') {
    applyStory(JSON.parse(m.mark));
    notify('已同步手机的旅行选择');
    return;
  }
  if (session?.inbox && !['expired', 'ended'].includes(m.action)) {
    if (m.stats) session.stats = m.stats;
    if (!session.paired) {
      session.paired = true;
      session.code = '';
      inboxPanel();
    }
    if ($('phoneStats')) $('phoneStats').textContent = statsText(session.stats);
    if ($('phoneState')) {
      if (m.action === 'receiving') {
        $('phoneBar').value = Number(m.id) / Number(m.mark);
        $('phoneState').textContent = '正在接收 · ' + Math.floor($('phoneBar').value * 100) + '%';
      } else if (m.action === 'received') {
        $('phoneBar').value = 1;
        $('phoneState').textContent = '等待下一张照片';
      } else
        $('phoneState').textContent = m.action === 'idle' ? '已配对，等待手机发送或重连' : '手机已连接，等待发送';
    }
    return;
  }
  if (m.action === 'remote') {
    const p = lookup(m.id);
    if (!p) return;
    pendingMarks.delete(p);
    p.mark = m.mark;
    history = history.filter((h) => h.p !== p);
    feature(scenes, limit, density);
    render();
    if (focus) refreshMarks();
    notify(markMessage(p, '手机已同步 · ' + label[status(p)]));
    return;
  }
  if (m.action === 'ended' || m.action === 'expired') {
    session = null;
    side();
    header();
    if ($('liveCard')) dialog.close();
    if (m.action === 'expired') notify('共享到期，已停止连接');
    return;
  }
  if (!session) return;
  session.paired = true;
  session.code = '';
  session.online = m.action === 'connected';
  side();
  header();
  if ($('liveCard') && dialog.open) liveState();
}
function exportPanel() {
  modal(
    '导出与恢复',
    '<div id="exportCopyAlert" role="status" hidden></div>' +
    (album === 'demo'
      ? ''
      : scopeSelect() +
        btn('copyOriginals', '导出所选原片副本', 'FolderPlus', 'btn prime wide') +
        '<p>创建独立目录并按序号命名。保留原始格式和 EXIF，包含的位置信息也会保留。离线、已更改或未经校验的原片会跳过。</p>') +
      '<h3>全相册 JSON 清单</h3><label class="check"><input type="checkbox" id="includePaths">附上文件名、路径、相册名、设备和时间</label><p>默认仅使用编号，包含状态、分组和精选信息，不含照片。</p>' +
      btn('listFile', '保存清单', 'FileJson', 'btn wide') +
      (album === 'demo'
        ? ''
        : '<h3>图库标记</h3>' +
          btn('restoreLast', '查看上次改标并撤销', 'Undo2', 'btn wide') +
          '<p>保留最近 500 次手动改标，含手机操作。移除图库记录时对应历史也会移除。</p>'),
    btn('close', '关闭'),
  );
  prepareScope('export');
  updateCopyAlerts();
}
async function copyOriginals() {
  const photos = confirmedPhotos($('batchScope'));
  if (!photos) return;
  copyActive = true;
  modal(
    '导出原片',
    '<p id="delivery">请选择目标文件夹，预计最多占用 ' +
      (photos.reduce((s, p) => s + p.size, 0) / 1048576).toFixed(1) +
      ' MB</p>',
    btn('stopCopy', '停止导出'),
    true,
  );
  try {
    const r = await db('copyOriginals', { ids: photos.map((p) => p.id).join(',') });
    if (!r) return dialog.close();
    modal(
      r.stopped ? '已停止导出' : '导出结果',
      '<p>已复制 ' +
        r.copied +
        ' 张，跳过 ' +
        r.skipped +
        ' 张，失败 ' +
        r.failed +
        ' 张。</p><div class="filepath">' +
        esc(r.destination) +
        '</div><p>请检查源文件连接、校验值和磁盘空间。不会覆盖或删除原片。</p>',
      btn('close', '完成'),
    );
  } catch (e) {
    modal('导出未完成', '<p>' + esc(e.message) + '</p>', btn('close', '关闭'));
  } finally {
    copyActive = false;
  }
}
async function lastDecision() {
  const r = await db('lastMark');
  if (!r) return notify('暂无可撤销的历史标记');
  const item = JSON.parse(r[0]);
  restoring = r[3];
  modal(
    '撤销最近一次改标',
    '<p>此操作针对整个图库。</p><strong>' +
      esc(item.name) +
      '</strong><div class="filepath">' +
      esc(item.path) +
      '</div><p>当前为「' +
      (label[r[2]] || '自动初筛') +
      '」，将恢复为「' +
      (label[r[1]] || '自动初筛') +
      '」。</p>',
    btn('close', '取消') + btn('confirmRestore', '确认恢复', 'Undo2', 'btn prime'),
  );
}
async function confirmRestore() {
  try {
    const r = await db('undoMark', { editSeq: restoring });
    const p = lookup(r.id);
    if (p) {
      pendingMarks.delete(p);
      p.mark = r.mark;
    }
    history = [];
    feature(scenes, limit, density);
    render();
    dialog.close();
    notify(p ? markMessage(p, '已撤销最近一次标记') : '已撤销最近一次标记');
  } catch (e) {
    dialog.close();
    notify(e.message);
  }
}

function exportList() {
  const detailed = $('includePaths').checked;
  dialog.close();
  const record = {
    album: detailed ? titleOf(album) : undefined,
    example: album === 'demo',
    saved: new Date().toISOString(),
    photos: rows.map((p, i) => ({
      number: i + 1,
      name: detailed ? p.name : undefined,
      path: detailed ? p.path : undefined,
      status: label[status(p)],
      analysis: label[p.auto],
      manual: !!p.mark,
      reasons: p.reasons,
      scene: p.scene,
      featured: p.feature,
      pickReason: p.pickReason,
      timeSource: p.clock,
      sceneTime: detailed ? p.time : undefined,
      burst: p.burst || null,
      previewOnly: !!p.preview,
      camera: detailed ? p.camera : undefined,
      format: p.detectedFormat || p.name.split('.').pop().toUpperCase(),
    })),
  };
  send('export', { text: JSON.stringify(record, null, 2) });
}
function prefs() {
  modal(
    '偏好设置',
    `<label class="inputlabel">场景分组<select id="groupMode">${choices(groupNames, grouping)}</select></label>
    <label class="inputlabel">旅行精选比例<select id="density">${choices(densityNames, density)}</select></label>
    <label class="inputlabel">每个场景的精选上限<select id="limit">${[1, 2, 3, 4].map((i) => `<option value="${i}" ${i === limit ? 'selected' : ''}>${i} 张</option>`).join('')}</select></label>
    <p>优先手动入选和不同日期，再挑选清晰、构图有差异的照片。同一组连拍最多一张。比例为目标上限，30 张以内的小相册按场景挑选。</p>
    <label class="check"><input id="prefQuick" type="checkbox" ${localStorage.peek === '1' ? 'checked' : ''}>默认仅读取预览</label>
    <label class="inputlabel">并行处理<select id="workers"><option value="2">2 张</option><option value="1" ${localStorage.workers === '1' ? 'selected' : ''}>1 张</option></select></label>
    <p>低内存电脑或网络盘可选 1 张，降低峰值占用。</p>
      <h3>电脑后台接收</h3>
      <label class="check"><input type="checkbox" id="stayResident" ${home.tray?'checked':''}>关闭窗口后驻留托盘</label>
      <label class="check"><input type="checkbox" id="loginRun" ${home.startup?'checked':''}>登录时自动启动拾帧</label>
    <h3>本机图库</h3>
    <p>${all.reduce((s, a) => s + a.count, 0).toLocaleString()} 张照片 · ${stats[0]} 份缩略图 · ${(stats[1] / 1048576).toFixed(1)} MB</p>
    ${lastReport ? '<p>上次处理 ' + lastReport.total + ' 张 · 缓存复用 ' + lastReport.cached + ' 张 · 用时 ' + fmt(lastReport.elapsed) + '</p>' : ''}
    ${pending ? '<p>完成扫描后可整理缓存。</p>' : btn('compact', '整理缓存与数据库', 'HardDrive', 'btn wide')}
    <p>释放空闲空间和解码缓存，保留使用中的缩略图和选片记录。</p>
    <h3>快捷键</h3><p>← / → 切换照片　1 入选　2 复核　3 剔除<br>滚轮缩放，拖动平移，双击切换倍率。Ctrl + Z 撤销。</p>
    <div class="tip">${icon('ShieldCheck', 16)} 本机处理 · 拾帧 Windows 试用版 0.9.6-r18</div>`,
    btn('about', '关于与许可', 'Info', 'link') + btn('savePref', '保存', '', 'btn prime'),
  );
}
function about() {
  modal(
    '关于拾帧',
    `<p>示例相册使用 Unsplash 照片，日期与文件名用于演示，其中包含两组重复文件。初筛结果由同一套本地模型生成，可在相册操作中重新分析。</p>
    <p>人脸检测使用 MediaPipe Face Landmarker，利用眨眼分数和眼睑间距提示闭眼。失焦依据脸部或画面中部的局部边缘估算。侧脸、逆光、雾景和浅景深可能误判。</p>
    <p>手机互联默认关闭。主动配对后会把共享范围的缩略图与选片状态传给手机。电脑保留最近的手动改标历史。</p>
    <p>场景分组结合拍摄时间、GPS、画面特征和构图。时间缺失时尝试从文件名推测，再回退到修改时间。推测时间可能是保存时间。只有完全重复的副本会自动标为剔除。</p>
    <p>HEIC 与 RAW 由本机解码。显示用的 8 位图像可能与相机直出、HDR 或专业显影软件的色彩不同。仅能读到内嵌预览时会提示复核。</p>
    <p>包含 MediaPipe、Magick.NET、exifr、Lucide、Microsoft WebView2。</p>`,
    btn('licenses', '第三方许可', 'BookOpen', 'link') + btn('close', '关闭', '', 'btn prime'),
  );
}
async function licenses() {
  let s = '';
  for (let name of ['Credits', 'Apache-2.0', 'exifr', 'lucide', 'WebView2', 'WebView2-Notice', 'Magick-Notice'])
    s += (await (await fetch('./licenses/' + name + '.txt')).text()) + '\n\n';
  modal('第三方许可', `<pre>${esc(s)}</pre>`, btn('about', '返回', 'ArrowLeft'));
}
document.addEventListener('click', async (e) => {
  const target = e.target.closest('[data-a]');
  if (!target) return;
  const { a, id, state } = target.dataset;
  if (loading || (focus && $('app').contains(target)) || (busy && !['pause', 'stop'].includes(a))) return;
  switch (a) {
    case 'backpage':
    case 'forwardpage':
      paging += a === 'forwardpage' ? 1 : -1;
      render();
      content.scrollTop = 0;
      break;
    case 'task':
      resumePrompt();
      break;
    case 'abandon':
      modal(
        '放弃剩余任务？',
        '<p>已处理照片、手动标记和所有原片都会保留。未完成的照片可重新导入。</p>',
        btn('close', '取消') + btn('discard', '放弃剩余任务', '', 'btn danger'),
      );
      break;
    case 'discard':
      await db('discard');
      pending = null;
      dialog.close();
      side();
      notify('已保留完成的照片');
      break;
    case 'skipOffline':
    case 'resume':
      if (pending)
        await runAnalysis(
          [],
          pending.peek,
          pending.key,
          pending.title,
          pending.recheck,
          true,
          a === 'skipOffline',
        );
      break;
    case 'page':
      changePage(id);
      break;
    case 'checkRejected':
      if (dialog.open) dialog.close();
      changePage('rejected');
      break;
    case 'scenes':
      changePage('scenes');
      break;
    case 'find':
      beginFind();
      break;
    case 'endFind':
      resetFind();
      applyFind();
      break;
    case 'backall':
      changePage('all');
      break;
    case 'tab':
      paging = 0;
      tab = id;
      render();
      content.scrollTop = 0;
      break;
    case 'scene':
      changePage('scenes', Number(id));
      break;
    case 'album':
      await switchAlbum(id);
      break;
    case 'open':
      show(lookup(id));
      break;
    case 'compare':
      show(lookup(id), true);
      break;
    case 'compareCopies':
      show(lookup(id), 'copies');
      break;
    case 'film':
      moveTo(lookup(id));
      break;
    case 'prev':
      next(-1);
      break;
    case 'next':
      next(1);
      break;
    case 'exit':
      closeViewer();
      break;
    case 'plus':
      magnify(zoom * 1.4);
      break;
    case 'minus':
      magnify(zoom / 1.4);
      break;
    case 'reset':
      magnify(1);
      break;
    case 'face': {
      faceIdx = (faceIdx + 1) % focus.faces.length;
      $('face').innerHTML = faceCrop(focus);
      const src = viewer.querySelector('.full')?.src;
      if (src) $('face').querySelector('img').src = src;
      break;
    }
    case 'favorite':
    case 'pin':
      await storyEdit(focus, a === 'pin');
      break;
    case 'mark':
      setMark(lookup(id), state);
      break;
    case 'restore':
      if (focus?.mark) setMark(focus, '');
      break;
    case 'undo':
      undo();
      break;
    case 'close':
      dialog.close();
      if (staged) {
        staged = null;
        await db('clean');
      }
      break;
    case 'import':
      pickPanel();
      break;
    case 'nas':
      pickPanel(true);
      break;
    case 'pick':
    case 'folder':
      wantPreview = $('quick').checked;
      dialog.close();
      send(a);
      break;
    case 'begin':
      await runAnalysis(
        staged.list,
        $('quick').checked,
        String(Date.now()),
        $('albumName').value.trim() || '本地相册',
      );
      break;
    case 'full':
      await runAnalysis([id ? lookup(id) : focus], false, album, titleOf(album), true);
      break;
    case 'checkFiles':
      if (!subset.length) return notify('当前筛选没有待核验的照片');
      modal('重新核验 ' + subset.length + ' 张原片？',
        '<p>读取当前筛选内的原文件，包括已挂载的网盘。内容相同时保留手动标记和收藏。核验失败的文件仅供复核。</p>',
        btn('close', '取消') + btn('startChecks', '开始核验', 'Scan', 'btn prime'));
      verificationPlans.set(dialog.querySelector('[data-a=startChecks]'), subset.slice());
      break;
    case 'startChecks':
      if (!confirmMembership(verificationPlans.get(target), subset)) break;
      await runAnalysis(subset, false, album, titleOf(album), true);
      break;
    case 'reanalyze':
      await runAnalysis(rows, false, album, titleOf(album), true);
      break;
    case 'pause':
      hold = !hold;
      target.innerHTML = icon(hold ? 'Play' : 'Pause', 17) + (hold ? '继续' : '暂停');
      break;
    case 'stop':
      stop = true;
      hold = false;
      target.textContent = '正在停止…';
      target.disabled = true;
      break;
    case 'cancelList':
      send('stop');
      dialog.close();
      break;
    case 'homeVerify':case 'homeRecover': {
      modal('正在核对原片','<p>逐张读取已登记的原片并检查内容，耗时取决于图库大小。</p>',btn('cancelList','停止'),true);
      copyActive=true;
      try {
        const r=await db(a);
        if(!r){await changeHome('homePanel');break;}
        modal(r.stopped?'检查已停止':r.path?'恢复结果':'电脑副本核对',
          '<p>登记 '+r.total+' 项 · 内容一致 '+r.ok+' 项 · 缺失或异常 '+r.missing+' 项</p>'+
          (r.unknown?'<p>另有 '+r.unknown+' 项旧记录只检查了文件是否存在。</p>':'')+
          (r.names.length?'<p>请在手机选择「核对电脑副本」，检查后可按需补传。</p><div class="filepath">'+r.names.map(esc).join('<br>')+'</div>':'')+
          (r.path?'<p>已恢复 '+r.copied+' 张 · 写入失败 '+r.failed+' 张</p><div class="filepath">'+esc(r.path)+'</div>':'')+
          '<p>仅包含家庭备份登记的记录。升级前已入库的照片请从手机核对。</p>',btn('homePanel','返回')+btn('close','完成','','btn prime'));
      }catch(e){modal('操作未完成','<p>'+esc(e.message)+'</p>',btn('close','关闭'));}
      finally{copyActive=false;}
      break;
    }
    case 'tray':case 'startup':case 'homePanel':case 'homeStart':case 'homeResume':case 'homePause':case 'homeOff':
      await changeHome(a);break;
    case 'homeForget':
      modal('解除家庭备份配对？','<p>电脑将停止接收并清除配对，保留本地接收记录。已保存的原片不会删除。请在手机端也关闭自动备份。</p>',btn('homePanel','取消')+btn('homeOff','确认解除','','btn danger'));break;
    case 'restorePanel':restorePanel();break;
    case 'grantRestore':await grantRestore();break;
    case 'mobile':
      await mobilePanel();
      break;
    case 'receive':
      await receivePhone();
      break;
    case 'finishPhone':
      target.disabled = true;
      await db('finishPhone');
      break;
    case 'trip':
    case 'gallery':
    case 'pair':
      await startPairing(a !== 'pair', a === 'trip');
      break;
    case 'unlink':
      await db('stopSharing');
      break;
    case 'export':
      exportPanel();
      break;
    case 'restoreLast':
      await lastDecision();
      break;
    case 'confirmRestore':
      await confirmRestore();
      break;
    case 'copyOriginals':
      await copyOriginals();
      break;
    case 'stopCopy':
      send('stop');
      target.disabled = true;
      target.textContent = '正在停止…';
      break;
    case 'listFile':
      exportList();
      break;
    case 'more':
      more();
      break;
    case 'assess':
      checkPanel(dialog, rows, album, report =>
        send('export', { report: 'assessment', text: JSON.stringify(report, null, 2) }));
      break;
    case 'forget':
      if (pending) return resumePrompt();
      modal(
        '移除本机记录？',
        `<p>将清除「${esc(titleOf(album))}」中 ${rows.length} 张照片的本机缩略图与选片记录。此操作不能撤销，原片会保留。</p>`,
        btn('close', '取消') + btn('confirmForget', '移除记录', '', 'btn danger'),
      );
      break;
    case 'confirmForget': {
      await db('forget', { key: album });
      await inventory();
      await switchAlbum(all.length ? '*' : 'demo');
      dialog.close();
      break;
    }
    case 'resetDemo':
      examples.forEach((p) => (p.mark = ''));
      remember();
      dialog.close();
      switchAlbum('demo');
      break;
    case 'settings':
      prefs();
      break;
    case 'compact':
      target.disabled = true;
      target.textContent = '正在整理…';
      try {
        await db('compact');
        target.textContent = '已整理 · 选片记录已保留';
      } catch (e) {
        target.textContent = '未完成 · ' + e.message;
      }
      break;
    case 'savePref': {
      if ($('stayResident').checked !== !!home.tray) home=await db('tray');
      if ($('loginRun').checked !== !!home.startup) home=await db('startup');
      if (session?.trip) return notify('请先结束旅行同步，再修改精选设置');
      limit = Number($('limit').value);
      const regroup = grouping !== $('groupMode').value;
      if (regroup) {
        group = 0;
        paging = 0;
      }
      localStorage.sceneMode = grouping = $('groupMode').value;
      localStorage.pickDensity = density = Number($('density').value);
      localStorage.workers = $('workers').value;
      localStorage.limit = limit;
      localStorage.peek = $('prefQuick').checked ? '1' : '0';
      dialog.close();
      if (regroup) refresh();
      else refreshPicks();
      break;
    }
    case 'about':
      about();
      break;
    case 'licenses':
      licenses();
      break;
  }
});
dialog.oncancel = (e) => {
  if (busy || copyActive || session?.inbox || ($('homeCard') && (home.code||home.reserving))) e.preventDefault();
  else {
    if ($('listing')) send('stop');
    if (staged) {
      staged = null;
      db('clean');
    }
  }
};
document.addEventListener('input', (e) => {
  if (e.target.id === 'size') {
    columns = 9 - Number(e.target.value);
    localStorage.columns = columns;
    content.style.setProperty('--cols', columns);
    virtualGrid?.schedule();
  }
});
document.addEventListener('change', (e) => {
  if (e.target.id === 'pickMode' || e.target.id === 'sceneMode') {
    if (session?.trip) { render(); notify('请先结束旅行同步，再调整分组或精选比例'); return; }
    if (e.target.id === 'pickMode') localStorage.pickDensity = density = Number(e.target.value);
    else localStorage.sceneMode = grouping = e.target.value;
    paging = 0;
    group = 0;
    if (e.target.id === 'pickMode') refreshPicks();
    else refresh();
    content.scrollTop = 0;
    return;
  }
  if (e.target.id === 'jump') {
    paging = Math.max(0, Math.min(Number(e.target.max) - 1, Math.floor(Number(e.target.value)) - 1));
    render();
    content.scrollTop = 0;
  }
  if (e.target.id === 'sort') {
    paging = 0;
    sort = e.target.value;
    render();
    content.scrollTop = 0;
  }
});
window.addEventListener('keydown', (e) => {
  if (dialog.open || busy || loading) return;
  if (canFind() && e.ctrlKey && e.key.toLowerCase() === 'f') {
    e.preventDefault();
    beginFind();
    return;
  }
  if (e.target === findInput) {
    if (e.key === 'Escape' && !e.isComposing) {
      e.preventDefault();
      resetFind();
      applyFind();
    }
    return;
  }
  if (e.ctrlKey && e.key.toLowerCase() === 'z') {
    e.preventDefault();
    undo();
  }
  if (focus) {
    if (e.key === 'Escape') closeViewer();
    else if (e.key === 'ArrowRight') next(1);
    else if (e.key === 'ArrowLeft') next(-1);
    else if (['1', '2', '3'].includes(e.key)) setMark(focus, ['keep', 'review', 'reject'][Number(e.key) - 1]);
    else if (e.key === '+' || e.key === '=') magnify(zoom * 1.4);
    else if (e.key === '-') magnify(zoom / 1.4);
  } else if (e.key === 'Enter' && document.activeElement.matches('article.photo')) document.activeElement.click();
});
window.addEventListener('dragover', (e) => {
  e.preventDefault();
  if (!busy && !dialog.open && !focus && e.dataTransfer.types.includes('Files')) $('drop').hidden = false;
});
window.addEventListener('dragleave', (e) => {
  if (!e.relatedTarget) $('drop').hidden = true;
});
window.addEventListener('drop', (e) => {
  e.preventDefault();
  $('drop').hidden = true;
  if (busy || dialog.open || focus || loading) return;
  if (pending) return resumePrompt();
  wantPreview = localStorage.peek === '1';
  try {
    bridge.postMessageWithAdditionalObjects({ cmd: 'drop' }, [...e.dataTransfer.files]);
  } catch {
    notify('请使用「导入照片」选择文件或文件夹');
  }
});
function sourceChanged(change) {
  if (loading) changesWhileLoading.set(change.id, change);
  if (change.ended) notify('共享范围内的原片发生变化，已停止本次共享');
  if (!requireVerification(lookup(change.id), change)) return;
  // A missing capture time can renumber every subsequent scene. Follow a
  // member of the open scene rather than reusing its previous array index.
  const open = page === 'scenes' && group ? scenes[group - 1] : null;
  const anchor = open && (open.includes(focus) ? focus : open.find(p => p.id !== change.id) || open[0]);
  refresh(anchor);
  if (!focus) return;
  // Keep both zoom panes and their current requests mounted. Only refresh
  // controls that depend on the now outdated grouping and inspection data.
  if (mode === 'one' && focus.id === change.id) {
    viewer.querySelector('.inspect').innerHTML = details(focus);
    viewer.querySelector('.preview [data-a=full]')?.remove();
  }
  refreshMarks();
}
bridge?.addEventListener('message', ({ data }) => {
  if (data.type === 'sourceChanged') sourceChanged(data);
  if (data.type === 'homeUpdate') refreshHome();
  if (data.type === 'sync') syncEvent(data);
  if (data.type === 'copying' && $('delivery'))
    $('delivery').textContent = '正在校验并复制 ' + data.n + ' / ' + data.total + ' 张';
  if (data.type === 'listing')
    modal('正在读取目录', '<p id="listing">正在查找支持的照片…</p>', btn('cancelList', '取消'), true);
  if (data.type === 'files') confirmFiles(data);
  if (data.type === 'wireless') wireless(data);
  if (data.type === 'toast') notify(data.message);
  if (data.type === 'error') {
    dialog.close();
    notify(data.message);
  }
});
async function init() {
  examples = await (await fetch('./sample.json')).json();
  const marks = JSON.parse(localStorage.exampleMarks || '{}');
  examples.forEach((p) => (p.mark = marks[p.id] || ''));
  await migrate((n, count) => {
    content.textContent = '正在复制 0.2 版图库 · ' + n + ' / ' + count;
  });
  await inventory();
  const initial = localStorage.album;
  await switchAlbum(
    initial === 'demo' || !all.length ? 'demo' : all.some((p) => p.album === initial) ? initial : '*',
  );
  if (pending) resumePrompt();
  send('ready');
  if (bridge) {await refreshHome();setInterval(()=>{if(home.paired&&!home.active&&!home.paused)refreshHome();},30000);}
}
window.addEventListener('unhandledrejection', (event) => {
  console.error(event.reason);
  notify('操作未完成 · ' + (event.reason?.message || '请检查磁盘空间'));
});
init().catch((e) => {
  console.error(e);
  content.textContent = '无法载入本机相册，请检查磁盘空间后重启。' + e.message;
});
