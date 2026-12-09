package com.campus.bounty.assistant;

import com.campus.bounty.assistant.AssistantContextSnapshot.Block;
import com.campus.bounty.assistant.AssistantContextSnapshot.Credit;
import com.campus.bounty.assistant.AssistantContextSnapshot.Dispute;
import com.campus.bounty.assistant.AssistantContextSnapshot.Entry;
import com.campus.bounty.assistant.AssistantContextSnapshot.Gap;
import com.campus.bounty.assistant.AssistantContextSnapshot.Provider;
import com.campus.bounty.assistant.AssistantContextSnapshot.Refund;
import com.campus.bounty.assistant.AssistantContextSnapshot.Wallet;
import com.campus.bounty.credit.CreditProperties;
import com.campus.bounty.credit.FulfilService;
import com.campus.bounty.credit.FulfilTier;
import com.campus.bounty.dispute.DisputeCase;
import com.campus.bounty.dispute.DisputeCaseService;
import com.campus.bounty.provider.ServiceProviderService;
import com.campus.bounty.provider.dto.ProviderView;
import com.campus.bounty.trade.RefundClaim;
import com.campus.bounty.trade.RefundClaimService;
import com.campus.bounty.trade.RefundClaimStatus;
import com.campus.bounty.wallet.WalletLog;
import com.campus.bounty.wallet.WalletService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * 只读数据预取：按模块读本人数据，映射成白名单快照。
 *
 * <p>四条不能破的规矩：
 * <ol>
 *   <li>{@code userId} 只来自调用方传入的 {@code CurrentUser.id()}，这里不接受任何其他来源；</li>
 *   <li>只调只读方法，绝不 {@code getOrCreate}——一次问答不该写库；</li>
 *   <li>每个模块单独 try/catch：钱包挂了不该连累退款，Prompt 里标「读取失败」即可；</li>
 *   <li>原始实体在方法内就地映射，绝不外传——实体字段比白名单多得多，
 *       一旦传进 Prompt，某天新增的列就会自己漏出去。</li>
 * </ol>
 *
 * <p>不加事务：加了会把两个连接的共享库变成串行，而且这里全是单表读，本来就没有一致性要求。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AssistantContextService {
    static final String WALLET_FAILED = "钱包数据暂时无法读取";
    static final String CREDIT_FAILED = "信用数据暂时无法读取";
    static final String PROVIDER_FAILED = "店铺资格暂时无法读取";
    static final String REFUND_FAILED = "退款协商进度暂时无法读取";
    static final String DISPUTE_FAILED = "争议案件进度暂时无法读取";

    private static final int REMARK_MAX = 40;
    private static final int SHOP_NAME_MAX = 40;
    private static final int REVIEW_COMMENT_MAX = 80;
    private static final int MAX_GAPS = 4;

    private final WalletService walletService;
    private final FulfilService fulfilService;
    private final CreditProperties creditProperties;
    private final ServiceProviderService providerService;
    private final RefundClaimService refundClaimService;
    private final DisputeCaseService disputeCaseService;
    private final AssistantProperties properties;

    public AssistantContextResult load(Long userId, AssistantContextPlanner.Plan plan) {
        if (plan == null || plan.isEmpty()) {
            return AssistantContextResult.none(List.of());
        }
        int limit = Math.max(1, properties.getContextMaxItems());
        List<AssistantContextModule> loaded = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Wallet wallet = null;
        Credit credit = null;
        Provider provider = null;
        Block<Refund> refunds = Block.unloaded();
        Block<Dispute> disputes = Block.unloaded();

        for (AssistantContextModule module : plan.modules()) {
            switch (module) {
                case WALLET -> {
                    try {
                        wallet = loadWallet(userId, limit);
                        loaded.add(AssistantContextModule.WALLET);
                    } catch (RuntimeException e) {
                        warnings.add(WALLET_FAILED);
                        log.warn("助手预取钱包失败 userId={} error={}", userId, e.getClass().getSimpleName());
                    }
                }
                case CREDIT_PROVIDER -> {
                    boolean any = false;
                    for (CreditProviderPart part : plan.creditParts()) {
                        try {
                            if (part == CreditProviderPart.CREDIT) {
                                credit = loadCredit(userId);
                            } else {
                                provider = loadProvider(userId);
                            }
                            any = true;
                        } catch (RuntimeException e) {
                            warnings.add(part == CreditProviderPart.CREDIT ? CREDIT_FAILED : PROVIDER_FAILED);
                            log.warn("助手预取{}失败 userId={} error={}",
                                    part == CreditProviderPart.CREDIT ? "信用" : "店铺",
                                    userId, e.getClass().getSimpleName());
                        }
                    }
                    if (any) {
                        loaded.add(AssistantContextModule.CREDIT_PROVIDER);
                    }
                }
                case REFUND_DISPUTE -> {
                    boolean any = false;
                    try {
                        refunds = Block.of(loadRefunds(userId, limit));
                        any = true;
                    } catch (RuntimeException e) {
                        warnings.add(REFUND_FAILED);
                        log.warn("助手预取退款失败 userId={} error={}", userId, e.getClass().getSimpleName());
                    }
                    try {
                        disputes = Block.of(loadDisputes(userId, limit));
                        any = true;
                    } catch (RuntimeException e) {
                        warnings.add(DISPUTE_FAILED);
                        log.warn("助手预取争议失败 userId={} error={}", userId, e.getClass().getSimpleName());
                    }
                    if (any) {
                        loaded.add(AssistantContextModule.REFUND_DISPUTE);
                    }
                }
            }
        }

        return new AssistantContextResult(
                new AssistantContextSnapshot(wallet, credit, provider, refunds, disputes),
                List.copyOf(loaded), plan.dropped(), List.copyOf(warnings));
    }

    // ---------------------------------------------------------------- 各模块

    private Wallet loadWallet(Long userId, int limit) {
        var existing = walletService.findExisting(userId);
        // 钱包不存在就是零余额。绝不能 getOrCreate：那会把一次问答变成一次 INSERT
        BigDecimal balance = existing.map(w -> w.getBalance()).orElse(BigDecimal.ZERO);
        BigDecimal frozen = existing.map(w -> w.getFrozen()).orElse(BigDecimal.ZERO);
        List<Entry> entries = existing.isEmpty() ? List.of() : walletService.recentAvailableLogs(userId, limit)
                .stream()
                .map(this::toEntry)
                .toList();
        return new Wallet(balance, frozen, entries);
    }

    private Entry toEntry(WalletLog log) {
        return new Entry(log.getType(), log.getAmount(), log.getBalanceAfter(), log.getCreatedAt(),
                AssistantLabels.clean(log.getRemark(), REMARK_MAX), log.getOrderId());
    }

    private Credit loadCredit(Long userId) {
        FulfilService.Summary summary = fulfilService.summaryOf(userId);
        int orders = fulfilService.ordersCompleted(userId);
        FulfilTier upgrade = upgradeTier(summary.tier());
        return new Credit(summary.showScore(), summary.repute(), summary.reviewCount(),
                summary.fulfilPoints(), summary.tier(), orders,
                creditProperties.getTakerMinOrders(), creditProperties.getTakerMinReviews(),
                upgrade, upgrade == null ? null : upgrade.floor());
    }

    /** 档位从高到低排列，取高一级的档位作为「升级目标」；已在最高档返回 null */
    private FulfilTier upgradeTier(FulfilTier current) {
        FulfilTier[] ladder = {FulfilTier.EXCELLENT, FulfilTier.GOOD, FulfilTier.LIMITED,
                FulfilTier.SEVERE, FulfilTier.BLOCKED};
        for (int i = 1; i < ladder.length; i++) {
            if (ladder[i] == current) {
                return ladder[i - 1];
            }
        }
        return null;
    }

    private Provider loadProvider(Long userId) {
        ProviderView view = providerService.me(userId);
        String status = view.status();
        boolean showComment = "REJECTED".equals(status) || "SUSPENDED".equals(status);
        List<Gap> gaps = view.gaps() == null ? List.of() : view.gaps().stream()
                .filter(gap -> !gap.met())
                .limit(MAX_GAPS)
                .map(gap -> new Gap(AssistantLabels.clean(gap.label(), 18),
                        AssistantLabels.clean(gap.current(), 24),
                        AssistantLabels.clean(gap.required(), 24)))
                .toList();
        return new Provider(status,
                AssistantLabels.clean(view.shopName(), SHOP_NAME_MAX),
                showComment ? AssistantLabels.clean(view.reviewComment(), REVIEW_COMMENT_MAX) : null,
                view.eligible(), gaps, view.canPublish(),
                view.openServiceCount(), view.bookableSlotCount());
    }

    private List<Refund> loadRefunds(Long userId, int limit) {
        return refundClaimService.listMineForAssistant(userId, limit).stream()
                .map(claim -> toRefund(claim, userId))
                .toList();
    }

    private Refund toRefund(RefundClaim claim, Long userId) {
        String role = userId.equals(claim.getBuyerId()) ? "买家（申请人）" : "卖家（被申请人）";
        var status = claim.getStatus();
        return new Refund(claim.getId(), claim.getOrderId(), role,
                AssistantLabels.refundScope(claim.getScope()),
                AssistantLabels.refundStatus(status),
                AssistantLabels.reason(claim.getReasonCode()),
                claim.getAmount(), claim.getRefundedAmount(),
                claim.getRespondDeadline(), claim.getClosedAt(),
                status == RefundClaimStatus.PENDING,
                status == RefundClaimStatus.REJECTED,
                status == RefundClaimStatus.AGREED || status == RefundClaimStatus.AUTO_REFUNDED);
    }

    private List<Dispute> loadDisputes(Long userId, int limit) {
        return disputeCaseService.listMineForAssistant(userId, limit).stream()
                .map(dispute -> toDispute(dispute, userId))
                .toList();
    }

    private Dispute toDispute(DisputeCase dispute, Long userId) {
        boolean appellant = userId.equals(dispute.getAppellantId());
        String role = (appellant ? "申请人（" : "被申请人（")
                + AssistantLabels.partyRole(dispute.roleOf(userId)) + "）";
        return new Dispute(dispute.getId(), dispute.getOrderId(), role,
                AssistantLabels.caseType(dispute.getCaseType()),
                AssistantLabels.disputeStage(dispute.getStage()),
                AssistantLabels.disputeStatus(dispute.getStatus()),
                AssistantLabels.reason(dispute.getReasonCode()),
                AssistantLabels.liability(dispute.getLiability()),
                dispute.getRespondDeadline(), dispute.getVoteDeadline(), dispute.getAppealDeadline(),
                dispute.isActive());
    }
}
