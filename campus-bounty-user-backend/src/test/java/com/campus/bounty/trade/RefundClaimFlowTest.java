package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.CaseStage;
import com.campus.bounty.dispute.CaseStatus;
import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.DisputeCase;
import com.campus.bounty.dispute.DisputeCaseRepository;
import com.campus.bounty.dispute.ImpactScope;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.RemedyType;
import com.campus.bounty.dispute.SubReasonCode;
import com.campus.bounty.support.DeliveryFixtures;
import com.campus.bounty.trade.dto.EscalateClaimReq;
import com.campus.bounty.trade.dto.RefundClaimReq;
import com.campus.bounty.trade.dto.PublishReq;
import com.campus.bounty.user.User;
import com.campus.bounty.user.UserService;
import com.campus.bounty.wallet.ReconService;
import com.campus.bounty.wallet.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 退款 / 售后协商：买家不满意的第一站。
 *
 * <p>要守住的四条线：
 * <ol>
 *   <li>协商期间订单必须停下来——否则「一边谈退款、一边自动确认放款」会同时发生；</li>
 *   <li>谈成了钱要当场结清，且资金守恒（退款 + 放款 = 订单金额）；</li>
 *   <li>谈崩了才允许立案，没谈过不许直接上小法庭；</li>
 *   <li>售后的钱来自卖家余额，不能去动已经清零的冻结款。</li>
 * </ol>
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class RefundClaimFlowTest {
    @Autowired RefundClaimService claimService;
    @Autowired RefundClaimRepository claimRepository;
    @Autowired TradeOrderService orderService;
    @Autowired TradeOrderRepository orderRepository;
    @Autowired TradePostService postService;
    @Autowired DisputeCaseRepository caseRepository;
    @Autowired WalletService walletService;
    @Autowired UserService userService;
    @Autowired ReconService reconService;

    @Test
    void claim_pauses_the_order_without_moving_money() {
        Scene scene = ongoingOrder("协商暂停订单");

        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(), refund("做了一半发现不对"));

        assertEquals(RefundClaimStatus.PENDING, claim.getStatus());
        assertEquals(RefundClaimScope.ONGOING, claim.getScope());
        assertEquals("IN_PROGRESS", claim.getFromStatus(), "记住协商前的状态，后面要原路退回");
        assertEquals(OrderStatus.REFUNDING, order(scene.orderId).getStatus());
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getFrozen()
                .compareTo(new BigDecimal("10.00")), "协商不动钱，托管照旧冻结");
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance().signum());
    }

    @Test
    void seller_agrees_full_refund_and_escrow_closes() {
        Scene scene = ongoingOrder("协商全额退款");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(), refund("没按要求做"));
        BigDecimal gapBefore = escrowGap();

        claimService.agree(claim.getId(), scene.seller.getId(), "可以，退你");

        TradeOrder settled = order(scene.orderId);
        assertEquals(OrderStatus.CANCELLED, settled.getStatus());
        assertEquals("AGREEMENT", settled.getCancelBy());
        assertEquals(0, settled.getCancelPenalty().signum(), "协商一致没有违约方，不收违约金");
        assertEquals(0, settled.getRefundedAmount().compareTo(new BigDecimal("10.00")));
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(new BigDecimal("100.00")), "全额退回买家");
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getFrozen().signum());
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance().signum());
        assertEquals(0, escrowGap().compareTo(gapBefore), "全额退款不能改变托管缺口");
        assertEquals(RefundClaimStatus.AGREED, claim(scene.orderId).getStatus());
    }

    @Test
    void seller_agrees_partial_refund_and_split_stays_balanced() {
        Scene scene = ongoingOrder("协商部分退款");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, DamageLevel.MINOR, new BigDecimal("4.00"), "只值一半钱"));
        BigDecimal gapBefore = escrowGap();

        claimService.agree(claim.getId(), scene.seller.getId(), "各让一步");

        TradeOrder settled = order(scene.orderId);
        assertEquals(OrderStatus.CANCELLED, settled.getStatus());
        assertEquals(0, settled.getRefundedAmount().compareTo(new BigDecimal("4.00")));
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(new BigDecimal("94.00")), "买家拿回 4 元");
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance()
                .compareTo(new BigDecimal("6.00")), "剩余 6 元放给接单者");
        assertEquals(0, escrowGap().compareTo(gapBefore), "拆分结算不能改变托管缺口");
    }

    @Test
    void rejection_restores_the_order_and_unlocks_escalation() {
        Scene scene = ongoingOrder("拒绝后升级");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(), refund("我觉得不行"));

        claimService.reject(claim.getId(), scene.seller.getId(), "已经按约定交付，不同意退");

        assertEquals(OrderStatus.IN_PROGRESS, order(scene.orderId).getStatus(), "拒绝即回到协商前状态");
        assertEquals(RefundClaimStatus.REJECTED, claim(scene.orderId).getStatus());
        assertEquals("已经按约定交付，不同意退", claim(scene.orderId).getSellerReply());
        assertNotNull(claimService.escalate(claim.getId(), scene.buyer.getId(), null),
                "拒绝之后必须留下升级通道，否则买家只能吃闷亏");
    }

    @Test
    void escalation_creates_case_only_after_negotiation_failed() {
        Scene scene = ongoingOrder("谈崩上法庭");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(), refund("完全不符要求"));

        assertThrows(BizException.class,
                () -> claimService.escalate(claim.getId(), scene.buyer.getId(), null),
                "对方还在答复期内，不能直接立案");

        claimService.reject(claim.getId(), scene.seller.getId(), "不同意");
        DisputeCase dispute = claimService.escalate(claim.getId(), scene.buyer.getId(), null);

        DisputeCase saved = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseType.APPEAL, saved.getCaseType());
        assertEquals(CaseStage.L2, saved.getStage(), "500 元以下的纠纷仍走小法庭");
        assertEquals(claim.getId(), saved.getRefundClaimId(), "案件要记得自己是从协商升级来的");
        assertEquals(OrderStatus.DISPUTED, order(scene.orderId).getStatus());
        assertEquals(RefundClaimStatus.ESCALATED, claim(scene.orderId).getStatus());
        assertEquals(dispute.getId(), claim(scene.orderId).getEscalatedCaseId());
    }

    @Test
    void timeout_auto_refunds_instead_of_pushing_buyer_to_court() {
        Scene scene = ongoingOrder("超时自动退款");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(), refund("等不到人答复"));
        RefundClaim stored = claimRepository.findById(claim.getId()).orElseThrow();
        stored.setRespondDeadline(LocalDateTime.now().minusMinutes(1));
        claimRepository.saveAndFlush(stored);
        BigDecimal gapBefore = escrowGap();

        assertTrue(claimService.expireIfDue(claim.getId()));

        RefundClaim auto = claim(scene.orderId);
        assertEquals(RefundClaimStatus.AUTO_REFUNDED, auto.getStatus());
        assertTrue(auto.isLateRespond(), "超时要留痕，卖家事后查得出是自己错过了答复期");
        // 沉默的后果是退款，不是让买家再去排 48 小时举证
        assertEquals(OrderStatus.CANCELLED, order(scene.orderId).getStatus());
        assertEquals("AUTO_REFUND", order(scene.orderId).getCancelBy());
        assertEquals(0, order(scene.orderId).getCancelPenalty().signum(), "超时自动退款不额外罚款");
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(new BigDecimal("100.00")), "全额退回买家");
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance().signum());
        assertEquals(0, escrowGap().compareTo(gapBefore));
        assertThrows(BizException.class, () -> claimService.escalate(claim.getId(), scene.buyer.getId(), null),
                "钱已经全退了，没有可争的标的");
    }

    @Test
    void auto_refund_shortfall_still_opens_the_platform_door() {
        Scene scene = completedOrder("售后超时余额不足");
        // 卖家先把余额转走，退款只能退到 0
        walletService.moveAvailableUpTo(scene.seller.getId(), register("rc_sink").getId(),
                new BigDecimal("10.00"), null, "TEST_OUT", "TEST_IN", "腾空余额");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, DamageLevel.MAJOR, null, "东西一直没修好"));
        RefundClaim stored = claimRepository.findById(claim.getId()).orElseThrow();
        stored.setRespondDeadline(LocalDateTime.now().minusMinutes(1));
        claimRepository.saveAndFlush(stored);

        assertTrue(claimService.expireIfDue(claim.getId()));

        RefundClaim auto = claim(scene.orderId);
        assertEquals(RefundClaimStatus.AUTO_REFUNDED, auto.getStatus());
        assertTrue(auto.hasUnrefundedShortfall(), "余额不足时差额必须留出追偿通道");
        assertEquals(0, auto.getRefundedAmount().signum());
        assertNotNull(claimService.escalate(claim.getId(), scene.buyer.getId(), null),
                "差额没人补，买家还得能找平台");
    }

    @Test
    void buyer_cannot_skip_negotiation_when_opening_a_case() {
        Scene scene = ongoingOrder("跳过协商");
        BizException error = assertThrows(BizException.class, () -> claimService.assertNegotiatedBeforeCase(
                scene.orderId, scene.buyer.getId(), CaseType.APPEAL));
        assertTrue(error.getMessage().contains("协商"), "提示要说清楚下一步该做什么");

        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(), refund("先沟通看看"));
        claimService.reject(claim.getId(), scene.seller.getId(), "不退");
        claimService.assertNegotiatedBeforeCase(scene.orderId, scene.buyer.getId(), CaseType.APPEAL);

        // 卖家没有退款入口，不受协商前置限制
        claimService.assertNegotiatedBeforeCase(scene.orderId, scene.seller.getId(), CaseType.APPEAL);
    }

    @Test
    void withdraw_restores_order_without_money_movement() {
        Scene scene = ongoingOrder("撤回申请");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(), refund("先试试看效果"));

        claimService.withdraw(claim.getId(), scene.buyer.getId());

        assertEquals(RefundClaimStatus.WITHDRAWN, claim(scene.orderId).getStatus());
        assertEquals(OrderStatus.IN_PROGRESS, order(scene.orderId).getStatus());
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getFrozen()
                .compareTo(new BigDecimal("10.00")));
    }

    @Test
    void after_sale_claim_refunds_from_seller_balance() {
        Scene scene = completedOrder("售后协商退款");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, DamageLevel.MODERATE, new BigDecimal("3.00"), "第二天就坏了"));

        assertEquals(RefundClaimScope.AFTER_SALE, claim.getScope(), "已完成订单自动归到售后");
        assertEquals(OrderStatus.COMPLETED, order(scene.orderId).getStatus(), "售后协商不改订单状态，钱早结算完了");
        BigDecimal gapBefore = escrowGap();

        claimService.agree(claim.getId(), scene.seller.getId(), "退三块");

        TradeOrder settled = order(scene.orderId);
        assertEquals(0, settled.getRefundedAmount().compareTo(new BigDecimal("3.00")));
        assertEquals(OrderStatus.COMPLETED, settled.getStatus(), "部分退款后仍是已完成");
        assertEquals(0, walletService.getOrCreate(scene.seller.getId()).getBalance()
                .compareTo(new BigDecimal("7.00")), "退款从卖家可用余额扣");
        assertEquals(0, walletService.getOrCreate(scene.buyer.getId()).getBalance()
                .compareTo(new BigDecimal("93.00")));
        assertEquals(0, escrowGap().compareTo(gapBefore), "售后退款只动可用余额，不动托管");
    }

    @Test
    void after_sale_negotiation_failure_escalates_to_admin_stage() {
        Scene scene = completedOrder("售后谈崩");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, DamageLevel.MAJOR, null, "基本不能用"));
        claimService.reject(claim.getId(), scene.seller.getId(), "我交的就是这个");

        DisputeCase dispute = claimService.escalate(claim.getId(), scene.buyer.getId(), null);

        DisputeCase saved = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(CaseType.AFTER_SALE, saved.getCaseType());
        assertEquals(CaseStage.L3, saved.getStage(), "售后不交给社区陪审");
        assertEquals(OrderStatus.AFTER_SALE, order(scene.orderId).getStatus());
        assertEquals(claim.getId(), saved.getRefundClaimId());
    }

    @Test
    void claim_rules_guard_amount_role_and_duplication() {
        Scene scene = ongoingOrder("规则校验");
        assertThrows(BizException.class, () -> claimService.create(scene.orderId, scene.seller.getId(),
                refund("卖家不能申请退款")), "只有付钱的一方可以要求退钱");
        assertThrows(BizException.class, () -> claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, DamageLevel.MINOR,
                        new BigDecimal("11.00"), "想多退一点")), "退款金额不能超过订单金额");

        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(), refund("第一次申请"));
        assertThrows(BizException.class, () -> claimService.create(scene.orderId, scene.buyer.getId(),
                refund("第二次申请")), "同一订单只能有一张待答复的协商单");
        assertThrows(BizException.class, () -> claimService.agree(claim.getId(), scene.buyer.getId(), "自己批自己"),
                "只有接单者可以答复");
    }

    @Test
    void confirm_is_blocked_while_negotiating() {
        Scene scene = ongoingOrder("协商中不能确认");
        // 让订单先走到待确认，再发起退款：此时确认入口必须失效
        orderService.deliver(scene.orderId, scene.seller.getId(), DeliveryFixtures.online());
        assertEquals(OrderStatus.CONFIRMING, order(scene.orderId).getStatus());
        claimService.create(scene.orderId, scene.buyer.getId(), refund("交付的东西不对"));

        assertEquals(OrderStatus.REFUNDING, order(scene.orderId).getStatus());
        assertThrows(BizException.class, () -> orderService.confirm(scene.orderId, scene.buyer.getId()));
    }

    @Test
    void structured_claim_persists_the_facts_and_derives_damage() {
        Scene scene = ongoingOrder("结构化退款");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, null, new BigDecimal("4.00"),
                        "笔记缺了后三章", SubReasonCode.NEEDS_REWORK, ImpactScope.PARTIAL_ITEM,
                        RemedyType.PARTIAL_REFUND));

        assertEquals(SubReasonCode.NEEDS_REWORK, claim.getSubReasonCode());
        assertEquals(ImpactScope.PARTIAL_ITEM, claim.getImpactScope());
        assertEquals(RemedyType.PARTIAL_REFUND, claim.getRemedyType());
        assertEquals(DamageLevel.MAJOR, claim.getDamageLevel(), "档位由子原因派生，不是用户自选");
        assertEquals(0, claim.getAmount().compareTo(new BigDecimal("4.00")), "部分退款保留用户金额");
    }

    @Test
    void client_damage_level_is_ignored_when_the_facts_are_given() {
        Scene scene = ongoingOrder("忽略客户端档位");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, DamageLevel.MINOR, new BigDecimal("4.00"),
                        "需要大量返工", SubReasonCode.NEEDS_REWORK, ImpactScope.PARTIAL_ITEM,
                        RemedyType.PARTIAL_REFUND));

        assertEquals(DamageLevel.MAJOR, claim.getDamageLevel(),
                "申请人自选的档位会让比例失真，结构化请求一律以事实为准");
    }

    @Test
    void full_refund_overrides_a_smaller_client_amount() {
        Scene scene = ongoingOrder("全额退款覆盖金额");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, null, new BigDecimal("3.00"),
                        "完全不能用", SubReasonCode.UNUSABLE, ImpactScope.WHOLE_ORDER,
                        RemedyType.FULL_REFUND));

        assertEquals(0, claim.getAmount().compareTo(new BigDecimal("10.00")),
                "选了全额却填小额时，服务端按可退上限覆盖，避免表里不一");
        assertEquals(RemedyType.FULL_REFUND, claim.getRemedyType());
        assertEquals(DamageLevel.TOTAL, claim.getDamageLevel());
    }

    @Test
    void a_claim_with_only_a_reason_falls_back_to_that_reason_default_level() {
        // 退款单现在只要求「哪一类问题」：具体情形与影响范围留空，描述也可以不写。
        // 档位按该事由最轻的口径起算，管理员裁决时按证据改档。
        Scene scene = ongoingOrder("只选事由");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, null, null, "",
                        null, null, RemedyType.FULL_REFUND));

        assertNull(claim.getSubReasonCode(), "没细说就不该编一个具体情形");
        assertNull(claim.getImpactScope());
        assertEquals(DamageLevel.MINOR, claim.getDamageLevel());
        assertEquals(RemedyType.FULL_REFUND, claim.getRemedyType());
        assertEquals("", claim.getReason(), "描述可留空");
        assertEquals(0, claim.getAmount().compareTo(new BigDecimal("10.00")), "全额退款取可退上限");
    }

    @Test
    void partial_refund_without_a_description_is_accepted() {
        Scene scene = ongoingOrder("部分退款不写描述");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.MISMATCH, null, new BigDecimal("4.00"), null,
                        null, null, RemedyType.PARTIAL_REFUND));

        assertEquals(RemedyType.PARTIAL_REFUND, claim.getRemedyType());
        assertEquals(0, claim.getAmount().compareTo(new BigDecimal("4.00")));
        assertEquals(DamageLevel.MINOR, claim.getDamageLevel(), "内容不符默认按细微不符起算");
    }

    @Test
    void same_side_late_leaf_is_rejected_for_the_buyer() {
        Scene scene = ongoingOrder("角色不匹配");
        assertThrows(BizException.class, () -> claimService.create(scene.orderId, scene.buyer.getId(),
                        new RefundClaimReq(null, ReasonCode.NO_SHOW, null, null, "买家自己没到场",
                                SubReasonCode.BUYER_NO_SHOW, ImpactScope.WHOLE_ORDER, RemedyType.FULL_REFUND)),
                "「买家未到场」只能由接单者提出，不能让申请人自认责任");
    }

    @Test
    void escalation_inherits_the_structured_facts() {
        Scene scene = ongoingOrder("升级继承事实");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, null, new BigDecimal("4.00"),
                        "笔记缺了后三章", SubReasonCode.NEEDS_REWORK, ImpactScope.PARTIAL_ITEM,
                        RemedyType.PARTIAL_REFUND));
        claimService.reject(claim.getId(), scene.seller.getId(), "我交的就是这些");

        DisputeCase dispute = claimService.escalate(claim.getId(), scene.buyer.getId(), null);

        DisputeCase saved = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(SubReasonCode.NEEDS_REWORK, saved.getSubReasonCode());
        assertEquals(ImpactScope.PARTIAL_ITEM, saved.getImpactScope());
        assertEquals(RemedyType.PARTIAL_REFUND, saved.getRemedyType());
        assertEquals(DamageLevel.MAJOR, saved.getDamageLevel(), "案件按同一套事实派生，不重新问用户");
    }

    @Test
    void changing_the_reason_on_escalation_drops_the_old_leaf() {
        Scene scene = ongoingOrder("换事由不继承旧叶子");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, null, null, "质量有问题",
                        SubReasonCode.NEEDS_REWORK, ImpactScope.PARTIAL_ITEM, RemedyType.FULL_REFUND));
        claimService.reject(claim.getId(), scene.seller.getId(), "不同意");

        DisputeCase dispute = claimService.escalate(claim.getId(), scene.buyer.getId(),
                new EscalateClaimReq(ReasonCode.LATE, null, null, null, null, null));

        DisputeCase saved = caseRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(ReasonCode.LATE, saved.getReasonCode());
        assertEquals(SubReasonCode.LATE_LE_1H, saved.getSubReasonCode(),
                "旧叶子属于质量问题，不能挂到迟到下面");
        assertEquals(DamageLevel.MINOR, saved.getDamageLevel());
    }

    @Test
    void mismatched_reason_and_leaf_is_rejected_on_escalation() {
        Scene scene = ongoingOrder("事由与叶子不一致");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                refund("质量有问题"));
        claimService.reject(claim.getId(), scene.seller.getId(), "不同意");

        assertThrows(BizException.class, () -> claimService.escalate(claim.getId(), scene.buyer.getId(),
                        new EscalateClaimReq(ReasonCode.QUALITY, null, null,
                                SubReasonCode.LATE_GT_6H, null, null)),
                "「质量问题 + 迟到子原因」会派生错档位，必须在入口就拦住");
    }

    @Test
    void escalating_a_claim_without_description_still_produces_a_readable_case() {
        // 描述可选 → 协商单可能是空的；立案时必须有可读事实，否则陪审员只看到空白
        Scene scene = ongoingOrder("无描述升级");
        RefundClaim claim = claimService.create(scene.orderId, scene.buyer.getId(),
                new RefundClaimReq(null, ReasonCode.QUALITY, null, null, "", null, null,
                        RemedyType.FULL_REFUND));
        claimService.reject(claim.getId(), scene.seller.getId(), "不同意");

        DisputeCase dispute = claimService.escalate(claim.getId(), scene.buyer.getId(), null);

        DisputeCase saved = caseRepository.findById(dispute.getId()).orElseThrow();
        assertTrue(saved.getReason().contains("未填写描述"), "补的是一句过程事实");
        assertEquals(DamageLevel.MINOR, saved.getDamageLevel(), "沿用协商单的默认档位");
        assertNull(saved.getSubReasonCode());
    }

    private RefundClaimReq refund(String reason) {
        return new RefundClaimReq(null, ReasonCode.QUALITY, DamageLevel.MAJOR, null, reason);
    }

    private record Scene(Long orderId, User buyer, User seller) {
    }

    /**
     * 托管缺口 = 冻结合计 − 在途订单金额合计。
     *
     * <p>断言「操作前后缺口不变」而不是「对账 BALANCED」：共享 H2 里其他用例留下的
     * 单据会让全局对账常年不平，那种噪声与本次改动无关，却会让这条断言随机变红。
     */
    private BigDecimal escrowGap() {
        return reconService.run(java.time.LocalDate.now()).getDiff();
    }

    private RefundClaim claim(Long orderId) {
        return claimRepository.findFirstByOrderIdOrderByIdDesc(orderId).orElseThrow();
    }

    private TradeOrder order(Long orderId) {
        return orderRepository.findById(orderId).orElseThrow();
    }

    /** 充值 100 → 发单 10 → 接单，停在 IN_PROGRESS（买家余额 90、冻结 10） */
    private Scene ongoingOrder(String title) {
        User buyer = register("rc_buyer");
        User seller = register("rc_seller");
        walletService.recharge(buyer.getId(), new BigDecimal("100.00"));
        TradeOrder accepted = accept(publish(buyer, title), seller);
        return new Scene(accepted.getId(), buyer, seller);
    }

    /** 走到 COMPLETED：买家余额 90、卖家余额 10、冻结 0 */
    private Scene completedOrder(String title) {
        Scene scene = ongoingOrder(title);
        orderService.deliver(scene.orderId, scene.seller.getId(), DeliveryFixtures.online());
        orderService.confirm(scene.orderId, scene.buyer.getId());
        assertEquals(OrderStatus.COMPLETED, order(scene.orderId).getStatus());
        return scene;
    }

    private TradeOrder publish(User buyer, String title) {
        PublishReq request = new PublishReq();
        request.setTitle(title);
        request.setDescription("协商用例");
        request.setPrice(new BigDecimal("10.00"));
        request.setCategory("跑腿");
        request.setDeadline(LocalDateTime.now().plusDays(1));
        TradePost post = postService.publish(buyer.getId(), request);
        return orderRepository.findByPostIdAndStatusNot(post.getId(), OrderStatus.CANCELLED).orElseThrow();
    }

    private TradeOrder accept(TradeOrder pending, User seller) {
        return orderService.accept(pending.getId(), seller.getId());
    }

    private User register(String prefix) {
        return userService.register(prefix + "_" + System.nanoTime(), "123456", "123456", "协商测试");
    }
}
