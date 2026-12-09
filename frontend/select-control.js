import { icon } from './core.js';

/**
 * 原生 `<select>` 的展开面板不是 DOM，而是操作系统画的：蓝底白字、直角、
 * 和页面的字形圆角完全无关，CSS 一行也改不到——这就是发布页那个下拉框
 * 看起来像「原始 HTML」的原因。
 *
 * <p>这里不替换 select 本身。它继续负责取值、必填校验、表单提交和读屏语义，
 * 只有一个动作被接管：点开时不再弹系统列表，改用与设计系统同源的弹层
 * （见 styles.css 里的 `.cselect-*`）。
 *
 * <p>之所以不复刻一个「假输入框 + 隐藏 select」，是因为值始终留在原生控件上：
 * 页面里所有 `form.elements.x.value = ...`、`option.selected = true`、
 * `form.reset()` 的写法都会自动同步显示，不需要另一个镜像节点去追状态。
 *
 * <p>键盘行为照抄原生：方向键即时改变取值（读屏会逐个念出），
 * 回车 / 空格 / Esc 收起，Tab 正常离开。弹层对辅助技术隐藏，避免读两遍。
 */

const GAP = 6;              // 弹层与控件的间距
const MARGIN = 10;          // 弹层与视口边缘的最小留白
const MIN_WIDTH = 190;      // 比控件窄的弹层会显得别扭
const MAX_WIDTH = 460;      // 选项再长也不铺满屏幕
const MAX_HEIGHT = 340;     // 选项多了就在弹层内部滚动

let observer = null;
let opened = null;
let frame = 0;
let typeBuffer = '';
let typeTimer = 0;
// 一次真实的按下会连着触发 mousedown 和 click，用时间戳把后半截 click 认出来并忽略，
// 否则「按下打开、抬起又收起」= 永远打不开
let pressedAt = -Infinity;

/** 触摸设备保留系统原生的选择器：那里它比自绘弹层好用得多。 */
function finePointer() {
  return window.matchMedia?.('(hover: hover) and (pointer: fine)').matches !== false;
}

function enhance(select) {
  if (select.dataset.cselect) return;
  if (select.multiple || Number(select.size) > 1) return;
  if (select.closest('[data-cselect="off"]')) return;
  select.dataset.cselect = 'on';
  select.classList.add('cselect');
  if (!finePointer()) return;
  select.addEventListener('mousedown', onSelectMouseDown);
  select.addEventListener('click', onSelectClick);
  select.addEventListener('keydown', onSelectKeyDown);
  select.addEventListener('change', () => {
    if (opened?.select === select) showSelection();
  });
}

function onSelectMouseDown(event) {
  // 组合键点击交还给浏览器，保留「按住 Ctrl 复制」之类的原生意图
  if (event.button !== 0 || event.ctrlKey || event.metaKey || event.altKey) return;
  const select = event.currentTarget;
  if (select.disabled) return;
  // 关键一步：拦掉 mousedown 的默认行为，系统的原生列表就不会弹出来
  event.preventDefault();
  pressedAt = event.timeStamp;
  if (opened?.select === select) closePopup();
  else {
    select.focus({ preventScroll: true });
    openPopup(select);
  }
}

function onSelectClick(event) {
  // 只有「没有 mousedown 陪伴」的 click（脚本调用、辅助技术的模拟点击）才需要在这里补开，
  // 真实点击已经由 mousedown 处理过了
  if (event.timeStamp - pressedAt < 600) return;
  const select = event.currentTarget;
  if (select.disabled) return;
  if (opened?.select === select) closePopup();
  else openPopup(select);
}

function onSelectKeyDown(event) {
  if (event.altKey || event.ctrlKey || event.metaKey) return;
  const select = event.currentTarget;
  const isOpen = opened?.select === select;
  switch (event.key) {
    case 'ArrowDown':
    case 'ArrowUp':
      event.preventDefault();
      if (!isOpen) openPopup(select);
      if (opened?.select === select) step(event.key === 'ArrowDown' ? 1 : -1);
      return;
    case 'Home':
    case 'End':
      if (!isOpen) return;
      event.preventDefault();
      step(event.key === 'Home' ? -Infinity : Infinity);
      return;
    case 'Enter':
    case ' ':
      event.preventDefault();
      if (isOpen) closePopup();
      else openPopup(select);
      return;
    case 'Escape':
      if (!isOpen) return;
      event.preventDefault();
      closePopup();
      return;
    case 'Tab':
      if (isOpen) closePopup({ restoreFocus: false });
      return;
    default:
      if (event.key.length === 1) typeAhead(select, event.key);
  }
}

/** 首字母 / 连续输入快速定位，和原生 select 的手感一致。 */
function typeAhead(select, char) {
  clearTimeout(typeTimer);
  typeBuffer += char.toLowerCase();
  typeTimer = setTimeout(() => { typeBuffer = ''; }, 700);
  const options = [...select.options];
  if (!options.length) return;
  const start = Math.max(select.selectedIndex, 0);
  for (let offset = 1; offset <= options.length; offset++) {
    const index = (start + offset) % options.length;
    const option = options[index];
    if (option.disabled) continue;
    if (option.textContent.toLowerCase().trim().startsWith(typeBuffer)) {
      setValue(select, index);
      return;
    }
  }
}

function openPopup(select) {
  closePopup({ restoreFocus: false });
  if (!select.options.length || select.disabled) return;
  // 模态 <dialog> 处在浏览器顶层，弹层只有挂在它里面才能盖在自己的遮罩之上
  const host = select.closest('dialog') || document.body;
  const el = document.createElement('div');
  el.className = 'cselect-pop';
  el.setAttribute('aria-hidden', 'true');
  const list = document.createElement('div');
  list.className = 'cselect-list';
  el.append(list);
  const rows = renderRows(select, list);
  host.append(el);
  select.dataset.open = 'true';
  select.setAttribute('aria-expanded', 'true');
  opened = { select, el, list, rows };
  el.addEventListener('mousedown', onPopupMouseDown);
  el.addEventListener('click', onPopupClick);
  positionPopup();
  showSelection();
}

function renderRows(select, list) {
  const rows = [];
  let index = 0;
  const appendOption = option => {
    const row = document.createElement('div');
    row.className = 'cselect-opt';
    row.dataset.index = String(index);
    if (option.disabled) row.dataset.disabled = 'true';
    const text = document.createElement('span');
    text.className = 'cselect-opt-text';
    text.textContent = option.textContent.replace(/\s+/g, ' ').trim() || option.label.trim() || '—';
    row.title = text.textContent;
    const tick = document.createElement('span');
    tick.className = 'cselect-opt-tick';
    tick.innerHTML = icon('check', 15);
    row.append(text, tick);
    list.append(row);
    rows.push(row);
    index += 1;
  };
  for (const child of select.children) {
    if (child.tagName === 'OPTGROUP') {
      const options = [...child.children].filter(node => node.tagName === 'OPTION');
      if (!options.length) continue;
      const group = document.createElement('div');
      group.className = 'cselect-group';
      group.textContent = child.label;
      list.append(group);
      options.forEach(appendOption);
    } else if (child.tagName === 'OPTION') {
      appendOption(child);
    }
  }
  return rows;
}

function positionPopup() {
  if (!opened) return;
  const { select, el } = opened;
  const rect = select.getBoundingClientRect();
  el.style.minWidth = `${Math.round(Math.max(rect.width, MIN_WIDTH))}px`;
  el.style.maxWidth = `min(${MAX_WIDTH}px, calc(100vw - ${MARGIN * 2}px))`;
  el.style.maxHeight = '';

  const natural = el.offsetHeight;
  const below = window.innerHeight - rect.bottom - GAP - MARGIN;
  const above = rect.top - GAP - MARGIN;
  // 下方放不下且上方更宽裕时朝上展开，否则一律向下（符合视线走向）
  const upward = natural > below && above > below;
  const room = Math.max(96, upward ? above : below);
  if (natural > room) el.style.maxHeight = `${Math.min(room, MAX_HEIGHT)}px`;

  const height = el.offsetHeight;
  const width = el.offsetWidth;
  let top = upward ? rect.top - height - GAP : rect.bottom + GAP;
  top = Math.max(MARGIN, Math.min(top, window.innerHeight - height - MARGIN));
  let left = rect.left;
  if (left + width > window.innerWidth - MARGIN) left = window.innerWidth - width - MARGIN;
  left = Math.max(MARGIN, left);
  el.style.top = `${Math.round(top)}px`;
  el.style.left = `${Math.round(left)}px`;
}

function showSelection() {
  if (!opened) return;
  const { select, rows } = opened;
  const index = select.selectedIndex;
  rows.forEach((row, rowIndex) => row.classList.toggle('is-selected', rowIndex === index));
  if (rows[index]) revealRow(rows[index]);
}

/**
 * 让选中项完整落在视野里。
 *
 * <p>不用 `scrollIntoView`：它连页面本身一起滚，还会把列表顶部的分组标题
 * 切掉半行，看起来像是渲染坏了。这里只挪列表的 scrollTop，且只挪必要的距离。
 */
function revealRow(row) {
  const list = opened.list;
  const rowBox = row.getBoundingClientRect();
  const listBox = list.getBoundingClientRect();
  if (rowBox.top < listBox.top) list.scrollTop -= listBox.top - rowBox.top + 4;
  else if (rowBox.bottom > listBox.bottom) list.scrollTop += rowBox.bottom - listBox.bottom + 4;
}

function chooseRow(row) {
  if (!row || row.dataset.disabled === 'true' || !opened) return;
  const state = opened;
  setValue(state.select, Number(row.dataset.index));
  if (opened === state) closePopup();
}

function onPopupMouseDown(event) {
  // 焦点留在 select 上：Tab 顺序、label 关联和读屏的「当前控件」都不会错位
  event.preventDefault();
  chooseRow(event.target.closest?.('.cselect-opt'));
}

function onPopupClick(event) {
  // 脚本触发的 click 没有 mousedown 相伴，这里兜一下；真实点击时弹层已经收起了
  chooseRow(event.target.closest?.('.cselect-opt'));
}

function step(step_) {
  const { select } = opened;
  // 只在可选项目之间移动，跳过 disabled 的占位项
  const enabled = [...select.options]
    .map((option, index) => (option.disabled ? -1 : index))
    .filter(index => index >= 0);
  if (!enabled.length) return;
  const current = enabled.indexOf(select.selectedIndex);
  let target;
  if (step_ === -Infinity) target = 0;
  else if (step_ === Infinity) target = enabled.length - 1;
  else if (current < 0) target = step_ > 0 ? 0 : enabled.length - 1;
  else target = (current + step_ + enabled.length) % enabled.length;
  setValue(select, enabled[target]);
}

function setValue(select, index) {
  const option = select.options[index];
  if (!option || option.disabled || select.selectedIndex === index) return;
  select.selectedIndex = index;
  // 与原生一致：先 input 再 change，页面里依赖 preview 刷新的监听器照旧生效
  select.dispatchEvent(new Event('input', { bubbles: true }));
  select.dispatchEvent(new Event('change', { bubbles: true }));
  if (opened?.select === select && select.isConnected) showSelection();
}

function closePopup({ restoreFocus = true } = {}) {
  if (!opened) return;
  const { select, el } = opened;
  opened = null;
  delete select.dataset.open;
  select.setAttribute('aria-expanded', 'false');
  el.remove();
  if (restoreFocus && select.isConnected && !select.disabled) select.focus({ preventScroll: true });
}

function onDocumentMouseDown(event) {
  // 记录每一次真实按下：紧接着的那次 click 属于同一个手势，不能再被当成「打开」
  pressedAt = event.timeStamp;
  if (!opened) return;
  if (opened.el.contains(event.target) || opened.select === event.target) return;
  closePopup({ restoreFocus: false });
}

function onDocumentKeyDown(event) {
  if (event.key !== 'Escape' || !opened) return;
  // 先收起弹层：这条 Esc 不该顺手把整个对话框也关掉
  event.preventDefault();
  event.stopPropagation();
  closePopup();
}

function onViewportChange() {
  if (!opened || frame) return;
  frame = requestAnimationFrame(() => {
    frame = 0;
    if (opened) positionPopup();
  });
}

/**
 * 扫描并增强页面上所有原生下拉框，同时盯着后续插入的节点。
 *
 * <p>页面是 `v-html` 渲染的整页替换，选择器出现的时间点不固定，
 * 所以必须靠 MutationObserver 兜住「换页 / 打开弹窗 / 列表重绘」这些情况。
 */
export function installSelectControls() {
  if (observer) return;
  const enhanceTree = node => {
    if (node.nodeType !== 1) return;
    if (node.matches('select')) enhance(node);
    node.querySelectorAll('select').forEach(enhance);
  };
  enhanceTree(document.body);
  observer = new MutationObserver(records => {
    for (const record of records) {
      for (const node of record.addedNodes) enhanceTree(node);
    }
    if (opened && !opened.select.isConnected) closePopup({ restoreFocus: false });
  });
  observer.observe(document.body, { childList: true, subtree: true });
  document.addEventListener('mousedown', onDocumentMouseDown, true);
  document.addEventListener('keydown', onDocumentKeyDown, true);
  document.addEventListener('scroll', onViewportChange, { capture: true, passive: true });
  window.addEventListener('resize', onViewportChange, { passive: true });
}
