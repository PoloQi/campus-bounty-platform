import { api, esc, money, dateTime, toast, errorText, routeHref, uploadFile, imageUrl, icon } from './core.js';
import {
  reasonLabel, subReasonLabel, claimFactsText,
} from './refund-reasons.js';

const caseStatuses = {
  OPEN: '已受理', EVIDENCE: '举证中', VOTING: '自愿评审中',
  VERDICT: '裁决待执行', RESOLVED: '已结案', WITHDRAWN: '已撤回', ESCALATED: '待管理员处理',
};

// 三种入口对应三种钱：托管中 / 已放给卖家 / 已退给买家
const caseTypes = {APPEAL: '交易争议', AFTER_SALE: '售后追索', RECLAIM: '退款申诉'};

const stageNames = { L1: '规则自动裁决', L2: '校园小法庭', L3: '管理员复核', L4: '教师终审' };

/*
 * 事由文案统一来自 refund-reasons.js：申请页、案件页、举证提示共用一个原因树，
 * 不再各自维护一份 reasonNames——三份文案各改各的，同一个事由迟早叫三个名字。
 */

const evidenceTypes = { STATEMENT: '文字陈述', IMAGE: '图片', FILE: '文件', CHAT: '聊天快照' };

/** 举证引导：按争议事由提示该交哪些截图。图片会直接铺给评审员与管理员看 */
const evidenceTips = {
  NOT_DELIVERED: [
    '聊天记录截图：与对方约定交付时间、催促交付的对话',
    '交易贴详情截图：描述中写明的交付期限与要求',
    '付款或托管记录截图',
  ],
  LATE: [
    '聊天记录截图：约定的开始/交付时间，以及实际交付时间的记录',
    '交易贴详情截图：描述里写明的时段与截止时间',
    '能证明迟到影响了你后续安排的记录（改约、补课、退票等）',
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
  DAMAGE: [
    '物品损坏部位的照片：拍清损伤程度',
    '交接时的照片或视频：证明交付前的状态',
    '聊天记录截图：对方对损坏的回应',
  ],
  NO_SHOW: [
    '聊天记录截图：约定的时间地点，以及对方未到场、未提前告知的对话',
    '你在约定地点的等待记录（定位、打卡、同行人证明）',
    '因此产生的额外支出凭证（交通、改约费用）',
  ],
  OFF_PLATFORM: [
    '聊天记录截图：对方引导加微信、私下付款等记录',
    '交易贴与订单信息截图',
  ],
  ABUSE: [
    '聊天记录截图：对方的申诉理由与你实际交付的对比',
    '交付凭证：证明你已按约定完成服务',
  ],
  OTHER: [
    '聊天记录截图：与对方的完整沟通过程',
    '交易贴详情截图：描述与交付要求',
    '付款、交付与签收记录截图',
  ],
};

/**
 * 子原因粒度的一句补充提示：把「建议交什么」落到具体情形上。
 * 没有对应叶子时退回主因提示——旧案件没有子原因，不能因此不给任何引导。
 */
const subEvidenceLead = {
  NEVER_STARTED: '聊天记录截图：对方一直没开始、也没有任何交付动作的对话',
  REFUSED: '聊天记录截图：对方明确拒绝交付，或长期不回复的记录',
  LATE_LE_1H: '双方约定的时间与实际交付时间的对比截图',
  LATE_1_TO_6H: '双方约定的时间与实际交付时间的对比截图',
  LATE_GT_6H: '双方约定的时间与实际交付时间的对比截图，以及你因此改动的安排',
  MINOR_DIFF: '标出「细节/格式不符」的那几处的对比图（约定 vs 实际）',
  CORE_DIFF: '标出「核心内容不符」的那几处的对比图（约定 vs 实际）',
  NOT_AS_AGREED: '能证明交付物与约定完全不同的截图（如约定 A 课、实际交 B 课）',
  MINOR_DEFECT: '问题部位的特写照片，以及你对「可用但有瑕疵」的说明',
  NEEDS_REWORK: '需要返工的具体清单：哪几处不能用、要重做多少',
  UNUSABLE: '能证明交付物完全无法使用的截图或录屏',
  ITEM_DAMAGED: '物品损坏部位的照片、交接时状态的照片',
  SAFETY_ISSUE: '能证明安全隐患的材料（现场照片、就医记录、证人陈述）',
  SELLER_NO_SHOW: '约定时间地点与你到场等待的记录',
  BUYER_NO_SHOW: '约定时间地点与你到场等待的记录，以及你提前提醒对方的对话',
  PRIVATE_TRADE: '对方引导私下付款、加微信的完整对话',
  EXTRA_CHARGE: '对方临时加价、二次收费的对话与转账记录',
  ABUSE: '对方申诉理由与你实际交付凭证的对比',
  OTHER: '能说明问题经过的完整聊天记录',
};

/** 组出本次要展示的举证提示：子原因一句 + 主因通用清单 */
function evidenceTipList(view) {
  const base = evidenceTips[view.reasonCode] || evidenceTips.OTHER;
  const lead = subEvidenceLead[view.subReasonCode];
  return lead ? [lead, ...base] : base;
}
const voteNames = { BUYER: '支持买家', SELLER: '支持卖家' };
const rewardNames = { GRANTED: '返现已到账', DAILY_CAPPED: '今日返现已达上限' };
const activeStatuses = ['OPEN', 'EVIDENCE', 'VOTING', 'VERDICT', 'ESCALATED'];

const partyLabel = (view, role) => role === 'BUYER' ? view.buyerLabel : role === 'SELLER' ? view.sellerLabel : '—';

/**
 * 案件标题。
 *
 * <p>刻意不带案件编号：编号是给管理员对台账用的内部标识，当事人在页面上只需要
 * 「哪笔交易、因为什么」这两个信息。前端不再渲染它，链接里仍然带 id（路由需要）。
 */
const caseTitle = () => '争议案件';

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

/** 站内灯箱：举证图片点开是放大看，不是下载。浏览器下载是 <a href> 的默认行为 */
function openImageLightbox(src, alt = '举证图片') {
  const dialog = document.createElement('dialog');
  dialog.className = 'dispute-lightbox';
  dialog.setAttribute('aria-label', alt);
  dialog.innerHTML = `<figure><img src="${esc(src)}" alt="${esc(alt)}">
    <figcaption>${esc(alt)} · 点击任意处关闭</figcaption></figure>`;
  dialog.addEventListener('click', () => dialog.close());
  dialog.addEventListener('close', () => dialog.remove());
  document.body.appendChild(dialog);
  dialog.showModal();
}

/** 页内所有 [data-preview] 走同一个委托处理器：图片一多，逐个绑定就会漏 */
function bindPreviews(main) {
  main.addEventListener('click', event => {
    const node = event.target.closest?.('[data-preview]');
    if (!node) return;
    event.preventDefault();
    openImageLightbox(node.dataset.preview, node.dataset.previewAlt || '举证图片');
  });
}

function evidenceItems(view, role) {
  const items = (view.evidences || []).filter(item => item.party === role);
  if (!items.length) return '<p class="empty">还没有提交。</p>';
  return items.map(item => {
    // 图片直接铺出来：评审没人会点附件；点开走灯箱，不跳页也不触发下载
    const src = imageUrl(item.url);
    const label = evidenceTypes[item.type] || item.type;
    return `
    <article class="dispute-evidence">
      <header>
        <strong>${item.roundNo === 2 ? '补充' : '首发'}</strong>
        <span class="muted">${esc(label)} · ${esc(dateTime(item.createdAt))}</span>
      </header>
      ${item.content ? `<p>${esc(item.content)}</p>` : ''}
      ${src ? `<button type="button" class="dispute-evidence-figure" data-preview="${esc(src)}"
          data-preview-alt="${esc(label)}" aria-label="放大查看这张${esc(label)}">
          <img src="${esc(src)}" alt="${esc(label)}" loading="lazy">
          <span>点击放大查看</span>
        </button>`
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

/**
 * 案件页顶部的「现在该做什么」。
 *
 * <p>争议页最痛的不是信息少，而是不知道下一步归谁：双方都在等对方，或者已经开审了
 * 还在找举证按钮。这里把状态、下一步和倒计时放在第一屏，并把唯一的行动按钮做成
 * 主色——用户不必往下翻就知道现在轮到自己。
 */
function caseHero(view) {
  const closed = ['RESOLVED', 'WITHDRAWN'].includes(view.status);
  const step = view.status === 'EVIDENCE' || view.status === 'OPEN' ? 1
    : view.status === 'VOTING' ? 2
      : ['VERDICT', 'RESOLVED'].includes(view.status) ? 3 : 1;
  const steps = [
    ['双方举证', '每方首发一轮 + 补充一轮'],
    ['小法庭自愿评审', '48 小时，3 票定案'],
    ['裁决与执行', '按规则比例结算'],
  ];

  let title = '';
  let note = '';
  let action = '';

  if (view.participant) {
    if (view.status === 'EVIDENCE' || view.status === 'OPEN') {
      if (!view.myFirstRoundSubmitted) {
        title = '现在轮到你举证';
        note = '提交首发材料后，对方也交了，48 小时仲裁计时才会开始。';
        action = view.canSubmitEvidence
          ? '<button class="button" type="button" data-goto-evidence>去提交证据</button>' : '';
      } else if (!view.counterpartFirstRoundSubmitted) {
        title = '你已提交，等对方举证';
        note = '对方提交首轮材料后立即进入 48 小时仲裁，不必等到举证截止。';
      } else {
        title = '双方材料已齐，即将进入仲裁';
        note = '刷新页面即可看到最新状态。';
      }
    } else if (view.status === 'VOTING') {
      title = '已进入仲裁，正在等同学评审';
      note = view.canSubmitSupplement
        ? '还可在投票截止前补交一次补充证据；首发证据不再接受。'
        : '48 小时内由校内同学自愿投票，3 票即定案。';
      action = view.canSubmitSupplement && view.canSubmitEvidence
        ? '<button class="button secondary" type="button" data-goto-evidence>补交补充证据</button>' : '';
    } else if (view.status === 'VERDICT') {
      title = '裁决已生成，等待复核执行';
      note = '复核通过后才会动钱，期间双方都可以申请复核。';
    } else if (view.status === 'RESOLVED') {
      title = '案件已结案';
      note = '裁决结果见下方，双方各可申请一次复核。';
    } else if (view.status === 'ESCALATED') {
      title = '已转管理员处理';
      note = '这类案件不再由同学投票，管理员会直接给出结论。';
    } else if (view.status === 'WITHDRAWN') {
      title = '争议已撤回';
      note = '订单已恢复到争议前的状态。';
    }
  } else {
    title = `匿名案件 · ${caseStatuses[view.status] || view.status}`;
    note = '你正在以评审员身份查看本案；投票期间任何票数与理由都不可见。';
  }

  const deadline = view.status === 'EVIDENCE' ? view.respondDeadline
    : view.status === 'VOTING' ? view.voteDeadline : null;

  return `<section class="dispute-hero${closed ? ' is-closed' : ''}">
    <div class="dispute-hero-main">
      <p class="dispute-hero-kicker">${esc(caseTypes[view.caseType] || view.caseType)} · ${esc(reasonLabel(view.reasonCode))}</p>
      <h2>${esc(title)}</h2>
      <p>${esc(note)}</p>
      ${deadline ? `<p class="dispute-hero-clock">${icon('clock', 15)}
        <span data-countdown>剩余时间计算中…</span>
        <span class="muted">截止 ${esc(dateTime(deadline))}</span></p>` : ''}
      ${action}
    </div>
    <ol class="dispute-steps">
      ${steps.map(([label, hint], index) => `<li class="${index + 1 === step ? 'is-current' : index + 1 < step ? 'is-done' : ''}">
        <span>${index + 1}</span>
        <div><strong>${label}</strong><small>${hint}</small></div>
      </li>`).join('')}
    </ol>
  </section>`;
}

function evidenceForm(view) {
  const tips = evidenceTipList(view);
  const firstButton = view.canSubmitFirstRound
    ? '<button class="button" type="button" data-submit-round="1">提交首发证据</button>' : '';
  const secondButton = view.canSubmitSupplement
    ? `<button class="button${view.canSubmitFirstRound ? ' secondary' : ''}" type="button" data-submit-round="2">提交补充证据</button>` : '';
  const opened = view.status === 'VOTING';
  return `<form class="dispute-form" data-evidence-form>
    <p class="jury-privacy-note">证据可能在小法庭裁决后匿名公示 3 天。请勿在文字、图片或文件中写入真实姓名、联系方式等个人信息。</p>
    ${opened ? '<p class="jury-privacy-note">仲裁已经开始：这里只收一次补充证据，首发证据不再接受。</p>' : ''}
    <div class="dispute-evidence-tips">
      <strong>建议提交这些截图</strong>
      <ul>${tips.map(tip => `<li>${esc(tip)}</li>`).join('')}</ul>
      <p class="muted">图片会直接展示给评审员和管理员，点开可放大查看；附件链接只是可选入口。</p>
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
      ${firstButton}${secondButton}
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

/**
 * 我的争议。
 *
 * <p>这是当事人进入案件页的<b>主入口</b>：以前只能从订单详情里一个不显眼的按钮，
 * 或者干脆靠通知里的链接，一旦通知被读掉就再也找不回去。
 * 列表按「需要我动手 → 进行中 → 已结束」排序，需要举证的那几张永远在最上面。
 */
async function myDisputes(ctx) {
  const cases = await api('/api/trade/cases/mine', {signal: ctx.signal});
  const list = Array.isArray(cases) ? cases : [];
  // 只有「需要动手」的判断要看到证据明细，已结案的案子不必再逐条拉详情
  const active = list.filter(item => activeStatuses.includes(item.status)).slice(0, 12);
  const details = await Promise.allSettled(active.map(item =>
    api('/api/trade/cases/' + encodeURIComponent(item.id), {signal: ctx.signal})));
  const byId = new Map();
  details.forEach((result, index) => {
    if (result.status === 'fulfilled') byId.set(String(active[index].id), result.value);
  });

  const myId = String(ctx.user?.id ?? ctx.user?.userId ?? '');
  const needsMe = item => {
    const view = byId.get(String(item.id));
    return Boolean(view) && view.canSubmitEvidence && !view.myFirstRoundSubmitted;
  };
  // 排序必须在这里做：接口按「最新在前」返回，需要我举证的案子会被新案子压到下面。
  // 同权重保持接口原顺序（sort 稳定），所以最新的仍排在同组前面
  const ordered = [...list].sort((left, right) =>
    (needsMe(left) ? 0 : 2) + (activeStatuses.includes(left.status) ? 0 : 1)
    - ((needsMe(right) ? 0 : 2) + (activeStatuses.includes(right.status) ? 0 : 1)));

  const rows = ordered.map(item => {
    const view = byId.get(String(item.id));
    const appellantRole = item.appellantRole === 'BUYER' ? '买方' : '卖方';
    // 我是哪一方要看 appellantRole，不能只按「我是不是申请人」猜：
    // 被诉的买家同样会走到这一页
    const mine = String(item.appellantId) === myId
      ? appellantRole : (item.appellantRole === 'BUYER' ? '卖方' : '买方');
    // 「轮到我」只能靠明细里的 myFirstRoundSubmitted 判断；没有明细就不要瞎标提醒
    const waitingEvidence = needsMe(item);
    const supplementOnly = Boolean(view) && view.canSubmitSupplement && !view.canSubmitFirstRound;
    const needMe = waitingEvidence || supplementOnly;
    const nextStep = waitingEvidence ? '轮到你提交首轮证据'
      : supplementOnly ? '还可以补交一次补充证据'
        : item.status === 'EVIDENCE' ? '等对方提交首轮证据'
          : item.status === 'VOTING' ? '正在由同学自愿评审'
            : item.status === 'VERDICT' ? '裁决待复核执行'
              : caseStatuses[item.status] || item.status;
    const deadline = item.status === 'EVIDENCE' ? item.respondDeadline : item.voteDeadline;
    return `<article class="dispute-case-card${needMe ? ' is-todo' : ''}">
      <header>
        <span class="jury-vote-chip">${esc(caseStatuses[item.status] || item.status)}</span>
        <span class="muted">${esc(caseTypes[item.caseType] || item.caseType)} · 我是${esc(mine)}方</span>
        <strong>${esc(money(view?.amount ?? item.amount))}</strong>
      </header>
      <h3>${esc(reasonLabel(item.reasonCode))}${item.subReasonCode
        ? ` · ${esc(subReasonLabel(item.subReasonCode))}` : ''}</h3>
      <p class="dispute-case-reason">${esc(item.reason || '')}</p>
      <dl class="dispute-case-meta">
        <div><dt>下一步</dt><dd>${esc(nextStep)}</dd></div>
        ${deadline && activeStatuses.includes(item.status)
          ? `<div><dt>${item.status === 'EVIDENCE' ? '举证截止' : '评审截止'}</dt><dd>${esc(dateTime(deadline))}</dd></div>` : ''}
        <div><dt>发起时间</dt><dd>${esc(dateTime(item.createdAt))}</dd></div>
      </dl>
      <footer>
        <a class="button${needMe ? '' : ' secondary'}" href="${esc(routeHref('case', item.id))}">${needMe ? '去举证' : '查看案件'}</a>
        <a class="button quiet" href="${esc(routeHref('order', item.orderId))}">查看订单</a>
      </footer>
    </article>`;
  }).join('');

  const todo = list.filter(needsMe).length;

  await ctx.show(`
    <section class="market-page">
      <div class="page-head">
        <div><h1>我的争议</h1>
          <p class="muted">你参与过的交易争议都在这里。需要你举证时，案件会排在最前并标上提醒。</p></div>
        <a class="button secondary" href="#/jury/hall">去小法庭看看</a>
      </div>
      ${todo ? `<div class="dispute-todo" role="status">
        <strong>${todo} 起争议等你提交证据</strong>
        <p>材料交齐后立即进入 48 小时自愿评审，不必等举证截止。</p>
      </div>` : ''}
      ${rows ? `<div class="dispute-case-list">${rows}</div>`
        : `<div class="empty"><h2>还没有争议记录</h2>
            <p>交易顺利的话这里会一直是空的。真遇到分歧，可以在订单详情里发起争议或申请平台介入。</p>
            <a class="button secondary" href="${esc(routeHref('orders', 'buyer'))}">查看我的交易</a></div>`}
    </section>`);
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
      <a class="market-back" href="${view.participant ? '#/disputes' : '#/jury/mine'}">← ${view.participant ? '返回我的争议' : '返回我的评审'}</a>
      <div class="page-head">
        <div><h1>${esc(caseTitle())}</h1>
          <p class="muted">${esc(stageNames[view.stage] || view.stage)} · ${esc(reasonLabel(view.reasonCode))}</p>
        </div>
        <span class="market-status">${esc(caseStatuses[view.status] || view.status)}</span>
      </div>
      ${caseHero(view)}
      <div class="market-detail">
        <div class="stack">
          <section class="panel market-detail-card" id="evidence">
            <h2>证据与陈述</h2>
            <div class="dispute-evidence-list">${evidenceList(view)}</div>
            ${view.canSubmitEvidence && (view.canSubmitFirstRound || view.canSubmitSupplement)
              ? evidenceForm(view)
              : '<p class="muted">你这一方的举证已经提交完毕（首发 + 补充各一轮），不再接受新的证据。</p>'}
          </section>
          <section class="panel market-detail-card">
            <h2>案件信息</h2>
            <dl class="market-summary-facts">
              <div><dt>案件类型</dt><dd>${esc(caseTypes[view.caseType] || view.caseType)}</dd></div>
              <div><dt>争议金额</dt><dd>${esc(money(view.amount))}</dd></div>
              <div><dt>买方</dt><dd>${esc(view.buyerLabel)}${view.myRole === 'BUYER' ? '（我）' : ''}</dd></div>
              <div><dt>卖方</dt><dd>${esc(view.sellerLabel)}${view.myRole === 'SELLER' ? '（我）' : ''}</dd></div>
              <div><dt>申请人</dt><dd>${esc(partyLabel(view, view.appellantParty))}</dd></div>
              ${view.subReasonCode || view.impactScope || view.remedyType
                ? `<div><dt>问题与诉求</dt><dd>${esc(claimFactsText(view))}</dd></div>`
                : ''}
              <div><dt>受理时间</dt><dd>${esc(dateTime(view.createdAt))}</dd></div>
              ${view.respondDeadline && view.status === 'EVIDENCE'
                ? `<div><dt>举证截止</dt><dd>${esc(dateTime(view.respondDeadline))}</dd></div>` : ''}
              ${view.voteDeadline && view.status === 'VOTING'
                ? `<div><dt>评审截止</dt><dd>${esc(dateTime(view.voteDeadline))}</dd></div>` : ''}
            </dl>
            <p class="market-description">${esc(view.reason)}</p>
            ${view.lateRespond ? '<p class="muted">对方逾期未答辩，视为放弃抗辩；逾期不影响出裁决，但会写进裁决理由。</p>' : ''}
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

  bindPreviews(ctx.main);
  bindEvidence(ctx, view);
  bindVote(ctx, view, myTask);
  startCountdown(ctx.main.querySelector('[data-countdown]'),
    view.status === 'EVIDENCE' ? view.respondDeadline : view.voteDeadline, view.serverNow);
  ctx.main.querySelectorAll('[data-goto-evidence]').forEach(button => {
    button.addEventListener('click', () => {
      const target = ctx.main.querySelector('#evidence');
      target?.scrollIntoView({behavior: 'smooth', block: 'start'});
      target?.querySelector('select, textarea, input')?.focus({preventScroll: true});
    });
  });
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
      <li><button type="button" class="dispute-upload-preview" data-preview="${esc(item.url)}"
            data-preview-alt="待提交的${esc(item.name)}" aria-label="放大预览 ${esc(item.name)}">
          <img class="dispute-upload-thumb" src="${esc(item.url)}" alt="">
        </button>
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
      toast(roundNo === 2 ? '补充证据已提交' : '首发证据已提交，材料齐即进入 48 小时仲裁');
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
    const days = Math.floor(remain / 86400000);
    const hours = Math.floor((remain % 86400000) / 3600000);
    const minutes = Math.floor((remain % 3600000) / 60000);
    node.textContent = `剩余 ${days > 0 ? `${days} 天 ` : ''}${hours} 小时 ${minutes} 分`;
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

/**
 * 我有正在进行的争议时，小法庭顶栏先给一条直达案件页的入口。
 *
 * <p>以前当事人点进小法庭什么也看不到——大厅只列「别人可以评的案子」，
 * 自己那场争议反而要绕回订单页才找得到。
 */
async function myCaseBanner(ctx) {
  const cases = await api('/api/trade/cases/mine', {signal: ctx.signal}).catch(() => []);
  const active = (Array.isArray(cases) ? cases : []).filter(item => activeStatuses.includes(item.status));
  if (!active.length) return '';
  const evidence = active.filter(item => item.status === 'EVIDENCE');
  const first = evidence[0] || active[0];
  return `<a class="dispute-banner" href="${esc(routeHref('case', first.id))}">
    <span class="dispute-banner-seal" aria-hidden="true">争</span>
    <span class="dispute-banner-copy">
      <strong>你有 ${active.length} 起进行中的争议</strong>
      <small>${evidence.length
        ? `${evidence.length} 起还在举证期——材料交齐即进入 48 小时仲裁`
        : '正在等同学评审，可随时查看进度与证据'}</small>
    </span>
    <span class="dispute-banner-go">进入我的争议 ${icon('arrow', 16)}</span>
  </a>`;
}

async function juryHall(ctx) {
  const [eligibility, cases, honors, banner] = await Promise.all([
    api('/api/jury/eligibility', {signal: ctx.signal}),
    api('/api/jury/cases/open', {signal: ctx.signal}),
    api('/api/jury/honors', {signal: ctx.signal}).catch(() => []),
    myCaseBanner(ctx),
  ]);
  const rows = cases.length ? cases.map(item => `
    <a class="market-card market-order-row jury-case-row" href="#/jury/case/${encodeURIComponent(item.caseId)}">
      <span class="market-status">${esc(juryStage(item))}</span>
      <div class="market-card-body">
        <strong>${esc(reasonLabel(item.reasonCode))}</strong>
        <p class="muted">争议金额 ${esc(money(item.amount))} · 截止 ${esc(dateTime(item.voteDeadline))}</p>
        <p class="jury-case-summary">${esc(item.reason)}</p>
        ${item.voteBlockReason ? `<p class="jury-case-block">${esc(item.voteBlockReason)}</p>` : ''}
      </div>
      <span class="market-card-arrow">${item.voteBlockReason ? '查看事实 →' : '去评审 →'}</span>
    </a>`).join('') : `<div class="jury-empty"><strong>此刻没有正在评审的案件</strong>
      <p>争议双方都交齐首轮材料后，案件会自动进入这里并开始 48 小时计时。</p></div>`;
  await ctx.show(juryShell('hall', `
    ${banner}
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
      <header><div><strong>${esc(reasonLabel(item.reasonCode) || '交易争议')}</strong>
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
      <div class="market-card-body"><strong>${esc(reasonLabel(item.reasonCode))}</strong>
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
    <div class="page-head"><div><h1>匿名案件</h1>
      <p class="muted">${esc(reasonLabel(view.reasonCode))} · ${esc(money(view.amount))}</p></div>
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
        ${view.canVote ? `<form data-jury-vote-form>
          <p class="jury-privacy-note">邀请你评审，可忽略、不影响信用；邀请不是派单，席位满后仍可能无法投票。</p>
          <label class="field"><span>评审理由（必填，不限字数）</span>
            <textarea name="reason" rows="7" required placeholder="请说明你依据哪些事实和证据支持这一方"></textarea></label>
          <p class="jury-privacy-note">理由将在裁决后匿名公示 3 天，请勿写入真实姓名、联系方式等信息。</p>
          <p class="form-error" role="alert" hidden></p>
          <button class="button" type="submit" data-vote="BUYER">支持买家 · 全额退款</button>
          <button class="button secondary" type="submit" data-vote="SELLER">支持卖家 · 全额放款</button>
        </form>` : `<p class="jury-privacy-note">${esc(view.voteBlockReason || `本案当前不能继续投票。${view.myVote ? `你的选择：${voteNames[view.myVote]}` : ''}`)}</p>`}
      </aside>
    </div>`))) return;
  bindPreviews(ctx.main);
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
  if (!await ctx.show(juryShell('public', `
    <a class="market-back" href="#/jury/public">← 返回结果公示</a>
    <div class="page-head"><div><h1>匿名评审结果</h1>
      <p class="muted">公示至 ${esc(dateTime(view.publicUntil))}</p></div><span class="market-status">公示中</span></div>
    <section class="jury-verdict-hero"><span>最终评审</span><strong>${esc(view.verdictSummary)}</strong><p>${esc(view.voteSummary)}</p></section>
    <div class="stack">
      <section class="panel market-detail-card"><h2>争议说明</h2><p class="market-description">${esc(view.reason)}</p></section>
      <section class="panel market-detail-card"><h2>双方全部举证</h2><div class="dispute-evidence-list">${evidenceList(view)}</div></section>
      <section class="panel market-detail-card"><h2>评审员理由</h2><div class="jury-public-reviews">${reviews || '<p class="empty">没有可公示的评审理由。</p>'}</div></section>
    </div>`))) return;
  bindPreviews(ctx.main);
}

export async function renderDispute(ctx) {
  switch (ctx.route) {
    case 'case': return caseDetail(ctx, ctx.args[0]);
    case 'disputes': return myDisputes(ctx);
    case 'jury':
      if (ctx.args[0] === 'case') return juryCaseDetail(ctx, ctx.args[1]);
      if (ctx.args[0] === 'public' && ctx.args[1]) return publicCaseDetail(ctx, ctx.args[1]);
      if (ctx.args[0] === 'mine') return myReviews(ctx);
      if (ctx.args[0] === 'public') return publicCases(ctx);
      return juryHall(ctx);
  }
}
