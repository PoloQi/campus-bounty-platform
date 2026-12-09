package com.campus.bounty.dispute;

import com.campus.bounty.admin.AdminAuditService;
import com.campus.bounty.common.BizException;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.wallet.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 裁决复核。
 *
 * <p>复核是一道「换人再说一次」的闸门，因此三个身份必须互斥：申请人不能自己复核，
 * 原裁决人不能复核自己的单，原复核人也不能复核自己盖过章的单。
 * 少了任何一条，复核就退化成「再点一次同意」。
 *
 * <p>窗口以<b>裁决执行时间</b>为准，不用案件结案时间：结案时间会被改判、撤回、
 * 补录等各种动作改写，用它算 7 天窗口，同一张单在不同时刻会算出不同的截止日。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class VerdictAppealService {
    /** 复核申请窗口 */
    static final int APPEAL_DAYS = 7;

    private final VerdictAppealRepository appealRepository;
    private final VerdictRepository verdictRepository;
    private final DisputeCaseRepository caseRepository;
    private final TradeOrderRepository orderRepository;
    private final AdminAuditService adminAuditService;
    private final NotificationService notificationService;
    private final PenaltyService penaltyService;
    private final WalletService walletService;

    /** 复核结论入参：金额只在改判时填写，维持/驳回时会被忽略 */
    public record AppealDecision(VerdictAppealResult result, BigDecimal newRefundAmount,
                                 BigDecimal newReleaseAmount, DamageLevel damageLevel,
                                 Liability liability, String ruleCode, String comment) {
    }

    @Transactional
    public VerdictAppeal apply(Long verdictId, Long userId, String reason, String evidence) {
        if (reason == null || reason.isBlank()) {
            throw new BizException("请说明申请复核的理由");
        }
        if (reason.strip().length() > 500) {
            throw new BizException("复核理由不超过 500 字");
        }
        if (evidence != null && evidence.length() > 1000) {
            throw new BizException("补充说明不超过 1000 字");
        }

        Verdict verdict = verdictRepository.findById(verdictId)
                .orElseThrow(() -> new BizException("裁决单不存在"));
        if (verdict.getStatus() != VerdictStatus.EXECUTED) {
            throw new BizException("裁决尚未执行，无需申请复核");
        }
        DisputeCase dispute = caseRepository.findById(verdict.getCaseId())
                .orElseThrow(() -> new BizException("案件不存在"));
        if (!dispute.isParticipant(userId)) {
            throw new BizException("只有案件双方可以申请复核");
        }

        LocalDateTime executedAt = verdict.getExecutedAt();
        if (executedAt == null) {
            throw new BizException("裁决缺少执行时间，无法计算复核窗口");
        }
        LocalDateTime deadline = executedAt.plusDays(APPEAL_DAYS);
        if (LocalDateTime.now().isAfter(deadline)) {
            throw new BizException("已超过 " + APPEAL_DAYS + " 天复核申请期");
        }
        if (appealRepository.countByCaseIdAndApplicantId(dispute.getId(), userId) > 0) {
            throw new BizException("同一案件每方只能申请一次复核");
        }

        VerdictAppeal appeal = new VerdictAppeal();
        appeal.setVerdictId(verdictId);
        appeal.setCaseId(dispute.getId());
        appeal.setApplicantId(userId);
        appeal.setStage("L3");
        appeal.setReason(reason.strip());
        appeal.setEvidence(evidence == null || evidence.isBlank() ? null : evidence.strip());
        appeal.setStatus(VerdictAppealStatus.PENDING);
        appeal.setExpireAt(deadline);
        VerdictAppeal saved = appealRepository.save(appeal);

        Long counterpart = userId.equals(dispute.getAppellantId())
                ? dispute.getRespondentId() : dispute.getAppellantId();
        if (counterpart != null) {
            notificationService.push(counterpart, "VERDICT_APPEAL_OPENED",
                    "对方对订单 #" + dispute.getOrderId() + " 的裁决结果申请了复核", dispute.getOrderId());
        }
        log.info("Verdict appeal {} opened for verdict {} by user {}", saved.getId(), verdictId, userId);
        return saved;
    }

    /**
     * 受理复核。
     *
     * <p>加锁顺序与执行裁决一致：「订单 → 案件 → 裁决 → 钱包」。
     * 先无锁读申请单只为拿到 caseId，不能一上来就锁申请单——那会与 execute 的
     * 加锁顺序交叉，形成 execute 等申请单、handle 等订单的死锁。
     */
    @Transactional
    public VerdictAppeal handle(Long appealId, Long reviewerId, AppealDecision decision) {
        if (decision == null || decision.result() == null) {
            throw new BizException("请填写复核结论");
        }
        // 先只取关系 id，再按「订单 → 案件 → 裁决 → 申诉」加锁。
        // 这里不能先 findById 读实体：它会把申诉单放进一级缓存，加锁查询命中的仍是旧状态，
        // 幂等判断随即失效，同一张申请会被受理两次、差额被搬两次。
        VerdictAppealRepository.AppealRef ref = appealRepository.findRefById(appealId)
                .orElseThrow(() -> new BizException("复核申请不存在"));
        Long orderId = caseRepository.findOrderIdById(ref.getCaseId())
                .orElseThrow(() -> new BizException("案件不存在"));
        TradeOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        DisputeCase dispute = caseRepository.findByIdForUpdate(ref.getCaseId())
                .orElseThrow(() -> new BizException("案件不存在"));
        Verdict original = verdictRepository.findByIdForUpdate(ref.getVerdictId())
                .orElseThrow(() -> new BizException("原裁决单不存在"));
        VerdictAppeal appeal = appealRepository.findByIdForUpdate(appealId)
                .orElseThrow(() -> new BizException("复核申请不存在"));
        if (appeal.getStatus().terminal()) {
            return appeal;
        }

        if (reviewerId == null) {
            throw new BizException("复核人不能为空");
        }
        if (reviewerId.equals(appeal.getApplicantId())) {
            throw new BizException("申请人不能复核自己提出的申请");
        }
        if (reviewerId.equals(original.getCreatedBy())) {
            throw new BizException("原裁决人不能复核自己的裁决");
        }
        if (original.getReviewedBy() != null && !Verdict.SYSTEM_REVIEWER.equals(original.getReviewedBy())
                && reviewerId.equals(original.getReviewedBy())) {
            throw new BizException("原复核人不能重复复核同一案件");
        }

        VerdictAppealResult result = decision.result();
        if (result.changesMoney()) {
            if (dispute.getCaseType() == CaseType.AFTER_SALE) {
                throw new BizException("售后按次结算，不支持改判；如有异议请重新发起售后");
            }
            if (dispute.getCaseType() == CaseType.RECLAIM) {
                // 追回同样按次结算：钱已经划过一次，改判要反向再划，方向一错就是凭空造钱
                throw new BizException("申诉追回按次结算，不支持改判；如需追回更多请另案处理");
            }
            applyReplacement(appeal, dispute, order, original, reviewerId, decision);
        } else {
            closeWithoutMoney(appeal, result, reviewerId, decision.comment());
        }

        adminAuditService.record(reviewerId, "HANDLE_VERDICT_APPEAL", "VERDICT_APPEAL", appealId,
                "案件 #" + dispute.getId() + " 复核结论 " + result
                        + (decision.comment() == null ? "" : "：" + decision.comment()));

        Long other = appeal.getApplicantId().equals(dispute.getAppellantId())
                ? dispute.getRespondentId() : dispute.getAppellantId();
        notificationService.push(appeal.getApplicantId(), "VERDICT_APPEAL_HANDLED",
                "你对订单 #" + dispute.getOrderId() + " 的复核申请已有结论：" + result, dispute.getOrderId());
        if (other != null) {
            notificationService.push(other, "VERDICT_APPEAL_HANDLED",
                    "订单 #" + dispute.getOrderId() + " 的复核已有结论：" + result, dispute.getOrderId());
        }
        return appealRepository.findById(appealId).orElseThrow();
    }

    /** 某张裁决单的复核申请，仅案件双方与管理员可见 */
    @Transactional(readOnly = true)
    public java.util.List<VerdictAppeal> listByVerdict(Long verdictId, Long viewerId) {
        Verdict verdict = verdictRepository.findById(verdictId)
                .orElseThrow(() -> new BizException("裁决单不存在"));
        DisputeCase dispute = caseRepository.findById(verdict.getCaseId())
                .orElseThrow(() -> new BizException("案件不存在"));
        if (!dispute.isParticipant(viewerId)) {
            throw new BizException("只有案件双方可以查看复核申请");
        }
        return appealRepository.findByVerdictIdOrderByIdAsc(verdictId);
    }

    /** 管理端队列：不传状态时只列待处理（PENDING/REVIEWING），避免历史单据淹没队列 */
    @Transactional(readOnly = true)
    public java.util.List<VerdictAppeal> list(String status) {
        if (status == null || status.isBlank()) {
            return appealRepository.findByStatusInOrderByIdDesc(
                    java.util.List.of(VerdictAppealStatus.PENDING, VerdictAppealStatus.REVIEWING));
        }
        VerdictAppealStatus wanted;
        try {
            wanted = VerdictAppealStatus.valueOf(status.strip().toUpperCase());
        } catch (IllegalArgumentException error) {
            throw new BizException("未知的复核状态：" + status);
        }
        return appealRepository.findByStatusOrderByIdDesc(wanted);
    }

    /** 维持 / 不予受理：只写结论，一分钱不动 */
    private void closeWithoutMoney(VerdictAppeal appeal, VerdictAppealResult result,
                                   Long reviewerId, String comment) {
        appeal.setStatus(VerdictAppealStatus.valueOf(result.name()));
        appeal.setResult(result);
        appeal.setReviewerId(reviewerId);
        appeal.setComment(comment == null || comment.isBlank() ? null : comment.strip());
        appeal.setHandledAt(LocalDateTime.now());
        appealRepository.save(appeal);
    }

    /**
     * 改判：只移动差额，绝不重新结算整单。
     *
     * <p>原裁决已执行、钱已分完，再走一遍 settleSplit 会因为没有冻结款直接失败；
     * 强行重算还会把「已经付过的钱」重复付一次。
     *
     * <p>不再走一遍 maker-checker（出单 → 复核 → 执行）：原裁决已经落地，
     * 再造一张 PENDING 单会把案件拉回 VERDICT，7 天窗口与状态机都会变得难以自洽。
     * 「换人」由受理人承担——他既不是原裁决人、也不是原复核人、更不是申请人，
     * 且全过程写审计。这个取舍是有代价的，所以注释必须留着。
     */
    private void applyReplacement(VerdictAppeal appeal, DisputeCase dispute, TradeOrder order,
                                  Verdict original, Long reviewerId, AppealDecision decision) {
        BigDecimal amount = order.getAmount();
        BigDecimal newRefund = decision.newRefundAmount() == null
                ? nz(original.getRefundAmount()) : decision.newRefundAmount();
        BigDecimal newRelease = decision.newReleaseAmount() == null
                ? amount.subtract(newRefund) : decision.newReleaseAmount();

        if (newRefund.signum() < 0 || newRelease.signum() < 0) {
            throw new BizException("改判金额不能为负数");
        }
        if (newRefund.stripTrailingZeros().scale() > 2 || newRelease.stripTrailingZeros().scale() > 2) {
            throw new BizException("改判金额最多两位小数");
        }
        if (newRefund.add(newRelease).compareTo(amount) != 0) {
            throw new BizException("改判后放款与退款之和必须等于订单金额 " + amount.toPlainString());
        }

        BigDecimal delta = newRefund.subtract(nz(original.getRefundAmount()));
        BigDecimal moved = BigDecimal.ZERO;
        Long debtorId = null;
        if (delta.signum() > 0) {
            debtorId = order.getSellerId();
            moved = walletService.moveAvailableUpTo(order.getSellerId(), order.getBuyerId(), delta,
                    order.getId(), "ADJUST_OUT", "ADJUST_IN", "复核改判差额");
        } else if (delta.signum() < 0) {
            debtorId = order.getBuyerId();
            moved = walletService.moveAvailableUpTo(order.getBuyerId(), order.getSellerId(), delta.negate(),
                    order.getId(), "ADJUST_IN", "ADJUST_OUT", "复核改判差额");
        }

        BigDecimal shortfall = delta.abs().subtract(moved);
        if (shortfall.signum() > 0 && debtorId != null) {
            // 差额收不全也要结案：钱挂在处罚单上，案件不能因为"对方余额不够"无限期留着
            penaltyService.recordCompensation(debtorId, dispute.getId(), order.getId(), original.getId(),
                    shortfall, "改判差额不足，转追偿");
        }

        Verdict replacement = new Verdict();
        replacement.setCaseId(dispute.getId());
        replacement.setOrderId(order.getId());
        replacement.setSource(VerdictSource.ADMIN);
        replacement.setReleaseAmount(newRelease);
        replacement.setRefundAmount(newRefund);
        replacement.setReasonCode(original.getReasonCode());
        replacement.setComment(replacementComment(decision, newRefund, newRelease));
        replacement.setStatus(VerdictStatus.EXECUTED);
        replacement.setLiability(decision.liability() == null ? original.getLiability() : decision.liability());
        replacement.setDamageLevel(decision.damageLevel() == null ? original.getDamageLevel() : decision.damageLevel());
        replacement.setRuleCode(decision.ruleCode() == null ? original.getRuleCode() : decision.ruleCode());
        replacement.setRatio(original.getRatio());
        replacement.setCreatedBy(reviewerId);
        replacement.setReviewedBy(reviewerId);
        replacement.setExecutedAt(LocalDateTime.now());
        Verdict saved = verdictRepository.save(replacement);

        original.setStatus(VerdictStatus.SUPERSEDED);
        verdictRepository.save(original);

        dispute.setVerdictId(saved.getId());
        dispute.setStatus(CaseStatus.RESOLVED);
        dispute.setClosedAt(LocalDateTime.now());
        if (replacement.getLiability() != null) {
            dispute.setLiability(replacement.getLiability());
        }
        if (replacement.getDamageLevel() != null) {
            dispute.setDamageLevel(replacement.getDamageLevel());
        }
        dispute.setRuleCode(replacement.getRuleCode());
        caseRepository.save(dispute);

        appeal.setStatus(VerdictAppealStatus.valueOf(decision.result().name()));
        appeal.setResult(decision.result());
        appeal.setReviewerId(reviewerId);
        appeal.setNewVerdictId(saved.getId());
        appeal.setComment(decision.comment());
        appeal.setHandledAt(LocalDateTime.now());
        appealRepository.save(appeal);

        // 改判必须同时退分：S5 只补钱，S6 之后扣的是真实分数，
        // 不冲正就等于「判错了，但罚照旧」，而且流水里看不出这笔扣分已经作废。
        penaltyService.revokeCreditDeductionsForCase(dispute.getId(), reviewerId,
                "裁决单 #" + original.getId() + " 被复核改判");
        // 新裁决若仍认定某方有责，按新档位重记一笔，处罚对象与 S5 的裁决执行完全同口径
        recordReplacementPenalty(saved, dispute, order);

        log.info("Verdict {} superseded by {}, delta {} moved {}",
                original.getId(), saved.getId(), delta.toPlainString(), moved.toPlainString());
    }

    /** 处罚对象只能由责任归属决定，不能由「谁提起了复核」决定——否则申诉本身就成了免罚手段 */
    private void recordReplacementPenalty(Verdict replacement, DisputeCase dispute, TradeOrder order) {
        if (replacement.getLiability() == null || replacement.getDamageLevel() == null) {
            return;
        }
        Long userId = switch (replacement.getLiability()) {
            case SELLER -> order.getSellerId();
            case BUYER -> order.getBuyerId();
            default -> null;
        };
        if (userId == null) {
            return;
        }
        penaltyService.recordCreditDeduction(userId, dispute.getId(), order.getId(), replacement.getId(),
                replacement.getDamageLevel(), "复核改判后的信用扣分");
    }

    private String replacementComment(AppealDecision decision, BigDecimal refund, BigDecimal release) {
        String body = "复核改判：退款 " + refund.toPlainString() + "，放款 " + release.toPlainString();
        String extra = decision.comment() == null || decision.comment().isBlank() ? "" : "；" + decision.comment().strip();
        String text = body + extra;
        return text.length() > 500 ? text.substring(0, 500) : text;
    }

    private BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
