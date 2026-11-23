import { api, esc, money, dateTime, toast, errorText, routeHref } from './core.js';

const caseStatuses = {
  OPEN: '已受理', EVIDENCE: '举证中', VOTING: '陪审投票中',
  VERDICT: '待复核', RESOLVED: '已结案', WITHDRAWN: '已撤回', ESCALATED: '待管理员处理',
};

const stageNames = { L1: '规则自动裁决', L2: '校园小法庭', L3: '管理员复核', L4: '教师终审' };

const reasonNames = {
  NOT_DELIVERED: '未按时交付', MISMATCH: '内容与描述不符', QUALITY: '质量问题',
  OFF_PLATFORM: '引导私下交易', OTHER: '其他',
};

const evidenceTypes = { STATEMENT: '文字陈述', IMAGE: '图片', FILE: '文件', CHAT: '聊天快照' };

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
  // 非参与方只可能是陪审员或管理员，这里查一下是否有待投任务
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
        : `<a class="market-back" href="#/jury">← 返回陪审任务</a>`}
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
    const vote = button.dataset.vote;
    const label = vote === 'BUYER' ? '支持买家（全额退款）' : '支持卖家（全额放款）';
    if (!window.confirm(`确认${label}？投票提交后不可修改。`)) return;
    buttons.forEach(item => { item.disabled = true; });
    try {
      await api('/api/jury/tasks/' + encodeURIComponent(myTask.taskId) + '/vote', {
        method: 'POST', body: {vote},
      });
      toast('投票已提交，感谢参与评审');
      ctx.refresh();
    } catch (failure) {
      buttons.forEach(item => { item.disabled = false; });
      toast(errorText(failure));
    }
  }));
}

async function juryTasks(ctx) {
  const tasks = await api('/api/jury/tasks', {signal: ctx.signal});
  const rows = tasks.length ? tasks.map(task => `
    <a class="market-order-row" href="${esc(routeHref('case', task.caseId))}">
      <span class="market-status">待投</span>
      <div>
        <strong>案件 #${esc(task.caseId)} · ${esc(reasonNames[task.reasonCode] || task.reasonCode)}</strong>
        <p class="muted">争议金额 ${esc(money(task.amount))} · 截止 ${esc(dateTime(task.expireAt))}</p>
      </div>
      <span class="market-card-arrow">→</span>
    </a>`).join('') : '<p class="empty">当前没有待你评审的案件。被抽中时会收到通知。</p>';
  if (!await ctx.show(`
    <section class="market-page">
      <div class="page-head">
        <div><h1>陪审任务</h1><p class="muted">请独立判断，勿与他人讨论。投票提交后不可修改，也看不到其他人的选择。</p></div>
      </div>
      <div class="market-list">${rows}</div>
    </section>`)) return;
}

export async function renderDispute(ctx) {
  switch (ctx.route) {
    case 'case': return caseDetail(ctx, ctx.args[0]);
    case 'jury': return juryTasks(ctx);
  }
}
