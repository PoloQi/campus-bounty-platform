import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { dirname, resolve } from 'node:path';

import {
  REASON_TREE,
  REASON_LABELS,
  SUB_REASON_LABELS,
  filterReasonTree,
  subReasonsFor,
  impactsFor,
  defaultImpactFor,
  reasonOfSub,
  claimFactsText,
  refundableOf,
  suggestAmount,
} from '../refund-reasons.js';

const here = dirname(fileURLToPath(import.meta.url));

/** 后端枚举源文件：契约断言的另一半 */
const backendEnum = readFileSync(
  resolve(here, '../../campus-bounty-user-backend/src/main/java/com/campus/bounty/dispute/SubReasonCode.java'),
  'utf8',
);

test('进行中的订单不显示售后专属原因，售后不显示未交付/迟到/爽约', () => {
  const ongoing = filterReasonTree('IN_PROGRESS').map(item => item.code);
  assert.ok(ongoing.includes('NOT_DELIVERED'));
  assert.ok(ongoing.includes('LATE'));
  assert.ok(ongoing.includes('NO_SHOW'));

  const afterSale = filterReasonTree('COMPLETED').map(item => item.code);
  assert.ok(!afterSale.includes('NOT_DELIVERED'), '已完成的订单谈不上「没交付」');
  assert.ok(!afterSale.includes('LATE'));
  assert.ok(!afterSale.includes('NO_SHOW'));
  assert.ok(afterSale.includes('QUALITY'));
  assert.ok(afterSale.includes('MISMATCH'));
  assert.ok(afterSale.includes('DAMAGE'));
});

test('爽约与恶意申诉按发起方过滤，不会出现「我没到场」这种自认责任的选项', () => {
  const buyer = subReasonsFor('NO_SHOW', {order: 'IN_PROGRESS', sellerDispute: false});
  assert.deepEqual(buyer.map(item => item.code), ['SELLER_NO_SHOW']);

  const seller = subReasonsFor('NO_SHOW', {order: 'IN_PROGRESS', sellerDispute: true});
  assert.deepEqual(seller.map(item => item.code), ['BUYER_NO_SHOW']);

  assert.ok(!filterReasonTree('IN_PROGRESS', {sellerDispute: false}).some(item => item.code === 'ABUSE'));
  assert.ok(filterReasonTree('IN_PROGRESS', {sellerDispute: true}).some(item => item.code === 'ABUSE'));
});

test('子原因联动影响范围，且默认值一定在允许集合里', () => {
  assert.deepEqual(impactsFor('NEEDS_REWORK').map(item => item.code), ['PARTIAL_ITEM']);
  assert.deepEqual(impactsFor('ITEM_DAMAGED').map(item => item.code), ['EXTRA_LOSS', 'WHOLE_ORDER']);
  assert.equal(impactsFor('UNKNOWN_CODE').length, 0);

  for (const reason of REASON_TREE) {
    for (const child of reason.children) {
      assert.ok(child.impacts.includes(child.defaultImpact),
        `${child.code} 的默认影响范围不在允许集合里`);
      assert.equal(defaultImpactFor(child.code), child.defaultImpact);
      assert.equal(reasonOfSub(child.code), reason.code, `${child.code} 反查不到主因`);
    }
  }
});

test('每个二级原因都有中文文案，不会把 code 直接显示给用户', () => {
  for (const reason of REASON_TREE) {
    assert.ok(REASON_LABELS[reason.code], `主因 ${reason.code} 缺文案`);
    for (const child of reason.children) {
      assert.ok(SUB_REASON_LABELS[child.code], `子原因 ${child.code} 缺文案`);
      assert.notEqual(SUB_REASON_LABELS[child.code], child.code);
    }
  }
});

test('金额建议：全额取可退上限，部分默认一半且保留用户输入', () => {
  const order = {amount: 100, status: 'IN_PROGRESS'};
  assert.equal(suggestAmount(order, {remedyType: 'FULL_REFUND'}), 100);
  assert.equal(suggestAmount(order, {remedyType: 'PARTIAL_REFUND'}), 50);
  assert.equal(suggestAmount(order, {remedyType: 'PARTIAL_REFUND', amount: 30}), 30);
  // 填了超过上限的金额不静默截断，交给表单去提示
  assert.equal(suggestAmount(order, {remedyType: 'PARTIAL_REFUND', amount: 120}), 50);

  // 售后要扣掉此前已退的部分
  assert.equal(refundableOf({amount: 100, refundedAmount: 30, status: 'COMPLETED'}), 70);
  assert.equal(refundableOf({amount: 100, status: 'IN_PROGRESS'}), 100);
  assert.equal(suggestAmount({amount: 100, refundedAmount: 30, status: 'COMPLETED'},
    {remedyType: 'FULL_REFUND'}), 70);
});

test('旧数据展示：没有新字段时退回事由 + 损害程度', () => {
  assert.equal(claimFactsText({reasonCode: 'QUALITY', damageLevel: 'MAJOR'}), '质量有问题 · 损害程度 MAJOR');
  assert.match(claimFactsText({
    reasonCode: 'QUALITY',
    subReasonCode: 'NEEDS_REWORK',
    impactScope: 'PARTIAL_ITEM',
    remedyType: 'PARTIAL_REFUND',
  }), /质量有问题 · 需要大量返工 · 只有部分内容有问题 · 部分退款/);
});

/**
 * 契约断言：前端原因树的子原因 code 集合必须与后端 SubReasonCode 枚举一致
 * （后端多一个 UNSPECIFIED 占位，不对用户展示）。
 * 少了会漏选项，多了会把后端不认识的 code 提交上去。
 */
test('前端原因树与后端 SubReasonCode 枚举不漂移', () => {
  const body = backendEnum.slice(backendEnum.indexOf('public enum SubReasonCode'), backendEnum.indexOf('private final ReasonCode parent'));
  const backendCodes = [...body.matchAll(/^\s{4}([A-Z][A-Z0-9_]*)\s*\(/gm)].map(match => match[1]);
  assert.ok(backendCodes.length > 10, `没从 Java 枚举里解析出常量：${backendCodes}`);

  const frontendCodes = REASON_TREE.flatMap(reason => reason.children.map(child => child.code));
  const expected = backendCodes.filter(code => code !== 'UNSPECIFIED');
  assert.deepEqual([...new Set(frontendCodes)].sort(), expected.sort());
});
