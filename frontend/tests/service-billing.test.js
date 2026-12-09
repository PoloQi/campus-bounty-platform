import test from 'node:test';
import assert from 'node:assert/strict';

import {
  billingModeOf,
  billingModeLabel,
  billingModeTitle,
  billingModeNote,
  hourlyAmount,
  perItemAmount,
  normalizeItemCount,
  usesSlots,
  MAX_ITEM_COUNT,
  slotHours,
} from '../service-billing.js';

const slot = (startAt, endAt) => ({startAt, endAt});

test('缺失或未知计费方式按预约固定价处理', () => {
  assert.equal(billingModeOf({}), 'FIXED_SLOT');
  assert.equal(billingModeOf({billingMode: 'MYSTERY'}), 'FIXED_SLOT');
  assert.equal(billingModeOf({billingMode: 'DIRECT'}), 'DIRECT');
  assert.equal(billingModeOf({billingMode: 'PER_ITEM'}), 'PER_ITEM');
});

test('计费方式标签说明买家看到的价格含义', () => {
  assert.equal(billingModeLabel('DIRECT'), '一口价');
  assert.equal(billingModeLabel('HOURLY_SLOT'), '每小时');
  assert.equal(billingModeLabel('PER_ITEM'), '每件');
  assert.equal(billingModeLabel('FIXED_SLOT'), '预约制');
});

test('服务者中心的完整名称与说明区分四种卖法', () => {
  // 「预约制」在大厅够用，在管理页看不出金额是怎么算的
  assert.equal(billingModeTitle('DIRECT'), '一口价直购');
  assert.equal(billingModeTitle('HOURLY_SLOT'), '按小时计价');
  assert.equal(billingModeTitle('PER_ITEM'), '按件计价');
  assert.equal(billingModeTitle('FIXED_SLOT'), '预约固定价');
  assert.match(billingModeNote('DIRECT'), /下单即开始/);
  assert.match(billingModeNote('HOURLY_SLOT'), /实际时长/);
  assert.match(billingModeNote('PER_ITEM'), /件数/);
  assert.match(billingModeNote('FIXED_SLOT'), /金额固定/);
});

test('只有按档期成交的卖法需要排档期', () => {
  // 散落的 `mode !== 'DIRECT'` 只要漏掉一处，按件服务就会冒出「暂无可约时段」
  assert.equal(usesSlots('FIXED_SLOT'), true);
  assert.equal(usesSlots('HOURLY_SLOT'), true);
  assert.equal(usesSlots('DIRECT'), false);
  assert.equal(usesSlots('PER_ITEM'), false);
});

test('档期小时数按起止时刻计算', () => {
  const twoHours = slot('2026-12-08T14:00:00', '2026-12-08T16:00:00');
  const ninetyMinutes = slot('2026-12-08T14:00:00', '2026-12-08T15:30:00');
  assert.equal(slotHours(twoHours), 2);
  assert.equal(slotHours(ninetyMinutes), 1.5);
});

test('按时长计价使用每小时单价乘小时数并保留两位', () => {
  const twoHours = slot('2026-12-08T14:00:00', '2026-12-08T16:00:00');
  const ninetyMinutes = slot('2026-12-08T14:00:00', '2026-12-08T15:30:00');
  assert.equal(hourlyAmount(55, twoHours), 110);
  assert.equal(hourlyAmount(40, ninetyMinutes), 60);
});

test('按件计价使用每件单价乘件数', () => {
  assert.equal(perItemAmount(3, 4), 12);
  // 3.33 × 3 = 9.99，不能出现浮点尾巴
  assert.equal(perItemAmount(3.33, 3), 9.99);
  assert.equal(perItemAmount(2.5, 1), 2.5);
});

test('件数只能取正整数，空值与越界都要落到合法区间', () => {
  assert.equal(normalizeItemCount(4), 4);
  assert.equal(normalizeItemCount('3'), 3);
  // 小数向下取整：半个快递不存在，多收一件的钱更糟
  assert.equal(normalizeItemCount(3.9), 3);
  assert.equal(normalizeItemCount(0), 1);
  assert.equal(normalizeItemCount(-2), 1);
  assert.equal(normalizeItemCount(null), 1);
  assert.equal(normalizeItemCount('abc'), 1);
  assert.equal(normalizeItemCount(MAX_ITEM_COUNT + 10), MAX_ITEM_COUNT);
});
