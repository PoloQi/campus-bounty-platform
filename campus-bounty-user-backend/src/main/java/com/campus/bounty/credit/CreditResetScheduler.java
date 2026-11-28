package com.campus.bounty.credit;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.campus.bounty.notification.NotificationService;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

/**
 * 履约分月初重置，默认每月 1 日 01:05。
 *
 * <p>刻意排在 01:10 日终对账<b>之前</b>：重置只动分不动钱，两者没有数据竞争，
 * 但让对账先看到新月份的账本，可以避免跨月两天的事件被算进同一个 bizDate。
 *
 * <p>逐用户一个短事务，而不是整月一次大事务——共享库只有 2 个连接，
 * 而且重置本身按 {@code point_month} 幂等，中途失败下一轮会继续。
 */
@Component
@RequiredArgsConstructor
@Slf4j
class CreditResetScheduler {
    private static final int PAGE_SIZE = 50;

    private final UserCreditRepository userCreditRepository;
    private final FulfilService fulfilService;
    private final NotificationService notificationService;

    @Scheduled(cron = "${app.credit.reset-cron:0 5 1 * * *}")
    void monthlyReset() {
        YearMonth month = YearMonth.now();
        // 先把待处理的 id 一次取完再动手：过滤条件正是 point_month <> 本月，
        // 每重置一个人他就从结果集里消失。边翻页边改会导致跳过一半，
        // 而固定翻第 0 页则在「某人更新失败」时永远出不去循环。
        List<Long> pending = collectPending(month);
        int handled = 0;
        int demoted = 0;
        for (Long userId : pending) {
            try {
                if (fulfilService.resetMonth(userId, month)) {
                    demoted++;
                    notificationService.push(userId, "FULFIL_RESET_LOW",
                            "本月履约分已重置，但因连续两个月过低，起始值下调，可通过培训加分恢复。", userId);
                }
                handled++;
            } catch (RuntimeException error) {
                // 单个用户失败不影响其他人：幂等靠 point_month，下轮会重来
                log.error("履约分重置失败 user={} month={}", userId, month, error);
            }
        }
        log.info("履约分月度重置完成 month={} handled={} demoted={} pending={}",
                month, handled, demoted, pending.size());
    }

    private List<Long> collectPending(YearMonth month) {
        List<Long> ids = new ArrayList<>();
        int page = 0;
        while (true) {
            List<Long> batch = userCreditRepository.findUserIdsPendingReset(month.toString(),
                    PageRequest.of(page++, PAGE_SIZE));
            if (batch.isEmpty()) {
                return ids;
            }
            ids.addAll(batch);
        }
    }
}
