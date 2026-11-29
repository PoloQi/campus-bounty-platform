package com.campus.bounty.trade;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 未回应邀请的到期扫描。
 *
 * <p>没有这条兜底，一条被忽略的邀请会把赏金永久冻在托管里——
 * 发布者忘了撤回、被邀请人忘了拒绝，谁都不会再来动它。
 *
 * <p>口径与「沉默视为同意」相反：沉默在这里<b>不代表</b>接受，
 * 到期即解冻退回，因为冻结别人的钱需要一个明确的接单动作。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class InviteExpiryScheduler {
    private final InviteService inviteService;

    @Scheduled(initialDelayString = "${app.trade.invite-expiry-scan-ms:60000}",
            fixedDelayString = "${app.trade.invite-expiry-scan-ms:60000}")
    void sweep() {
        LocalDateTime now = LocalDateTime.now();
        try {
            List<Long> postIds = inviteService.expiredPostIds(now);
            for (Long postId : postIds) {
                try {
                    // 逐条短事务：一条卡住不该让整轮停摆
                    inviteService.expireByPostId(postId, now);
                } catch (RuntimeException error) {
                    log.error("Unable to expire invite for post {}", postId, error);
                }
            }
        } catch (RuntimeException error) {
            log.error("Invite expiry sweep failed", error);
        }
    }
}
