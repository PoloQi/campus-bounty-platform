package com.campus.bounty.trade;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 协商单的超时时钟。
 *
 * <p>没有它，一张没人答复的退款申请会永远停在「等待答复」，买家以为在协商、
 * 卖家以为对方算了，订单既不能交付也不能确认。24 小时后由系统按申请金额自动退款：
 * 钱在托管里，沉默的代价不该由提要求的一方承担。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class RefundClaimScheduler {
    /** 单次扫描上限：共享库只有 2 个连接，一轮扫太多会把正常写入挤在后面 */
    private static final int SWEEP_BATCH = 100;

    private final RefundClaimRepository claimRepository;
    private final RefundClaimService claimService;

    @Scheduled(initialDelayString = "${app.trade.claim-scan-ms:60000}",
            fixedDelayString = "${app.trade.claim-scan-ms:60000}")
    void sweep() {
        int handled = 0;
        for (RefundClaim claim : claimRepository.findByStatusAndRespondDeadlineLessThanEqual(
                RefundClaimStatus.PENDING, LocalDateTime.now())) {
            if (handled++ >= SWEEP_BATCH) {
                break;
            }
            try {
                claimService.expireIfDue(claim.getId());
            } catch (RuntimeException error) {
                log.error("Unable to expire refund claim {}", claim.getId(), error);
            }
        }
    }
}
