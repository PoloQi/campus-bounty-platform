package com.campus.bounty.wallet;

import com.campus.bounty.dispute.JuryTaskRepository;
import com.campus.bounty.dispute.PenaltyRepository;
import com.campus.bounty.trade.TradeOrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 资金对账。
 *
 * <p>业务代码里的校验是"自己证明自己正确"，对账是唯一独立于业务路径的第二视角。
 * 这里做两件事：
 * <ol>
 *   <li><b>总量核对</b>：钱包冻结合计 == 在途订单金额合计 == FROZEN 分录合计，三者应当相等；</li>
 *   <li><b>逐户核对</b>：每个用户的余额必须等于其 AVAILABLE 分录累计，冻结额等于 FROZEN 分录累计。</li>
 * </ol>
 * 只有第 1 项会漏掉"把 A 的钱挪给 B 且总额不变"这类错误，所以第 2 项不能省。
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ReconService {
    private static final int DETAIL_SAMPLE_LIMIT = 10;
    private static final int DETAIL_MAX_LENGTH = 500;

    private final WalletRepository walletRepository;
    private final WalletLogRepository walletLogRepository;
    private final TradeOrderRepository orderRepository;
    private final ReconResultRepository reconResultRepository;
    private final JuryTaskRepository juryTaskRepository;
    private final PenaltyRepository penaltyRepository;

    @Transactional
    public ReconResult run(LocalDate bizDate) {
        BigDecimal frozenSum = nz(walletRepository.totalFrozen());
        BigDecimal inflightSum = nz(orderRepository.sumInflightAmount());
        BigDecimal escrowSum = nz(walletLogRepository.totalAllByAccount(WalletAccount.FROZEN));
        BigDecimal diff = frozenSum.subtract(inflightSum);

        Map<Long, BigDecimal> availableByUser = groupByUser(WalletAccount.AVAILABLE);
        Map<Long, BigDecimal> frozenByUser = groupByUser(WalletAccount.FROZEN);

        int mismatch = 0;
        List<String> samples = new ArrayList<>();
        for (Wallet wallet : walletRepository.findAll()) {
            BigDecimal available = availableByUser.getOrDefault(wallet.getUserId(), BigDecimal.ZERO);
            BigDecimal frozen = frozenByUser.getOrDefault(wallet.getUserId(), BigDecimal.ZERO);
            boolean availableOk = available.compareTo(nz(wallet.getBalance())) == 0;
            boolean frozenOk = frozen.compareTo(nz(wallet.getFrozen())) == 0;
            if (availableOk && frozenOk) {
                continue;
            }
            mismatch++;
            if (samples.size() < DETAIL_SAMPLE_LIMIT) {
                samples.add("用户#" + wallet.getUserId()
                        + " 可用 " + nz(wallet.getBalance()).toPlainString() + "/" + available.toPlainString()
                        + " 冻结 " + nz(wallet.getFrozen()).toPlainString() + "/" + frozen.toPlainString());
            }
        }

        long rewardViolations = juryTaskRepository.countBrokenRewards() + juryTaskRepository.countOrphanRewardLogs();
        // 追偿账的自洽与钱包无关：已追回金额超出应还额，说明有人扣多了钱
        long penaltyViolations = penaltyRepository.countBrokenRecovered();
        String status = decideStatus(diff, escrowSum, frozenSum, mismatch, rewardViolations, penaltyViolations);

        ReconResult result = reconResultRepository.findByBizDate(bizDate).orElseGet(ReconResult::new);
        result.setBizDate(bizDate);
        result.setFrozenSum(frozenSum);
        result.setInflightSum(inflightSum);
        result.setEscrowSum(escrowSum);
        result.setDiff(diff);
        result.setUserMismatchCount(mismatch);
        result.setStatus(status);
        result.setDetail(buildDetail(mismatch, samples, rewardViolations, penaltyViolations));
        ReconResult saved = reconResultRepository.save(result);

        if ("BALANCED".equals(status)) {
            log.info("对账通过 date={} frozen={} inflight={} escrow={}",
                    bizDate, frozenSum.toPlainString(), inflightSum.toPlainString(), escrowSum.toPlainString());
        } else {
            log.error("对账不平 date={} status={} diff={} frozen={} inflight={} escrow={} mismatchUsers={}",
                    bizDate, status, diff.toPlainString(), frozenSum.toPlainString(),
                    inflightSum.toPlainString(), escrowSum.toPlainString(), mismatch);
        }
        return saved;
    }

    public ReconResult latest() {
        return reconResultRepository.findTopByOrderByBizDateDesc().orElse(null);
    }

    public List<ReconResult> history() {
        return reconResultRepository.findAll(
                org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "bizDate"));
    }

    /**
     * PARTIAL 专门留给"迁移遗留"：冻结额大于 0，但一条 FROZEN 分录都没有，
     * 说明这些冻结是 S4 之前产生的。它既不是账错了，也不是账平了，
     * 需要补期初分录（见 db/migrations/2026-11-22-s4-recon-baseline.sql）。
     */
    private String decideStatus(BigDecimal diff, BigDecimal escrowSum, BigDecimal frozenSum, int mismatch,
                                long rewardViolations, long penaltyViolations) {
        if (diff.signum() == 0 && mismatch == 0 && rewardViolations == 0 && penaltyViolations == 0
                && escrowSum.compareTo(frozenSum) == 0) {
            return "BALANCED";
        }
        if (diff.signum() == 0 && mismatch == 0 && rewardViolations == 0 && penaltyViolations == 0
                && frozenSum.signum() > 0 && escrowSum.signum() == 0) {
            return "PARTIAL";
        }
        return "DIFF";
    }

    private String buildDetail(int mismatch, List<String> samples, long rewardViolations, long penaltyViolations) {
        if (mismatch == 0 && rewardViolations == 0 && penaltyViolations == 0) {
            return null;
        }
        StringBuilder detail = new StringBuilder();
        if (mismatch > 0) {
            detail.append("分录与余额不一致 ").append(mismatch).append(" 户");
            if (!samples.isEmpty()) {
                detail.append("：").append(String.join("；", samples));
            }
        }
        if (rewardViolations > 0) {
            if (!detail.isEmpty()) {
                detail.append("；");
            }
            detail.append("评审奖励分录异常 ").append(rewardViolations).append(" 条");
        }
        if (penaltyViolations > 0) {
            if (!detail.isEmpty()) {
                detail.append("；");
            }
            detail.append("追偿金额异常 ").append(penaltyViolations).append(" 条");
        }
        String text = detail.toString();
        return text.length() <= DETAIL_MAX_LENGTH ? text : text.substring(0, DETAIL_MAX_LENGTH - 3) + "...";
    }

    private Map<Long, BigDecimal> groupByUser(WalletAccount account) {
        return walletLogRepository.totalGroupedByAccount(account).stream()
                .collect(Collectors.toMap(WalletLogRepository.AccountTotal::getUserId,
                        total -> nz(total.getTotal()),
                        BigDecimal::add));
    }

    private BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
