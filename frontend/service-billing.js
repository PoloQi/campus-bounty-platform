export const BILLING_MODES = ['DIRECT', 'FIXED_SLOT', 'HOURLY_SLOT', 'PER_ITEM'];

/**
 * 一单最多几件。
 *
 * <p>按件计价本身不限制件数——「拿几个快递」的件数由买家自己说。但金额是乘出来的，
 * 一个手滑填成 99999 就会变成一笔远超履约额度的订单。这个上限只负责挡住明显的误输入，
 * 真实业务（几十杯奶茶、一推车快递）都还在里面。后端 {@code ServicePricing} 用同一个数字。
 */
export const MAX_ITEM_COUNT = 999;

export function billingModeOf(post) {
  return BILLING_MODES.includes(post?.billingMode) ? post.billingMode : 'FIXED_SLOT';
}

export function billingModeLabel(mode) {
  if (mode === 'DIRECT') return '一口价';
  if (mode === 'HOURLY_SLOT') return '每小时';
  if (mode === 'PER_ITEM') return '每件';
  return '预约制';
}

/**
 * 完整名称，给「管理自己卖的东西」的场景用。
 *
 * <p>大厅卡片要短：一屏 12 张卡，每张多两个字就挤掉了标题。
 * 服务者中心相反——「预约制」这三个字看不出金额是怎么算出来的，
 * 而服务者天天要判断的正是这件事。
 */
export function billingModeTitle(mode) {
  if (mode === 'DIRECT') return '一口价直购';
  if (mode === 'HOURLY_SLOT') return '按小时计价';
  if (mode === 'PER_ITEM') return '按件计价';
  return '预约固定价';
}

/** 这条服务的钱是怎么算出来的，一句话说清计价口径 */
export function billingModeNote(mode) {
  if (mode === 'DIRECT') return '同学不挑时段，下单即开始，交付期限从下单时刻起算。';
  if (mode === 'HOURLY_SLOT') return '每个档期按「每小时单价 × 实际时长」结算，时长不同金额不同。';
  if (mode === 'PER_ITEM') return '按「每件单价 × 件数」结算，适合代取快递、外卖这类一次好几件的活儿。';
  return '同学先挑一个可约时段，金额固定，与档期长短无关。';
}

/**
 * 这种卖法要不要排档期。
 *
 * <p>与后端 {@code ServiceBillingMode.usesSlots()} 同一个判断。各处写
 * {@code mode !== 'DIRECT'} 的话，每加一种「不排档期」的卖法都会漏掉一两处，
 * 于是服务者中心仍弹出档期表单、买家页仍显示「暂无档期」。
 */
export function usesSlots(mode) {
  return mode === 'FIXED_SLOT' || mode === 'HOURLY_SLOT';
}

export function slotHours(slot) {
  const start = new Date(slot?.startAt).getTime();
  const end = new Date(slot?.endAt).getTime();
  if (!Number.isFinite(start) || !Number.isFinite(end) || end <= start) return 0;
  return (end - start) / 3_600_000;
}

export function hourlyAmount(unitPrice, slot) {
  const amount = Number(unitPrice) * slotHours(slot);
  if (!Number.isFinite(amount)) return 0;
  return Math.round((amount + Number.EPSILON) * 100) / 100;
}

/**
 * 件数归一化：正整数，且落在 1..MAX_ITEM_COUNT。
 *
 * <p>下单金额是乘出来的，件数不能是「2.5 件」也不该是空值——
 * 与其让后端拒绝一次，不如在输入框这一层就收敛到一个说得通的数。
 */
export function normalizeItemCount(value) {
  const count = Math.floor(Number(value));
  if (!Number.isFinite(count) || count < 1) return 1;
  return Math.min(count, MAX_ITEM_COUNT);
}

/** 按件计价：每件单价 × 件数，四舍五入到分（与后端 ServicePricing.perItemAmount 同规则） */
export function perItemAmount(unitPrice, count) {
  const amount = Number(unitPrice) * normalizeItemCount(count);
  if (!Number.isFinite(amount)) return 0;
  return Math.round((amount + Number.EPSILON) * 100) / 100;
}
