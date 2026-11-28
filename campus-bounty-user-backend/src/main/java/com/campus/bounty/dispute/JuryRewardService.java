package com.campus.bounty.dispute;

import com.campus.bounty.wallet.Wallet;
import com.campus.bounty.wallet.WalletAccount;
import com.campus.bounty.wallet.WalletLog;
import com.campus.bounty.wallet.WalletLogRepository;
import com.campus.bounty.wallet.WalletRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/** 有效评审的平台补贴。评审记录本身是奖励幂等单，一案一人最多入账一次。 */
@Service
@RequiredArgsConstructor
public class JuryRewardService {
    public static final String GRANTED = "GRANTED";
    public static final String DAILY_CAPPED = "DAILY_CAPPED";

    private final WalletRepository walletRepository;
    private final WalletLogRepository walletLogRepository;
    private final JuryTaskRepository taskRepository;

    @Value("${app.jury.reward-amount:0.50}")
    private BigDecimal rewardAmount;

    @Value("${app.jury.reward-daily-cap:2.00}")
    private BigDecimal dailyRewardCap;

    @Transactional
    public void grant(JuryTask task, Long orderId) {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime start = LocalDate.now().atStartOfDay();
        Wallet wallet = walletRepository.lockByUserId(task.getJurorId()).orElseGet(() -> {
            Wallet created = new Wallet();
            created.setUserId(task.getJurorId());
            return walletRepository.save(created);
        });

        BigDecimal grantedToday = taskRepository.findGrantedRewardsForUpdate(
                        task.getJurorId(), start, start.plusDays(1)).stream()
                .map(JuryTask::getRewardAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (grantedToday.add(rewardAmount).compareTo(dailyRewardCap) > 0) {
            task.setRewardStatus(DAILY_CAPPED);
            task.setRewardAmount(BigDecimal.ZERO);
            taskRepository.save(task);
            return;
        }

        wallet.setBalance(wallet.getBalance().add(rewardAmount));
        Wallet saved = walletRepository.save(wallet);
        WalletLog log = walletLogRepository.saveAndFlush(WalletLog.entry(
                task.getJurorId(), "JURY_REWARD", WalletAccount.AVAILABLE, rewardAmount,
                saved.getBalance(), saved.getFrozen(), orderId, null,
                "小法庭有效评审奖励（案件 #" + task.getCaseId() + "）"));
        task.setRewardStatus(GRANTED);
        task.setRewardAmount(rewardAmount);
        task.setRewardLogId(log.getId());
        task.setVotedAt(now);
        taskRepository.save(task);
    }

    public BigDecimal todayGranted(Long userId) {
        LocalDateTime start = LocalDate.now().atStartOfDay();
        return taskRepository.findByJurorIdAndRewardStatusAndVotedAtGreaterThanEqualAndVotedAtLessThan(
                        userId, GRANTED, start, start.plusDays(1)).stream()
                .map(JuryTask::getRewardAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    public BigDecimal rewardAmount() {
        return rewardAmount;
    }

    public BigDecimal dailyRewardCap() {
        return dailyRewardCap;
    }
}
