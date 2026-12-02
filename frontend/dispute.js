import { api, esc, money, dateTime, toast, errorText, routeHref, uploadFile, imageUrl } from './core.js';

const caseStatuses = {
  OPEN: '已受理', EVIDENCE: '举证中', VOTING: '自愿评审中',
  VERDICT: '裁决待执行', RESOLVED: '已结案', WITHDRAWN: '已撤回', ESCALATED: '待管理员处理',
};

// 三种入口对应三种钱：托管中 / 已放给卖家 / 已退给买家
const caseTypes = {APPEAL: '交易争议', AFTER_SALE: '售后追索', RECLAIM: '退款申诉'};

const stageNames = { L1: '规则自动裁决', L2: '校园小法庭', L3: '管理员复核', L4: '教师终审' };

const reasonNames = {
  NOT_DELIVERED: '未按时交付', MISMATCH: '内容与描述不符', QUALITY: '质量问题',
  OFF_PLATFORM: '引导私下交易', OTHER: '其他',
};

const evidenceTypes = { STATEMENT: '文字陈述', IMAGE: '图片', FILE: '文件', CHAT: '聊天快照' };

/** 举证引导：按争议事由提示该交哪些截图。图片会直接铺给评审员与管理员看 */
const evidenceTips = {
  NOT_DELIVERED: [
    '聊天记录截图：与对方约定交付时间、催促交付的对话',
    '交易贴详情截图：描述中写明的交付期限与要求',
    '付款或托管记录截图',
  ],
  MISMATCH: [
    '交易贴详情截图：描述中写明的交付格式与内容要求',
    '聊天记录截图：与对方约定交付物的对话',
    '实际收到内容的截图或照片：标出与约定不符之处',
  ],
  QUALITY: [
    '实际收到内容的照片或截图：拍清问题部位',
    '交易贴详情截图：描述中的质量承诺',
    '聊天记录截图：对方对质量问题的回应或承认',
  ],
  OFF_PLATFORM: [
    '聊天记录截图：对方引导加微信、私下付款等记录',
    '交易贴与订单信息截图',
  ],
  OTHER: [
    '聊天记录截图：与对方的完整沟通过程',
    '交易贴详情截图：描述与交付要求',
    '付款、交付与签收记录截图',
  ],
};
const voteNames = { BUYER: '支持买家', SELLER: '支持卖家' };
const rewardNames = { GRANTED: '返现已到账', DAILY_CAPPED: '今日返现已达上限' };

const partyLabel = (view, role) => role === 'BUYER' ? view.buyerLabel : role === 'SELLER' ? view.sellerLabel : '—';

/**
 * 案件阶段文案。
 *
 * <p>邀请是「问过谁」，不是「派给谁」——所以这里不能出现「已派单」之类的词，
 * 也不能让被邀请人以为一定有席位。48h 窗口的最后 12h 提示「即将转管理员」，
 * 是为了让还没投的人知道窗口真的要关了，而不是又一个模糊的倒计时。
 */
function juryStage(view) {
  if (view.caseStatus !== 'VOTING') return caseStatuses[view.caseStatus] || view.caseStatus;
  if (!view.inviteRound) return '自愿评审中';
  const closeAt = view.expectedCloseAt ? new Date(view.expectedCloseAt).getTime() : NaN;
  if (!Number.isNaN(closeAt) && closeAt - Date.now() < 12 * 3600 * 1000) return '即将转管理员';
  return `已邀请 ${Math.max(0, Number(view.inviteeCount) || 0)} 位评审`;
}

function evidenceItems(view, role) {
  const items = (view.evidences || []).filter(item => item.party === role);
  if (!items.length) return '<p class="empty">还没有提交。</p>';
  return items.map(item => {
    // 图片直接铺出来：评审没人会点附件；原图链接只作为可选入口保留
    const src = imageUrl(item.url);
    return `
    <article class="dispute-evidence">
      <header>
        <strong>${item.roundNo === 2 ? '补充' : '首发'}</strong>
        <span class="muted">${esc(evidenceTypes[item.type] || item.type)} · ${esc(dateTime(item.createdAt))}</span>
      </header>
      ${item.content ? `<p>${esc(item.content)}</p>` : ''}
      ${src ? `<a class="dispute-evidence-figure" href="${esc(src)}" target="_blank" rel="noopener">
          <img src="${esc(src)}" alt="${esc(evidenceTypes[item.type] || item.type)}图片" loading="lazy">
          <span>查看原图</span>
        </a>`
        : item.url ? `<a href="${esc(item.url)}" target="_blank" rel="noopener">查看附件</a>` : ''}
    </article>`;
  }).join('');
}

/** 双方对照：左右两栏，各自按轮次标注，避免"谁说的"在同一列表里被冲淡 */
function evidenceList(view) {
  if (!(view.evidences || []).length) return '<p class="empty">双方都还没有提交证据。</p>';
  return `<div class="dispute-columns">
    <div class="dispute-column"><h3>${esc(view.buyerLabel)}</h3>${evidenceItems(view, 'BUYER')}</div>
    <div class="dispute-column"><h3>${esc(view.sellerLabel)}</h3>${evidenceItems(view, 'SELLER')}</div>
  </div>`;
}

function evidenceForm(view) {
  const usedRoundTwo = (view.evidences || [])
    .some(item => item.party === view.myRole && item.roundNo === 2);
  const tips = evidenceTips[view.reasonCode] || evidenceTips.OTHER;
  return `<form class="dispute-form" data-evidence-form>
    <p class="jury-privacy-note">证据可能在小法庭裁决后匿名公示 3 天。请勿在文字、图片或文件中写入真实姓名、联系方式等个人信息。</p>
    <div class="dispute-evidence-tips">
      <strong>建议提交这些截图</strong>
      <ul>${tips.map(tip => `<li>${esc(tip)}</li>`).join('')}</ul>
      <p class="muted">图片会直接展示给评审员和管理员，比附件直观；附件链接只是可选入口。</p>
    </div>
    <label class="field"><span>证据类型</span>
      <select name="type">
        <option value="IMAGE">图片</option>
        <option value="CHAT">聊天快照</option>
        <option value="FILE">文件</option>
        <option value="STATEMENT">文字陈述</option>
      </select>
    </label>
    <label class="field"><span>陈述内容（选择"文字陈述"时必填）</span>
      <textarea name="content" rows="3" maxlength="500" placeholder="说明事实经过，不超过 500 字"></textarea>
    </label>
    <label class="field" data-file-field hidden><span>图片 / 附件（可一次选多个，选中后自动上传）</span>
      <input type="file" data-evidence-file accept=".jpg,.jpeg,.png,.gif,.webp" multiple>
    </label>
    <ul class="dispute-uploads" data-uploads hidden></ul>
    <p class="form-error" role="alert" hidden></p>
    <div class="market-actions">
      <button class="button" type="button" data-submit-round="1">提交首发证据</button>
      ${usedRoundTwo ? '' : '<button class="button secondary" type="button" data-submit-round="2">提交补充证据</button>'}
    </div>
    <p class="muted">每方首发一轮、补充一轮；同一轮可以一次上传多个附件，提交时逐条记账。</p>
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
  clearInterval(countdownTimer);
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
              <div><dt>案件类型</dt><dd>${esc(caseTypes[view.caseType] || view.caseType)}</dd></div>
              <div><dt>争议金额</dt><dd>${esc(money(view.amount))}</dd></div>
              <div><dt>买方</dt><dd>${esc(view.buyerLabel)}${view.myRole === 'BUYER' ? '（我）' : ''}</dd></div>
              <div><dt>卖方</dt><dd>${esc(view.sellerLabel)}${view.myRole === 'SELLER' ? '（我）' : ''}</dd></div>
              <div><dt>申请人</dt><dd>${esc(partyLabel(view, view.appellantParty))}</dd></div>
              <div><dt>受理时间</dt><dd>${esc(dateTime(view.createdAt))}</dd></div>
              ${view.respondDeadline && view.status === 'EVIDENCE'
                ? `<div><dt>举证截止</dt><dd>${esc(dateTime(view.respondDeadline))}<span class="muted" data-countdown></span></dd></div>` : ''}
              ${view.voteDeadline && view.status === 'VOTING'
                ? `<div><dt>投票截止</dt><dd>${esc(dateTime(view.voteDeadline))}</dd></div>` : ''}
            </dl>
            <p class="market-description">${esc(view.reason)}</p>
            ${view.lateRespond ? '<p class="muted">对方逾期未答辩，视为放弃抗辩；逾期不影响出裁决，但会写进裁决理由。</p>' : ''}
          </section>
          <section class="panel market-detail-card">
            <h2>证据与陈述</h2>
            <div class="dispute-evidence-list">${evidenceList(view)}</div>
            ${view.canSubmitEvidence ? evidenceForm(view) : '<p class="muted">举证期已结束，证据不再接受补充。</p>'}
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
  startCountdown(ctx.main.querySelector('[data-countdown]'), view.respondDeadline, view.serverNow);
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
  const typeField = form.elements.type;
  const contentField = form.elements.content;
  const fileField = form.querySelector('[data-file-field]');
  const fileInput = form.querySelector('[data-evidence-file]');
  const uploadList = form.querySelector('[data-uploads]');
  const buttons = Array.from(form.querySelectorAll('[data-submit-round]'));
  const attachments = [];
  let busy = false;
  const fail = message => { error.textContent = message; error.hidden = false; };

  const renderUploads = () => {
    uploadList.hidden = !attachments.length;
    uploadList.innerHTML = attachments.map((item, index) => `
      <li><img class="dispute-upload-thumb" src="${esc(item.url)}" alt="">
        <span>${esc(item.name)}</span>
        <button type="button" class="quiet" data-remove="${index}">移除</button></li>`).join('');
    uploadList.querySelectorAll('[data-remove]').forEach(button => {
      button.addEventListener('click', () => {
        attachments.splice(Number(button.dataset.remove), 1);
        renderUploads();
      });
    });
  };

  const syncType = () => {
    const statement = typeField.value === 'STATEMENT';
    fileField.hidden = statement;
    // 文字陈述不挂附件；切换回去时保留已上传列表，避免误触丢掉文件
    if (statement) uploadList.hidden = true;
    else renderUploads();
  };
  syncType();
  typeField.addEventListener('change', syncType);

  fileInput.addEventListener('change', async () => {
    const files = Array.from(fileInput.files || []);
    fileInput.value = '';
    if (!files.length) return;
    error.hidden = true;
    for (const file of files) {
      try {
        attachments.push({name: file.name, url: await uploadFile(file)});
        renderUploads();
      } catch (failure) {
        fail(errorText(failure));
      }
    }
  });

  const submit = async roundNo => {
    if (busy) return;
    const type = typeField.value;
    const content = contentField.value.trim();
    if (type === 'STATEMENT' && !content) return fail('文字陈述不能为空。');
    if (type !== 'STATEMENT' && !attachments.length) return fail('请先选择附件，等上传完成再提交。');
    error.hidden = true;
    busy = true;
    buttons.forEach(button => { button.disabled = true; });
    try {
      const endpoint = '/api/trade/cases/' + encodeURIComponent(view.id) + '/evidence';
      if (type === 'STATEMENT') {
        await api(endpoint, {method: 'POST', body: {type, roundNo, content, url: null}});
      } else {
        // 同一轮多条证据各记一条：合并成一条会让"哪张图对应哪句陈述"永久丢失
        for (const item of attachments) {
          await api(endpoint, {method: 'POST', body: {type, roundNo, content: null, url: item.url}});
        }
      }
      toast(roundNo === 2 ? '补充证据已提交' : '证据已提交');
      ctx.refresh();
    } catch (failure) {
      busy = false;
      buttons.forEach(button => { button.disabled = false; });
      fail(errorText(failure));
    }
  };

  buttons.forEach(button => {
    button.addEventListener('click', () => submit(Number(button.dataset.submitRound)));
  });
}

/** 倒计时：以服务端时间校准，每 30 秒刷新一次，离开页面时清掉 */
let countdownTimer = null;
function startCountdown(node, deadline, serverNow) {
  clearInterval(countdownTimer);
  if (!node || !deadline) return;
  const skew = serverNow ? new Date(serverNow).getTime() - Date.now() : 0;
  const tick = () => {
    const remain = new Date(deadline).getTime() - (Date.now() + skew);
    if (remain <= 0) {
      node.textContent = '已截止';
      clearInterval(countdownTimer);
      return;
    }
    const hours = Math.floor(remain / 3600000);
    const minutes = Math.floor((remain % 3600000) / 60000);
    node.textContent = `剩余 ${hours} 小时 ${minutes} 分`;
  };
  tick();
  countdownTimer = setInterval(tick, 30000);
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
      <div><h1>评审小法庭</h1>
        <p class="muted">自愿参与、独立判断、匿名公示。评审不是义务，也不向任何人派发任务。</p></div>
    </div>
    ${juryTabs(active)}
    ${content}
  </section>`;
}

async function juryHall(ctx) {
  const [eligibility, cases, honors] = await Promise.all([
    api('/api/jury/eligibility', {signal: ctx.signal}),
    api('/api/jury/cases/open', {signal: ctx.signal}),
    api('/api/jury/honors', {signal: ctx.signal}).catch(() => []),
  ]);
  const rows = cases.length ? cases.map(item => `
    <a class="market-card market-order-row jury-case-row" href="#/jury/case/${encodeURIComponent(item.caseId)}">
      <span class="market-status">${esc(juryStage(item))}</span>
      <div class="market-card-body">
        <strong>案件 #${esc(item.caseId)} · ${esc(reasonNames[item.reasonCode] || item.reasonCode)}</strong>
        <p class="muted">争议金额 ${esc(money(item.amount))} · 截止 ${esc(dateTime(item.voteDeadline))}</p>
        <p class="jury-case-summary">${esc(item.reason)}</p>
      </div>
      <span class="market-card-arrow">去评审 →</span>
    </a>`).join('') : `<div class="jury-empty"><strong>此刻没有等你判断的案件</strong><p>新的争议进入小法庭后，会出现在这里。完成 3 单后即可参与评审。</p><a class="button secondary" href="#/bounties">去接一单</a></div>`;
  await ctx.show(juryShell('hall', `
    <section class="jury-reward-banner ${eligibility.eligible ? '' : 'is-ineligible'}">
      <div><span class="jury-seal" aria-hidden="true">评</span><div>
        <strong>${esc(eligibility.message)}</strong>
        <p>每次有效评审返现 ${esc(money(eligibility.rewardAmount))}，每日最多 ${esc(money(eligibility.dailyRewardCap))}。</p>
      </div></div>
    </section>
    <ul class="jury-rules">
      <li>任一方获得 3 票即形成结果</li>
      <li>截止未达 3 票转管理员复核</li>
      <li>投票前看不到票数与他人理由</li>
      <li>每次有效评审返现 ${esc(money(eligibility.rewardAmount))}，每日最多 ${esc(money(eligibility.dailyRewardCap))}</li>
    </ul>
    <div class="market-list">${rows}</div>
    ${honorsBlock(honors)}`));
}

/** 匿名表彰榜：接口返回体里就没有 userId / 昵称 / 学院，前端无从泄露 */
function honorsBlock(honors) {
  if (!honors?.length) return '';
  const rows = honors.map(row => `<tr>
    <td>${esc(row.seat)}</td>
    <td>${esc(row.level === 'GOLD' ? '一级评审员' : row.level === 'SILVER' ? '二级评审员' : row.level === 'BRONZE' ? '三级评审员' : '见习')}</td>
    <td>${esc(row.effectiveReviews)}</td>
    <td>${(Number(row.agreeRate) * 100).toFixed(0)}%</td>
  </tr>`).join('');
  return `<section class="jury-honors">
    <h2>本月评审表彰榜（匿名）</h2>
    <p class="jury-honors-note">只展示席位与数据，不公开姓名、学院、联系方式与案件当事人。榜单不发放任何金钱或分数奖励。</p>
    <table>
      <thead><tr><th>席位</th><th>等级</th><th>有效评审</th><th>与终局一致率</th></tr></thead>
      <tbody>${rows}</tbody>
    </table>
  </section>`;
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
      <span class="market-status">${esc(juryStage(view))}</span></div>
    <div class="market-detail">
      <div class="stack">
        <section class="panel market-detail-card"><h2>争议事实</h2><p class="market-description">${esc(view.reason)}</p>
          <p class="muted">评审截止：${esc(dateTime(view.voteDeadline))}</p>
          ${view.expectedCloseAt ? `<p class="muted">预计结案：${esc(dateTime(view.expectedCloseAt))}</p>` : ''}</section>
        <section class="panel market-detail-card"><h2>双方证据与陈述</h2>
          <div class="dispute-evidence-list">${evidenceList(view)}</div></section>
      </div>
      <aside class="panel market-summary jury-vote-panel">
        <p class="market-card-meta">独立评审</p>
        <p class="muted">投票前不会展示其他人的选择和理由。提交即占用一个评审席位，不可修改。</p>
        <p class="jury-privacy-note">邀请你评审，可忽略、不影响信用；邀请不是派单，席位满后仍可能无法投票。</p>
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
