package com.campus.bounty.dispute;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.dto.CaseListRow;
import com.campus.bounty.dispute.dto.CaseTimelineView;
import com.campus.bounty.trade.RefundClaimRepository;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 管理端案件读模型：队列与时间线。
 *
 * <p>两者都是纯查询，不写库、不触发状态流转。管理端要的是"现在该看哪些案子"
 * 和"这个案子到底发生过什么"，前者靠状态筛选，后者靠已有记录的时间戳聚合。
 *
 * <p>时间线刻意不新建事件表：一旦另存一份事件流，它和真实业务表迟早会不一致，
 * 到时候要解释"为什么时间线说他复核了但裁决单是 PENDING"。
 */
@Service
@RequiredArgsConstructor
public class CaseTimelineService {
    private static final List<VerdictAppealStatus> OPEN_APPEAL_STATUSES =
            List.of(VerdictAppealStatus.PENDING, VerdictAppealStatus.REVIEWING);

    private final DisputeCaseRepository caseRepository;
    private final CaseEvidenceRepository evidenceRepository;
    private final VerdictRepository verdictRepository;
    private final VerdictAppealRepository appealRepository;
    private final PenaltyRepository penaltyRepository;
    private final TradeOrderRepository orderRepository;
    private final RefundClaimRepository refundClaimRepository;

    /** 队列：pending / evidence / voting / appeal，缺省等价 pending */
    @Transactional(readOnly = true)
    public List<CaseListRow> queue(String queue) {
        String key = queue == null || queue.isBlank() ? "pending" : queue.strip().toLowerCase();
        List<DisputeCase> cases = switch (key) {
            case "pending" -> pendingCases();
            case "evidence" -> caseRepository.findByStatusInOrderByIdDesc(List.of(CaseStatus.EVIDENCE));
            case "voting" -> caseRepository.findByStatusInOrderByIdDesc(List.of(CaseStatus.VOTING));
            case "appeal" -> appealCases();
            default -> throw new BizException("未知的队列：" + queue);
        };
        return toRows(cases);
    }

    /**
     * 待处理队列 = 已升级 + 待复核 + 待受理 + L3/L4 的举证中案件。
     *
     * <p>L3/L4 的举证案件必须进队列：它们不会自动开小法庭（定时任务只处理 L2），
     * 不列出来就会一直躺到举证期满，谁也不知道要处理。
     */
    private List<DisputeCase> pendingCases() {
        List<DisputeCase> rows = new ArrayList<>(caseRepository.findByStatusInOrderByIdDesc(
                List.of(CaseStatus.ESCALATED, CaseStatus.VERDICT, CaseStatus.OPEN)));
        caseRepository.findByStatusInOrderByIdDesc(List.of(CaseStatus.EVIDENCE)).stream()
                .filter(item -> item.getStage() == CaseStage.L3 || item.getStage() == CaseStage.L4)
                .forEach(rows::add);
        rows.sort(Comparator.comparing(DisputeCase::getId).reversed());
        return rows;
    }

    /** 复核队列：已结案、仍在 7 天窗口内、且有未处理的复核申请 */
    private List<DisputeCase> appealCases() {
        LocalDateTime now = LocalDateTime.now();
        return caseRepository.findByStatusInOrderByIdDesc(List.of(CaseStatus.RESOLVED)).stream()
                .filter(item -> item.getAppealDeadline() != null && item.getAppealDeadline().isAfter(now))
                .filter(item -> appealRepository.countByCaseIdAndStatusIn(item.getId(), OPEN_APPEAL_STATUSES) > 0)
                .toList();
    }

    private List<CaseListRow> toRows(List<DisputeCase> cases) {
        if (cases.isEmpty()) {
            return List.of();
        }
        // 一次批量取订单，避免队列里每个案件各查一次订单
        Map<Long, TradeOrder> orders = orderRepository
                .findAllById(cases.stream().map(DisputeCase::getOrderId).distinct().toList()).stream()
                .collect(Collectors.toMap(TradeOrder::getId, Function.identity()));
        return cases.stream().map(item -> {
            TradeOrder order = orders.get(item.getOrderId());
            return new CaseListRow(item.getId(), item.getOrderId(), item.getCaseType().name(),
                    item.getStage().name(), item.getStatus().name(), item.getReasonCode().name(),
                    order == null ? BigDecimal.ZERO : order.getAmount(),
                    item.getAppellantRole(), item.getRespondDeadline(), item.getVoteDeadline(),
                    item.getDamageLevel(), item.getLiability(), item.isLateRespond(),
                    appealRepository.countByCaseIdAndStatusIn(item.getId(), OPEN_APPEAL_STATUSES) > 0,
                    item.getCreatedAt(),
                    item.getSubReasonCode(), item.getImpactScope(), item.getRemedyType());
        }).toList();
    }

    /** 时间线：受理 → 举证 → 逾期 → 裁决 → 复核 → 处罚 → 结案 */
    @Transactional(readOnly = true)
    public CaseTimelineView timeline(Long caseId) {
        DisputeCase dispute = caseRepository.findById(caseId)
                .orElseThrow(() -> new BizException("案件不存在"));
        List<CaseTimelineView.Event> events = new ArrayList<>();

        events.add(new CaseTimelineView.Event(dispute.getCreatedAt(), "CASE_OPENED",
                switch (dispute.getCaseType()) {
                    case AFTER_SALE -> "买家发起售后追索";
                    case RECLAIM -> "接单者申诉自动退款";
                    default -> "发起争议";
                },
                facts(dispute.getReasonCode().name(), dispute.getSubReasonCode(), dispute.getImpactScope(),
                        dispute.getRemedyType(), dispute.getDamageLevel())
                        + "，层级 " + dispute.getStage()));

        // 协商经过必须进时间线：判责看的是「买家先要过多少、卖家怎么回的」，
        // 只给两段自述等于让陪审员猜协商内容
        if (dispute.getRefundClaimId() != null) {
            refundClaimRepository.findById(dispute.getRefundClaimId()).ifPresent(claim -> {
                events.add(new CaseTimelineView.Event(claim.getCreatedAt(), "REFUND_CLAIMED",
                        "买家申请退款 ¥" + money(claim.getAmount()),
                        facts(claim.getReasonCode().name(), claim.getSubReasonCode(), claim.getImpactScope(),
                                claim.getRemedyType(), claim.getDamageLevel())
                                + "：" + claim.getReason()));
                if (claim.getRepliedAt() != null) {
                    events.add(new CaseTimelineView.Event(claim.getRepliedAt(), "REFUND_REPLIED",
                            claim.getStatus().name().equals("AGREED") ? "接单者同意退款" : "接单者拒绝退款",
                            claim.getSellerReply()));
                } else if (claim.isLateRespond()) {
                    events.add(new CaseTimelineView.Event(claim.getRespondDeadline(), "REFUND_TIMEOUT",
                            "接单者逾期未答复", claim.getStatus().name().equals("AUTO_REFUNDED")
                                    ? "答复时限已过，系统按申请金额自动退款 ¥" + money(claim.getRefundedAmount())
                                    : "答复时限已过"));
                }
            });
        }

        for (CaseEvidence evidence : evidenceRepository.findByCaseIdOrderByIdAsc(caseId)) {
            String party = evidence.getParty() == PartyRole.BUYER ? "买家" : "卖家";
            String detail = evidence.getContent() != null && !evidence.getContent().isBlank()
                    ? evidence.getContent() : evidence.getUrl();
            events.add(new CaseTimelineView.Event(evidence.getCreatedAt(), "EVIDENCE",
                    party + "提交举证（第 " + evidence.getRoundNo() + " 轮）", detail));
        }

        if (dispute.isLateRespond() && dispute.getRespondDeadline() != null) {
            events.add(new CaseTimelineView.Event(dispute.getRespondDeadline(), "LATE_RESPOND",
                    "被诉方逾期未答辩", "举证期已满，视为放弃抗辩；逾期不影响出裁决"));
        }

        for (Verdict verdict : verdictRepository.findByCaseIdOrderByIdDesc(caseId)) {
            events.add(new CaseTimelineView.Event(verdict.getCreatedAt(), "VERDICT_CREATED",
                    "裁决单 #" + verdict.getId() + " 生成",
                    "退款 " + money(verdict.getRefundAmount()) + " / 放款 " + money(verdict.getReleaseAmount())
                            + (verdict.getRuleCode() == null ? "" : "，依据 " + verdict.getRuleCode()
                            + " v" + verdict.getRuleVersion())));
            if (verdict.getStatus() == VerdictStatus.REJECTED && verdict.getReviewedBy() != null) {
                events.add(new CaseTimelineView.Event(verdict.getExecutedAt() == null
                        ? verdict.getCreatedAt() : verdict.getExecutedAt(), "VERDICT_REJECTED",
                        "裁决单 #" + verdict.getId() + " 被驳回", verdict.getRejectReason()));
            }
            if (verdict.getExecutedAt() != null) {
                events.add(new CaseTimelineView.Event(verdict.getExecutedAt(), "VERDICT_EXECUTED",
                        "裁决单 #" + verdict.getId() + " 执行",
                        "复核人 " + (verdict.getReviewedBy() == null ? "系统" : "#" + verdict.getReviewedBy())));
            }
            if (verdict.getStatus() == VerdictStatus.SUPERSEDED) {
                events.add(new CaseTimelineView.Event(verdict.getExecutedAt() == null
                        ? verdict.getCreatedAt() : verdict.getExecutedAt(), "VERDICT_SUPERSEDED",
                        "裁决单 #" + verdict.getId() + " 被改判替代", "金额以新裁决单为准"));
            }
        }

        for (VerdictAppeal appeal : appealRepository.findByVerdictIdInOrderByIdAsc(
                verdictRepository.findByCaseIdOrderByIdDesc(caseId).stream().map(Verdict::getId).toList())) {
            events.add(new CaseTimelineView.Event(appeal.getCreatedAt(), "APPEAL_APPLIED",
                    "提出复核申请 #" + appeal.getId(), appeal.getReason()));
            if (appeal.getHandledAt() != null) {
                events.add(new CaseTimelineView.Event(appeal.getHandledAt(), "APPEAL_HANDLED",
                        "复核申请 #" + appeal.getId() + " 已受理",
                        appeal.getResult() == null ? null : "结论 " + appeal.getResult()));
            }
        }

        for (Penalty penalty : penaltyRepository.findByCaseIdOrderByIdAsc(caseId)) {
            String title = Penalty.TYPE_CREDIT_DEDUCT.equals(penalty.getType())
                    ? "信用扣分 " + penalty.getCreditDelta() : "追偿 ¥" + money(penalty.getAmount());
            events.add(new CaseTimelineView.Event(penalty.getCreatedAt(), "PENALTY", title,
                    penalty.getRecoverStatus().equals(Penalty.RECOVER_NONE)
                            ? "不涉及资金追偿" : "追偿状态 " + penalty.getRecoverStatus()
                            + "，已追回 ¥" + money(penalty.getRecoveredAmount())));
        }

        if (dispute.getClosedAt() != null) {
            events.add(new CaseTimelineView.Event(dispute.getClosedAt(), "CASE_CLOSED",
                    "案件结束", "状态 " + dispute.getStatus()));
        }

        events.sort(Comparator.comparing(CaseTimelineView.Event::at,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(CaseTimelineView.Event::type));
        return new CaseTimelineView(events);
    }

    private String money(BigDecimal value) {
        return value == null ? "0.00" : value.setScale(2, java.math.RoundingMode.HALF_UP).toPlainString();
    }

    /**
     * 事实摘要：有新字段就按「事由 · 子原因 · 影响范围 · 诉求」写，
     * 旧数据三列全空时退回「事由 + 损害程度」——不能显示成空白，
     * 管理员要能一眼看出当年是按什么口径立的案。
     */
    private String facts(String reason, SubReasonCode subReason, ImpactScope impact,
                         RemedyType remedy, DamageLevel damage) {
        if (subReason == null && impact == null && remedy == null) {
            return "事由 " + reason + "，损害 " + damage;
        }
        List<String> parts = new ArrayList<>();
        parts.add("事由 " + reason);
        if (subReason != null) {
            parts.add(subReason.name());
        }
        if (impact != null) {
            parts.add(impact.name());
        }
        if (remedy != null) {
            parts.add(remedy.name());
        }
        return String.join(" · ", parts);
    }
}
