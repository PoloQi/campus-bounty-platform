package com.campus.bounty.trade;

import com.campus.bounty.common.BizException;
import com.campus.bounty.dispute.CaseStatus;
import com.campus.bounty.dispute.CaseType;
import com.campus.bounty.dispute.ClaimImpactResolver;
import com.campus.bounty.dispute.DamageLevel;
import com.campus.bounty.dispute.DisputeCase;
import com.campus.bounty.dispute.DisputeCaseRepository;
import com.campus.bounty.dispute.DisputeCaseService;
import com.campus.bounty.dispute.ImpactScope;
import com.campus.bounty.dispute.PartyRole;
import com.campus.bounty.dispute.ReasonCode;
import com.campus.bounty.dispute.RemedyType;
import com.campus.bounty.dispute.SubReasonCode;
import com.campus.bounty.dispute.dto.OpenDisputeReq;
import com.campus.bounty.notification.NotificationService;
import com.campus.bounty.trade.dto.EscalateClaimReq;
import com.campus.bounty.trade.dto.RefundClaimReq;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 退款 / 售后协商：买家不满意的第一站，也是通往争议案件的唯一前门。
 *
 * <p>为什么要多这一层：原来的链路是「不满意 → 直接立案 → 48 小时举证 → 召集陪审员」，
 * 把两个人的沟通问题交给十几个陌生人裁决。真实的交易纠纷绝大多数在「退多少」这一步
 * 就能谈完，谈不完的才值得动用小法庭。所以这里把顺序固定成：
 * <pre>
 *   买家申请退款/售后 → 接单者 24 小时内同意或拒绝
 *        ├─ 同意：当场退款，订单了结（不立案、不计罚、不进小法庭）
 *        ├─ 拒绝：买家可以申请平台介入 → 生成争议案件
 *        └─ 超时：系统按申请金额自动退款，订单同样了结
 * </pre>
 *
 * <p>超时走「自动退款」而不是「视为协商不成」：钱还在托管里，买家提了要求、等了一天，
 * 如果换来的只是「请再去小法庭排 48 小时」，协商通道就成了卖家的拖延工具——
 * 只要不吭声，就能把别人的钱多压两天。
 *
 * <p>协商期间的订单离开正常运行态（{@code REFUNDING}）：卖家不能再交付、买家不能再确认、
 * 自动确认也扫不到它。否则「一边谈退款、一边系统自动放款」迟早同时发生。
 */
@Service
@RequiredArgsConstructor
public class RefundClaimService {
    /** 答复时限。校园里接单者在上课、在考试，给一天；过了这个点系统替沉默的一方做决定 */
    static final int RESPOND_HOURS = 24;

    static final List<RefundClaimStatus> PENDING_ONLY = List.of(RefundClaimStatus.PENDING);
    /** 已经谈崩、可以升级的状态。ESCALATED 也算——撤案之后还要能再次升级 */
    static final List<RefundClaimStatus> NEGOTIATED = List.of(
            RefundClaimStatus.REJECTED, RefundClaimStatus.ESCALATED);
    private static final List<CaseStatus> ACTIVE_CASES = List.of(
            CaseStatus.OPEN, CaseStatus.EVIDENCE, CaseStatus.VOTING, CaseStatus.VERDICT);

    private final RefundClaimRepository claimRepository;
    private final TradeOrderRepository orderRepository;
    private final AppealRepository appealRepository;
    private final DisputeCaseRepository caseRepository;
    private final TradeOrderService orderService;
    private final DisputeCaseService caseService;
    private final ClaimImpactResolver claimImpactResolver;
    private final NotificationService notificationService;

    @Transactional
    public RefundClaim create(Long orderId, Long buyerId, RefundClaimReq req) {
        TradeOrder order = lockOrder(orderId);
        if (!buyerId.equals(order.getBuyerId())) {
            throw new BizException("只有买家可以申请退款或售后");
        }
        if (order.getSellerId() == null) {
            throw new BizException("订单还没有人接单，直接取消即可");
        }
        // 描述是可选的：买家可能只想先要个说法。强制写小作文只会把人推去私下解决，
        // 而平台最需要知道的是「哪一类问题」——那一项仍然必填。
        String reason = req.reason() == null ? "" : req.reason().strip();
        if (reason.length() > 500) {
            throw new BizException("退款描述不超过 500 字");
        }

        RefundClaimScope scope = req.scope() != null ? req.scope()
                : order.getStatus() == OrderStatus.COMPLETED ? RefundClaimScope.AFTER_SALE : RefundClaimScope.ONGOING;
        String fromStatus = null;
        BigDecimal refundable;
        if (scope == RefundClaimScope.AFTER_SALE) {
            refundable = afterSaleRefundable(order);
        } else {
            fromStatus = ongoingFromStatus(order);
            refundable = order.getAmount();
        }

        /*
         * 三条输入路径，优先级从高到低：
         *   1) 结构化事实（争议入口仍在用）：reason + subReason + impact → 派生 damageLevel；
         *   2) 只给 damageLevel 的旧客户端：原样采信（兼容）；
         *   3) 只给了事由（退款单现在的形态）：按该事由的默认档位派生。
         * 客户端传来的 damageLevel 在路径 1 里一律忽略——档位决定退款比例，不能让申请人自评。
         */
        boolean hasFacts = req.subReasonCode() != null || req.impactScope() != null;
        SubReasonCode subReason = null;
        ImpactScope impact = null;
        DamageLevel damage;
        if (hasFacts) {
            // 只给了影响范围却没给具体情形，就不知道是哪件事：不猜，让用户回去补这一步
            if (req.subReasonCode() == null) {
                throw new BizException("请选择具体是哪种情况");
            }
            subReason = claimImpactResolver.resolveSubReason(req.reasonCode(), req.subReasonCode().name());
            impact = claimImpactResolver.resolveImpact(
                    req.impactScope() == null ? null : req.impactScope().name(), subReason);
            claimImpactResolver.validateSelection(req.reasonCode(), subReason, impact,
                    PartyRole.BUYER, scope == RefundClaimScope.AFTER_SALE);
            damage = claimImpactResolver.deriveDamage(req.reasonCode(), subReason, impact);
        } else if (req.damageLevel() != null && req.damageLevel() != DamageLevel.ANY) {
            damage = req.damageLevel();
        } else {
            // 三列留空表示「未细说」：按事由默认档位起算，管理员裁决时可按证据改档
            damage = claimImpactResolver.defaultDamage(req.reasonCode());
        }

        RemedyType requested = claimImpactResolver.resolveRemedy(
                req.remedyType() == null ? null : req.remedyType().name());
        RemedyType remedy = requested == null ? inferRemedy(req.amount(), refundable) : requested;
        BigDecimal amount = amountFor(remedy, req.amount(), refundable, scope, requested != null);
        // 部分退款的金额正好等于可退上限时，语义上就是全额退：归一化，避免两张单写出两种说法
        if (remedy == RemedyType.PARTIAL_REFUND && amount.compareTo(refundable) == 0) {
            remedy = RemedyType.FULL_REFUND;
            amount = refundable;
        }

        if (claimRepository.countByOrderIdAndStatusIn(orderId, PENDING_ONLY) > 0) {
            throw new BizException("该订单已有待答复的退款申请，请等待对方答复");
        }
        // 协商与立案不能同时进行：两边都会改订单状态，也会给出互相矛盾的结论
        if (caseRepository.findFirstByOrderIdAndStatusInOrderByIdDesc(orderId, ACTIVE_CASES).isPresent()) {
            throw new BizException("该订单已在争议处理中，请等待案件结果");
        }
        if (appealRepository.findFirstByOrderIdAndStatusOrderByIdDesc(orderId, "OPEN").isPresent()) {
            throw new BizException("该订单已有进行中的申诉，请先撤回");
        }

        LocalDateTime now = LocalDateTime.now();
        RefundClaim claim = new RefundClaim();
        claim.setOrderId(orderId);
        claim.setBuyerId(buyerId);
        claim.setSellerId(order.getSellerId());
        claim.setScope(scope);
        claim.setReasonCode(req.reasonCode());
        claim.setDamageLevel(damage);
        claim.setSubReasonCode(subReason);
        claim.setImpactScope(impact);
        claim.setRemedyType(remedy);
        claim.setReason(reason);
        claim.setAmount(amount);
        claim.setFromStatus(fromStatus);
        claim.setRespondDeadline(now.plusHours(RESPOND_HOURS));
        claim.setCreatedAt(now);
        claim.setUpdatedAt(now);
        RefundClaim saved = claimRepository.save(claim);

        if (scope == RefundClaimScope.ONGOING) {
            order.setStatus(OrderStatus.REFUNDING);
            order.setUpdatedAt(now);
            orderRepository.save(order);
        }

        notificationService.push(order.getSellerId(), "REFUND_CLAIM_CREATED",
                "买家就订单 #" + orderId + " 申请退款 ¥" + amount.toPlainString()
                        + "，请在 " + RESPOND_HOURS + " 小时内答复", orderId);
        return saved;
    }

    /**
     * 没给诉求时按金额推断：拿满可退额就是全额退，否则视为部分退款。
     * 空金额沿用旧语义「不填就是全额」。
     */
    private RemedyType inferRemedy(BigDecimal requested, BigDecimal refundable) {
        if (requested == null || requested.compareTo(refundable) >= 0) {
            return RemedyType.FULL_REFUND;
        }
        return RemedyType.PARTIAL_REFUND;
    }

    /**
     * 按诉求算最终退款金额。
     *
     * <p>显式 {@code FULL_REFUND} 时服务端把金额覆盖为可退上限（忽略客户端填的较小金额），
     * 避免「用户选了全额、却因为填了 1 块钱只退 1 块」这种表里不一。
     * 推断出来的全额仍保留旧校验：金额超过可退上限要报错，而不是静默改成上限。
     */
    private BigDecimal amountFor(RemedyType remedy, BigDecimal requested, BigDecimal refundable,
                                 RefundClaimScope scope, boolean explicitRemedy) {
        if (remedy == RemedyType.FULL_REFUND) {
            if (!explicitRemedy && requested != null && requested.compareTo(refundable) > 0) {
                throw overRefundable(scope, refundable);
            }
            return refundable;
        }
        if (requested == null) {
            throw new BizException("请填写希望退回的金额，或选择全额退款");
        }
        if (requested.signum() <= 0) {
            throw new BizException("退款金额必须大于 0");
        }
        if (requested.compareTo(refundable) > 0) {
            throw overRefundable(scope, refundable);
        }
        return requested;
    }

    private BizException overRefundable(RefundClaimScope scope, BigDecimal refundable) {
        return new BizException(scope == RefundClaimScope.AFTER_SALE
                ? "退款金额不能超过剩余可退 " + refundable.toPlainString()
                : "退款金额不能超过订单金额 " + refundable.toPlainString());
    }

    /** 售后只能从卖家余额里退，上限是「订单金额 - 已退」 */
    private BigDecimal afterSaleRefundable(TradeOrder order) {
        if (order.getStatus() != OrderStatus.COMPLETED) {
            throw new BizException("售后只能针对已完成的订单");
        }
        LocalDateTime deadline = orderService.afterSaleDeadline(order);
        if (deadline == null || LocalDateTime.now().isAfter(deadline)) {
            throw new BizException("已超过 " + TradeOrderService.AFTER_SALE_DAYS + " 天售后期限");
        }
        BigDecimal refundable = order.getAmount().subtract(nz(order.getRefundedAmount()));
        if (refundable.signum() <= 0) {
            throw new BizException("该订单已全额退款");
        }
        return refundable;
    }

    /** 进行中/待确认的订单才能申请退款，返回协商前的状态用于回滚 */
    private String ongoingFromStatus(TradeOrder order) {
        if (order.getStatus() != OrderStatus.IN_PROGRESS && order.getStatus() != OrderStatus.CONFIRMING) {
            throw new BizException(order.getStatus() == OrderStatus.COMPLETED
                    ? "订单已完成，请改用「申请售后」" : "当前订单状态不能申请退款");
        }
        return order.getStatus().name();
    }

    /** 接单者同意：谈成了就直接退款，订单就此了结，不产生案件也不计责 */
    @Transactional
    public RefundClaim agree(Long claimId, Long sellerId, String reply) {
        TradeOrder order = lockOrderByClaim(claimId);
        RefundClaim claim = pendingClaim(claimId, order, sellerId, "只有接单者可以答复退款申请");

        BigDecimal refunded = claim.getScope() == RefundClaimScope.ONGOING
                ? orderService.closeByRefundAgreement(order, claim.getAmount())
                : orderService.refundFromSellerBalance(order, claim.getAmount());

        LocalDateTime now = LocalDateTime.now();
        claim.setStatus(RefundClaimStatus.AGREED);
        claim.setRefundedAmount(refunded);
        claim.setSellerReply(normalize(reply));
        claim.setRepliedAt(now);
        claim.setClosedAt(now);
        claim.setUpdatedAt(now);
        claimRepository.save(claim);

        String message = refunded.compareTo(claim.getAmount()) < 0
                ? "对方已同意退款，但账户余额不足，实际退回 ¥" + refunded.toPlainString()
                + "，差额由平台继续追偿"
                : "对方已同意退款 ¥" + refunded.toPlainString() + "，订单已了结";
        notificationService.push(claim.getBuyerId(), "REFUND_CLAIM_AGREED", message, claim.getOrderId());
        return claim;
    }

    /** 接单者拒绝：必须写理由，买家据此判断要不要申请平台介入 */
    @Transactional
    public RefundClaim reject(Long claimId, Long sellerId, String reply) {
        TradeOrder order = lockOrderByClaim(claimId);
        RefundClaim claim = pendingClaim(claimId, order, sellerId, "只有接单者可以答复退款申请");
        String text = reply == null ? "" : reply.strip();
        if (text.isEmpty()) {
            throw new BizException("请说明拒绝的理由，买家会据此决定是否申请平台介入");
        }
        if (text.length() > 200) {
            throw new BizException("答复不超过 200 字");
        }

        LocalDateTime now = LocalDateTime.now();
        claim.setStatus(RefundClaimStatus.REJECTED);
        claim.setSellerReply(text);
        claim.setRepliedAt(now);
        claim.setClosedAt(now);
        claim.setUpdatedAt(now);
        if (claim.getScope() == RefundClaimScope.ONGOING) {
            restoreOrder(order, claim);
        }
        claimRepository.save(claim);
        notificationService.push(claim.getBuyerId(), "REFUND_CLAIM_REJECTED",
                "对方拒绝了退款申请：" + text + "。协商不成可以申请平台介入", claim.getOrderId());
        return claim;
    }

    @Transactional
    public RefundClaim withdraw(Long claimId, Long buyerId) {
        TradeOrder order = lockOrderByClaim(claimId);
        RefundClaim claim = claimRepository.findByIdForUpdate(claimId)
                .orElseThrow(() -> new BizException("退款申请不存在"));
        if (!claim.getBuyerId().equals(buyerId)) {
            throw new BizException("只有申请人可以撤回退款申请");
        }
        if (!claim.isPending()) {
            throw new BizException("该申请已有结果，无法撤回");
        }
        LocalDateTime now = LocalDateTime.now();
        claim.setStatus(RefundClaimStatus.WITHDRAWN);
        claim.setClosedAt(now);
        claim.setUpdatedAt(now);
        if (claim.getScope() == RefundClaimScope.ONGOING) {
            restoreOrder(order, claim);
        }
        claimRepository.save(claim);
        notificationService.push(claim.getSellerId(), "REFUND_CLAIM_WITHDRAWN",
                "买家撤回了订单 #" + claim.getOrderId() + " 的退款申请", claim.getOrderId());
        return claim;
    }

    /**
     * 协商不成 → 申请平台介入。这是唯一会把订单推进争议态的入口。
     *
     * <p>事由与损害程度默认沿用协商单：买家已经说过一遍，不该再问一遍。
     */
    @Transactional
    public DisputeCase escalate(Long claimId, Long buyerId, EscalateClaimReq request) {
        TradeOrder order = lockOrderByClaim(claimId);
        RefundClaim claim = claimRepository.findByIdForUpdate(claimId)
                .orElseThrow(() -> new BizException("退款申请不存在"));
        if (!claim.getBuyerId().equals(buyerId)) {
            throw new BizException("只有申请人可以申请平台介入");
        }
        if (claim.getEscalatedCaseId() != null) {
            throw new BizException("该协商已进入争议处理，请查看案件进度");
        }
        // 升级只有两个口子：对方明确拒绝，或自动退款没退够（卖家余额不足）
        if (!claim.isNegotiationFailed() && !claim.hasUnrefundedShortfall()) {
            if (claim.isPending()) {
                throw new BizException("对方还没有答复，请等 " + RESPOND_HOURS
                        + " 小时答复期结束（超时系统会自动退款）");
            }
            throw new BizException(claim.getStatus() == RefundClaimStatus.AUTO_REFUNDED
                    ? "系统已按申请金额全额退款，无需再立案"
                    : "该申请已结束，无法申请平台介入");
        }

        ReasonCode code = request == null || request.reasonCode() == null
                ? claim.getReasonCode() : request.reasonCode();
        boolean reasonChanged = code != claim.getReasonCode();
        String reason = request == null || request.reason() == null || request.reason().isBlank()
                ? claim.getReason() : request.reason().strip();
        if (reason.length() > 500) {
            throw new BizException("事实说明不超过 500 字");
        }
        /*
         * 退款描述现在可选，所以协商单里可能一个字都没有。
         * 立案必须有一段可读的事实，否则陪审员打开只看到空白——这里补一句「过程事实」，
         * 描述的是发生了什么（协商未果、未写描述），而不是替买家编一段主张。
         */
        if (reason.isBlank()) {
            reason = "买家申请平台介入：退款协商未达成一致，退款单未填写描述。";
        }

        /*
         * 子原因的继承规则：只有主因没变才继承旧子原因。
         * 换了主因还沿用旧叶子会造出「质量问题 + 迟到」这种自相矛盾的事实，
         * 派生出来的档位也就跟着错——宁可让用户重选，也不猜。
         */
        SubReasonCode subReason;
        if (request != null && request.subReasonCode() != null) {
            subReason = claimImpactResolver.resolveSubReason(code, request.subReasonCode().name());
        } else if (reasonChanged) {
            subReason = claimImpactResolver.defaultSubReason(code);
        } else {
            // 旧协商单三列本来就是空的：一起留空，不要把旧数据硬塞进某个叶子
            subReason = claim.getSubReasonCode();
        }
        ImpactScope impact;
        if (request != null && request.impactScope() != null) {
            if (subReason == null) {
                throw new BizException("请选择具体是哪种情况，再选影响范围");
            }
            impact = claimImpactResolver.resolveImpact(request.impactScope().name(), subReason);
        } else if (subReason != null) {
            ImpactScope stored = claim.getImpactScope();
            // 子原因没换就沿用当时选的影响范围，别用默认值把它改掉
            impact = stored != null && subReason == claim.getSubReasonCode()
                    ? stored : claimImpactResolver.resolveImpact(null, subReason);
        } else {
            impact = null;
        }
        claimImpactResolver.validateSelection(code, subReason, impact,
                PartyRole.BUYER, claim.getScope() == RefundClaimScope.AFTER_SALE);

        DamageLevel level;
        if (request != null && request.damageLevel() != null && request.damageLevel() != DamageLevel.ANY) {
            level = request.damageLevel();
        } else if (reasonChanged || claim.getDamageLevel() == null) {
            // 换了主因或旧单没有档位：按新事实重新派生，不能沿用旧比例的依据
            level = claimImpactResolver.deriveDamage(code, subReason, impact);
        } else {
            level = claim.getDamageLevel();
        }
        RemedyType remedy = request != null && request.remedyType() != null
                ? claimImpactResolver.resolveRemedy(request.remedyType().name())
                : claim.getRemedyType();

        CaseType caseType = claim.getScope() == RefundClaimScope.AFTER_SALE
                ? CaseType.AFTER_SALE : CaseType.APPEAL;
        if (claim.getScope() == RefundClaimScope.ONGOING) {
            if (order.getStatus() == OrderStatus.REFUNDING) {
                // 先回到协商前的状态，再交给案件逻辑：open() 只接受进行中/待确认的订单
                restoreOrder(order, claim);
            } else if (order.getStatus() != OrderStatus.IN_PROGRESS && order.getStatus() != OrderStatus.CONFIRMING) {
                // 拒绝/超时之后订单已经回过一次，此时不该再是别的状态
                throw new BizException("订单状态已变化，请刷新后重试");
            }
        } else if (order.getStatus() != OrderStatus.COMPLETED) {
            throw new BizException("订单状态已变化，请刷新后重试");
        }

        DisputeCase dispute = caseService.open(claim.getOrderId(), buyerId,
                new OpenDisputeReq(caseType, code, level, reason, subReason, impact, remedy), claim.getId());

        LocalDateTime now = LocalDateTime.now();
        claim.setStatus(RefundClaimStatus.ESCALATED);
        claim.setEscalatedCaseId(dispute.getId());
        claim.setClosedAt(now);
        claim.setUpdatedAt(now);
        claimRepository.save(claim);

        notificationService.push(claim.getSellerId(), "REFUND_CLAIM_ESCALATED",
                "买家认为协商不成，已申请平台介入，请尽快提交你的证据", claim.getOrderId());
        return dispute;
    }

    /**
     * 答复超时：系统按申请金额自动退款，订单就此了结。
     *
     * <p>不采用「视为协商不成、请去小法庭排队」：钱还在托管里，接单者只要不吭声
     * 就能把买家的钱多压两天，协商通道会变成拖延工具。所以超时的资金结果与「同意」
     * 完全相同，只是由系统代行，并以 {@code AUTO_REFUNDED} 与 {@code lateRespond} 留痕，
     * 让卖家事后查得出这笔钱是按什么规则退的。
     *
     * <p>不额外罚款也不扣信用分：错过 24 小时可能只是在上课、在考试，罚钱解决不了沟通问题；
     * 真正需要追责的情形（恶意拖延、拒不交付）仍然走申诉与判责表。
     */
    @Transactional
    public boolean expireIfDue(Long claimId) {
        Long orderId = claimRepository.findOrderId(claimId).orElse(null);
        if (orderId == null) {
            return false;
        }
        TradeOrder order = lockOrder(orderId);
        RefundClaim claim = claimRepository.findByIdForUpdate(claimId).orElse(null);
        if (claim == null || !claim.isPending()) {
            return false;
        }
        LocalDateTime now = LocalDateTime.now();
        if (claim.getRespondDeadline().isAfter(now)) {
            return false;
        }

        BigDecimal refunded = claim.getScope() == RefundClaimScope.ONGOING
                ? orderService.closeByRefundAgreement(order, claim.getAmount(), TradeOrderService.CANCEL_BY_AUTO_REFUND)
                : orderService.refundFromSellerBalance(order, claim.getAmount());

        claim.setStatus(RefundClaimStatus.AUTO_REFUNDED);
        claim.setLateRespond(true);
        claim.setRefundedAmount(refunded);
        claim.setClosedAt(now);
        claim.setUpdatedAt(now);
        claimRepository.save(claim);

        String shortfall = refunded.compareTo(claim.getAmount()) < 0
                ? "，但接单者余额只有 ¥" + refunded.toPlainString() + "，差额可申请平台介入追偿"
                : "";
        notificationService.push(claim.getBuyerId(), "REFUND_AUTO_REFUNDED",
                "接单者 " + RESPOND_HOURS + " 小时内未答复，系统已自动退款 ¥"
                        + refunded.toPlainString() + shortfall, orderId);
        notificationService.push(claim.getSellerId(), "REFUND_AUTO_REFUNDED",
                "你未在 " + RESPOND_HOURS + " 小时内答复订单 #" + orderId + " 的退款申请，系统已自动退款 ¥"
                        + refunded.toPlainString(), orderId);
        return true;
    }

    /**
     * 买家立案前的闸门：没谈过不许立案。
     *
     * <p>放在这里而不是 {@code DisputeCaseService#open}：open 是领域原语，
     * 管理端补录、演示数据、撤回后重建都要能直接调用；对外的用户入口只有两个
     * （{@code POST /orders/{id}/dispute} 与 {@code POST /orders/{id}/appeal}），
     * 这两个入口都由本方法把关。
     *
     * <p>卖家不受限：卖家没有「申请退款」这个动作，他的诉求（对方不确认、要求无理退款）
     * 本来就只能在平台上说。
     */
    public void assertNegotiatedBeforeCase(Long orderId, Long userId, CaseType caseType) {
        TradeOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        if (order.getSellerId() == null || !userId.equals(order.getBuyerId())) {
            return;
        }
        RefundClaimScope scope = caseType == CaseType.AFTER_SALE
                ? RefundClaimScope.AFTER_SALE : RefundClaimScope.ONGOING;
        boolean negotiated = claimRepository.findFirstByOrderIdAndStatusInOrderByIdDesc(orderId, NEGOTIATED)
                .filter(claim -> claim.getScope() == scope)
                .isPresent();
        if (negotiated) {
            return;
        }
        var pending = claimRepository.findFirstByOrderIdAndStatusInOrderByIdDesc(orderId, PENDING_ONLY)
                .filter(claim -> claim.getScope() == scope);
        if (pending.isPresent()) {
            // 答复期还没走完：此时立案会和自动退款撞车，让买家等系统那一刀
            throw new BizException("退款协商还在答复期内（截止 " + pending.get().getRespondDeadline()
                    + "），超时未答复系统会自动退款，无需立案");
        }
        throw new BizException((scope == RefundClaimScope.AFTER_SALE
                ? "请先申请售后并与接单者协商" : "请先申请退款并与接单者协商")
                + "，协商不成再申请平台介入");
    }

    public RefundClaim latest(Long orderId) {
        return claimRepository.findFirstByOrderIdOrderByIdDesc(orderId).orElse(null);
    }

    public List<RefundClaim> listByOrder(Long orderId, Long viewerId) {
        TradeOrder order = orderRepository.findById(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
        if (!viewerId.equals(order.getBuyerId()) && !viewerId.equals(order.getSellerId())) {
            throw new BizException("你不是该订单参与方");
        }
        return claimRepository.findByOrderIdOrderByIdDesc(orderId);
    }

    public List<RefundClaim> listMine(Long buyerId) {
        return claimRepository.findByBuyerIdOrderByIdDesc(buyerId);
    }

    /**
     * 助手用：我作为买家<b>或</b>卖家参与的最近若干条协商单。
     *
     * <p>与 {@link #listMine} 的区别只有两点：把卖家侧也算进来，以及限量。
     * 助手每次提问都只该付出这一次查询的代价，不能因为某个用户历史协商单多就把全表拉回来。
     */
    public List<RefundClaim> listMineForAssistant(Long userId, int limit) {
        int safe = Math.max(1, Math.min(20, limit));
        return claimRepository.findMineForAssistant(userId, RefundClaimStatus.PENDING, PageRequest.of(0, safe));
    }

    private TradeOrder lockOrder(Long orderId) {
        return orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new BizException("订单不存在"));
    }

    private TradeOrder lockOrderByClaim(Long claimId) {
        Long orderId = claimRepository.findOrderId(claimId)
                .orElseThrow(() -> new BizException("退款申请不存在"));
        return lockOrder(orderId);
    }

    private RefundClaim pendingClaim(Long claimId, TradeOrder order, Long actorId, String forbidden) {
        RefundClaim claim = claimRepository.findByIdForUpdate(claimId)
                .orElseThrow(() -> new BizException("退款申请不存在"));
        if (!claim.getSellerId().equals(actorId)) {
            throw new BizException(forbidden);
        }
        if (!claim.isPending()) {
            throw new BizException("该申请已处理，无法再次答复");
        }
        if (claim.getScope() == RefundClaimScope.ONGOING && order.getStatus() != OrderStatus.REFUNDING) {
            throw new BizException("订单状态已变化，请刷新后重试");
        }
        return claim;
    }

    /** 协商结束：订单回到协商前的状态。只认 REFUNDING，避免把已经走到别处的订单拉回来 */
    private void restoreOrder(TradeOrder order, RefundClaim claim) {
        if (order.getStatus() != OrderStatus.REFUNDING) {
            return;
        }
        OrderStatus restore = claim.getFromStatus() == null
                ? OrderStatus.IN_PROGRESS : OrderStatus.valueOf(claim.getFromStatus());
        order.setStatus(restore);
        order.setUpdatedAt(LocalDateTime.now());
        orderRepository.save(order);
    }

    private String normalize(String value) {
        if (value == null) {
            return null;
        }
        String text = value.strip();
        return text.isEmpty() ? null : text;
    }

    private BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
