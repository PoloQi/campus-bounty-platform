package com.campus.bounty.dispute;

import com.campus.bounty.admin.AdminAuditService;
import com.campus.bounty.common.BizException;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.trade.OrderStatus;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.trade.TradeOrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
    private final RuleCatalogRepository ruleRepository;
    private final PenaltyService penaltyService;

    /** 兼容路径：没有判责事实的旧调用（小法庭在 Task 4 之前仍走这里） */
    @Transactional
    public Verdict create(Long caseId, VerdictSource source, BigDecimal releaseAmount, BigDecimal refundAmount,
                          ReasonCode reasonCode, String comment, Long createdBy) {
        return create(caseId, source, releaseAmount, refundAmount, reasonCode, comment, createdBy, null);
    }

    @Transactional
    public Verdict create(Long caseId, VerdictSource source, BigDecimal releaseAmount, BigDecimal refundAmount,
                          ReasonCode reasonCode, String comment, Long createdBy, VerdictFacts facts) {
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

        Judgement judgement = resolveJudgement(order, dispute, releaseAmount, refundAmount, facts);

        Verdict verdict = new Verdict();
        verdict.setCaseId(caseId);
        verdict.setOrderId(order.getId());
        verdict.setSource(source);
        verdict.setReleaseAmount(judgement.release());
        verdict.setRefundAmount(judgement.refund());
        verdict.setReasonCode(reasonCode == null ? dispute.getReasonCode() : reasonCode);
        verdict.setComment(comment.strip());
        verdict.setStatus(VerdictStatus.PENDING);
        verdict.setCreatedBy(createdBy);
        verdict.setLiability(judgement.liability());
        verdict.setDamageLevel(judgement.damageLevel());
        verdict.setRatio(judgement.ratio());
        verdict.setRuleCode(judgement.ruleCode());
        verdict.setRuleVersion(judgement.ruleVersion());
        Verdict saved = verdictRepository.save(verdict);

        dispute.setVerdictId(saved.getId());
        dispute.setStatus(CaseStatus.VERDICT);
        // 判责结论同时落到案件上：时间线、列表页、复核申请都不用再翻裁决子表
        dispute.setLiability(judgement.liability());
        dispute.setDamageLevel(judgement.damageLevel());
        dispute.setRuleCode(judgement.ruleCode());
        dispute.setRuleVersion(judgement.ruleVersion());
        dispute.setLiabilityNote(judgement.note());
        caseRepository.save(dispute);

        notifyBoth(dispute, "裁决单已生成", "订单 #" + dispute.getOrderId() + " 的争议已生成裁决单，等待复核后执行");
        return saved;
    }

    /** 一次裁决认定的全部内容：金额 + 判责事实。分不开，否则会出现「金额按 A 规则、责任按 B 规则」 */
    private record Judgement(BigDecimal release, BigDecimal refund, Liability liability,
                             DamageLevel damageLevel, String ruleCode, Integer ruleVersion,
                             BigDecimal ratio, String note) {
    }

    /**
     * 把入参解析成一份可执行、可解释的裁决。
     *
     * <p>两条口径不能混：规则来源以比例为准（金额只是复核），手工裁决以金额为准（比例只是自证）。
     * 混着用的后果是同一个案子两个人算出两个数，而且谁都说不出自己错在哪。
     */
    private Judgement resolveJudgement(TradeOrder order, DisputeCase dispute,
                                       BigDecimal releaseAmount, BigDecimal refundAmount, VerdictFacts facts) {
        // 可裁决的钱：还在托管的用订单金额；已经退给买家的（申诉）只裁这笔退款
        BigDecimal amount = potOf(order, dispute);
        if (dispute.getCaseType() == CaseType.RECLAIM) {
            return reclaimJudgement(amount, releaseAmount, refundAmount, facts);
        }
        if (facts == null || facts.isAbsent()) {
            BigDecimal release = releaseAmount == null ? BigDecimal.ZERO : releaseAmount;
            BigDecimal refund = refundAmount == null ? BigDecimal.ZERO : refundAmount;
            assertAmounts(amount, release, refund, dispute.getCaseType());
            return new Judgement(release, refund, null, null, null, null, null, null);
        }
        if (facts.liability() == null) {
            throw new BizException("判责必须写明责任归属");
        }
        if (facts.damageLevel() == null || facts.damageLevel() == DamageLevel.ANY) {
            throw new BizException("判责必须写明损害程度");
        }

        BigDecimal ratio = facts.ratio();
        if (ratio != null) {
            assertRatio(ratio);
        }

        String ruleCode = facts.ruleCode() == null || facts.ruleCode().isBlank() ? null : facts.ruleCode().strip();
        Integer ruleVersion = null;
        if (ruleCode != null) {
            RuleCatalog rule = ruleRepository.findByRuleCode(ruleCode)
                    .orElseThrow(() -> new BizException("规则不存在：" + ruleCode));
            if (!rule.isEnabled()) {
                throw new BizException("规则已停用，不能作为裁决依据：" + ruleCode);
            }
            if (!rule.getReasonCode().equals(dispute.getReasonCode().name())) {
                throw new BizException("规则 " + ruleCode + " 不属于本次争议的 " + dispute.getReasonCode());
            }
            if (ratio == null) {
                ratio = rule.getDefaultRatio();
            } else if (rule.getDefaultRatio().compareTo(ratio) != 0) {
                throw new BizException("退款比例与规则 " + ruleCode + " 的默认比例 "
                        + rule.getDefaultRatio().toPlainString() + " 不一致");
            }
            if (rule.getDefaultLiability() != facts.liability()) {
                throw new BizException("责任归属与规则 " + ruleCode + " 认定的 " + rule.getDefaultLiability() + " 不一致");
            }
            // 版本只采信库里当前值：前端传来的历史版本只会让裁决单不可复现
            ruleVersion = rule.getVersion();
        }

        BigDecimal release;
        BigDecimal refund;
        if (ratio != null) {
            refund = amount.multiply(ratio).setScale(2, RoundingMode.HALF_UP);
            release = amount.subtract(refund);
            if (refundAmount != null && refundAmount.compareTo(refund) != 0) {
                throw new BizException("退款金额与比例推导值不一致：按比例 "
                        + ratio.toPlainString() + " 应为 " + refund.toPlainString());
            }
            if (releaseAmount != null && releaseAmount.compareTo(release) != 0) {
                throw new BizException("放款金额与比例推导值不一致：应为 " + release.toPlainString());
            }
        } else {
            release = releaseAmount == null ? BigDecimal.ZERO : releaseAmount;
            refund = refundAmount == null ? BigDecimal.ZERO : refundAmount;
        }
        assertAmounts(amount, release, refund, dispute.getCaseType());

        return new Judgement(release, refund, facts.liability(), facts.damageLevel(),
                ruleCode, ruleVersion, ratio, note(facts, ruleCode, ruleVersion, ratio));
    }

    private String note(VerdictFacts facts, String ruleCode, Integer ruleVersion, BigDecimal ratio) {
        StringBuilder note = new StringBuilder(ruleCode == null ? "手工裁决" : "按规则裁决");
        note.append("：").append(facts.liability()).append(" 担责，损害程度 ").append(facts.damageLevel());
        if (ruleCode != null) {
            note.append("，依据 ").append(ruleCode).append(" v").append(ruleVersion);
        }
        if (ratio != null) {
            note.append("，退款比例 ").append(ratio.toPlainString());
        }
        String text = note.toString();
        return text.length() > 300 ? text.substring(0, 300) : text;
    }

    private void assertRatio(BigDecimal ratio) {
        if (ratio.signum() < 0 || ratio.compareTo(BigDecimal.ONE) > 0) {
            throw new BizException("退款比例必须在 0 到 1 之间");
        }
        if (ratio.stripTrailingZeros().scale() > 2) {
            throw new BizException("退款比例最多两位小数");
        }
    }

    /**
     * 小法庭裁决单：计票达标即视为已复核，复核人记为系统。
     * 这样管理员没有"改金额"的口子——要改只能驳回重审，而驳回会写进审计。
     */
    @Transactional
    public Verdict createAutoReviewed(Long caseId, BigDecimal releaseAmount, BigDecimal refundAmount,
                                      ReasonCode reasonCode, String comment) {
        return createAutoReviewed(caseId, releaseAmount, refundAmount, reasonCode, comment, null);
    }

    @Transactional
    public Verdict createAutoReviewed(Long caseId, BigDecimal releaseAmount, BigDecimal refundAmount,
                                      ReasonCode reasonCode, String comment, VerdictFacts facts) {
        Verdict verdict = create(caseId, VerdictSource.JURY, releaseAmount, refundAmount,
                reasonCode, comment, null, facts);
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
        notifyBoth(dispute, "裁决单被驳回", "订单 #" + dispute.getOrderId() + " 的争议已转入管理员复核");
        return saved;
    }

    /**
     * 执行：这一步才动钱，而且只认"已复核"的单。
     *
     * <p>加锁顺序固定为「订单 → 案件 → 裁决 → 钱包」。先无锁读一次裁决单只为拿到
     * orderId / caseId，然后按这个顺序逐个加锁——反序加锁是和售后、改判、追偿三条新路径
     * 死锁的唯一成因，而这个 bug 只在并发下出现，本地永远复现不了。
     */
    @Transactional
    public Verdict execute(Long verdictId, Long operatorId) {
        VerdictRepository.VerdictRef ref = verdictRepository.findRefById(verdictId)
                .orElseThrow(() -> new BizException("裁决单不存在"));
        TradeOrder order = orderRepository.findByIdForUpdate(ref.getOrderId())
                .orElseThrow(() -> new BizException("订单不存在"));
        DisputeCase dispute = caseRepository.findByIdForUpdate(ref.getCaseId())
                .orElseThrow(() -> new BizException("案件不存在"));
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

        TradeOrder settled;
        if (dispute.getCaseType() == CaseType.AFTER_SALE) {
            TradeOrderService.AfterSaleSettlement settlement =
                    orderService.settleAfterSale(verdict.getOrderId(), verdict.getRefundAmount());
            settled = order;
            if (settlement.outstanding().signum() > 0) {
                // 卖家余额不够，差额挂成欠款；案件照常结案，不允许因为"收不回钱"无限挂起
                penaltyService.recordCompensation(settled.getSellerId(), dispute.getId(), settled.getId(),
                        verdict.getId(), settlement.outstanding(), "售后退款余额不足，差额转追偿");
            }
        } else if (dispute.getCaseType() == CaseType.RECLAIM) {
            // 钱已经在买家手上：release 是「判给卖家追回的部分」，从买家可用余额划回去。
            // 余额不够就退到余额为止，差额挂成买家的欠款，案件照常结案
            OrderStatus restoreTo = orderService.reclaimRestoreStatus(order);
            BigDecimal clawback = orderService.reclaimFromBuyer(order, verdict.getReleaseAmount(), restoreTo);
            settled = order;
            BigDecimal outstanding = verdict.getReleaseAmount().subtract(clawback);
            if (outstanding.signum() > 0) {
                penaltyService.recordCompensation(settled.getBuyerId(), dispute.getId(), settled.getId(),
                        verdict.getId(), outstanding, "申诉追回余额不足，差额转追偿");
            }
        } else {
            settled = orderService.settleDisputed(verdict.getOrderId(),
                    verdict.getRefundAmount(), verdict.getReleaseAmount());
        }

        verdict.setStatus(VerdictStatus.EXECUTED);
        verdict.setExecutedAt(LocalDateTime.now());
        Verdict saved = verdictRepository.save(verdict);

        dispute.setStatus(CaseStatus.RESOLVED);
        dispute.setClosedAt(LocalDateTime.now());
        // 复核窗口以执行时间为准：结案时间会被改判等后续动作改写
        dispute.setAppealDeadline(verdict.getExecutedAt().plusDays(7));
        caseRepository.save(dispute);

        recordLiabilityPenalty(verdict, dispute, settled);

        adminAuditService.record(operatorId, "EXECUTE_VERDICT", "VERDICT", verdictId,
                "案件 #" + dispute.getId() + " 已执行，退款 " + verdict.getRefundAmount().toPlainString()
                        + " / 放款 " + verdict.getReleaseAmount().toPlainString());
        notifyBoth(dispute, "裁决已执行", dispute.getCaseType() == CaseType.RECLAIM
                ? "订单 #" + dispute.getOrderId() + " 的争议已结案：维持退款 ¥"
                + verdict.getRefundAmount().setScale(2).toPlainString()
                + "，追回 ¥" + verdict.getReleaseAmount().setScale(2).toPlainString()
                : "订单 #" + dispute.getOrderId() + " 的争议已结案：退款 ¥"
                + verdict.getRefundAmount().setScale(2).toPlainString()
                + "，放款 ¥" + verdict.getReleaseAmount().setScale(2).toPlainString());
        return saved;
    }

    /**
     * 资金动完再记信用。顺序不能反：先扣分再执行，一旦执行失败，钱没动而用户已经背了污点。
     *
     * <p>不可抗力与责任未定不扣——这两种结论的含义是"没有违约方"，
     * 而不是"从轻处理"，给双方都记一笔等于承认平台判错了。
     */
    private void recordLiabilityPenalty(Verdict verdict, DisputeCase dispute, TradeOrder order) {
        if (verdict.getLiability() == null || verdict.getDamageLevel() == null) {
            return;
        }
        Long userId = switch (verdict.getLiability()) {
            case SELLER -> order.getSellerId();
            case BUYER -> order.getBuyerId();
            default -> null;
        };
        if (userId == null) {
            return;
        }
        penaltyService.recordCreditDeduction(userId, dispute.getId(), order.getId(), verdict.getId(),
                verdict.getDamageLevel(),
                "订单 #" + dispute.getOrderId() + " 判责 " + verdict.getLiability()
                        + "，损害程度 " + verdict.getDamageLevel());
    }

    /**
     * 卖家申诉的裁决：只认人工填写的金额，不套退款比例表。
     *
     * <p>判责表算的是「订单该退买家多少」，申诉要算的是「已经退出去的这笔要不要退回来」，
     * 两者方向相反——同一个比例套上去，买家担责越重反而退得越多。所以这里只收金额，
     * 判责事实（谁担责、损害多重）仍然保留，用于信用扣分与解释。
     */
    private Judgement reclaimJudgement(BigDecimal pot, BigDecimal releaseAmount, BigDecimal refundAmount,
                                       VerdictFacts facts) {
        BigDecimal release = releaseAmount == null ? BigDecimal.ZERO : releaseAmount;
        BigDecimal refund = refundAmount == null ? pot.subtract(release) : refundAmount;
        assertAmounts(pot, release, refund, CaseType.RECLAIM);
        if (facts == null || facts.isAbsent()) {
            return new Judgement(release, refund, null, null, null, null, null, null);
        }
        if (facts.liability() == null) {
            throw new BizException("判责必须写明责任归属");
        }
        if (facts.damageLevel() == null || facts.damageLevel() == DamageLevel.ANY) {
            throw new BizException("判责必须写明损害程度");
        }
        return new Judgement(release, refund, facts.liability(), facts.damageLevel(),
                null, null, null, note(facts, null, null, null));
    }

    /** 可裁决的钱：托管中看订单金额，已退款看这笔退款本身 */
    private BigDecimal potOf(TradeOrder order, DisputeCase dispute) {
        if (dispute.getCaseType() == CaseType.RECLAIM) {
            return order.getRefundedAmount() == null ? BigDecimal.ZERO : order.getRefundedAmount();
        }
        return order.getAmount();
    }

    private void assertAmounts(BigDecimal pot, BigDecimal release, BigDecimal refund, CaseType caseType) {
        if (release.signum() < 0 || refund.signum() < 0) {
            throw new BizException("裁决金额不能为负数");
        }
        if (release.stripTrailingZeros().scale() > 2 || refund.stripTrailingZeros().scale() > 2) {
            throw new BizException("裁决金额最多两位小数");
        }
        if (release.add(refund).compareTo(pot) != 0) {
            throw new BizException(caseType == CaseType.RECLAIM
                    ? "追回与维持退款之和必须等于已退款金额 " + pot.toPlainString()
                    : "放款与退款之和必须等于订单金额 " + pot.toPlainString());
        }
    }

    private void notifyBoth(DisputeCase dispute, String title, String content) {
        notificationService.push(dispute.getAppellantId(), "DISPUTE_" + title, content, dispute.getOrderId());
        if (dispute.getRespondentId() != null) {
            notificationService.push(dispute.getRespondentId(), "DISPUTE_" + title, content, dispute.getOrderId());
        }
    }

    /**
     * 裁决质量看板。两个口径必须分清：
     * 裁决人的"被驳回率"衡量他签的单站不站得住；复核人的"驳回率"衡量他审得严不严。
     * 前者高说明裁决草率，后者长期为零说明复核形同盖章。
     */
    public VerdictStats stats() {
        List<Verdict> all = verdictRepository.findAll();
        Map<String, Long> bySource = new LinkedHashMap<>();
        Map<Long, long[]> creatorAgg = new LinkedHashMap<>();
        Map<Long, long[]> reviewerAgg = new LinkedHashMap<>();
        long executed = 0;
        long rejected = 0;
        long pending = 0;

        for (Verdict verdict : all) {
            bySource.merge(verdict.getSource().name(), 1L, Long::sum);
            if (verdict.getStatus() == VerdictStatus.EXECUTED) {
                executed++;
            } else if (verdict.getStatus() == VerdictStatus.REJECTED) {
                rejected++;
            } else if (verdict.getStatus() == VerdictStatus.PENDING) {
                pending++;
            }
            // null 表示小法庭系统出单，用 -1 归并成"系统"
            Long creator = verdict.getCreatedBy() == null ? -1L : verdict.getCreatedBy();
            long[] created = creatorAgg.computeIfAbsent(creator, key -> new long[2]);
            created[0]++;
            if (verdict.getStatus() == VerdictStatus.REJECTED) {
                created[1]++;
            }
            if (verdict.getReviewedBy() != null) {
                long[] reviewed = reviewerAgg.computeIfAbsent(verdict.getReviewedBy(), key -> new long[2]);
                reviewed[0]++;
                if (verdict.getStatus() == VerdictStatus.REJECTED) {
                    reviewed[1]++;
                }
            }
        }
        return new VerdictStats(all.size(), executed, rejected, pending, bySource,
                toActors(creatorAgg), toActors(reviewerAgg));
    }

    private List<ActorStat> toActors(Map<Long, long[]> agg) {
        List<ActorStat> list = new ArrayList<>();
        agg.forEach((userId, counts) -> list.add(new ActorStat(userId, counts[0], counts[1],
                counts[0] == 0 ? 0.0 : Math.round(counts[1] * 1000.0 / counts[0]) / 10.0)));
        list.sort((left, right) -> Long.compare(right.handled(), left.handled()));
        return list;
    }

    public record ActorStat(Long userId, long handled, long rejected, double rejectRatePercent) {}

    public record VerdictStats(long total, long executed, long rejected, long pending,
                               Map<String, Long> bySource,
                               List<ActorStat> creators, List<ActorStat> reviewers) {}
}
