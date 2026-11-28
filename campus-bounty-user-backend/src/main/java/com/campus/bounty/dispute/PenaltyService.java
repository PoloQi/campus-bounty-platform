package com.campus.bounty.dispute;

import com.campus.bounty.admin.AdminAuditService;
import com.campus.bounty.common.BizException;
import com.campus.bounty.credit.CreditEvent;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.trade.TradeOrder;
import com.campus.bounty.trade.TradeOrderRepository;
import com.campus.bounty.wallet.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 处罚与追偿。
 *
 * <p>判责只决定「谁错了、退多少」。处罚是另一层：信用受影响，钱可能还不够退。
 * 两件事分开记，是因为它们的生命周期完全不同——扣分立即生效且不可撤销（除改判），
 * 追偿可能要跨月分次扣回。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PenaltyService {
    private static final int PAGE_SIZE = 20;

    private final PenaltyRepository penaltyRepository;
    private final TradeOrderRepository orderRepository;
    private final WalletService walletService;
    private final AdminAuditService adminAuditService;
    private final FulfilService fulfilService;

    /**
     * 损害程度决定信用扣分。ANY 是规则通配值，不是案件事实，遇到就当作没填。
     */
    static BigDecimal creditDeltaOf(DamageLevel damage) {
        if (damage == null) {
            return BigDecimal.ZERO;
        }
        return switch (damage) {
            case MINOR -> new BigDecimal("-3");
            case MODERATE -> new BigDecimal("-4");
            case MAJOR -> new BigDecimal("-6");
            case SEVERE -> new BigDecimal("-9");
            case TOTAL -> new BigDecimal("-12");
            case ANY -> BigDecimal.ZERO;
        };
    }

    /**
     * 记一条信用扣分。不可抗力与责任未定不扣——那不是「从轻」，而是「没有违约方」。
     *
     * @return 落库的处罚单；无需扣分时返回 null
     */
    @Transactional
    public Penalty recordCreditDeduction(Long userId, Long caseId, Long orderId, Long verdictId,
                                         DamageLevel damage, String note) {
        BigDecimal delta = creditDeltaOf(damage);
        if (userId == null || delta.signum() >= 0) {
            return null;
        }
        Penalty penalty = base(userId, caseId, orderId, verdictId, Penalty.TYPE_CREDIT_DEDUCT, note);
        penalty.setCreditDelta(delta);
        penalty.setRecoverStatus(Penalty.RECOVER_NONE);
        Penalty saved = penaltyRepository.save(penalty);

        // 履约分只在这一处折算。规划文档 §6.4 那张「MINOR −3 / MAJOR −6」的表
        // 不在 credit 包里再实现一遍——同一个刻度写两份，改一处漏一处是必然的。
        // 来源单据就是这张处罚单本身，FulfilService 靠它挡重复折算。
        fulfilService.apply(userId, CreditEvent.EVENT_LIABLE, delta, "PENALTY", saved.getId(), note);
        return saved;
    }

    /**
     * 记一条待追偿欠款。amount 是「应还」，此刻一分钱都还没回来，所以 recoveredAmount = 0。
     */
    @Transactional
    public Penalty recordCompensation(Long userId, Long caseId, Long orderId, Long verdictId,
                                      BigDecimal shortfall, String note) {
        if (userId == null || shortfall == null || shortfall.signum() <= 0) {
            return null;
        }
        Penalty penalty = base(userId, caseId, orderId, verdictId, Penalty.TYPE_COMPENSATE, note);
        penalty.setAmount(shortfall);
        penalty.setRecoveredAmount(BigDecimal.ZERO);
        penalty.setRecoverStatus(Penalty.RECOVER_PENDING);
        return penaltyRepository.save(penalty);
    }

    /**
     * 从违约方可用余额扣回欠款，转给受损方。
     *
     * <p>余额不足时只扣到余额为止，状态记 PARTIAL，剩下的挂在账上等下次。
     * 硬扣成负数等于平台替用户背了债，还不出钱的用户会被永久锁死，这比欠款本身更难处理。
     *
     * <p>加锁顺序「订单 → 处罚单 → 钱包」：先锁订单再锁钱包，
     * 不能因为追偿是"新路径"就自己发明一个顺序。
     *
     * @return 追偿后的处罚单（已结清时原样返回，不重复扣款）
     */
    @Transactional
    public Penalty recover(Long penaltyId, Long adminId) {
        // 只取 orderId，不预读实体：pre-read 会把旧状态写进一级缓存，重复追偿就拦不住
        Long orderId = penaltyRepository.findOrderIdById(penaltyId)
                .orElseThrow(() -> new BizException("处罚单不存在"));
        if (orderId == null) {
            throw new BizException("处罚单未关联订单，无法确定收款方");
        }
        TradeOrder order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        if (order.getBuyerId() == null) {
            throw new BizException("订单缺少买家，无法确定收款方");
        }
        Penalty penalty = penaltyRepository.findByIdForUpdate(penaltyId)
                .orElseThrow(() -> new BizException("处罚单不存在"));
        if (Penalty.RECOVER_DONE.equals(penalty.getRecoverStatus())) {
            return penalty;
        }
        if (Penalty.RECOVER_WAIVED.equals(penalty.getRecoverStatus())) {
            throw new BizException("该欠款已核销，不再追偿");
        }
        if (!Penalty.TYPE_COMPENSATE.equals(penalty.getType())) {
            throw new BizException("只有追偿类处罚可以执行扣款");
        }
        if (penalty.getOrderId() == null) {
            throw new BizException("处罚单未关联订单，无法确定收款方");
        }

        BigDecimal remaining = penalty.remaining();
        BigDecimal actual = BigDecimal.ZERO;
        if (remaining.signum() > 0) {
            actual = walletService.moveAvailableUpTo(penalty.getUserId(), order.getBuyerId(), remaining,
                    penalty.getOrderId(), "RECOVER", "REFUND",
                    "追偿扣回 #" + penalty.getId());
        }

        BigDecimal paid = (penalty.getRecoveredAmount() == null ? BigDecimal.ZERO : penalty.getRecoveredAmount())
                .add(actual);
        penalty.setRecoveredAmount(paid);
        penalty.setRecoverStatus(penalty.remaining().signum() == 0
                ? Penalty.RECOVER_DONE : Penalty.RECOVER_PARTIAL);
        penalty.setUpdatedAt(LocalDateTime.now());
        Penalty saved = penaltyRepository.save(penalty);

        if (actual.signum() > 0) {
            syncOrderRefund(order, actual);
        }

        adminAuditService.record(adminId, "RECOVER_PENALTY", "PENALTY", penaltyId,
                "追偿 ¥" + actual.toPlainString() + "，累计 ¥" + paid.toPlainString()
                        + " / 应还 ¥" + (penalty.getAmount() == null ? "0" : penalty.getAmount().toPlainString()));
        log.info("Penalty {} recovered {} of {}, status {}",
                penaltyId, actual.toPlainString(), remaining.toPlainString(), saved.getRecoverStatus());
        return saved;
    }

    /**
     * 改判时冲正本案全部仍在生效的信用扣分。
     *
     * <p>放在本类而不是让调用方遍历仓储，是因为「哪些处罚单算本案的、按什么顺序撤销」
     * 属于处罚域的私有知识。
     */
    @Transactional
    public int revokeCreditDeductionsForCase(Long caseId, Long reviewerId, String reason) {
        List<Penalty> penalties = penaltyRepository.findByCaseIdOrderByIdAsc(caseId);
        int revoked = 0;
        for (Penalty penalty : penalties) {
            if (!Penalty.TYPE_CREDIT_DEDUCT.equals(penalty.getType())
                    || !Penalty.STATUS_APPLIED.equals(penalty.getStatus())) {
                continue;
            }
            revokeCreditDeduction(penalty.getId(), reviewerId, reason);
            revoked++;
        }
        return revoked;
    }

    /**
     * 改判后冲正信用扣分。
     *
     * <p>S5 就声明了 {@code STATUS_REVOKED} 却没有任何地方用它——那时分数还没生效，
     * 洞只是纸面上的。S6 之后扣分是真实的，改判若只退钱不退分，
     * 被判错的人就永久背着一笔不属于他的扣分，且看不出来源。
     *
     * <p>顺序固定：先锁处罚单改状态，再让 {@code FulfilService} 写反向事件。
     * 反过来做会出现「分退了、处罚单还是 APPLIED」的中间态，重放一次就退两遍。
     */
    @Transactional
    public void revokeCreditDeduction(Long penaltyId, Long reviewerId, String reason) {
        Penalty penalty = penaltyRepository.findByIdForUpdate(penaltyId)
                .orElseThrow(() -> new BizException("处罚单不存在"));
        if (!Penalty.TYPE_CREDIT_DEDUCT.equals(penalty.getType())) {
            throw new BizException("只有信用扣分可以冲正");
        }
        if (Penalty.STATUS_REVOKED.equals(penalty.getStatus())) {
            return;
        }
        penalty.setStatus(Penalty.STATUS_REVOKED);
        penalty.setNote(penalty.getNote() + "｜已冲正：" + reason);
        penalty.setUpdatedAt(LocalDateTime.now());
        penaltyRepository.save(penalty);

        fulfilService.reverse(penalty.getUserId(), penalty.getCreditDelta(), penalty.getId(),
                "复核改判冲正 #" + penaltyId);
        adminAuditService.record(reviewerId, "REVOKE_PENALTY", "PENALTY", penaltyId,
                "冲正信用扣分 " + penalty.getCreditDelta());
    }

    /**
     * 追偿扣回的钱同样算这笔订单的退款。不累加的话，「先部分退款、后追偿补齐」
     * 会让订单永远停在 COMPLETED，账上钱退完了而订单显示未退款。
     */
    private void syncOrderRefund(TradeOrder order, BigDecimal recovered) {
        BigDecimal refunded = (order.getRefundedAmount() == null ? BigDecimal.ZERO : order.getRefundedAmount())
                .add(recovered);
        order.setRefundedAmount(refunded);
        if (refunded.compareTo(order.getAmount()) >= 0) {
            order.setStatus(com.campus.bounty.trade.OrderStatus.REFUNDED);
        }
        order.setUpdatedAt(LocalDateTime.now());
        orderRepository.save(order);
    }

    /** 管理端列表：按追偿状态或类型筛，page 与其他管理端接口一致从 0 开始 */
    @Transactional(readOnly = true)
    public Page<Penalty> page(String status, String type, int page) {
        PageRequest request = PageRequest.of(Math.max(0, page), PAGE_SIZE, Sort.by(Sort.Direction.DESC, "id"));
        boolean hasStatus = status != null && !status.isBlank();
        boolean hasType = type != null && !type.isBlank();
        if (hasStatus && hasType) {
            return penaltyRepository.findByRecoverStatusAndType(status.strip().toUpperCase(), type.strip().toUpperCase(), request);
        }
        if (hasStatus) {
            return penaltyRepository.findByRecoverStatus(status.strip().toUpperCase(), request);
        }
        if (hasType) {
            return penaltyRepository.findByType(type.strip().toUpperCase(), request);
        }
        return penaltyRepository.findAll(request);
    }

    private Penalty base(Long userId, Long caseId, Long orderId, Long verdictId, String type, String note) {
        Penalty penalty = new Penalty();
        penalty.setUserId(userId);
        penalty.setCaseId(caseId);
        penalty.setOrderId(orderId);
        penalty.setVerdictId(verdictId);
        penalty.setType(type);
        penalty.setSource("VERDICT");
        penalty.setStatus(Penalty.STATUS_APPLIED);
        penalty.setNote(note != null && note.length() > 300 ? note.substring(0, 300) : note);
        return penalty;
    }
}
