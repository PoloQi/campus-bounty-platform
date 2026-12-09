/**
 * 智能客服的前端纯函数。
 *
 * <p>单独成文件而不是写进组件，是为了能在 node:test 里直接测：
 * 「白名单挡住了伪造的 action」「超长卡片被截断」这些不该靠手点页面来验收。
 *
 * <p>三个安全前提：
 * <ol>
 *   <li>页面名与参数一律白名单校验，后端被攻破也跳不到任意外链；</li>
 *   <li>模型输出的正文只当纯文本插值，永不 innerHTML；</li>
 *   <li>不修改入参，避免「同一份响应被两个组件共享后被改花」。</li>
 * </ol>
 */

/** 与后端 AssistantPageRouter 保持一致；多一个少一个都会让入口点不动 */
export const PAGE_WHITELIST = new Set([
  'home', 'bounties', 'services', 'publish-bounty', 'publish-service', 'trade',
  'orders', 'order', 'wallet', 'credit', 'takers', 'invites',
  'provider', 'store', 'case', 'jury', 'community', 'post',
  'messages', 'notifications', 'subscriptions', 'reviews', 'profile', 'search', 'personal',
]);

export const CARD_TYPES = new Set(['wallet', 'credit', 'provider', 'refund', 'dispute']);
export const CARD_TONES = new Set(['info', 'positive', 'warning', 'danger']);

export const CARD_TYPE_LABELS = {
  wallet: '钱包',
  credit: '信用',
  provider: '店铺',
  refund: '退款',
  dispute: '争议',
};

const PAGE = /^[a-z][a-z0-9-]{0,31}$/;
const ARG = /^[a-zA-Z0-9_-]{1,32}$/;
const HISTORY_ROLES = new Set(['user', 'assistant']);

export function isSafePage(value) {
  return typeof value === 'string' && PAGE.test(value) && PAGE_WHITELIST.has(value);
}

export function isSafeArg(value) {
  return typeof value === 'string' && ARG.test(value);
}

/** 与 core.js 的 routeHref 同一套规则：home 走空段，参数逐个 encode */
export function pageHref(page, args = []) {
  if (!isSafePage(page)) return '';
  const list = Array.isArray(args) ? args.filter(isSafeArg).slice(0, 2) : [];
  const parts = [page === 'home' ? '' : page, ...list].filter(part => part !== '');
  return '#/' + parts.map(part => encodeURIComponent(part)).join('/');
}

export function clampText(value, max) {
  if (typeof value !== 'string') return '';
  const text = value.trim();
  if (!text) return '';
  if (!Number.isFinite(max) || max <= 0 || text.length <= max) return text;
  return text.slice(0, max - 1) + '…';
}

/** 输入框内容：去掉首尾空白，超长直接截断而不是静默发送一个会被后端拒掉的超长串 */
export function clampMessage(value, max = 1000) {
  return clampText(value, max);
}

/**
 * 是否该出现悬浮球。
 *
 * <p>只判「身份 + 页面」，不判可用性：可用性来自 status 接口，
 * 请求失败时必须 fail-closed（隐藏入口），所以那一步在组件里单独处理。
 */
export function canUseAssistant(user, route) {
  if (!user || user.role !== 'STUDENT') return false;
  return !['login', 'register', 'admin'].includes(route);
}

/** status 接口的判定：三个条件缺一不可 */
export function assistantAvailable(status) {
  return Boolean(status && status.enabled && status.available);
}

/** 当前 hash 对应的页面名，用作请求里的 page 提示 */
export function currentPageKey(hash) {
  if (typeof hash !== 'string') return '';
  const raw = hash.startsWith('#/') ? hash.slice(2) : '';
  const path = raw.split('?')[0].split('/').filter(Boolean)[0] ?? '';
  let decoded = path;
  try {
    decoded = decodeURIComponent(path);
  } catch { /* 保留原值 */ }
  return isSafePage(decoded) ? decoded : '';
}

/**
 * 只发送最近几轮有效对话。
 *
 * <p>出错的消息、空消息、非 user/assistant 角色全部剔除——
 * 把一条「请求失败，请稍后重试」当历史发回给模型，只会让它顺着道歉。
 */
export function historyForRequest(messages, limit = 6) {
  if (!Array.isArray(messages) || messages.length === 0) return [];
  const usable = messages
    .filter(item => item && HISTORY_ROLES.has(item.role) && !item.failed)
    .map(item => ({ role: item.role, content: clampText(item.content, 1000) }))
    .filter(item => item.content);
  return usable.slice(Math.max(0, usable.length - Math.max(0, limit)));
}

export function normalizeLinks(input) {
  if (!Array.isArray(input)) return [];
  const seen = new Set();
  const links = [];
  for (const item of input) {
    if (!item || !isSafePage(item.page)) continue;
    const label = clampText(item.label, 18);
    if (!label) continue;
    const key = item.page + '|' + label;
    if (seen.has(key)) continue;
    seen.add(key);
    links.push({ label, page: item.page, args: normalizeArgs(item.args) });
    if (links.length >= 2) break;
  }
  return links;
}

export function normalizeWarnings(input) {
  if (!Array.isArray(input)) return [];
  const warnings = [];
  for (const item of input) {
    const text = clampText(typeof item === 'string' ? item : '', 48);
    if (!text || warnings.includes(text)) continue;
    warnings.push(text);
    if (warnings.length >= 3) break;
  }
  return warnings;
}

export function normalizeCards(input) {
  if (!Array.isArray(input)) return [];
  const cards = [];
  const seen = new Set();
  for (const raw of input) {
    if (!raw || typeof raw !== 'object') continue;
    if (!CARD_TYPES.has(raw.type)) continue;
    const title = clampText(raw.title, 24);
    if (!title) continue;
    const key = raw.type + '|' + title;
    if (seen.has(key)) continue;
    const items = normalizeItems(raw.items);
    if (items.length === 0) continue;
    seen.add(key);
    cards.push({
      type: raw.type,
      title,
      tone: CARD_TONES.has(raw.tone) ? raw.tone : 'info',
      items,
      actions: normalizeActions(raw.actions),
    });
    if (cards.length >= 6) break;
  }
  return cards;
}

function normalizeItems(input) {
  if (!Array.isArray(input)) return [];
  const items = [];
  for (const raw of input) {
    if (!raw || typeof raw !== 'object') continue;
    const label = clampText(raw.label, 18);
    const value = clampText(raw.value, 48);
    if (!label || !value) continue;
    items.push({
      label,
      value,
      hint: clampText(raw.hint, 48) || '',
      emphasis: Boolean(raw.emphasis),
    });
    if (items.length >= 6) break;
  }
  return items;
}

function normalizeActions(input) {
  if (!Array.isArray(input)) return [];
  const actions = [];
  for (const raw of input) {
    if (!raw || !isSafePage(raw.page)) continue;
    const label = clampText(raw.label, 18);
    if (!label) continue;
    const href = pageHref(raw.page, raw.args);
    if (!href) continue;
    actions.push({ label, page: raw.page, args: normalizeArgs(raw.args), href });
    if (actions.length >= 2) break;
  }
  return actions;
}

function normalizeArgs(args) {
  if (!Array.isArray(args)) return [];
  return args.filter(isSafeArg).slice(0, 2);
}

/**
 * 把助手的纯文本回答拆成可排版的结构块。
 *
 * <p>后端出于防注入考虑只给纯文本，但「一段 300 字平铺」没有任何层级可言。
 * 这里按行做确定性解析：空行分段、`N.` 归为有序列表、`-`/`·` 归为无序列表、
 * 短的冒号结尾行视为小节标题。全程只搬运文字，不产生任何 HTML 字符串，
 * 模板仍用插值渲染——安全边界不变，排版层级回来了。
 */
export function renderRich(text) {
  if (typeof text !== 'string' || !text.trim()) return [];
  const blocks = [];
  let para = [];
  let list = null;
  const flushPara = () => {
    if (para.length) {
      blocks.push({ type: 'p', text: para.join(' ') });
      para = [];
    }
  };
  const flushList = () => {
    if (list) {
      blocks.push(list);
      list = null;
    }
  };
  for (const raw of text.split('\n')) {
    const line = raw.trim();
    if (!line) {
      flushPara();
      flushList();
      continue;
    }
    const ordered = /^(\d{1,2})[.、．]\s*(.+)$/.exec(line);
    const unordered = /^[-·•]\s+(.+)$/.exec(line);
    if (ordered) {
      if (!list || list.type !== 'ol') {
        flushPara();
        flushList();
        list = { type: 'ol', items: [] };
      }
      list.items.push(ordered[2]);
      continue;
    }
    if (unordered) {
      if (!list || list.type !== 'ul') {
        flushPara();
        flushList();
        list = { type: 'ul', items: [] };
      }
      list.items.push(unordered[1]);
      continue;
    }
    flushList();
    // 短的冒号结尾行是天然的「小节标题」，单独成块加重
    if (line.length <= 24 && /[:：]$/.test(line)) {
      flushPara();
      blocks.push({ type: 'h', text: line });
      continue;
    }
    para.push(line);
  }
  flushPara();
  flushList();
  return blocks;
}

/** 把接口错误翻译成用户能懂的话；未知错误不暴露内部细节 */
export function errorMessage(error) {
  const code = Number(error?.code);
  if (code === 42900) return '今天的提问次数用完了，明天再来吧。';
  if (code === 42901) return '上一条还在回答，请稍等几秒再发。';
  if (code === 50300) return '助手暂时不可用，可以先在对应页面自助操作。';
  if (code === 50400) return '回答超时了，稍后再点一次发送试试。';
  if (code === 50200) return '模型服务暂时繁忙，稍后再试一次。';
  if (code === 40100) return '登录已失效，请重新登录。';
  const text = typeof error?.message === 'string' ? error.message : '';
  return text || '请求没成功，请稍后重试。';
}
