import {
  api, ApiError, esc, icon, money, dateTime, imageUrl, uploadImage, uploadFile, toast, errorText, routeHref,
} from './core.js';
import {
  billingModeOf, billingModeLabel, hourlyAmount, slotHours,
  perItemAmount, normalizeItemCount, usesSlots, MAX_ITEM_COUNT,
} from './service-billing.js';
import {
  REMEDIES, filterReasonTree, subReasonsFor, impactsFor, defaultImpactFor,
  claimFactsText, refundableOf, suggestAmount, impactLabel,
} from './refund-reasons.js';

const statuses = {
  OPEN: '开放中', LOCKED: '已锁定', CLOSED: '已关闭',
  PENDING: '待接单', IN_PROGRESS: '进行中', CONFIRMING: '待确认', REFUNDING: '退款协商中',
  DISPUTED: '争议处理中', COMPLETED: '已完成', AFTER_SALE: '售后中', RECLAIMING: '退款申诉中',
  REFUNDED: '已退款',
  CANCELLED: '已取消', EXPIRED: '接单已截止',
};

const fundMessages = {
  PENDING: '赏金已托管，等待同学接单。',
  IN_PROGRESS: '费用已托管，等待卖家交付。',
  CONFIRMING: '卖家已标记交付，等待买家确认后结算。',
  REFUNDING: '退款协商中：托管款继续冻结，双方谈成即退款，谈不成可申请平台介入。',
  DISPUTED: '争议处理中，费用仍在托管，判责结案后才结算或退回。',
  COMPLETED: '订单费用已结算给卖家。完成后 7 天内发现质量问题，仍可发起售后追索。',
  AFTER_SALE: '售后处理中，退款将从卖家余额扣回。',
  RECLAIMING: '退款已执行，接单者正在申诉追回；追回款从买家余额划回，托管里已无资金。',
  REFUNDED: '订单已全额退款。',
  CANCELLED: '订单已取消，托管费用已退回买家。',
};

const claimStatuses = {
  PENDING: '等待对方答复', AGREED: '已同意退款', AUTO_REFUNDED: '超时未答复，已自动退款',
  REJECTED: '已拒绝退款', WITHDRAWN: '已撤回', ESCALATED: '已申请平台介入',
};

export const publishCategories = {
  BOUNTY: ['校园跑腿', '学习辅导', '设计制作', '生活互助', '物品借用', '其他'],
  SERVICE: ['学习辅导', '摄影修图', '设计制作', '生活服务', '其他'],
};

const typeName = type => type === 'SERVICE' ? '技能服务' : '悬赏';
const listRoute = type => type === 'SERVICE' ? 'services' : 'bounties';
const publishRoute = type => type === 'SERVICE' ? 'publish-service' : 'publish-bounty';
const href = (route, ...args) => esc(routeHref(route, ...args));
const deadlineTime = value => value ? Date.parse(value + '+08:00') : NaN;
const deadlineFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit',
  hour: '2-digit', minute: '2-digit', hour12: false,
});
const pendingTradeRequests = new Map();

function deadlineLabel(value) {
  const instant = deadlineTime(value);
  return Number.isNaN(instant) ? '—' : deadlineFormat.format(instant);
}

function pendingTradeRequest(storageKey) {
  try {
    return sessionStorage.getItem(storageKey) ?? pendingTradeRequests.get(storageKey);
  } catch {
    return pendingTradeRequests.get(storageKey);
  }
}

function rememberTradeRequest(storageKey, value) {
  if (value) pendingTradeRequests.set(storageKey, value);
  else pendingTradeRequests.delete(storageKey);
  try {
    if (value) sessionStorage.setItem(storageKey, value);
    else sessionStorage.removeItem(storageKey);
  } catch { /* The current page can still retry. */ }
}

function newTradeRequestId() {
  if (crypto.randomUUID) return crypto.randomUUID();
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('');
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
}

function tradeRequestRejected(error) {
  return error instanceof ApiError && error.code === 40000 && error.status > 0 && error.status < 500;
}

async function buyService(postId, storageKey, slotId, itemCount) {
  const requestId = pendingTradeRequest(storageKey) ?? newTradeRequestId();
  rememberTradeRequest(storageKey, requestId);
  try {
    // itemCount 只在按件计价时给值：JSON 序列化会丢掉 undefined，
    // 预约类服务发出去的仍然是原来的 {slotId} 形状
    return await api(`/api/trade/posts/${postId}/buy`, {
      method: 'POST', headers: {'Idempotency-Key': requestId}, body: {slotId, itemCount},
    });
  } catch (error) {
    if (tradeRequestRejected(error)) {
      rememberTradeRequest(storageKey, null);
    }
    throw error;
  }
}

/** 档期文案：日期 + 星期 + 时段，一个字符串说清「约的是哪两个小时」 */
const slotDayFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', month: 'numeric', day: 'numeric', weekday: 'short',
});
const slotClockFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', hour: '2-digit', minute: '2-digit', hour12: false,
});

function slotLabel(slot) {
  if (!slot?.startAt) return '—';
  const start = new Date(slot.startAt);
  const end = new Date(slot.endAt);
  if (Number.isNaN(start.getTime()) || Number.isNaN(end.getTime())) return '—';
  return `${slotDayFormat.format(start)} ${slotClockFormat.format(start)}–${slotClockFormat.format(end)}`;
}

/** 档期短标签：卡片上只放「最近可约」，日期优先于时段 */
function slotShort(slot) {
  if (!slot?.startAt) return '';
  const start = new Date(slot.startAt);
  return Number.isNaN(start.getTime()) ? '' : `${slotDayFormat.format(start)} ${slotClockFormat.format(start)}`;
}

function isExpiredBounty(post) {
  return post?.type === 'BOUNTY' && post.status === 'OPEN' && deadlineTime(post.deadline) <= Date.now();
}

function badge(status) {
  return `<span class="badge market-status" data-status="${esc(status)}">${esc(statuses[status] || status)}</span>`;
}

function link(route, label, className, ...args) {
  return `<a class="${className}" href="${href(route, ...args)}">${label}</a>`;
}

function images(post) {
  return String(post.images || '').split(',').map(path => imageUrl(path.trim())).filter(Boolean);
}

function postImage(url, title, className) {
  return `<img class="${className}" src="${esc(url)}" alt="${esc(title)}的附图" loading="lazy">`;
}

/** 点图集看原图：站内灯箱，Esc 或点任意处关闭 */
function openGalleryLightbox(src, alt) {
  const dialog = document.createElement('dialog');
  dialog.className = 'market-lightbox';
  dialog.innerHTML = `<img src="${esc(src)}" alt="${esc(alt)}">`;
  dialog.addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => dialog.remove());
  document.body.appendChild(dialog);
  dialog.showModal();
}

document.addEventListener('click', event => {
  const link = event.target.closest?.('.market-gallery a');
  if (!link) return;
  event.preventDefault();
  const image = link.querySelector('img');
  openGalleryLightbox(link.getAttribute('href'), image?.alt || '');
});

function marketIcon(category, fallback) {
  const glyph = /跑腿|快递/.test(category) ? 'parcel' : /设计|制作/.test(category) ? 'design' :
    /借用/.test(category) ? 'calc' : /学习|辅导/.test(category) ? 'book' :
      /摄影|修图/.test(category) ? 'camera' : fallback;
  return icon(glyph, 21);
}

function categoryTone(category) {
  const value = String(category || '');
  if (/学习|辅导|课|论文|简历|答疑/.test(value)) return 'learn';
  if (/设计|制作|PPT|海报|排版/.test(value)) return 'design';
  if (/摄影|修图|照片|约拍/.test(value)) return 'photo';
  if (/跑腿|生活|代取|快递|互助|借用/.test(value)) return 'life';
  return 'other';
}

/**
 * 大厅链接。筛选、游标与页码全部进 URL，刷新后与眼前这一页一致。
 *
 * <p>翻页只靠 cursor：页码是给人看的，不是给后端用的——offset 在「按档位排序」下
 * 一旦有人接单或发新帖就会错位，那正是 S7 要修的问题。
 */
function hallHref(section, filters, overrides = {}) {
  const next = {...filters, ...overrides};
  const params = new URLSearchParams();
  if (next.category) params.set('category', next.category);
  if (next.keyword) params.set('keyword', next.keyword);
  if (next.minPrice) params.set('minPrice', next.minPrice);
  if (next.maxPrice) params.set('maxPrice', next.maxPrice);
  // rank 是服务端默认值，不写进 URL，保持链接干净
  if (next.sort === 'time') params.set('sort', 'time');
  if (next.cursor) params.set('cursor', next.cursor);
  if (next.page && next.page > 1) params.set('p', String(next.page));
  const text = params.toString();
  return routeHref(section) + (text ? '?' + text : '');
}

/** 认证徽标：服务者通过审核才挂牌，卡片上必须能一眼看出「这是认证过的店」 */
function certBadge(provider) {
  if (!provider) return '<span class="market-cert is-pending" title="发布者尚未通过服务者认证">待认证</span>';
  return `<span class="market-cert" title="已通过校内服务者认证">${icon('check', 12)}已认证</span>`;
}

function listingCard(post, meta = {}) {
  const service = post.type === 'SERVICE';
  const mode = billingModeOf(post);
  // 列表只用品类图标，保证扫读一致；真实图片留在详情页
  const media = `<span class="market-card-icon">${marketIcon(post.category, service ? 'spark' : 'ticket')}</span>`;
  const next = meta.nextSlot;
  // 服务卡片的副行要说清「能不能买」：没有档期的服务点进去也买不了，
  // 与其让买家失望一次，不如在列表上就说明白
  // 服务卡片分三层：标题 / 哪家店 / 什么品类什么时候能约。
  // 店名单独一行：广场上买家认的是「店」，昵称是账号层面的东西，
  // 挂在卡上既不解决「这家店靠不靠谱」，还会和分类挤成一串读不出重点。
  // 店铺名缺失（未认证或没填）时才退回昵称，至少还能看出是个人在卖
  const shopName = String(meta.provider?.shopName || '').trim();
  const seller = service
    ? `<span class="market-card-shop">${certBadge(meta.provider)}<span class="market-card-shopname">${
        shopName ? esc(shopName) : `<span data-user-name="${esc(post.publisherId)}">同学</span>`
      }</span></span>`
    : `<span class="market-card-seller" data-user-name="${esc(post.publisherId)}">同学</span> · ${esc(post.category)}${post.deadline ? ` · ${esc(deadlineLabel(post.deadline))} 截止` : ''}`;
  // 一口价直购与按件计价都没有档期这回事，副行不能说「暂无档期」——那会让它看起来是排期没做好的预约服务。
  // 文案压到最短：分类和档期要在同一行里并排，句子一长就得折行，
  // 折行后两行长短不一会把卡片撑得很乱
  const slotLine = service
    ? `<span class="market-card-foot"><span class="market-card-tag">${esc(post.category)}</span><span class="market-card-slot ${
        !usesSlots(mode) || next ? '' : 'is-empty'
      }">${!usesSlots(mode) ? '下单即开始' : next ? `最近可约 ${esc(slotShort(next))}` : '暂无档期'}</span></span>`
    : '';
  // 按时长计价的 price 是每小时单价、按件计价是每件单价，不标单位会被读成总价
  const price = mode === 'HOURLY_SLOT'
    ? `${esc(money(post.price))}<span class="market-price-unit">/小时</span>`
    : mode === 'PER_ITEM'
      ? `${esc(money(post.price))}<span class="market-price-unit">/件</span>`
      : esc(money(post.price));
  return `<a class="market-card" data-tone="${categoryTone(post.category)}" href="${href('trade', post.id)}">
    ${media}
    <span class="market-card-body">
      <span class="market-card-title">${esc(post.title)}</span>
      <span class="market-card-meta">${service ? '' : '<span class="market-dot" aria-hidden="true"></span>'}${seller}</span>
      ${slotLine}
    </span>
    <span class="market-card-end"><strong class="market-price">${price}</strong><small>${service ? esc(billingModeLabel(mode)) : '待接单'}</small></span>
    <span class="market-card-arrow">${icon('right', 17)}</span>
  </a>`;
}

/**
 * 交易广场的双 tab。
 *
 * <p>悬赏与服务是同一条交易链路的两种形态：一次性求人帮忙 vs 长期可预约的服务。
 * 合并入口不是把它们做成一个列表，而是让用户在同一页里切换两种「买东西的方式」。
 * 切 tab 时丢掉筛选条件——两边的分类词表不同，带着「跑腿」去筛服务只会得到空列表。
 */
function marketSegment(type) {
  const tabs = [['bounties', 'BOUNTY', '悬赏求助', 'ticket'], ['services', 'SERVICE', '技能服务', 'spark']];
  return `<nav class="market-segment" aria-label="交易类型">
    ${tabs.map(([route, key, label, glyph]) => `<a href="${href(route)}" ${key === type ? 'aria-current="page"' : ''}>
      ${icon(glyph, 16)}<span>${label}</span></a>`).join('')}
  </nav>`;
}

/** 视图只带用户编号时补一次昵称，让「谁」可见；拿不到昵称就保留「同学」占位 */
function patchUserNames(ctx, ids) {
  for (const id of [...new Set(ids.filter(Boolean))]) {
    api('/api/users/' + encodeURIComponent(id) + '/summary', {signal: ctx.signal})
      .then(user => {
        if (!user?.nickname || ctx.signal.aborted) return;
        ctx.main.querySelectorAll(`[data-user-name="${id}"]`).forEach(node => { node.textContent = user.nickname; });
      })
      .catch(() => { /* 昵称缺失时保留「同学」占位 */ });
  }
}

/**
 * 一页条数：悬赏与服务统一 6 条。
 *
 * 两个 tab 用同一页容量，切换时列表高度不会突然变一截。
 * 6 行本身约 330px，加上页头与筛选区，1440×900 下分页条仍要略往下滚一点才看得到——
 * 这是页面顶部信息量决定的，不是分页条位置的问题；再压缩每页条数就只剩三四行，不值得。
 */
const HALL_PAGE_SIZE = {BOUNTY: 6, SERVICE: 6};
const AMOUNT_PATTERN = /^\d+(\.\d{1,2})?$/;

/** 金额输入自己先挡一道：后端会拒绝，但让用户看到「格式不对」比看到 500 强 */
function validAmount(value) {
  return !value || AMOUNT_PATTERN.test(value);
}

/** 把当前筛选带进订阅页：订阅是「以后有这类单告诉我」，不该让用户再填一遍 */
function subscriptionHref(filters) {
  const params = new URLSearchParams();
  if (filters.category) params.set('category', filters.category);
  if (filters.keyword) params.set('keyword', filters.keyword);
  if (filters.minPrice) params.set('minAmount', filters.minPrice);
  const text = params.toString();
  return routeHref('subscriptions') + (text ? '?' + text : '');
}

/**
 * 页码条目：首尾页 + 当前页 ±1，中间的断档用 null 表示省略号。
 * 1 … 4 5 6 … 12 这种形状，既保住「跳到最后一页」的入口，又不把 20 个按钮铺满一行。
 */
function pagerNumbers(current, total) {
  const wanted = new Set([1, total, current - 1, current, current + 1]);
  const items = [];
  let previous = 0;
  for (const p of [...wanted].filter(p => p >= 1 && p <= total).sort((a, b) => a - b)) {
    if (p - previous > 1) items.push(null);
    items.push(p);
    previous = p;
  }
  return items;
}

async function hall(ctx, type) {
  const service = type === 'SERVICE';
  const section = listRoute(type);
  const filters = {
    keyword: ctx.query.get('keyword')?.trim() || '',
    category: ctx.query.get('category')?.trim() || '',
    minPrice: ctx.query.get('minPrice')?.trim() || '',
    maxPrice: ctx.query.get('maxPrice')?.trim() || '',
    sort: ctx.query.get('sort') === 'time' ? 'time' : 'rank',
    cursor: ctx.query.get('cursor') || '',
    page: Math.max(1, Number(ctx.query.get('p')) || 1),
  };
  const size = service ? HALL_PAGE_SIZE.SERVICE : HALL_PAGE_SIZE.BOUNTY;
  const listParams = new URLSearchParams({type, sort: filters.sort, size: String(size)});
  if (filters.category) listParams.set('category', filters.category);
  if (filters.keyword) listParams.set('keyword', filters.keyword);
  if (filters.minPrice) listParams.set('minPrice', filters.minPrice);
  if (filters.maxPrice) listParams.set('maxPrice', filters.maxPrice);
  if (filters.cursor) listParams.set('cursor', filters.cursor);
  // 直跳页码只在没有游标时生效：有游标就说明是顺序翻页，页码只是展示
  else if (filters.page > 1) listParams.set('page', String(filters.page));
  const facetParams = new URLSearchParams({type});
  if (filters.keyword) facetParams.set('keyword', filters.keyword);
  if (filters.minPrice) facetParams.set('minPrice', filters.minPrice);
  if (filters.maxPrice) facetParams.set('maxPrice', filters.maxPrice);

  let page;
  let facetRows;
  try {
    // 分类计数与列表并行取：计数不再靠「再拉一次全量自己数」，
    // 那个做法在分页之后会把「当前页」误当成「全部」
    [page, facetRows] = await Promise.all([
      api('/api/trade/hall?' + listParams, {signal: ctx.signal}),
      api('/api/trade/posts/facets?' + facetParams, {signal: ctx.signal}),
    ]);
  } catch (error) {
    // 游标失效不是致命错误：回到第一页比让用户盯着「加载中」好
    if (errorText(error).includes('排序已更新')) {
      toast('排序有更新，已回到第一页');
      location.hash = hallHref(section, filters, {cursor: '', page: 1});
      return;
    }
    throw error;
  }
  const items = Array.isArray(page?.items) ? page.items : [];
  const rows = Array.isArray(facetRows) ? facetRows : [];
  const providerMap = page?.providers || {};
  const slotMap = page?.nextSlots || {};
  // 后端把这两个 map 的键序列化成字符串，取的时候统一转成 String，
  // 免得「有的卡片有徽标、有的没有」这种只在部分 id 上出现的怪现象
  const metaOf = post => ({provider: providerMap[String(post.publisherId)], nextSlot: slotMap[String(post.id)]});
  const counts = new Map(rows.map(row => [row.category, Number(row.count) || 0]));
  const visibleTotal = rows.reduce((sum, row) => sum + (Number(row.count) || 0), 0);
  const matched = filters.category ? (counts.get(filters.category) || 0) : visibleTotal;
  const options = rows.map(row => row.category).filter(Boolean);
  if (filters.category && !options.includes(filters.category)) options.unshift(filters.category);
  const categories = [['', '全部', visibleTotal], ...options.map(name => [name, name, counts.get(name) || 0])];
  const publishLabel = service ? '发布服务' : '发布悬赏';
  const amountLabel = service ? '价格' : '赏金';
  const nextHref = page?.hasMore
    ? hallHref(section, filters, {cursor: page.nextCursor, page: filters.page + 1}) : '';
  // 总页数只用于「第几页 / 共几页」的展示：真正的翻页靠 cursor，
  // 这里用可见条数换算，避免为了一句文案再发一次 count 请求
  const pages = Math.max(filters.page + (page?.hasMore ? 1 : 0), Math.ceil(matched / size), 1);
  // 页码直跳链接不带 cursor：后端看到空游标就按页码 offset 定位，
  // 顺序翻页（下一页）仍然走 cursor，保持快照语义
  const pageLink = target => hallHref(section, filters, {cursor: '', page: target});
  if (!await ctx.show(`
    <section class="market-page">
      <div class="market-banner page-head">
        <div>
          <h1>交易广场</h1>
          <p>${service
            ? '校内认证服务者的长期技能，按档期预约，可复购。'
            : '同学发布的待接单悬赏，赏金已在平台托管，一次性完成。'}</p>
        </div>
        ${link(publishRoute(type), icon('plus', 18) + publishLabel, 'button')}
      </div>
      ${marketSegment(type)}
      <section class="market-filters" aria-labelledby="market-heading">
        <div class="market-filter-head">
          <h2 id="market-heading">${service ? '在售服务' : '待接单'} <span>${matched} 条</span></h2>
          <details class="market-sort-menu">
            <summary>排序：${filters.sort === 'time' ? '时间优先' : '信用优先'}${icon('chevron', 13)}</summary>
            <div class="market-sort-options" role="menu">
              ${[['rank', '信用优先'], ['time', '时间优先']].map(([key, label]) =>
                `<a role="menuitem" href="${esc(hallHref(section, filters, {sort: key, cursor: '', page: 1}))}" ${
                  key === filters.sort ? 'aria-current="page"' : ''}>${label}</a>`).join('')}
            </div>
          </details>
          <form class="market-search" role="search" aria-label="${service ? '搜索服务' : '搜索悬赏'}">
            <label class="market-visually-hidden" for="market-query">搜索标题</label>
            <input id="market-query" name="keyword" type="search" maxlength="80" placeholder="搜索标题" value="${esc(filters.keyword)}">
            <button class="market-search-submit" type="submit" aria-label="搜索">${icon('search', 18)}</button>
          </form>
        </div>
        <nav class="market-tabs" aria-label="按分类筛选">
          ${categories.map(([key, label, count]) => `<a href="${esc(hallHref(section, filters, {category: key, cursor: '', page: 1}))}" ${key === filters.category ? 'aria-current="page"' : ''}>${esc(label)}<small>${count}</small></a>`).join('')}
          ${filters.keyword ? `<a href="${esc(hallHref(section, filters, {keyword: '', cursor: '', page: 1}))}" class="market-clear">清除关键词 ${icon('close', 14)}</a>` : ''}
        </nav>
        <form class="market-price-filter" role="search" aria-label="按${amountLabel}区间筛选">
          <span class="market-filter-label">${amountLabel}</span>
          <label><span class="market-visually-hidden">最低${amountLabel}</span><input name="minPrice" type="number" inputmode="decimal" min="0" step="0.01" placeholder="最低" value="${esc(filters.minPrice)}"></label>
          <span aria-hidden="true" class="market-price-dash">—</span>
          <label><span class="market-visually-hidden">最高${amountLabel}</span><input name="maxPrice" type="number" inputmode="decimal" min="0" step="0.01" placeholder="最高" value="${esc(filters.maxPrice)}"></label>
          <button class="button secondary" type="submit">筛选</button>
          ${filters.minPrice || filters.maxPrice
            ? `<a class="market-clear" href="${esc(hallHref(section, filters, {minPrice: '', maxPrice: '', cursor: '', page: 1}))}">清除金额 ${icon('close', 14)}</a>` : ''}
          ${service ? '' : `<a class="market-subscribe" href="${esc(subscriptionHref(filters))}">${icon('bell', 15)}订阅这类新单</a>`}
        </form>
        ${items.length
          ? `<div class="market-results ${service ? 'market-services' : ''}" data-results>${items.map(post => listingCard(post, metaOf(post))).join('')}</div>
            <nav class="market-pager" aria-label="翻页">
              ${filters.page > 1
                ? `<a class="button secondary" href="${esc(pageLink(filters.page - 1))}" rel="prev">上一页</a>`
                : '<span class="button secondary is-disabled" aria-disabled="true">上一页</span>'}
              <span class="market-pager-nums">${pagerNumbers(filters.page, pages).map(item => item === null
                ? '<span class="market-pager-gap" aria-hidden="true">…</span>'
                : item === filters.page
                  ? `<span class="market-pager-num is-current" aria-current="page">${item}</span>`
                  : `<a class="market-pager-num" href="${esc(pageLink(item))}">${item}</a>`).join('')}</span>
              ${nextHref
                ? `<a class="button secondary" href="${esc(nextHref)}" rel="next">下一页</a>`
                : '<span class="button secondary is-disabled" aria-disabled="true">下一页</span>'}
              <span class="market-pager-page">第 ${filters.page} / ${pages} 页 · 共 ${matched} 条</span>
              ${pages > 7
                ? `<form class="market-pager-jump"><label for="market-jump-page">跳至</label><input id="market-jump-page" name="page" type="number" min="1" max="${pages}" value="${filters.page}"><span>页</span></form>`
                : ''}
            </nav>
            <div class="market-cta">
              <div><strong>${service ? '也想把技能挂出去？' : '没找到合适的？'}</strong>
                <span>${service ? '通过服务者认证后，长期挂牌、按档期接单。' : '把需求说清楚，等有空的同学来接。'}</span></div>
              ${link(publishRoute(type), publishLabel, 'button secondary')}
            </div>`
          : `<div class="empty">${filters.keyword || filters.category || filters.minPrice || filters.maxPrice
              ? '暂无符合条件的内容。' : service ? '暂时没有上架的服务。' : '暂时没有待接单的悬赏。'}
            ${filters.keyword || filters.category || filters.minPrice || filters.maxPrice
              ? link(section, '查看全部', 'button secondary') : link(publishRoute(type), publishLabel, 'button secondary')}</div>`}
      </section>
    </section>`)) return;
  // 列表只带 publisherId，补一次发布者昵称，让「谁在发」可见。
  // 服务卡显示的是店名，已经有店名的卡片不必再为昵称发一轮请求
  patchUserNames(ctx, service
    ? items.filter(post => !String(providerMap[String(post.publisherId)]?.shopName || '').trim())
      .map(post => post.publisherId)
    : items.map(post => post.publisherId));
  ctx.main.querySelector('.market-search').addEventListener('submit', event => {
    event.preventDefault();
    const next = new FormData(event.currentTarget).get('keyword').trim();
    location.hash = hallHref(section, filters, {keyword: next, cursor: '', page: 1});
  });
  ctx.main.querySelector('.market-price-filter').addEventListener('submit', event => {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const min = String(data.get('minPrice') || '').trim();
    const max = String(data.get('maxPrice') || '').trim();
    if (!validAmount(min) || !validAmount(max)) {
      toast('赏金请填写不小于 0 的数字');
      return;
    }
    if (min && max && Number(min) > Number(max)) {
      toast('最低赏金不能高于最高赏金');
      return;
    }
    location.hash = hallHref(section, filters, {minPrice: min, maxPrice: max, cursor: '', page: 1});
  });
  // 页码跳转：直跳走 offset，输入越界交给 min/max 与后端的空页兜底
  ctx.main.querySelector('.market-pager-jump')?.addEventListener('submit', event => {
    event.preventDefault();
    const value = Number(new FormData(event.currentTarget).get('page'));
    if (!Number.isInteger(value) || value < 1 || value > pages || value === filters.page) return;
    location.hash = pageLink(value);
  });
}

function tradePostDetails(post) {
  const gallery = images(post);
  return `<article class="panel market-detail-card">
    <div class="market-post-caption">
      <span class="market-card-icon">${marketIcon(post.category, post.type === 'SERVICE' ? 'spark' : 'ticket')}</span>
      <div><p class="market-card-meta">${typeName(post.type)} · ${esc(post.category)}</p><h2>${esc(post.title)}</h2></div>
    </div>
    <p class="market-description">${esc(post.description)}</p>
    ${gallery.length ? `<div class="market-gallery" data-count="${gallery.length}">${gallery.map(url => `<a href="${esc(url)}" target="_blank" rel="noopener noreferrer">${postImage(url, post.title, 'market-detail-image')}</a>`).join('')}</div>` : ''}
    <div class="market-post-facts">
      <span>${icon('users', 17)}发布者 <span data-user-name="${esc(post.publisherId)}">同学</span></span>
      <span>${icon('calendar', 17)}发布于 ${esc(dateTime(post.createdAt))}</span>
      ${post.type !== 'SERVICE' && post.address ? `<span>${icon('pin', 17)}交接地址 ${esc(post.address)}</span>` : ''}
      ${post.deadline ? `<span>${icon('clock', 17)}接单截止 ${esc(deadlineLabel(post.deadline))}</span>` : ''}
    </div>
  </article>`;
}

function bindActionButtons(root, actions) {
  for (const button of root.querySelectorAll('[data-market-action]')) {
    const action = actions[button.dataset.marketAction];
    button.addEventListener('click', action);
  }
}

function actionButton(action, label, style = 'secondary') {
  return `<button class="button ${style}" type="button" data-market-action="${action}">${label}</button>`;
}

function actionDialog(ctx, options) {
  const dialog = document.createElement('dialog');
  dialog.className = 'market-dialog';
  dialog.setAttribute('aria-labelledby', 'market-dialog-title');
  dialog.innerHTML = `<form class="stack">
    <h2 id="market-dialog-title">${esc(options.title)}</h2>
    ${options.note ? `<p class="muted">${esc(options.note)}</p>` : ''}
    ${options.deadline ? '<label class="field"><span>新的接单截止时间（北京时间）</span><input name="deadline" type="datetime-local" required aria-describedby="market-dialog-error"></label>' :
      options.field ? `<label class="field"><span>${esc(options.field)}</span><textarea name="content" required maxlength="500" rows="4" aria-describedby="market-dialog-error"></textarea></label>` : ''}
    <p class="form-error" id="market-dialog-error" role="alert" hidden></p>
    <div class="market-actions">
      <button class="button secondary" type="button" data-close>返回</button>
      <button class="button" type="submit">${esc(options.submit || '确认')}</button>
    </div>
  </form>`;
  ctx.main.append(dialog);
  const form = dialog.querySelector('form');
  const submit = form.querySelector('[type="submit"]');
  const back = form.querySelector('[data-close]');
  const error = form.querySelector('[role="alert"]');
  let needsRefresh = false;
  back.addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => {
    dialog.remove();
    if (needsRefresh && !ctx.signal.aborted) ctx.refresh();
  }, {once: true});
  dialog.addEventListener('cancel', event => {
    if (back.disabled) event.preventDefault();
  });
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (submit.disabled) return;
    const field = form.elements.deadline ?? form.elements.content;
    const value = field?.value.trim();
    field?.removeAttribute('aria-invalid');
    if (field && (!value || (options.deadline && !(deadlineTime(value) > Date.now())))) {
      error.textContent = options.deadline ? '新的接单截止时间必须晚于当前时间。' : '请填写内容。';
      error.hidden = false;
      field.setAttribute('aria-invalid', 'true');
      field.focus();
      return;
    }
    error.hidden = true;
    submit.disabled = true;
    back.disabled = true;
    let result;
    try {
      result = await options.save(value);
    } catch (failure) {
      needsRefresh = failure.status === 409 || /订单状态不允许|不可下单|已下架|已关闭|不存在|不在处理中|接单已截止|已(?:过|超过)接单截止/.test(failure.message);
      error.textContent = errorText(failure);
      error.hidden = false;
      if (needsRefresh) {
        back.textContent = '返回并刷新';
      }
      return;
    } finally {
      submit.disabled = needsRefresh;
      back.disabled = false;
      if (needsRefresh) back.focus();
    }
    if (ctx.signal.aborted || !ctx.main.contains(dialog)) return;
    dialog.close();
    toast(options.success);
    options.done(result);
  });
  dialog.showModal();
}

/*
 * 退款/售后/争议的「原因树」集中在 refund-reasons.js。
 *
 * 原来这里有一份 CLAIM_REASONS、dispute.js 里又有一份 reasonNames，
 * 三处文案各改各的；而「损害程度」那五档是跨场景的抽象刻度，
 * 用户既没有稳定参照系，选的档位又会直接决定退款比例。
 * 现在用户只答：发生了什么（主因 + 子原因）→ 影响到什么（影响范围）→ 想怎么解决（诉求）。
 * 档位由后端 ClaimImpactResolver 派生，前端不复制映射表。
 */

/**
 * 申请退款 / 售后：买家不满意的第一站。
 *
 * <p>不是「发起争议」——提交之后并没有立案，只是把要求摆到桌面上：
 * 接单者 24 小时内同意（当场退款）或拒绝（买家才可以申请平台介入）。
 * 之前这里的按钮直接开小法庭，等于让十几个陌生人替两个人谈退款，代价太大。
 */
function refundClaimDialog(ctx, order, options = {}) {
  const afterSale = options.afterSale === true;
  const refundable = refundableOf(order, options.refundable);
  const tree = filterReasonTree(order, {afterSale});
  const dialog = document.createElement('dialog');
  dialog.className = 'market-dialog';
  dialog.setAttribute('aria-labelledby', 'market-claim-title');
  dialog.innerHTML = `<form class="stack refund-form">
    <h2 id="market-claim-title">${afterSale ? '申请售后' : '申请退款'}</h2>
    <p class="muted">${afterSale
      ? '订单已完成，退款将从接单者余额扣回。先和他协商，24 小时内不答复系统会自动退款。'
      : '提交后订单进入退款协商，接单者 24 小时内答复：同意则当场退款；超时未答复，系统同样按申请金额自动退款给你。'}</p>
    <fieldset class="refund-step">
      <legend><span class="refund-step-no">1</span>发生了什么</legend>
      <label class="field"><span>哪一类问题</span>
        <select name="reasonCode">${tree.map(item =>
          `<option value="${esc(item.code)}">${esc(item.label)}</option>`).join('')}</select>
      </label>
      <label class="field"><span>具体是哪种情况</span>
        <select name="subReasonCode"></select>
      </label>
    </fieldset>
    <fieldset class="refund-step">
      <legend><span class="refund-step-no">2</span>影响到什么</legend>
      <label class="field"><span>影响范围</span>
        <select name="impactScope"></select>
      </label>
      <small class="muted" data-impact-hint></small>
    </fieldset>
    <fieldset class="refund-step">
      <legend><span class="refund-step-no">3</span>你想怎么解决</legend>
      <div class="refund-remedies">${REMEDIES.map((item, index) => `
        <label class="refund-remedy"><input type="radio" name="remedyType" value="${esc(item.code)}"
          ${index === 0 ? 'checked' : ''}>
          <span><strong>${esc(item.label)}</strong><small>${esc(item.hint)}</small></span></label>`).join('')}
      </div>
      <label class="field"><span>希望退回的金额（元）</span>
        <span class="affix-input"><b class="affix" aria-hidden="true">¥</b><input name="amount" type="number"
          min="0.01" max="${esc(String(refundable))}" step="0.01" inputmode="decimal" required
          value="${esc(moneyText(refundable))}"></span>
        <small class="muted" data-amount-hint>最多可退 ${esc(money(refundable))}${afterSale ? '（已扣除此前的退款）' : ''}；部分退款金额可协商。</small>
      </label>
    </fieldset>
    <label class="field"><span>事实说明</span>
      <textarea name="reason" required maxlength="500" rows="4" placeholder="发生了什么、你希望怎么解决（至少 5 个字）" aria-describedby="market-claim-error"></textarea>
    </label>
    <p class="form-error" id="market-claim-error" role="alert" hidden></p>
    <div class="market-actions">
      <button class="button secondary" type="button" data-close>返回</button>
      <button class="button" type="submit">提交给接单者</button>
    </div>
  </form>`;
  ctx.main.append(dialog);
  const form = dialog.querySelector('form');
  const submit = form.querySelector('[type="submit"]');
  const back = form.querySelector('[data-close]');
  const error = form.querySelector('[role="alert"]');
  const reasonSelect = form.elements.reasonCode;
  const subSelect = form.elements.subReasonCode;
  const impactSelect = form.elements.impactScope;
  const amountInput = form.elements.amount;
  const impactHint = form.querySelector('[data-impact-hint]');
  const amountHint = form.querySelector('[data-amount-hint]');
  const fail = message => {
    error.textContent = message;
    error.hidden = false;
  };

  const fill = (select, items, selected) => {
    select.innerHTML = items.map(item =>
      `<option value="${esc(item.code)}"${item.code === selected ? ' selected' : ''}>${esc(item.label)}</option>`).join('');
  };

  /** 诉求切换：全额时金额锁死在可退上限，避免「选了全额却填了 1 块」被服务端覆盖 */
  const remedyValue = () => form.querySelector('[name="remedyType"]:checked')?.value || 'FULL_REFUND';
  const syncAmount = () => {
    const value = remedyValue();
    if (value === 'FULL_REFUND') {
      amountInput.value = moneyText(refundable);
      amountInput.readOnly = true;
      amountHint.textContent = `全额退款将退回 ${money(refundable)}${afterSale ? '（已扣除此前的退款）' : ''}；提交后订单进入协商。`;
      return;
    }
    amountInput.readOnly = false;
    const typed = Number(amountInput.value);
    if (!(typed > 0) || typed >= refundable) {
      amountInput.value = moneyText(suggestAmount(order, {remedyType: 'PARTIAL_REFUND', refundable}));
    }
    amountHint.textContent = `最多可退 ${money(refundable)}；金额可修改，最终以协商或裁决为准。`;
  };

  const syncImpact = () => {
    const sub = subSelect.value;
    const options = impactsFor(sub);
    const previous = impactSelect.value;
    fill(impactSelect, options.map(item => ({code: item.code, label: item.label})), previous);
    if (!options.some(item => item.code === impactSelect.value)) {
      impactSelect.value = defaultImpactFor(sub);
    }
    const current = impactSelect.value;
    const base = options.find(item => item.code === current);
    impactHint.textContent = sub === 'OTHER'
      ? '选「其他情况」可以协商，但暂不支持申请平台介入，建议尽量选择具体原因。'
      : base?.hint || impactLabel(current);
  };

  const syncSub = (keepSub) => {
    const reason = reasonSelect.value;
    const subs = subReasonsFor(reason, {afterSale});
    fill(subSelect, subs, keepSub ? subSelect.value : null);
    // 过滤后可能一个不剩（理论上不会），兜底保持空而不是抛出
    syncImpact();
  };

  fill(reasonSelect, tree.map(item => ({code: item.code, label: item.label})), null);
  syncSub(false);
  syncAmount();
  reasonSelect.addEventListener('change', () => syncSub(false));
  subSelect.addEventListener('change', syncImpact);
  impactSelect.addEventListener('change', syncImpact);
  form.querySelectorAll('[name="remedyType"]').forEach(input =>
    input.addEventListener('change', syncAmount));

  back.addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => dialog.remove(), {once: true});
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (submit.disabled) return;
    const reason = form.elements.reason.value.trim();
    if (reason.length < 5) return fail('请把遇到的问题说清楚，至少 5 个字。');
    if (!subSelect.value) return fail('请选择具体是哪种情况。');
    if (!impactSelect.value) return fail('请选择影响范围。');
    const remedy = remedyValue();
    const amount = remedy === 'FULL_REFUND' ? refundable : Number(amountInput.value);
    if (!(amount > 0)) return fail('退款金额必须大于 0。');
    if (amount > refundable) return fail(`退款金额不能超过可退的 ${money(refundable)}。`);
    error.hidden = true;
    submit.disabled = true;
    back.disabled = true;
    try {
      await api('/api/trade/orders/' + encodeURIComponent(order.id) + '/refund-claims', {
        method: 'POST',
        body: {
          scope: afterSale ? 'AFTER_SALE' : 'ONGOING',
          reasonCode: reasonSelect.value,
          subReasonCode: subSelect.value,
          impactScope: impactSelect.value,
          remedyType: remedy,
          amount,
          reason,
        },
      });
    } catch (failure) {
      submit.disabled = false;
      back.disabled = false;
      return fail(errorText(failure));
    }
    dialog.close();
    toast('已提交，等待接单者答复（24 小时内）');
    ctx.refresh();
  });
  dialog.showModal();
}

/** 金额输入框的初值：去掉千分位与货币符号，只留两位小数 */
function moneyText(value) {
  return Number(value || 0).toFixed(2);
}

/**
 * 卖家发起争议 / 申诉自动退款。
 *
 * <p>卖家没有「申请退款」这个动作，他的诉求只能在平台上说。两个入口共用一个表单：
 * 争议针对还在进行的交易（托管未动），申诉针对已经退出去的钱（向买家追回）。
 */
function disputeDialog(ctx, order, options = {}) {
  const reclaim = options.caseType === 'RECLAIM';
  // 争议入口只对接单者开放：所以「买家未到场」「恶意申诉」这两条会出现，买家的那两条不会
  const tree = filterReasonTree(order, {sellerDispute: true});
  const dialog = document.createElement('dialog');
  dialog.className = 'market-dialog';
  dialog.setAttribute('aria-labelledby', 'market-dispute-title');
  dialog.innerHTML = `<form class="stack refund-form">
    <h2 id="market-dispute-title">${reclaim ? '申诉自动退款' : '发起争议'}</h2>
    <p class="muted">${reclaim
      ? '系统超时自动退的款，如果你已按约定交付、或退款不成立，可以在 7 天内申请复核。判成立的追回款从买家余额划回；余额不足的部分挂成欠款继续追偿。'
      : '争议期间订单操作暂停、托管款继续冻结。双方各有 24 小时举证，之后进入校园小法庭或管理员复核。'}</p>
    <fieldset class="refund-step">
      <legend><span class="refund-step-no">1</span>发生了什么</legend>
      <label class="field"><span>哪一类问题</span>
        <select name="reasonCode">${tree.map(item =>
          `<option value="${esc(item.code)}">${esc(item.label)}</option>`).join('')}</select>
      </label>
      <label class="field"><span>具体是哪种情况</span>
        <select name="subReasonCode"></select>
      </label>
    </fieldset>
    <fieldset class="refund-step">
      <legend><span class="refund-step-no">2</span>影响到什么</legend>
      <label class="field"><span>影响范围</span>
        <select name="impactScope"></select>
      </label>
      <small class="muted" data-impact-hint></small>
    </fieldset>
    <label class="field"><span>事实说明</span>
      <textarea name="reason" required maxlength="500" rows="4" placeholder="发生了什么、你希望平台怎么处理" aria-describedby="market-dispute-error"></textarea>
    </label>
    <p class="form-error" id="market-dispute-error" role="alert" hidden></p>
    <div class="market-actions">
      <button class="button secondary" type="button" data-close>返回</button>
      <button class="button" type="submit">提交争议</button>
    </div>
  </form>`;
  ctx.main.append(dialog);
  const form = dialog.querySelector('form');
  const submit = form.querySelector('[type="submit"]');
  const back = form.querySelector('[data-close]');
  const error = form.querySelector('[role="alert"]');
  const reasonSelect = form.elements.reasonCode;
  const subSelect = form.elements.subReasonCode;
  const impactSelect = form.elements.impactScope;
  const impactHint = form.querySelector('[data-impact-hint]');

  const fill = (select, items, selected) => {
    select.innerHTML = items.map(item =>
      `<option value="${esc(item.code)}"${item.code === selected ? ' selected' : ''}>${esc(item.label)}</option>`).join('');
  };
  const syncImpact = () => {
    const sub = subSelect.value;
    const options = impactsFor(sub);
    fill(impactSelect, options.map(item => ({code: item.code, label: item.label})), impactSelect.value);
    if (!options.some(item => item.code === impactSelect.value)) {
      impactSelect.value = defaultImpactFor(sub);
    }
    impactHint.textContent = sub === 'OTHER'
      ? '「其他问题」暂不支持提交小法庭，请尽量选择具体原因，或先与对方协商。'
      : options.find(item => item.code === impactSelect.value)?.hint || '';
  };
  const syncSub = () => {
    fill(subSelect, subReasonsFor(reasonSelect.value, {sellerDispute: true}), null);
    syncImpact();
  };

  syncSub();
  reasonSelect.addEventListener('change', syncSub);
  subSelect.addEventListener('change', syncImpact);
  impactSelect.addEventListener('change', syncImpact);

  back.addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => dialog.remove(), {once: true});
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (submit.disabled) return;
    const reason = form.elements.reason.value.trim();
    if (reason.length < 5) {
      error.textContent = '请把事实说清楚，至少 5 个字。';
      error.hidden = false;
      return;
    }
    if (!subSelect.value) {
      error.textContent = '请选择具体是哪种情况。';
      error.hidden = false;
      return;
    }
    error.hidden = true;
    submit.disabled = true;
    back.disabled = true;
    let created;
    try {
      created = await api('/api/trade/orders/' + encodeURIComponent(order.id) + '/dispute', {
        method: 'POST',
        body: {
          caseType: reclaim ? 'RECLAIM' : 'APPEAL',
          reasonCode: reasonSelect.value,
          subReasonCode: subSelect.value,
          impactScope: impactSelect.value,
          reason,
        },
      });
    } catch (failure) {
      submit.disabled = false;
      back.disabled = false;
      error.textContent = errorText(failure);
      error.hidden = false;
      return;
    }
    dialog.close();
    toast(reclaim ? '申诉已提交，请在 24 小时内补充交付证据' : '争议已提交，请在 24 小时内补充证据');
    ctx.go('case', created.id);
  });
  dialog.showModal();
}

/**
 * 协商卡片：订单页第一屏要说清楚「现在在谈什么、轮到谁」。
 *
 * <p>不显示倒计时秒数而显示截止时刻：协商不是抢购，用户关心的是「什么时候还没答复」。
 */
function refundClaimPanel(claim, order, userId) {
  if (!claim) return '';
  const buyer = Number(userId) === Number(order.buyerId);
  const amount = money(claim.amount);
  // 三种结局里，自动退款与协商一致同为「钱回来了」，视觉上归成一类
  const settled = ['AGREED', 'AUTO_REFUNDED'].includes(claim.status);
  const tone = claim.status === 'PENDING' ? 'is-open' : settled ? 'is-resolved' : '';
  const refundedAmount = Number(claim.refundedAmount || 0);
  const shortfall = refundedAmount < Number(claim.amount);
  const result = settled
    ? `<p class="market-claim-result">${claim.status === 'AUTO_REFUNDED' ? '超时未答复，已自动退回' : '已退回'}
      ${esc(money(claim.refundedAmount || claim.amount))}${
      shortfall ? '（接单者余额不足，差额由平台继续追偿）' : ''}</p>`
    : '';
  return `<div class="market-appeal market-claim ${tone}">
    <h3>退款协商 · ${esc(claimStatuses[claim.status] || claim.status)}</h3>
    <p class="market-claim-line"><strong>${esc(amount)}</strong>
      <span>${esc(claim.scope === 'AFTER_SALE' ? '售后' : '进行中退款')}</span></p>
    <p class="market-claim-facts">${esc(claimFactsText(claim))}</p>
    <p class="market-description">${esc(claim.reason)}</p>
    ${claim.sellerReply ? `<p class="market-claim-reply">接单者答复：${esc(claim.sellerReply)}</p>` : ''}
    ${claim.status === 'PENDING'
      ? `<small>${buyer
        ? `等待接单者答复，${esc(dateTime(claim.respondDeadline))} 前未答复将自动退款`
        : `请在 ${esc(dateTime(claim.respondDeadline))} 前答复，超时系统将自动退款给买家`}</small>`
      : claim.status === 'REJECTED'
        ? `<small>${buyer ? '协商未成，可以申请平台介入' : '已答复，等待买家决定是否申请平台介入'}</small>`
        : claim.closedAt ? `<small>结束于 ${esc(dateTime(claim.closedAt))}</small>` : ''}
    ${result}
  </div>`;
}

function tradeConfirmation(ctx, options) {
  return () => actionDialog(ctx, options);
}

function deliveryPanel(delivery) {
  if (!delivery) return '';
  const imageList = (delivery.images || '').split(',').map(imageUrl).filter(Boolean);
  const fileList = (delivery.files || '').split(',').filter(url => url.startsWith('/uploads/'));
  const gallery = imageList.map((url, index) =>
    `<a href="${esc(url)}" target="_blank" rel="noopener noreferrer">${postImage(url, `交付凭证图 ${index + 1}`, 'market-detail-image')}</a>`).join('');
  return `<section class="panel market-detail-card market-delivery">
    <h2>交付凭证</h2>
    <dl class="market-summary-facts">
      <div><dt>提交时间</dt><dd>${esc(dateTime(delivery.createdAt))}</dd></div>
      <div><dt>凭证摘要</dt><dd>${delivery.digestShort
        ? `<code>${esc(delivery.digestShort)}…</code>`
        : '<span class="muted">无摘要</span>'}</dd></div>
    </dl>
    <dl><dt><strong>交付说明</strong></dt><dd class="market-description">${esc(delivery.note)}</dd></dl>
    ${gallery ? `<div class="market-gallery" data-count="${imageList.length}">${gallery}</div>` : ''}
    ${fileList.length ? `<p class="muted">附件：${fileList.map(url =>
      `<a href="${esc(url)}" target="_blank" rel="noopener">${esc(url.split('/').pop())}</a>`).join(' · ')}</p>` : ''}
  </section>`;
}

/** 交付表单：说明必填 + 至少一个附件；附件在提交时才上传，图片先用本地预览 */
function deliverDialog(ctx, order) {
  const dialog = document.createElement('dialog');
  dialog.className = 'market-dialog';
  dialog.setAttribute('aria-labelledby', 'market-deliver-title');
  dialog.innerHTML = `<form class="stack">
    <h2 id="market-deliver-title">提交交付凭证</h2>
    <p class="muted">凭证是这笔交易的证据。发生纠纷时，仲裁只认这里提交的材料和时间。</p>
    <label class="field"><span>交付说明</span>
      <textarea name="note" required maxlength="500" rows="4" placeholder="做了什么、交付了什么、和约定的差异" aria-describedby="market-deliver-error"></textarea>
    </label>
    <label class="field"><span>附件</span>
      <input name="attachments" type="file" multiple accept=".jpg,.jpeg,.png,.gif,.webp,.pdf,.doc,.docx,.xls,.xlsx,.ppt,.pptx,.txt,.md,.csv,.zip,.rar,.7z" aria-describedby="market-attachment-help">
    </label>
    <p id="market-attachment-help" class="muted">支持图片、PDF、Office 文档与压缩包，每个不超过 5 MB，最多 9 个。</p>
    <ul class="dispute-uploads" data-uploads hidden></ul>
    <p class="form-error" id="market-deliver-error" role="alert" hidden></p>
    <div class="market-actions">
      <button class="button secondary" type="button" data-close>返回</button>
      <button class="button" type="submit">提交并通知买家</button>
    </div>
  </form>`;
  ctx.main.append(dialog);
  const form = dialog.querySelector('form');
  const submit = form.querySelector('[type="submit"]');
  const back = form.querySelector('[data-close]');
  const error = form.querySelector('[role="alert"]');
  const input = form.elements.attachments;
  const uploadList = form.querySelector('[data-uploads]');
  const attachments = [];
  const MAX_ATTACHMENTS = 9;
  const ALLOWED = /\.(jpe?g|png|gif|webp|pdf|docx?|xlsx?|pptx?|txt|md|csv|zip|rar|7z)$/i;
  const isImage = name => /\.(jpe?g|png|gif|webp)$/i.test(name);
  let saved = false;
  const fail = message => {
    error.textContent = message;
    error.hidden = false;
  };
  const render = () => {
    uploadList.hidden = !attachments.length;
    uploadList.innerHTML = attachments.map((item, index) => `
      <li>${isImage(item.name)
        ? `<img class="dispute-upload-thumb" src="${esc(item.preview)}" alt="">`
        : ''}<span>${esc(item.name)}</span>
        <button type="button" class="quiet" data-remove="${index}">移除</button></li>`).join('');
    uploadList.querySelectorAll('[data-remove]').forEach(button => {
      button.addEventListener('click', () => {
        const [item] = attachments.splice(Number(button.dataset.remove), 1);
        if (item?.preview) URL.revokeObjectURL(item.preview);
        render();
      });
    });
  };
  const releaseAll = () => {
    for (const item of attachments) {
      if (item.preview) URL.revokeObjectURL(item.preview);
    }
  };
  input.addEventListener('change', () => {
    error.hidden = true;
    for (const file of Array.from(input.files || [])) {
      if (attachments.length >= MAX_ATTACHMENTS) {
        fail(`附件最多 ${MAX_ATTACHMENTS} 个。`);
        break;
      }
      if (!file.size || file.size > 5 * 1024 * 1024) {
        fail(`${file.name} 超过 5 MB，无法上传。`);
        continue;
      }
      if (!ALLOWED.test(file.name)) {
        fail(`${file.name} 的格式不支持。`);
        continue;
      }
      attachments.push({
        file,
        name: file.name,
        preview: isImage(file.name) ? URL.createObjectURL(file) : '',
        url: '',
      });
    }
    input.value = '';
    render();
  });
  back.addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => {
    releaseAll();
    dialog.remove();
    if (saved && !ctx.signal.aborted) ctx.refresh();
  }, {once: true});
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (submit.disabled) return;
    const note = form.elements.note.value.trim();
    if (!note) return fail('交付说明不能为空。');
    if (!attachments.length) return fail('至少上传 1 个附件作为凭证。');
    error.hidden = true;
    submit.disabled = true;
    back.disabled = true;
    submit.textContent = '上传中…';
    const restore = () => {
      submit.disabled = false;
      back.disabled = false;
      submit.textContent = '提交并通知买家';
    };
    try {
      for (const item of attachments) {
        if (ctx.signal.aborted) return;
        if (!item.url) item.url = await uploadFile(item.file, ctx.signal);
      }
      await api('/api/trade/orders/' + encodeURIComponent(order.id) + '/deliver', {
        method: 'POST',
        body: {note, attachments: attachments.map(item => item.url)},
      });
    } catch (failure) {
      restore();
      return fail(errorText(failure));
    }
    saved = true;
    dialog.close();
    toast('交付凭证已提交');
  });
  dialog.showModal();
}

const REVIEW_TAGS = ['准时', '专业', '好沟通', '物超所值', '认真负责'];
const REVIEW_STARS = ['很差', '较差', '一般', '满意', '非常满意'];

/** 星级：用 radio 而不是自定义控件，键盘与读屏都能正常操作 */
function starField(name, legend) {
  return `<fieldset class="field market-stars"><legend>${legend}</legend>${
    REVIEW_STARS.map((label, index) => `<label class="market-star-option">
      <input type="radio" name="${name}" value="${index + 1}" required>
      <span aria-hidden="true">${'★'.repeat(index + 1)}${'☆'.repeat(4 - index)}</span>
      <small>${label}</small>
    </label>`).join('')}</fieldset>`;
}

function subScoreSelect(name, label) {
  return `<label class="field"><span>${label}</span>
    <select name="${name}"><option value="">未评</option>${
      REVIEW_STARS.map((text, index) => `<option value="${index + 1}">${index + 1} · ${text}</option>`).join('')
    }</select></label>`;
}

/**
 * 结构化评价表单。
 *
 * <p>子分收在折叠区且「要么全填要么全空」——后端同样拒绝半填，
 * 因为默默按均值补齐会造出一个用户从没打过的分数。
 */
function reviewDialog(ctx, order) {
  const dialog = document.createElement('dialog');
  dialog.className = 'market-dialog';
  dialog.setAttribute('aria-labelledby', 'market-review-title');
  dialog.innerHTML = `<form class="stack">
    <h2 id="market-review-title">评价对方</h2>
    <p class="muted">评价发布后不可修改，7 天内可以追加一次；对方可在 14 天内回复。</p>
    ${starField('score', '综合星级')}
    <details class="field market-sub-scores">
      <summary>细项评分（可选，只给对方自己看改进方向）</summary>
      ${subScoreSelect('scoreQuality', '质量：是否达标')}
      ${subScoreSelect('scoreSpeed', '时效：是否准时')}
      ${subScoreSelect('scoreAttitude', '沟通：服务态度')}
    </details>
    <fieldset class="field market-tag-picker"><legend>标签（最多 5 个）</legend>${
      REVIEW_TAGS.map(tag => `<label><input type="checkbox" name="tags" value="${tag}"> ${tag}</label>`).join('')
    }</fieldset>
    <label class="field"><span>图片（最多 9 张，选中即上传）</span>
      <input type="file" data-review-file accept=".jpg,.jpeg,.png,.gif,.webp" multiple></label>
    <ul class="dispute-uploads" data-uploads hidden></ul>
    <label class="field"><span>补充说明（可留空，纯打星也算一次评价）</span>
      <textarea name="content" rows="3" maxlength="500" placeholder="说说具体好在哪或哪里需要改进"></textarea></label>
    <p class="form-error" role="alert" hidden></p>
    <div class="market-actions">
      <button class="button secondary" type="button" data-close>返回</button>
      <button class="button" type="submit">提交评价</button>
    </div>
  </form>`;
  ctx.main.append(dialog);
  const form = dialog.querySelector('form');
  const submit = form.querySelector('[type="submit"]');
  const back = form.querySelector('[data-close]');
  const error = form.querySelector('[role="alert"]');
  const fileInput = form.querySelector('[data-review-file]');
  const uploadList = form.querySelector('[data-uploads]');
  const images = [];
  let saved = false;
  let busy = false;
  const fail = message => { error.textContent = message; error.hidden = false; };

  const renderUploads = () => {
    uploadList.hidden = !images.length;
    uploadList.innerHTML = images.map((item, index) => `
      <li><img class="dispute-upload-thumb" src="${esc(item.url)}" alt="">
        <span>${esc(item.name)}</span>
        <button type="button" class="quiet" data-remove="${index}">移除</button></li>`).join('');
    uploadList.querySelectorAll('[data-remove]').forEach(button => {
      button.addEventListener('click', () => {
        images.splice(Number(button.dataset.remove), 1);
        renderUploads();
      });
    });
  };

  back.addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => {
    dialog.remove();
    if (saved && !ctx.signal.aborted) ctx.refresh();
  }, {once: true});

  fileInput.addEventListener('change', async () => {
    const files = Array.from(fileInput.files || []);
    fileInput.value = '';
    if (!files.length) return;
    error.hidden = true;
    for (const file of files) {
      if (images.length >= 9) return fail('配图最多 9 张。');
      try {
        images.push({name: file.name, url: await uploadFile(file)});
        renderUploads();
      } catch (failure) {
        return fail(errorText(failure));
      }
    }
  });

  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (busy) return;
    const score = Number(form.elements.score.value || 0);
    if (!score) return fail('请先给出综合星级。');
    const subs = ['scoreQuality', 'scoreSpeed', 'scoreAttitude']
      .map(name => form.elements[name].value);
    const filled = subs.filter(value => value).length;
    if (filled > 0 && filled < subs.length) {
      return fail('细项评分要么全填，要么都不填。');
    }
    const tags = Array.from(form.querySelectorAll('[name="tags"]:checked')).map(item => item.value);
    if (tags.length > 5) return fail('标签最多 5 个。');
    error.hidden = true;
    busy = true;
    submit.disabled = true;
    back.disabled = true;
    try {
      await api('/api/reviews', {method: 'POST', body: {
        orderId: order.id,
        score,
        scoreQuality: filled ? Number(subs[0]) : null,
        scoreSpeed: filled ? Number(subs[1]) : null,
        scoreAttitude: filled ? Number(subs[2]) : null,
        tags,
        images: images.map(item => item.url),
        content: form.elements.content.value.trim(),
      }});
    } catch (failure) {
      busy = false;
      submit.disabled = false;
      back.disabled = false;
      return fail(errorText(failure));
    }
    saved = true;
    dialog.close();
    toast('评价已发布');
  });
  dialog.showModal();
}


/**
 * 店铺卡片：服务详情页的「这个人靠不靠谱」。
 *
 * <p>买家决定要不要买一个陌生同学的服务，靠的不是描述写得多好，而是
 * 「他的店开在哪、开多久、做完多少单、别人怎么评」。这一块把四样摆在一起，
 * 并给一个进店入口——想再看两眼的，不该被逼回大厅重新搜。
 */
function storeCard(provider, post) {
  if (!provider) {
    return `<section class="panel market-detail-card market-store-card is-unverified">
      <h2>服务者</h2>
      <p class="muted">这位同学的服务者认证尚未生效，服务暂时不可预约。</p>
    </section>`;
  }
  const rating = provider.showScore
    ? `<strong>${Number(provider.creditScore).toFixed(2)}</strong><small>口碑分</small>`
    : `<strong>—</strong><small>暂无评分</small>`;
  return `<section class="panel market-detail-card market-store-card">
    <div class="market-store-head">
      <span class="market-store-mark" aria-hidden="true">${icon('layers', 20)}</span>
      <div class="market-store-id">
        <p class="market-store-kicker">${certBadge(provider)} 校内服务者</p>
        <h2>${esc(provider.shopName)}</h2>
        <p class="market-description">${esc(provider.shopIntro || '这位同学还没有写店铺简介。')}</p>
      </div>
      <a class="button secondary" href="${href('store', post.publisherId)}">进入店铺</a>
    </div>
    <dl class="market-store-stats">
      <div>${rating}</div>
      <div><strong>${Number.isFinite(Number(provider.fulfilPoints)) ? Number(provider.fulfilPoints).toFixed(1) : '—'}</strong><small>履约分</small></div>
      <div><strong>${Number(provider.ordersCompleted) || 0}</strong><small>完成单量</small></div>
      <div><strong>${Number(provider.reviewCount) || 0}</strong><small>有效评价</small></div>
    </dl>
  </section>`;
}

/**
 * 档期选择器。
 *
 * <p>默认选中第一条：买家进详情页就是为了买，让他先点一下「选择」再点「购买」，
 * 只是多一次没有信息量的交互。真正需要显式选择的是「要不要换一个时段」。
 */
function slotPicker(slots, options = {}) {
  if (!slots.length) {
    return `<div class="market-slot-empty">
      <strong>暂时没有可约的时段</strong>
      <p class="muted">服务者还没有排档期，或者近期时段都已被约走。可以先用私信问问他什么时候有空。</p>
    </div>`;
  }
  const hourly = options.mode === 'HOURLY_SLOT';
  return `<fieldset class="market-slot-picker">
    <legend>选择时段</legend>
    ${slots.map((slot, index) => `<label class="market-slot-option">
      <input type="radio" name="market-slot" value="${esc(slot.id)}" ${index === 0 ? 'checked' : ''}>
      <span>${esc(slotLabel(slot))}${hourly
        ? ` · ${esc(hoursText(slot))} · 预计 ${esc(money(hourlyAmount(options.unitPrice, slot)))}`
        : ''}</span>
    </label>`).join('')}
  </fieldset>`;
}

/** 档期时长的人话写法：整点不显示小数点，半小时保留一位 */
function hoursText(slot) {
  const hours = slotHours(slot);
  return Number.isInteger(hours) ? `${hours} 小时` : `${hours.toFixed(1)} 小时`;
}

/**
 * 件数选择器。
 *
 * <p>按件计价的整笔金额是乘出来的，买家必须能在不提交的情况下看到合计怎么变。
 * 步进按钮只是省打字，输入框仍然是权威——手输 12 件同样成立，
 * 所以真正的收敛发生在读取时（{@link normalizeItemCount}），而不是打字过程中。
 */
function itemPicker(post) {
  return `<fieldset class="market-item-picker">
    <legend>买几件</legend>
    <div class="market-item-stepper">
      <button type="button" class="market-item-step" data-item-step="-1" aria-label="减少一件">−</button>
      <input name="market-item-count" type="number" min="1" max="${MAX_ITEM_COUNT}" step="1"
        value="1" inputmode="numeric" aria-label="件数">
      <button type="button" class="market-item-step" data-item-step="1" aria-label="增加一件">+</button>
      <span class="market-item-unit">× ${esc(money(post.price))}/件</span>
    </div>
    <p class="market-slot-total" data-item-total></p>
  </fieldset>`;
}

async function tradeDetail(ctx, id) {
  const detail = await api('/api/trade/posts/' + encodeURIComponent(id), {signal: ctx.signal});
  const {post, order} = detail;
  const provider = detail.provider || null;
  const slots = Array.isArray(detail.slots) ? detail.slots : [];
  const userId = Number(ctx.user.id);
  const own = userId === post.publisherId;
  const involved = order && [order.buyerId, order.sellerId].includes(userId);
  const service = post.type === 'SERVICE';
  const mode = billingModeOf(post);
  const slotBased = service && usesSlots(mode);
  // 按件计价不需要档期，但要买家说清买几件：金额是乘出来的，不能只显示单价
  const byItem = service && mode === 'PER_ITEM';
  const purchaseStorageKey = `campus:pending-purchase:${userId}:${post.id}`;
  const recoverPurchase = service && !own && post.status !== 'OPEN' && Boolean(pendingTradeRequest(purchaseStorageKey));
  // 服务能不能买，取决于「在架」与「有可约档期」两件事。没有档期不是下架，
  // 所以按钮换成一行说明，而不是让买家点进去吃一个「请选择时段」的错误。
  // 一口价直购与按件计价没有档期这一层，只要在架就能买。
  const mayBuy = service && !own && post.status === 'OPEN' && (!slotBased || slots.length > 0);
  const soldOut = service && !own && post.status === 'OPEN' && slotBased && slots.length === 0;
  const priceLabel = !service ? '悬赏金额'
    : mode === 'DIRECT' ? '一口价'
      : mode === 'HOURLY_SLOT' ? '每小时单价'
        : mode === 'PER_ITEM' ? '每件单价' : '单次服务价格';
  const expired = order?.status === 'PENDING' && isExpiredBounty(post);
  // 定向帖只有被邀请人能接；其他人连按钮都不该看到
  const invitedToMe = !post.invitedSellerId || Number(post.invitedSellerId) === userId;
  const mayAccept = !service && !own && invitedToMe && order?.status === 'PENDING' && post.status === 'OPEN' && !expired;
  // 悬赏只有「没人接单」时可改；服务在架即可改，已有订单按原价结算
  const editable = own && (service
    ? post.status === 'OPEN'
    : order?.status === 'PENDING' && !order?.sellerId && post.status === 'OPEN');
  if (!await ctx.show(`
    <section class="market-page">
      ${link(listRoute(post.type), '← 返回交易广场', 'market-back')}
      <div class="page-head market-trade-heading"><div><h1>${service ? '服务详情' : '悬赏详情'}</h1><p>${esc(post.title)}</p></div>${badge(expired ? 'EXPIRED' : order?.status || post.status)}</div>
      <div class="market-detail market-trade-detail">
        <aside class="panel market-summary">
          <div>
            <p class="market-card-meta">${priceLabel}</p>
            <strong class="market-price">${esc(money(post.price))}${mode === 'HOURLY_SLOT'
              ? '<span class="market-price-unit">/小时</span>'
              : mode === 'PER_ITEM' ? '<span class="market-price-unit">/件</span>' : ''}</strong>
          </div>
          ${mayBuy && slotBased ? slotPicker(slots, {mode, unitPrice: post.price}) : ''}
          ${mayBuy && byItem ? itemPicker(post) : ''}
          ${mayBuy && mode === 'HOURLY_SLOT' ? '<p class="market-slot-total" data-hourly-total></p>' : ''}
          ${mayBuy ? actionButton('buy', mode === 'DIRECT' ? '立即下单' : byItem ? '按件下单' : '预约并下单', '') : ''}
          ${recoverPurchase ? actionButton('buy', '查询下单结果', '') : ''}
          ${soldOut ? '<p class="market-slot-empty is-inline">暂无可约时段，购买入口已关闭。</p>' : ''}
          ${mayBuy && mode === 'DIRECT' ? `<p class="market-slot-empty is-inline">下单后立即进入进行中，交付期限为下单后 ${esc(String(detail.serviceDueHours ?? 24))} 小时。</p>` : ''}
          ${mayBuy && byItem ? `<p class="market-slot-empty is-inline">按件下单：填清几件，交付期限为下单后 ${esc(String(detail.serviceDueHours ?? 24))} 小时，不需要预约时段。</p>` : ''}
          ${mayAccept ? actionButton('accept', '接下悬赏', '') : ''}
          ${!service && post.invitedSellerId && !invitedToMe ? '<p class="muted">这是一条定向邀请，只有被邀请的同学可以接单。</p>' : ''}
          ${expired && !own ? '<p class="muted">已过接单截止时间，等待发布者处理。</p>' : ''}
          ${involved ? link('order', expired ? '处理悬赏' : '查看关联订单', 'button', order.id) : ''}
          ${own ? `<p class="muted">这是你发布的${service ? '服务' : '悬赏'}。</p>
            ${editable ? `<a class="button secondary" href="${esc(routeHref(publishRoute(post.type)) + '?id=' + encodeURIComponent(post.id))}">编辑${service ? '服务' : '悬赏'}</a>` : ''}
            ${service && slotBased ? link('provider', '管理档期', 'button secondary') : ''}` : link('messages', '联系发布者', 'button secondary', post.publisherId)}
          ${link('reviews', '查看发布者评价', 'button quiet', post.publisherId)}
          ${!own ? actionButton('report', '举报交易帖', 'quiet') : ''}
        </aside>
        <div class="market-detail-body">
          ${service ? storeCard(provider, post) : ''}
          ${tradePostDetails(post)}
        </div>
      </div>
    </section>`)) return;
  ctx.setSection?.('bounties');
  patchUserNames(ctx, [post.publisherId]);
  // 按时长计价的合计金额随所选时段变化：买家不该靠心算才知道要付多少
  const totalNode = ctx.main.querySelector('[data-hourly-total]');
  if (totalNode) {
    const syncTotal = () => {
      const picked = ctx.main.querySelector('input[name="market-slot"]:checked');
      const pickedSlot = slots.find(item => String(item.id) === (picked?.value ?? ''));
      totalNode.textContent = pickedSlot
        ? `合计 ${money(hourlyAmount(post.price, pickedSlot))}（${hoursText(pickedSlot)} × ${money(post.price)}/小时）`
        : '';
    };
    ctx.main.querySelectorAll('input[name="market-slot"]')
      .forEach(node => node.addEventListener('change', syncTotal));
    syncTotal();
  }
  // 按件计价同理：金额是乘出来的，件数一变合计就要跟着变
  const itemInput = ctx.main.querySelector('input[name="market-item-count"]');
  const itemTotal = ctx.main.querySelector('[data-item-total]');
  const readItemCount = () => normalizeItemCount(itemInput?.value);
  if (itemInput && itemTotal) {
    const syncItemTotal = () => {
      const count = readItemCount();
      itemTotal.textContent = `合计 ${money(perItemAmount(post.price, count))}（${count} 件 × ${money(post.price)}/件）`;
    };
    itemInput.addEventListener('input', syncItemTotal);
    for (const button of ctx.main.querySelectorAll('[data-item-step]')) {
      button.addEventListener('click', () => {
        // 只在步进时收敛到合法区间；手输时不动 value，免得打到一半被改写
        const next = Number(itemInput.value) + Number(button.dataset.itemStep);
        itemInput.value = String(normalizeItemCount(Number.isFinite(next) ? next : 1));
        syncItemTotal();
      });
    }
    syncItemTotal();
  }
  const newOrder = result => ctx.go('order', result.id);
  bindActionButtons(ctx.main, {
    buy: () => {
      if (recoverPurchase) {
        tradeConfirmation(ctx, {
          title: '查询下单结果',
          note: '查询上一次下单请求的结果。',
          submit: '查询', success: '已找到订单',
          save: () => buyService(post.id, purchaseStorageKey, null),
          done: result => {
            rememberTradeRequest(purchaseStorageKey, null);
            newOrder(result);
          },
        })();
        return;
      }
      if (mode === 'DIRECT') {
        // 直购没有时段可选：确认框要说清「马上开始、多久内交付、扣多少」
        tradeConfirmation(ctx, {
          title: '确认下单',
          note: `一口价 ${money(post.price)}。下单后立即开始，交付期限为下单后 ${detail.serviceDueHours ?? 24} 小时，交付确认后才结算给服务者。`,
          submit: '确认下单', success: '已创建订单',
          save: () => buyService(post.id, purchaseStorageKey, null),
          done: result => {
            rememberTradeRequest(purchaseStorageKey, null);
            newOrder(result);
          },
        })();
        return;
      }
      if (byItem) {
        // 件数是这笔交易的内容：确认框必须把「几件 × 几元 = 多少」摊开，
        // 只说总价的话，买家点完仍然不知道自己勾了几件
        const count = readItemCount();
        const amount = perItemAmount(post.price, count);
        tradeConfirmation(ctx, {
          title: '确认下单',
          note: `${count} 件 × ${money(post.price)}/件 = ${money(amount)}。下单后立即开始，交付期限为下单后 ${detail.serviceDueHours ?? 24} 小时，交付确认后才结算给服务者。`,
          submit: '确认下单', success: '已创建订单',
          save: () => buyService(post.id, purchaseStorageKey, null, count),
          done: result => {
            rememberTradeRequest(purchaseStorageKey, null);
            newOrder(result);
          },
        })();
        return;
      }
      const chosen = ctx.main.querySelector('input[name="market-slot"]:checked');
      if (!chosen) {
        toast('请先选择一个可预约的时段');
        return;
      }
      const slot = slots.find(item => String(item.id) === chosen.value);
      // 下单前的最后确认里必须出现「具体哪两个小时」：
      // 只说金额不说时间的确认框，用户点完之后仍然不知道自己约了什么。
      // 按时长计价还要把「时长 × 单价 = 合计」摊开，买家才知道这笔钱是怎么算出来的
      const amount = mode === 'HOURLY_SLOT' ? hourlyAmount(post.price, slot) : post.price;
      const hourlyBreakdown = mode === 'HOURLY_SLOT'
        ? `（${hoursText(slot)} × ${money(post.price)}/小时 = ${money(amount)}）`
        : '';
      tradeConfirmation(ctx, {
        title: '确认预约',
        note: `预约时段：${slotLabel(slot)}${hourlyBreakdown}。下单后将从可用余额托管 ${money(amount)}，交付完成并确认后才结算给服务者。`,
        submit: '确认下单', success: '已创建订单',
        save: () => buyService(post.id, purchaseStorageKey, Number(slot.id)),
        done: result => {
          rememberTradeRequest(purchaseStorageKey, null);
          newOrder(result);
        },
      })();
    },
    accept: tradeConfirmation(ctx, {
      title: '接下悬赏', note: '确认你可以按发布者的要求完成这项悬赏。', submit: '确认接单', success: '已接下悬赏',
      save: () => api(`/api/trade/orders/${order?.id}/accept`, {method: 'POST'}), done: newOrder,
    }),
    report: async () => {
      try {
        const {openReport} = await import('./communication.js');
        if (!ctx.signal.aborted) openReport('TRADE_POST', post.id);
      } catch (failure) {
        toast(errorText(failure));
      }
    },
  });
}

/**
 * 发布服务前的资格闸门。
 *
 * <p>未认证的用户不该看到发布表单：让他填完 80 字的描述再被后端拒一次，
 * 是最没有说服力的引导。这里直接把「差在哪、怎么补」摊开，并给一个去申请的入口。
 *
 * @return true 表示可以继续渲染发布表单
 */
async function providerGate(ctx) {
  let provider = null;
  try {
    provider = await api('/api/trade/providers/me', {signal: ctx.signal});
  } catch { /* 取不到状态时按未认证处理，页面自己会给出申请入口 */ }
  if (provider?.canPublish) return true;
  const gaps = Array.isArray(provider?.gaps) ? provider.gaps : [];
  const status = provider?.status;
  const headline = status === 'PENDING' ? '服务者申请正在审核中'
    : status === 'REJECTED' ? '服务者申请未通过'
      : status === 'SUSPENDED' ? '服务者资格已被暂停'
        : '先成为校内服务者，才能挂服务';
  const note = status === 'PENDING' ? '管理员审核通过后，这里会变成发布表单。'
    : status === 'REJECTED' ? `驳回原因：${provider?.reviewComment || '未填写'}。整改后可重新申请。`
      : status === 'SUSPENDED' ? `暂停原因：${provider?.reviewComment || '未填写'}。需管理员恢复后才能继续接单。`
        : '技能服务是长期、可预约的服务供给，只对通过认证的校内服务者开放。';
  return await ctx.show(`
    <section class="market-page">
      ${link('services', '← 返回交易广场', 'market-back')}
      <div class="page-head"><div><h1>发布服务</h1><p class="muted">${esc(headline)}</p></div>${status ? badge(status) : ''}</div>
      <div class="provider-gate">
        <section class="panel provider-gate-card">
          <span class="provider-gate-mark" aria-hidden="true">${icon('layers', 26)}</span>
          <div>
            <h2>${esc(headline)}</h2>
            <p class="market-description">${esc(note)}</p>
          </div>
          <a class="button" href="${esc(routeHref('provider'))}">${status ? '查看申请进度' : '去申请'}</a>
        </section>
        ${gaps.length ? `<section class="panel provider-gate-card">
          <div>
            <h2>开店条件</h2>
            <p class="muted">四项都满足才能提交申请。信用是平台已有的，不需要额外提交材料。</p>
          </div>
          <ul class="provider-gaps">
            ${gaps.map(gap => `<li class="${gap.met ? 'is-met' : 'is-missing'}">
              <span class="provider-gap-icon" aria-hidden="true">${icon(gap.met ? 'check' : 'close', 14)}</span>
              <span class="provider-gap-label">${esc(gap.label)}</span>
              <span class="provider-gap-value">${esc(gap.current)}</span>
              <span class="provider-gap-need">要求 ${esc(gap.required)}</span>
            </li>`).join('')}
          </ul>
        </section>` : ''}
      </div>
    </section>`);
  return false;
}

async function publish(ctx, type) {
  const service = type === 'SERVICE';
  const editId = ctx.query.get('id');
  const editing = Boolean(editId);
  if (service && !editing && !await providerGate(ctx)) return;
  const loaded = editing
    ? await api('/api/trade/posts/' + encodeURIComponent(editId), {signal: ctx.signal})
      .then(detail => detail.post)
      .catch(failure => {
        if (failure instanceof ApiError) return null;
        throw failure;
      })
    : null;
  if (editing && (!loaded || loaded.type !== (service ? 'SERVICE' : 'BOUNTY')
      || Number(loaded.publisherId) !== Number(ctx.user.id))) {
    toast('这条内容不存在或你不能修改');
    ctx.go(listRoute(type));
    return;
  }
  const actionLabel = editing ? (service ? '保存服务' : '保存修改') : (service ? '发布服务' : '发布悬赏');
  const publishLabel = service ? '发布服务' : '发布悬赏';
  const existingImages = loaded?.images || '';
  const keptImages = loaded ? images(loaded) : [];
  const deadlinePassed = editing && !service && loaded?.deadline && !(deadlineTime(loaded.deadline) > Date.now());
  // 历史帖可能带旧版自由分类：保留为可选项，避免编辑时被悄悄换成第一个分类
  const categoryOptions = [...publishCategories[type]];
  if (loaded?.category && !categoryOptions.includes(loaded.category)) categoryOptions.unshift(loaded.category);
  const defaultAddress = service ? '' : editing
    ? (loaded.address || '')
    : await api('/api/users/me', {signal: ctx.signal})
      .then(profile => profile.address || '')
      .catch(() => '');
  if (!await ctx.show(`
    <section class="market-page publish-page">
      ${link(editing ? 'trade' : listRoute(type),
        '← 返回' + (editing ? (service ? '服务详情' : '悬赏详情') : (service ? '技能服务' : '悬赏大厅')),
        'market-back', ...(editing ? [editId] : []))}
      <div class="page-head"><div><h1>${editing ? '编辑' + (service ? '服务' : '悬赏') : publishLabel}</h1><p class="muted">${
        editing
          ? (service ? '修改后立即生效，已有订单仍按原价格结算。' : '修改后立即生效；赏金按新金额多退少补。')
          : (service ? '说明你可以提供的服务和交付内容。' : '说清楚你需要的帮助、赏金和接单截止时间。')
      }</p></div></div>
      <div class="publish-layout">
      <form class="panel market-form stack">
        <section class="publish-group">
          <h2>基本信息</h2>
          <label class="field"><span>标题<i class="req" aria-hidden="true">*</i></span><input name="title" maxlength="80" required placeholder="${service ? '如：接 PPT 美化、课稿整理' : '如：帮忙代取快递、整理复习笔记'}"></label>
          ${service ? `<label class="field"><span>交易方式<i class="req" aria-hidden="true">*</i></span>
            <select name="billingMode">
              <option value="FIXED_SLOT">预约固定价（先选档期，金额固定）</option>
              <option value="HOURLY_SLOT">预约按时长计价（每小时单价 × 档期时长）</option>
              <option value="PER_ITEM">按件计价（每件单价 × 件数，适合代取快递、外卖）</option>
              <option value="DIRECT">一口价直购（无需档期，下单即开始）</option>
            </select>
            <small class="muted" data-billing-hint></small></label>` : ''}
          <div class="fields market-form-fields">
            <label class="field"><span>分类<i class="req" aria-hidden="true">*</i></span><select name="category" required>${categoryOptions.map(category => `<option value="${esc(category)}">${esc(category)}</option>`).join('')}</select></label>
            <label class="field"><span data-price-label>${service ? '价格' : '赏金'}（元）<i class="req" aria-hidden="true">*</i></span><span class="affix-input"><b class="affix" aria-hidden="true">¥</b><input name="price" type="number" min="0.01" max="99999999.99" step="0.01" inputmode="decimal" required placeholder="${service ? '如：100' : '如：20'}"></span></label>
          </div>
        </section>
        ${service ? '' : `<section class="publish-group">
          <h2>时间与交接</h2>
          <div class="field">
            <span>接单截止时间（北京时间）<i class="req" aria-hidden="true">*</i></span>
            <input name="deadline" type="datetime-local" required>
            <div class="deadline-quick" role="group" aria-label="快速设置截止时间">
              <button type="button" data-hours="6">6 小时后</button>
              <button type="button" data-hours="24">明天此时</button>
              <button type="button" data-hours="72">3 天后</button>
            </div>
            ${deadlinePassed ? '<small class="muted">原截止时间已过，请设置新的截止时间以重新开放接单。</small>' : ''}
          </div>
          <label class="field"><span>交接地址（选填）</span><input name="address" maxlength="100" value="${esc(defaultAddress)}" placeholder="如：东区3号宿舍楼下"></label>
        </section>`}
        <section class="publish-group">
          <h2>${service ? '服务描述' : '需求描述'}</h2>
          <label class="field"><span>${service ? '说明你能提供什么、怎么交付' : '说明需要什么帮助、有什么要求'}<i class="req" aria-hidden="true">*</i></span><textarea name="description" maxlength="1000" rows="5" required></textarea></label>
          <label class="field publish-dropzone">
            <input name="images" type="file" accept=".jpg,.jpeg,.png,.gif,.webp" multiple>
            <span class="publish-dz-body">${icon('camera', 22)}<strong>上传图片（选填）</strong><small>点击选择，或把文件拖到这里 · JPG、PNG、GIF、WebP，每张不超过 5 MB</small></span>
          </label>
          <p class="publish-file-list" data-file-list hidden></p>
          ${editing && keptImages.length ? `<p class="muted" data-kept-images>当前已有 ${keptImages.length} 张图片；重新选择图片会替换全部原图。</p>` : ''}
        </section>
        ${service ? '' : `<p class="market-fund-note">${icon('wallet', 17)}${editing
          ? '保存后，托管赏金会按新金额多退少补。'
          : '发布后将托管对应赏金，验收后才结算给接单同学。'} ${link('wallet', '查看钱包', 'market-inline')}</p>`}
        ${service || editing ? '' : '<p class="muted" data-publish-pending role="status" hidden>上次发布结果待确认。重试会沿用原请求，只冻结一次赏金。</p>'}
        <p class="form-error" role="alert" hidden></p>
        <div class="market-actions">
          ${editing
            ? `<a class="button secondary" href="${esc(routeHref('trade', editId))}">取消</a>`
            : link(listRoute(type), '取消', 'button secondary')}
          <button class="button" type="submit">${actionLabel}</button>
        </div>
      </form>
      <aside class="publish-aside" aria-label="发布须知">
        <section class="publish-aside-card publish-preview-card">
          <h2>${icon('star', 17)}卡片预览</h2>
          <div class="publish-preview" data-preview aria-live="polite">
            <p class="publish-preview-meta"><span data-pp-type>${service ? '技能服务' : '悬赏'}</span><span data-pp-cat></span></p>
            <strong data-pp-title>${service ? '你的服务标题' : '你的悬赏标题'}</strong>
            <p class="publish-preview-desc" data-pp-desc>${service ? '服务描述会显示在这里。' : '需求描述会显示在这里。'}</p>
            <div class="publish-preview-foot">
              <strong data-pp-price>¥ —</strong>
              <span class="badge ${service ? 'is-success' : 'is-wait'}">${service ? '在售' : '待接单'}</span>
            </div>
          </div>
          <p class="publish-preview-note">同学在大厅里看到的就是这张卡片。</p>
        </section>
        <section class="publish-aside-card">
          <h2>${icon('wallet', 17)}${service ? '服务如何成交' : '赏金如何结算'}</h2>
          <ol>
            ${service ? `
            <li><strong>挂牌</strong><span>写清服务内容与价格，同学按需下单</span></li>
            <li><strong>交付</strong><span>与同学确认要求后按时交付</span></li>
            <li><strong>收款</strong><span>对方确认后，货款直接进入你的余额</span></li>` : `
            <li><strong>发布</strong><span>对应赏金先从余额冻结托管</span></li>
            <li><strong>交付</strong><span>接单同学完成后再提交验收</span></li>
            <li><strong>结算</strong><span>你确认验收后，赏金才转给对方</span></li>`}
          </ol>
        </section>
        <section class="publish-aside-card">
          <h2>${icon('star', 17)}${service ? '让服务更容易被找到' : '让悬赏更快被接'}</h2>
          <ul>
            ${service ? `
            <li>标题写明具体技能，如「PPT 美化」而非「设计」</li>
            <li>价格参考同类服务，新挂牌可以先低后调</li>
            <li>描述里写清交付格式和修改次数</li>` : `
            <li>标题写明具体事项，别只写「求助」</li>
            <li>赏金参考同类悬赏，别低于跑腿成本</li>
            <li>截止时间留出至少一天余量</li>`}
          </ul>
        </section>
      </aside>
      </div>
    </section>`)) return;
  const form = ctx.main.querySelector('.market-form');
  const input = form.elements.images;
  const submit = form.querySelector('[type="submit"]');
  const error = form.querySelector('[role="alert"]');
  const uploads = new Map();
  const storageKey = `campus:pending-bounty:${ctx.user.id}`;
  const pendingNote = form.querySelector('[data-publish-pending]');
  let pending = null;
  if (loaded) {
    form.elements.title.value = loaded.title ?? '';
    form.elements.category.value = loaded.category ?? '';
    form.elements.price.value = loaded.price ?? '';
    form.elements.description.value = loaded.description ?? '';
    if (service && form.elements.billingMode) {
      // 历史服务没有这个字段，回填成默认的预约固定价而不是空值
      form.elements.billingMode.value = loaded.billingMode || 'FIXED_SLOT';
    }
    if (!service) {
      form.elements.address.value = loaded.address ?? '';
      form.elements.deadline.value = loaded.deadline ? String(loaded.deadline).slice(0, 16) : '';
    }
  }

  // 价格标签随交易方式变化：同一栏在「每小时单价」「每件单价」和「一口价」下含义不同，
  // 写死成「价格」会让服务者以为自己填的是总价
  const billingSelect = form.elements.billingMode;
  const priceLabelNode = form.querySelector('[data-price-label]');
  const billingHint = form.querySelector('[data-billing-hint]');
  const syncBillingUi = () => {
    if (!billingSelect) return;
    const value = billingSelect.value;
    if (priceLabelNode) {
      const text = value === 'HOURLY_SLOT' ? '每小时单价'
        : value === 'PER_ITEM' ? '每件单价'
          : value === 'DIRECT' ? '一口价' : '价格';
      priceLabelNode.innerHTML = `${text}（元）<i class="req" aria-hidden="true">*</i>`;
    }
    if (billingHint) {
      billingHint.textContent = value === 'HOURLY_SLOT'
        ? '按所选档期的实际时长计费，例如 2 小时 × 30 元 = 60 元。发布后仍需在服务者中心排档期。'
        : value === 'PER_ITEM'
          ? '同学下单时填件数，金额 = 每件单价 × 件数，例如代取 3 个快递 × 3 元 = 9 元。不需要排档期，交付期限从下单时刻起算。'
          : value === 'DIRECT'
            ? '同学下单即开始，不需要选时段；交付期限从下单时刻起算。'
            : '同学需要先选一个可预约档期，订单金额就是这里填的价格。';
    }
  };
  if (billingSelect) {
    billingSelect.addEventListener('change', syncBillingUi);
    syncBillingUi();
  }
  if (!service && !editing) {
    try {
      pending = JSON.parse(pendingTradeRequest(storageKey) ?? 'null');
    } catch { /* A missing or unreadable request leaves an empty form. */ }
    if (pending) {
      for (const name of ['title', 'category', 'price', 'deadline', 'description', 'address']) {
        form.elements[name].value = pending.payload[name];
      }
      // 旧版自由文本分类已不在下拉框里：清掉待确认请求，避免重试时被后端拒绝
      if (!publishCategories[type].includes(pending.payload.category)) {
        pending = null;
        rememberTradeRequest(storageKey, null);
      }
    }
  }

  function showPending() {
    if (service || editing) return;
    pendingNote.hidden = !pending;
    submit.textContent = pending ? '重试发布' : publishLabel;
    for (const field of form.elements) {
      if (field !== submit) field.disabled = Boolean(pending);
    }
  }

  showPending();
  const fileList = form.querySelector('[data-file-list]');
  input.addEventListener('change', () => {
    uploads.clear();
    const files = [...input.files];
    fileList.hidden = !files.length;
    fileList.textContent = files.length
      ? '已选择 ' + files.length + ' 张图片：' + files.map(file => file.name).join('、')
      : '';
  });
  // 拖拽上传：松手后把文件交给原有 input，让校验逻辑只有一份
  const dropzone = form.querySelector('.publish-dropzone');
  if (dropzone) {
    for (const type of ['dragover', 'dragleave', 'drop']) {
      dropzone.addEventListener(type, event => {
        if (type === 'dragover') event.preventDefault();
        dropzone.classList.toggle('is-drag', type === 'dragover');
        if (type === 'drop' && event.dataTransfer?.files?.length) {
          input.files = event.dataTransfer.files;
          input.dispatchEvent(new Event('change'));
        }
      });
    }
  }
  // 卡片实时预览：让发布者在提交前看到大厅里的最终效果
  const preview = form.querySelector('[data-preview]');
  if (preview) {
    const nodes = {
      type: preview.querySelector('[data-pp-type]'),
      title: preview.querySelector('[data-pp-title]'),
      cat: preview.querySelector('[data-pp-cat]'),
      desc: preview.querySelector('[data-pp-desc]'),
      price: preview.querySelector('[data-pp-price]'),
    };
    const update = () => {
      const data = new FormData(form);
      const title = String(data.get('title') || '').trim();
      const cat = String(data.get('category') || '').trim();
      const desc = String(data.get('description') || '').trim().split(/\r?\n/, 1)[0];
      const price = String(data.get('price') || '').trim();
      const mode = service ? (data.get('billingMode') || 'FIXED_SLOT') : null;
      nodes.type.textContent = service ? `技能服务 · ${billingModeLabel(mode)}` : '悬赏';
      nodes.title.textContent = title || (service ? '你的服务标题' : '你的悬赏标题');
      nodes.cat.textContent = cat ? '· ' + cat : '·';
      nodes.desc.textContent = desc || (service ? '服务描述会显示在这里。' : '需求描述会显示在这里。');
      // 预览里也要带单位：否则按小时、按件计价的单价在卡片上看起来像总价
      nodes.price.textContent = price && Number(price) > 0
        ? money(Number(price)) + (mode === 'HOURLY_SLOT' ? '/小时' : mode === 'PER_ITEM' ? '/件' : '')
        : '¥ —';
    };
    form.addEventListener('input', update);
    update();
  }
  // 截止时间快捷档：点击即填入「当前时间 + N 小时」，再交给原有校验
  const deadlineInput = form.elements.deadline;
  if (deadlineInput) {
    const pad = value => String(value).padStart(2, '0');
    const toLocalValue = date => date.getFullYear() + '-' + pad(date.getMonth() + 1) + '-' + pad(date.getDate())
      + 'T' + pad(date.getHours()) + ':' + pad(date.getMinutes());
    form.querySelectorAll('.deadline-quick [data-hours]').forEach(button => {
      button.addEventListener('click', () => {
        const hours = Number(button.dataset.hours) || 0;
        const target = new Date(Date.now() + hours * 3600 * 1000);
        // 快捷档整点到更整齐的分钟：24h/72h 对齐到整点，6h 保留分钟
        if (hours >= 24) target.setMinutes(0, 0, 0);
        deadlineInput.value = toLocalValue(target);
        deadlineInput.dispatchEvent(new Event('input', {bubbles: true}));
      });
    });
  }

  async function preparePayload() {
    const payload = Object.fromEntries(new FormData(form));
    const files = [...input.files];
    input.disabled = true;
    payload.title = payload.title.trim();
    payload.category = payload.category.trim();
    payload.description = payload.description.trim();
    if (!service) payload.address = (payload.address || '').trim();
    if (![payload.title, payload.category, payload.description].every(Boolean)) {
      throw new ApiError('请填写标题、分类和描述。');
    }
    if (!service && !(deadlineTime(payload.deadline) > Date.now())) {
      form.elements.deadline.focus();
      throw new ApiError('接单截止时间必须晚于当前时间。');
    }
    if (files.some(file => !file.size || file.size > 5 * 1024 * 1024 || !/\.(jpg|jpeg|png|gif|webp)$/i.test(file.name))) {
      throw new ApiError('请上传 JPG、PNG、GIF 或 WebP 图片，每张不超过 5 MB。');
    }
    const paths = [];
    for (const [index, file] of files.entries()) {
      if (ctx.signal.aborted) return;
      if (!uploads.has(index)) uploads.set(index, await uploadImage(file));
      paths.push(uploads.get(index));
    }
    payload.images = files.length ? paths.join(',') : existingImages;
    if (payload.images.length > 500) throw new ApiError('图片地址总长度超限，请减少图片。');
    payload.price = Number(payload.price);
    if (!service && payload.deadline.length === 16) payload.deadline += ':00';
    return payload;
  }

  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (submit.disabled) return;
    submit.disabled = true;
    error.hidden = true;
    try {
      if (editing) {
        const payload = await preparePayload();
        if (ctx.signal.aborted) return;
        await api('/api/trade/posts/' + encodeURIComponent(editId), {method: 'PUT', body: payload});
        if (ctx.signal.aborted) return;
        toast('修改已保存');
        ctx.go('trade', Number(editId));
        return;
      }
      const payload = pending?.payload ?? await preparePayload();
      if (ctx.signal.aborted) return;
      if (!service && !pending) {
        pending = {requestId: newTradeRequestId(), payload};
        rememberTradeRequest(storageKey, JSON.stringify(pending));
        showPending();
      }
      const headers = pending ? {'Idempotency-Key': pending.requestId} : undefined;
      const id = await api(service ? '/api/trade/services' : '/api/trade/posts', {
        method: 'POST', body: payload, headers,
      });
      if (ctx.signal.aborted) return;
      if (pending) rememberTradeRequest(storageKey, null);
      // 服务挂牌成功不等于能卖：预约制必须补至少一个档期。这句话说在这里，
      // 比让服务者第二天自己发现「没人下单」有用得多；直购与按件计价都没有这一步
      toast(!service ? '发布成功'
        : payload.billingMode === 'DIRECT' || payload.billingMode === 'PER_ITEM'
          ? '服务已上架，同学可以直接下单'
          : '服务已挂牌，补上档期后同学才能预约');
      ctx.go('trade', id);
    } catch (failure) {
      if (ctx.signal.aborted) return;
      if (pending && tradeRequestRejected(failure)) {
        rememberTradeRequest(storageKey, null);
        pending = null;
        showPending();
      }
      error.textContent = errorText(failure);
      error.hidden = false;
    } finally {
      submit.disabled = false;
      input.disabled = Boolean(pending);
    }
  });
}

const orderTabs = [
  ['buyer', '我买到的', 'asBuyer'],
  ['seller', '我接的单', 'asSeller'],
  ['published', '我发布的', 'published'],
];

async function myOrders(ctx) {
  const data = await api('/api/trade/orders/mine', {signal: ctx.signal});
  const current = orderTabs.find(([key]) => key === ctx.args[0]) || orderTabs[0];
  const published = current[0] === 'published';
  const items = data[current[2]];
  const pageSize = 12;
  const pages = Math.max(1, Math.ceil(items.length / pageSize));
  const page = Math.min(pages, Math.max(1, Math.floor(Number(ctx.query.get('page'))) || 1));
  const visible = items.slice((page - 1) * pageSize, page * pageSize);
  const posts = new Map(data.published.map(post => [post.id, post]));
  if (!published) {
    const missing = [...new Set(visible.map(item => item.postId))].filter(id => !posts.has(id));
    const details = await Promise.allSettled(missing.map(id => api(`/api/trade/posts/${id}`, {signal: ctx.signal})));
    for (const result of details) {
      if (result.status === 'fulfilled') posts.set(result.value.post.id, result.value.post);
    }
  }
  if (ctx.signal.aborted) return;
  const pageLink = number => esc(routeHref('orders', current[0]) + '?page=' + number);
  const liveOrders = [...(data.asBuyer || []), ...(data.asSeller || [])];
  const overview = [
    ['待接单', liveOrders.filter(order => order.status === 'PENDING').length],
    ['进行中', liveOrders.filter(order => order.status === 'IN_PROGRESS').length],
    ['待确认', liveOrders.filter(order => order.status === 'CONFIRMING').length],
    ['退款协商', liveOrders.filter(order => order.status === 'REFUNDING').length],
    ['争议中', liveOrders.filter(order => ['DISPUTED', 'AFTER_SALE'].includes(order.status)).length],
    ['已截止', liveOrders.filter(order => order.status === 'EXPIRED').length],
  ];
  await ctx.show(`
    <section class="market-page">
      <div class="page-head"><div><h1>我的交易</h1><p class="muted">你买到的、接下的和发布的，都在这里。</p></div>${link('wallet', '我的钱包', 'button secondary')}</div>
      ${overview.length ? `<dl class="market-overview">${overview.map(([label, count]) =>
        `<div><dt>${label}</dt><dd>${count}</dd></div>`).join('')}</dl>` : ''}
      <nav class="market-tabs market-order-tabs" aria-label="交易视图">
        ${orderTabs.map(([key, label, field]) => `<a href="${href('orders', key)}" ${key === current[0] ? 'aria-current="page"' : ''}>${label} <small>${data[field].length}</small></a>`).join('')}
      </nav>
      ${visible.length ? `<div class="market-results">${visible.map(item => {
        const post = published ? item : posts.get(item.postId);
        const title = post?.title || `订单 #${item.id}`;
        const expired = (published || item.status === 'PENDING') && isExpiredBounty(post);
        return `<a class="market-card market-order-row" href="${href(published ? 'trade' : 'order', item.id)}">
          <span class="market-card-icon">${marketIcon(post?.category || '', 'ticket')}</span>
          <span class="market-card-body"><strong class="market-card-title">${esc(title)}</strong><small class="market-card-meta">${post ? typeName(post.type) + ' · ' : ''}${esc(dateTime(item.createdAt))}</small></span>
          <strong class="market-price">${esc(money(published ? item.price : item.amount))}</strong>
          ${badge(expired ? 'EXPIRED' : item.status)}
          <span class="market-card-arrow">${icon('right', 17)}</span>
        </a>`;
      }).join('')}</div>` : `<div class="empty">这里还没有记录。${link('bounties', '去悬赏大厅', 'button secondary')}</div>`}
      ${pages > 1 ? `<nav class="market-pagination" aria-label="订单分页">
        ${page > 1 ? `<a class="button secondary" href="${pageLink(page - 1)}">上一页</a>` : ''}
        <span>第 ${page} / ${pages} 页</span>
        ${page < pages ? `<a class="button secondary" href="${pageLink(page + 1)}">下一页</a>` : ''}
      </nav>` : ''}
    </section>`);
}

/**
 * 订单页的争议入口。
 *
 * <p>争议期间订单页是双方最常回到的地方，但案子本身在另一个页面。
 * 以前这里只有一个「查看争议案件 #21」的 quiet 按钮挤在侧栏，
 * 谁在等举证、下一步点哪里全靠猜；现在改成整条横幅，直接把「去举证」摆出来。
 */
function caseEntryBanner(latestCase) {
  if (!latestCase || latestCase.status === 'WITHDRAWN') return '';
  const copy = {
    OPEN: ['争议处理中', '案件已受理，请尽快提交你的证据。'],
    EVIDENCE: ['争议处理中 · 举证期', '双方首轮材料交齐后立即开始 48 小时自愿评审，不必等举证截止。'],
    VOTING: ['争议已进入小法庭', '48 小时内由校内同学自愿评审，3 票定案。'],
    VERDICT: ['裁决已生成', '复核通过后才会结算，期间双方可申请复核。'],
    RESOLVED: ['争议已结案', '裁决结果与双方举证都在案件页。'],
    ESCALATED: ['争议已转管理员处理', '这类案件不再由同学投票，管理员会直接给出结论。'],
  }[latestCase.status] || ['争议进行中', '查看案件进度与双方举证。'];
  return `<a class="case-entry" href="${esc(routeHref('case', latestCase.id))}">
    <span class="case-entry-seal" aria-hidden="true">争</span>
    <span class="case-entry-copy"><strong>${esc(copy[0])}</strong><small>${esc(copy[1])}</small></span>
    <span class="case-entry-go">进入案件页 ${icon('arrow', 16)}</span>
  </a>`;
}

function orderProgress(status, type) {
  const sequence = ['IN_PROGRESS', 'CONFIRMING', 'COMPLETED'];
  if (type === 'BOUNTY') sequence.unshift('PENDING');
  const active = sequence.indexOf(status);
  if (active < 0) return '';
  return `<ol class="market-progress" aria-label="订单进度">${sequence.map((key, index) =>
    `<li ${key === status ? 'aria-current="step"' : ''} class="${index <= active ? 'is-reached' : ''}"><span>${index + 1}</span>${statuses[key]}</li>`
  ).join('')}</ol>`;
}

function appealSummary(appeal, order) {
  if (appeal?.status === 'OPEN') {
    return `<div class="market-appeal"><h3>申诉理由</h3><p class="market-description">${esc(appeal.reason)}</p><small>发起于 ${esc(dateTime(appeal.createdAt))}</small></div>`;
  }
  if (appeal?.status !== 'RESOLVED') return '';
  const result = appeal.outcome === 'RELEASE_TO_SELLER'
    ? '托管款已结算给卖家' : '托管款已退回买家';
  return `<div class="market-appeal is-resolved">
    <h3>平台仲裁结果</h3>
    <strong>${result} · ${esc(money(order.amount))}</strong>
    <p class="market-description">${esc(appeal.adminComment)}</p>
    <small>裁决于 ${esc(dateTime(appeal.handledAt))}</small>
  </div>`;
}

function orderReviews(reviews, order, userId) {
  if (!reviews.length) return '';
  return `<section class="panel market-detail-card">
    <h2>交易评价</h2>
    <dl class="stack">${reviews.map(review => `<div>
      <dt><strong>${review.fromUserId === order.buyerId ? '买家评价' : '卖家评价'}</strong>${reviewStars(review)}</dt>
      <dd class="market-description">${review.content ? esc(review.content) : '<span class="muted">未填写文字，仅打星</span>'}</dd>
      ${reviewTags(review)}
      ${reviewImages(review)}
      ${review.appendContent ? `<dd class="market-description market-append">追加：${esc(review.appendContent)}</dd>` : ''}
      ${review.reply ? `<dd class="market-description market-reply">对方回复：${esc(review.reply)}</dd>` : ''}
      ${reviewActions(review, userId)}
    </div>`).join('')}</dl>
  </section>`;
}

/** 追加只有作者能做、且一条只能一次；回复只有被评价方能做 */
function reviewActions(review, userId) {
  const buttons = [];
  if (review.fromUserId === userId && !review.appendContent) {
    buttons.push(`<button class="button quiet" type="button" data-review-append="${review.id}">追加评价</button>`);
  }
  if (review.toUserId === userId) {
    buttons.push(`<button class="button quiet" type="button" data-review-reply="${review.id}">${
      review.reply ? '修改回复' : '回复评价'}</button>`);
  }
  return buttons.length ? `<dd class="market-review-actions">${buttons.join('')}</dd>` : '';
}

/** 无星级的历史评价显示「未评星」，而不是悄悄当成 5 分 */
function reviewStars(review) {
  if (!review.scored || !review.score) return '<span class="market-review-unscored">未评星</span>';
  const value = Number(review.score);
  return `<span class="market-review-stars" role="img" aria-label="${value} 分">
    ${'★'.repeat(value)}${'☆'.repeat(5 - value)}</span>`;
}

function reviewTags(review) {
  const tags = review.tags || [];
  const folded = review.status === 'FOLDED' ? '<span class="market-review-folded">该评价不计分</span>' : '';
  if (!tags.length) return folded;
  return `<dd class="market-review-tags">${tags.map(tag => `<span>${esc(tag)}</span>`).join('')}${folded}</dd>`;
}

function reviewImages(review) {
  const images = (review.images || []).filter(url => typeof url === 'string' && url.startsWith('/uploads/'));
  if (!images.length) return '';
  return `<dd class="market-review-images">${images.map(url =>
    `<a href="${esc(url)}" target="_blank" rel="noopener"><img src="${esc(url)}" alt="评价配图"></a>`).join('')}</dd>`;
}

async function orderDetail(ctx, id) {
  const endpoint = '/api/trade/orders/' + encodeURIComponent(id);
  const {
    order, post, delivery, reviewDeadline,
    refundClaim = null, cancelPenaltyEstimate = 0, slot = null,
  } = await api(endpoint, {signal: ctx.signal});
  const userId = Number(ctx.user.id);
  const buyer = userId === order.buyerId;
  const seller = userId === order.sellerId;
  const counterparty = buyer ? order.sellerId : order.buyerId;
  const status = order.status;
  const expired = status === 'PENDING' && isExpiredBounty(post);
  const mayExtend = buyer && expired;
  // 与悬赏详情页一致：没人接单时发布者可以改赏金、描述和截止时间
  const mayEditPost = buyer && status === 'PENDING' && !order.sellerId
    && post.type === 'BOUNTY' && post.status === 'OPEN';
  const editPostHref = esc(routeHref(publishRoute(post.type)) + '?id=' + encodeURIComponent(post.id));
  const cancelLabel = mayExtend ? '取消悬赏' : '取消订单';
  // 售后窗口以服务端下发的截止时间为准：本地时钟可能被改过，不能用 now+7 天自己推
  const afterSaleOpen = Boolean(order.afterSaleDeadline)
    && new Date(order.afterSaleDeadline).getTime() > Date.now();
  // 评价窗口同样信服务端下发的绝对时间：本地时钟可能被改过（与 afterSaleDeadline 同规矩）
  const reviewOpen = !reviewDeadline || new Date(reviewDeadline).getTime() > Date.now();
  const mayReview = status === 'COMPLETED' && Boolean(counterparty) && reviewOpen;

  // 协商单掌控订单页的动作区：同一时间只允许走一条路，
  // 否则会出现「一边协商一边立案」两个入口都亮着的状態
  const claim = refundClaim;
  const claimPending = claim?.status === 'PENDING';
  // 能申请平台介入的只有两种：对方明确拒绝，或自动退款没退够（卖家余额不足）
  const claimShortfall = Boolean(claim) && ['AGREED', 'AUTO_REFUNDED'].includes(claim.status)
    && Number(claim.refundedAmount || 0) < Number(claim.amount);
  const claimFailed = Boolean(claim) && (claim.status === 'REJECTED' || claimShortfall);
  const refunded = Number(order.refundedAmount || 0);
  const refundable = Math.max(0, Number(order.amount) - refunded);
  const canRefund = buyer && ['IN_PROGRESS', 'CONFIRMING'].includes(status) && !claimPending && !claimFailed;
  const canAfterSale = buyer && status === 'COMPLETED' && afterSaleOpen
    && refundable > 0 && !claimPending && !claimFailed;
  // 卖家没有退款入口，其诉求只能在平台上说，因此保留直接立案
  const canSellerDispute = seller && ['IN_PROGRESS', 'CONFIRMING'].includes(status) && !claimPending;
  // 申诉自动退款：只有「系统超时退的款」可申诉，7 天内、且这单没申诉过。
  // 协商一致退的款是他自己点头的，不给反悔入口（后端也会拒）
  const claimAutoRefunded = Boolean(claim) && claim.status === 'AUTO_REFUNDED';
  const reclaimWindowOpen = claimAutoRefunded && Boolean(claim.closedAt)
    && new Date(claim.closedAt).getTime() + 7 * 86400000 > Date.now();
  // 「这单有没有申诉过」要等 cases 拉回来才知道，所以先留空、Promise.all 之后再判。
  // 之前这里直接读 cases，而 cases 在下方才用 const 声明——整页会抛
  // ReferenceError（TDZ），订单详情根本打不开
  let canReclaim = false;
  const penalty = Number(cancelPenaltyEstimate || 0);
  const cancelNote = mayExtend
    ? '取消后，托管赏金将退回你的余额。'
    : penalty > 0
      ? `接单同学已经为这笔悬赏投入了时间。现在取消将扣除 ${money(penalty)} 作为违约金支付给他，`
        + `剩余 ${money(Number(order.amount) - penalty)} 退回你的余额。如果只是不满意对方的交付，建议先申请退款协商。`
      : '取消后，托管费用会退回买家。';

  const [appeal, reviews, cases] = await Promise.all([
    ['DISPUTED', 'COMPLETED', 'CANCELLED'].includes(status) ? api(endpoint + '/appeal', {signal: ctx.signal}) : null,
    mayReview ? api('/api/reviews/order/' + encodeURIComponent(order.id), {signal: ctx.signal}) : [],
    api(endpoint + '/cases', {signal: ctx.signal}).catch(() => []),
  ]);
  const latestCase = Array.isArray(cases) && cases.length ? cases[0] : null;
  const reclaimUsed = Array.isArray(cases) && cases.some(item => item.caseType === 'RECLAIM');
  canReclaim = seller && claimAutoRefunded && reclaimWindowOpen && !reclaimUsed
    && refunded > 0 && ['CANCELLED', 'COMPLETED'].includes(status);
  const hasReviewed = reviews.some(item => item.fromUserId === userId);
  if (!await ctx.show(`
    <section class="market-page">
      ${link('orders', '← 返回我的交易', 'market-back')}
      <div class="page-head"><div><h1>订单详情</h1><p class="muted">订单 #${esc(order.id)}</p></div>${badge(expired ? 'EXPIRED' : status)}</div>
      <div class="market-detail">
        <div class="stack">
          ${caseEntryBanner(latestCase)}
          <section class="panel market-detail-card">
            <h2>订单进度</h2>
            ${expired ? '' : orderProgress(status, post.type)}
            <p class="market-fund-note">${icon('wallet', 17)}${expired ? '悬赏已过接单截止时间，赏金仍在托管。编辑悬赏可调整赏金与截止时间并重新开放，取消悬赏可退回赏金。' : esc(fundMessages[status] || statuses[status] || status)}</p>
            ${mayExtend ? `<div class="market-expiry-actions">
              ${mayEditPost ? `<a class="button" href="${editPostHref}">编辑悬赏</a>` : ''}
              ${actionButton('extend', '延长截止时间', '')}
              ${actionButton('cancel', cancelLabel, 'secondary')}
            </div>` : ''}
            ${appealSummary(appeal, order)}
          </section>
          ${claim ? `<section class="panel market-detail-card market-claim-card">${refundClaimPanel(claim, order, userId)}</section>` : ''}
          ${deliveryPanel(delivery)}
          ${tradePostDetails(post)}
          ${orderReviews(reviews, order, userId)}
        </div>
        <aside class="panel market-summary">
          <div><p class="market-card-meta">订单金额</p><strong class="market-price">${esc(money(order.amount))}</strong></div>
          ${refunded > 0 ? `<p class="muted">已退款 ${esc(money(refunded))}</p>` : ''}
          <dl class="market-summary-facts">
            <div><dt>买家</dt><dd>${buyer ? '我' : `<span data-user-name="${esc(order.buyerId)}">同学</span>`}</dd></div>
            <div><dt>卖家</dt><dd>${seller ? '我' : order.sellerId ? `<span data-user-name="${esc(order.sellerId)}">同学</span>` : expired ? '无人接单' : '待接单'}</dd></div>
            ${slot ? `<div><dt>预约时段</dt><dd>${esc(slotLabel(slot))}</dd></div>` : ''}
            ${order.itemCount ? `<div><dt>件数</dt><dd>${esc(order.itemCount)} 件</dd></div>` : ''}
            <div><dt>最近更新</dt><dd>${esc(dateTime(order.updatedAt || order.createdAt))}</dd></div>
          </dl>
          ${canRefund ? actionButton('refund', '申请退款', '') : ''}
          ${claimPending && seller ? actionButton('agreeRefund', '同意退款', '') : ''}
          ${claimPending && seller ? actionButton('rejectRefund', '拒绝并说明', 'secondary') : ''}
          ${claimPending && buyer ? actionButton('withdrawClaim', '撤回退款申请', 'quiet') : ''}
          ${claimFailed && buyer ? actionButton('escalate', '申请平台介入', '') : ''}
          ${seller && status === 'IN_PROGRESS' ? actionButton('deliver', '提交交付凭证', '') : ''}
          ${buyer && status === 'CONFIRMING' ? actionButton('confirm', '确认完成', '') : ''}
          ${canAfterSale ? actionButton('afterSale', '申请售后', '') : ''}
          ${canSellerDispute ? actionButton('dispute', '发起争议') : ''}
          ${canReclaim ? actionButton('reclaim', '申诉退款决定', 'secondary') : ''}
          ${status === 'AFTER_SALE' ? '<p class="muted">争议处理中：退款从卖家余额扣回，结案后订单恢复为已完成或已退款。</p>' : ''}
          ${status === 'REFUNDED' ? '<p class="muted">该订单已全额退款。</p>' : ''}
          ${latestCase ? link('case', '查看争议案件', 'button quiet', latestCase.id) : ''}
          ${appeal?.status === 'OPEN' && appeal.appellantId === userId ? actionButton('withdraw', '撤回申诉') : ''}
          ${mayEditPost && !mayExtend ? `<a class="button secondary" href="${editPostHref}">编辑悬赏</a>` : ''}
          ${buyer && !mayExtend && ['PENDING', 'IN_PROGRESS'].includes(status) ? actionButton('cancel', cancelLabel, 'quiet') : ''}
          ${mayReview && !hasReviewed ? actionButton('review', '评价对方', '') : ''}
          ${counterparty ? link('messages', '联系对方', 'button secondary', counterparty) : ''}
          ${link('trade', '查看原交易帖', 'button quiet', post.id)}
        </aside>
      </div>
    </section>`)) return;
  patchUserNames(ctx, [post.publisherId, order.buyerId, order.sellerId]);
  const refresh = () => ctx.refresh();
  const postAction = (url, body) => api(url, {method: 'POST', body});
  const confirmation = (title, note, action) => tradeConfirmation(ctx, {
    title, note, submit: title, success: title + '成功', save: () => postAction(endpoint + '/' + action), done: refresh,
  });
  const claimAction = (path, body) => postAction(
    `/api/trade/refund-claims/${encodeURIComponent(claim.id)}/${path}`, body);
  bindActionButtons(ctx.main, {
    deliver: () => deliverDialog(ctx, order),
    dispute: () => disputeDialog(ctx, order),
    reclaim: () => disputeDialog(ctx, order, {caseType: 'RECLAIM'}),
    refund: () => refundClaimDialog(ctx, order, {refundable}),
    afterSale: () => refundClaimDialog(ctx, order, {afterSale: true, refundable}),
    agreeRefund: tradeConfirmation(ctx, {
      title: '同意退款',
      note: `同意后立即退还 ¥${moneyText(claim?.amount)}，订单就此结束，不再进入争议流程。`,
      submit: '确认同意', success: '已退款',
      save: () => claimAction('agree', {reply: '同意退款'}), done: refresh,
    }),
    rejectRefund: () => actionDialog(ctx, {
      title: '拒绝退款申请',
      note: '写清拒绝的理由。买家看到理由后可以选择申请平台介入，由小法庭或管理员判断。',
      field: '拒绝理由', submit: '提交拒绝理由', success: '已答复',
      save: reply => claimAction('reject', {reply}), done: refresh,
    }),
    withdrawClaim: tradeConfirmation(ctx, {
      title: '撤回退款申请', note: '撤回后订单回到协商前的状态，可以继续交付或确认。',
      submit: '确认撤回', success: '已撤回', save: () => claimAction('withdraw'), done: refresh,
    }),
    escalate: tradeConfirmation(ctx, {
      title: '申请平台介入',
      note: claimShortfall
        ? '自动退款只退到接单者余额为止，差额需要平台追偿。案件将进入 24 小时举证期。'
        : '协商未成，案件将进入 24 小时举证期，之后由校园小法庭投票或管理员复核。',
      submit: '提交并立案', success: '已立案',
      save: () => claimAction('escalate', {}), done: result => ctx.go('case', result.id),
    }),
    confirm: confirmation('确认完成', '确认后，订单费用会结算给卖家。', 'confirm'),
    cancel: confirmation(cancelLabel, cancelNote, 'cancel'),
    extend: tradeConfirmation(ctx, {
      title: '延长接单截止时间', note: '设置新的截止时间后，悬赏将重新开放接单，赏金继续托管。',
      deadline: true, submit: '确认延长', success: '截止时间已延长',
      save: value => postAction(endpoint + '/extend', {deadline: value.length === 16 ? value + ':00' : value}),
      done: refresh,
    }),
    withdraw: tradeConfirmation(ctx, {
      title: '撤回申诉', note: '撤回后，订单会恢复到申诉前的状态。', submit: '撤回申诉',
      success: '已撤回申诉', save: () => postAction(`/api/trade/appeals/${appeal?.id}/withdraw`), done: refresh,
    }),
    appeal: tradeConfirmation(ctx, {
      title: '发起申诉', note: '申诉期间，订单操作暂停，资金保持托管。', field: '申诉理由', submit: '提交申诉',
      success: '申诉已提交', save: reason => postAction(endpoint + '/appeal', {reason}), done: refresh,
    }),
    review: () => reviewDialog(ctx, order),
  });

  for (const button of ctx.main.querySelectorAll('[data-review-append]')) {
    button.addEventListener('click', tradeConfirmation(ctx, {
      title: '追加评价', field: '追加内容', submit: '提交追加', success: '追加已提交',
      save: content => postAction(`/api/reviews/${encodeURIComponent(button.dataset.reviewAppend)}/append`, {content}),
      done: refresh,
    }));
  }
  for (const button of ctx.main.querySelectorAll('[data-review-reply]')) {
    button.addEventListener('click', tradeConfirmation(ctx, {
      title: '回复评价', note: '14 天内可修改，最多改 3 次。', field: '回复内容',
      submit: '提交回复', success: '回复已保存',
      save: content => postAction(`/api/reviews/${encodeURIComponent(button.dataset.reviewReply)}/reply`, {content}),
      done: refresh,
    }));
  }
}

export async function renderMarketplace(ctx) {
  const [id] = ctx.args;
  switch (ctx.route) {
    case 'bounties': return hall(ctx, 'BOUNTY');
    case 'services': return hall(ctx, 'SERVICE');
    case 'publish-bounty': return publish(ctx, 'BOUNTY');
    case 'publish-service': return publish(ctx, 'SERVICE');
    case 'orders': return myOrders(ctx);
    case 'order': return orderDetail(ctx, id);
    case 'trade': return tradeDetail(ctx, id);
  }
}
