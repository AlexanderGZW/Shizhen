import { assessmentSet, assessmentReport } from './assessment.js';
import { inspectOriginal } from './original.js';
import { db } from './library.js';

const percent = n => n == null ? '—' : (n * 100).toFixed(1) + '%';
const button = (cmd, text, primary = false) =>
  `<button class="btn${primary ? ' prime' : ''}" data-check="${cmd}">${text}</button>`;

function row(name, m) {
  return `<tr><th>${name}</th><td>${m.evaluated}</td><td>${m.unknown}</td>
    <td>${m.tp}</td><td>${m.fp}</td><td>${m.fn}</td><td>${m.tn}</td>
    <td>${percent(m.precision)}</td><td>${percent(m.recall)}</td></tr>`;
}
function choices(field, title) {
  return `<fieldset disabled><legend>${title}</legend>${[['yes','有'],['no','没有'],['unknown','看不准或不适用']]
    .map(([value, label]) => `<label><input type="radio" name="${field}" value="${value}">${label}</label>`).join('')}</fieldset>`;
}

export function checkPanel(dialog, rows, album, exportSummary) {
  const labels = new Map();
  let set;
  const root = document.createElement('div');
  root.className = 'assessment';
  dialog.replaceChildren(root);
  if (!dialog.open) dialog.showModal();
  const get = selector => root.querySelector(selector);
  let work = [], pos = 0, copy = 0, loaded = false, saving = false, request, objectUrl, report;
  const alive = () => dialog.open && root.isConnected;
  function release() {
    loaded = false;
    request?.abort();
    if (objectUrl) URL.revokeObjectURL(objectUrl);
    objectUrl = null;
  }
  function dispose() {
    release();
    observer.disconnect();
    dialog.removeEventListener('close', dispose);
    if (root.isConnected) root.remove();
  }
  // Another native action can replace the contents of the shared dialog.
  const observer = new MutationObserver(() => { if (!root.isConnected) dispose(); });
  observer.observe(dialog, { childList: true });
  dialog.addEventListener('close', dispose);
  function render(content) {
    root.innerHTML = content;
    dialog.scrollTop = 0;
  }
  function summary() {
    release();
    // Opening an original can invalidate a single copy during this session.
    set = assessmentSet(rows);
    report = assessmentReport(set, labels);
    const { originals, labeled, duplicateFiles, excludedFiles } = report;
    render(`<div class="dlghead"><h2>初筛抽检</h2>${button('close','关闭')}</div>
      <div class="checkCount">已标注 <strong>${labeled} / ${originals}</strong> 张独立原片</div>
      <p>当前相册全册统计，合并 ${duplicateFiles} 份重复文件，排除 ${excludedFiles} 条未完整分析的记录。</p>
      ${originals ? `<table><thead><tr><th>项目</th><th>有效</th><th>不计入</th><th>命中</th><th>误报</th><th>漏报</th><th>正确排除</th><th>精确率</th><th>召回率</th></tr></thead>
      <tbody>${row('闭眼',report.blink)}${row('失焦',report.blur)}</tbody></table>
      <p>精确率表示提示中有多少是正确的。召回率表示实际有问题的照片中有多少被发现。分母为零时显示「—」。</p>
      <p>看不准或不适用的标注不计入指标。「眼部状态不确定」不算闭眼提示。结果只代表已判断的样本。</p>
      <h3>逐张判断</h3>
      <p>标注时隐藏初筛结果，每次读取一张原片，可能触发网盘下载。同一原片在各相册共用标注。标注仅保存在本机，汇总文件只含统计和版本信息。</p>`
      : '<p>请先在「原片待核验」中核验原片，或导入完整照片进行分析。</p>'}
      <div class="foot">${labeled ? button('export','保存汇总 JSON') + button('edit','复查标注') : ''}
      ${labeled < originals ? button('start', labeled ? '继续抽检' : '开始抽检', true) : ''}</div>`);
  }
  function syncSave() {
    get('[data-check=save]').disabled = !loaded || saving || root.querySelectorAll('input:checked').length !== 2;
  }
  async function show() {
    release();
    if (pos >= work.length) return summary();
    const hash = work[pos], files = set.copies.get(hash), photo = files[copy];
    const previous = labels.get(hash);
    render(`<div class="dlghead"><h2>逐张判断　${pos+1} / ${work.length}</h2>${button('summary','返回汇总')}</div>
      <div class="checkBody">
        <div class="checkImage"><p role="status">正在读取并核对原片…</p></div>
        <div class="checkFields">
          <div class="checkActions">${button('zoom','实际大小')}${files.length>1?button('copy','切换副本 '+(copy+1)+' / '+files.length):''}</div>
          ${choices('blink','有人双眼闭合吗？')}
          ${choices('blur','主体有失焦吗？')}
          <p>没有可判断的人脸时，闭眼项选「看不准或不适用」。请按拍摄主体判断失焦。</p>
          <p class="checkError" role="alert"></p>
          ${previous ? button('remove','清除此张标注') : ''}
        </div>
      </div>
      <div class="foot">${button('prev','上一张')}${button('skip','暂时跳过')}${button('save',pos+1===work.length?'保存并查看汇总':'保存并继续',true)}</div>`);
    get('[data-check=prev]').disabled = !pos;
    get('[data-check=zoom]').disabled = true;
    syncSave();
    const controller = request = new AbortController();
    const current = () => alive() && request === controller && !controller.signal.aborted;
    const timer = setTimeout(() => controller.abort(), 150000);
    try {
      const blob = await inspectOriginal(photo, controller.signal);
      if (!current()) return;
      const image = new Image();
      image.alt = '待判断的照片';
      image.src = objectUrl = URL.createObjectURL(blob);
      await image.decode();
      if (!current()) return;
      get('.checkImage').replaceChildren(image);
      get('[data-check=zoom]').disabled = false;
      for (const el of root.querySelectorAll('fieldset')) el.disabled = false;
      for (const el of root.querySelectorAll('input')) el.checked = previous?.[el.name] === el.value;
      loaded = true;
      syncSave();
    } catch (error) {
      if (current()) get('.checkImage p').textContent = (error.message || '无法解码原片') + '。可暂时跳过。';
    } finally {
      clearTimeout(timer);
      if (alive() && request === controller && controller.signal.aborted && get('.checkImage p'))
        get('.checkImage p').textContent = '读取超时，可暂时跳过。';
    }
  }
  function step(delta) { pos += delta; copy = 0; show(); }
  async function record(remove) {
    const hash = work[pos], photo = set.copies.get(hash)[copy];
    const answers = {};
    for (const el of root.querySelectorAll('input:checked')) answers[el.name] = el.value;
    if (!remove && !(loaded && answers.blink && answers.blur)) return;
    saving = true;
    for (const el of root.querySelectorAll('button, fieldset')) el.disabled = true;
    try {
      await db(remove ? 'unassess' : 'assess', { id: photo.id, hash, ...answers });
      if (remove) labels.delete(hash);
      else labels.set(hash, answers);
      if (alive()) step(1);
    } catch (error) {
      if (!alive()) return;
      get('.checkError').textContent = error.message || '无法保存本机标注';
      for (const el of root.querySelectorAll('button, fieldset')) el.disabled = false;
      get('[data-check=prev]').disabled = !pos;
      get('[data-check=zoom]').disabled = !loaded;
      for (const el of root.querySelectorAll('fieldset')) el.disabled = !loaded;
    } finally {
      saving = false;
      if (alive() && get('[data-check=save]')) syncSave();
    }
  }
  root.onchange = syncSave;
  root.onclick = e => {
    const target = e.target.closest('[data-check]');
    if (!target || saving) return;
    const cmd = target.dataset.check;
    switch (cmd) {
      case 'close': dialog.close(); break;
      case 'summary': summary(); break;
      case 'export': exportSummary(report); break;
      case 'start':
      case 'edit':
        work = set.hashes.filter(h => labels.has(h) === (cmd === 'edit'));
        pos = copy = 0;
        show();
        break;
      case 'zoom': {
        const box = get('.checkImage');
        const actual = box.classList.toggle('actual');
        target.textContent = actual ? '适应窗口' : '实际大小';
        box.scrollLeft = (box.scrollWidth-box.clientWidth)/2;
        box.scrollTop = (box.scrollHeight-box.clientHeight)/2;
        break;
      }
      case 'copy': copy = (copy+1)%set.copies.get(work[pos]).length; show(); break;
      case 'prev': step(-1); break;
      case 'skip': step(1); break;
      case 'save': record(false); break;
      case 'remove': target.textContent = '确认清除标注'; target.dataset.check = 'confirm'; break;
      case 'confirm': record(true); break;
    }
  };
  render('<p>正在加载本机标注…</p>');
  db('assessments', { key: album }).then(entries => {
    if (!alive()) return;
    for (const [hash, blink, blur] of entries) labels.set(hash, { blink, blur });
    summary();
  }).catch(() => {
    if (alive()) render('<p>无法读取本机标注，请检查图库。</p>' + button('close','关闭'));
  });
}
