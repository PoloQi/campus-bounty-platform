/**
 * 退款 / 售后 / 争议的「原因树」。
 *
 * <p>为什么单独一个模块：原来 `marketplace.js` 里有一份 `CLAIM_REASONS`、
 * `dispute.js` 里又有一份 `reasonNames`、`evidenceTips`，三份文案各改各的，
 * 结果同一个事由在申请页、案件页、举证提示里叫三个名字。
 *
 * <p>为什么不是「损害程度」：轻微/中等/严重/重大/全部损失是跨场景的抽象刻度，
 * 迟到 6 小时、交的东西不对、物品损坏本来就没法用同一把尺子量；而且那个自选档位
 * 会直接进入判责表，等于申请人自己决定能退多少钱、对方扣多少分。这里改成
 * 「发生了什么（主因 + 子原因）→ 影响到什么（影响范围）→ 想怎么解决（诉求）」。
 *
 * <p><b>前端刻意不复制 DamageLevel 映射</b>：档位由后端 `ClaimImpactResolver` 派生，
 * 前端只负责收集事实。两套映射表迟早会漂移，而漂移的后果是「能申请退款、不能升级争议」。
 *
 * <p>纯函数、不碰 DOM，便于 `node --test` 直接跑。
 */

/** 一级原因文案。键与后端 `ReasonCode` 一致 */
export const REASON_LABELS = {
  NOT_DELIVERED: '一直没有交付',
  LATE: '迟到 / 未按约定时间',
  MISMATCH: '内容和约定不一样',
  QUALITY: '质量有问题',
  DAMAGE: '物品损坏或丢失',
  NO_SHOW: '没有按约到场',
  OFF_PLATFORM: '私下交易 / 加价',
  ABUSE: '恶意申诉',
  OTHER: '其他问题',
};

/** 二级原因文案。键与后端 `SubReasonCode` 一致（不含 UNSPECIFIED） */
export const SUB_REASON_LABELS = {
  NEVER_STARTED: '接单者完全没开始，也没有交付',
  REFUSED: '接单者明确拒绝，或联系不上',
  LATE_LE_1H: '迟到 / 晚开始 1 小时内',
  LATE_1_TO_6H: '迟到 1–6 小时',
  LATE_GT_6H: '迟到超过 6 小时',
  MINOR_DIFF: '细节或格式与描述不符',
  CORE_DIFF: '核心内容与描述不符，但仍有部分价值',
  NOT_AS_AGREED: '完全不是约定的内容',
  MINOR_DEFECT: '可以使用，但有明显瑕疵',
  NEEDS_REWORK: '需要大量返工',
  UNUSABLE: '完全不可用',
  ITEM_DAMAGED: '服务过程中物品损坏或丢失',
  SAFETY_ISSUE: '存在安全问题或人身风险',
  SELLER_NO_SHOW: '接单者没有按约到场',
  BUYER_NO_SHOW: '买家没有按约到场',
  PRIVATE_TRADE: '引导加微信 / 私下付款',
  EXTRA_CHARGE: '临时加价、二次收费',
  ABUSE: '恶意申诉 / 滥用售后',
  OTHER: '其他情况',
};

/** 影响范围：每一档都对应一件可观察的事，不排「轻微→严重」的序 */
export const IMPACT_SCOPES = {
  WHOLE_ORDER: { label: '整单都没拿到约定的服务', hint: '从头到尾没有可用交付' },
  PARTIAL_TIME: { label: '只有部分时段受影响', hint: '迟到、中途停摆，但最终交付了' },
  PARTIAL_ITEM: { label: '只有部分内容有问题', hint: '部分章节、部分条目、部分照片' },
  UNUSABLE: { label: '交付物完全不能用', hint: '打开就废，必须重做' },
  EXTRA_LOSS: { label: '另外还产生了损失', hint: '物品损坏、额外付费等订单外的损失' },
};

/** Phase 1 只开放两种金钱诉求。补做/补偿留到后续版本，不写进状态机 */
export const REMEDIES = [
  {
    code: 'FULL_REFUND',
    label: '全额退款（订单将取消）',
    hint: '服务进行中的订单会随之取消，托管款全额退回。',
  },
  {
    code: 'PARTIAL_REFUND',
    label: '部分退款',
    hint: '按实际受影响的程度协商退多少；金额可改，最终以协商或裁决为准。',
  },
];

/**
 * 原因树本体。`stages` 说明这条原因在哪些订单阶段可用：
 * ONGOING = 进行中 / 待确认；AFTER_SALE = 已完成后的售后。
 */
export const REASON_TREE = [
  {
    code: 'NOT_DELIVERED',
    stages: ['ONGOING'],
    children: [
      { code: 'NEVER_STARTED', impacts: ['WHOLE_ORDER'], defaultImpact: 'WHOLE_ORDER' },
      { code: 'REFUSED', impacts: ['WHOLE_ORDER'], defaultImpact: 'WHOLE_ORDER' },
    ],
  },
  {
    code: 'LATE',
    stages: ['ONGOING'],
    children: [
      { code: 'LATE_LE_1H', impacts: ['PARTIAL_TIME'], defaultImpact: 'PARTIAL_TIME' },
      { code: 'LATE_1_TO_6H', impacts: ['PARTIAL_TIME'], defaultImpact: 'PARTIAL_TIME' },
      { code: 'LATE_GT_6H', impacts: ['PARTIAL_TIME'], defaultImpact: 'PARTIAL_TIME' },
    ],
  },
  {
    code: 'MISMATCH',
    stages: ['ONGOING', 'AFTER_SALE'],
    children: [
      { code: 'MINOR_DIFF', impacts: ['PARTIAL_ITEM'], defaultImpact: 'PARTIAL_ITEM' },
      { code: 'CORE_DIFF', impacts: ['PARTIAL_ITEM'], defaultImpact: 'PARTIAL_ITEM' },
      { code: 'NOT_AS_AGREED', impacts: ['WHOLE_ORDER'], defaultImpact: 'WHOLE_ORDER' },
    ],
  },
  {
    code: 'QUALITY',
    stages: ['ONGOING', 'AFTER_SALE'],
    children: [
      { code: 'MINOR_DEFECT', impacts: ['PARTIAL_ITEM'], defaultImpact: 'PARTIAL_ITEM' },
      { code: 'NEEDS_REWORK', impacts: ['PARTIAL_ITEM'], defaultImpact: 'PARTIAL_ITEM' },
      { code: 'UNUSABLE', impacts: ['WHOLE_ORDER'], defaultImpact: 'WHOLE_ORDER' },
    ],
  },
  {
    code: 'DAMAGE',
    stages: ['ONGOING', 'AFTER_SALE'],
    children: [
      { code: 'ITEM_DAMAGED', impacts: ['EXTRA_LOSS', 'WHOLE_ORDER'], defaultImpact: 'EXTRA_LOSS' },
      { code: 'SAFETY_ISSUE', impacts: ['EXTRA_LOSS', 'WHOLE_ORDER'], defaultImpact: 'EXTRA_LOSS' },
    ],
  },
  {
    code: 'NO_SHOW',
    stages: ['ONGOING'],
    children: [
      // 谁没到场只能由另一方提：让申请人自选「我没到场」等于让他主动认责
      { code: 'SELLER_NO_SHOW', impacts: ['WHOLE_ORDER'], defaultImpact: 'WHOLE_ORDER', side: 'buyer' },
      { code: 'BUYER_NO_SHOW', impacts: ['WHOLE_ORDER'], defaultImpact: 'WHOLE_ORDER', side: 'seller' },
    ],
  },
  {
    code: 'OFF_PLATFORM',
    stages: ['ONGOING', 'AFTER_SALE'],
    children: [
      { code: 'PRIVATE_TRADE', impacts: ['WHOLE_ORDER'], defaultImpact: 'WHOLE_ORDER' },
      { code: 'EXTRA_CHARGE', impacts: ['WHOLE_ORDER', 'EXTRA_LOSS'], defaultImpact: 'WHOLE_ORDER' },
    ],
  },
  {
    code: 'ABUSE',
    // 恶意申诉只有接单者能提，且只可能发生在服务过程中
    stages: ['ONGOING'],
    children: [
      { code: 'ABUSE', impacts: ['WHOLE_ORDER'], defaultImpact: 'WHOLE_ORDER', side: 'seller' },
    ],
  },
  {
    code: 'OTHER',
    stages: ['ONGOING', 'AFTER_SALE'],
    children: [
      {
        code: 'OTHER',
        impacts: ['WHOLE_ORDER', 'PARTIAL_TIME', 'PARTIAL_ITEM', 'UNUSABLE', 'EXTRA_LOSS'],
        defaultImpact: 'WHOLE_ORDER',
      },
    ],
  },
];

export const REASON_ORDER = REASON_TREE.map(item => item.code);

/**
 * 按订单阶段与发起方过滤原因树。
 *
 * @param order  订单（读 status）或状态字符串；也可传 null 并显式给 afterSale
 * @param options.afterSale     是否售后（已完成订单）
 * @param options.sellerDispute 是否接单者在发起（决定「买家未到场」「恶意申诉」是否出现）
 * @returns {{code:string,label:string,children:object[]}[]}
 */
export function filterReasonTree(order, options = {}) {
  const status = typeof order === 'string' ? order : order?.status;
  const afterSale = options.afterSale ?? status === 'COMPLETED';
  const sellerDispute = options.sellerDispute === true;
  const stage = afterSale ? 'AFTER_SALE' : 'ONGOING';
  const side = sellerDispute ? 'seller' : 'buyer';

  return REASON_TREE
    .filter(reason => reason.stages.includes(stage))
    .map(reason => ({
      code: reason.code,
      label: REASON_LABELS[reason.code] || reason.code,
      children: reason.children
        .filter(child => !child.side || child.side === side)
        .map(child => ({
          code: child.code,
          label: SUB_REASON_LABELS[child.code] || child.code,
          impacts: [...child.impacts],
          defaultImpact: child.defaultImpact,
        })),
    }))
    // 某个原因下的叶子全被角色过滤掉时就整条隐藏，避免出现空下拉
    .filter(reason => reason.children.length > 0);
}

/** 某个一级原因下的叶子（含角色过滤），供二级下拉联动 */
export function subReasonsFor(reasonCode, options = {}) {
  const tree = filterReasonTree(options.order ?? null, options);
  const reason = tree.find(item => item.code === reasonCode);
  return reason ? reason.children : [];
}

/** 某个二级原因允许的影响范围 */
export function impactsFor(subReasonCode) {
  for (const reason of REASON_TREE) {
    const child = reason.children.find(item => item.code === subReasonCode);
    if (child) return child.impacts.map(code => ({ code, ...IMPACT_SCOPES[code] }));
  }
  return [];
}

/** 二级原因的默认影响范围 */
export function defaultImpactFor(subReasonCode) {
  for (const reason of REASON_TREE) {
    const child = reason.children.find(item => item.code === subReasonCode);
    if (child) return child.defaultImpact;
  }
  return 'WHOLE_ORDER';
}

/** 由二级原因反查一级原因：只提交子原因时也能补出主因 */
export function reasonOfSub(subReasonCode) {
  for (const reason of REASON_TREE) {
    if (reason.children.some(child => child.code === subReasonCode)) return reason.code;
  }
  return null;
}

export function reasonLabel(code) {
  return REASON_LABELS[code] || code || '—';
}

export function subReasonLabel(code) {
  return SUB_REASON_LABELS[code] || code || '—';
}

export function impactLabel(code) {
  return IMPACT_SCOPES[code]?.label || code || '—';
}

export function remedyLabel(code) {
  return REMEDIES.find(item => item.code === code)?.label || code || '—';
}

/** 旧数据的展示：三列全空时退回「事由 + 损害程度」，不是显示成空白 */
export function claimFactsText(source = {}) {
  const reason = reasonLabel(source.reasonCode);
  if (!source.subReasonCode && !source.impactScope && !source.remedyType) {
    return source.damageLevel ? `${reason} · 损害程度 ${source.damageLevel}` : reason;
  }
  const parts = [reason];
  if (source.subReasonCode) parts.push(subReasonLabel(source.subReasonCode));
  if (source.impactScope) parts.push(impactLabel(source.impactScope));
  if (source.remedyType) parts.push(remedyLabel(source.remedyType));
  return parts.join(' · ');
}

/** 可退上限：售后要扣掉此前已退的部分 */
export function refundableOf(order = {}, override) {
  if (override != null && Number.isFinite(Number(override))) return round2(Number(override));
  const amount = Number(order.amount ?? 0);
  const refunded = Number(order.refundedAmount ?? 0);
  return round2(Math.max(0, amount - (order.status === 'COMPLETED' || order.afterSale ? refunded : 0)));
}

/**
 * 金额建议。Phase 1 只做保守建议，不硬编码任何判责比例：
 * - 全额：自动填可退上限；
 * - 部分：保留用户输入，没填时给上限的一半并提示可改。
 * 建议金额只是协商参考，不进入裁决计算。
 */
export function suggestAmount(order = {}, selection = {}) {
  const cap = refundableOf(order, selection.refundable);
  if (selection.remedyType === 'PARTIAL_REFUND') {
    const typed = Number(selection.amount);
    if (Number.isFinite(typed) && typed > 0 && typed < cap) return round2(typed);
    return round2(cap / 2);
  }
  return cap;
}

function round2(value) {
  return Math.round((Number(value) + Number.EPSILON) * 100) / 100;
}
