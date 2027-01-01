async function checkReviewUI() {
  const get = selector => document.querySelector(selector);
  const expect = (value, message) => { if (!value) throw Error(message); };
  const wait = async (test, message) => {
    for (let i = 0; i < 150; i++) {
      if (test()) return;
      await new Promise(resolve => setTimeout(resolve, 30));
    }
    throw Error(message);
  };
  const click = selector => {
    const el = get(selector);
    expect(el && !el.disabled && el.getClientRects().length, 'unavailable control ' + selector);
    el.click();
  };
  const shot = id => '[data-a=open][data-id="' + id + '"]';
  const mark = value => click('#markrow [data-state=' + value + ']');
  const exit = () => click('#viewer [data-a=exit]');
  const warned = () => !get('#copyAlert').hidden;
  await wait(() => get(shot('c')), 'synthetic catalog failed to open');
  click(shot('c'));
  mark('review');
  await wait(() => get(shot('c') + ' .badge.review'), 'initial local mark');
  exit();
  click(shot('a'));
  mark('review');
  await wait(() => get('#markrow .current.reject'), 'phone change did not reach the viewer');
  // Allow the failed write response to follow the earlier remote event.
  await new Promise(resolve => setTimeout(resolve, 100));
  expect(get('#selection .copyWarning') && warned(), 'missing group warning on phone change');
  click('#viewer [data-a=undo]');
  await wait(() => get(shot('c') + ' .badge.keep'), 'phone conflict discarded unrelated undo');
  expect(get('#markrow .current.reject') && warned(), 'undo overwrote phone mark');
  exit();
  click('#header [data-a=export]');
  click('#exportCopyAlert [data-a=checkRejected]');
  expect(!get('dialog').open && document.querySelectorAll('article.photo').length === 2, 'wrong review scope');
  click('[data-a=compareCopies]');
  expect(document.querySelectorAll('#film button').length === 2 && get('.dual'), 'exact pair not opened');
  expect(get('.pane.focus .paneinfo em').textContent === '手动' &&
    get('.pane:not(.focus) .paneinfo em').textContent === '初筛', 'wrong source of decisions');
  mark('review');
  await wait(() => !get('#selection .copyWarning'), 'review did not clear warning');
  expect(get('#markrow .current.review'), 'review target changed');
  click('#viewer [data-a=undo]');
  await wait(() => get('#selection .copyWarning'), 'undo did not restore group warning');
  click('#viewer [data-a=restore]');
  await wait(() => get('#markrow .current.keep'), 'reset did not restore automatic choice');
  exit();
  expect(get('#content .empty'), 'resolved group remained in list');
  click('[data-a=album][data-id=demo]');
  await wait(() => get(shot('sample4')), 'demo unavailable');
  expect(!warned(), 'warning leaked between albums');
  click(shot('sample4'));
  mark('reject');
  expect(warned() && get('#selection .copyWarning'), 'missing warning in demo');
  click('#viewer [data-a=undo]');
  expect(!warned(), 'undo did not clear demo warning');
  exit();
}
