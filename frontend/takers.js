import { api, esc, money, dateTime, errorText, icon, toast, imageUrl } from './core.js';
import { publishCategories } from './marketplace.js';

// 达人榜是「可被邀请的人」，等级文案按履约档位给荣誉称呼，不复用信用页的权益说明
const TIER_LABELS = {
  EXCELLENT: '金牌达人', GOOD: '银牌达人', LIMITED: '铜牌达人',
  SEVERE: '见习达人', BLOCKED: '已受限',
};

// 与后端 CreditProperties.takerMinOrders / takerMinReviews 保持一致
const TAKER_MIN_ORDERS = 2;
const TAKER_MIN_REVIEWS = 2;

const boardHref = category => '#/takers' + (category ? '?' + new URLSearchParams({category}) : '');

export async function renderTakers(ctx) {
  return ctx.route === 'invites' ? invites(ctx) : board(ctx);
}

async function board(ctx) {
  const category = (ctx.query.get('category') ?? '').trim();
  const query = category ? '?category=' + encodeURIComponent(category) : '';
  const [takers, unfiltered, credit] = await Promise.all([
    api('/api/credit/takers' + query, {signal: ctx.signal}),
    // 分类 chips 需要「全量榜单的分类集合」，否则筛完一次就再也切不回去
    category ? api('/api/credit/takers', {signal: ctx.signal}).catch(() => null) : Promise.resolve(null),
    api('/api/users/' + encodeURIComponent(ctx.user.id) + '/credit', {signal: ctx.signal}).catch(() => null),
  ]);
  if (!Array.isArray(takers)) throw new Error('达人榜数据格式不正确。');
  const chips = [...new Set(((unfiltered || takers).flatMap(taker => taker.categories || [])))]
    .slice(0, 10);
  const currentUserId = Number(ctx.user.id);
  const done = Number(credit?.ordersCompleted) || 0;
  const reviews = Number(credit?.reviewCount) || 0;
  const remaining = Math.max(0, TAKER_MIN_ORDERS - done);
  const filters = chips.length ? `<nav class="taker-category-bar" aria-label="按擅长分类筛选">
    <a href="${boardHref('')}" ${category ? '' : 'aria-current="page"'}>全部</a>
    ${chips.map(name => `<a href="${boardHref(name)}" ${name === category ? 'aria-current="page"' : ''}>${esc(name)}</a>`).join('')}
  </nav>` : '';
  if (!await ctx.show(`
    <section class="market-page taker-page">
      <div class="page-head">
        <div><h1>悬赏达人榜</h1>
          <p class="muted">按口碑分排序，入选需完成 ${TAKER_MIN_ORDERS} 单并获得 ${TAKER_MIN_REVIEWS} 条计分评价。平台内评价，不代表金融信用。</p></div>
        <a class="button secondary" href="#/invites">收到的邀请</a>
      </div>
      ${filters}
      ${takers.length
        ? `<div class="taker-grid">${takers.map(taker => card(taker, currentUserId)).join('')}</div>`
        : `<div class="taker-empty">
            <div class="taker-empty-head">
              <span class="taker-empty-mark">${icon('star', 26)}</span>
              <div class="taker-empty-copy">
                <h2>${category ? `暂时没有擅长「${esc(category)}」的达人` : remaining ? `还差 ${remaining} 单就能上榜` : '再攒几条评价就能上榜'}</h2>
                <p>${category ? '换个分类看看，或者直接去大厅发布悬赏。' : `完成 ${TAKER_MIN_ORDERS} 单并获得 ${TAKER_MIN_REVIEWS} 条计分评价后，会按口碑分出现在这里。`}</p>
              </div>
              <div class="taker-empty-actions">
                <a class="button" href="#/bounties">去接第一单</a>
                <a class="button secondary" href="#/credit/${esc(ctx.user.id)}">查看我的信用</a>
              </div>
            </div>
            <dl class="taker-progress">
              <div>
                <dt>完成订单</dt>
                <dd>${done}<small>/ ${TAKER_MIN_ORDERS}</small></dd>
                <span class="taker-segments" aria-hidden="true">${Array.from({length: TAKER_MIN_ORDERS}, (_, index) => `<i class="${index < done ? 'is-on' : ''}"></i>`).join('')}</span>
              </div>
              <div>
                <dt>计分评价</dt>
                <dd>${reviews}<small>/ ${TAKER_MIN_REVIEWS}</small></dd>
                <span class="taker-segments" aria-hidden="true">${Array.from({length: TAKER_MIN_REVIEWS}, (_, index) => `<i class="${index < reviews ? 'is-on' : ''}"></i>`).join('')}</span>
              </div>
            </dl>
          </div>`}
    </section>`)) return;
  ctx.setSection?.('takers');
  ctx.main.querySelectorAll('[data-invite-id]').forEach(button => {
    button.addEventListener('click', () => {
      const taker = takers.find(item => String(item.userId) === button.dataset.inviteId);
      if (taker) inviteDialog(ctx, taker);
    });
  });
}

function card(taker, currentUserId) {
  const score = Number(taker.creditScore || 0);
  const rounded = Math.round(score);
  const stars = '★'.repeat(Math.max(0, rounded)) + '☆'.repeat(Math.max(0, 5 - rounded));
  const categories = (taker.categories || [])
    .map(category => `<span class="credit-tag">${esc(category)}</span>`)
    .join('') || '<span class="muted">暂无成交分类</span>';
  const avatar = taker.avatar
    ? `<img class="taker-avatar" src="${esc(imageUrl(taker.avatar))}" alt="">`
    : `<span class="taker-avatar taker-avatar-fallback">${esc((taker.nickname || '同学').slice(0, 1))}</span>`;
  const own = Number(taker.userId) === currentUserId;
  const active = Number(taker.activeOrders) || 0;
  const limit = Number(taker.concurrentLimit) || 0;
  const recent = Number(taker.recentCompleted30d) || 0;
  const invitable = taker.invitable !== false;
  const action = own ? '<p class="muted">这是你</p>'
    : invitable
      ? `<button class="button" type="button" data-invite-id="${taker.userId}">邀请接单</button>`
      : `<button class="button secondary" type="button" disabled aria-disabled="true">暂不可邀</button>
         <p class="muted taker-capacity-note">接单已满 ${active}/${limit} 单，等 TA 完成一单后再来</p>`;
  return `<article class="panel taker-card">
    <span class="taker-rank${taker.rank <= 3 ? ' top' : ''}">#${taker.rank}</span>
    <div class="taker-head">${avatar}<div>
      <a class="taker-name" href="#/credit/${taker.userId}">${esc(taker.nickname)}</a>
      <p class="muted">${esc(TIER_LABELS[taker.fulfilTier] || '达人')}</p>
    </div></div>
    <p class="taker-score"><strong>${esc(score.toFixed(2))}</strong><span class="credit-stars">${stars}</span></p>
    <dl class="taker-stats">
      <div><dt>完成</dt><dd>${Number(taker.ordersCompleted) || 0} 单</dd></div>
      <div><dt>近 30 天</dt><dd>${recent} 单</dd></div>
      <div><dt>在途</dt><dd>${active}/${limit}</dd></div>
    </dl>
    <p class="muted taker-meta">准时率 ${taker.ontimeRate == null ? '暂无' : esc(Number(taker.ontimeRate).toFixed(1) + '%')}
      · 最近活跃 ${esc(taker.lastActiveAt ? dateTime(taker.lastActiveAt) : '暂无记录')}</p>
    <div class="taker-categories">${categories}</div>
    ${action}
  </article>`;
}

function inviteDialog(ctx, taker) {
  const categoryOptions = publishCategories.BOUNTY;
  const preferredCategory = (taker.categories || [])
    .find(category => categoryOptions.includes(category)) || categoryOptions[0];
  const dialog = document.createElement('dialog');
  dialog.className = 'market-dialog';
  dialog.setAttribute('aria-labelledby', 'taker-invite-title');
  dialog.innerHTML = `<form class="stack">
    <h2 id="taker-invite-title">邀请 ${esc(taker.nickname)} 接单</h2>
    <p class="muted">发布后将托管赏金，且只有 TA 能接单；TA 不接时你可以取消并全额解冻。</p>
    <label class="field"><span>标题</span><input name="title" maxlength="80" required></label>
    <label class="field"><span>需求描述</span><textarea name="description" rows="4" maxlength="1000" required></textarea></label>
    <div class="fields">
      <label class="field"><span>赏金（元）</span><input name="price" type="number" min="0.01" step="0.01" required></label>
      <label class="field"><span>分类</span><select name="category" required>${categoryOptions.map(category => `<option value="${esc(category)}"${category === preferredCategory ? ' selected' : ''}>${esc(category)}</option>`).join('')}</select></label>
    </div>
    <label class="field"><span>交接地址（选填）</span><input name="address" maxlength="100"></label>
    <label class="field"><span>接单截止时间</span><input name="deadline" type="datetime-local" required></label>
    <p class="form-error" role="alert" hidden></p>
    <div class="market-actions">
      <button class="button secondary" type="button" data-close>返回</button>
      <button class="button" type="submit">发布邀请</button>
    </div>
  </form>`;
  ctx.main.append(dialog);
  dialog.showModal();

  const form = dialog.querySelector('form');
  const error = form.querySelector('[role="alert"]');
  const submit = form.querySelector('[type="submit"]');
  form.querySelector('[data-close]').addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => dialog.remove());

  form.addEventListener('submit', async event => {
    event.preventDefault();
    error.hidden = true;
    submit.disabled = true;
    try {
      const payload = Object.fromEntries(new FormData(form));
      payload.inviteeId = Number(taker.userId);
      payload.price = Number(payload.price);
      payload.title = payload.title.trim();
      payload.category = payload.category.trim();
      payload.description = payload.description.trim();
      payload.address = (payload.address || '').trim();
      if (![payload.title, payload.category, payload.description].every(Boolean)) {
        throw new Error('请填写标题、分类和描述。');
      }
      if (!(new Date(payload.deadline).getTime() > Date.now())) {
        form.elements.deadline.focus();
        throw new Error('接单截止时间必须晚于当前时间。');
      }
      if (payload.deadline.length === 16) payload.deadline += ':00';
      const postId = await api('/api/trade/invites', {
        method: 'POST',
        headers: {'Idempotency-Key': crypto.randomUUID()},
        body: payload,
      });
      dialog.close();
      toast('邀请已发出');
      ctx.go('trade', postId);
    } catch (failure) {
      if (ctx.signal.aborted) return;
      error.textContent = errorText(failure);
      error.hidden = false;
    } finally {
      submit.disabled = false;
    }
  });
}

const INVITE_STATES = {
  PENDING: '待回应', ACCEPTED: '已接受', REJECTED: '已拒绝', EXPIRED: '已过期', WITHDRAWN: '已撤回',
};

/** 历史定向帖没有 invite_status，退回帖子状态推断，而不是显示「未知」 */
function inviteStateLabel(invite) {
  if (invite.inviteStatus) return INVITE_STATES[invite.inviteStatus] || invite.inviteStatus;
  if (invite.orderStatus === 'PENDING' && invite.postStatus === 'OPEN') return '待回应';
  if (invite.postStatus === 'LOCKED') return '已接受';
  return '已结束';
}

const inviteTime = value => value ? dateTime(value) : '—';

async function invites(ctx) {
  const box = ctx.query.get('box') === 'sent' ? 'sent' : 'received';
  const [list, quota] = await Promise.all([
    api('/api/trade/invites/mine?box=' + box, {signal: ctx.signal}),
    api('/api/trade/invites/quota', {signal: ctx.signal}).catch(() => null),
  ]);
  const rows = Array.isArray(list) ? list : [];
  const tab = (key, label) => `<a href="#/invites${key === 'sent' ? '?box=sent' : ''}" ${
    box === key ? 'aria-current="page"' : ''}>${label}</a>`;
  const quotaLine = box === 'sent' && quota
    ? `<p class="invite-quota">今日邀请 ${quota.used}/${quota.limit} 次，剩余 ${quota.remaining} 次（${inviteTime(quota.resetAt)} 重置）</p>`
    : '';
  if (!await ctx.show(`
    <section class="market-page">
      <div class="page-head">
        <div><h1>定向邀请</h1><p class="muted">邀请是「问你要不要接」，可以忽略，不影响信用；资金在你接单之前一直托管在发布者那边。</p></div>
        <a class="button secondary" href="#/takers">去达人榜</a>
      </div>
      <nav class="jury-tabs invite-box-tabs" aria-label="邀请分类">
        ${tab('received', '收到的')}${tab('sent', '我发出的')}
      </nav>
      ${quotaLine}
      ${rows.length
        ? `<div class="invite-list">${rows.map(invite => inviteCard(invite, box)).join('')}</div>`
        : `<div class="empty">${box === 'sent'
            ? '你还没有发出过定向邀请。<a class="button secondary" href="#/takers">去达人榜发起</a>'
            : '暂时没有收到定向邀请。<a class="button secondary" href="#/takers">去达人榜看看</a>'}</div>`}
    </section>`)) return;
  ctx.setSection?.('takers');
  bindInviteActions(ctx, rows, box);
}

function inviteCard(invite, box) {
  const state = inviteStateLabel(invite);
  const pending = invite.inviteStatus === 'PENDING'
    || (!invite.inviteStatus && invite.postStatus === 'OPEN' && invite.orderStatus === 'PENDING');
  const unread = box === 'received' && pending && !invite.read;
  const who = box === 'sent'
    ? `发给 ${esc(invite.inviteeNickname || ('同学 #' + invite.inviteeId))}`
    : `来自 ${esc(invite.publisherNickname)}`;
  const actions = [];
  if (box === 'received' && pending && invite.orderId) {
    actions.push(`<button class="button" type="button" data-accept="${invite.orderId}">接单</button>`);
    actions.push(`<button class="button secondary" type="button" data-reject="${invite.orderId}">拒绝</button>`);
    actions.push(`<a class="button quiet" href="#/trade/${invite.postId}">看详情</a>`);
  } else if (box === 'sent' && pending && invite.orderId) {
    actions.push(`<button class="button secondary" type="button" data-withdraw="${invite.orderId}">撤回邀请</button>`);
  } else if (invite.orderId) {
    actions.push(`<a class="button secondary" href="#/order/${invite.orderId}">查看订单</a>`);
  }
  return `<article class="panel invite-card${unread ? ' is-unread' : ''}" data-post-id="${invite.postId}" data-order-id="${invite.orderId || ''}">
    <div>
      <h2>${unread ? '<span class="invite-dot" aria-label="未读"></span>' : ''}${esc(invite.title)}</h2>
      <p class="muted">${who} · ${esc(invite.category)} · <span class="invite-state" data-state="${esc(invite.inviteStatus || '')}">${esc(state)}</span></p>
      <p class="muted">${box === 'sent' ? '邀请' : '接单'}截止 ${inviteTime(invite.deadline)}${invite.expireAt ? ` · 邀请有效期至 ${inviteTime(invite.expireAt)}` : ''}${box === 'sent' ? ` · ${invite.read ? '已读' : '未读'}` : ''}</p>
    </div>
    <strong class="market-price">${esc(money(invite.price))}</strong>
    <div class="invite-actions">${actions.join('')}</div>
  </article>`;
}

function bindInviteActions(ctx, rows, box) {
  const main = ctx.main;
  // 打开收件箱即视为已读：让「谁看过」对发布者有意义，又不逼迫被邀请人点进详情
  if (box === 'received') {
    rows.filter(invite => !invite.read && invite.inviteStatus === 'PENDING')
      .slice(0, 20)
      .forEach(invite => {
        api('/api/trade/invites/posts/' + encodeURIComponent(invite.postId) + '/read', {method: 'POST'})
          .then(() => {
            const card = main.querySelector(`[data-post-id="${invite.postId}"]`);
            card?.classList.remove('is-unread');
            card?.querySelector('.invite-dot')?.remove();
          })
          .catch(() => { /* 已读只是体验细节，失败不打扰用户 */ });
      });
  }
  main.querySelectorAll('[data-accept]').forEach(button => {
    button.addEventListener('click', async () => {
      button.disabled = true;
      try {
        await api('/api/trade/orders/' + encodeURIComponent(button.dataset.accept) + '/accept', {method: 'POST'});
        toast('已接单，赏金仍在托管中');
        ctx.refresh();
      } catch (failure) {
        button.disabled = false;
        toast(errorText(failure));
      }
    });
  });
  main.querySelectorAll('[data-reject]').forEach(button => {
    button.addEventListener('click', () => rejectDialog(ctx, button.dataset.reject));
  });
  main.querySelectorAll('[data-withdraw]').forEach(button => {
    button.addEventListener('click', async () => {
      if (!window.confirm('撤回后赏金立即解冻退回，对方会收到通知。确定撤回？')) return;
      button.disabled = true;
      try {
        await api('/api/trade/invites/orders/' + encodeURIComponent(button.dataset.withdraw) + '/withdraw', {method: 'POST'});
        toast('邀请已撤回，赏金已解冻');
        ctx.refresh();
      } catch (failure) {
        button.disabled = false;
        toast(errorText(failure));
      }
    });
  });
}

function rejectDialog(ctx, orderId) {
  const dialog = document.createElement('dialog');
  dialog.className = 'market-dialog';
  dialog.setAttribute('aria-label', '拒绝邀请');
  dialog.innerHTML = `<form class="stack">
    <h2>拒绝这条邀请？</h2>
    <p class="muted">拒绝不会影响你的信用分，也不会产生任何处罚。赏金会立即解冻退回发布者。</p>
    <label class="comm-check"><input type="checkbox" name="block"> 不再接收这位同学的邀请</label>
    <p class="form-error" role="alert" hidden></p>
    <div class="market-actions">
      <button class="button secondary" type="button" data-close>取消</button>
      <button class="button" type="submit">确认拒绝</button>
    </div>
  </form>`;
  ctx.main.append(dialog);
  dialog.showModal();
  const form = dialog.querySelector('form');
  const error = form.querySelector('[role="alert"]');
  const submit = form.querySelector('[type="submit"]');
  dialog.querySelector('[data-close]').addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => dialog.remove());
  form.addEventListener('submit', async event => {
    event.preventDefault();
    error.hidden = true;
    submit.disabled = true;
    try {
      await api('/api/trade/invites/orders/' + encodeURIComponent(orderId) + '/reject', {
        method: 'POST',
        body: {block: Boolean(form.elements.block.checked)},
      });
      dialog.close();
      toast('已拒绝邀请，赏金已解冻');
      ctx.refresh();
    } catch (failure) {
      submit.disabled = false;
      error.textContent = errorText(failure);
      error.hidden = false;
    }
  });
}