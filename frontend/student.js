import {
  api, dateTime, errorText, esc, icon, imageUrl, money, routeHref,
  toast, uploadImage
} from './core.js';
import {openReport} from './communication.js';

const accountNav = [
  ['profile', 'users', '个人资料'],
  ['personal', 'grid', '个人中心'],
  ['wallet', 'wallet', '我的钱包'],
  ['reviews', 'star', '收到的评价']
];

const activityNav = [
  ['orders', 'published', 'ticket', '我发布的', '查看我发布的悬赏和技能服务。'],
  ['orders', 'buyer', 'wallet', '我发的订单', '跟进我发布的悬赏和买到的服务。'],
  ['orders', 'seller', 'check', '我接的单', '处理我接取的悬赏和售出的服务。'],
  ['personal', 'posts', 'chat', '我的帖子', '查看我在社区分享过的内容。']
];

const logTypes = {
  RECHARGE: '充值入账',
  FREEZE: '冻结',
  UNFREEZE: '解冻',
  PAY: '托管结算',
  INCOME: '收入'
};

const accountNames = { AVAILABLE: '可用', FROZEN: '冻结' };

const paymentStatuses = { CREATED: '待支付', PAID: '已支付', CLOSED: '已关闭', FAILED: '支付失败' };

// 与后端 WalletProperties 默认值保持一致，只用于界面提示，真正的拦截在后端。
const RECHARGE_SINGLE_LIMIT = 500;
const RECHARGE_DAILY_LIMIT = 2000;

class StudentValidationError extends Error {}

function accountLayout(current, title, description, content, action = '') {
  return `
    <header class="page-head">
      <div><h1>${title}</h1><p class="muted">${description}</p></div>${action}
    </header>
    <div class="student-layout">
      <nav class="panel student-nav" aria-label="个人中心">
        ${accountNav.map(([page, glyph, label]) => `
          <a href="${routeHref(page)}"${page === current ? ' aria-current="page"' : ''}>
            ${icon(glyph, 18)}<span>${label}</span>
          </a>`).join('')}
      </nav>
      <div class="student-content stack">${content}</div>
    </div>`;
}

function attachForm(form, submit) {
  const button = form.querySelector('[type="submit"]');
  const feedback = form.querySelector('[role="alert"]');
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (button.disabled) return;
    const label = button.textContent;
    feedback.hidden = true;
    button.disabled = true;
    button.textContent = '正在提交…';
    try {
      await submit(Object.fromEntries(new FormData(form)));
    } catch (error) {
      if (!form.isConnected) return;
      feedback.textContent = error instanceof StudentValidationError ? error.message : errorText(error);
      feedback.hidden = false;
      feedback.focus();
    } finally {
      button.disabled = false;
      button.textContent = label;
    }
  });
}

function formError() {
  return '<p class="form-error" role="alert" tabindex="-1" hidden></p>';
}

function avatarMarkup(avatar, name) {
  const image = imageUrl(avatar);
  return image
    ? `<img class="student-avatar" width="68" height="68" src="${esc(image)}" alt="头像预览">`
    : `<span class="student-avatar" aria-label="默认头像">${esc(Array.from(name || '同')[0])}</span>`;
}

async function renderProfile(ctx) {
  const profile = await api('/api/users/me', { signal: ctx.signal });
  const name = profile.nickname || profile.username;
  const content = `
    <section class="panel student-profile">
      <div class="student-identity">
        <div data-profile-avatar>${avatarMarkup(profile.avatar, name)}</div>
        <div><h2>${esc(name)}</h2><p class="muted">@${esc(profile.username)} · ${profile.role === 'ADMIN' ? '管理员' : '学生'}</p></div>
      </div>
      <form class="fields">
        <div class="field">
          <label for="student-avatar-file">头像图片</label>
          <div class="student-avatar-controls">
            <input id="student-avatar-file" type="file" accept=".jpg,.jpeg,.png,.gif,.webp"
              aria-describedby="student-avatar-hint">
            <button type="button" class="button quiet" data-avatar-remove>移除头像</button>
          </div>
          <span class="muted" id="student-avatar-hint">支持 JPG、PNG、GIF 和 WebP，单张最大 5 MB。</span>
        </div>
        <div class="student-form-pair">
          <label class="field">昵称
            <input name="nickname" maxlength="30" value="${esc(profile.nickname ?? '')}" autocomplete="nickname">
          </label>
          <label class="field">联系方式
            <input name="contact" maxlength="60" value="${esc(profile.contact ?? '')}" placeholder="选填">
          </label>
        </div>
        <label class="field">个人简介
          <textarea name="bio" maxlength="200" rows="4" placeholder="介绍一下自己">${esc(profile.bio ?? '')}</textarea>
        </label>
        ${formError()}
        <div class="student-form-actions">
          <button class="button" type="submit">保存资料</button>
          <button class="button quiet" type="button" data-student-signout>退出登录</button>
        </div>
      </form>
    </section>`;
  if (!await ctx.show(accountLayout('profile', '个人资料', '编辑头像、昵称、简介和联系方式。', content))) return;

  const form = ctx.main.querySelector('form');
  const file = form.querySelector('#student-avatar-file');
  const preview = ctx.main.querySelector('[data-profile-avatar]');
  let avatar = profile.avatar || '';
  let objectUrl = '';
  function releasePreview() {
    if (objectUrl) URL.revokeObjectURL(objectUrl);
    objectUrl = '';
  }
  ctx.signal.addEventListener('abort', releasePreview, { once: true });
  file.addEventListener('change', () => {
    releasePreview();
    const selected = file.files[0];
    const invalid = selected && (!/\.(jpe?g|png|gif|webp)$/i.test(selected.name) ||
      !selected.size || selected.size > 5 * 1024 * 1024);
    file.setCustomValidity(invalid ? '请选择不超过 5 MB 的 JPG、PNG、GIF 或 WebP 图片。' : '');
    if (selected && !invalid) {
      objectUrl = URL.createObjectURL(selected);
      preview.innerHTML = `<img class="student-avatar" width="68" height="68" src="${esc(objectUrl)}" alt="待保存的头像">`;
      return;
    }
    preview.innerHTML = avatarMarkup(avatar, name);
    if (invalid) file.reportValidity();
  });
  form.querySelector('[data-avatar-remove]').addEventListener('click', () => {
    releasePreview();
    avatar = '';
    file.value = '';
    file.setCustomValidity('');
    preview.innerHTML = avatarMarkup('', name);
  });
  form.querySelector('[data-student-signout]').addEventListener('click', ctx.signOut);
  attachForm(form, async fields => {
    const selected = file.files[0];
    file.disabled = true;
    const remove = form.querySelector('[data-avatar-remove]');
    remove.disabled = true;
    try {
      if (selected) {
        avatar = await uploadImage(selected, ctx.signal);
        file.value = '';
        releasePreview();
        preview.innerHTML = avatarMarkup(avatar, name);
      }
      const saved = await api('/api/users/me', {
        method: 'PUT', signal: ctx.signal,
        body: { nickname: fields.nickname.trim(), contact: fields.contact.trim(), bio: fields.bio.trim(), avatar }
      });
      if (!form.isConnected) return;
      ctx.updateUser(saved);
      toast('个人资料已保存。');
      ctx.refresh();
    } finally {
      file.disabled = false;
      remove.disabled = false;
    }
  });
}

async function renderPersonal(ctx) {
  if (ctx.args[0] === 'posts') {
    const posts = await api('/api/community/posts/mine', { signal: ctx.signal });
    const rows = posts.map(post => `
      <li class="student-item">
        <div><p class="student-post-copy">${esc(post.content)}</p>
          <p class="muted">${esc(dateTime(post.createdAt))} · ${esc(post.likeCount)} 赞 · ${esc(post.commentCount)} 条评论</p>
        </div>
        ${post.status === 'VISIBLE'
          ? `<a class="button quiet" href="${routeHref('post', post.id)}">查看帖子</a>`
          : '<span class="badge">已删除</span>'}
      </li>`).join('');
    const content = `<section class="panel student-list">
      ${rows ? `<ul>${rows}</ul>` : '<p class="empty">你还没有发布过社区帖子。</p>'}
    </section>`;
    await ctx.show(accountLayout('personal', '我的帖子', '查看自己发布的社区帖子及状态。', content,
      `<a class="button secondary" href="${routeHref('personal')}">返回个人中心</a>`));
    return;
  }
  const content = `<div class="student-activity">${activityNav.map(([page, tab, glyph, label, description]) => `
    <a class="panel student-activity-link" href="${routeHref(page, tab)}">
      <span class="student-glyph">${icon(glyph, 23)}</span>
      <span><strong>${label}</strong><span class="muted">${description}</span></span>
      ${icon('arrow', 19)}
    </a>`).join('')}</div>`;
  await ctx.show(accountLayout('personal', '个人中心', '查看交易进度、管理发布内容和个人资料。', content));
}

function ledgerAmount(log) {
  return (Number(log.amount) > 0 ? '+' : '') + esc(money(log.amount));
}

function ledgerOrder(log) {
  return log.orderId == null ? '—' : `<a href="${routeHref('order', log.orderId)}">#${esc(log.orderId)}</a>`;
}

function ledgerAccount(log) {
  return esc(accountNames[log.account] || '可用');
}

function ledgerFrozen(log) {
  return log.frozenAfter == null ? '—' : esc(money(log.frozenAfter));
}

function renderLedger(logs) {
  if (!logs.length) return '<p class="empty">暂无资金流水。充值或交易后，明细会显示在这里。</p>';
  return `<div class="student-table-wrap" tabindex="0" role="region" aria-label="资金流水明细">
    <table class="student-table">
      <thead><tr><th scope="col">类型</th><th scope="col">账户</th><th scope="col">金额变动</th>
        <th scope="col">变动后可用</th><th scope="col">变动后冻结</th>
        <th scope="col">备注</th><th scope="col">关联订单</th><th scope="col">时间</th></tr></thead>
      <tbody>${logs.map(log => `
        <tr>
          <td><span class="badge">${esc(logTypes[log.type] || log.type)}</span></td>
          <td>${ledgerAccount(log)}</td>
          <td class="${Number(log.amount) > 0 ? 'student-credit' : ''}">${ledgerAmount(log)}</td>
          <td>${esc(money(log.balanceAfter))}</td>
          <td>${ledgerFrozen(log)}</td>
          <td>${esc(log.remark || '—')}</td>
          <td>${ledgerOrder(log)}</td>
          <td>${esc(dateTime(log.createdAt))}</td>
        </tr>`).join('')}</tbody>
    </table></div>
    <ul class="student-ledger-list">${logs.map(log => `
      <li>
        <div class="student-ledger-line"><span class="badge">${esc(logTypes[log.type] || log.type)}</span><strong class="${Number(log.amount) > 0 ? 'student-credit' : ''}">${ledgerAmount(log)}</strong></div>
        <p class="muted">${esc(dateTime(log.createdAt))} · ${ledgerAccount(log)}账户</p>
        <dl>
          <div><dt>变动后可用</dt><dd>${esc(money(log.balanceAfter))}</dd></div>
          <div><dt>变动后冻结</dt><dd>${ledgerFrozen(log)}</dd></div>
          <div><dt>关联订单</dt><dd>${ledgerOrder(log)}</dd></div>
        </dl>
        ${log.remark ? `<p class="muted">${esc(log.remark)}</p>` : ''}
      </li>`).join('')}</ul>`;
}

function paymentOrderList(orders) {
  if (!orders.length) return '<p class="empty">还没有充值单。发起一次充值后，支付单会显示在这里。</p>';
  return `<div class="student-table-wrap" tabindex="0" role="region" aria-label="充值支付单">
    <table class="student-table">
      <thead><tr><th scope="col">支付单号</th><th scope="col">金额</th><th scope="col">状态</th>
        <th scope="col">渠道流水号</th><th scope="col">创建时间</th><th scope="col">支付时间</th></tr></thead>
      <tbody>${orders.map(order => `
        <tr>
          <td class="student-mono">${esc(order.orderNo)}</td>
          <td>${esc(money(order.amount))}</td>
          <td><span class="badge">${esc(paymentStatuses[order.status] || order.status)}</span></td>
          <td class="student-mono">${esc(order.channelTxnId || '—')}</td>
          <td>${esc(dateTime(order.createdAt))}</td>
          <td>${esc(order.paidAt ? dateTime(order.paidAt) : '—')}</td>
        </tr>`).join('')}</tbody>
    </table></div>`;
}

function newIdempotencyKey() {
  const uuid = globalThis.crypto?.randomUUID?.();
  return uuid || `k-${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

async function renderWallet(ctx) {
  const options = { signal: ctx.signal };
  const [wallet, logs, orders] = await Promise.all([
    api('/api/wallet', options),
    api('/api/wallet/logs', options),
    api('/api/wallet/recharge/orders', options).catch(() => []),
  ]);
  const content = `
    <div class="student-balances">
      <div class="panel student-balance student-balance-available">
        <span>${icon('wallet', 21)} 可用余额</span><strong data-student-balance>${esc(money(wallet.balance))}</strong>
      </div>
      <div class="panel student-balance">
        <span>${icon('clock', 21)} 冻结金额</span><strong data-student-frozen>${esc(money(wallet.frozen))}</strong>
        <small class="muted">交易进行中或争议未结时，赏金在这里托管，双方都动不了。</small>
      </div>
    </div>
    <section class="panel student-recharge">
      <h2>充值</h2>
      <p class="muted">先创建支付单，再模拟支付网关回调。回调到达前余额不变；同一张单重复回调也只入账一次。
        单笔上限 ¥${RECHARGE_SINGLE_LIMIT}，单日累计上限 ¥${RECHARGE_DAILY_LIMIT}。</p>
      <form class="fields">
        <label class="field">充值金额（元）
          <input name="amount" type="number" min="0.01" step="0.01" max="${RECHARGE_SINGLE_LIMIT}"
            inputmode="decimal" placeholder="0.00" required>
        </label>
        ${formError()}
        <button class="button" type="submit">创建支付单</button>
      </form>
      <div data-payment-slot></div>
    </section>
    <section class="panel student-ledger">
      <h2>充值支付单</h2><div data-payment-orders>${paymentOrderList(orders)}</div>
    </section>
    <section class="panel student-ledger">
      <h2>资金流水</h2><div data-student-ledger>${renderLedger(logs)}</div>
    </section>`;
  if (!await ctx.show(accountLayout('wallet', '我的钱包', '查看余额、交易冻结金额及资金流水。', content))) return;
  const form = ctx.main.querySelector('form');
  const slot = ctx.main.querySelector('[data-payment-slot]');
  const orderBox = ctx.main.querySelector('[data-payment-orders]');
  const balance = ctx.main.querySelector('[data-student-balance]');
  const frozen = ctx.main.querySelector('[data-student-frozen]');
  const ledger = ctx.main.querySelector('[data-student-ledger]');

  async function refreshWallet() {
    const [latest, latestLogs, latestOrders] = await Promise.all([
      api('/api/wallet', options),
      api('/api/wallet/logs', options),
      api('/api/wallet/recharge/orders', options).catch(() => []),
    ]);
    if (balance.isConnected) balance.textContent = money(latest.balance);
    if (frozen.isConnected) frozen.textContent = money(latest.frozen);
    if (ledger.isConnected) ledger.innerHTML = renderLedger(latestLogs);
    if (orderBox.isConnected) orderBox.innerHTML = paymentOrderList(latestOrders);
  }

  function showPendingPayment(order) {
    slot.innerHTML = `<div class="student-payment">
      <p><strong>支付单已创建</strong> <span class="student-mono">${esc(order.orderNo)}</span></p>
      <p class="muted">金额 ${esc(money(order.amount))} · 有效期至 ${esc(dateTime(order.expireAt))}。此刻余额尚未变动，等待支付回调。</p>
      <div class="student-payment-actions">
        <button class="button" type="button" data-pay>模拟支付成功</button>
        <button class="button quiet" type="button" data-pay-repeat>再投递一次回调</button>
      </div>
      <p class="student-payment-status muted" data-pay-status hidden></p>
      <p class="form-error" role="alert" tabindex="-1" hidden></p>
    </div>`;
    const feedback = slot.querySelector('[role="alert"]');
    const status = slot.querySelector('[data-pay-status]');
    const primary = slot.querySelector('[data-pay]');
    const repeatButton = slot.querySelector('[data-pay-repeat]');
    const payOnce = async repeat => {
      if (primary.disabled && repeatButton.disabled) return;
      feedback.hidden = true;
      primary.disabled = true;
      repeatButton.disabled = true;
      try {
        await api('/api/wallet/recharge/orders/' + encodeURIComponent(order.orderNo) + '/mock-pay',
          { method: 'POST', signal: ctx.signal });
        await refreshWallet();
        if (!slot.isConnected) return;
        if (repeat) {
          status.textContent = '同一支付单第二次回调：余额没有再次增加，幂等生效。';
          toast('重复回调已投递，余额未变化。');
        } else {
          status.textContent = '支付成功，余额已入账。可以再点一次「再投递一次回调」验证幂等。';
          primary.textContent = '已支付';
          toast('支付成功，余额已入账。');
        }
        status.hidden = false;
        repeatButton.disabled = false;
      } catch (error) {
        if (!slot.isConnected) return;
        feedback.textContent = errorText(error);
        feedback.hidden = false;
        feedback.focus();
        primary.disabled = false;
        repeatButton.disabled = false;
      }
    };
    primary.addEventListener('click', () => payOnce(false));
    repeatButton.addEventListener('click', () => payOnce(true));
  }

  attachForm(form, async ({ amount }) => {
    if (!/^(\d{1,8}(\.\d{1,2})?|\.\d{1,2})$/.test(amount) || Number(amount) <= 0) {
      throw new StudentValidationError('请输入大于 0 且最多两位小数的金额。');
    }
    const order = await api('/api/wallet/recharge/orders', {
      method: 'POST',
      body: { amount: Number(amount) },
      headers: { 'Idempotency-Key': newIdempotencyKey() },
      signal: ctx.signal,
    });
    if (!slot.isConnected) return;
    form.reset();
    showPendingPayment(order);
  });
}

async function renderReviews(ctx) {
  const id = ctx.args[0] || ctx.user.id;
  if (!/^[1-9]\d*$/.test(String(id))) throw new Error('用户不存在。');
  const mine = String(id) === String(ctx.user.id);
  const options = {signal: ctx.signal};
  const [reviews, peer] = await Promise.all([
    api('/api/reviews/user/' + encodeURIComponent(id), options),
    mine ? null : api('/api/users/' + encodeURIComponent(id) + '/summary', options),
  ]);
  const rows = reviews.map(review => `
    <li class="student-item"><div><p class="student-post-copy">${esc(review.content)}</p>
      <p class="muted">同学 #${esc(review.fromUserId)} · ${esc(dateTime(review.createdAt))}</p>
    </div>${mine ? `<a class="button quiet" href="${routeHref('order', review.orderId)}">查看订单</a>` : ''}
    </li>`).join('');
  const content = `<section class="panel student-list">
    ${rows ? `<ul>${rows}</ul>` : '<p class="empty">暂无已完成订单的互评记录。</p>'}
  </section>`;
  if (mine) {
    await ctx.show(accountLayout('reviews', '收到的评价', '来自已完成订单的交易评价。', content));
    return;
  }
  const name = peer.nickname || `同学 #${id}`;
  if (!await ctx.show(`
    <header class="page-head"><div><h1>${esc(name)} 的评价</h1><p class="muted">来自已完成订单的交易评价。</p></div>
      <div class="student-head-actions">
        <a class="button quiet" href="#/credit/${esc(id)}">查看信用</a>
        <button class="button quiet" type="button" data-report-user>举报用户</button>
      </div></header>
    ${content}`)) return;
  ctx.main.querySelector('[data-report-user]').addEventListener('click', () => openReport('USER', peer.id));
}

export async function renderStudent(ctx) {
  switch (ctx.route) {
    case 'profile': return renderProfile(ctx);
    case 'personal': return renderPersonal(ctx);
    case 'wallet': return renderWallet(ctx);
    case 'reviews': return renderReviews(ctx);
  }
}
