import { api, esc, icon, money, dateTime, imageUrl, toast, errorText, routeHref } from './core.js';

/**
 * 服务者中心与店铺主页。
 *
 * <p>这两个页面是「技能服务」与「悬赏」真正分开看的地方：
 * 大厅解决「我现在想买点什么」，服务者中心解决「我怎么长期卖」，
 * 店铺页解决「这个人值不值得买」。三者共用同一套交易、资金与评价内核，
 * 差异全部在信息组织上——这也是本次改造不新造交易系统的原因。
 */

const providerStatuses = {
  PENDING: '审核中', APPROVED: '已认证', REJECTED: '已驳回', SUSPENDED: '已暂停',
};
const slotStatuses = {
  OPEN: '可约', BOOKED: '已约', COMPLETED: '已完成', CLOSED: '已关闭',
};
const providerTones = {
  PENDING: 'is-wait', APPROVED: 'is-success', REJECTED: 'is-danger', SUSPENDED: 'is-danger',
};

const dayFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', month: 'numeric', day: 'numeric', weekday: 'short',
});
const clockFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', hour: '2-digit', minute: '2-digit', hour12: false,
});
const fullFormat = new Intl.DateTimeFormat('zh-CN', {
  timeZone: 'Asia/Shanghai', year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false,
});

const href = (route, ...args) => esc(routeHref(route, ...args));

function slotLabel(slot) {
  if (!slot?.startAt) return '—';
  const start = new Date(slot.startAt);
  const end = new Date(slot.endAt);
  if (Number.isNaN(start.getTime()) || Number.isNaN(end.getTime())) return '—';
  return `${dayFormat.format(start)} ${clockFormat.format(start)}–${clockFormat.format(end)}`;
}

/** 分数口径与页面其它位置一致：口碑两位小数、履约一位 */
function repute(value) {
  const numeric = Number(value)
  return Number.isFinite(numeric) ? numeric.toFixed(2) : '—';
}

function fulfil(value) {
  const numeric = Number(value)
  return Number.isFinite(numeric) ? numeric.toFixed(1) : '—';
}

function providerBadge(status) {
  if (!status) return '<span class="badge">未申请</span>';
  return `<span class="badge ${providerTones[status] || ''}">${esc(providerStatuses[status] || status)}</span>`;
}

function gapList(gaps) {
  if (!Array.isArray(gaps) || !gaps.length) return '';
  return `<ul class="provider-gaps">
    ${gaps.map(gap => `<li class="${gap.met ? 'is-met' : 'is-missing'}">
      <span class="provider-gap-icon" aria-hidden="true">${icon(gap.met ? 'check' : 'close', 14)}</span>
      <span class="provider-gap-label">${esc(gap.label)}</span>
      <span class="provider-gap-value">${esc(gap.current)}</span>
      ${gap.current === gap.required ? '' : `<span class="provider-gap-need">要求 ${esc(gap.required)}</span>`}
    </li>`).join('')}
  </ul>`;
}

/** 申请表单：店铺名必填，简介与申请说明选填 */
function applyForm(provider) {
  const rejected = provider?.status === 'REJECTED';
  return `<form class="panel provider-form stack" data-apply-form>
    <div>
      <h2>${rejected ? '重新申请' : '申请成为校内服务者'}</h2>
      <p class="muted">${rejected
        ? '按驳回意见整改后再提交。上一轮的意见在处理前会一直保留在页面上方。'
        : '服务者仍然是学生，不需要营业执照或对公账户，靠的是平台已有的信用记录。'}</p>
    </div>
    <label class="field"><span>店铺名<i class="req" aria-hidden="true">*</i></span>
      <input name="shopName" maxlength="40" required value="${esc(provider?.shopName || '')}" placeholder="如：数理小课堂、版式工坊"></label>
    <label class="field"><span>店铺简介</span>
      <textarea name="shopIntro" maxlength="200" rows="3" placeholder="你擅长什么、怎么交付、大概多久能约到">${esc(provider?.shopIntro || '')}</textarea></label>
    <label class="field"><span>申请说明</span>
      <textarea name="applyReason" maxlength="300" rows="3" placeholder="想长期提供哪些服务（选填，但写清楚更容易通过）">${esc(provider?.applyReason || '')}</textarea></label>
    <p class="form-error" role="alert" hidden></p>
    <div class="market-actions">
      <a class="button secondary" href="#/services">先去逛逛</a>
      <button class="button" type="submit">提交申请</button>
    </div>
  </form>`;
}

function shopForm(provider) {
  return `<form class="panel provider-form stack" data-shop-form>
    <div>
      <h2>店铺资料</h2>
      <p class="muted">店铺名与简介会显示在服务详情和店铺主页上。</p>
    </div>
    <label class="field"><span>店铺名<i class="req" aria-hidden="true">*</i></span>
      <input name="shopName" maxlength="40" required value="${esc(provider?.shopName || '')}"></label>
    <label class="field"><span>店铺简介</span>
      <textarea name="shopIntro" maxlength="200" rows="3">${esc(provider?.shopIntro || '')}</textarea></label>
    <p class="form-error" role="alert" hidden></p>
    <div class="market-actions">
      <a class="button secondary" href="${href('store', provider?.userId)}">查看店铺主页</a>
      <button class="button" type="submit">保存资料</button>
    </div>
  </form>`;
}

function statusPanel(provider) {
  const status = provider?.status;
  if (status === 'APPROVED') {
    return `<section class="provider-status is-approved">
      <div class="provider-status-main">
        <p class="provider-status-kicker">${icon('check', 14)} 已通过认证</p>
        <h2>${esc(provider.shopName)}</h2>
        <p class="muted">${esc(provider.shopIntro || '还没写店铺简介。补一句，买家更容易决定。')}</p>
      </div>
      <dl class="provider-status-facts">
        <div><dt>在架服务</dt><dd>${provider.openServiceCount || 0}</dd></div>
        <div><dt>可约档期</dt><dd>${provider.bookableSlotCount || 0}</dd></div>
        <div><dt>履约分</dt><dd>${esc(fulfil(provider.fulfilPoints))}</dd></div>
      </dl>
    </section>`;
  }
  if (status === 'PENDING') {
    return `<section class="provider-status is-pending">
      <div class="provider-status-main">
        <p class="provider-status-kicker">${icon('clock', 14)} 等待管理员审核</p>
        <h2>${esc(provider.shopName)}</h2>
        <p class="muted">提交于 ${esc(dateTime(provider.appliedAt))}。审核通过后就能发布服务、排档期。</p>
      </div>
    </section>`;
  }
  if (status === 'SUSPENDED') {
    return `<section class="provider-status is-suspended">
      <div class="provider-status-main">
        <p class="provider-status-kicker">${icon('close', 14)} 资格已暂停</p>
        <h2>${esc(provider.shopName)}</h2>
        <p class="muted">${esc(provider.reviewComment || '管理员未填写暂停原因。')}</p>
        <p class="muted">在架服务已下架，已成交订单不受影响。恢复资格需联系管理员。</p>
      </div>
    </section>`;
  }
  if (status === 'REJECTED') {
    return `<section class="provider-status is-rejected">
      <div class="provider-status-main">
        <p class="provider-status-kicker">${icon('close', 14)} 申请未通过</p>
        <h2>${esc(provider.shopName)}</h2>
        <p class="muted">${esc(provider.reviewComment || '管理员未填写驳回原因。')}</p>
      </div>
    </section>`;
  }
  return `<section class="provider-status is-new">
    <div class="provider-status-main">
      <p class="provider-status-kicker">${icon('spark', 14)} 还没开店</p>
      <h2>把技能挂成一个长期店铺</h2>
      <p class="muted">悬赏是一次性的求助，服务是长期的供给：写清能做什么、定好价格、排上档期，同学按时间来约。</p>
    </div>
  </section>`;
}

/**
 * 服务与档期管理。
 *
 * <p>服务与档期放在同一个区块里而不是两个页面：服务者真正的问题是
 * 「我这个服务还有哪几个时段能约」，把它拆开就要在两张表之间来回对照。
 */
function serviceBlock(post, slots) {
  const bookable = slots.filter(slot => slot.bookable).length;
  return `<article class="provider-service" data-post="${esc(post.id)}">
    <header class="provider-service-head">
      <div>
        <p class="market-card-meta">${esc(post.category)} · ${esc(money(post.price))}</p>
        <h3><a href="${href('trade', post.id)}">${esc(post.title)}</a></h3>
      </div>
      <div class="provider-service-meta">
        ${post.status === 'OPEN'
          ? (bookable ? `<span class="provider-slot-pill is-open">可约 ${bookable} 个时段</span>`
            : '<span class="provider-slot-pill is-empty">暂无可约时段</span>')
          : '<span class="provider-slot-pill is-closed">已下架</span>'}
      </div>
    </header>
    ${slots.length
      ? `<ul class="provider-slots">${slots.map(slot => `<li data-status="${esc(slot.status)}">
          <span class="provider-slot-time">${esc(slotLabel(slot))}</span>
          <span class="provider-slot-state">${esc(slotStatuses[slot.status] || slot.status)}</span>
          ${slot.orderId ? `<a class="provider-slot-order" href="${href('order', slot.orderId)}">查看订单</a>` : ''}
          ${slot.status === 'OPEN'
            ? `<button class="quiet" type="button" data-close-slot="${esc(slot.id)}" data-post="${esc(post.id)}">关闭</button>`
            : ''}
        </li>`).join('')}</ul>`
      : '<p class="provider-slots-empty">还没有排档期。开一个时段，同学才能约。</p>'}
    ${post.status === 'OPEN' ? `<form class="provider-slot-form" data-slot-form="${esc(post.id)}">
      <label><span>开始</span><input type="datetime-local" name="startAt" required></label>
      <label><span>结束</span><input type="datetime-local" name="endAt" required></label>
      <button class="button secondary" type="submit">${icon('plus', 15)}加档期</button>
      <p class="form-error" role="alert" hidden></p>
    </form>` : ''}
  </article>`;
}

function orderRow(order, post) {
  return `<a class="provider-order" href="${href('order', order.id)}">
    <span class="provider-order-title">${esc(post?.title || '订单 #' + order.id)}</span>
    <span class="provider-order-meta">${esc(dateTime(order.createdAt))}</span>
    <span class="market-price">${esc(money(order.amount))}</span>
    <span class="badge">${esc(orderStatusText(order.status))}</span>
  </a>`;
}

function orderStatusText(status) {
  return ({
    PENDING: '待接单', IN_PROGRESS: '进行中', CONFIRMING: '待确认', REFUNDING: '协商中',
    DISPUTED: '争议中', COMPLETED: '已完成', AFTER_SALE: '售后中', RECLAIMING: '申诉中',
    REFUNDED: '已退款', CANCELLED: '已取消',
  })[status] || status;
}

async function providerHome(ctx) {
  const [provider, mine] = await Promise.all([
    api('/api/trade/providers/me', {signal: ctx.signal}).catch(() => null),
    api('/api/trade/orders/mine', {signal: ctx.signal}).catch(() => null),
  ]);
  if (ctx.signal.aborted) return;
  const approved = provider?.status === 'APPROVED';
  const slotGroups = approved
    ? await api('/api/trade/providers/me/slots', {signal: ctx.signal}).catch(() => ({}))
    : {};
  if (ctx.signal.aborted) return;

  const allServices = (mine?.published || []).filter(post => post.type === 'SERVICE');
  // 主列表只放在架的，已下架的收进折叠区：
  // 两者混在一起时，服务者会以为「下架的服务还在卖」，而折叠区又重复列一遍
  const posts = allServices.filter(post => post.status === 'OPEN');
  const cancelled = allServices.filter(post => post.status !== 'OPEN');
  const postsById = new Map(allServices.map(post => [String(post.id), post]));
  // 卖家侧订单里混着悬赏接单：只保留确实来自服务帖的那些
  const serviceOnly = (mine?.asSeller || []).filter(order => postsById.has(String(order.postId)));

  await ctx.show(`
    <section class="market-page provider-page">
      <div class="page-head"><div><h1>服务者中心</h1>
        <p class="muted">长期挂牌、按档期接单。悬赏是一次性的，服务是可以复购的。</p></div>
        ${providerBadge(provider?.status)}</div>

      ${statusPanel(provider)}

      ${provider?.status === 'APPROVED'
        ? `<div class="provider-grid">
            ${shopForm(provider)}
            <section class="panel provider-summary">
              <h2>${icon('star', 17)}经营概况</h2>
              <dl class="provider-summary-facts">
                <div><dt>口碑分</dt><dd>${provider.showScore === false ? '暂无评分' : esc(repute(provider.creditScore))}</dd></div>
                <div><dt>履约分</dt><dd>${esc(fulfil(provider.fulfilPoints))}</dd></div>
                <div><dt>完成单量</dt><dd>${provider.ordersCompleted || 0}</dd></div>
                <div><dt>有效评价</dt><dd>${provider.reviewCount || 0}</dd></div>
              </dl>
              <p class="muted">信用与履约来自平台已有记录，做得好会自己长上去；不需要额外提交任何材料。</p>
            </section>
          </div>`
        : provider?.status === 'PENDING' || provider?.status === 'SUSPENDED'
          ? ''
          : `<div class="provider-grid">
              ${applyForm(provider)}
              <section class="panel provider-summary">
                <h2>${icon('check', 17)}开店条件</h2>
                ${gapList(provider?.gaps)}
                <p class="muted">四项都满足才能提交。信用是平台已有的，不用额外上传材料。</p>
              </section>
            </div>`}

      ${approved ? `<section class="provider-section">
        <div class="provider-section-head">
          <h2>我的服务</h2>
          <a class="button secondary" href="#/publish-service">${icon('plus', 15)}发布服务</a>
        </div>
        ${posts.length
          ? `<div class="provider-services">${posts.map(post =>
              serviceBlock(post, (slotGroups[String(post.id)] || []))).join('')}</div>`
          : `<div class="provider-empty">
              <img src="/assets/provider-empty.jpg" alt="" width="320" height="241" loading="lazy">
              <div>
                <strong>还没有上架的服务</strong>
                <p class="muted">第一件事是写清你能提供什么。价格和档期随时可以改，先挂出来比完美更重要。</p>
                <a class="button" href="#/publish-service">发布第一个服务</a>
              </div>
            </div>`}
        ${cancelled.length ? `<details class="provider-archived">
          <summary>已下架的服务（${cancelled.length}）</summary>
          <ul>${cancelled.map(post => `<li><a href="${href('trade', post.id)}">${esc(post.title)}</a></li>`).join('')}</ul>
        </details>` : ''}
      </section>` : ''}

      ${approved && serviceOnly.length ? `<section class="provider-section">
        <div class="provider-section-head"><h2>服务订单</h2>
          <a class="button secondary" href="${href('orders', 'seller')}">全部交易</a></div>
        <div class="provider-orders">${serviceOnly.slice(0, 8).map(order =>
          orderRow(order, postsById.get(String(order.postId)))).join('')}</div>
      </section>` : ''}
    </section>`);
  ctx.setSection?.('bounties');
  bindProviderHome(ctx);
}

function bindProviderHome(ctx) {
  const refresh = () => ctx.refresh();
  const fail = (form, message) => {
    const error = form.querySelector('[role="alert"]');
    if (!error) return;
    error.textContent = message;
    error.hidden = false;
  };

  const applyFormNode = ctx.main.querySelector('[data-apply-form]');
  if (applyFormNode) {
    applyFormNode.addEventListener('submit', async event => {
      event.preventDefault();
      const submit = applyFormNode.querySelector('[type="submit"]');
      if (submit.disabled) return;
      const data = new FormData(applyFormNode);
      const shopName = String(data.get('shopName') || '').trim();
      if (!shopName) return fail(applyFormNode, '店铺名不能为空。');
      submit.disabled = true;
      try {
        await api('/api/trade/providers/apply', {
          method: 'POST',
          body: {
            shopName,
            shopIntro: String(data.get('shopIntro') || '').trim(),
            applyReason: String(data.get('applyReason') || '').trim(),
          },
        });
      } catch (failure) {
        submit.disabled = false;
        return fail(applyFormNode, errorText(failure));
      }
      if (ctx.signal.aborted) return;
      toast('申请已提交，等待管理员审核');
      refresh();
    });
  }

  const shopFormNode = ctx.main.querySelector('[data-shop-form]');
  if (shopFormNode) {
    shopFormNode.addEventListener('submit', async event => {
      event.preventDefault();
      const submit = shopFormNode.querySelector('[type="submit"]');
      if (submit.disabled) return;
      const data = new FormData(shopFormNode);
      const shopName = String(data.get('shopName') || '').trim();
      if (!shopName) return fail(shopFormNode, '店铺名不能为空。');
      submit.disabled = true;
      try {
        await api('/api/trade/providers/me', {
          method: 'PUT',
          body: {shopName, shopIntro: String(data.get('shopIntro') || '').trim()},
        });
      } catch (failure) {
        submit.disabled = false;
        return fail(shopFormNode, errorText(failure));
      }
      if (ctx.signal.aborted) return;
      toast('店铺资料已保存');
      refresh();
    });
  }

  for (const form of ctx.main.querySelectorAll('[data-slot-form]')) {
    form.addEventListener('submit', async event => {
      event.preventDefault();
      const submit = form.querySelector('[type="submit"]');
      if (submit.disabled) return;
      const postId = form.dataset.slotForm;
      const start = form.elements.startAt.value;
      const end = form.elements.endAt.value;
      if (!start || !end) return fail(form, '请填写开始和结束时间。');
      // datetime-local 给的是分钟精度，补上秒才是后端认的 ISO 本地时间
      const startAt = start.length === 16 ? `${start}:00` : start;
      const endAt = end.length === 16 ? `${end}:00` : end;
      if (!(new Date(end) > new Date(start))) return fail(form, '结束时间必须晚于开始时间。');
      submit.disabled = true;
      try {
        await api(`/api/trade/services/${encodeURIComponent(postId)}/slots`, {
          method: 'POST', body: {startAt, endAt},
        });
      } catch (failure) {
        submit.disabled = false;
        return fail(form, errorText(failure));
      }
      if (ctx.signal.aborted) return;
      toast('档期已添加');
      refresh();
    });
  }

  for (const button of ctx.main.querySelectorAll('[data-close-slot]')) {
    button.addEventListener('click', async () => {
      if (button.disabled) return;
      button.disabled = true;
      try {
        await api(`/api/trade/services/${encodeURIComponent(button.dataset.post)}/slots/${encodeURIComponent(button.dataset.closeSlot)}`,
          {method: 'DELETE'});
      } catch (failure) {
        button.disabled = false;
        toast(errorText(failure));
        return;
      }
      if (ctx.signal.aborted) return;
      toast('档期已关闭');
      refresh();
    });
  }
}

/**
 * 店铺主页。
 *
 * <p>封面用一张固定的工坊插画而不是随机图：店铺页要表达的是「同一个平台上的手艺人」，
 * 每位服务者各配一张风格不同的封面，反而会让页面像是素材拼盘。
 */
async function storePage(ctx, userId) {
  if (!userId) {
    await ctx.show(`<section class="market-page"><div class="empty"><h1>找不到这家店铺</h1>
      <a class="button secondary" href="#/services">回到技能服务</a></div></section>`);
    return;
  }
  let store;
  try {
    store = await api('/api/trade/providers/' + encodeURIComponent(userId), {signal: ctx.signal});
  } catch (error) {
    if (ctx.signal.aborted) return;
    await ctx.show(`<section class="market-page">
      <div class="empty"><h1>这家店铺暂时不可访问</h1>
        <p>${esc(errorText(error))}</p>
        <a class="button secondary" href="#/services">回到技能服务</a></div>
    </section>`);
    return;
  }
  if (ctx.signal.aborted) return;
  const provider = store.provider || {};
  const services = Array.isArray(store.services) ? store.services : [];
  const rating = provider.showScore ? repute(provider.creditScore) : '暂无评分';

  await ctx.show(`
    <section class="market-page store-page">
      ${link('services', '← 返回技能服务', 'market-back')}
      <header class="store-hero">
        <img class="store-hero-cover" src="/assets/store-cover.jpg" alt="" width="1200" height="367">
        <div class="store-hero-body">
          <span class="store-avatar" aria-hidden="true">${imageUrl(store.avatar)
            ? `<img src="${esc(imageUrl(store.avatar))}" alt="">`
            : esc(Array.from(store.nickname || '同学')[0])}</span>
          <div class="store-identity">
            <p class="provider-status-kicker">${icon('check', 13)} 已通过校内服务者认证</p>
            <h1>${esc(provider.shopName || '同学的服务铺')}</h1>
            <p class="muted">${esc(provider.shopIntro || '这位同学还没有写店铺简介。')}</p>
            <p class="store-owner">店主 <a href="${href('reviews', provider.userId)}">${esc(store.nickname || '同学')}</a>
              · 开店于 ${esc(store.providerSince ? fullFormat.format(new Date(store.providerSince)).slice(0, 10) : '—')}</p>
          </div>
          <div class="store-actions">
            <a class="button secondary" href="${href('messages', provider.userId)}">${icon('chat', 16)}私信店主</a>
            <a class="button quiet" href="${href('reviews', provider.userId)}">查看评价</a>
          </div>
        </div>
      </header>

      <dl class="store-stats">
        <div><dt>口碑分</dt><dd>${esc(rating)}<small>${provider.showScore ? `（${provider.reviewCount || 0} 条评价）` : '（评价不足）'}</small></dd></div>
        <div><dt>履约分</dt><dd>${esc(fulfil(provider.fulfilPoints))}</dd></div>
        <div><dt>完成订单</dt><dd>${store.completedOrders || 0}</dd></div>
        <div><dt>在售服务</dt><dd>${store.serviceCount || 0}</dd></div>
      </dl>

      <section class="store-services">
        <div class="provider-section-head"><h2>在售服务</h2>
          <span class="muted">按档期预约，一次一项</span></div>
        ${services.length
          ? `<div class="store-grid">${services.map(service => `<a class="store-card" href="${href('trade', service.id)}">
              <span class="store-card-cat">${esc(service.category)}</span>
              <strong class="store-card-title">${esc(service.title)}</strong>
              <span class="store-card-desc">${esc(service.description || '')}</span>
              <span class="store-card-foot">
                <strong class="market-price">${esc(money(service.price))}</strong>
                <small>${service.nextSlot
                  ? `最近可约 ${esc(slotLabel(service.nextSlot))}`
                  : '暂无可约时段'}</small>
              </span>
              <span class="store-card-count">${service.openSlotCount || 0} 个时段可约</span>
            </a>`).join('')}</div>`
          : `<div class="provider-empty">
              <img src="/assets/store-empty.jpg" alt="" width="320" height="241" loading="lazy">
              <div>
                <strong>这家店暂时没有上架的服务</strong>
                <p class="muted">可以先私信问问店主什么时候有空，或者去看看其他服务者。</p>
                <a class="button secondary" href="#/services">浏览技能服务</a>
              </div>
            </div>`}
      </section>
    </section>`);
  ctx.setSection?.('bounties');
}

function link(route, label, className, ...args) {
  return `<a class="${className}" href="${href(route, ...args)}">${label}</a>`;
}

export async function renderProvider(ctx) {
  if (ctx.route === 'store') return storePage(ctx, ctx.args[0]);
  return providerHome(ctx);
}
