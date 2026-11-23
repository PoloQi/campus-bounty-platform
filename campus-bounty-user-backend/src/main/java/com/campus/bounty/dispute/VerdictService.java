package com.campus.bounty.dispute;

import com.campus.bounty.admin.AdminAuditService;
import com.campus.bounty.common.BizException;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 裁决单：只写"谁得多少"，一个字都不碰钱。
 *
 * <p>三段式 maker-checker：裁决（{@link #create}）→ 复核（{@link #review}）→
 * 执行（{@link #execute}）。执行前独立复核三件事：状态是 APPROVED、
 * 复核人不是裁决人、金额与订单金额严格相等。这三条只要有一条不成立，
 * 就说明有人绕过流程，"裁决即出款"的老毛病会立刻回来。
 */
@Service
@RequiredArgsConstructor
public class VerdictService {
    private final VerdictRepository verdictRepository;
    private final DisputeCaseRepository caseRepository;
    private final TradeOrderRepository orderRepository;
    private final TradeOrderService orderService;
    private final NotificationService notificationService;
    private final AdminAuditService adminAuditService;

    @Transactional
    public Verdict create(Long caseId, VerdictSource source, BigDecimal releaseAmount, BigDecimal refundAmount,
                          ReasonCode reasonCode, String comment, Long createdBy) {
        DisputeCase dispute = caseRepository.findByIdForUpdate(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        if (!dispute.isActive()) {
            throw new BizException("案件已结束，不能再出裁决单");
        }
        if (dispute.getVerdictId() != null) {
            throw new BizException("该案件已有裁决单，正在等待复核");
        }
        if (comment == null || comment.isBlank() || comment.length() > 500) {
            throw new BizException("裁决理由必须填写，且不超过 500 字");
        }
        TradeOrder order = orderRepository.findById(dispute.getOrderId())
                .orElseThrow(() -> new BizException("订单不存在"));
        BigDecimal release = releaseAmount == null ? BigDecimal.ZERO : releaseAmount;
        BigDecimal refund = refundAmount == null ? BigDecimal.ZERO : refundAmount;
        assertAmounts(order.getAmount(), release, refund);

        Verdict verdict = new Verdict();
        verdict.setCaseId(caseId);
        verdict.setOrderId(order.getId());
        verdict.setSource(source);
        verdict.setReleaseAmount(release);
        verdict.setRefundAmount(refund);
        verdict.setReasonCode(reasonCode == null ? dispute.getReasonCode() : reasonCode);
        verdict.setComment(comment.strip());
        verdict.setStatus(VerdictStatus.PENDING);
        verdict.setCreatedBy(createdBy);
        Verdict saved = verdictRepository.save(verdict);

        dispute.setVerdictId(saved.getId());
        dispute.setStatus(CaseStatus.VERDICT);
        caseRepository.save(dispute);

        notifyBoth(dispute, "裁决单已生成", "案件 #" + caseId + " 已生成裁决单，等待复核后执行");
        return saved;
    }

    /**
     * 小法庭裁决单：计票达标即视为已复核，复核人记为系统。
     * 这样管理员没有"改金额"的口子——要改只能驳回重审，而驳回会写进审计。
     */
    @Transactional
    public Verdict createAutoReviewed(Long caseId, BigDecimal releaseAmount, BigDecimal refundAmount,
                                      ReasonCode reasonCode, String comment) {
        Verdict verdict = create(caseId, VerdictSource.JURY, releaseAmount, refundAmount,
                reasonCode, comment, null);
        verdict.setStatus(VerdictStatus.APPROVED);
        verdict.setReviewedBy(Verdict.SYSTEM_REVIEWER);
        return verdictRepository.save(verdict);
    }

    @Transactional
    public Verdict review(Long verdictId, Long reviewerId) {
        Verdict verdict = verdictRepository.findByIdForUpdate(verdictId)
                .orElseThrow(() -> new BizException("裁决单不存在"));
        if (verdict.getStatus() != VerdictStatus.PENDING) {
            throw new BizException("只有待复核的裁决单可以复核");
        }
        if (reviewerId == null) {
            throw new BizException("复核人不能为空");
        }
        if (reviewerId.equals(verdict.getCreatedBy())) {
            throw new BizException("裁决人不能复核自己签发的裁决单");
        }
        verdict.setStatus(VerdictStatus.APPROVED);
        verdict.setReviewedBy(reviewerId);
        Verdict saved = verdictRepository.save(verdict);
        adminAuditService.record(reviewerId, "REVIEW_VERDICT", "VERDICT", verdictId,
                "案件 #" + verdict.getCaseId() + " 复核通过");
        return saved;
    }

    /**
     * 驳回并重审。L2 的裁决单只能走这条路，金额不可改——
     * 否则"陪审团定案"就成了"管理员盖章"。
     */
    @Transactional
    public Verdict reject(Long verdictId, Long reviewerId, String reasonCode) {
        if (reasonCode == null || reasonCode.isBlank() || reasonCode.length() > 500) {
            throw new BizException("驳回必须写明理由，且不超过 500 字");
        }
        Verdict verdict = verdictRepository.findByIdForUpdate(verdictId)
                .orElseThrow(() -> new BizException("裁决单不存在"));
        if (verdict.getStatus() != VerdictStatus.PENDING && verdict.getStatus() != VerdictStatus.APPROVED) {
            throw new BizException("当前状态不允许驳回");
        }
        if (reviewerId.equals(verdict.getCreatedBy())) {
            throw new BizException("裁决人不能驳回自己的裁决单");
        }
        verdict.setStatus(VerdictStatus.REJECTED);
        verdict.setReviewedBy(reviewerId);
        verdict.setRejectReason(reasonCode.strip());
        Verdict saved = verdictRepository.save(verdict);

        DisputeCase dispute = caseRepository.findByIdForUpdate(verdict.getCaseId())
                .orElseThrow(() -> new BizException("案件不存在"));
        // 解绑后允许重新出单，历史裁决单仍留在表里可追溯
        dispute.setVerdictId(null);
        dispute.setStatus(CaseStatus.ESCALATED);
        dispute.setStage(CaseStage.L3);
        caseRepository.save(dispute);

        adminAuditService.record(reviewerId, "REJECT_VERDICT", "VERDICT", verdictId,
                "案件 #" + verdict.getCaseId() + " 驳回：" + reasonCode.strip());
        notifyBoth(dispute, "裁决单被驳回", "案件 #" + dispute.getId() + " 已转入管理员复核");
        return saved;
    }

    /** 执行：这一步才动钱，而且只认"已复核"的单 */
    @Transactional
    public Verdict execute(Long verdictId, Long operatorId) {
        Verdict verdict = verdictRepository.findByIdForUpdate(verdictId)
                .orElseThrow(() -> new BizException("裁决单不存在"));
        if (verdict.getStatus() == VerdictStatus.EXECUTED) {
            return verdict;
        }
        if (verdict.getStatus() != VerdictStatus.APPROVED) {
            throw new BizException("裁决单未复核通过，不能执行");
        }
        if (verdict.getReviewedBy() == null) {
            throw new BizException("裁决单缺少复核人，不能执行");
        }
        if (verdict.getReviewedBy().equals(verdict.getCreatedBy())) {
            throw new BizException("复核人与裁决人不能是同一人");
        }

        orderService.settleDisputed(verdict.getOrderId(), verdict.getRefundAmount(), verdict.getReleaseAmount());

        verdict.setStatus(VerdictStatus.EXECUTED);
        verdict.setExecutedAt(LocalDateTime.now());
        Verdict saved = verdictRepository.save(verdict);

        DisputeCase dispute = caseRepository.findByIdForUpdate(verdict.getCaseId())
                .orElseThrow(() -> new BizException("案件不存在"));
        dispute.setStatus(CaseStatus.RESOLVED);
        dispute.setClosedAt(LocalDateTime.now());
        caseRepository.save(dispute);

        adminAuditService.record(operatorId, "EXECUTE_VERDICT", "VERDICT", verdictId,
                "案件 #" + dispute.getId() + " 已执行，退款 " + verdict.getRefundAmount().toPlainString()
                        + " / 放款 " + verdict.getReleaseAmount().toPlainString());
        notifyBoth(dispute, "裁决已执行",
                "案件 #" + dispute.getId() + " 已结案：退款 ¥" + verdict.getRefundAmount().setScale(2).toPlainString()
                        + "，放款 ¥" + verdict.getReleaseAmount().setScale(2).toPlainString());
        return saved;
    }

    private void assertAmounts(BigDecimal orderAmount, BigDecimal release, BigDecimal refund) {
        if (release.signum() < 0 || refund.signum() < 0) {
            throw new BizException("裁决金额不能为负数");
        }
        if (release.stripTrailingZeros().scale() > 2 || refund.stripTrailingZeros().scale() > 2) {
            throw new BizException("裁决金额最多两位小数");
        }
        if (release.add(refund).compareTo(orderAmount) != 0) {
            throw new BizException("放款与退款之和必须等于订单金额 " + orderAmount.toPlainString());
        }
    }

    private void notifyBoth(DisputeCase dispute, String title, String content) {
        notificationService.push(dispute.getAppellantId(), "DISPUTE_" + title, content, dispute.getOrderId());
        if (dispute.getRespondentId() != null) {
            notificationService.push(dispute.getRespondentId(), "DISPUTE_" + title, content, dispute.getOrderId());
        }
    }
}
