// Photos all use the same 1.4 aspect ratio. Keep the visible rows plus a
// thumbnail buffer on each side; scrolling one row only mounts one new row.
export function windowBounds(count, cols, width, gap, top, height) {
  const step = (width - (cols - 1) * gap) / cols / 1.4 + gap;
  const rows = Math.ceil(count / cols);
  const first = Math.max(0, Math.min(rows - 1, Math.floor(top / step)));
  const start = Math.max(0, first - 2);
  const end = Math.min(rows, first + Math.ceil(height / step) + 3);
  return { step, total: rows * step - gap, y: start * step,
    first: first * cols, start: start * cols, end: Math.min(count, end * cols) };
}

export function virtualAlbum(content, items, card, caption) {
  content.innerHTML = '<div id="scrollSpace"><div id="grid"></div></div>';
  const space = content.firstElementChild, grid = space.firstElementChild;
  const footer = document.createElement('div');
  footer.id = 'pages';
  footer.innerHTML = '<span></span><label>跳至第 <input type="number" min="1" max="' +
    items.length + '" aria-label="跳至照片序号"> 张</label>';
  content.after(footer);
  const input = footer.querySelector('input');
  let cols = 0, step = 0, frame = 0, first = 0;
  let start = 0, end = 0;
  function draw() {
    frame = 0;
    if (!space.isConnected || !space.clientWidth) return;
    const style = getComputedStyle(grid);
    const nextCols = style.gridTemplateColumns.split(' ').length;
    const gap = parseFloat(style.rowGap);
    const w = space.clientWidth, h = content.clientHeight;
    let bounds = windowBounds(items.length, nextCols, w, gap, content.scrollTop, h);
    space.style.height = bounds.total + 'px';
    if (cols && (nextCols !== cols || step !== bounds.step)) {
      // Keep the same photo in the first row after a resize or zoom.
      content.scrollTop = Math.ceil(Math.floor(first / nextCols) * bounds.step);
      bounds = windowBounds(items.length, nextCols, w, gap, content.scrollTop, h);
    }
    cols = nextCols;
    first = bounds.first;
    step = bounds.step;
    grid.style.top = bounds.y + 'px';
    if (end <= bounds.start || start >= bounds.end) {
      grid.replaceChildren();
      start = end = bounds.start;
    }
    while (start < bounds.start) { grid.firstElementChild.remove(); start++; }
    while (end > bounds.end) { grid.lastElementChild.remove(); end--; }
    while (start > bounds.start) grid.insertAdjacentHTML('afterbegin', card(items[--start]));
    while (end < bounds.end) grid.insertAdjacentHTML('beforeend', card(items[end++]));
    footer.firstChild.textContent = caption(items[first]) + '   ·   ' + (first + 1) + ' / ' + items.length;
  }
  function schedule() {
    if (!frame) frame = requestAnimationFrame(draw);
  }
  input.onchange = () => {
    if (!input.value) return;
    const i = Math.max(0, Math.min(items.length - 1, Math.floor(input.valueAsNumber) - 1));
    input.value = String(i + 1);
    content.scrollTop = Math.ceil(Math.floor(i / cols) * step);
    schedule();
  };
  const observer = new ResizeObserver(schedule);
  observer.observe(content);
  observer.observe(space);
  content.addEventListener('scroll', schedule, { passive: true });
  draw();
  return {
    schedule,
    close() {
      observer.disconnect();
      content.removeEventListener('scroll', schedule);
      cancelAnimationFrame(frame);
    },
  };
}
