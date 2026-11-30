import {api, esc, dateTime} from './core.js';

const TIER_LABELS = {
  EXCELLENT: ['履约充分', '可同时接 5 单，单笔发布上限 800 元，可参与评审'],
  GOOD: ['履约良好', '可同时接 3 单，单笔发布上限 100 元，可参与评审'],
  LIMITED: ['需要留意', '可同时接 2 单，单笔发布上限 50 元，暂不参与评审'],
  SEVERE: ['接近受限', '同时只能接 1 单，单笔发布上限 30 元，暂不参与评审'],
  BLOCKED: ['已受限', '同时只能接 1 单且仅限 20 元以下，大厅不展示其挂单'],
};

const EVENT_LABELS = {
  ON_TIME: '按时交付', EARLY: '提前完成', LIABLE: '判责扣分', TRAINING: '培训/志愿加分',
  RESET: '月度重置', REVERSAL: '改判冲正', JURY: '参与评审', JURY_AGREE: '评审与终局一致',
};

/** 平台内评价，不是金融征信——文案上不留「信用/征信」的歧义 */
function stars(value) {
  const score = Number(value || 0);
  return `<span class="credit-stars" role="img" aria-label="${score} 分">${'★'.repeat(score)}${'☆'.repeat(5 - score)}</span>`;
}

function headline(credit) {
  if (!credit.showScore) {
    return `<div class="credit-unscored">
      <strong>暂无评分</strong>
      <p class="muted">有效评价不足，先看完成记录：已完成 ${Number(credit.ordersCompleted) || 0} 单。</p>
    </div>`;
  }
  return `<div class="credit-score">
    <strong>${esc(credit.creditScore)}</strong>${stars(Math.round(Number(credit.creditScore)))}
    <p class="muted">${Number(credit.reviewCount) || 0} 条计分评价 · 平台内评价分，不代表任何金融信用</p>
  </div>`;
}

function fulfilBlock(credit) {
  const [label, note] = TIER_LABELS[credit.fulfilTier] || ['未评级', ''];
  const points = credit.fulfilPoints == null ? '—' : Number(credit.fulfilPoints).toFixed(1);
  return `<section class="panel credit-card">
    <h2>履约分</h2>
    <p class="credit-points"><strong>${points}</strong><span>/ 12 分 · ${label}</span></p>
    <div class="credit-meter" aria-hidden="true"><span style="width:${Math.max(0, Math.min(100, Number(points) / 12 * 100))}%"></span></div>
    <p class="muted">${esc(note)}</p>
    <p class="muted">每月 1 日重置为 12 分，历史扣分保留在明细里可追溯。</p>
  </section>`;
}

function statsBlock(credit) {
  // 没测到就写「暂无」，不让空值显示成 0% 或 100%
  const onTime = credit.ontimeRate == null ? '暂无' : `${Number(credit.ontimeRate)}%`;
  const disputes = credit.disputeRate == null ? '暂无' : `${Number(credit.disputeRate)}%`;
  return `<section class="panel credit-card">
    <h2>交易记录</h2>
    <dl class="credit-facts">
      <div><dt>已完成订单</dt><dd>${Number(credit.ordersCompleted) || 0} 单</dd></div>
      <div><dt>准时率</dt><dd>${esc(onTime)}</dd></div>
      <div><dt>纠纷率</dt><dd>${esc(disputes)}</dd></div>
    </dl>
  </section>`;
}

function eventsBlock(events) {
  if (!events.length) return '<p class="muted">还没有履约分变动记录。</p>';
  return `<ul class="credit-events">${events.map(event => `<li>
    <span class="credit-event-label">${esc(EVENT_LABELS[event.eventType] || event.eventType)}</span>
    <strong class="${Number(event.delta) < 0 ? 'down' : Number(event.delta) > 0 ? 'up' : 'flat'}">
      ${Number(event.delta) > 0 ? '+' : ''}${Number(event.delta).toFixed(1)}</strong>
    <span class="muted">→ ${Number(event.scoreAfter).toFixed(1)} · ${esc(dateTime(event.createdAt))}</span>
    ${event.note ? `<p class="muted">${esc(event.note)}</p>` : ''}
  </li>`).join('')}</ul>`;
}

export async function renderCredit(ctx) {
  const id = ctx.args[0] || ctx.user.id;
  if (!/^[1-9]\d*$/.test(String(id))) throw new Error('用户不存在。');
  const mine = String(id) === String(ctx.user.id);
  const [credit, reviews] = await Promise.all([
    api('/api/users/' + encodeURIComponent(id) + '/credit', {signal: ctx.signal}),
    api('/api/reviews/user/' + encodeURIComponent(id), {signal: ctx.signal}),
  ]);
  const wall = reviews.map(review => `
    <li class="student-item"><div>
      <p class="student-post-copy">
        ${review.scored ? stars(review.score) : '<span class="credit-unscored-tag">未评星</span>'}
        ${(review.tags || []).map(tag => `<span class="credit-tag">${esc(tag)}</span>`).join('')}
      </p>
      <p class="muted">${esc(review.content || '对方只打了星级。')}</p>
      ${review.appendContent ? `<p class="muted">追加：${esc(review.appendContent)}</p>` : ''}
      ${review.reply ? `<p class="muted">回复：${esc(review.reply)}</p>` : ''}
      ${(review.images || []).length ? `<div class="credit-review-images">${review.images.map(url =>
        `<img src="${esc(url)}" alt="评价配图">`).join('')}</div>` : ''}
      <p class="muted">${esc(review.fromNickname || ('同学 #' + review.fromUserId))} · ${esc(dateTime(review.createdAt))}</p>
    </div></li>`).join('');

  const content = `<section class="panel credit-card">
    ${headline(credit)}
  </section>
  <div class="credit-pair">
    ${fulfilBlock(credit)}
    ${statsBlock(credit)}
  </div>
  <section class="panel credit-card">
    <h2>同学评价</h2>
    ${wall ? `<ul class="credit-wall">${wall}</ul>` : '<p class="muted">暂无评价。</p>'}
  </section>
  ${mine ? `<section class="panel credit-card"><h2>我的履约分明细</h2>${eventsBlock(credit.recentEvents || [])}</section>` : ''}`;

  const name = credit.nickname || `同学 #${id}`;
  await ctx.show(`
    <header class="page-head">
      <div><h1>${esc(name)} 的信用</h1><p class="muted">平台内评价与履约记录，不涉及任何金融征信。</p></div>
      ${mine ? '' : `<a class="button quiet" href="${esc('#/reviews/' + id)}">只看评价</a>`}
    </header>
    <div class="credit-layout">${content}</div>`);
}
