import { api, esc, money, dateTime, errorText, icon, toast, imageUrl } from './core.js';

// 达人榜是「可被邀请的人」，等级文案按履约档位给荣誉称呼，不复用信用页的权益说明
const TIER_LABELS = {
  EXCELLENT: '金牌达人', GOOD: '银牌达人', LIMITED: '铜牌达人',
  SEVERE: '见习达人', BLOCKED: '已受限',
};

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
  const remaining = Math.max(0, 3 - done);
  const filters = chips.length ? `<nav class="taker-category-bar" aria-label="按擅长分类筛选">
    <a href="${boardHref('')}" ${category ? '' : 'aria-current="page"'}>全部</a>
    ${chips.map(name => `<a href="${boardHref(name)}" ${name === category ? 'aria-current="page"' : ''}>${esc(name)}</a>`).join('')}
  </nav>` : '';
  if (!await ctx.show(`
    <section class="market-page taker-page">
      <div class="page-head">
        <div><h1>悬赏达人榜</h1>
          <p class="muted">按口碑分排序，入选需完成 3 单并获得 4 条计分评价。平台内评价，不代表金融信用。</p></div>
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
                <p>${category ? '换个分类看看，或者直接去大厅发布悬赏。' : '完成 3 单并获得 4 条计分评价后，会按口碑分出现在这里。'}</p>
              </div>
              <div class="taker-empty-actions">
                <a class="button" href="#/bounties">去接第一单</a>
                <a class="button secondary" href="#/credit/${esc(ctx.user.id)}">查看我的信用</a>
              </div>
            </div>
            <dl class="taker-progress">
              <div>
                <dt>完成订单</dt>
                <dd>${done}<small>/ 3</small></dd>
                <span class="taker-segments" aria-hidden="true">${Array.from({length: 3}, (_, index) => `<i class="${index < done ? 'is-on' : ''}"></i>`).join('')}</span>
              </div>
              <div>
                <dt>计分评价</dt>
                <dd>${reviews}<small>/ 4</small></dd>
                <span class="taker-segments" aria-hidden="true">${Array.from({length: 4}, (_, index) => `<i class="${index < reviews ? 'is-on' : ''}"></i>`).join('')}</span>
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
      <label class="field"><span>分类</span><input name="category" maxlength="30" required value="${esc((taker.categories || [])[0] || '跑腿')}"></label>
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

async function invites(ctx) {
  const list = await api('/api/trade/invites/mine', {signal: ctx.signal});
  if (!await ctx.show(`
    <section class="market-page">
      <div class="page-head">
        <div><h1>收到的邀请</h1><p class="muted">别人指定你来接的悬赏。</p></div>
        <a class="button secondary" href="#/takers">去达人榜</a>
      </div>
      ${Array.isArray(list) && list.length
        ? `<div class="invite-list">${list.map(inviteCard).join('')}</div>`
        : '<div class="empty">暂时没有收到定向邀请。<a class="button secondary" href="#/takers">去达人榜看看</a></div>'}
    </section>`)) return;
  ctx.setSection?.('takers');
}

function inviteCard(invite) {
  const open = invite.postStatus === 'OPEN' && invite.orderStatus === 'PENDING';
  const action = open
    ? `<a class="button" href="#/trade/${invite.postId}">去接单</a>`
    : invite.orderId
      ? `<a class="button secondary" href="#/order/${invite.orderId}">查看订单</a>`
      : '';
  const status = open ? '待接单' : invite.postStatus === 'OPEN' ? '已结束' : '已锁定或关闭';
  return `<article class="panel invite-card">
    <div><h2>${esc(invite.title)}</h2>
      <p class="muted">来自 ${esc(invite.publisherNickname)} · ${esc(invite.category)} · ${esc(status)}</p></div>
    <strong class="market-price">${esc(money(invite.price))}</strong>
    <p class="muted">接单截止 ${esc(dateTime(invite.deadline))}</p>
    ${action}
  </article>`;
}