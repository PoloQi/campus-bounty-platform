import { api, esc, money, dateTime, toast, errorText, routeHref } from './core.js';

const caseStatuses = {
  OPEN: '已受理', EVIDENCE: '举证中', VOTING: '自愿评审中',
  VERDICT: '裁决待执行', RESOLVED: '已结案', WITHDRAWN: '已撤回', ESCALATED: '待管理员处理',
};

const stageNames = { L1: '规则自动裁决', L2: '校园小法庭', L3: '管理员复核', L4: '教师终审' };

const reasonNames = {
  NOT_DELIVERED: '未按时交付', MISMATCH: '内容与描述不符', QUALITY: '质量问题',
  OFF_PLATFORM: '引导私下交易', OTHER: '其他',
};

const evidenceTypes = { STATEMENT: '文字陈述', IMAGE: '图片', FILE: '文件', CHAT: '聊天快照' };
const voteNames = { BUYER: '支持买家', SELLER: '支持卖家' };
const rewardNames = { GRANTED: '返现已到账', DAILY_CAPPED: '今日返现已达上限' };

const partyLabel = (view, role) => role === 'BUYER' ? view.buyerLabel : role === 'SELLER' ? view.sellerLabel : '—';

function evidenceList(view) {
  const items = view.evidences || [];
  if (!items.length) {
    return '<p class="empty">双方都还没有提交证据。</p>';
  }
  return items.map((item, index) => `
    <article class="dispute-evidence">
      <header>
        <strong>${esc(partyLabel(view, item.party))}</strong>
        <span class="muted">${esc(evidenceTypes[item.type] || item.type)} · ${esc(dateTime(item.createdAt))}</span>
      </header>
      ${item.content ? `<p>${esc(item.content)}</p>` : ''}
      ${item.url ? `<a href="${esc(item.url)}" target="_blank" rel="noopener">查看附件 ${index + 1}</a>` : ''}
    </article>`).join('');
}

function evidenceForm() {
  return `<form class="dispute-form" data-evidence-form>
    <p class="jury-privacy-note">证据可能在小法庭裁决后匿名公示 3 天。请勿在文字、图片或文件中写入真实姓名、联系方式等个人信息。</p>
    <label class="field"><span>证据类型</span>
      <select name="type">
        <option value="STATEMENT">文字陈述</option>
        <option value="IMAGE">图片</option>
        <option value="FILE">文件</option>
        <option value="CHAT">聊天快照</option>
      </select>
    </label>
    <label class="field"><span>陈述内容（选择"文字陈述"时必填）</span>
      <textarea name="content" rows="3" maxlength="500" placeholder="说明事实经过，不超过 500 字"></textarea>
    </label>
    <label class="field"><span>附件地址（图片/文件必填，先上传后粘贴链接）</span>
      <input name="url" maxlength="300" placeholder="https://...">
    </label>
    <p class="form-error" role="alert" hidden></p>
    <div class="market-actions"><button class="button" type="submit">提交证据</button></div>
  </form>`;
}

function verdictPanel(view) {
  if (view.status !== 'RESOLVED') return '';
  return `<section class="panel dispute-verdict">
    <h2>裁决结果</h2>
    ${view.verdictSummary ? `<p>${esc(view.verdictSummary)}</p>` : '<p class="muted">本案无资金拆分记录。</p>'}
    ${view.voteSummary ? `<p class="muted">${esc(view.voteSummary)}</p>` : ''}
  </section>`;
}

async function caseDetail(ctx, id) {
  const view = await api('/api/trade/cases/' + encodeURIComponent(id), {signal: ctx.signal});
  let myTask = null;
  if (!view.participant) {
    const tasks = await api('/api/jury/tasks', {signal: ctx.signal}).catch(() => []);
    myTask = tasks.find(item => String(item.caseId) === String(view.id)) || null;
  }
  const closed = view.status === 'RESOLVED' || view.status === 'WITHDRAWN';
  if (!await ctx.show(`
    <section class="market-page">
      ${view.participant
        ? `<a class="market-back" href="${esc(routeHref('orders', 'buyer'))}">← 返回我的交易</a>`
        : `<a class="market-back" href="#/jury/mine">← 返回我的评审</a>`}
      <div class="page-head">
        <div><h1>争议案件 #${esc(view.id)}</h1>
          <p class="muted">${esc(stageNames[view.stage] || view.stage)} · ${esc(reasonNames[view.reasonCode] || view.reasonCode)}</p>
        </div>
        <span class="market-status">${esc(caseStatuses[view.status] || view.status)}</span>
      </div>
      <div class="market-detail">
        <div class="stack">
          <section class="panel market-detail-card">
            <h2>案件信息</h2>
            <dl class="market-summary-facts">
              <div><dt>争议金额</dt><dd>${esc(money(view.amount))}</dd></div>
              <div><dt>买方</dt><dd>${esc(view.buyerLabel)}${view.myRole === 'BUYER' ? '（我）' : ''}</dd></div>
              <div><dt>卖方</dt><dd>${esc(view.sellerLabel)}${view.myRole === 'SELLER' ? '（我）' : ''}</dd></div>
              <div><dt>申请人</dt><dd>${esc(partyLabel(view, view.appellantParty))}</dd></div>
              <div><dt>受理时间</dt><dd>${esc(dateTime(view.createdAt))}</dd></div>
              ${view.respondDeadline && view.status === 'EVIDENCE'
                ? `<div><dt>举证截止</dt><dd>${esc(dateTime(view.respondDeadline))}</dd></div>` : ''}
              ${view.voteDeadline && view.status === 'VOTING'
                ? `<div><dt>投票截止</dt><dd>${esc(dateTime(view.voteDeadline))}</dd></div>` : ''}
            </dl>
            <p class="market-description">${esc(view.reason)}</p>
          </section>
          <section class="panel market-detail-card">
            <h2>证据与陈述</h2>
            <div class="dispute-evidence-list">${evidenceList(view)}</div>
            ${view.canSubmitEvidence ? evidenceForm() : '<p class="muted">举证期已结束，证据不再接受补充。</p>'}
          </section>
          ${verdictPanel(view)}
        </div>
        <aside class="panel market-summary">
          <p class="market-card-meta">案件说明</p>
          <p class="muted">投票期间双方身份已脱敏，任何一方都看不到实时票数。</p>
          ${myTask ? `<div class="dispute-vote">
            <p class="market-card-meta">作为陪审员投票</p>
            <label class="field"><span>评审理由（必填）</span><textarea data-legacy-reason rows="5" required></textarea></label>
            <button class="button" type="button" data-vote="BUYER">支持买家 · 全额退款</button>
            <button class="button secondary" type="button" data-vote="SELLER">支持卖家 · 全额放款</button>
            <p class="muted">投票一经提交不可修改。</p>
          </div>` : ''}
          ${view.participant && view.status === 'EVIDENCE'
            ? `<button class="button quiet" type="button" data-withdraw>撤回争议</button>` : ''}
          ${closed ? '' : `<a class="button secondary" href="${esc(routeHref('order', view.orderId))}">查看订单</a>`}
        </aside>
      </div>
    </section>`)) return;

  bindEvidence(ctx, view);
  bindVote(ctx, view, myTask);
  const withdraw = ctx.main.querySelector('[data-withdraw]');
  withdraw?.addEventListener('click', async () => {
    if (!window.confirm('撤回后订单会恢复到争议前的状态，确定撤回？')) return;
    withdraw.disabled = true;
    try {
      await api('/api/trade/cases/' + encodeURIComponent(view.id) + '/withdraw', {method: 'POST'});
      toast('已撤回争议');
      ctx.refresh();
    } catch (failure) {
      withdraw.disabled = false;
      toast(errorText(failure));
    }
  });
}

function bindEvidence(ctx, view) {
  const form = ctx.main.querySelector('[data-evidence-form]');
  if (!form) return;
  const error = form.querySelector('[role="alert"]');
  const submit = form.querySelector('[type="submit"]');
  form.addEventListener('submit', async event => {
    event.preventDefault();
    if (submit.disabled) return;
    const type = form.elements.type.value;
    const content = form.elements.content.value.trim();
    const url = form.elements.url.value.trim();
    const fail = message => { error.textContent = message; error.hidden = false; };
    if (type === 'STATEMENT' && !content) return fail('文字陈述不能为空。');
    if (type !== 'STATEMENT' && !url) return fail('请填写附件地址。');
    error.hidden = true;
    submit.disabled = true;
    try {
      await api('/api/trade/cases/' + encodeURIComponent(view.id) + '/evidence', {
        method: 'POST', body: {type, content: content || null, url: url || null},
      });
      toast('证据已提交');
      ctx.refresh();
    } catch (failure) {
      submit.disabled = false;
      fail(errorText(failure));
    }
  });
}

function bindVote(ctx, view, myTask) {
  if (!myTask) return;
  const buttons = ctx.main.querySelectorAll('[data-vote]');
  buttons.forEach(button => button.addEventListener('click', async () => {
    if (button.disabled) return;
    const reason = ctx.main.querySelector('[data-legacy-reason]')?.value.trim();
    if (!reason) {
      toast('请填写评审理由');
      return;
    }
    const vote = button.dataset.vote;
    const label = vote === 'BUYER' ? '支持买家（全额退款）' : '支持卖家（全额放款）';
    if (!window.confirm(`确认${label}？投票提交后不可修改。`)) return;
    buttons.forEach(item => { item.disabled = true; });
    try {
      await api('/api/jury/tasks/' + encodeURIComponent(myTask.taskId) + '/vote', {
        method: 'POST', body: {vote, reason},
      });
      toast('投票已提交，感谢参与评审');
      ctx.refresh();
    } catch (failure) {
      buttons.forEach(item => { item.disabled = false; });
      toast(errorText(failure));
    }
  }));
}

function juryTabs(active) {
  return `<nav class="jury-tabs" aria-label="小法庭页面">
    ${[['hall', '待评案件'], ['mine', '我的评审'], ['public', '结果公示']].map(([key, label]) =>
      `<a href="#/jury/${key}" ${active === key ? 'aria-current="page"' : ''}>${label}</a>`).join('')}
  </nav>`;
}

function juryShell(active, content) {
  return `<section class="market-page jury-page">
    <div class="page-head jury-heading">
      <div><p class="jury-kicker">CAMPUS COMMON COURT</p><h1>评审小法庭</h1>
        <p class="muted">自愿参与、独立判断、匿名公示。评审不是义务，也不向任何人派发任务。</p></div>
    </div>
    ${juryTabs(active)}
    ${content}
  </section>`;
}

async function juryHall(ctx) {
  const [eligibility, cases] = await Promise.all([
    api('/api/jury/eligibility', {signal: ctx.signal}),
    api('/api/jury/cases/open', {signal: ctx.signal}),
  ]);
  const rows = cases.length ? cases.map(item => `
    <a class="market-card market-order-row jury-case-row" href="#/jury/case/${encodeURIComponent(item.caseId)}">
      <span class="market-status">待评审</span>
      <div class="market-card-body">
        <strong>案件 #${esc(item.caseId)} · ${esc(reasonNames[item.reasonCode] || item.reasonCode)}</strong>
        <p class="muted">争议金额 ${esc(money(item.amount))} · 截止 ${esc(dateTime(item.voteDeadline))}</p>
        <p class="jury-case-summary">${esc(item.reason)}</p>
      </div>
      <span class="market-card-arrow">去评审 →</span>
    </a>`).join('') : `<div class="jury-empty"><strong>此刻没有等你判断的案件</strong><p>新的争议进入小法庭后，会出现在这里。</p></div>`;
  await ctx.show(juryShell('hall', `
    <section class="jury-reward-banner ${eligibility.eligible ? '' : 'is-ineligible'}">
      <div><span class="jury-seal" aria-hidden="true">评</span><div>
        <strong>${esc(eligibility.message)}</strong>
        <p>每次有效评审返现 ${esc(money(eligibility.rewardAmount))}，每日最多 ${esc(money(eligibility.dailyRewardCap))}。</p>
      </div></div>
      <span>今日剩余返现额度 <strong>${esc(money(eligibility.remainingRewardAmount))}</strong></span>
    </section>
    <p class="jury-rule-line">任一方获得 3 票即形成结果 · 截止未达 3 票转管理员复核 · 投票前看不到票数与他人理由</p>
    <div class="market-list">${rows}</div>`));
}

async function myReviews(ctx) {
  const reviews = await api('/api/jury/cases/mine', {signal: ctx.signal});
  const rows = reviews.length ? reviews.map(item => {
    const target = item.caseStatus === 'VOTING' ? `#/jury/case/${item.caseId}`
      : ['VERDICT', 'RESOLVED'].includes(item.caseStatus) ? `#/jury/public/${item.caseId}` : '';
    return `<article class="jury-review-card">
      <header><div><strong>案件 #${esc(item.caseId)} · ${esc(reasonNames[item.reasonCode] || item.reasonCode || '争议评审')}</strong>
        <p class="muted">${esc(dateTime(item.votedAt))} · ${esc(money(item.amount))}</p></div>
        <span class="market-status">${esc(caseStatuses[item.caseStatus] || item.caseStatus || '已提交')}</span></header>
      <p><span class="jury-vote-chip">${esc(voteNames[item.vote] || '待投票')}</span></p>
      ${item.reason ? `<p class="jury-reason-text">${esc(item.reason)}</p>` : ''}
      <footer><span>${esc(rewardNames[item.rewardStatus] || '历史评审记录')}${item.rewardAmount != null ? ` · ${esc(money(item.rewardAmount))}` : ''}</span>
        ${target ? `<a href="${esc(target)}">查看案件 →</a>` : ''}</footer>
    </article>`;
  }).join('') : '<div class="jury-empty"><strong>你还没有提交评审</strong><p>从待评案件中选择你关心且有事实依据的案件。</p></div>';
  await ctx.show(juryShell('mine', `<div class="jury-review-grid">${rows}</div>`));
}

async function publicCases(ctx) {
  const cases = await api('/api/jury/public-cases', {signal: ctx.signal});
  const rows = cases.length ? cases.map(item => `
    <a class="market-card market-order-row jury-public-row" href="#/jury/public/${encodeURIComponent(item.caseId)}">
      <span class="market-status">公示中</span>
      <div class="market-card-body"><strong>案件 #${esc(item.caseId)} · ${esc(reasonNames[item.reasonCode] || item.reasonCode)}</strong>
        <p class="muted">${esc(item.verdictSummary)} · ${esc(item.voteSummary)}</p>
        <p class="muted">公示至 ${esc(dateTime(item.publicUntil))}</p></div>
      <span class="market-card-arrow">查看事实与理由 →</span>
    </a>`).join('') : '<div class="jury-empty"><strong>当前没有公示中的案件</strong><p>小法庭裁决自动复核后公示 3 天，过期自动撤下。</p></div>';
  await ctx.show(juryShell('public', `
    <p class="jury-rule-line">只展示“买家 A / 卖家 B / 评审员序号”，不公开任何账号身份。公示包含双方全部举证和完整评审理由。</p>
    <div class="market-list">${rows}</div>`));
}

async function juryCaseDetail(ctx, id) {
  const view = await api('/api/jury/cases/' + encodeURIComponent(id), {signal: ctx.signal});
  if (!await ctx.show(juryShell('hall', `
    <a class="market-back" href="#/jury/hall">← 返回待评案件</a>
    <div class="page-head"><div><h1>匿名案件 #${esc(view.caseId)}</h1>
      <p class="muted">${esc(reasonNames[view.reasonCode] || view.reasonCode)} · ${esc(money(view.amount))}</p></div>
      <span class="market-status">${esc(caseStatuses[view.caseStatus] || view.caseStatus)}</span></div>
    <div class="market-detail">
      <div class="stack">
        <section class="panel market-detail-card"><h2>争议事实</h2><p class="market-description">${esc(view.reason)}</p>
          <p class="muted">评审截止：${esc(dateTime(view.voteDeadline))}</p></section>
        <section class="panel market-detail-card"><h2>双方证据与陈述</h2>
          <div class="dispute-evidence-list">${evidenceList(view)}</div></section>
      </div>
      <aside class="panel market-summary jury-vote-panel">
        <p class="market-card-meta">独立评审</p>
        <p class="muted">投票前不会展示其他人的选择和理由。提交即占用一个评审席位，不可修改。</p>
        ${view.canVote ? `<form data-jury-vote-form>
          <label class="field"><span>评审理由（必填，不限字数）</span>
            <textarea name="reason" rows="7" required placeholder="请说明你依据哪些事实和证据支持这一方"></textarea></label>
          <p class="jury-privacy-note">理由将在裁决后匿名公示 3 天，请勿写入真实姓名、联系方式等信息。</p>
          <p class="form-error" role="alert" hidden></p>
          <button class="button" type="submit" data-vote="BUYER">支持买家 · 全额退款</button>
          <button class="button secondary" type="submit" data-vote="SELLER">支持卖家 · 全额放款</button>
        </form>` : `<p class="jury-privacy-note">本案当前不能继续投票。${view.myVote ? `你的选择：${esc(voteNames[view.myVote])}` : ''}</p>`}
      </aside>
    </div>`))) return;
  bindJuryVote(ctx, view);
}

function bindJuryVote(ctx, view) {
  const form = ctx.main.querySelector('[data-jury-vote-form]');
  if (!form) return;
  form.addEventListener('submit', async event => {
    event.preventDefault();
    const reason = form.elements.reason.value.trim();
    const vote = event.submitter?.dataset.vote;
    const error = form.querySelector('[role="alert"]');
    if (!reason) {
      error.textContent = '请填写评审理由。';
      error.hidden = false;
      return;
    }
    if (!vote) return;
    const buttons = [...form.querySelectorAll('[type="submit"]')];
    buttons.forEach(button => { button.disabled = true; });
    error.hidden = true;
    try {
      const result = await api('/api/jury/cases/' + encodeURIComponent(view.caseId) + '/vote', {
        method: 'POST', body: {vote, reason},
      });
      toast(result.rewardStatus === 'GRANTED'
        ? `评审已提交，${money(result.rewardAmount)} 返现已到账`
        : '评审已提交；今日返现额度已用完');
      ctx.go('jury', 'mine');
    } catch (failure) {
      buttons.forEach(button => { button.disabled = false; });
      error.textContent = errorText(failure);
      error.hidden = false;
    }
  });
}

async function publicCaseDetail(ctx, id) {
  const view = await api('/api/jury/public-cases/' + encodeURIComponent(id), {signal: ctx.signal});
  const reviews = (view.reviews || []).map(review => `
    <article class="jury-public-review">
      <header><strong>${esc(review.reviewerLabel)}</strong><span class="jury-vote-chip">${esc(voteNames[review.vote] || review.vote)}</span></header>
      <p class="jury-reason-text">${esc(review.reason)}</p>
      <span class="muted">${esc(dateTime(review.votedAt))}</span>
    </article>`).join('');
  await ctx.show(juryShell('public', `
    <a class="market-back" href="#/jury/public">← 返回结果公示</a>
    <div class="page-head"><div><h1>案件 #${esc(view.caseId)} · 匿名评审结果</h1>
      <p class="muted">公示至 ${esc(dateTime(view.publicUntil))}</p></div><span class="market-status">公示中</span></div>
    <section class="jury-verdict-hero"><span>最终评审</span><strong>${esc(view.verdictSummary)}</strong><p>${esc(view.voteSummary)}</p></section>
    <div class="stack">
      <section class="panel market-detail-card"><h2>争议说明</h2><p class="market-description">${esc(view.reason)}</p></section>
      <section class="panel market-detail-card"><h2>双方全部举证</h2><div class="dispute-evidence-list">${evidenceList(view)}</div></section>
      <section class="panel market-detail-card"><h2>评审员理由</h2><div class="jury-public-reviews">${reviews || '<p class="empty">没有可公示的评审理由。</p>'}</div></section>
    </div>`));
}

export async function renderDispute(ctx) {
  switch (ctx.route) {
    case 'case': return caseDetail(ctx, ctx.args[0]);
    case 'jury':
      if (ctx.args[0] === 'case') return juryCaseDetail(ctx, ctx.args[1]);
      if (ctx.args[0] === 'public' && ctx.args[1]) return publicCaseDetail(ctx, ctx.args[1]);
      if (ctx.args[0] === 'mine') return myReviews(ctx);
      if (ctx.args[0] === 'public') return publicCases(ctx);
      return juryHall(ctx);
  }
}
